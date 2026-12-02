"""
Ultra-fast Antigravity lifecycle hook reporter.
Run with `python -S antigravity_hook.py`.
Reports working / completed / ask_question / needs_action events to the local PC monitor
daemon (127.0.0.1:18765) and ALWAYS outputs `{}` so Antigravity is never blocked.
"""

import json
import os
import socket
import sys


HOST = os.environ.get("REAR_EYES_HOST", "127.0.0.1")
PORT = int(os.environ.get("REAR_EYES_PORT", "18765"))


def post_json(path, payload_dict):
    body = json.dumps(payload_dict, ensure_ascii=False).encode("utf-8")
    req = (
        f"POST {path} HTTP/1.1\r\n"
        f"Host: {HOST}:{PORT}\r\n"
        f"Content-Type: application/json\r\n"
        f"Content-Length: {len(body)}\r\n"
        f"Connection: close\r\n"
        f"\r\n"
    ).encode("ascii") + body

    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(0.18)
    try:
        sock.connect((HOST, PORT))
        sock.sendall(req)
        try:
            sock.recv(128)
        except Exception:
            pass
    finally:
        try:
            sock.close()
        except Exception:
            pass


def read_last_planner_message(transcript_path):
    if not transcript_path or not os.path.exists(transcript_path):
        return ""
    try:
        with open(transcript_path, "rb") as fp:
            fp.seek(0, os.SEEK_END)
            size = fp.tell()
            fp.seek(max(0, size - 131072))
            chunk = fp.read().decode("utf-8", errors="ignore")
        for line in reversed(chunk.splitlines()):
            line = line.strip()
            if not line.startswith("{"):
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            if obj.get("type") == "PLANNER_RESPONSE":
                content = obj.get("content")
                if isinstance(content, str) and content.strip():
                    return content.strip()[:1200]
    except Exception:
        pass
    return ""


def extract_ask_question_payload(tool_call):
    args = tool_call.get("args") if isinstance(tool_call, dict) else None
    questions = args.get("questions") if isinstance(args, dict) else None
    if not isinstance(questions, list) or not questions:
        return "Antigravity 需要你回答一个问题", []
    lines = []
    options = []
    for idx, q in enumerate(questions):
        if not isinstance(q, dict):
            continue
        q_text = str(q.get("question", "")).strip()
        if q_text:
            prefix = f"{idx + 1}. " if len(questions) > 1 else ""
            lines.append(prefix + q_text)
        opts = q.get("options")
        if isinstance(opts, list):
            for opt in opts:
                s = str(opt).strip()
                if s and s not in options and len(options) < 6:
                    options.append(s)
    return ("\n".join(lines) or "Antigravity 需要你的选择"), options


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
    transcript_path = data.get("transcriptPath", "")

    if hook_name == "PreToolUse":
        tool_call = data.get("toolCall") or {}
        tool_name = str(tool_call.get("name", "")).lower()
        if tool_name == "ask_question":
            q_text, opts = extract_ask_question_payload(tool_call)
            try:
                post_json(
                    "/api/interaction",
                    {
                        "source": "antigravity",
                        "sessionId": conv_id,
                        "kind": "question",
                        "title": "Antigravity 正在等待你的选择",
                        "content": q_text,
                        "options": opts,
                    },
                )
            except Exception:
                pass
        sys.stdout.write("{}\n")
        sys.stdout.flush()
        return

    event = None
    detail = hook_name
    message = ""

    if hook_name in ("PreInvocation", "PostToolUse", "PostInvocation"):
        event = "working"
    elif hook_name == "Stop":
        if term_reason == "USER_CANCELED":
            event = "idle"
        else:
            event = "completed"
            message = read_last_planner_message(transcript_path)
        detail = f"Stop:{term_reason or 'DONE'}"
    elif hook_name == "SessionStart":
        event = "idle"

    if event is not None:
        try:
            post_json(
                "/api/event",
                {
                    "source": "antigravity",
                    "event": event,
                    "sessionId": conv_id,
                    "detail": detail,
                    "message": message,
                },
            )
        except Exception:
            pass

    sys.stdout.write("{}\n")
    sys.stdout.flush()


if __name__ == "__main__":
    main()
