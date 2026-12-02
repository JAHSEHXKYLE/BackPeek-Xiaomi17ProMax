"""
Install or uninstall Antigravity global lifecycle hooks (~/.gemini/config/hooks.json)
for zero-latency status reporting to the Xiaomi 17 Pro Max Rear Eyes PC monitor.
Safely merges with existing hooks.json if present.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

HOOK_KEY = "xiaomi-rear-eyes-status"
HOOKS_PATH = Path.home() / ".gemini" / "config" / "hooks.json"
SCRIPT_PATH = Path(__file__).resolve().parent / "antigravity_hook.py"


def build_hook_entry() -> dict:
    python_exe = sys.executable
    cmd = f'"{python_exe}" -S "{SCRIPT_PATH}"'
    handler = {"type": "command", "command": cmd, "timeout": 3}
    return {
        "enabled": True,
        "PreInvocation": [handler],
        "PreToolUse": [
            {
                "matcher": "ask_question",
                "hooks": [handler],
            }
        ],
        "PostToolUse": [
            {
                "matcher": "*",
                "hooks": [handler],
            }
        ],
        "Stop": [handler],
    }


def install() -> Path:
    HOOKS_PATH.parent.mkdir(parents=True, exist_ok=True)
    existing: dict = {}
    if HOOKS_PATH.exists():
        try:
            existing = json.loads(HOOKS_PATH.read_text(encoding="utf-8"))
            if not isinstance(existing, dict):
                existing = {}
        except Exception:
            backup = HOOKS_PATH.with_suffix(".json.bak")
            backup.write_bytes(HOOKS_PATH.read_bytes())
            existing = {}

    existing[HOOK_KEY] = build_hook_entry()
    HOOKS_PATH.write_text(
        json.dumps(existing, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    print(f"[OK] 已写入 Antigravity 全局钩子: {HOOKS_PATH}")
    return HOOKS_PATH


def uninstall() -> None:
    if not HOOKS_PATH.exists():
        print("[INFO] 未找到 hooks.json，无需卸载。")
        return
    try:
        existing = json.loads(HOOKS_PATH.read_text(encoding="utf-8"))
    except Exception:
        print("[WARN] hooks.json 解析失败，未做修改。")
        return
    if HOOK_KEY in existing:
        del existing[HOOK_KEY]
        HOOKS_PATH.write_text(
            json.dumps(existing, indent=2, ensure_ascii=False) + "\n",
            encoding="utf-8",
        )
        print(f"[OK] 已从 {HOOKS_PATH} 移除 {HOOK_KEY}")
    else:
        print(f"[INFO] {HOOKS_PATH} 中未包含 {HOOK_KEY}")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] in ("uninstall", "--uninstall", "remove"):
        uninstall()
    else:
        install()
