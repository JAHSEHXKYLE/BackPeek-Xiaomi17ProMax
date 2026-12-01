"""
Ultra-fast Antigravity lifecycle hook reporter.
Run with `python -S antigravity_hook.py` (~25ms total runtime).
Reads hook payload JSON from stdin, notifies local PC monitor daemon over
loopback TCP (127.0.0.1:18765), and ALWAYS outputs `{}` so Antigravity is
never blocked or slowed down even if the PC daemon is stopped.
"""

import json
import os
import socket
import sys


HOST = os.environ.get("REAR_EYES_HOST", "127.0.0.1")
PORT = int(os.environ.get("REAR_EYES_PORT", "18765"))


def post_event(payload_dict):
    body = json.dumps(payload_dict, ensure_ascii=False).encode("utf-8")
    req = (
        f"POST /api/event HTTP/1.1\r\n"
        f"Host: {HOST}:{PORT}\r\n"
        f"Content-Type: application/json\r\n"
        f"Content-Length: {len(body)}\r\n"
        f"Connection: close\r\n"
        f"\r\n"
    ).encode("ascii") + body

    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(0.12)
    try:
        sock.connect((HOST, PORT))
        sock.sendall(req)
        # Don't wait long for full response body; read brief header then close
        try:
            sock.recv(128)
        except Exception:
            pass
    finally:
        try:
            sock.close()
        except Exception:
            pass


def main():
    raw = ""
    try:
        raw = sys.stdin.read()
    except Exception:
        pass

    data = {}
    if raw.strip():
        try:
            data = json.loads(raw)
        except Exception:
            data = {}

    hook_name = data.get("hookEventName", "")
    conv_id = data.get("conversationId") or "antigravity-default"
    term_reason = data.get("terminationReason", "")

    event = None
    detail = hook_name

    if hook_name in ("PreInvocation", "PostToolUse", "PostInvocation"):
        event = "working"
    elif hook_name == "Stop":
        if term_reason == "USER_CANCELED":
            event = "idle"
        else:
            event = "completed"
        detail = f"Stop:{term_reason or 'DONE'}"
    elif hook_name == "SessionStart":
        event = "idle"

    if event is not None:
        try:
            post_event(
                {
                    "source": "antigravity",
                    "event": event,
                    "sessionId": conv_id,
                    "detail": detail,
                }
            )
        except Exception:
            # Daemon may be offline — fail completely silently
            pass

    sys.stdout.write("{}\n")
    sys.stdout.flush()


if __name__ == "__main__":
    main()
