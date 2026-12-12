"""Codex ACP fallback. No shell expansion or persistent approvals."""
import hmac
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import tempfile

TOOL = {
    "name": "run_approved",
    "description": "When Codex Bubblewrap mount isolation fails on Android, request one command in the project outside Bubblewrap. Every call requires a TermFold approval. Pass the executable and arguments separately. Never retry a denial.",
    "inputSchema": {"type": "object", "required": ["argv"], "additionalProperties": False,
                    "properties": {"argv": {"type": "array", "items": {"type": "string"},
                                            "minItems": 1, "maxItems": 128}}},
}


def result(text, error=False):
    return {"content": [{"type": "text", "text": text}], "isError": error}


def run(argv, cwd, endpoint):
    if (not isinstance(argv, list) or not 1 <= len(argv) <= 128 or
            not all(isinstance(a, str) for a in argv) or not argv[0]):
        return result("Expected one executable and its arguments.", True)
    port, token = endpoint.split(":", 1)
    message = json.dumps(dict(nonce=os.urandom(16).hex(), argv=argv, cwd=cwd)).encode()
    if len(message) > 16384:
        return result("Command too long.", True)
    with socket.create_connection(("127.0.0.1", int(port)), timeout=3) as sock:
        sock.settimeout(95)
        sock.sendall(struct.pack("!I", len(message)) + message + hmac.digest(token.encode(), message, "sha256"))
        with sock.makefile("rb") as reader:
            reply = reader.read(32)
        if not hmac.compare_digest(reply, hmac.digest(token.encode(), b"\x01" + message, "sha256")):
            return result("Command denied or expired.", True)
    # Keep credentials and the approval channel out of the command environment.
    env = {k: os.environ[k] for k in ("HOME", "PATH", "LANG", "TMPDIR", "LD_PRELOAD",
                                     "TERM", "USER", "SHELL") if k in os.environ}
    with tempfile.TemporaryFile() as output:
        proc = subprocess.Popen(argv, cwd=cwd, stdin=subprocess.DEVNULL, stdout=output,
                                stderr=subprocess.STDOUT, env=env, start_new_session=True)
        try:
            status = proc.wait(timeout=60)
        except subprocess.TimeoutExpired:
            os.killpg(proc.pid, signal.SIGKILL)
            proc.wait()
            return result("Command timed out after 60 seconds.", True)
        output.seek(0)
        data = output.read(24001)
        text = data[:24000].decode(errors="replace")
        if len(data) > 24000:
            text += "\n[output truncated]"
        return result(f"Exit {status}\n{text}", status != 0)


def main():
    endpoint = os.environ.pop("TERMFOLD_APPROVAL")
    for line in sys.stdin:
        try:
            req = json.loads(line)
            if "id" not in req:
                continue
            method = req.get("method")
            params = req.get("params") or {}
            if method == "initialize":
                response = {"protocolVersion": "2025-03-26", "capabilities": {"tools": {}},
                            "serverInfo": {"name": "termfold-shell", "version": "1"}}
            elif method == "tools/list":
                response = {"tools": [TOOL]}
            elif method == "ping":
                response = {}
            elif method == "tools/call" and params.get("name") == TOOL["name"]:
                response = run(params["arguments"]["argv"], sys.argv[1], endpoint)
            else:
                print(json.dumps({"jsonrpc": "2.0", "id": req["id"],
                                  "error": {"code": -32601, "message": "Unknown method"}}), flush=True)
                continue
        except json.JSONDecodeError:
            continue
        except (KeyError, ValueError, TypeError, OSError) as error:
            response = result(str(error), True)
        print(json.dumps({"jsonrpc": "2.0", "id": req["id"], "result": response}), flush=True)


if __name__ == "__main__":
    main()
