"""
Real-time Codex session watcher for Windows/macOS/Linux.
Monitors ~/.codex/sessions/**/*.jsonl without modifying any Codex files.
Detects:
  - task_started / turn_started / user_message / active reasoning & tool calls -> 'working'
  - request_user_input / ask_user* / approval & elicitation events -> 'needs_action' (full text & options)
  - matching function_call_output / user_message / reasoning -> instant resolution of pending questions
  - task_complete -> 'completed' (carrying full last_agent_message so server detects questions too)
  - turn_aborted -> 'idle'

Historical-replay safety:
  - Bootstraps byte offsets for ALL existing *.jsonl files under ~/.codex/sessions,
    so when Codex appends metadata (e.g. thread_settings_applied) to old sessions from
    weeks/months ago, historical lines are NEVER replayed as live work.
  - Parses each JSONL line's ISO-8601 UTC timestamp and strictly ignores stale events
    older than MAX_EVENT_AGE_SEC (90s).
"""

from __future__ import annotations

import json
import os
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Set

try:
    from watchdog.events import FileSystemEventHandler
    from watchdog.observers import Observer

    HAS_WATCHDOG = True
except Exception:
    HAS_WATCHDOG = False
    FileSystemEventHandler = object  # type: ignore
    Observer = None  # type: ignore


EventCallback = Callable[..., None]
# callback(source, event, session_id, detail, message, options, session_label=..., interactive_modal=..., kind=...)

MAX_EVENT_AGE_SEC = 90.0
BOOTSTRAP_MTIME_WINDOW_SEC = 120.0
MAX_MESSAGE_CHARS = 16000
MAX_OPTIONS_COUNT = 12

# Higher-priority working details MUST NOT be overwritten when coalescing a batch of lines
_PRIORITY_WORKING_DETAILS = {
    "user_message": 4,
    "user_input_resolved": 4,
    "task_started": 3,
    "turn_started": 3,
    "reasoning": 2,
    "agent_message": 2,
}


def parse_iso_timestamp(raw: Any) -> Optional[float]:
    """Parse Codex ISO-8601 UTC timestamp (e.g. '2026-12-02T06:50:57.042Z') into epoch seconds."""
    if not isinstance(raw, str) or not raw:
        return None
    s = raw.strip()
    try:
        if s.endswith("Z"):
            s = s[:-1] + "+00:00"
        dt = datetime.fromisoformat(s)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.timestamp()
    except Exception:
        return None


def _extract_message_text(content: Any) -> str:
    """Extract plain text from Codex response_item message content (str or list of content parts)."""
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts: List[str] = []
        for item in content:
            if isinstance(item, str) and item.strip():
                parts.append(item.strip())
            elif isinstance(item, dict):
                txt = item.get("text") or item.get("output_text") or item.get("input_text") or ""
                if isinstance(txt, str) and txt.strip():
                    parts.append(txt.strip())
        return "\n".join(parts).strip()
    return ""


class CodexSessionWatcher:
    """Watches Codex rollout JSONL logs using watchdog + reliable NTFS tail polling."""

    ACTIVE_RESPONSE_TYPES = {
        "reasoning",
        "function_call",
        "custom_tool_call",
        "function_call_output",
        "custom_tool_call_output",
        "web_search_call",
        "local_shell_call",
    }

    ABORT_EVENT_TYPES = {
        "turn_aborted",
        "task_aborted",
        "interrupted",
    }

    APPROVAL_EVENT_TYPES = {
        "exec_approval_request",
        "apply_patch_approval_request",
        "approval_request",
    }

    USER_INPUT_EVENT_TYPES = {
        "request_user_input",
        "user_input_required",
        "elicitation_request",
    }

    def __init__(
        self,
        on_event: EventCallback,
        sessions_dir: Optional[Path] = None,
        poll_interval: float = 0.5,
        max_event_age_sec: float = MAX_EVENT_AGE_SEC,
    ) -> None:
        self.on_event = on_event
        self.sessions_dir = sessions_dir or (Path.home() / ".codex" / "sessions")
        self.poll_interval = poll_interval
        self.max_event_age_sec = max_event_age_sec
        self._offsets: Dict[str, int] = {}
        self._session_state: Dict[str, str] = {}
        self._session_labels: Dict[str, str] = {}
        self._last_agent_message: Dict[str, str] = {}
        self._pending_input_call_ids: Dict[str, Set[str]] = {}
        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._observer = None
        self._poll_thread: Optional[threading.Thread] = None

    def start(self) -> None:
        self._bootstrap_existing_files()

        if HAS_WATCHDOG and self.sessions_dir.exists():
            try:
                watcher = self

                class _Handler(FileSystemEventHandler):  # type: ignore
                    def on_created(self, event):
                        if not event.is_directory and str(event.src_path).endswith(".jsonl"):
                            watcher._process_file(Path(event.src_path), emit=True, is_new_file=True)

                    def on_modified(self, event):
                        if not event.is_directory and str(event.src_path).endswith(".jsonl"):
                            watcher._process_file(Path(event.src_path), emit=True, is_new_file=False)

                obs = Observer()
                obs.schedule(_Handler(), str(self.sessions_dir), recursive=True)
                obs.daemon = True
                obs.start()
                self._observer = obs
            except Exception as exc:
                print(f"[CodexWatcher] watchdog 启动失败，将使用轮询模式: {exc}")

        self._poll_thread = threading.Thread(
            target=self._poll_loop, name="codex-poll", daemon=True
        )
        self._poll_thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._observer is not None:
            try:
                self._observer.stop()
                self._observer.join(timeout=2.0)
            except Exception:
                pass

    def _emit(
        self,
        new_state: str,
        session_id: str,
        detail: str,
        message: str,
        options: Optional[List[str]],
        session_label: str = "",
        interactive_modal: bool = False,
        kind: str = "question",
    ) -> None:
        try:
            self.on_event(
                "codex",
                new_state,
                session_id,
                detail,
                message,
                options,
                session_label=session_label,
                interactive_modal=interactive_modal,
                kind=kind,
            )
        except TypeError:
            # Backward compatibility for simple 6-arg callbacks in tests
            self.on_event("codex", new_state, session_id, detail, message, options)

    def _recent_day_dirs(self):
        if not self.sessions_dir.exists():
            return []
        now = datetime.now()
        dirs = []
        for delta in (-1, 0, 1):
            d = now - timedelta(days=delta)
            p = self.sessions_dir / f"{d.year:04d}" / f"{d.month:02d}" / f"{d.day:02d}"
            if p.exists():
                dirs.append(p)
        return dirs

    def _read_session_label_hint(self, path: Path) -> str:
        """Read first few lines of a Codex rollout JSONL to extract workspace folder name from cwd."""
        try:
            with path.open("rb") as fp:
                head = fp.read(8192).decode("utf-8", errors="ignore")
            for line in head.splitlines()[:8]:
                line = line.strip()
                if not line.startswith("{"):
                    continue
                obj = json.loads(line)
                payload = obj.get("payload")
                if isinstance(payload, dict):
                    cwd = payload.get("cwd") or payload.get("workdir")
                    if isinstance(cwd, str) and cwd.strip():
                        name = Path(cwd.strip()).name
                        if name:
                            return name[:36]
        except Exception:
            pass
        return ""

    def _bootstrap_existing_files(self) -> None:
        if not self.sessions_dir.exists():
            return
        now = time.time()
        # Index ALL historical *.jsonl files so a later metadata append (e.g. thread_settings_applied)
        # on an old session file NEVER replays the file from byte 0.
        for path in self.sessions_dir.rglob("*.jsonl"):
            try:
                stat = path.stat()
            except OSError:
                continue
            key = str(path)
            self._offsets[key] = stat.st_size
            if now - stat.st_mtime <= BOOTSTRAP_MTIME_WINDOW_SEC:
                label = self._read_session_label_hint(path)
                if label:
                    self._session_labels[key] = label
                last_state = self._scan_last_state(path, now=now)
                if last_state == "working":
                    self._session_state[key] = "working"
                    self._emit("working", path.stem, "bootstrap_active", "", None, session_label=label)

    def _scan_last_state(self, path: Path, now: Optional[float] = None) -> str:
        """Scan tail of a recently modified session file; only return 'working' if the last event is fresh."""
        now_ts = time.time() if now is None else now
        state = "idle"
        last_event_ts: Optional[float] = None
        try:
            with path.open("rb") as fp:
                fp.seek(0, os.SEEK_END)
                size = fp.tell()
                fp.seek(max(0, size - 262144))
                chunk = fp.read().decode("utf-8", errors="ignore")
            for line in chunk.splitlines():
                ev = self._classify_line(line, session_key=None)
                if ev is not None:
                    state = ev[0]
                    last_event_ts = ev[4]
        except Exception:
            pass
        if state == "working" and last_event_ts is not None:
            if (now_ts - last_event_ts) > self.max_event_age_sec:
                return "idle"
        return state

    def _poll_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                for day_dir in self._recent_day_dirs():
                    for path in day_dir.glob("*.jsonl"):
                        self._process_file(path, emit=True, is_new_file=False)
            except Exception as exc:
                print(f"[CodexWatcher] 轮询异常: {exc}")
            self._stop_event.wait(self.poll_interval)

    def _is_fresh_event(self, event_ts: Optional[float], now_ts: float) -> bool:
        if event_ts is None:
            return True
        return (now_ts - event_ts) <= self.max_event_age_sec

    def _process_file(self, path: Path, emit: bool = True, is_new_file: bool = False) -> None:
        key = str(path)
        with self._lock:
            try:
                stat = path.stat()
                size = stat.st_size
            except OSError:
                return

            now_ts = time.time()
            prev = self._offsets.get(key)
            if prev is None:
                if not is_new_file and (size > 65536 or (now_ts - stat.st_ctime) > 20.0):
                    prev = max(0, size - 65536)
                else:
                    prev = 0
            elif size < prev:
                prev = 0
            elif size == prev:
                return

            try:
                with path.open("rb") as fp:
                    fp.seek(prev)
                    data = fp.read(size - prev)
            except OSError:
                return

            last_nl = data.rfind(b"\n")
            if last_nl == -1:
                return
            if prev > 0 and key not in self._offsets:
                first_nl = data.find(b"\n")
                if first_nl == -1 or first_nl == last_nl:
                    self._offsets[key] = prev + last_nl + 1
                    return
                complete = data[first_nl + 1 : last_nl + 1]
            else:
                complete = data[: last_nl + 1]

            self._offsets[key] = prev + last_nl + 1

            if key not in self._session_labels:
                label = self._read_session_label_hint(path)
                if label:
                    self._session_labels[key] = label

            text = complete.decode("utf-8", errors="ignore")
            pending_events: List[tuple[str, str, str, Optional[List[str]], bool, str]] = []
            for line in text.splitlines():
                classified = self._classify_line(line, session_key=key)
                if classified is None:
                    continue
                new_state, detail, message, options, event_ts, interactive_modal, kind = classified
                if not self._is_fresh_event(event_ts, now_ts):
                    continue
                # Coalesce consecutive working lines within the same read batch,
                # preserving higher-priority user-reply / resume details.
                if (
                    new_state == "working"
                    and pending_events
                    and pending_events[-1][0] == "working"
                ):
                    prev_detail = pending_events[-1][1]
                    if _PRIORITY_WORKING_DETAILS.get(detail, 0) >= _PRIORITY_WORKING_DETAILS.get(prev_detail, 0):
                        pending_events[-1] = (new_state, detail, message, options, interactive_modal, kind)
                else:
                    pending_events.append((new_state, detail, message, options, interactive_modal, kind))

            label = self._session_labels.get(key, "")
            for new_state, detail, message, options, interactive_modal, kind in pending_events:
                old_state = self._session_state.get(key)
                self._session_state[key] = new_state
                if emit and (new_state in ("working", "needs_action", "completed") or new_state != old_state):
                    self._emit(
                        new_state,
                        path.stem,
                        detail,
                        message,
                        options,
                        session_label=label,
                        interactive_modal=interactive_modal,
                        kind=kind,
                    )

    def _parse_user_input_tool(self, payload: Dict[str, Any]) -> Optional[tuple[str, List[str]]]:
        name = str(payload.get("name", "")).lower()
        if not any(k in name for k in ("request_user_input", "ask_user", "ask_question")):
            return None
        raw_args = payload.get("arguments") or payload.get("input") or ""
        try:
            args = json.loads(raw_args) if isinstance(raw_args, str) else raw_args
        except Exception:
            raw_str = str(raw_args).strip()[:MAX_MESSAGE_CHARS]
            return (raw_str or "Codex 需要你的输入确认", [])
        return self._format_questions_payload(args)

    def _format_questions_payload(self, args: Any) -> tuple[str, List[str]]:
        if not isinstance(args, dict):
            return ("Codex 需要你的输入确认", [])
        questions = args.get("questions")
        if not isinstance(questions, list) or not questions:
            single_q = str(args.get("question") or args.get("message") or args.get("prompt") or "").strip()
            raw_opts = args.get("options") if isinstance(args.get("options"), list) else []
            opts: List[str] = []
            for o in raw_opts:
                lbl = str(o.get("label", "") if isinstance(o, dict) else o).strip()
                if lbl and lbl not in opts and len(opts) < MAX_OPTIONS_COUNT:
                    opts.append(lbl)
            return ((single_q or "Codex 需要你的选择")[:MAX_MESSAGE_CHARS], opts)

        lines: List[str] = []
        opts = []
        multi = len(questions) > 1
        for idx, q in enumerate(questions):
            if not isinstance(q, dict):
                s = str(q).strip()
                if s:
                    lines.append((f"【问题 {idx + 1}】" if multi else "") + s)
                continue
            header = str(q.get("header") or "").strip()
            qt = str(q.get("question") or q.get("prompt") or "").strip()
            is_multi_sel = bool(q.get("is_multi_select") or q.get("multiSelect") or q.get("multi_select"))
            tag = "（可多选）" if is_multi_sel else ""
            prefix = f"【问题 {idx + 1}" + (f" · {header}" if header else "") + "】" if multi else (f"【{header}】" if header else "")
            if qt:
                lines.append(f"{prefix}{qt}{tag}")
            q_opts = q.get("options")
            if isinstance(q_opts, list) and q_opts:
                for o_idx, o in enumerate(q_opts, 1):
                    if isinstance(o, dict):
                        label = str(o.get("label") or o.get("title") or o.get("value") or "").strip()
                        desc = str(o.get("description") or "").strip()
                        if label:
                            lines.append(f"  {o_idx}. {label}" + (f" — {desc}" if desc else ""))
                            if label not in opts and len(opts) < MAX_OPTIONS_COUNT:
                                opts.append(label)
                    else:
                        label = str(o).strip()
                        if label:
                            lines.append(f"  {o_idx}. {label}")
                            if label not in opts and len(opts) < MAX_OPTIONS_COUNT:
                                opts.append(label)
            if multi and idx < len(questions) - 1:
                lines.append("")
        full_text = "\n".join(lines).strip() or "Codex 需要你的选择"
        return (full_text[:MAX_MESSAGE_CHARS], opts)

    def _classify_line(
        self, line: str, session_key: Optional[str] = None
    ) -> Optional[tuple[str, str, str, Optional[List[str]], Optional[float], bool, str]]:
        line = line.strip()
        if not line or not line.startswith("{"):
            return None
        try:
            obj = json.loads(line)
        except Exception:
            return None

        event_ts = parse_iso_timestamp(obj.get("timestamp"))
        top_type = obj.get("type", "")
        payload = obj.get("payload")
        p_type = payload.get("type", "") if isinstance(payload, dict) else ""

        # Track workspace folder label dynamically from session_meta / turn_context
        if session_key and top_type in ("session_meta", "turn_context") and isinstance(payload, dict):
            cwd = payload.get("cwd") or payload.get("workdir")
            if isinstance(cwd, str) and cwd.strip():
                lbl = Path(cwd.strip()).name
                if lbl:
                    self._session_labels[session_key] = lbl[:36]

        if top_type == "event_msg" and isinstance(payload, dict):
            if p_type in ("task_started", "turn_started"):
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("working", p_type, "", None, event_ts, False, "question")
            if p_type == "user_message":
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("working", "user_message", "", None, event_ts, False, "question")
            if p_type == "agent_message":
                msg_txt = str(payload.get("message") or payload.get("text") or "").strip()
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                    if msg_txt:
                        self._last_agent_message[session_key] = msg_txt[:MAX_MESSAGE_CHARS]
                return ("working", "agent_message", "", None, event_ts, False, "question")
            if p_type == "agent_reasoning":
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("working", "reasoning", "", None, event_ts, False, "question")
            if p_type in self.USER_INPUT_EVENT_TYPES:
                q_text, q_opts = self._format_questions_payload(payload)
                return ("needs_action", p_type, q_text, q_opts, event_ts, True, "question")
            if p_type in self.APPROVAL_EVENT_TYPES:
                reason = str(payload.get("reason") or payload.get("message") or "").strip()
                cmd = payload.get("command")
                if isinstance(cmd, list):
                    cmd_str = " ".join(str(x) for x in cmd)
                else:
                    cmd_str = str(cmd or "").strip()
                body = reason or "Codex 等待你在电脑端确认授权执行操作"
                if cmd_str:
                    body += f"\n命令：{cmd_str[:2000]}"
                return (
                    "needs_action",
                    p_type,
                    body[:MAX_MESSAGE_CHARS],
                    ["请在电脑端点击允许", "请在电脑端点击拒绝"],
                    event_ts,
                    True,
                    "approval",
                )
            if p_type in ("task_complete", "turn_complete"):
                msg = str(payload.get("last_agent_message") or "").strip()
                if not msg and session_key:
                    msg = self._last_agent_message.get(session_key, "")
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("completed", p_type, msg[:MAX_MESSAGE_CHARS], None, event_ts, False, "chat_question")
            if p_type in self.ABORT_EVENT_TYPES:
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("idle", p_type, "", None, event_ts, False, "question")
            return None

        if top_type == "response_item" and isinstance(payload, dict):
            if p_type == "message":
                role = str(payload.get("role") or "").lower()
                txt = _extract_message_text(payload.get("content"))
                if role == "user":
                    if session_key:
                        self._pending_input_call_ids.pop(session_key, None)
                    return ("working", "user_message", "", None, event_ts, False, "question")
                if role == "assistant":
                    if session_key:
                        self._pending_input_call_ids.pop(session_key, None)
                        if txt:
                            self._last_agent_message[session_key] = txt[:MAX_MESSAGE_CHARS]
                    return ("working", "agent_message", "", None, event_ts, False, "question")
                return None

            if p_type in ("function_call", "custom_tool_call"):
                ui = self._parse_user_input_tool(payload)
                if ui is not None:
                    call_id = str(payload.get("call_id") or payload.get("id") or "").strip()
                    if session_key and call_id:
                        self._pending_input_call_ids.setdefault(session_key, set()).add(call_id)
                    return ("needs_action", "request_user_input", ui[0], ui[1], event_ts, True, "question")
                return ("working", p_type, "", None, event_ts, False, "question")

            if p_type in ("function_call_output", "custom_tool_call_output"):
                call_id = str(payload.get("call_id") or payload.get("id") or "").strip()
                if session_key:
                    pending_ids = self._pending_input_call_ids.get(session_key)
                    if pending_ids:
                        if call_id and call_id in pending_ids:
                            pending_ids.discard(call_id)
                            if not pending_ids:
                                self._pending_input_call_ids.pop(session_key, None)
                            return ("working", "user_input_resolved", "", None, event_ts, False, "question")
                        # Another parallel tool finished while request_user_input is still waiting
                        return ("working", "parallel_tool_output", "", None, event_ts, False, "question")
                return ("working", p_type, "", None, event_ts, False, "question")

            if p_type == "reasoning":
                if session_key:
                    self._pending_input_call_ids.pop(session_key, None)
                return ("working", "reasoning", "", None, event_ts, False, "question")

            if p_type in self.ACTIVE_RESPONSE_TYPES:
                return ("working", p_type, "", None, event_ts, False, "question")
            return None

        return None
