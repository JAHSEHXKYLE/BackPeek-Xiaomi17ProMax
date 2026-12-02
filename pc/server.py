"""
Xiaomi 17 Pro Max Rear Screen AI Companion — PC Monitor & LAN Server
--------------------------------------------------------------------
Monitors Antigravity (via global lifecycle hooks) and OpenAI Codex
(via ~/.codex/sessions JSONL real-time tailing), aggregates busy/completed/idle
states, and pushes real-time WebSocket updates over the same Wi-Fi LAN
(no USB data cable required) with UDP auto-discovery.
"""

from __future__ import annotations

import asyncio
import json
import os
import socket
import subprocess
import sys
import time
import webbrowser
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Deque, Dict, List, Optional, Set

from aiohttp import WSMsgType, web

from codex_watcher import CodexSessionWatcher
import install_hooks
import reply_bridge

ROOT_DIR = Path(__file__).resolve().parent.parent
PC_DIR = Path(__file__).resolve().parent
WEB_DIR = PC_DIR / "web"
CONFIG_PATH = PC_DIR / "config.json"
APK_CANDIDATES = [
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


def _is_virtual_or_bad_ip(ip: str) -> bool:
    if not ip or ip.startswith("127.") or ip.startswith("169.254.") or ip.startswith("0."):
        return True
    # Common proxy TUN adapters (Clash/Mihomo/v2ray fake-ip range)
    if ip.startswith("198.18.") or ip.startswith("198.19."):
        return True
    return False


def get_lan_ips() -> List[str]:
    ips: List[str] = []

    # 1) Try default route trick first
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

    # 2) Enumerate host interface addresses
    try:
        for ip in socket.gethostbyname_ex(socket.gethostname())[2]:
            if not _is_virtual_or_bad_ip(ip) and ip not in ips:
                ips.append(ip)
    except Exception:
        pass

    # Prefer 192.168.x.x -> 10.x.x.x -> 172.16-31.x.x -> others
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


@dataclass
class ActiveSession:
    source: str
    session_id: str
    started_at: float
    updated_at: float
    detail: str = ""


class RearEyesServer:
    def __init__(self) -> None:
        self.config: Dict[str, Any] = self._load_config()
        self.mood: str = "idle"  # idle | working | completed
        self.manual_override: Optional[str] = None
        self.manual_test_sources: List[str] = ["antigravity"]
        self.completed_sources: List[str] = []
        self.pending_interaction: Optional[Dict[str, Any]] = None
        self.interaction_seq: int = 0
        self.seq: int = 1
        self.active_sessions: Dict[str, ActiveSession] = {}
        self.last_source_seen: Dict[str, float] = {}
        self.event_log: Deque[Dict[str, Any]] = deque(maxlen=40)
        self.ws_clients: Dict[web.WebSocketResponse, Dict[str, Any]] = {}
        self._completed_task: Optional[asyncio.Task] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._codex_watcher: Optional[CodexSessionWatcher] = None
        self._udp_transport: Optional[asyncio.DatagramTransport] = None
        self._broadcast_task: Optional[asyncio.Task] = None
        self._cleanup_task: Optional[asyncio.Task] = None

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
                "sessionId": session_id[:36],
                "detail": detail,
                "mood": self.mood,
            }
        )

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
            if self.pending_interaction:
                src = str(self.pending_interaction.get("source", "")).lower()
                if src in supported:
                    # Include pending interaction's source alongside any other active agents
                    pending_sid = str(self.pending_interaction.get("sessionId", ""))
                    already_tracked = f"{src}:{pending_sid}" in self.active_sessions
                    if not already_tracked:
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
        return {
            "type": "state",
            "mood": self.mood,
            "manualOverride": self.manual_override,
            "manualTestSources": self.manual_test_sources,
            "activeSources": active_sources,
            "activeSourceCounts": active_source_counts,
            "displaySources": display_sources,
            "pendingInteraction": self.pending_interaction,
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
            "serverVersion": "1.6.0",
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
                if self.manual_override is None and not self.active_sessions and self.mood == "completed":
                    self.mood = "idle"
                    self.completed_sources = []
                    self.seq += 1
                    self._log_event("system", "idle", "auto", f"庆祝结束({delay:.0f}s)")
                    await self.broadcast_state()
            except asyncio.CancelledError:
                pass

        self._completed_task = asyncio.create_task(_return_to_idle())

    async def set_pending_interaction(
        self,
        source: str,
        content: str,
        title: str = "",
        kind: str = "question",
        options: Optional[List[str]] = None,
        session_id: str = "default",
        switch_mood_to_attention: bool = True,
    ) -> Dict[str, Any]:
        src = (source or "antigravity").lower().strip()
        src_label = "Antigravity" if src == "antigravity" else ("Codex" if src == "codex" else src)
        self.interaction_seq += 1
        clean_opts = [str(o).strip() for o in (options or []) if str(o).strip()][:6]
        if not clean_opts:
            clean_opts = reply_bridge.extract_quick_options(content)
        interaction = {
            "id": f"int-{self.interaction_seq}-{int(time.time())}",
            "source": src,
            "sessionId": session_id,
            "kind": kind,
            "title": title or f"{src_label} 需要你的操作或回复",
            "content": (content or "").strip()[:1200],
            "options": clean_opts,
            "time": time.strftime("%H:%M:%S"),
            "timestamp": round(time.time(), 3),
        }
        self.pending_interaction = interaction
        if switch_mood_to_attention and self.manual_override is None:
            self._cancel_completed_timer()
            self.mood = "needs_action"
        self.seq += 1
        self._log_event(src, "needs_action", session_id, interaction["title"])
        await self.broadcast_state()
        return interaction

    async def dismiss_pending_interaction(self, interaction_id: Optional[str] = None) -> None:
        if not self.pending_interaction:
            return
        if interaction_id and self.pending_interaction.get("id") != interaction_id:
            return
        self.pending_interaction = None
        if self.manual_override is None and self.mood == "needs_action":
            self.mood = "working" if self.active_sessions else "idle"
        self.seq += 1
        await self.broadcast_state()

    async def handle_user_reply(
        self,
        source: str,
        text: str,
        interaction_id: Optional[str] = None,
        auto_submit: bool = True,
    ) -> tuple[bool, str]:
        target_src = source
        if not target_src and self.pending_interaction:
            target_src = str(self.pending_interaction.get("source", "antigravity"))
        target_src = (target_src or "antigravity").lower().strip()

        ok, msg = await asyncio.to_thread(
            reply_bridge.deliver_reply_to_desktop, target_src, text, auto_submit
        )
        self._log_event("phone_reply", target_src, interaction_id or "manual", f"{text[:40]} -> {msg}")
        if ok:
            if self.pending_interaction and (
                not interaction_id or self.pending_interaction.get("id") == interaction_id
            ):
                self.pending_interaction = None
            if self.manual_override is None and self.mood == "needs_action":
                self.mood = "working" if self.active_sessions else "idle"
            self.seq += 1
            await self.broadcast_state()
        else:
            await self.broadcast_dashboard_only()
        return ok, msg

    async def handle_agent_event(
        self,
        source: str,
        event: str,
        session_id: str,
        detail: str = "",
        message: str = "",
        options: Optional[List[str]] = None,
    ) -> None:
        now = time.time()
        source = (source or "unknown").lower().strip()
        event = (event or "").lower().strip()
        session_id = session_id or f"{source}-default"
        key = f"{source}:{session_id}"
        self.last_source_seen[source] = now

        if event == "needs_action":
            await self.set_pending_interaction(
                source=source,
                content=message or detail or "智能体正在等待你的输入",
                kind="question",
                options=options,
                session_id=session_id,
                switch_mood_to_attention=True,
            )
            return

        prev_display_sources = self._compute_display_sources()
        changed = False
        if event in ("working", "busy", "start", "running"):
            existing = self.active_sessions.get(key)
            if existing:
                existing.updated_at = now
                existing.detail = detail
            else:
                self.active_sessions[key] = ActiveSession(
                    source=source,
                    session_id=session_id,
                    started_at=now,
                    updated_at=now,
                    detail=detail,
                )
            # Only clear a pending interaction when the SAME session resumes (or same source after a brief
            # 2.5s grace window so an in-flight PostToolUse right around ask_question doesn't wipe it).
            if self.pending_interaction:
                p_src = self.pending_interaction.get("source")
                p_sid = self.pending_interaction.get("sessionId")
                p_ts = float(self.pending_interaction.get("timestamp") or 0.0)
                same_session = (p_src == source and p_sid == session_id)
                same_source_after_grace = (p_src == source and (now - p_ts) >= 2.5)
                if (same_session and (now - p_ts) >= 1.2) or same_source_after_grace:
                    self.pending_interaction = None
                    changed = True
            if self.manual_override is None:
                self._cancel_completed_timer()
                self.completed_sources = []
                # Keep questioning mood ('needs_action') prominent if a human prompt is still waiting!
                target_mood = "needs_action" if self.pending_interaction else "working"
                if self.mood != target_mood:
                    self.mood = target_mood
                    changed = True

        elif event in ("completed", "done", "finish", "finished"):
            self.active_sessions.pop(key, None)
            needs_human = bool(message) and reply_bridge.detect_needs_human_action(message)
            if needs_human:
                src_label = "Antigravity" if source == "antigravity" else ("Codex" if source == "codex" else source)
                self.interaction_seq += 1
                self.pending_interaction = {
                    "id": f"int-{self.interaction_seq}-{int(time.time())}",
                    "source": source,
                    "sessionId": session_id,
                    "kind": "question",
                    "title": f"{src_label} 需要你的确认或回复",
                    "content": message.strip()[:1200],
                    "options": reply_bridge.extract_quick_options(message),
                    "time": time.strftime("%H:%M:%S"),
                    "timestamp": round(time.time(), 3),
                }
                changed = True
            if self.manual_override is None:
                if self.pending_interaction:
                    # Agent asked a question / offered options: switch rear eyes to questioning expression
                    # and keep waiting until the user replies or dismisses!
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
            if self.manual_override is None and not self.active_sessions:
                self._cancel_completed_timer()
                self.completed_sources = []
                if self.mood != "idle":
                    self.mood = "idle"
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
    ) -> None:
        if self._loop and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(
                self.handle_agent_event(source, event, session_id, detail, message, options),
                self._loop,
            )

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
            self.pending_interaction = None
            self._cancel_completed_timer()
            self.completed_sources = []
            self.mood = "working" if self.active_sessions else "idle"
            self._log_event("manual", "auto", "override", "恢复自动监控")
        elif mood in ("idle", "working", "completed"):
            self.pending_interaction = None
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
            stale_keys = [
                k for k, s in self.active_sessions.items() if now - s.updated_at > timeout
            ]
            if stale_keys:
                for k in stale_keys:
                    s = self.active_sessions.pop(k)
                    self._log_event(s.source, "stale_timeout", s.session_id, "超时自动清理")
                if self.manual_override is None and not self.active_sessions and self.mood == "working":
                    self.mood = "idle"
                    self.seq += 1
                    await self.broadcast_state()

    async def _start_udp_discovery(self) -> None:
        loop = asyncio.get_running_loop()
        server_ref = self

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

    # ---------------- HTTP / WS Handlers ----------------

    async def http_index(self, request: web.Request) -> web.StreamResponse:
        return web.FileResponse(
            WEB_DIR / "index.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate, max-age=0"},
        )

    async def http_eyes_web(self, request: web.Request) -> web.StreamResponse:
        return web.FileResponse(
            WEB_DIR / "eyes.html",
            headers={"Cache-Control": "no-store, no-cache, must-revalidate, max-age=0"},
        )

    async def http_get_state(self, request: web.Request) -> web.Response:
        return web.json_response(self.build_dashboard_snapshot())

    async def http_post_event(self, request: web.Request) -> web.Response:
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
        )
        return web.json_response({"ok": True, "mood": self.mood})

    async def http_post_interaction(self, request: web.Request) -> web.Response:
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
            switch_mood_to_attention=bool(data.get("switchMood", True)),
        )
        return web.json_response({"ok": True, "interaction": interaction})

    async def http_post_reply(self, request: web.Request) -> web.Response:
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False, "message": "invalid json"}, status=400)
        ok, msg = await self.handle_user_reply(
            source=str(data.get("source", "")),
            text=str(data.get("text", "")),
            interaction_id=data.get("interactionId"),
            auto_submit=bool(data.get("autoSubmit", True)),
        )
        return web.json_response({"ok": ok, "message": msg})

    async def http_post_dismiss_interaction(self, request: web.Request) -> web.Response:
        interaction_id = None
        try:
            data = await request.json()
            if isinstance(data, dict):
                interaction_id = data.get("interactionId")
        except Exception:
            pass
        await self.dismiss_pending_interaction(interaction_id)
        return web.json_response({"ok": True})

    async def http_post_clear_sessions(self, request: web.Request) -> web.Response:
        self.active_sessions.clear()
        self.pending_interaction = None
        self.completed_sources = []
        self.manual_override = None
        self._cancel_completed_timer()
        self.mood = "idle"
        self.seq += 1
        self._log_event("manual", "clear_sessions", "reset", "手动清空残留活跃会话")
        await self.broadcast_state()
        return web.json_response({"ok": True, "mood": self.mood})

    async def http_post_override(self, request: web.Request) -> web.Response:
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
        try:
            data = await request.json()
        except Exception:
            return web.json_response({"ok": False}, status=400)
        if isinstance(data, dict):
            await self.update_config(data)
        return web.json_response({"ok": True, "config": self.config})

    async def http_install_hooks(self, request: web.Request) -> web.Response:
        try:
            path = install_hooks.install()
            await self.broadcast_dashboard_only()
            return web.json_response({"ok": True, "path": str(path)})
        except Exception as exc:
            return web.json_response({"ok": False, "error": str(exc)}, status=500)

    async def http_download_apk(self, request: web.Request) -> web.StreamResponse:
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
                "Content-Disposition": 'attachment; filename="XiaomiRearEyes.apk"',
            },
        )

    async def ws_handler(self, request: web.Request) -> web.WebSocketResponse:
        role = request.query.get("role", "phone")
        device_name = request.query.get("device", "Xiaomi 17 Pro Max")
        ws = web.WebSocketResponse(heartbeat=15.0)
        await ws.prepare(request)

        client_meta = {
            "role": role,
            "device": device_name,
            "ip": request.remote or "unknown",
            "connectedAt": time.strftime("%H:%M:%S"),
        }
        self.ws_clients[ws] = client_meta

        # Send initial state immediately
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
                        ok, reply_msg = await self.handle_user_reply(
                            source=str(data.get("source", "")),
                            text=str(data.get("text", "")),
                            interaction_id=data.get("interactionId"),
                            auto_submit=bool(data.get("autoSubmit", True)),
                        )
                        await ws.send_str(
                            json.dumps(
                                {"type": "reply_ack", "ok": ok, "message": reply_msg},
                                ensure_ascii=False,
                            )
                        )
                    elif msg_type == "dismiss_interaction":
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
        lan_ip = get_lan_ips()[0]
        print("=" * 60)
        print("  小米 17 Pro Max 背屏小眼睛 — PC 局域网监控服务 v1.6.0 已启动")
        print(f"  本机控制台 : http://127.0.0.1:{HTTP_PORT}")
        print(f"  局域网地址 : http://{lan_ip}:{HTTP_PORT}")
        print(f"  WebSocket  : ws://{lan_ip}:{HTTP_PORT}/ws")
        print(f"  UDP 自动发现: 端口 {UDP_DISCOVERY_PORT}")
        print(f"  Antigravity 钩子: {'已安装' if self._check_hooks_installed() else '未安装（可在控制台一键安装）'}")
        print(f"  Codex 会话目录  : {'已就绪' if (Path.home() / '.codex' / 'sessions').exists() else '未检测到 ~/.codex/sessions'}")
        print("=" * 60)

    async def on_cleanup(self, app: web.Application) -> None:
        self._cancel_completed_timer()
        if self._broadcast_task:
            self._broadcast_task.cancel()
        if self._cleanup_task:
            self._cleanup_task.cancel()
        if self._udp_transport:
            self._udp_transport.close()
        if self._codex_watcher:
            self._codex_watcher.stop()
        for ws in list(self.ws_clients.keys()):
            await ws.close()

    def create_app(self) -> web.Application:
        app = web.Application()
        app.on_startup.append(self.on_startup)
        app.on_cleanup.append(self.on_cleanup)
        app.router.add_get("/", self.http_index)
        app.router.add_get("/eyes", self.http_eyes_web)
        app.router.add_get("/api/state", self.http_get_state)
        app.router.add_post("/api/event", self.http_post_event)
        app.router.add_post("/api/interaction", self.http_post_interaction)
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
