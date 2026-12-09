"""
Ultra-fast, strictly passive Antigravity lifecycle hook reporter.
Run with `python -S antigravity_hook.py`.

Security & Safety Design:
  - Strictly read-only / observational: reports PreInvocation, PostToolUse, Stop, and
    SessionStart events to localhost (127.0.0.1:18765).
  - Never intercepts or alters PreToolUse decisions; ALWAYS outputs `{}` so Antigravity
    permission checks and execution flows are never blocked or bypassed.
"""

import json
import os
import socket
import sys


HOST = os.environ.get("REAR_EYES_HOST", "127.0.0.1")
PORT = int(os.environ.get("REAR_EYES_PORT", "18765"))
MAX_MESSAGE_CHARS = 16000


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
    sock.settimeout(0.45)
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


def _resolve_transcript_path(transcript_path, conv_id):
    if transcript_path and os.path.exists(transcript_path):
        return transcript_path
    if conv_id:
        home = os.path.expanduser("~")
        for prod in ("antigravity", "antigravity-ide", "antigravity-cli"):
            cand = os.path.join(
                home, ".gemini", prod, "brain", conv_id, ".system_generated", "logs", "transcript.jsonl"
            )
            if os.path.exists(cand):
                return cand
    return ""


def _read_full_step(transcript_path, step_index):
    full_path = os.path.join(os.path.dirname(transcript_path), "transcript_full.jsonl")
    if not os.path.exists(full_path):
        return None
    try:
        with open(full_path, "rb") as fp:
            fp.seek(0, os.SEEK_END)
            size = fp.tell()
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


def read_last_planner_message(transcript_path, conv_id=""):
    path = _resolve_transcript_path(transcript_path, conv_id)
    if not path:
        return ""
    try:
        with open(path, "rb") as fp:
            fp.seek(0, os.SEEK_END)
            size = fp.tell()
            fp.seek(max(0, size - 262144))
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
                trunc = obj.get("truncated_fields")
                if isinstance(trunc, list) and "content" in trunc:
                    full_obj = _read_full_step(path, obj.get("step_index"))
                    if isinstance(full_obj, dict):
                        obj = full_obj
                content = obj.get("content")
                if isinstance(content, str) and content.strip():
                    return content.strip()[:MAX_MESSAGE_CHARS]
    except Exception:
        pass
    return ""


def _extract_session_label(data):
    ws = data.get("workspacePaths")
    if isinstance(ws, list) and ws:
        base = os.path.basename(str(ws[0]).rstrip("\\/"))
        if base:
            return base[:36]
    cwd = data.get("cwd")
    if isinstance(cwd, str) and cwd.strip():
        base = os.path.basename(cwd.strip().rstrip("\\/"))
        if base:
            return base[:36]
    return ""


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
    session_label = _extract_session_label(data)

    event = None
    detail = hook_name
    message = ""
    tool_call_id = ""

    if hook_name == "PostToolUse":
        event = "working"
        tool_call = data.get("toolCall") or {}
        tool_call_id = str(tool_call.get("id") or "")
        t_name = str(tool_call.get("name") or "")
        if t_name:
            detail = f"PostToolUse:{t_name}"
    elif hook_name in ("PreInvocation", "PostInvocation"):
        event = "working"
    elif hook_name == "Stop":
        if term_reason == "USER_CANCELED":
            event = "idle"
        else:
            event = "completed"
            message = read_last_planner_message(transcript_path, conv_id)
        detail = f"Stop:{term_reason or 'DONE'}"
    elif hook_name == "SessionStart":
        event = "idle"

    if event is not None:
        try:
            payload = {
                "source": "antigravity",
                "event": event,
                "sessionId": conv_id,
                "sessionLabel": session_label,
                "detail": detail,
                "message": message,
            }
            if tool_call_id:
                payload["toolCallId"] = tool_call_id
            post_json("/api/event", payload)
        except Exception:
            pass

    sys.stdout.write("{}\n")
    sys.stdout.flush()


if __name__ == "__main__":
    main()
