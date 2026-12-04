"""Workspaces, notebooks, notes and promotion end to end: python scripts/test-workspace-notes.py [base-url]

Creates its own workspaces and deletes them afterwards.
"""
import uuid

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # works with PYTHONSAFEPATH too
from pb_client import check, request, run  # noqa: E402


SUFFIX = uuid.uuid4().hex[:8]
WS, WS2 = f"notes-{SUFFIX}", f"notes-moved-{SUFFIX}"


def main():
    try:
        _, ws = request("POST", "/api/workspaces", {"name": WS, "path": f"/src/{WS}"}, expect=201)
        check(ws["path"] == f"/src/{WS}", "workspace created with a path")
        request("POST", "/api/workspaces", {"name": WS.upper()}, expect=409)
        check(True, "duplicate workspace name (case-insensitive) is rejected")

        _, nb = request("POST", "/api/notebooks", {"workspaceId": ws["id"], "name": "Design"}, expect=201)
        _, note = request("POST", "/api/notes", {"notebookId": nb["id"], "content": "## *Decision*: use Kafka\r\n"},
                          expect=201)
        check(note["title"] == "Decision: use Kafka" and note["notebook"] == "Design", "title derived, notebook kept")
        check(note["content"] == "## *Decision*: use Kafka\r\n", "note content verbatim")

        _, prompt = request("POST", "/api/prompts", {"workspace": WS, "prompt": "How do we retry?",
                                                     "response": "Use a DLT.", "model": "gpt-5.1", "tags": ["kafka"]},
                            expect=201)
        _, promoted = request("POST", f"/api/prompts/{prompt['id']}/promote", {}, expect=201)
        check(promoted["source"] == "from-prompt" and promoted["sourcePrompt"] == "How do we retry?"
              and promoted["notebook"] == "General" and promoted["tags"][:1] == ["kafka"]
              and "retry" in promoted["tags"], "prompt promoted to a note (its tags, incl. the extracted 'retry')")

        _, ws2 = request("POST", "/api/workspaces", {"name": WS2}, expect=201)
        _, moved = request("PUT", f"/api/notes/{note['id']}", {"notebook": "Archive", "workspaceId": ws2["id"]},
                           expect=200)
        check(moved["workspace"] == WS2 and moved["notebook"] == "Archive", "note moved, notebook auto-created")

        request("DELETE", f"/api/prompts/{prompt['id']}", expect=204)
        _, kept = request("GET", f"/api/notes/{promoted['id']}", expect=200)
        check(kept["sourcePromptId"] is None and kept["sourcePrompt"] == "How do we retry?",
              "deleting the prompt keeps the promoted note")

        _, found = request("GET", f"/api/notes/search?workspaceId={ws['id']}&q=retry", expect=200)
        check(found["total"] == 1, "note search finds the promoted note")

        _, listing = request("GET", "/api/workspaces", expect=200)
        counts = {w["name"]: w["noteCount"] for w in listing}
        check(counts.get(WS) == 1 and counts.get(WS2) == 1, "workspace note counts follow the move")
    finally:
        _, listing = request("GET", "/api/workspaces")
        for w in listing or []:
            if w["name"] in (WS, WS2):
                request("DELETE", f"/api/workspaces/{w['id']}", expect=204)
        print(f"cleaned up {WS}, {WS2}")


if __name__ == "__main__":
    run(main)
