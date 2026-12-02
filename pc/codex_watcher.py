"""
Real-time Codex session watcher for Windows/macOS/Linux.
Monitors ~/.codex/sessions/**/*.jsonl without modifying any Codex files.
Detects:
  - task_started / active reasoning & tool calls -> 'working'
  - request_user_input tool call -> 'needs_action' with question & options
  - task_complete -> 'completed' (carrying last_agent_message so server detects questions too)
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
from typing import Any, Callable, Dict, List, Optional

try:
    from watchdog.events import FileSystemEventHandler
    from watchdog.observers import Observer

    HAS_WATCHDOG = True
except Exception:
    HAS_WATCHDOG = False
    FileSystemEventHandler = object  # type: ignore
    Observer = None  # type: ignore


EventCallback = Callable[[str, str, str, str, str, Optional[List[str]]], None]
# callback(source, event, session_id, detail, message, options)

MAX_EVENT_AGE_SEC = 90.0
BOOTSTRAP_MTIME_WINDOW_SEC = 120.0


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

    def __init__(
        self,
        on_event: EventCallback,
        sessions_dir: Optional[Path] = None,
        poll_interval: float = 0.6,
        max_event_age_sec: float = MAX_EVENT_AGE_SEC,
    ) -> None:
        self.on_event = on_event
        self.sessions_dir = sessions_dir or (Path.home() / ".codex" / "sessions")
        self.poll_interval = poll_interval
        self.max_event_age_sec = max_event_age_sec
        self._offsets: Dict[str, int] = {}
        self._session_state: Dict[str, str] = {}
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
                last_state = self._scan_last_state(path, now=now)
                if last_state == "working":
                    self._session_state[key] = "working"
                    self.on_event("codex", "working", path.stem, "bootstrap_active", "", None)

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
                ev = self._classify_line(line)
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
        # Ignore historical lines older than max_event_age_sec (e.g. replayed old sessions)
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
                # If an untracked pre-existing large/older file gets modified (e.g. settings update),
                # never replay megabytes from byte 0; only inspect its recent tail.
                if not is_new_file and (size > 65536 or (now_ts - stat.st_ctime) > 20.0):
                    prev = max(0, size - 32768)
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
            # If we jumped into the middle of an existing file, drop the leading partial line.
            if prev > 0 and key not in self._offsets:
                first_nl = data.find(b"\n")
                if first_nl == -1 or first_nl == last_nl:
                    self._offsets[key] = prev + last_nl + 1
                    return
                complete = data[first_nl + 1 : last_nl + 1]
            else:
                complete = data[: last_nl + 1]

            self._offsets[key] = prev + last_nl + 1

            text = complete.decode("utf-8", errors="ignore")
            pending_events: List[tuple[str, str, str, Optional[List[str]]]] = []
            for line in text.splitlines():
                classified = self._classify_line(line)
                if classified is None:
                    continue
                new_state, detail, message, options, event_ts = classified
                if not self._is_fresh_event(event_ts, now_ts):
                    continue
                # Coalesce consecutive working lines within the same read batch
                if (
                    new_state == "working"
                    and pending_events
                    and pending_events[-1][0] == "working"
                ):
                    pending_events[-1] = (new_state, detail, message, options)
                else:
                    pending_events.append((new_state, detail, message, options))

            for new_state, detail, message, options in pending_events:
                old_state = self._session_state.get(key)
                self._session_state[key] = new_state
                if emit and (new_state in ("working", "needs_action") or new_state != old_state):
                    self.on_event("codex", new_state, path.stem, detail, message, options)

    def _parse_user_input_tool(self, payload: Dict[str, Any]) -> Optional[tuple[str, List[str]]]:
        name = str(payload.get("name", "")).lower()
        if "request_user_input" not in name and "ask_user" not in name:
            return None
        raw_args = payload.get("arguments") or payload.get("input") or ""
        try:
            args = json.loads(raw_args) if isinstance(raw_args, str) else raw_args
        except Exception:
            return ("Codex 需要你的输入确认", [])
        if not isinstance(args, dict):
            return ("Codex 需要你的输入确认", [])
        questions = args.get("questions") or []
        lines: List[str] = []
        opts: List[str] = []
        if isinstance(questions, list):
            for idx, q in enumerate(questions):
                if not isinstance(q, dict):
                    continue
                qt = str(q.get("question", "")).strip()
                if qt:
                    lines.append((f"{idx + 1}. " if len(questions) > 1 else "") + qt)
                q_opts = q.get("options")
                if isinstance(q_opts, list):
                    for o in q_opts:
                        label = str(o.get("label", "") if isinstance(o, dict) else o).strip()
                        if label and label not in opts and len(opts) < 6:
                            opts.append(label)
        return ("\n".join(lines) or "Codex 需要你的选择", opts)

    def _classify_line(
        self, line: str
    ) -> Optional[tuple[str, str, str, Optional[List[str]], Optional[float]]]:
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

        if top_type == "event_msg" and isinstance(payload, dict):
            if p_type == "task_started":
                return ("working", "task_started", "", None, event_ts)
            if p_type == "task_complete":
                msg = str(payload.get("last_agent_message") or "").strip()[:1200]
                return ("completed", "task_complete", msg, None, event_ts)
            if p_type in self.ABORT_EVENT_TYPES:
                return ("idle", p_type, "", None, event_ts)
            return None

        if top_type == "response_item" and isinstance(payload, dict):
            if p_type in ("function_call", "custom_tool_call"):
                ui = self._parse_user_input_tool(payload)
                if ui is not None:
                    return ("needs_action", "request_user_input", ui[0], ui[1], event_ts)
            if p_type in self.ACTIVE_RESPONSE_TYPES:
                return ("working", p_type, "", None, event_ts)
            return None

        return None
