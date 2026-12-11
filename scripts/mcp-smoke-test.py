"""MCP smoke test over both transports: python scripts/mcp-smoke-test.py [http://localhost:18080]

1. Streamable HTTP (stateless) at /mcp: initialize, tools/list (the 18 tools), backup_prompt, search_prompts.
2. SSE at /sse + /mcp/message: endpoint event, initialize, tools/list.
3. A foreign Origin is refused (403).
Creates its own workspace and deletes it afterwards.
"""
import json
import urllib.request
import uuid

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # works with PYTHONSAFEPATH too
from pb_client import BASE, check, request, run  # noqa: E402


WS = f"mcp-smoke-{uuid.uuid4().hex[:8]}"
EXPECTED_TOOLS = {"backup_prompt", "search_prompts", "get_prompt", "list_workspaces", "save_note", "search_notes",
                  "get_note", "promote_prompt_to_note", "list_notebooks", "star_prompt", "get_conversation",
                  "list_conversations", "search_code", "search_highlights", "set_reminder", "suggest_change",
                  "list_checklists", "tick_checklist_item"}
STREAMABLE_HEADERS = {"Accept": "application/json, text/event-stream"}


def rpc(method, params=None, rid=1):
    body = {"jsonrpc": "2.0", "id": rid, "method": method}
    if params is not None:
        body["params"] = params
    _, result = request("POST", "/mcp", body, headers=STREAMABLE_HEADERS, expect=200)
    if isinstance(result, str):  # tolerate an SSE-framed single response
        result = json.loads(next(line[5:] for line in result.splitlines() if line.startswith("data:")))
    if "error" in result:
        raise AssertionError(f"{method}: {result['error']}")
    return result["result"]


def tool_text(result):
    check(not result.get("isError"), "tool call succeeded")
    return result["content"][0]["text"]


def streamable():
    init = rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                              "clientInfo": {"name": "mcp-smoke-test", "version": "1"}})
    check(init["serverInfo"]["name"] == "prompt-backup", "streamable: server name is prompt-backup")
    names = {t["name"] for t in rpc("tools/list", rid=2)["tools"]}
    check(names == EXPECTED_TOOLS, f"streamable: exactly the {len(EXPECTED_TOOLS)} tools (missing: "
                                   f"{sorted(EXPECTED_TOOLS - names)}, unexpected: {sorted(names - EXPECTED_TOOLS)})")
    text = tool_text(rpc("tools/call", {"name": "backup_prompt", "arguments": {
        "workspace": WS, "prompt": "smoke: is MCP backup working?", "response": "Yes.\r\n", "source": "smoke"}}, rid=3))
    check(text.startswith("Backed up as #"), "streamable: backup_prompt stored the exchange")
    found = json.loads(tool_text(rpc("tools/call", {"name": "search_prompts",
                                                    "arguments": {"query": "smoke backup", "workspace": WS}}, rid=4)))
    check(found["total"] == 1, "streamable: search_prompts finds it")


def sse():
    stream = urllib.request.urlopen(urllib.request.Request(BASE + "/sse", headers={"Accept": "text/event-stream"}),
                                    timeout=30)

    def next_event():
        event, data = None, []
        while True:
            line = stream.readline().decode("utf-8").rstrip("\r\n")
            if line.startswith("event:"):
                event = line[6:].strip()
            elif line.startswith("data:"):
                data.append(line[5:].strip())
            elif line == "" and data:
                return event, "\n".join(data)

    event, endpoint = next_event()
    check(event == "endpoint" and "/mcp/message" in endpoint, "sse: endpoint event announces /mcp/message")
    url = endpoint if endpoint.startswith("http") else BASE + endpoint

    def post(body):
        req = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=30).read()

    post({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
        "protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "mcp-smoke-test", "version": "1"}}})
    _, data = next_event()
    check(json.loads(data)["result"]["serverInfo"]["name"] == "prompt-backup", "sse: initialize answered")
    post({"jsonrpc": "2.0", "method": "notifications/initialized"})
    post({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
    _, data = next_event()
    names = {t["name"] for t in json.loads(data)["result"]["tools"]}
    check(names == EXPECTED_TOOLS, f"sse: exactly the {len(EXPECTED_TOOLS)} tools (missing: "
                                   f"{sorted(EXPECTED_TOOLS - names)}, unexpected: {sorted(names - EXPECTED_TOOLS)})")
    stream.close()


def origin_guard():
    status, _ = request("POST", "/mcp", {"jsonrpc": "2.0", "id": 9, "method": "tools/list"},
                        headers={**STREAMABLE_HEADERS, "Origin": "https://evil.example"})
    check(status == 403, "a foreign Origin is refused")


def main():
    try:
        streamable()
        sse()
        origin_guard()
    finally:
        _, listing = request("GET", "/api/workspaces")
        for w in listing or []:
            if w["name"] == WS:
                request("DELETE", f"/api/workspaces/{w['id']}", expect=204)
        print(f"cleaned up {WS}")


if __name__ == "__main__":
    run(main)
