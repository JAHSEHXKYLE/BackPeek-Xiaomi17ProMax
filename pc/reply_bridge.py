"""
Windows reply delivery bridge for Antigravity & Codex desktop apps.
Uses pure Win32 ctypes (zero extra dependencies):
  1. Finds the visible target desktop window by process name or title.
  2. Brings it to foreground cleanly.
  3. Places UTF-8 reply text onto the Windows clipboard (CF_UNICODETEXT).
  4. Sends Ctrl+V followed by Enter via Win32 SendInput to submit the reply.
"""

from __future__ import annotations

import ctypes
import ctypes.wintypes as wintypes
import os
import re
import time
from typing import List, Optional, Tuple


# Heuristics to detect when an agent's final response is explicitly waiting for human action/reply
_HUMAN_ACTION_PATTERNS = [
    r"[？?]\s*$",
    r"请(?:确认|选择|提供|告诉我|回复|输入|授权|允许|先|把.*发给我|发给我|决定|指示)",
    r"(?:是否|要不要|需要你|需要您|等你|等待你|等待用户|请你|请您|你希望|您希望|选哪|哪种方案|哪个方案|回复数字)",
    r"(?:配对码|验证码|登录|扫码|审批|批准)",
    r"(?i)\b(?:please confirm|would you like|do you want|should i|please provide|let me know|waiting for your|which option|choose one|approve|proceed\?)\b",
]


def detect_needs_human_action(text: str) -> bool:
    if not text:
        return False
    cleaned = text.strip()
    if not cleaned:
        return False
    # Focus primarily on the tail (~420 chars) where questions/options usually live
    tail = cleaned[-420:]
    for pat in _HUMAN_ACTION_PATTERNS:
        if re.search(pat, tail):
            return True
    return False


def _extract_explicit_list_options(text: str) -> List[str]:
    """Extract numbered/lettered options (e.g. '1. xxx', 'A) xxx') from the tail of a prompt."""
    tail_lines = [ln.strip() for ln in (text or "").strip().splitlines()[-14:] if ln.strip()]
    parsed: List[str] = []
    opt_re = re.compile(r"^(?:[-*•]\s*)?(?:(\d{1,2})|([A-Da-d]))[\.、\)\]:：]\s*(.+)$")
    for ln in tail_lines:
        m = opt_re.match(ln)
        if not m:
            continue
        label = (m.group(1) or m.group(2) or "").upper()
        body = re.sub(r"[`*]+", "", m.group(3)).strip()
        # Keep concise, clean choice labels (avoid grabbing long prose paragraphs)
        if not body or len(body) > 48:
            body = body[:44].rstrip() + "…" if body else ""
        if body:
            item = f"{label}. {body}" if label else body
            if item not in parsed:
                parsed.append(item)
    return parsed[:5] if len(parsed) >= 2 else []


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
    for _ in range(5):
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
        time.sleep(0.05)
    return False


def _get_process_name_for_hwnd(hwnd: int) -> str:
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    pid = wintypes.DWORD(0)
    user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
    if not pid.value:
        return ""
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    hproc = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, pid.value)
    if not hproc:
        return ""
    try:
        buf = ctypes.create_unicode_buffer(512)
        size = wintypes.DWORD(512)
        if kernel32.QueryFullProcessImageNameW(hproc, 0, buf, ctypes.byref(size)):
            return os.path.basename(buf.value).lower()
    except Exception:
        pass
    finally:
        kernel32.CloseHandle(hproc)
    return ""


def _find_target_window(source: str) -> Optional[Tuple[int, str]]:
    if os.name != "nt":
        return None
    user32 = ctypes.windll.user32
    WNDENUMPROC = ctypes.WINFUNCTYPE(ctypes.c_bool, wintypes.HWND, wintypes.LPARAM)

    src = (source or "").lower()
    keywords = ["antigravity"] if src == "antigravity" else ["codex", "chatgpt"]
    candidates: List[Tuple[int, int, str]] = []

    def enum_cb(hwnd, _lparam):
        if not user32.IsWindowVisible(hwnd):
            return True
        length = user32.GetWindowTextLengthW(hwnd)
        if length <= 0:
            return True
        buf = ctypes.create_unicode_buffer(length + 1)
        user32.GetWindowTextW(hwnd, buf, length + 1)
        title = buf.value
        proc = _get_process_name_for_hwnd(hwnd)
        tl = title.lower()
        score = 0
        for kw in keywords:
            if kw in proc:
                score += 10
            if kw in tl:
                score += 5
        if score > 0:
            # Prefer non-minimized windows
            if not user32.IsIconic(hwnd):
                score += 2
            candidates.append((score, int(hwnd), title))
        return True

    user32.EnumWindows(WNDENUMPROC(enum_cb), 0)
    if not candidates:
        return None
    candidates.sort(key=lambda x: x[0], reverse=True)
    _, hwnd, title = candidates[0]
    return (hwnd, title)


def _send_key_combo(keys: List[Tuple[int, bool]]) -> None:
    """Send key sequence via Win32 SendInput. Each item is (vk_code, is_key_up)."""
    INPUT_KEYBOARD = 1
    KEYEVENTF_KEYUP = 0x0002

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [
            ("wVk", wintypes.WORD),
            ("wScan", wintypes.WORD),
            ("dwFlags", wintypes.DWORD),
            ("time", wintypes.DWORD),
            ("dwExtraInfo", ctypes.c_void_p),
        ]

    class _INPUT_UNION(ctypes.Union):
        _fields_ = [("ki", KEYBDINPUT)]

    class INPUT(ctypes.Structure):
        _anonymous_ = ("u",)
        _fields_ = [("type", wintypes.DWORD), ("u", _INPUT_UNION)]

    arr = (INPUT * len(keys))()
    for i, (vk, is_up) in enumerate(keys):
        arr[i].type = INPUT_KEYBOARD
        arr[i].ki.wVk = vk
        arr[i].ki.dwFlags = KEYEVENTF_KEYUP if is_up else 0

    ctypes.windll.user32.SendInput(len(keys), ctypes.byref(arr), ctypes.sizeof(INPUT))


def _focus_window(hwnd: int) -> bool:
    user32 = ctypes.windll.user32
    kernel32 = ctypes.windll.kernel32
    SW_RESTORE = 9
    if user32.IsIconic(hwnd):
        user32.ShowWindow(hwnd, SW_RESTORE)
        time.sleep(0.15)
    fg = user32.GetForegroundWindow()
    cur_tid = kernel32.GetCurrentThreadId()
    fg_tid = user32.GetWindowThreadProcessId(fg, None) if fg else 0
    tgt_tid = user32.GetWindowThreadProcessId(hwnd, None)

    attached_fg = False
    attached_tgt = False
    try:
        if fg_tid and fg_tid != cur_tid:
            attached_fg = bool(user32.AttachThreadInput(cur_tid, fg_tid, True))
        if tgt_tid and tgt_tid != cur_tid:
            attached_tgt = bool(user32.AttachThreadInput(cur_tid, tgt_tid, True))
        user32.BringWindowToTop(hwnd)
        ok = bool(user32.SetForegroundWindow(hwnd))
        return ok
    finally:
        if attached_tgt:
            user32.AttachThreadInput(cur_tid, tgt_tid, False)
        if attached_fg:
            user32.AttachThreadInput(cur_tid, fg_tid, False)


def deliver_reply_to_desktop(source: str, text: str, auto_submit: bool = True) -> Tuple[bool, str]:
    """
    Copies reply text to clipboard, focuses the Antigravity or Codex window,
    and pastes (+ optionally presses Enter) to send the reply to the agent.
    """
    clean_text = (text or "").strip()
    if not clean_text:
        return False, "回复内容不能为空"

    clip_ok = _set_clipboard_text(clean_text)
    if not clip_ok:
        return False, "写入 Windows 剪贴板失败"

    found = _find_target_window(source)
    src_label = "Antigravity" if source.lower() == "antigravity" else "Codex"
    if not found:
        return True, f"未检测到已打开的 {src_label} 桌面窗口；回复已复制到电脑剪贴板，切回窗口粘贴即可"

    hwnd, title = found
    _focus_window(hwnd)
    time.sleep(0.18)

    VK_CONTROL = 0x11
    VK_V = 0x56
    VK_RETURN = 0x0D

    # Ctrl + V
    _send_key_combo([
        (VK_CONTROL, False),
        (VK_V, False),
        (VK_V, True),
        (VK_CONTROL, True),
    ])
    if auto_submit:
        time.sleep(0.14)
        _send_key_combo([
            (VK_RETURN, False),
            (VK_RETURN, True),
        ])
        return True, f"已投递并提交到 {src_label} 窗口（{title[:28]}）"
    return True, f"已粘贴到 {src_label} 窗口（{title[:28]}）"
