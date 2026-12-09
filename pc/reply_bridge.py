"""
Windows reply delivery bridge for Antigravity & Codex desktop/CLI apps (v1.7.0).
Zero third-party Python dependencies (pure Win32 ctypes + built-in Windows UI Automation):

  1. Question & option heuristics:
     - Detects explicit end-of-turn questions/confirmations (ignoring fenced code blocks
       and inline backtick tokens such as `` `?` `` so icon descriptions never false-trigger).
     - Extracts complete numbered/lettered options (up to 10 items, 120 chars each).
  2. Verified target-window discovery & foreground focus:
     - Matches native desktop apps (Antigravity, Codex, ChatGPT, VS Code, Cursor) AND
       Windows Terminal / PowerShell windows hosting Codex CLI or Antigravity CLI.
     - Prefers windows whose title matches `session_label` (workspace folder name) when
       multiple agent windows are open, and excludes our own Rear Eyes dashboard tab.
     - Overcomes Windows background foreground lock via SW_RESTORE + Alt tap +
       AttachThreadInput + SetForegroundWindow (+ topmost nudge retry) and VERIFIES
       GetForegroundWindow() actually belongs to the target window/process.
  3. Accurate submission without losing replies or disrupting agent thinking:
     - Interactive modals (`ask_question` / `request_user_input`): locates & clicks the
       matching option via Windows UI Automation (`uia_reply.ps1`) and clicks the enabled
       Submit/Confirm button if present (never auto-clicks OS permission Allow/Approve).
     - Custom answers on interactive modals: clicks "Other / 其他" if present, focuses
       the revealed input box, pastes via clipboard, and submits.
     - Chat composer prompts: locates the bottom chat composer (explicitly excluding
       code editors / find boxes), clicks & focuses it, pastes via CF_UNICODETEXT
       (bypassing Chinese IME composition), waits 280–300ms so React/Lexical/ProseMirror
       or terminal bracketed-paste flushes completely, then clicks Send or sends
       hardware-scancode Enter.
     - Backs up and safely restores the user's original clipboard text after paste settles.
     - NEVER falsely returns `delivered=True` when no target window is found or foreground
       focus fails — callers keep the prompt queued with a clear retry message.
"""

from __future__ import annotations

import ctypes
import ctypes.wintypes as wintypes
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import subprocess
import threading
import time
from typing import Any, Dict, List, Optional, Tuple


PC_DIR = Path(__file__).resolve().parent
UIA_SCRIPT_PATH = PC_DIR / "uia_reply.ps1"

_TERMINAL_PROCS = {
    "windowsterminal.exe",
    "powershell.exe",
    "pwsh.exe",
    "cmd.exe",
    "conhost.exe",
    "wezterm-gui.exe",
    "alacritty.exe",
    "mintty.exe",
    "hyper.exe",
    "tabby.exe",
}

_BROWSER_PROCS = {
    "chrome.exe",
    "msedge.exe",
    "firefox.exe",
    "brave.exe",
    "opera.exe",
    "arc.exe",
}

_DASHBOARD_TITLE_MARKERS = (
    "背屏小眼睛",
    "背屏盯盯",
    "backpeek",
    "xiaomi rear eyes",
    "127.0.0.1:18765",
    "localhost:18765",
)

# Heuristics to detect when an agent's final response is explicitly waiting for human action/reply
_HUMAN_ACTION_PATTERNS = [
    r"[？?]\s*$",
    r"请(?:问|确认|选择|提供|告诉我|回复|输入|授权|允许|点选|先|把.*发给我|发给我|决定|指示)",
    r"(?:是否|要不要|需要你|需要您|等你|等待你|等待用户|等待回复|请你|请您|你希望|您希望|你想|您想|选哪|哪一项|哪一种|哪种方案|哪个方案|回复数字|回复我)",
    r"(?:配对码|验证码|登录|扫码|审批|批准)",
    r"(?i)\b(?:please confirm|would you like|do you want|should i|please provide|let me know|waiting for your|which option|choose one|approve|proceed\?)\b",
]


@dataclass
class DeliveryResult:
    ok: bool
    delivered: bool
    clipboard_copied: bool
    method: str
    window_title: str
    message: str


_HEAD_QUESTION_PATTERNS = [
    r"[？?]\s*$",
    r"请(?:问|确认|选择|审阅|告诉我|回复|提供|决定|指示)",
    r"(?i)\b(?:please confirm|please review|would you like|which option|choose one)\b",
]


def detect_needs_human_action(text: str) -> bool:
    if not text:
        return False
    cleaned = text.strip()
    if not cleaned:
        return False
    # Check both tail (~600 chars) and opening paragraph (~260 chars, for long prompts that
    # lead with a question followed by a multi-paragraph plan/options breakdown).
    tail = cleaned[-600:]
    tail_no_code = re.sub(r"```[\s\S]*?```", "", tail)
    tail_no_code = re.sub(r"`[^`\n]{1,120}`", "", tail_no_code)
    for pat in _HUMAN_ACTION_PATTERNS:
        flags = re.MULTILINE if pat == r"[？?]\s*$" else 0
        if re.search(pat, tail_no_code, flags):
            return True
    if _extract_explicit_list_options(tail_no_code) and ("？" in tail_no_code or "?" in tail_no_code):
        return True
    if len(cleaned) > 600:
        head = cleaned[:260]
        head_no_code = re.sub(r"```[\s\S]*?```", "", head)
        head_no_code = re.sub(r"`[^`\n]{1,120}`", "", head_no_code)
        for pat in _HEAD_QUESTION_PATTERNS:
            flags = re.MULTILINE if pat == r"[？?]\s*$" else 0
            if re.search(pat, head_no_code, flags):
                return True
    return False


def _extract_explicit_list_options(text: str) -> List[str]:
    """Extract numbered/lettered options (e.g. '1. xxx', 'A) xxx') from the tail of a prompt."""
    tail_lines = [ln.strip() for ln in (text or "").strip().splitlines()[-20:] if ln.strip()]
    parsed: List[str] = []
    opt_re = re.compile(r"^(?:[-*•]\s*)?(?:(\d{1,2})|([A-Ha-h]))[\.、\)\]:：]\s*(.+)$")
    for ln in tail_lines:
        m = opt_re.match(ln)
        if not m:
            continue
        label = (m.group(1) or m.group(2) or "").upper()
        body = re.sub(r"[`*]+", "", m.group(3)).strip()
        if not body:
            continue
        if len(body) > 120:
            body = body[:116].rstrip() + "…"
        item = f"{label}. {body}" if label else body
        if item not in parsed:
            parsed.append(item)
    return parsed[:10] if len(parsed) >= 2 else []


def extract_quick_options(text: str) -> List[str]:
    """Extract explicit options from the prompt if present, else provide contextual quick-reply chips."""
    explicit = _extract_explicit_list_options(text)
    if explicit:
        return explicit
    t = (text or "").lower()
    if any(k in t for k in ("继续", "continue", "proceed", "开始", "执行")):
        return ["继续执行", "好的，开始吧", "先暂停"]
    if any(k in t for k in ("是否", "要不要", "确认", "confirm", "would you like", "do you want")):
        return ["确认，执行吧", "不用了，跳过"]
    if any(k in t for k in ("推送", "push", "上传", "github")):
        return ["确认推送", "暂不推送"]
    return ["好的，继续", "确认", "稍等一下"]


# ---------------- Win32 Clipboard Helpers ----------------

def _get_clipboard_text() -> Optional[str]:
    if os.name != "nt":
        return None
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    CF_UNICODETEXT = 13
    user32.IsClipboardFormatAvailable.argtypes = [wintypes.UINT]
    user32.IsClipboardFormatAvailable.restype = wintypes.BOOL
    user32.GetClipboardData.argtypes = [wintypes.UINT]
    user32.GetClipboardData.restype = wintypes.HANDLE
    kernel32.GlobalLock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalUnlock.restype = wintypes.BOOL

    if not user32.IsClipboardFormatAvailable(CF_UNICODETEXT):
        return None
    for _ in range(4):
        if user32.OpenClipboard(None):
            try:
                handle = user32.GetClipboardData(CF_UNICODETEXT)
                if not handle:
                    return None
                ptr = kernel32.GlobalLock(handle)
                if not ptr:
                    return None
                try:
                    return ctypes.wstring_at(ptr)
                finally:
                    kernel32.GlobalUnlock(handle)
            except Exception:
                return None
            finally:
                user32.CloseClipboard()
        time.sleep(0.03)
    return None


def _set_clipboard_text(text: str) -> bool:
    if os.name != "nt":
        return False
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    CF_UNICODETEXT = 13
    GMEM_MOVEABLE = 0x0002

    kernel32.GlobalAlloc.argtypes = [wintypes.UINT, ctypes.c_size_t]
    kernel32.GlobalAlloc.restype = wintypes.HGLOBAL
    kernel32.GlobalLock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalUnlock.restype = wintypes.BOOL
    user32.SetClipboardData.argtypes = [wintypes.UINT, wintypes.HANDLE]
    user32.SetClipboardData.restype = wintypes.HANDLE

    data = (text + "\0").encode("utf-16-le")
    for _ in range(6):
        if user32.OpenClipboard(None):
            try:
                user32.EmptyClipboard()
                hmem = kernel32.GlobalAlloc(GMEM_MOVEABLE, len(data))
                if not hmem:
                    return False
                ptr = kernel32.GlobalLock(hmem)
                if not ptr:
                    return False
                try:
                    ctypes.memmove(ptr, data, len(data))
                finally:
                    kernel32.GlobalUnlock(hmem)
                user32.SetClipboardData(CF_UNICODETEXT, hmem)
                return True
            finally:
                user32.CloseClipboard()
        time.sleep(0.04)
    return False


def _schedule_clipboard_restore(expected_text: str, previous_text: Optional[str], delay_sec: float = 1.5) -> None:
    if previous_text is None or previous_text == expected_text:
        return

    def _restore():
        time.sleep(delay_sec)
        try:
            cur = _get_clipboard_text()
            if cur == expected_text:
                _set_clipboard_text(previous_text)
        except Exception:
            pass

    threading.Thread(target=_restore, name="clipboard-restore", daemon=True).start()


# ---------------- Win32 Window Discovery & Focus ----------------

def _get_pid_and_process_name(hwnd: int) -> Tuple[int, str]:
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    pid = wintypes.DWORD(0)
    user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
    if not pid.value:
        return (0, "")
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    hproc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
    if not hproc:
        return (int(pid.value), "")
    try:
        buf = ctypes.create_unicode_buffer(512)
        size = wintypes.DWORD(512)
        if kernel32.QueryFullProcessImageNameW(hproc, 0, buf, ctypes.byref(size)):
            return (int(pid.value), os.path.basename(buf.value).lower())
    except Exception:
        pass
    finally:
        kernel32.CloseHandle(hproc)
    return (int(pid.value), "")


def _extract_workspace_hint(session_label: str) -> str:
    """Extract clean workspace folder hint from labels like 'Xiaomi17promax · IDE'."""
    if not session_label:
        return ""
    parts = [p.strip() for p in re.split(r"[·|]", session_label) if p.strip()]
    skip = {"ide", "cli", "子智能体"}
    for p in parts:
        if p.lower() not in skip and len(p) >= 2:
            return p.lower()
    return ""


_DPI_INIT_DONE = False


def _ensure_dpi_aware() -> None:
    """Align Win32 coordinates (SetCursorPos / GetWindowRect) with physical pixels used by UIA."""
    global _DPI_INIT_DONE
    if _DPI_INIT_DONE or os.name != "nt":
        return
    _DPI_INIT_DONE = True
    try:
        user32 = ctypes.windll.user32
        # DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (DPI_AWARENESS_CONTEXT)-4
        user32.SetProcessDpiAwarenessContext.argtypes = [ctypes.c_void_p]
        user32.SetProcessDpiAwarenessContext.restype = wintypes.BOOL
        if user32.SetProcessDpiAwarenessContext(ctypes.c_void_p(-4)):
            return
    except Exception:
        pass
    try:
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
        return
    except Exception:
        pass
    try:
        ctypes.windll.user32.SetProcessDPIAware()
    except Exception:
        pass


def _score_window_candidate(
    source: str,
    proc: str,
    title: str,
    ws_hint: str,
    is_iconic: bool,
    is_foreground: bool,
) -> int:
    tl = title.lower()
    pl = proc.lower()
    wh = (ws_hint or "").lower().strip()
    is_browser = pl in _BROWSER_PROCS
    is_term = pl in _TERMINAL_PROCS

    # Exclude ONLY browser tabs / terminal running our own Rear Eyes dashboard/monitor —
    # NEVER exclude native Antigravity / Codex / ChatGPT apps whose conversation/project
    # title happens to contain "背屏小眼睛"!
    if is_browser and any(m in tl for m in _DASHBOARD_TITLE_MARKERS):
        return 0
    if is_term and ("rear eyes monitor" in tl or "xiaomi 17 pro max rear eyes" in tl):
        return 0

    src = (source or "").lower().strip()
    score = 0

    if src == "antigravity":
        if "antigravity" in pl:
            score += 40
        if "antigravity" in tl:
            score += 22 if not is_browser else 6
        if is_term and ("antigravity" in tl or "agy" in tl):
            score += 18
        if score > 0 and wh and wh in tl:
            score += 28
    elif src == "codex":
        if "codex" in pl:
            score += 44
        elif "chatgpt" in pl:
            score += 22
        if "codex" in tl:
            score += 26 if not is_browser else 8
        elif "openai codex" in tl:
            score += 26
        if is_term and ("codex" in tl):
            score += 18
        elif pl in ("code.exe", "cursor.exe", "windsurf.exe") and "codex" in tl:
            score += 14
        if score > 0 and wh and wh in tl:
            score += 28
        # Secondary fallback: a terminal or VS Code titled after the Codex workspace folder
        if score == 0 and is_term and wh and wh in tl:
            score += 16
        elif score == 0 and pl in ("code.exe", "cursor.exe", "windsurf.exe") and wh and wh in tl:
            score += 14
    else:
        if src and src in pl:
            score += 30
        if src and src in tl:
            score += 18
        if score > 0 and wh and wh in tl:
            score += 24

    if score <= 0:
        return 0
    if not is_iconic:
        score += 4
    if is_foreground:
        score += 3
    return score


def _has_any_visible_windows() -> bool:
    """Detect whether the current process runs on an interactive desktop with visible windows."""
    if os.name != "nt":
        return False
    user32 = ctypes.windll.user32
    WNDENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)
    found_any = [False]

    def _cb(hwnd, _lp):
        if user32.IsWindowVisible(hwnd) and user32.GetWindowTextLengthW(hwnd) > 0:
            found_any[0] = True
            return False
        return True

    user32.EnumWindows(WNDENUMPROC(_cb), 0)
    return found_any[0]


def list_visible_windows(limit: int = 30) -> List[Dict[str, Any]]:
    """Diagnostic helper returning visible top-level windows with process name and title."""
    if os.name != "nt":
        return []
    _ensure_dpi_aware()
    user32 = ctypes.windll.user32
    WNDENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)
    items: List[Dict[str, Any]] = []

    class RECT(ctypes.Structure):
        _fields_ = [("left", ctypes.c_long), ("top", ctypes.c_long), ("right", ctypes.c_long), ("bottom", ctypes.c_long)]

    def _cb(hwnd, _lp):
        if len(items) >= limit:
            return False
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        pid, proc = _get_pid_and_process_name(hwnd)
        iconic = bool(user32.IsIconic(hwnd))
        rc = RECT()
        w, h = 0, 0
        if user32.GetWindowRect(hwnd, ctypes.byref(rc)):
            w, h = int(rc.right - rc.left), int(rc.bottom - rc.top)
        items.append({"hwnd": int(hwnd), "pid": pid, "proc": proc, "title": buf.value[:100], "iconic": iconic, "w": w, "h": h})
        return True

    user32.EnumWindows(WNDENUMPROC(_cb), 0)
    return items


def _find_target_window(source: str, session_label: str = "") -> Optional[Tuple[int, str, str]]:
    """Return (hwnd, title, process_name) for the highest-scoring visible window, or None."""
    if os.name != "nt":
        return None
    _ensure_dpi_aware()
    user32 = ctypes.windll.user32
    WNDENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)
    fg_hwnd = int(user32.GetForegroundWindow() or 0)
    ws_hint = _extract_workspace_hint(session_label)
    candidates: List[Tuple[int, int, str, str]] = []

    class RECT(ctypes.Structure):
        _fields_ = [("left", ctypes.c_long), ("top", ctypes.c_long), ("right", ctypes.c_long), ("bottom", ctypes.c_long)]

    def enum_cb(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        is_iconic = bool(user32.IsIconic(hwnd))
        if not is_iconic:
            rc = RECT()
            if user32.GetWindowRect(hwnd, ctypes.byref(rc)):
                if (rc.right - rc.left) < 120 or (rc.bottom - rc.top) < 80:
                    return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        title = buf.value
        _, proc = _get_pid_and_process_name(hwnd)
        sc = _score_window_candidate(
            source=source,
            proc=proc,
            title=title,
            ws_hint=ws_hint,
            is_iconic=is_iconic,
            is_foreground=(int(hwnd) == fg_hwnd),
        )
        if sc > 0:
            candidates.append((sc, int(hwnd), title, proc))
        return True

    user32.EnumWindows(WNDENUMPROC(enum_cb), 0)
    if not candidates:
        return None
    candidates.sort(key=lambda x: x[0], reverse=True)
    _, hwnd, title, proc = candidates[0]
    return (hwnd, title, proc)


# ---------------- Win32 Hardware Input Helpers ----------------

def _send_key_combo(keys: List[Tuple[int, bool]]) -> None:
    """Send key sequence via Win32 SendInput with hardware scan codes."""
    INPUT_KEYBOARD = 1
    KEYEVENTF_KEYUP = 0x0002
    MAPVK_VK_TO_VSC = 0
    user32 = ctypes.windll.user32

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", wintypes.WORD),
            ("wScan", wintypes.WORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ctypes.c_void_p),
        ]

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [
            ("dx", ctypes.c_long),
            ("dy", ctypes.c_long),
            ("mouseData", wintypes.DWORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ctypes.c_void_p),
        ]

    class _INPUT_UNION(ctypes.Union):
        _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT)]

    class INPUT(ctypes.Structure):
        _anonymous_ = ("u",)
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUT_UNION)]

    arr = (INPUT * len(keys))()
    for i, (vk, is_up) in enumerate(keys):
        arr[i].type = INPUT_KEYBOARD
        arr[i].ki.wVk = vk
        arr[i].ki.wScan = int(user32.MapVirtualKeyW(vk, MAPVK_VK_TO_VSC)) & 0xFFFF
        arr[i].ki.dwFlags = KEYEVENTF_KEYUP if is_up else 0

    user32.SendInput(len(keys), ctypes.byref(arr), ctypes.sizeof(INPUT))


def _click_screen_point(x: int, y: int, restore_cursor: bool = True) -> None:
    """Perform a clean Win32 left mouse click at screen pixel (x, y) and restore cursor."""
    if os.name != "nt":
        return
    _ensure_dpi_aware()
    user32 = ctypes.windll.user32

    class POINT(ctypes.Structure):
        _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]

    old_pt = POINT()
    got_old = bool(user32.GetCursorPos(ctypes.byref(old_pt))) if restore_cursor else False

    INPUT_MOUSE = 0
    MOUSEEVENTF_LEFTDOWN = 0x0002
    MOUSEEVENTF_LEFTUP = 0x0004

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [
            ("dx", ctypes.c_long),
            ("dy", ctypes.c_long),
            ("mouseData", wintypes.DWORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ctypes.c_void_p),
        ]

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", wintypes.WORD),
            ("wScan", wintypes.WORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ctypes.c_void_p),
        ]

    class _INPUT_UNION(ctypes.Union):
        _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT)]

    class INPUT(ctypes.Structure):
        _anonymous_ = ("u",)
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUT_UNION)]

    user32.SetCursorPos(int(x), int(y))
    time.sleep(0.03)
    arr = (INPUT * 2)()
    arr[0].type = INPUT_MOUSE
    arr[0].mi.dwFlags = MOUSEEVENTF_LEFTDOWN
    arr[1].type = INPUT_MOUSE
    arr[1].mi.dwFlags = MOUSEEVENTF_LEFTUP
    user32.SendInput(2, ctypes.byref(arr), ctypes.sizeof(INPUT))
    if got_old:
        time.sleep(0.03)
        user32.SetCursorPos(old_pt.x, old_pt.y)


def _is_hwnd_or_same_pid_foreground(hwnd: int, target_pid: int) -> bool:
    user32 = ctypes.windll.user32
    fg = int(user32.GetForegroundWindow() or 0)
    if fg == hwnd:
        return True
    if fg and target_pid:
        fg_pid = wintypes.DWORD(0)
        user32.GetWindowThreadProcessId(fg, ctypes.byref(fg_pid))
        if int(fg_pid.value) == target_pid:
            return True
    return False


def _focus_window(hwnd: int) -> bool:
    """Bring `hwnd` to foreground reliably and verify it actually gained foreground focus."""
    if os.name != "nt":
        return False
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    SW_RESTORE = 9
    SW_SHOW = 5
    VK_MENU = 0x12
    HWND_TOPMOST = -1
    HWND_NOTOPMOST = -2
    SWP_NOMOVE = 0x0002
    SWP_NOSIZE = 0x0001
    SWP_SHOWWINDOW = 0x0040

    target_pid, _ = _get_pid_and_process_name(hwnd)
    if _is_hwnd_or_same_pid_foreground(hwnd, target_pid) and not user32.IsIconic(hwnd):
        return True

    for attempt in range(3):
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, SW_RESTORE)
            time.sleep(0.16)
        else:
            user32.ShowWindow(hwnd, SW_SHOW)

        fg = user32.GetForegroundWindow()
        cur_tid = kernel32.GetCurrentThreadId()
        fg_tid = user32.GetWindowThreadProcessId(fg, None) if fg else 0
        tgt_tid = user32.GetWindowThreadProcessId(hwnd, None)

        attached_fg = False
        attached_tgt = False
        try:
            # Windows relaxes foreground-lock restriction after a brief Alt keystroke
            if attempt >= 1:
                _send_key_combo([(VK_MENU, False), (VK_MENU, True)])
                time.sleep(0.03)
            if fg_tid and fg_tid != cur_tid:
                attached_fg = bool(user32.AttachThreadInput(cur_tid, fg_tid, True))
            if tgt_tid and tgt_tid != cur_tid:
                attached_tgt = bool(user32.AttachThreadInput(cur_tid, tgt_tid, True))
            if attempt == 2:
                user32.SetWindowPos(hwnd, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW)
                user32.SetWindowPos(hwnd, HWND_NOTOPMOST, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW)
            user32.BringWindowToTop(hwnd)
            user32.SetForegroundWindow(hwnd)
        finally:
            if attached_tgt:
                user32.AttachThreadInput(cur_tid, tgt_tid, False)
            if attached_fg:
                user32.AttachThreadInput(cur_tid, fg_tid, False)

        time.sleep(0.10)
        if _is_hwnd_or_same_pid_foreground(hwnd, target_pid):
            return True
    return False


# ---------------- Windows UI Automation Helper ----------------

def _run_uia(
    hwnd: int,
    mode: str,
    target_text: str = "",
    interactive_modal: bool = False,
    max_ms: int = 1800,
) -> Dict[str, Any]:
    if os.name != "nt" or not UIA_SCRIPT_PATH.is_file():
        return {"found": False, "reason": "uia_unavailable"}
    payload = json.dumps(
        {
            "hwnd": int(hwnd),
            "mode": mode,
            "targetText": target_text,
            "interactiveModal": bool(interactive_modal),
            "maxMs": int(max_ms),
        },
        ensure_ascii=False,
    )
    creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        proc = subprocess.run(
            [
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                str(UIA_SCRIPT_PATH),
            ],
            input=payload.encode("utf-8"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=max(2.5, max_ms / 1000.0 + 1.4),
            creationflags=creationflags,
        )
        out = proc.stdout.decode("utf-8", errors="ignore").strip()
        if not out:
            return {"found": False, "reason": "empty_stdout"}
        # Take the last JSON line in case of any extraneous output
        for line in reversed(out.splitlines()):
            line = line.strip()
            if line.startswith("{") and line.endswith("}"):
                return json.loads(line)
        return {"found": False, "reason": "non_json_stdout"}
    except subprocess.TimeoutExpired:
        return {"found": False, "reason": "uia_timeout"}
    except Exception as exc:
        return {"found": False, "reason": f"uia_error:{exc}"}


def _press_paste() -> None:
    VK_CONTROL = 0x11
    VK_V = 0x56
    _send_key_combo([
        (VK_CONTROL, False),
        (VK_V, False),
        (VK_V, True),
        (VK_CONTROL, True),
    ])


def _press_enter() -> None:
    VK_RETURN = 0x0D
    _send_key_combo([
        (VK_RETURN, False),
        (VK_RETURN, True),
    ])


def _press_digit(digit_1_to_9: int) -> None:
    vk = 0x30 + int(digit_1_to_9)
    _send_key_combo([(vk, False), (vk, True)])


def _submit_gui_or_enter(hwnd: int, interactive_modal: bool = False) -> str:
    """Prefer clicking an explicit enabled Send/Submit button via UIA; fallback to Enter key."""
    sub = _run_uia(hwnd, "submit", interactive_modal=interactive_modal, max_ms=1100)
    if sub.get("found"):
        if not sub.get("invoked"):
            _click_screen_point(int(sub["x"]), int(sub["y"]))
        return f"uia_submit:{sub.get('label', '')}"
    _press_enter()
    return "enter_key"


def deliver_reply_to_desktop(
    source: str,
    text: str,
    auto_submit: bool = True,
    *,
    kind: str = "chat_question",
    interactive_modal: bool = False,
    option_index: Optional[int] = None,
    session_label: str = "",
    press_enter_only: bool = False,
) -> DeliveryResult:
    """
    Reliably deliver & submit the user's phone reply directly to the target Antigravity
    or Codex window (GUI or terminal).

    Returns DeliveryResult with `delivered=True` ONLY when the target window was found,
    verified to hold foreground focus, and the click / paste / submit action executed.
    """
    src = (source or "antigravity").lower().strip()
    src_label = "Antigravity" if src == "antigravity" else ("Codex" if src == "codex" else src)

    # Fast path: user tapped "补按回车" to finalize a previously pasted prompt without re-pasting text
    if press_enter_only:
        found = _find_target_window(src, session_label=session_label)
        if not found:
            return DeliveryResult(
                ok=False,
                delivered=False,
                clipboard_copied=False,
                method="window_not_found",
                window_title="",
                message=f"未检测到已打开的 {src_label} 桌面窗口，无法补按回车",
            )
        hwnd, title, proc = found
        if not _focus_window(hwnd):
            return DeliveryResult(
                ok=False,
                delivered=False,
                clipboard_copied=False,
                method="focus_failed",
                window_title=title,
                message=f"无法将 {src_label} 窗口（{title[:24]}）切到前台，请解锁电脑屏幕后重试",
            )
        time.sleep(0.10)
        is_term = proc in _TERMINAL_PROCS
        if is_term:
            _press_enter()
            sub_method = "terminal_enter"
        else:
            sub_method = _submit_gui_or_enter(hwnd, interactive_modal=interactive_modal)
        return DeliveryResult(
            ok=True,
            delivered=True,
            clipboard_copied=False,
            method=sub_method,
            window_title=title,
            message=f"已向 {src_label}（{title[:24]}）发送提交/回车",
        )

    clean_text = (text or "").strip()
    if not clean_text:
        return DeliveryResult(
            ok=False,
            delivered=False,
            clipboard_copied=False,
            method="empty_text",
            window_title="",
            message="回复内容不能为空",
        )

    prev_clipboard = _get_clipboard_text()
    clip_ok = _set_clipboard_text(clean_text)

    found = _find_target_window(src, session_label=session_label)
    if not found:
        hint = "；若监控服务不是通过 start_pc_monitor.bat 启动，请双击桌面运行 start_pc_monitor.bat 以获取窗口交互权限" if not _has_any_visible_windows() else ""
        return DeliveryResult(
            ok=False,
            delivered=False,
            clipboard_copied=clip_ok,
            method="window_not_found",
            window_title="",
            message=(
                f"未检测到已打开的 {src_label} 桌面窗口"
                + ("（内容已暂存到电脑剪贴板，打开窗口后可重试）" if clip_ok else "（写入剪贴板也失败）")
                + hint
            ),
        )

    hwnd, title, proc = found
    short_title = title[:26]
    if not _focus_window(hwnd):
        return DeliveryResult(
            ok=False,
            delivered=False,
            clipboard_copied=clip_ok,
            method="focus_failed",
            window_title=title,
            message=(
                f"未能将 {src_label} 窗口（{short_title}）切至前台（可能电脑已锁屏或被管理员窗口遮挡）"
                + ("，内容已复制到剪贴板" if clip_ok else "")
            ),
        )

    time.sleep(0.14)
    is_term = proc in _TERMINAL_PROCS

    # 1) Terminal host branch (Codex CLI / Antigravity CLI in Windows Terminal / PowerShell)
    if is_term:
        if interactive_modal and option_index is not None and 0 <= option_index < 9:
            _press_digit(option_index + 1)
            if auto_submit:
                time.sleep(0.16)
                _press_enter()
            _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.2)
            return DeliveryResult(
                ok=True,
                delivered=True,
                clipboard_copied=clip_ok,
                method="terminal_option_digit",
                window_title=title,
                message=f"已在终端 {src_label}（{short_title}）选择第 {option_index + 1} 项并提交",
            )
        if not clip_ok:
            return DeliveryResult(
                ok=False,
                delivered=False,
                clipboard_copied=False,
                method="clipboard_failed",
                window_title=title,
                message="写入 Windows 剪贴板失败，请重试",
            )
        _press_paste()
        if auto_submit:
            # Critical pause so terminal bracketed-paste completes before Enter is pressed!
            time.sleep(0.28)
            _press_enter()
            _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.4)
            return DeliveryResult(
                ok=True,
                delivered=True,
                clipboard_copied=True,
                method="terminal_paste_enter",
                window_title=title,
                message=f"已粘贴并提交到终端 {src_label}（{short_title}）",
            )
        _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.4)
        return DeliveryResult(
            ok=True,
            delivered=True,
            clipboard_copied=True,
            method="terminal_paste",
            window_title=title,
            message=f"已粘贴到终端 {src_label}（{short_title}）",
        )

    # 2) GUI Desktop app branch (Antigravity / Codex Desktop / VS Code / Cursor)
    # 2a) If user picked an explicit option on an interactive ask_question / request_user_input modal:
    if (interactive_modal or kind == "question") and option_index is not None:
        opt_res = _run_uia(hwnd, "option", target_text=clean_text, interactive_modal=True, max_ms=1700)
        if opt_res.get("found"):
            if not opt_res.get("invoked"):
                _click_screen_point(int(opt_res["x"]), int(opt_res["y"]))
            submit_note = ""
            if auto_submit:
                time.sleep(0.22)
                sub = _run_uia(hwnd, "submit", interactive_modal=True, max_ms=1000)
                if sub.get("found"):
                    if not sub.get("invoked"):
                        _click_screen_point(int(sub["x"]), int(sub["y"]))
                    submit_note = f"并点击「{sub.get('label', '提交')}」"
            _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.2)
            return DeliveryResult(
                ok=True,
                delivered=True,
                clipboard_copied=clip_ok,
                method="uia_option_click",
                window_title=title,
                message=f"已在 {src_label} 弹窗点选选项{submit_note}（{short_title}）",
            )

    if not clip_ok:
        return DeliveryResult(
            ok=False,
            delivered=False,
            clipboard_copied=False,
            method="clipboard_failed",
            window_title=title,
            message="写入 Windows 剪贴板失败，请重试",
        )

    # 2b) For interactive modal custom text, try activating "Other / 其他" first if present
    used_other = False
    if interactive_modal and option_index is None:
        other_res = _run_uia(hwnd, "other_option", interactive_modal=True, max_ms=1000)
        if other_res.get("found"):
            if not other_res.get("invoked"):
                _click_screen_point(int(other_res["x"]), int(other_res["y"]))
            used_other = True
            time.sleep(0.20)

    # 2c) Locate & focus the real chat / modal input box via UIA (avoiding code editor tabs!)
    comp_res = _run_uia(hwnd, "composer", interactive_modal=(interactive_modal or used_other), max_ms=1500)
    focused_composer = bool(comp_res.get("found"))
    if focused_composer:
        _click_screen_point(int(comp_res["x"]), int(comp_res["y"]))
        time.sleep(0.12)

    _press_paste()

    if auto_submit:
        # Allow React / Lexical / ProseMirror controlled input to commit pasted clipboard value
        time.sleep(0.30)
        sub_method = _submit_gui_or_enter(hwnd, interactive_modal=(interactive_modal or used_other))
        _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.6)
        focus_tag = "精准定位输入框" if focused_composer else "当前焦点"
        return DeliveryResult(
            ok=True,
            delivered=True,
            clipboard_copied=True,
            method=f"{'uia_composer' if focused_composer else 'focus_paste'}+{sub_method}",
            window_title=title,
            message=f"已通过{focus_tag}投递并提交到 {src_label}（{short_title}）",
        )

    _schedule_clipboard_restore(clean_text, prev_clipboard, delay_sec=1.6)
    return DeliveryResult(
        ok=True,
        delivered=True,
        clipboard_copied=True,
        method="uia_composer_paste" if focused_composer else "focus_paste",
        window_title=title,
        message=f"已粘贴到 {src_label} 窗口（{short_title}）",
    )
