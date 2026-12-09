"""
Xiaomi 17 Pro Max Rear Screen AI Companion — PC Monitor & LAN Server (v1.7.0)
-----------------------------------------------------------------------------
Monitors Antigravity (lifecycle hooks + AntigravityTranscriptWatcher across
antigravity / antigravity-ide / antigravity-cli) and OpenAI Codex
(~/.codex/sessions JSONL real-time tailing), aggregates multi-agent busy /
completed / needs_action / idle states, maintains an ordered full-text
multi-agent question queue (`pendingInteractions`), auto-clears pending
prompts immediately upon manual PC reply, delivers phone replies directly to
the exact desktop agent window/modal with post-send resume verification, and
pushes real-time WebSocket updates over the same Wi-Fi LAN (UDP port 18766).
"""

from __future__ import annotations

import asyncio
import hmac
import ipaddress
import json
import os
import socket
import sys
import time
import webbrowser
from collections import deque
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional, Set

from aiohttp import WSMsgType, web

from antigravity_watcher import AntigravityTranscriptWatcher
from codex_watcher import CodexSessionWatcher
import install_hooks
import reply_bridge

SERVER_VERSION = "1.7.1"
MAX_MESSAGE_CHARS = 16000
MAX_REPLY_TEXT_CHARS = 4000
MAX_OPTIONS_COUNT = 12
MAX_PENDING_QUEUE = 20
REPLY_VERIFY_TIMEOUT_SEC = 6.0
LAN_AUTH_TOKEN = os.environ.get("REAR_EYES_TOKEN", "").strip()
ALLOW_REMOTE_ADMIN = os.environ.get("REAR_EYES_ALLOW_REMOTE_ADMIN", "").strip() in ("1", "true", "yes")
ALLOWED_REPLY_SOURCES = {"", "antigravity", "codex"}

ROOT_DIR = Path(__file__).resolve().parent.parent
PC_DIR = Path(__file__).resolve().parent
WEB_DIR = PC_DIR / "web"
CONFIG_PATH = PC_DIR / "config.json"
APK_CANDIDATES = [
    ROOT_DIR / "dist" / "BackPeek-Xiaomi17ProMax.apk",
    ROOT_DIR / "dist" / "XiaomiRearEyes.apk",
    ROOT_DIR / "android" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk",
]

HTTP_PORT = int(os.environ.get("REAR_EYES_PORT", "18765"))
UDP_DISCOVERY_PORT = int(os.environ.get("REAR_EYES_UDP_PORT", "18766"))
DISCOVERY_MAGIC = "DISCOVER_XIAOMI_REAR_EYES"

DEFAULT_DISPLAY_CONFIG: Dict[str, Any] = {
    "offsetX": 0.0,            # -0.45 .. +0.45 (fraction of rear screen safe width)
    "offsetY": 0.0,            # -0.45 .. +0.45 (fraction of rear screen safe height)
    "scale": 1.0,              # 0.4 .. 1.8
    "eyeGap": 1.0,             # 0.6 .. 1.8
    "rotation": 0,             # 0, 90, 180, 270
    "brightness": 0.72,        # 0.15 .. 1.0
    "burnInShift": True,       # subtle OLED pixel drift
    "showAppLogo": True,       # show active Antigravity / Codex monochrome logo
    "logoX": 0.06,             # 0.0 .. 0.92 (normalized top-left X inside safe area)
    "logoY": 0.08,             # 0.0 .. 0.90 (normalized top-left Y inside safe area)
    "logoScale": 1.0,          # 0.5 .. 2.0
    "completedDurationSec": 7.0,
    "staleTimeoutSec": 420.0,
}

_FALLBACK_SESSION_IDS = {"", "default", "antigravity-default", "codex-default", "test", "override"}
_CODEX_IMMEDIATE_CLEAR_DETAILS = {
    "user_message",
    "user_input_resolved",
    "task_started",
    "turn_started",
    "reasoning",
    "agent_message",
    "message",
    "function_call_output",
    "custom_tool_call_output",
}
_CODEX_DELAYED_CLEAR_DETAILS = {
    "function_call",
    "custom_tool_call",
    "web_search_call",
    "local_shell_call",
}


def _is_virtual_or_bad_ip(ip: str) -> bool:
    if not ip or ip.startswith("127.") or ip.startswith("169.254.") or ip.startswith("0."):
        return True
    if ip.startswith("198.18.") or ip.startswith("198.19."):
        return True
    return False


def get_lan_ips() -> List[str]:
    ips: List[str] = []

    for target in ("223.5.5.5", "114.114.114.114", "192.168.1.1"):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.settimeout(0.2)
            s.connect((target, 80))
            ip = s.getsockname()[0]
            s.close()
            if not _is_virtual_or_bad_ip(ip) and ip not in ips:
                ips.append(ip)
        except Exception:
            pass

    try:
        for ip in socket.gethostbyname_ex(socket.gethostname())[2]:
            if not _is_virtual_or_bad_ip(ip) and ip not in ips:
                ips.append(ip)
    except Exception:
        pass

    def _rank(ip: str) -> int:
        if ip.startswith("192.168."):
            return 0
        if ip.startswith("10."):
            return 1
        if ip.startswith("172."):
            return 2
        return 3

    ips.sort(key=_rank)
    return ips or ["127.0.0.1"]


def find_apk_path() -> Optional[Path]:
    for cand in APK_CANDIDATES:
        if cand.exists() and cand.is_file():
            return cand
    return None


def _source_label(src: str) -> str:
    s = (src or "").lower().strip()
    if s == "antigravity":
        return "Antigravity"
    if s == "codex":
        return "Codex"
    return src or "AI"


def _content_sig(source: str, session_id: str, kind: str, content: str) -> str:
    kg = "q" if kind in ("question", "chat_question") else kind
    norm = " ".join((content or "").split())[:160]
    return f"{source}|{session_id}|{kg}|{norm}"


@dataclass
class ActiveSession:
    source: str
    session_id: str
    started_at: float
    updated_at: float
    detail: str = ""
    session_label: str = ""


class RearEyesServer:
    def __init__(self) -> None:
        self.config: Dict[str, Any] = self._load_config()
        self.mood: str = "idle"  # idle | working | completed | needs_action
        self.manual_override: Optional[str] = None
        self.manual_test_sources: List[str] = ["antigravity"]
        self.completed_sources: List[str] = []
        self.pending_interactions: List[Dict[str, Any]] = []
        self.interaction_seq: int = 0
        self.seq: int = 1
        self.active_sessions: Dict[str, ActiveSession] = {}
        self.last_source_seen: Dict[str, float] = {}
        self.event_log: Deque[Dict[str, Any]] = deque(maxlen=60)
        self.ws_clients: Dict[web.WebSocketResponse, Dict[str, Any]] = {}
        self._completed_task: Optional[asyncio.Task] = None
        self._pending_approval_tasks: Dict[str, asyncio.Task] = {}
        self._reply_verify_tasks: Dict[str, asyncio.Task] = {}
        self._session_labels: Dict[str, str] = {}
        self._recent_interaction_sigs: Dict[str, tuple[str, float]] = {}
        self._resolved_interactions: Dict[str, tuple[str, float]] = {}
        self._session_activity_seq: Dict[str, int] = {}
        self._session_activity_events: Dict[str, asyncio.Event] = {}
        self._clear_generation: int = 0
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._codex_watcher: Optional[CodexSessionWatcher] = None
        self._agy_watcher: Optional[AntigravityTranscriptWatcher] = None
        self._udp_transport: Optional[asyncio.DatagramTransport] = None
        self._broadcast_task: Optional[asyncio.Task] = None
        self._cleanup_task: Optional[asyncio.Task] = None

    @property
    def pending_interaction(self) -> Optional[Dict[str, Any]]:
        """Backward-compatible alias pointing to the head of pending_interactions."""
        return self.pending_interactions[0] if self.pending_interactions else None

    @pending_interaction.setter
    def pending_interaction(self, value: Optional[Dict[str, Any]]) -> None:
        if value is None:
            self.pending_interactions.clear()
        else:
            self.pending_interactions = [value]

    def _load_config(self) -> Dict[str, Any]:
        cfg = dict(DEFAULT_DISPLAY_CONFIG)
        if CONFIG_PATH.exists():
            try:
                loaded = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    cfg.update(loaded)
            except Exception:
                pass
        return cfg

    def _save_config(self) -> None:
        try:
            CONFIG_PATH.write_text(
                json.dumps(self.config, indent=2, ensure_ascii=False) + "\n",
                encoding="utf-8",
            )
        except Exception as exc:
            print(f"[Server] 保存配置失败: {exc}")

    def _log_event(self, source: str, event: str, session_id: str, detail: str = "") -> None:
        self.event_log.appendleft(
            {
                "time": time.strftime("%H:%M:%S"),
                "timestamp": round(time.time(), 3),
                "source": source,
                "event": event,
                "sessionId": (session_id or "")[:36],
                "detail": detail,
                "mood": self.mood,
            }
        )

    def _remember_session_label(self, source: str, session_id: str, session_label: str) -> str:
        key = f"{source}:{session_id}"
        clean = (session_label or "").strip()[:48]
        if clean:
            # Prefer a rich workspace name over generic 'IDE'/'CLI' tag when merging
            prev = self._session_labels.get(key, "")
            if prev and prev not in ("IDE", "CLI") and clean in ("IDE", "CLI"):
                merged = f"{prev} · {clean}" if clean not in prev else prev
                self._session_labels[key] = merged[:48]
            elif prev in ("IDE", "CLI") and clean not in ("IDE", "CLI"):
                self._session_labels[key] = f"{clean} · {prev}"[:48]
            else:
                self._session_labels[key] = clean
        return self._session_labels.get(key, "")

    def _bump_session_activity(self, source: str, session_id: str) -> None:
        key = f"{source}:{session_id}"
        self._session_activity_seq[key] = self._session_activity_seq.get(key, 0) + 1
        ev = self._session_activity_events.get(key)
        if ev is not None:
            ev.set()

    def _prune_tracking_maps(self, now_ts: float) -> None:
        if len(self._recent_interaction_sigs) > 64:
            self._recent_interaction_sigs = {
                k: v for k, v in self._recent_interaction_sigs.items() if (now_ts - v[1]) < 60.0
            }
        if len(self._resolved_interactions) > 128:
            self._resolved_interactions = {
                k: v for k, v in self._resolved_interactions.items() if (now_ts - v[1]) < 600.0
            }

    def _mark_resolved(self, interaction_id: str, reason: str, now_ts: Optional[float] = None) -> None:
        if not interaction_id:
            return
        ts = time.time() if now_ts is None else now_ts
        self._resolved_interactions[interaction_id] = (reason, ts)
        vt = self._reply_verify_tasks.pop(interaction_id, None)
        if vt and not vt.done():
            vt.cancel()

    def _clear_session_interactions(
        self,
        source: str,
        session_id: str,
        reason: str,
        kinds: Optional[Set[str]] = None,
        include_fallback_after_sec: Optional[float] = None,
        now_ts: Optional[float] = None,
    ) -> int:
        if not self.pending_interactions:
            return 0
        ts = time.time() if now_ts is None else now_ts
        kept: List[Dict[str, Any]] = []
        removed = 0
        for item in self.pending_interactions:
            p_src = item.get("source")
            p_sid = str(item.get("sessionId") or "")
            p_kind = str(item.get("kind") or "question")
            p_ts = float(item.get("timestamp") or 0.0)
            p_sim = bool(item.get("simulated", False))

            same_session = (p_src == source and p_sid == session_id)
            fallback_match = (
                include_fallback_after_sec is not None
                and not p_sim
                and p_src == source
                and p_sid in _FALLBACK_SESSION_IDS
                and (ts - p_ts) >= include_fallback_after_sec
            )
            kind_match = (kinds is None) or (p_kind in kinds)
            if (same_session or fallback_match) and kind_match:
                removed += 1
                self._mark_resolved(str(item.get("id") or ""), reason, ts)
            else:
                kept.append(item)
        if removed:
            self.pending_interactions = kept
        return removed

    def _recompute_mood(self, allow_keep_completed: bool = True) -> bool:
        if self.manual_override is not None:
            return False
        old = self.mood
        if self.pending_interactions:
            self._cancel_completed_timer()
            self.completed_sources = []
            self.mood = "needs_action"
        elif self.active_sessions:
            self._cancel_completed_timer()
            self.completed_sources = []
            self.mood = "working"
        elif allow_keep_completed and self.mood == "completed":
            pass
        else:
            self._cancel_completed_timer()
            self.completed_sources = []
            self.mood = "idle"
        return self.mood != old

    def _compute_active_source_instances(self) -> List[str]:
        """Return every concurrently active supported agent instance (preserving multiplicity)."""
        supported = {"antigravity", "codex"}
        sessions = [s for s in self.active_sessions.values() if s.source in supported]
        sessions.sort(key=lambda s: (0 if s.source == "antigravity" else 1, s.started_at))
        return [s.source for s in sessions]

    def _compute_display_sources(self) -> List[str]:
        supported = {"antigravity", "codex"}
        if self.mood == "idle":
            return []
        if self.mood == "needs_action":
            combined = self._compute_active_source_instances()
            tracked_keys = set(self.active_sessions.keys())
            for item in self.pending_interactions:
                src = str(item.get("source", "")).lower()
                if src in supported:
                    sid = str(item.get("sessionId", ""))
                    k = f"{src}:{sid}"
                    if k not in tracked_keys:
                        tracked_keys.add(k)
                        combined.append(src)
            combined.sort(key=lambda x: 0 if x == "antigravity" else 1)
            return combined
        if self.manual_override == "working":
            return [s for s in self.manual_test_sources if s in supported]
        if self.mood == "working":
            return self._compute_active_source_instances()
        if self.mood == "completed":
            return [s for s in self.completed_sources if s in supported]
        return []

    def build_state_message(self) -> Dict[str, Any]:
        active_instances = self._compute_active_source_instances()
        active_sources = sorted(set(active_instances))
        active_source_counts: Dict[str, int] = {}
        for src in active_instances:
            active_source_counts[src] = active_source_counts.get(src, 0) + 1
        display_sources = self._compute_display_sources()
        head = self.pending_interactions[0] if self.pending_interactions else None
        return {
            "type": "state",
            "mood": self.mood,
            "manualOverride": self.manual_override,
            "manualTestSources": self.manual_test_sources,
            "activeSources": active_sources,
            "activeSourceCounts": active_source_counts,
            "displaySources": display_sources,
            "pendingInteraction": head,
            "pendingInteractions": list(self.pending_interactions),
            "pendingCount": len(self.pending_interactions),
            "activeCount": len(self.active_sessions),
            "seq": self.seq,
            "timestamp": round(time.time(), 3),
            "config": self.config,
        }

    def build_dashboard_snapshot(self) -> Dict[str, Any]:
        lan_ips = get_lan_ips()
        apk = find_apk_path()
        phones = [
            meta
            for meta in self.ws_clients.values()
            if meta.get("role") != "dashboard"
        ]
        return {
            **self.build_state_message(),
            "serverVersion": SERVER_VERSION,
            "interactiveDesktop": reply_bridge._has_any_visible_windows(),
            "lanIp": lan_ips[0],
            "lanIps": lan_ips,
            "httpPort": HTTP_PORT,
            "udpPort": UDP_DISCOVERY_PORT,
            "apkAvailable": apk is not None,
            "apkName": apk.name if apk else None,
            "apkSizeMB": round(apk.stat().st_size / (1024 * 1024), 2) if apk else None,
            "hooksInstalled": self._check_hooks_installed(),
            "codexDirExists": (Path.home() / ".codex" / "sessions").exists(),
            "connectedPhones": phones,
            "connectedPhoneCount": len(phones),
            "lastSourceSeen": self.last_source_seen,
            "events": list(self.event_log),
        }

    @staticmethod
    def _check_hooks_installed() -> bool:
        try:
            if not install_hooks.HOOKS_PATH.exists():
                return False
            data = json.loads(install_hooks.HOOKS_PATH.read_text(encoding="utf-8"))
            return install_hooks.HOOK_KEY in data and data[install_hooks.HOOK_KEY].get("enabled", True)
        except Exception:
            return False

    def _cancel_completed_timer(self) -> None:
        if self._completed_task and not self._completed_task.done():
            self._completed_task.cancel()
        self._completed_task = None

    def _schedule_idle_after_completed(self) -> None:
        self._cancel_completed_timer()
        delay = float(self.config.get("completedDurationSec", 7.0))
        delay = max(1.5, min(60.0, delay))

        async def _return_to_idle():
            try:
                await asyncio.sleep(delay)
                if (
                    self.manual_override is None
                    and not self.active_sessions
                    and not self.pending_interactions
                    and self.mood == "completed"
                ):
                    self.mood = "idle"
                    self.completed_sources = []
                    self.seq += 1
                    self._log_event("system", "idle", "auto", f"庆祝结束({delay:.0f}s)")
                    await self.broadcast_state()
            except asyncio.CancelledError:
                pass

        self._completed_task = asyncio.create_task(_return_to_idle())

    def _enqueue_interaction_sync(
        self,
        source: str,
        content: str,
        title: str = "",
        kind: str = "question",
        options: Optional[List[str]] = None,
        session_id: str = "default",
        session_label: str = "",
        interactive_modal: bool = False,
        command_approval: bool = False,
        simulated: bool = False,
    ) -> tuple[Dict[str, Any], bool]:
        """Insert or deduplicate an interaction inside self.pending_interactions. Returns (item, is_changed)."""
        src = (source or "antigravity").lower().strip()
        src_label = _source_label(src)
        sid = (session_id or f"{src}-default").strip()
        label = self._remember_session_label(src, sid, session_label)
        clean_content = (content or "").strip()[:MAX_MESSAGE_CHARS]
        now_ts = time.time()
        self._prune_tracking_maps(now_ts)

        clean_opts = [str(o).strip() for o in (options or []) if str(o).strip()][:MAX_OPTIONS_COUNT]
        if not clean_opts:
            clean_opts = reply_bridge.extract_quick_options(clean_content)

        sig = _content_sig(src, sid, kind, clean_content)

        # 1) Already active in queue with same signature? Update only if fuller text arrived!
        for existing in self.pending_interactions:
            ex_sig = _content_sig(
                str(existing.get("source") or ""),
                str(existing.get("sessionId") or ""),
                str(existing.get("kind") or "question"),
                str(existing.get("content") or ""),
            )
            if ex_sig == sig:
                updated = False
                if len(clean_content) > len(str(existing.get("content") or "")):
                    existing["content"] = clean_content
                    updated = True
                if len(clean_opts) > len(existing.get("options") or []):
                    existing["options"] = clean_opts
                    updated = True
                if label and not existing.get("sessionLabel"):
                    existing["sessionLabel"] = label
                    updated = True
                if interactive_modal and not existing.get("interactiveModal"):
                    existing["interactiveModal"] = True
                    updated = True
                self._recent_interaction_sigs[sig] = (str(existing["id"]), now_ts)
                return existing, updated

        # 2) Recently arrived & already resolved within 8s (e.g. duplicate watcher/hook arrival AFTER PC reply)?
        prev_sig = self._recent_interaction_sigs.get(sig)
        if prev_sig and (now_ts - prev_sig[1]) < 8.0:
            prev_id = prev_sig[0]
            if prev_id in self._resolved_interactions and not simulated:
                # Duplicate from dual listener arriving after user already resolved the prompt!
                return {"id": prev_id, "dedupSkipped": True}, False

        self.interaction_seq += 1
        default_title = f"{src_label}{' · ' + label if label else ''} 需要你的操作或回复"
        interaction: Dict[str, Any] = {
            "id": f"int-{self.interaction_seq}-{int(now_ts)}",
            "source": src,
            "sessionId": sid,
            "sessionLabel": label,
            "kind": kind,
            "interactiveModal": bool(interactive_modal),
            "commandApproval": bool(command_approval),
            "title": (title or default_title).strip(),
            "content": clean_content,
            "options": clean_opts,
            "time": time.strftime("%H:%M:%S"),
            "timestamp": round(now_ts, 3),
            "simulated": bool(simulated),
            "retryHint": "",
            "suppressVibrate": False,
        }

        # Replace any older prompt from the EXACT same non-simulated (source, sessionId)
        # while strictly keeping ALL concurrent prompts from other agents/conversations!
        replaced = False
        if not simulated:
            for idx, existing in enumerate(self.pending_interactions):
                if (
                    existing.get("source") == src
                    and existing.get("sessionId") == sid
                    and not existing.get("simulated", False)
                ):
                    self._mark_resolved(str(existing.get("id") or ""), "superseded", now_ts)
                    self.pending_interactions[idx] = interaction
                    replaced = True
                    break
        if not replaced:
            self.pending_interactions.append(interaction)
            if len(self.pending_interactions) > MAX_PENDING_QUEUE:
                dropped = self.pending_interactions.pop(0)
                self._mark_resolved(str(dropped.get("id") or ""), "queue_overflow", now_ts)

        self._recent_interaction_sigs[sig] = (interaction["id"], now_ts)
        return interaction, True

    async def set_pending_interaction(
        self,
        source: str,
        content: str,
        title: str = "",
        kind: str = "question",
        options: Optional[List[str]] = None,
        session_id: str = "default",
        session_label: str = "",
        interactive_modal: bool = False,
        command_approval: bool = False,
        simulated: bool = False,
        switch_mood_to_attention: bool = True,
    ) -> Dict[str, Any]:
        item, changed = self._enqueue_interaction_sync(
            source=source,
            content=content,
            title=title,
            kind=kind,
            options=options,
            session_id=session_id,
            session_label=session_label,
            interactive_modal=interactive_modal,
            command_approval=command_approval,
            simulated=simulated,
        )
        if item.get("dedupSkipped"):
            return item
        if switch_mood_to_attention and self.manual_override is None and self.pending_interactions:
            self._cancel_completed_timer()
            self.completed_sources = []
            if self.mood != "needs_action":
                self.mood = "needs_action"
                changed = True
        if changed:
            self.seq += 1
            self._log_event(
                item["source"],
                "needs_action",
                item["sessionId"],
                f"{item['title']} (队列 {len(self.pending_interactions)})",
            )
            await self.broadcast_state()
        return item

    async def schedule_pending_approval(self, data: Dict[str, Any]) -> None:
        """Schedule a delayed approval prompt (canceled silently if the tool finishes quickly)."""
        src = str(data.get("source") or "antigravity").lower().strip()
        sid = str(data.get("sessionId") or f"{src}-default")
        slabel = str(data.get("sessionLabel") or "")
        key = f"{src}:{sid}"
        delay = float(data.get("delaySec", 2.2))
        delay = max(0.5, min(15.0, delay))

        prev_task = self._pending_approval_tasks.pop(key, None)
        if prev_task and not prev_task.done():
            prev_task.cancel()

        async def _fire_if_still_waiting():
            try:
                await asyncio.sleep(delay)
                self._pending_approval_tasks.pop(key, None)
                await self.set_pending_interaction(
                    source=src,
                    content=str(data.get("content") or "等待您在电脑端确认授权"),
                    title=str(data.get("title") or "Antigravity 等待手动授权"),
                    kind=str(data.get("kind") or "approval"),
                    options=data.get("options") if isinstance(data.get("options"), list) else None,
                    session_id=sid,
                    session_label=slabel,
                    interactive_modal=bool(data.get("interactiveModal", True)),
                    command_approval=bool(data.get("commandApproval", False)),
                    switch_mood_to_attention=True,
                )
            except asyncio.CancelledError:
                pass

        self._pending_approval_tasks[key] = asyncio.create_task(_fire_if_still_waiting())

    async def resolve_pending_tool(self, source: str, session_id: str, reason: str = "tool_done") -> None:
        src = (source or "antigravity").lower().strip()
        sid = session_id or f"{src}-default"
        key = f"{src}:{sid}"
        self._bump_session_activity(src, sid)

        task = self._pending_approval_tasks.pop(key, None)
        if task and not task.done():
            task.cancel()

        include_fb = 1.0 if reason in ("user_input", "question_answered") else None
        removed = self._clear_session_interactions(
            src,
            sid,
            reason=f"pc_{reason}",
            kinds=None,
            include_fallback_after_sec=include_fb,
        )
        if removed:
            self._recompute_mood(allow_keep_completed=False)
            self.seq += 1
            self._log_event(src, "resolved", sid, f"电脑端已响应({reason})，自动清除 {removed} 条待回复")
            await self.broadcast_state()

    def thread_safe_interaction(self, data: Dict[str, Any]) -> None:
        if self._loop and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(
                self.set_pending_interaction(
                    source=str(data.get("source") or "antigravity"),
                    content=str(data.get("content") or ""),
                    title=str(data.get("title") or ""),
                    kind=str(data.get("kind") or "question"),
                    options=data.get("options") if isinstance(data.get("options"), list) else None,
                    session_id=str(data.get("sessionId") or "default"),
                    session_label=str(data.get("sessionLabel") or ""),
                    interactive_modal=bool(data.get("interactiveModal", False)),
                    command_approval=bool(data.get("commandApproval", False)),
                    simulated=bool(data.get("simulated", False)),
                    switch_mood_to_attention=True,
                ),
                self._loop,
            )

    def thread_safe_pending_approval(self, data: Dict[str, Any]) -> None:
        if self._loop and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(
                self.schedule_pending_approval(data),
                self._loop,
            )

    def thread_safe_tool_resolved(self, source: str, session_id: str, reason: str = "tool_done") -> None:
        if self._loop and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(
                self.resolve_pending_tool(source, session_id, reason),
                self._loop,
            )

    async def dismiss_pending_interaction(self, interaction_id: Optional[str] = None) -> None:
        if not self.pending_interactions:
            return
        now_ts = time.time()
        if interaction_id:
            before = len(self.pending_interactions)
            self.pending_interactions = [
                item for item in self.pending_interactions if item.get("id") != interaction_id
            ]
            if len(self.pending_interactions) == before:
                return
            self._mark_resolved(interaction_id, "user_dismissed", now_ts)
        else:
            # Dismiss head item when no specific id provided
            head = self.pending_interactions.pop(0)
            self._mark_resolved(str(head.get("id") or ""), "user_dismissed", now_ts)

        self._recompute_mood(allow_keep_completed=False)
        self.seq += 1
        self._log_event("manual", "dismiss", interaction_id or "head", f"已忽略，剩余 {len(self.pending_interactions)} 条")
        await self.broadcast_state()

    async def broadcast_reply_ack(self, ack_payload: Dict[str, Any]) -> None:
        msg = json.dumps({"type": "reply_ack", **ack_payload}, ensure_ascii=False)
        dead: List[web.WebSocketResponse] = []
        for ws in list(self.ws_clients.keys()):
            try:
                await ws.send_str(msg)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.ws_clients.pop(ws, None)

    def _schedule_reply_verification(
        self,
        item: Dict[str, Any],
        before_seq: int,
        timeout_sec: float = REPLY_VERIFY_TIMEOUT_SEC,
    ) -> None:
        item_id = str(item.get("id") or "")
        src = str(item.get("source") or "antigravity")
        sid = str(item.get("sessionId") or "")
        key = f"{src}:{sid}"
        src_label = _source_label(src)
        gen = self._clear_generation

        prev = self._reply_verify_tasks.pop(item_id, None)
        if prev and not prev.done():
            prev.cancel()

        async def _watch():
            try:
                deadline = time.monotonic() + timeout_sec
                while True:
                    if self._clear_generation != gen:
                        return
                    if self._session_activity_seq.get(key, 0) > before_seq:
                        self._mark_resolved(item_id, "phone_verified")
                        self._log_event(src, "reply_verified", sid, "智能体已收到手机回复并继续思考")
                        await self.broadcast_reply_ack(
                            {
                                "ok": True,
                                "delivered": True,
                                "verified": True,
                                "verifying": False,
                                "needsRetry": False,
                                "interactionId": item_id,
                                "source": src,
                                "message": f"✓ {src_label} 已收到回复并开始思考",
                            }
                        )
                        await self.broadcast_dashboard_only()
                        return
                    rem = deadline - time.monotonic()
                    if rem <= 0:
                        break
                    ev = self._session_activity_events.get(key)
                    if ev is None:
                        ev = asyncio.Event()
                        self._session_activity_events[key] = ev
                    ev.clear()
                    # Re-check right after clear to avoid missed wakeup
                    if self._session_activity_seq.get(key, 0) > before_seq:
                        continue
                    try:
                        await asyncio.wait_for(ev.wait(), timeout=min(rem, 0.75))
                    except asyncio.TimeoutError:
                        pass

                # Timeout: agent did NOT emit any resume event within timeout_sec.
                if self._clear_generation != gen or item_id in self._resolved_interactions:
                    return
                already_has_session = any(
                    x.get("source") == src and x.get("sessionId") == sid
                    for x in self.pending_interactions
                )
                if not already_has_session:
                    restored = dict(item)
                    restored["retryHint"] = (
                        f"已投递至 {src_label} 窗口，但 {timeout_sec:.0f} 秒内暂未检测到智能体恢复思考"
                        "（可能焦点未落在输入框或需再按一次回车）。可点「补按回车」或「重新发送」。"
                    )
                    restored["suppressVibrate"] = True
                    self.pending_interactions.insert(0, restored)
                    self._recompute_mood(allow_keep_completed=False)
                    self.seq += 1
                    self._log_event(src, "reply_unverified", sid, "暂未检测到智能体恢复，已保留重试入口")
                    await self.broadcast_state()

                await self.broadcast_reply_ack(
                    {
                        "ok": True,
                        "delivered": True,
                        "verified": False,
                        "verifying": False,
                        "needsRetry": True,
                        "interactionId": item_id,
                        "source": src,
                        "message": f"⚠ 已投递给 {src_label}，但暂未检测到恢复思考，可点「补按回车」或「重新发送」",
                    }
                )
            except asyncio.CancelledError:
                pass
            finally:
                if self._reply_verify_tasks.get(item_id) is asyncio.current_task():
                    self._reply_verify_tasks.pop(item_id, None)

        self._reply_verify_tasks[item_id] = asyncio.create_task(_watch())

    async def handle_user_reply(
        self,
        source: str,
        text: str,
        interaction_id: Optional[str] = None,
        auto_submit: bool = True,
        option_index: Optional[int] = None,
        press_enter_only: bool = False,
        verify_timeout_sec: float = REPLY_VERIFY_TIMEOUT_SEC,
    ) -> Dict[str, Any]:
        # 1) Never inject duplicate keystrokes if the question was ALREADY answered on PC!
        if interaction_id and interaction_id in self._resolved_interactions:
            reason, _ = self._resolved_interactions[interaction_id]
            if reason != "user_dismissed":
                msg = "该问题已回复完成，为避免打断智能体思考已自动跳过重复发送"
                self._log_event("phone_reply", source or "system", interaction_id, f"跳过重复投递({reason})")
                await self.broadcast_state()
                return {
                    "ok": True,
                    "delivered": False,
                    "verified": True,
                    "verifying": False,
                    "alreadyResolved": True,
                    "needsRetry": False,
                    "clipboardCopied": False,
                    "interactionId": interaction_id,
                    "method": "skipped_already_resolved",
                    "message": msg,
                }

        # 2) Locate matching interaction in queue (if replying to a tracked prompt)
        target_item: Optional[Dict[str, Any]] = None
        if interaction_id:
            for item in self.pending_interactions:
                if item.get("id") == interaction_id:
                    target_item = item
                    break

        target_src = source
        if not target_src and target_item:
            target_src = str(target_item.get("source") or "antigravity")
        elif not target_src and self.pending_interaction:
            target_src = str(self.pending_interaction.get("source") or "antigravity")
        target_src = (target_src or "antigravity").lower().strip()
        if target_src not in ALLOWED_REPLY_SOURCES:
            return {
                "ok": False,
                "delivered": False,
                "verified": False,
                "verifying": False,
                "alreadyResolved": False,
                "needsRetry": False,
                "clipboardCopied": False,
                "interactionId": interaction_id,
                "method": "invalid_source",
                "message": f"不支持的目标智能体类型: {target_src}",
            }
        if len(text or "") > MAX_REPLY_TEXT_CHARS:
            return {
                "ok": False,
                "delivered": False,
                "verified": False,
                "verifying": False,
                "alreadyResolved": False,
                "needsRetry": False,
                "clipboardCopied": False,
                "interactionId": interaction_id,
                "method": "payload_too_large",
                "message": f"回复内容超过最大长度限制（{MAX_REPLY_TEXT_CHARS} 字符）",
            }

        target_sid = str(target_item.get("sessionId") or "") if target_item else ""
        target_label = str(target_item.get("sessionLabel") or "") if target_item else ""
        target_kind = str(target_item.get("kind") or "chat_question") if target_item else "chat_question"
        target_modal = bool(target_item.get("interactiveModal", False)) if target_item else False
        is_simulated = bool(target_item.get("simulated", False)) if target_item else False
        is_cmd_approval = bool(target_item.get("commandApproval", False)) if target_item else False

        # 3) Safety guard: never auto-bypass elevated OS sandbox-bypass permission dialogs
        if is_cmd_approval:
            msg = "沙盒外命令授权涉及系统安全，请在电脑端弹窗直接点击「允许」或「拒绝」"
            return {
                "ok": False,
                "delivered": False,
                "verified": False,
                "verifying": False,
                "alreadyResolved": False,
                "commandApproval": True,
                "needsRetry": False,
                "clipboardCopied": False,
                "interactionId": interaction_id,
                "method": "manual_approval_required",
                "message": msg,
            }

        # Record session activity seq BEFORE delivery so fast agent responses aren't missed
        session_key = f"{target_src}:{target_sid}" if target_sid else ""
        before_seq = self._session_activity_seq.get(session_key, 0) if session_key else 0

        res = await asyncio.to_thread(
            reply_bridge.deliver_reply_to_desktop,
            target_src,
            text,
            auto_submit,
            kind=target_kind,
            interactive_modal=target_modal,
            option_index=option_index,
            session_label=target_label,
            press_enter_only=press_enter_only,
        )

        # Normalize return value (supports DeliveryResult or legacy (bool, str) tuple in mocks)
        if hasattr(res, "delivered"):
            delivered = bool(res.delivered)
            clip_ok = bool(res.clipboard_copied)
            method = str(res.method)
            msg = str(res.message)
        else:
            ok_legacy, msg = res  # type: ignore
            delivered = bool(ok_legacy)
            clip_ok = bool(ok_legacy)
            method = "legacy"

        preview = "[补按回车]" if press_enter_only else (text or "").strip()[:48]
        self._log_event("phone_reply", target_src, interaction_id or "manual", f"{preview} -> ({method}) {msg}")

        # 4) Delivery failed (e.g. window not found or failed foreground lock): KEEP in queue for retry!
        if not delivered:
            if target_item is not None:
                target_item["retryHint"] = msg
                target_item["suppressVibrate"] = True
                self.seq += 1
                await self.broadcast_state()
            else:
                await self.broadcast_dashboard_only()
            return {
                "ok": False,
                "delivered": False,
                "verified": False,
                "verifying": False,
                "alreadyResolved": False,
                "needsRetry": True,
                "clipboardCopied": clip_ok,
                "interactionId": interaction_id,
                "source": target_src,
                "method": method,
                "message": msg,
            }

        # 5) Delivered to the verified target desktop window!
        if target_item is not None:
            self.pending_interactions = [
                item for item in self.pending_interactions if item.get("id") != target_item.get("id")
            ]

        self._recompute_mood(allow_keep_completed=False)
        self.seq += 1
        await self.broadcast_state()

        # Check whether the session ALREADY emitted a resume event during delivery
        already_resumed = bool(session_key) and (self._session_activity_seq.get(session_key, 0) > before_seq)
        can_verify = (
            target_item is not None
            and not is_simulated
            and auto_submit
            and target_sid not in _FALLBACK_SESSION_IDS
            and verify_timeout_sec > 0
        )
        if already_resumed or not can_verify:
            if target_item is not None:
                self._mark_resolved(str(target_item.get("id") or ""), "phone_delivered")
            final_msg = f"✓ {msg} · 智能体已继续思考" if already_resumed else msg
            return {
                "ok": True,
                "delivered": True,
                "verified": True,
                "verifying": False,
                "alreadyResolved": False,
                "needsRetry": False,
                "clipboardCopied": clip_ok,
                "interactionId": interaction_id,
                "source": target_src,
                "method": method,
                "message": final_msg,
            }

        # Launch non-blocking post-send liveness check so an agent NEVER stays silently stuck waiting
        self._schedule_reply_verification(target_item, before_seq, timeout_sec=verify_timeout_sec)
        return {
            "ok": True,
            "delivered": True,
            "verified": False,
            "verifying": True,
            "alreadyResolved": False,
            "needsRetry": False,
            "clipboardCopied": clip_ok,
            "interactionId": interaction_id,
            "source": target_src,
            "method": method,
            "message": f"{msg}，正在确认智能体恢复思考…",
        }

    async def handle_agent_event(
        self,
        source: str,
        event: str,
        session_id: str,
        detail: str = "",
        message: str = "",
        options: Optional[List[str]] = None,
        session_label: str = "",
        interactive_modal: bool = False,
        kind: str = "question",
    ) -> None:
        now = time.time()
        source = (source or "unknown").lower().strip()
        event = (event or "").lower().strip()
        session_id = session_id or f"{source}-default"
        key = f"{source}:{session_id}"
        self.last_source_seen[source] = now
        label = self._remember_session_label(source, session_id, session_label)

        if event == "needs_action":
            is_cmd_app = kind == "approval" and detail in (
                "exec_approval_request",
                "apply_patch_approval_request",
                "approval_request",
            )
            title_suffix = "等待手动授权执行" if kind == "approval" else "正在等待你的选择"
            lbl_part = f" · {label}" if label else ""
            await self.set_pending_interaction(
                source=source,
                content=message or detail or "智能体正在等待你的输入",
                title=f"{_source_label(source)}{lbl_part} {title_suffix}",
                kind=kind,
                options=options,
                session_id=session_id,
                session_label=label,
                interactive_modal=interactive_modal or (kind == "question"),
                command_approval=is_cmd_app,
                switch_mood_to_attention=True,
            )
            return

        prev_display_sources = self._compute_display_sources()
        changed = False
        dl = (detail or "").lower().strip()

        if event in ("working", "busy", "start", "running"):
            existing = self.active_sessions.get(key)
            if existing:
                existing.updated_at = now
                existing.detail = detail
                if label:
                    existing.session_label = label
            else:
                self.active_sessions[key] = ActiveSession(
                    source=source,
                    session_id=session_id,
                    started_at=now,
                    updated_at=now,
                    detail=detail,
                    session_label=label,
                )

            if dl != "bootstrap_active":
                self._bump_session_activity(source, session_id)

            # Cancel delayed approval timer unless a clearly unrelated parallel tool finished
            is_parallel_unrelated_agy = (
                source == "antigravity"
                and dl.startswith("posttooluse:")
                and not any(k in dl for k in ("run_command", "write_file", "edit_file", "question", "user_input", "ask"))
            )
            is_parallel_codex = (source == "codex" and dl == "parallel_tool_output")
            if not is_parallel_unrelated_agy and not is_parallel_codex:
                ap_task = self._pending_approval_tasks.pop(key, None)
                if ap_task and not ap_task.done():
                    ap_task.cancel()

            # Clear pending interactions immediately when PC manual reply / resume occurs!
            if self.pending_interactions and dl != "bootstrap_active":
                if source == "codex":
                    if dl in _CODEX_IMMEDIATE_CLEAR_DETAILS:
                        inc_fb = 1.0 if dl in ("user_message", "task_started", "turn_started") else None
                        if self._clear_session_interactions(
                            source, session_id, f"codex_{dl}", include_fallback_after_sec=inc_fb, now_ts=now
                        ):
                            changed = True
                    elif dl in _CODEX_DELAYED_CLEAR_DETAILS:
                        # Small 0.6s guard against same-millisecond parallel tool batch lines with request_user_input
                        kept: List[Dict[str, Any]] = []
                        for item in self.pending_interactions:
                            p_ts = float(item.get("timestamp") or 0.0)
                            if (
                                item.get("source") == "codex"
                                and item.get("sessionId") == session_id
                                and (now - p_ts) >= 0.6
                            ):
                                self._mark_resolved(str(item.get("id") or ""), f"codex_{dl}", now)
                                changed = True
                            else:
                                kept.append(item)
                        self.pending_interactions = kept
                elif source == "antigravity":
                    # 1) Invocation start/end or explicit user_input clears ALL prompt types for this session
                    if dl in ("preinvocation", "postinvocation", "user_input"):
                        if self._clear_session_interactions(
                            source,
                            session_id,
                            f"agy_{dl}",
                            include_fallback_after_sec=1.2 if dl in ("preinvocation", "user_input") else None,
                            now_ts=now,
                        ):
                            changed = True
                    # 2) PostToolUse for ask_question / user_input clears questions immediately
                    elif any(k in dl for k in ("question", "user_input", "ask_")):
                        if self._clear_session_interactions(source, session_id, f"agy_{dl}", now_ts=now):
                            changed = True
                    # 3) PostToolUse for run_command / write_file / edit_file clears approval (and any chat_question)
                    elif any(k in dl for k in ("run_command", "write_file", "edit_file")):
                        if self._clear_session_interactions(
                            source, session_id, f"agy_{dl}", kinds={"approval", "chat_question"}, now_ts=now
                        ):
                            changed = True
                    # 4) Plain 'posttooluse' (without tool name) clears session prompt after brief 0.4s guard
                    elif dl == "posttooluse":
                        kept = []
                        for item in self.pending_interactions:
                            p_ts = float(item.get("timestamp") or 0.0)
                            if (
                                item.get("source") == "antigravity"
                                and item.get("sessionId") == session_id
                                and (now - p_ts) >= 0.4
                            ):
                                self._mark_resolved(str(item.get("id") or ""), "agy_posttooluse", now)
                                changed = True
                            else:
                                kept.append(item)
                        self.pending_interactions = kept
                    # 5) Any other PostToolUse:* proves an end-of-turn chat_question was already answered!
                    elif dl.startswith("posttooluse:"):
                        if self._clear_session_interactions(
                            source, session_id, f"agy_{dl}", kinds={"chat_question"}, now_ts=now
                        ):
                            changed = True
                else:
                    # Generic external agent resuming work clears its own session prompts
                    if self._clear_session_interactions(source, session_id, f"ext_{dl or 'working'}", now_ts=now):
                        changed = True

            if self._recompute_mood(allow_keep_completed=False):
                changed = True

        elif event in ("completed", "done", "finish", "finished"):
            self.active_sessions.pop(key, None)
            self._bump_session_activity(source, session_id)
            ap_task = self._pending_approval_tasks.pop(key, None)
            if ap_task and not ap_task.done():
                ap_task.cancel()

            clean_msg = (message or "").strip()[:MAX_MESSAGE_CHARS]
            needs_human = bool(clean_msg) and reply_bridge.detect_needs_human_action(clean_msg)
            if needs_human:
                lbl_part = f" · {label}" if label else ""
                item, item_changed = self._enqueue_interaction_sync(
                    source=source,
                    content=clean_msg,
                    title=f"{_source_label(source)}{lbl_part} 需要你的确认或回复",
                    kind="chat_question",
                    options=options or reply_bridge.extract_quick_options(clean_msg),
                    session_id=session_id,
                    session_label=label,
                    interactive_modal=False,
                    command_approval=False,
                    simulated=False,
                )
                if item_changed and not item.get("dedupSkipped"):
                    changed = True
            else:
                # CRITICAL FIX: Clear ALL prior pending interactions (both approval AND question!)
                # for this session when it completes cleanly without asking a new question!
                if self._clear_session_interactions(source, session_id, "turn_completed", now_ts=now):
                    changed = True

            if self.manual_override is None:
                if self.pending_interactions:
                    self._cancel_completed_timer()
                    self.completed_sources = []
                    if self.mood != "needs_action":
                        self.mood = "needs_action"
                        changed = True
                elif self.active_sessions:
                    if self.mood != "working":
                        self.mood = "working"
                        changed = True
                else:
                    self.mood = "completed"
                    self.completed_sources = [source] if source in ("antigravity", "codex") else []
                    changed = True
                    self._schedule_idle_after_completed()

        elif event in ("idle", "cancel", "canceled", "aborted"):
            self.active_sessions.pop(key, None)
            self._bump_session_activity(source, session_id)
            ap_task = self._pending_approval_tasks.pop(key, None)
            if ap_task and not ap_task.done():
                ap_task.cancel()
            if self._clear_session_interactions(source, session_id, f"session_{event}", now_ts=now):
                changed = True
            # Properly transition to needs_action (if another agent waits), working (if another runs), or idle!
            if self._recompute_mood(allow_keep_completed=False):
                changed = True

        if self._compute_display_sources() != prev_display_sources:
            changed = True

        self._log_event(source, event, session_id, detail)

        if changed:
            self.seq += 1
            await self.broadcast_state()
        else:
            await self.broadcast_dashboard_only()

    def thread_safe_event(
        self,
        source: str,
        event: str,
        session_id: str,
        detail: str = "",
        message: str = "",
        options: Optional[List[str]] = None,
        session_label: str = "",
        interactive_modal: bool = False,
        kind: str = "question",
    ) -> None:
        if self._loop and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(
                self.handle_agent_event(
                    source,
                    event,
                    session_id,
                    detail,
                    message,
                    options,
                    session_label=session_label,
                    interactive_modal=interactive_modal,
                    kind=kind,
                ),
                self._loop,
            )

    def _cancel_all_verify_tasks(self) -> None:
        for t in list(self._reply_verify_tasks.values()):
            if not t.done():
                t.cancel()
        self._reply_verify_tasks.clear()

    async def set_manual_override(
        self,
        mood: str,
        source: Optional[str] = None,
        sources: Optional[List[str]] = None,
    ) -> None:
        supported = {"antigravity", "codex"}
        if isinstance(sources, list):
            clean_list = [str(x).lower().strip() for x in sources if str(x).lower().strip() in supported]
            if clean_list:
                self.manual_test_sources = clean_list[:6]
        elif source is not None:
            s = source.lower().strip()
            if s == "both":
                self.manual_test_sources = ["antigravity", "codex"]
            elif s == "agy2":
                self.manual_test_sources = ["antigravity", "antigravity"]
            elif s == "codex2":
                self.manual_test_sources = ["codex", "codex"]
            elif s == "multi":
                self.manual_test_sources = ["antigravity", "antigravity", "codex"]
            elif s in supported:
                self.manual_test_sources = [s]

        mood = mood.lower().strip()
        if mood in ("auto", "none", ""):
            self.manual_override = None
            self._clear_generation += 1
            self._cancel_all_verify_tasks()
            self.pending_interactions.clear()
            self._cancel_completed_timer()
            self.completed_sources = []
            self.mood = "working" if self.active_sessions else "idle"
            self._log_event("manual", "auto", "override", "恢复自动监控")
        elif mood in ("idle", "working", "completed"):
            self._clear_generation += 1
            self._cancel_all_verify_tasks()
            self.pending_interactions.clear()
            if mood == "completed":
                self.manual_override = None
                self.mood = "completed"
                self.completed_sources = list(self.manual_test_sources)
                self._schedule_idle_after_completed()
                self._log_event("manual", "completed", "test", f"手动触发完成动效 ({'+'.join(self.completed_sources)})")
            else:
                self.manual_override = mood
                self._cancel_completed_timer()
                self.completed_sources = []
                self.mood = mood
                self._log_event("manual", mood, "override", f"手动锁定为 {mood} ({'+'.join(self.manual_test_sources)})")
        else:
            return
        self.seq += 1
        await self.broadcast_state()

    async def update_config(self, patch: Dict[str, Any]) -> None:
        allowed_float = {
            "offsetX": (-0.45, 0.45),
            "offsetY": (-0.45, 0.45),
            "scale": (0.35, 2.0),
            "eyeGap": (0.55, 2.0),
            "brightness": (0.12, 1.0),
            "logoX": (0.0, 0.92),
            "logoY": (0.0, 0.90),
            "logoScale": (0.45, 2.2),
            "completedDurationSec": (1.5, 60.0),
            "staleTimeoutSec": (60.0, 3600.0),
        }
        changed = False
        for k, (lo, hi) in allowed_float.items():
            if k in patch:
                try:
                    val = max(lo, min(hi, float(patch[k])))
                    if self.config.get(k) != val:
                        self.config[k] = round(val, 4)
                        changed = True
                except (ValueError, TypeError):
                    pass

        if "rotation" in patch:
            try:
                rot = int(patch["rotation"]) % 360
                if rot in (0, 90, 180, 270) and self.config.get("rotation") != rot:
                    self.config["rotation"] = rot
                    changed = True
            except (ValueError, TypeError):
                pass

        for bool_key in ("burnInShift", "showAppLogo"):
            if bool_key in patch:
                b = bool(patch[bool_key])
                if self.config.get(bool_key) != b:
                    self.config[bool_key] = b
                    changed = True

        if changed:
            self._save_config()
            self.seq += 1
            await self.broadcast_state()

    async def broadcast_state(self) -> None:
        phone_payload = json.dumps(self.build_state_message(), ensure_ascii=False)
        dash_payload = json.dumps(
            {"type": "dashboard", "data": self.build_dashboard_snapshot()},
            ensure_ascii=False,
        )
        dead: List[web.WebSocketResponse] = []
        for ws, meta in list(self.ws_clients.items()):
            try:
                if meta.get("role") == "dashboard":
                    await ws.send_str(dash_payload)
                else:
                    await ws.send_str(phone_payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.ws_clients.pop(ws, None)

    async def broadcast_dashboard_only(self) -> None:
        dash_payload = json.dumps(
            {"type": "dashboard", "data": self.build_dashboard_snapshot()},
            ensure_ascii=False,
        )
        dead: List[web.WebSocketResponse] = []
        for ws, meta in list(self.ws_clients.items()):
            if meta.get("role") != "dashboard":
                continue
            try:
                await ws.send_str(dash_payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.ws_clients.pop(ws, None)

    async def _cleanup_stale_loop(self) -> None:
        while True:
            await asyncio.sleep(15)
            timeout = float(self.config.get("staleTimeoutSec", 420.0))
            now = time.time()
            self._prune_tracking_maps(now)
            stale_keys = [
                k for k, s in self.active_sessions.items() if now - s.updated_at > timeout
            ]
            if stale_keys:
                for k in stale_keys:
                    s = self.active_sessions.pop(k)
                    self._log_event(s.source, "stale_timeout", s.session_id, "超时自动清理")
                if self._recompute_mood(allow_keep_completed=True):
                    self.seq += 1
                    await self.broadcast_state()
                else:
                    await self.broadcast_dashboard_only()

    async def _start_udp_discovery(self) -> None:
        loop = asyncio.get_running_loop()

        class _DiscoveryProtocol(asyncio.DatagramProtocol):
            def connection_made(self, transport):
                self.transport = transport

            def datagram_received(self, data: bytes, addr):
                try:
                    msg = data.decode("utf-8", errors="ignore").strip()
                except Exception:
                    return
                if DISCOVERY_MAGIC in msg:
                    reply = json.dumps(
                        {
                            "service": "xiaomi-rear-eyes",
                            "ip": get_lan_ips()[0],
                            "port": HTTP_PORT,
                            "host": socket.gethostname(),
                        },
                        ensure_ascii=False,
                    ).encode("utf-8")
                    try:
                        self.transport.sendto(reply, addr)
                    except Exception:
                        pass

        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            sock.bind(("0.0.0.0", UDP_DISCOVERY_PORT))
            sock.setblocking(False)
            transport, _ = await loop.create_datagram_endpoint(
                _DiscoveryProtocol, sock=sock
            )
            self._udp_transport = transport
            self._broadcast_task = asyncio.create_task(self._udp_beacon_loop())
        except Exception as exc:
            print(f"[UDP] 局域网自动发现启动失败（不影响手动IP连接）: {exc}")

    async def _udp_beacon_loop(self) -> None:
        while True:
            await asyncio.sleep(2.5)
            if not self._udp_transport:
                continue
            lan_ip = get_lan_ips()[0]
            beacon = json.dumps(
                {
                    "service": "xiaomi-rear-eyes",
                    "ip": lan_ip,
                    "port": HTTP_PORT,
                    "host": socket.gethostname(),
                },
                ensure_ascii=False,
            ).encode("utf-8")
            targets = [("255.255.255.255", UDP_DISCOVERY_PORT)]
            parts = lan_ip.split(".")
            if len(parts) == 4 and lan_ip != "127.0.0.1":
                targets.append((f"{parts[0]}.{parts[1]}.{parts[2]}.255", UDP_DISCOVERY_PORT))
            for target in targets:
                try:
                    self._udp_transport.sendto(beacon, target)
                except Exception:
                    pass

    # ---------------- Security Helpers ----------------

    @staticmethod
    def _is_loopback_request(request: web.Request) -> bool:
        peer = (request.remote or "").strip()
        if not peer:
            return False
        if peer.startswith("::ffff:"):
            peer = peer[7:]
        try:
            return ipaddress.ip_address(peer).is_loopback
        except ValueError:
            return peer in ("localhost", "127.0.0.1", "::1")

    def _is_lan_authorized(self, request: web.Request) -> bool:
        if self._is_loopback_request(request):
            return True
        if not LAN_AUTH_TOKEN:
            return True
        supplied = (
            request.headers.get("X-Rear-Eyes-Token")
            or request.query.get("token")
            or ""
        ).strip()
        return bool(supplied) and hmac.compare_digest(supplied, LAN_AUTH_TOKEN)

    def _check_localhost_only(self, request: web.Request) -> Optional[web.Response]:
        if self._is_loopback_request(request):
            return None
        if ALLOW_REMOTE_ADMIN and LAN_AUTH_TOKEN and self._is_lan_authorized(request):
            return None
        return web.json_response(
            {"ok": False, "error": "forbidden: localhost only"},
            status=403,
        )

    def _check_lan_auth(self, request: web.Request) -> Optional[web.Response]:
        if self._is_lan_authorized(request):
            return None
        return web.json_response(
            {"ok": False, "error": "unauthorized: invalid or missing REAR_EYES_TOKEN"},
            status=401,
        )

    @staticmethod
    @web.middleware
    async def _security_headers_middleware(request: web.Request, handler):
        resp = await handler(request)
        resp.headers.setdefault("X-Content-Type-Options", "nosniff")
        resp.headers.setdefault("X-Frame-Options", "SAMEORIGIN")
        resp.headers.setdefault("Referrer-Policy", "no-referrer")
        return resp

    # ---------------- HTTP / WS Handlers ----------------

    async def http_index(self, request: web.Request) -> web.StreamResponse:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        return web.FileResponse(
            WEB_DIR / "index.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate, max-age=0"},
        )

    async def http_eyes_web(self, request: web.Request) -> web.StreamResponse:
        denied = self._check_lan_auth(request)
        if denied:
            return denied
        return web.FileResponse(
            WEB_DIR / "eyes.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate, max-age=0"},
        )

    async def http_get_state(self, request: web.Request) -> web.Response:
        if self._is_loopback_request(request):
            return web.json_response(self.build_dashboard_snapshot())
        denied = self._check_lan_auth(request)
        if denied:
            return denied
        return web.json_response(self.build_state_message())

    async def http_debug_windows(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        has_win = reply_bridge._has_any_visible_windows()
        agy = reply_bridge._find_target_window("antigravity")
        cdx = reply_bridge._find_target_window("codex")
        return web.json_response(
            {
                "ok": True,
                "pid": os.getpid(),
                "interactiveDesktop": has_win,
                "antigravityWindow": {"hwnd": agy[0], "title": agy[1], "proc": agy[2]} if agy else None,
                "codexWindow": {"hwnd": cdx[0], "title": cdx[1], "proc": cdx[2]} if cdx else None,
                "allWindows": reply_bridge.list_visible_windows(30),
            }
        )

    async def http_post_event(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False, "error": "invalid json"}, status=400)
        await self.handle_agent_event(
            source=str(data.get("source", "external")),
            event=str(data.get("event", "")),
            session_id=str(data.get("sessionId", "default")),
            detail=str(data.get("detail", "")),
            message=str(data.get("message", "")),
            options=data.get("options") if isinstance(data.get("options"), list) else None,
            session_label=str(data.get("sessionLabel", "")),
            interactive_modal=bool(data.get("interactiveModal", False)),
            kind=str(data.get("kind", "question")),
        )
        return web.json_response({"ok": True, "mood": self.mood, "pendingCount": len(self.pending_interactions)})

    async def http_post_interaction(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False, "error": "invalid json"}, status=400)
        interaction = await self.set_pending_interaction(
            source=str(data.get("source", "antigravity")),
            content=str(data.get("content", "")),
            title=str(data.get("title", "")),
            kind=str(data.get("kind", "question")),
            options=data.get("options") if isinstance(data.get("options"), list) else None,
            session_id=str(data.get("sessionId", "default")),
            session_label=str(data.get("sessionLabel", "")),
            interactive_modal=bool(data.get("interactiveModal", False)),
            command_approval=bool(data.get("commandApproval", False)),
            simulated=bool(data.get("simulated", False)),
            switch_mood_to_attention=bool(data.get("switchMood", True)),
        )
        return web.json_response(
            {"ok": True, "interaction": interaction, "pendingCount": len(self.pending_interactions)}
        )

    async def http_post_pending_approval(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False, "error": "invalid json"}, status=400)
        if isinstance(data, dict):
            await self.schedule_pending_approval(data)
        return web.json_response({"ok": True})

    @staticmethod
    def _parse_opt_index(raw: Any) -> Optional[int]:
        if raw is None or isinstance(raw, bool):
            return None
        try:
            idx = int(raw)
            return idx if idx >= 0 else None
        except (ValueError, TypeError):
            return None

    async def http_post_reply(self, request: web.Request) -> web.Response:
        denied = self._check_lan_auth(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False, "delivered": False, "message": "invalid json"}, status=400)
        ack = await self.handle_user_reply(
            source=str(data.get("source", "")),
            text=str(data.get("text", "")),
            interaction_id=data.get("interactionId"),
            auto_submit=bool(data.get("autoSubmit", True)),
            option_index=self._parse_opt_index(data.get("optionIndex")),
            press_enter_only=bool(data.get("pressEnterOnly", False)),
        )
        return web.json_response(ack)

    async def http_post_dismiss_interaction(self, request: web.Request) -> web.Response:
        denied = self._check_lan_auth(request)
        if denied:
            return denied
        interaction_id = None
        dismiss_all = False
        try:
            data = await request.json()
            if isinstance(data, dict):
                interaction_id = data.get("interactionId")
                dismiss_all = bool(data.get("all", False))
        except Exception:
            pass
        if dismiss_all:
            now_ts = time.time()
            for item in self.pending_interactions:
                self._mark_resolved(str(item.get("id") or ""), "user_dismissed", now_ts)
            self.pending_interactions.clear()
            self._recompute_mood(allow_keep_completed=False)
            self.seq += 1
            await self.broadcast_state()
        else:
            await self.dismiss_pending_interaction(interaction_id)
        return web.json_response({"ok": True, "pendingCount": len(self.pending_interactions)})

    async def http_post_clear_sessions(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        self._clear_generation += 1
        self._cancel_all_verify_tasks()
        for t in list(self._pending_approval_tasks.values()):
            if not t.done():
                t.cancel()
        self._pending_approval_tasks.clear()
        self.active_sessions.clear()
        self.pending_interactions.clear()
        self.completed_sources = []
        self.manual_override = None
        self._cancel_completed_timer()
        self.mood = "idle"
        self.seq += 1
        self._log_event("manual", "clear_sessions", "reset", "手动清空全部残留活跃会话与提问队列")
        await self.broadcast_state()
        return web.json_response({"ok": True, "mood": self.mood})

    async def http_post_override(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False}, status=400)
        await self.set_manual_override(
            str(data.get("mood", "auto")),
            source=data.get("source"),
            sources=data.get("sources") if isinstance(data.get("sources"), list) else None,
        )
        return web.json_response(
            {
                "ok": True,
                "mood": self.mood,
                "manualOverride": self.manual_override,
                "manualTestSources": self.manual_test_sources,
                "displaySources": self._compute_display_sources(),
            }
        )

    async def http_post_config(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False}, status=400)
        if isinstance(data, dict):
            await self.update_config(data)
        return web.json_response({"ok": True, "config": self.config})

    async def http_install_hooks(self, request: web.Request) -> web.Response:
        denied = self._check_localhost_only(request)
        if denied:
            return denied
        try:
            path = install_hooks.install()
            await self.broadcast_dashboard_only()
            return web.json_response({"ok": True, "path": str(path)})
        except Exception as exc:
            return web.json_response({"ok": False, "error": str(exc)}, status=500)

    async def http_download_apk(self, request: web.Request) -> web.StreamResponse:
        denied = self._check_lan_auth(request)
        if denied:
            return denied
        apk = find_apk_path()
        if not apk:
            return web.Response(
                text="APK 尚未编译，请先完成 Android 工程构建。",
                status=404,
                content_type="text/plain",
            )
        return web.FileResponse(
            apk,
            headers={
                "Content-Type": "application/vnd.android.package-archive",
                "Content-Disposition": 'attachment; filename="BackPeek-Xiaomi17ProMax.apk"',
            },
        )

    async def ws_handler(self, request: web.Request) -> web.StreamResponse:
        role = request.query.get("role", "phone")
        if role == "dashboard":
            denied = self._check_localhost_only(request)
            if denied:
                return denied
        else:
            denied = self._check_lan_auth(request)
            if denied:
                return denied
        device_name = request.query.get("device", "Xiaomi 17 Pro Max")[:64]
        ws = web.WebSocketResponse(heartbeat=15.0, max_msg_size=262144)
        await ws.prepare(request)

        client_meta = {
            "role": role,
            "device": device_name,
            "ip": request.remote or "unknown",
            "connectedAt": time.strftime("%H:%M:%S"),
        }
        self.ws_clients[ws] = client_meta

        if role == "dashboard":
            await ws.send_str(
                json.dumps(
                    {"type": "dashboard", "data": self.build_dashboard_snapshot()},
                    ensure_ascii=False,
                )
            )
        else:
            print(f"[WS] 手机已连接: {device_name} ({request.remote})")
            await ws.send_str(json.dumps(self.build_state_message(), ensure_ascii=False))
            await self.broadcast_dashboard_only()

        try:
            async for msg in ws:
                if msg.type == WSMsgType.TEXT:
                    try:
                        data = json.loads(msg.data)
                    except Exception:
                        continue
                    msg_type = data.get("type")
                    if msg_type == "hello":
                        client_meta["device"] = str(data.get("device", device_name))
                        if "screen" in data:
                            client_meta["screen"] = data["screen"]
                        await self.broadcast_dashboard_only()
                    elif msg_type == "ping":
                        await ws.send_str(json.dumps({"type": "pong", "ts": time.time()}))
                    elif msg_type == "reply":
                        ack = await self.handle_user_reply(
                            source=str(data.get("source", "")),
                            text=str(data.get("text", "")),
                            interaction_id=data.get("interactionId"),
                            auto_submit=bool(data.get("autoSubmit", True)),
                            option_index=self._parse_opt_index(data.get("optionIndex")),
                            press_enter_only=bool(data.get("pressEnterOnly", False)),
                        )
                        await ws.send_str(
                            json.dumps({"type": "reply_ack", **ack}, ensure_ascii=False)
                        )
                    elif msg_type == "dismiss_interaction":
                        if data.get("all"):
                            now_ts = time.time()
                            for item in self.pending_interactions:
                                self._mark_resolved(str(item.get("id") or ""), "user_dismissed", now_ts)
                            self.pending_interactions.clear()
                            self._recompute_mood(allow_keep_completed=False)
                            self.seq += 1
                            await self.broadcast_state()
                        else:
                            await self.dismiss_pending_interaction(data.get("interactionId"))
                elif msg.type == WSMsgType.ERROR:
                    break
        finally:
            self.ws_clients.pop(ws, None)
            if role != "dashboard":
                print(f"[WS] 手机已断开: {client_meta.get('device')} ({client_meta.get('ip')})")
                await self.broadcast_dashboard_only()

        return ws

    async def on_startup(self, app: web.Application) -> None:
        self._loop = asyncio.get_running_loop()
        await self._start_udp_discovery()
        self._cleanup_task = asyncio.create_task(self._cleanup_stale_loop())
        self._codex_watcher = CodexSessionWatcher(on_event=self.thread_safe_event)
        self._codex_watcher.start()
        self._agy_watcher = AntigravityTranscriptWatcher(
            on_interaction=self.thread_safe_interaction,
            on_pending_approval=self.thread_safe_pending_approval,
            on_tool_resolved=self.thread_safe_tool_resolved,
        )
        self._agy_watcher.start()
        lan_ip = get_lan_ips()[0]
        has_desktop = reply_bridge._has_any_visible_windows()
        print("=" * 64)
        print(f"  背屏盯盯 (BackPeek) — 小米 17 Pro Max PC 监控服务 v{SERVER_VERSION} 已启动")
        print(f"  本机控制台 : http://127.0.0.1:{HTTP_PORT}")
        print(f"  局域网地址 : http://{lan_ip}:{HTTP_PORT}")
        print(f"  WebSocket  : ws://{lan_ip}:{HTTP_PORT}/ws")
        print(f"  UDP 自动发现: 端口 {UDP_DISCOVERY_PORT}")
        print(f"  安全模式    : 管理接口仅限本机 | 局域网令牌: {'已启用' if LAN_AUTH_TOKEN else '未设(家用Wi-Fi默认)'}")
        print(f"  桌面交互权限: {'已就绪（支持手机端直发与弹窗点选）' if has_desktop else '未就绪（非交互会话，请双击 start_pc_monitor.bat 启动）'}")
        print(f"  Antigravity 钩子: {'已安装' if self._check_hooks_installed() else '未安装（可在控制台一键安装）'}")
        print(f"  Codex 会话目录  : {'已就绪' if (Path.home() / '.codex' / 'sessions').exists() else '未检测到 ~/.codex/sessions'}")
        print("=" * 64)

    async def on_cleanup(self, app: web.Application) -> None:
        self._cancel_completed_timer()
        self._cancel_all_verify_tasks()
        if self._broadcast_task:
            self._broadcast_task.cancel()
        if self._cleanup_task:
            self._cleanup_task.cancel()
        if self._udp_transport:
            self._udp_transport.close()
        for t in list(self._pending_approval_tasks.values()):
            if not t.done():
                t.cancel()
        self._pending_approval_tasks.clear()
        if self._codex_watcher:
            self._codex_watcher.stop()
        if self._agy_watcher:
            self._agy_watcher.stop()
        for ws in list(self.ws_clients.keys()):
            await ws.close()

    def create_app(self) -> web.Application:
        app = web.Application(
            client_max_size=1024 * 1024,
            middlewares=[self._security_headers_middleware],
        )
        app.on_startup.append(self.on_startup)
        app.on_cleanup.append(self.on_cleanup)
        app.router.add_get("/", self.http_index)
        app.router.add_get("/eyes", self.http_eyes_web)
        app.router.add_get("/api/state", self.http_get_state)
        app.router.add_get("/api/debug/windows", self.http_debug_windows)
        app.router.add_post("/api/event", self.http_post_event)
        app.router.add_post("/api/interaction", self.http_post_interaction)
        app.router.add_post("/api/pending-approval", self.http_post_pending_approval)
        app.router.add_post("/api/reply", self.http_post_reply)
        app.router.add_post("/api/dismiss-interaction", self.http_post_dismiss_interaction)
        app.router.add_post("/api/clear-sessions", self.http_post_clear_sessions)
        app.router.add_post("/api/override", self.http_post_override)
        app.router.add_post("/api/config", self.http_post_config)
        app.router.add_post("/api/install-hooks", self.http_install_hooks)
        app.router.add_get("/download/app.apk", self.http_download_apk)
        app.router.add_get("/ws", self.ws_handler)
        return app


def main() -> None:
    open_browser = "--open" in sys.argv
    srv = RearEyesServer()
    app = srv.create_app()
    if open_browser:
        async def _open_soon(_app):
            await asyncio.sleep(0.6)
            webbrowser.open(f"http://127.0.0.1:{HTTP_PORT}")
        app.on_startup.append(_open_soon)
    web.run_app(app, host="0.0.0.0", port=HTTP_PORT, print=None)


if __name__ == "__main__":
    main()
