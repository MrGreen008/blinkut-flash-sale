"""Small MCP protocol client for local demonstrations, authenticated via MCP_TOKEN."""
import argparse
import json
import os
import urllib.request


def invoke(method, params=None, request_id=None, version=None, url=None, token=None):
    message = {"jsonrpc": "2.0", "method": method, "params": params or {}}
    if request_id is not None:
        message["id"] = request_id
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
               "Authorization": "Bearer " + token}
    if version:
        headers["MCP-Protocol-Version"] = version
    req = urllib.request.Request(url, json.dumps(message).encode(), headers, method="POST")
    with urllib.request.urlopen(req, timeout=65) as response:
        raw = response.read(4_000_000)
        if not raw:
            return None
        reply = json.loads(raw)
    if "error" in reply:
        raise RuntimeError(reply["error"].get("message", "MCP request failed"))
    return reply.get("result")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", default="http://127.0.0.1:8000/mcp")
    parser.add_argument("tool", nargs="?", default="list")
    parser.add_argument("arguments", nargs="?", default="{}")
    args = parser.parse_args()
    token = os.environ["MCP_TOKEN"]
    initial = invoke("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                   "clientInfo": {"name": "blinkut-demo", "version": "1.0"}},
                     1, url=args.url, token=token)
    version = initial["protocolVersion"]
    invoke("notifications/initialized", version=version, url=args.url, token=token)
    if args.tool == "list":
        result = invoke("tools/list", request_id=2, version=version, url=args.url, token=token)
    else:
        result = invoke("tools/call", {"name": args.tool, "arguments": json.loads(args.arguments)},
                        2, version=version, url=args.url, token=token)
    print(json.dumps(result, indent=2))
    if result.get("isError"):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
