"""
Real-time Antigravity transcript watcher for Windows/macOS/Linux.
Monitors all Antigravity product transcript roots:
  - ~/.gemini/antigravity/brain/*/.system_generated/logs/transcript.jsonl
  - ~/.gemini/antigravity-ide/brain/*/.system_generated/logs/transcript.jsonl
  - ~/.gemini/antigravity-cli/brain/*/.system_generated/logs/transcript.jsonl

Zero-blind-spot companion to hooks.json:
  1) Instant detection of `ask_question` (or any *question* / *user_input* tool)
     including multi-question prompts, multi-select tags, and full untruncated text
     (automatically consulting sibling `transcript_full.jsonl` whenever compact
     `transcript.jsonl` reports `truncated_fields`).
  2) Delayed (2.2s) detection of `run_command` with `BypassSandbox: true` and
     `write_file`/`edit_file` with `ArtifactMetadata.RequestFeedback: true`.
     Canceled silently when the tool completes quickly (e.g. Always-Allowed).
  3) Backup detection of end-of-turn text questions & numbered options on
     `PLANNER_RESPONSE` with no `tool_calls` (with user-facing vs subagent check).
  4) Instant, leak-free resolution when user manually replies on PC:
     - `USER_INPUT` step -> always resolves immediately.
     - `GENERIC` step matching `A1:` (ask_question answer) or error/cancel -> immediately
       resolves active question even inside a parallel tool batch!
     - `GENERIC` batch completion (`remaining == 0`) -> resolves immediately.
     - ANY subsequent `PLANNER_RESPONSE` step -> proves all prior blocking tools/questions
       in that conversation were answered, so resolves prior pending prompt first!

Historical-replay safety:
  - Indexes byte offsets of ALL existing transcript.jsonl files at startup.
  - Parses each step's `created_at` ISO-8601 UTC timestamp and strictly ignores
    historical entries older than 90 seconds.
"""

from __future__ import annotations

import json
import os
import re
import threading
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Set

import reply_bridge

try:
    from watchdog.events import FileSystemEventHandler
    from watchdog.observers import Observer

    HAS_WATCHDOG = True
except Exception:
    HAS_WATCHDOG = False
    FileSystemEventHandler = object  # type: ignore
    Observer = None  # type: ignore


MAX_EVENT_AGE_SEC = 90.0
MAX_MESSAGE_CHARS = 16000
MAX_OPTIONS_COUNT = 12
_SUBAGENT_URGENT_RE = re.compile(
    r"(?:\bBLOCKED\b|\bPAYMENT_REQUIRED\b|\bNEED_USER\b|\bCAPTCHA\b|请先登录|需要登录|人工确认|需要用户)",
    re.IGNORECASE,
)


def parse_iso_timestamp(raw: Any) -> Optional[float]:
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


def _parse_arg_value(val: Any) -> Any:
    """In Antigravity transcript.jsonl, tool_call args values are often JSON-encoded strings."""
    if not isinstance(val, str):
        return val
    s = val.strip()
    if not s:
        return ""
    if (s.startswith('"') and s.endswith('"')) or s.startswith("{") or s.startswith("[") or s in ("true", "false"):
        try:
            return json.loads(s)
        except Exception:
            pass
    return s


def _is_truthy(val: Any) -> bool:
    v = _parse_arg_value(val)
    if isinstance(v, bool):
        return v
    if isinstance(v, str):
        return v.strip().lower() in ("true", "1", "yes")
    return bool(v)


def _lookup_full_transcript_step(transcript_path: Path, step_index: Any) -> Optional[Dict[str, Any]]:
    """If compact transcript.jsonl truncated fields, read the matching step from transcript_full.jsonl."""
    full_path = transcript_path.parent / "transcript_full.jsonl"
    if not full_path.is_file():
        return None
    try:
        with full_path.open("rb") as fp:
            fp.seek(0, os.SEEK_END)
            size = fp.tell()
            # Scan last 512 KB which covers the latest step easily
            fp.seek(max(0, size - 524288))
            chunk = fp.read().decode("utf-8", errors="ignore")
        for line in reversed(chunk.splitlines()):
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            if obj.get("step_index") == step_index:
                return obj
    except Exception:
        pass
    return None


def extract_ask_question_from_args(raw_args: Any) -> tuple[str, List[str]]:
    if not isinstance(raw_args, dict):
        return ("Antigravity 需要你的反馈或选择", [])
    questions = _parse_arg_value(raw_args.get("questions"))
    if not isinstance(questions, list) or not questions:
        single = str(_parse_arg_value(raw_args.get("question")) or "").strip()
        return ((single or "Antigravity 需要你回答一个问题")[:MAX_MESSAGE_CHARS], [])

    lines: List[str] = []
    options: List[str] = []
    multi_q = len(questions) > 1
    for idx, q in enumerate(questions):
        if not isinstance(q, dict):
            s = str(q).strip()
            if s:
                lines.append((f"【问题 {idx + 1}】" if multi_q else "") + s)
            continue
        q_text = str(q.get("question", "")).strip()
        is_multi_sel = bool(q.get("is_multi_select") or q.get("isMultiSelect"))
        sel_tag = "（可多选）" if is_multi_sel else ""
        if q_text:
            prefix = f"【问题 {idx + 1}】" if multi_q else ""
            lines.append(f"{prefix}{q_text}{sel_tag}")
        opts = q.get("options")
        if isinstance(opts, list) and opts:
            for o_idx, opt in enumerate(opts, 1):
                if isinstance(opt, dict):
                    s = str(opt.get("label") or opt.get("text") or opt.get("value") or "").strip()
                    desc = str(opt.get("description") or "").strip()
                    if s:
                        lines.append(f"  {o_idx}. {s}" + (f" — {desc}" if desc else ""))
                else:
                    s = str(opt).strip()
                    if s and multi_q:
                        lines.append(f"  {o_idx}. {s}")
                if s and s not in options and len(options) < MAX_OPTIONS_COUNT:
                    options.append(s)
        if multi_q and idx < len(questions) - 1:
            lines.append("")
    full_text = "\n".join(lines).strip() or "Antigravity 需要你的选择"
    return (full_text[:MAX_MESSAGE_CHARS], options)


def default_brain_dirs() -> List[Path]:
    gemini_root = Path.home() / ".gemini"
    return [
        gemini_root / "antigravity" / "brain",
        gemini_root / "antigravity-ide" / "brain",
        gemini_root / "antigravity-cli" / "brain",
    ]


class AntigravityTranscriptWatcher:
    """Watches ~/.gemini/antigravity*/brain/*/.system_generated/logs/transcript.jsonl."""

    def __init__(
        self,
        on_interaction: Callable[[Dict[str, Any]], None],
        on_pending_approval: Callable[[Dict[str, Any]], None],
        on_tool_resolved: Callable[..., None],
        brain_dir: Optional[Path] = None,
        brain_dirs: Optional[List[Path]] = None,
        poll_interval: float = 0.45,
        max_event_age_sec: float = MAX_EVENT_AGE_SEC,
    ) -> None:
        self.on_interaction = on_interaction
        self.on_pending_approval = on_pending_approval
        self.on_tool_resolved = on_tool_resolved
        if brain_dirs is not None:
            self.brain_dirs = list(brain_dirs)
        elif brain_dir is not None:
            self.brain_dirs = [brain_dir]
        else:
            self.brain_dirs = default_brain_dirs()
        self.brain_dir = self.brain_dirs[0]
        self.poll_interval = poll_interval
        self.max_event_age_sec = max_event_age_sec
        self._offsets: Dict[str, int] = {}
        self._pending_tool_counts: Dict[str, int] = {}
        self._active_question_convs: Set[str] = set()
        self._is_root_conv_cache: Dict[str, bool] = {}
        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._observer = None
        self._poll_thread: Optional[threading.Thread] = None

    def start(self) -> None:
        self._bootstrap_existing_files()

        if HAS_WATCHDOG:
            existing_roots = [d for d in self.brain_dirs if d.exists()]
            if existing_roots:
                try:
                    watcher = self

                    class _Handler(FileSystemEventHandler):  # type: ignore
                        def on_created(self, event):
                            if not event.is_directory and Path(str(event.src_path)).name == "transcript.jsonl":
                                watcher._process_file(Path(event.src_path), is_new=True)

                        def on_modified(self, event):
                            if not event.is_directory and Path(str(event.src_path)).name == "transcript.jsonl":
                                watcher._process_file(Path(event.src_path), is_new=False)

                    obs = Observer()
                    handler = _Handler()
                    for root in existing_roots:
                        obs.schedule(handler, str(root), recursive=True)
                    obs.daemon = True
                    obs.start()
                    self._observer = obs
                except Exception as exc:
                    print(f"[AgyTranscriptWatcher] watchdog 启动失败，改用轮询模式: {exc}")

        self._poll_thread = threading.Thread(
            target=self._poll_loop, name="agy-transcript-poll", daemon=True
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

    def _emit_resolved(self, conv_id: str, reason: str = "tool_done") -> None:
        try:
            self.on_tool_resolved("antigravity", conv_id, reason)
        except TypeError:
            self.on_tool_resolved("antigravity", conv_id)

    def _iter_transcripts(self):
        for root in self.brain_dirs:
            if not root.exists():
                continue
            try:
                for conv_dir in root.iterdir():
                    if not conv_dir.is_dir():
                        continue
                    p = conv_dir / ".system_generated" / "logs" / "transcript.jsonl"
                    if p.is_file():
                        yield conv_dir.name, p
            except OSError:
                continue

    def _bootstrap_existing_files(self) -> None:
        for _, p in self._iter_transcripts():
            try:
                self._offsets[str(p)] = p.stat().st_size
            except OSError:
                pass

    def _is_root_user_conversation(self, path: Path, conv_id: str) -> bool:
        cached = self._is_root_conv_cache.get(conv_id)
        if cached is not None:
            return cached
        is_root = True
        try:
            with path.open("rb") as fp:
                first_line = fp.readline(16384).decode("utf-8", errors="ignore").strip()
            if first_line.startswith("{"):
                obj = json.loads(first_line)
                src = str(obj.get("source") or "").upper()
                content = str(obj.get("content") or "")
                if src == "USER_EXPLICIT" or "<USER_REQUEST>" in content:
                    is_root = True
                elif src in ("AGENT", "SUBAGENT", "SYSTEM"):
                    is_root = False
        except Exception:
            is_root = True
        self._is_root_conv_cache[conv_id] = is_root
        return is_root

    def _product_tag_from_path(self, path: Path) -> str:
        s = str(path).replace("\\", "/").lower()
        if "/antigravity-ide/" in s:
            return "IDE"
        if "/antigravity-cli/" in s:
            return "CLI"
        return ""

    def _poll_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                now = time.time()
                for _, p in self._iter_transcripts():
                    try:
                        st = p.stat()
                    except OSError:
                        continue
                    key = str(p)
                    prev = self._offsets.get(key)
                    if prev is None:
                        is_recent = (now - st.st_mtime) <= 30.0
                        if not is_recent:
                            self._offsets[key] = st.st_size
                            continue
                        self._process_file(p, is_new=True)
                    elif st.st_size != prev:
                        self._process_file(p, is_new=False)
            except Exception as exc:
                print(f"[AgyTranscriptWatcher] 轮询异常: {exc}")
            self._stop_event.wait(self.poll_interval)

    def _conv_id_from_path(self, path: Path) -> str:
        try:
            return path.parent.parent.parent.name
        except Exception:
            return "antigravity-default"

    def _process_file(self, path: Path, is_new: bool = False) -> None:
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
                if not is_new and (size > 65536 or (now_ts - stat.st_ctime) > 20.0):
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
            conv_id = self._conv_id_from_path(path)

            for line in complete.decode("utf-8", errors="ignore").splitlines():
                line = line.strip()
                if not line.startswith("{"):
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                self._handle_entry(conv_id, obj, now_ts, path)

    def _handle_entry(
        self,
        conv_id: str,
        obj: Dict[str, Any],
        now_ts: float,
        transcript_path: Optional[Path] = None,
    ) -> None:
        ev_ts = parse_iso_timestamp(obj.get("created_at"))
        if ev_ts is not None and (now_ts - ev_ts) > self.max_event_age_sec:
            return

        step_type = str(obj.get("type") or "")
        step_idx = obj.get("step_index", 0)

        if step_type == "USER_INPUT":
            self._pending_tool_counts.pop(conv_id, None)
            self._active_question_convs.discard(conv_id)
            self._emit_resolved(conv_id, "user_input")
            return

        if step_type == "GENERIC":
            g_content = str(obj.get("content") or "")
            g_status = str(obj.get("status") or "").upper()
            # If an ask_question call produced its answer (e.g. "\nA1: ...") or failed/canceled,
            # clear the questioning state IMMEDIATELY even if a sibling parallel tool hasn't finished yet!
            if conv_id in self._active_question_convs and (
                "\nA1:" in g_content
                or g_content.lstrip().startswith("A1:")
                or g_status in ("ERROR", "CANCELED", "CANCELLED")
                or "canceled" in g_content.lower()
                or "rejected" in g_content.lower()
                or "denied" in g_content.lower()
            ):
                self._active_question_convs.discard(conv_id)
                self._emit_resolved(conv_id, "question_answered")

            rem = self._pending_tool_counts.get(conv_id, 0)
            if rem > 1:
                self._pending_tool_counts[conv_id] = rem - 1
            else:
                self._pending_tool_counts.pop(conv_id, None)
                self._active_question_convs.discard(conv_id)
                self._emit_resolved(conv_id, "tool_batch_done")
            return

        if step_type != "PLANNER_RESPONSE":
            return

        # Hydrate from transcript_full.jsonl when compact transcript truncated fields
        trunc = obj.get("truncated_fields")
        if transcript_path is not None and isinstance(trunc, list) and trunc:
            full_obj = _lookup_full_transcript_step(transcript_path, step_idx)
            if isinstance(full_obj, dict):
                obj = full_obj

        prod_tag = self._product_tag_from_path(transcript_path) if transcript_path else ""
        is_root = self._is_root_user_conversation(transcript_path, conv_id) if transcript_path else True
        sub_prefix = "" if is_root else "子智能体 · "
        session_label = f"{sub_prefix}{prod_tag}".strip(" ·")

        tool_calls = obj.get("tool_calls")
        if isinstance(tool_calls, list) and tool_calls:
            # A new PLANNER_RESPONSE with tool_calls proves all prior blocking prompts/questions were resolved.
            self._pending_tool_counts.pop(conv_id, None)
            self._active_question_convs.discard(conv_id)
            self._emit_resolved(conv_id, "next_planner_step")
            self._pending_tool_counts[conv_id] = len(tool_calls)
            for tc_idx, tc in enumerate(tool_calls):
                if not isinstance(tc, dict):
                    continue
                name = str(tc.get("name") or "").lower().strip()
                args = tc.get("args") if isinstance(tc.get("args"), dict) else {}

                # 1) Interactive question popup (ask_question / ask_user_question / request_user_input)
                if "question" in name or "user_input" in name or name.startswith("ask_"):
                    q_text, opts = extract_ask_question_from_args(args)
                    self._active_question_convs.add(conv_id)
                    self.on_interaction(
                        {
                            "source": "antigravity",
                            "sessionId": conv_id,
                            "sessionLabel": session_label,
                            "kind": "question",
                            "interactiveModal": True,
                            "title": f"Antigravity{' (' + session_label + ')' if session_label else ''} 正在等待你的选择",
                            "content": q_text,
                            "options": opts,
                            "dedupKey": f"agy-q:{conv_id}:{step_idx}:{tc_idx}",
                        }
                    )
                    continue

                # 2) Elevated command approval popup (run_command with BypassSandbox=true)
                if name == "run_command" and _is_truthy(args.get("BypassSandbox")):
                    summary = str(_parse_arg_value(args.get("toolSummary")) or "").strip()
                    cmd = str(_parse_arg_value(args.get("CommandLine")) or "").strip()
                    desc = summary or "沙盒外命令需要授权"
                    body = f"等待您在电脑端确认授权：{desc}"
                    if cmd:
                        body += f"\n命令：{cmd[:2000]}"
                    self.on_pending_approval(
                        {
                            "source": "antigravity",
                            "sessionId": conv_id,
                            "sessionLabel": session_label,
                            "toolCallId": f"step:{conv_id}:{step_idx}:{tc_idx}",
                            "kind": "approval",
                            "commandApproval": True,
                            "interactiveModal": True,
                            "title": "Antigravity 等待手动授权执行",
                            "content": body[:MAX_MESSAGE_CHARS],
                            "options": ["请在电脑端点击允许", "请在电脑端点击拒绝"],
                            "delaySec": 2.2,
                            "dedupKey": f"agy-approve:{conv_id}:{step_idx}:{tc_idx}",
                        }
                    )
                    continue

                # 3) Executable plan / artifact review popup (RequestFeedback=true)
                if name in ("write_file", "edit_file"):
                    meta = _parse_arg_value(args.get("ArtifactMetadata"))
                    if isinstance(meta, dict) and _is_truthy(meta.get("RequestFeedback")):
                        summary = str(meta.get("Summary") or "计划文档等待您审阅并点击 Proceed").strip()
                        self.on_pending_approval(
                            {
                                "source": "antigravity",
                                "sessionId": conv_id,
                                "sessionLabel": session_label,
                                "toolCallId": f"step:{conv_id}:{step_idx}:{tc_idx}",
                                "kind": "approval",
                                "commandApproval": False,
                                "interactiveModal": False,
                                "title": "Antigravity 计划等待您审阅确认",
                                "content": summary[:4000],
                                "options": ["继续执行 (Proceed)", "需要调整方案"],
                                "delaySec": 1.6,
                                "dedupKey": f"agy-plan:{conv_id}:{step_idx}:{tc_idx}",
                            }
                        )
            return

        # 4) Backup detection of end-of-turn plain-text questions (PLANNER_RESPONSE with no tool_calls)
        content = str(obj.get("content") or "").strip()
        status = str(obj.get("status") or "DONE").upper()
        if content and status == "DONE":
            should_alert = False
            if is_root:
                should_alert = reply_bridge.detect_needs_human_action(content)
            else:
                # For subagents (e.g. browser agent pausing for login/CAPTCHA/clarification),
                # avoid false alarms on routine internal reports.
                tail = content[-400:]
                should_alert = bool(_SUBAGENT_URGENT_RE.search(tail)) and reply_bridge.detect_needs_human_action(content)
            if should_alert:
                # Let server atomically deduplicate (if Stop hook already posted the exact same text)
                # or replace any older prompt for this conv_id without flashing/re-vibrating.
                self._pending_tool_counts.pop(conv_id, None)
                self._active_question_convs.discard(conv_id)
                self.on_interaction(
                    {
                        "source": "antigravity",
                        "sessionId": conv_id,
                        "sessionLabel": session_label,
                        "kind": "chat_question",
                        "interactiveModal": False,
                        "title": f"Antigravity{' (' + session_label + ')' if session_label else ''} 需要你的确认或回复",
                        "content": content[:MAX_MESSAGE_CHARS],
                        "options": reply_bridge.extract_quick_options(content),
                        "dedupKey": f"agy-text-q:{conv_id}:{step_idx}",
                    }
                )
                return

        # Plain-text response that is NOT asking a question proves any prior question/approval is resolved
        self._pending_tool_counts.pop(conv_id, None)
        self._active_question_convs.discard(conv_id)
        self._emit_resolved(conv_id, "next_planner_step")
