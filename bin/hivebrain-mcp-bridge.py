#!/usr/bin/env python3
"""Brug van MCP stdio naar MCP streamable HTTP.

Leest JSON-RPC-berichten (één per regel) van stdin, POST ze naar de Hivebrain-endpoint en schrijft de antwoorden
(één per regel) naar stdout. Alleen standaardbibliotheek. Berichten worden na elkaar afgehandeld; Hivebrain-tools
retourneren direct (fases draaien op de achtergrond), dus dat is genoeg.
"""
import json
import sys
import urllib.error
import urllib.request

url = sys.argv[1]
session_id = None


def log(message):
    print(f"hivebrain-mcp: {message}", file=sys.stderr, flush=True)


def emit(message):
    sys.stdout.write(json.dumps(message, ensure_ascii=False, separators=(",", ":")) + "\n")
    sys.stdout.flush()


def error_reply(request_id, text):
    emit({"jsonrpc": "2.0", "id": request_id, "error": {"code": -32000, "message": text}})


def messages_from(body, content_type):
    """Haal JSON-RPC-berichten uit een JSON- of SSE-antwoord."""
    if not body.strip():
        return []
    if "text/event-stream" in content_type:
        found = []
        for line in body.splitlines():
            if line.startswith("data:"):
                payload = line[5:].strip()
                if payload:
                    found.append(json.loads(payload))
        return found
    parsed = json.loads(body)
    return parsed if isinstance(parsed, list) else [parsed]


def forward(message):
    global session_id
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
    }
    if session_id:
        headers["Mcp-Session-Id"] = session_id
    request = urllib.request.Request(url, data=json.dumps(message).encode("utf-8"), headers=headers, method="POST")
    with urllib.request.urlopen(request, timeout=600) as response:
        session_id = response.headers.get("Mcp-Session-Id") or session_id
        body = response.read().decode("utf-8")
        for reply in messages_from(body, response.headers.get("Content-Type", "")):
            emit(reply)


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except json.JSONDecodeError:
            log(f"ongeldig bericht genegeerd: {line[:200]}")
            continue
        request_id = message.get("id") if isinstance(message, dict) else None
        try:
            forward(message)
        except urllib.error.HTTPError as e:
            log(f"HTTP {e.code} van {url}")
            if request_id is not None:
                error_reply(request_id, f"Hivebrain antwoordde met HTTP {e.code}")
        except Exception as e:  # noqa: BLE001 - elk transportprobleem moet als JSON-RPC-fout terugkomen
            log(f"{type(e).__name__}: {e}")
            if request_id is not None:
                error_reply(request_id, f"Hivebrain niet bereikbaar: {e}")


if __name__ == "__main__":
    main()
