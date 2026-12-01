"""
Real-time Codex session watcher for Windows/macOS/Linux.
Monitors ~/.codex/sessions/**/*.jsonl without modifying any Codex files.
Detects task_started / active reasoning & tool calls -> 'working',
task_complete -> 'completed', and abort/cancel -> 'idle'.
"""

from __future__ import annotations

import json
import os
import threading
import time
from datetime import datetime, timedelta
from pathlib import Path
from typing import Callable, Dict, Optional

try:
    from watchdog.events import FileSystemEventHandler
    from watchdog.observers import Observer

    HAS_WATCHDOG = True
except Exception:
    HAS_WATCHDOG = False
    FileSystemEventHandler = object  # type: ignore
    Observer = None  # type: ignore


EventCallback = Callable[[str, str, str, str], None]
# callback(source, event, session_id, detail)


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
    ) -> None:
        self.on_event = on_event
        self.sessions_dir = sessions_dir or (Path.home() / ".codex" / "sessions")
        self.poll_interval = poll_interval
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
                            watcher._process_file(Path(event.src_path), emit=True)

                    def on_modified(self, event):
                        if not event.is_directory and str(event.src_path).endswith(".jsonl"):
                            watcher._process_file(Path(event.src_path), emit=True)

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
        for delta in (0, 1):
            d = now - timedelta(days=delta)
            p = self.sessions_dir / f"{d.year:04d}" / f"{d.month:02d}" / f"{d.day:02d}"
            if p.exists():
                dirs.append(p)
        return dirs

    def _bootstrap_existing_files(self) -> None:
        """Seek existing files to EOF; detect if any very recent session is currently mid-task."""
        now = time.time()
        for day_dir in self._recent_day_dirs():
            for path in day_dir.glob("*.jsonl"):
                try:
                    stat = path.stat()
                except OSError:
                    continue
                key = str(path)
                # Only inspect tail of files modified in the last 3 minutes to detect in-progress tasks
                if now - stat.st_mtime <= 180:
                    last_state = self._scan_last_state(path)
                    self._offsets[key] = stat.st_size
                    if last_state == "working":
                        self._session_state[key] = "working"
                        self.on_event("codex", "working", path.stem, "bootstrap_active")
                else:
                    self._offsets[key] = stat.st_size

    def _scan_last_state(self, path: Path) -> str:
        state = "idle"
        try:
            with path.open("rb") as fp:
                fp.seek(0, os.SEEK_END)
                size = fp.tell()
                # Read last 256 KB at most
                fp.seek(max(0, size - 262144))
                chunk = fp.read().decode("utf-8", errors="ignore")
            for line in chunk.splitlines():
                ev = self._classify_line(line)
                if ev is not None:
                    state = ev[0]
        except Exception:
            pass
        return state

    def _poll_loop(self) -> None:
        while not self._stop_event.is_set():
            try:
                for day_dir in self._recent_day_dirs():
                    for path in day_dir.glob("*.jsonl"):
                        self._process_file(path, emit=True)
            except Exception as exc:
                print(f"[CodexWatcher] 轮询异常: {exc}")
            self._stop_event.wait(self.poll_interval)

    def _process_file(self, path: Path, emit: bool = True) -> None:
        key = str(path)
        with self._lock:
            try:
                size = path.stat().st_size
            except OSError:
                return

            prev = self._offsets.get(key)
            if prev is None:
                # Newly discovered file after startup -> read from beginning
                prev = 0
            elif size < prev:
                # Truncated/rotated
                prev = 0
            elif size == prev:
                return

            try:
                with path.open("rb") as fp:
                    fp.seek(prev)
                    data = fp.read(size - prev)
            except OSError:
                return

            # Only advance offset up to the last complete newline
            last_nl = data.rfind(b"\n")
            if last_nl == -1:
                return
            complete = data[: last_nl + 1]
            self._offsets[key] = prev + len(complete)

            text = complete.decode("utf-8", errors="ignore")
            for line in text.splitlines():
                classified = self._classify_line(line)
                if classified is None:
                    continue
                new_state, detail = classified
                old_state = self._session_state.get(key)
                self._session_state[key] = new_state
                if emit and (new_state == "working" or new_state != old_state):
                    self.on_event("codex", new_state, path.stem, detail)

    def _classify_line(self, line: str) -> Optional[tuple[str, str]]:
        line = line.strip()
        if not line or not line.startswith("{"):
            return None
        try:
            obj = json.loads(line)
        except Exception:
            return None

        top_type = obj.get("type", "")
        payload = obj.get("payload")
        p_type = payload.get("type", "") if isinstance(payload, dict) else ""

        if top_type == "event_msg":
            if p_type == "task_started":
                return ("working", "task_started")
            if p_type == "task_complete":
                return ("completed", "task_complete")
            if p_type in self.ABORT_EVENT_TYPES:
                return ("idle", p_type)
            return None

        if top_type == "response_item":
            if p_type in self.ACTIVE_RESPONSE_TYPES:
                return ("working", p_type)
            return None

        return None
