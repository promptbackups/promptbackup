"""Fidelity round trip against a running instance: python scripts/test-roundtrip.py [http://localhost:18080]

Prompt/response text must come back byte-for-byte: CRLF vs LF, tabs, trailing spaces, blank lines, Unicode, emoji,
Markdown and fenced code. Creates its own workspace and deletes it afterwards.
"""
import uuid

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # works with PYTHONSAFEPATH too
from pb_client import check, request, run  # noqa: E402


WS = f"roundtrip-{uuid.uuid4().hex[:8]}"

SAMPLES = [
    ("crlf", "line one\r\nline two\r\n", "answer\r\n\r\nwith blank line\r\n"),
    ("lf-tabs", "\tindented\n  two spaces  \n", "```python\ndef f():\n\treturn 1   \n```\n"),
    ("unicode", "naïve café — 東京 🚀", "Ünïcödé ✓  nbsp ​ zero-width"),
    ("markdown", "# Title\n\n* item\n> quote", "| a | b |\n|---|---|\n| 1 | 2 |\n"),
    ("trailing", "   leading and trailing   ", "\n\n\nonly newlines around\n\n\n"),
]


def main():
    ids = []
    try:
        for name, prompt, response in SAMPLES:
            _, created = request("POST", "/api/prompts", {"workspace": WS, "prompt": prompt, "response": response,
                                                           "tags": [name]}, expect=201)
            ids.append(created["id"])
            _, got = request("GET", f"/api/prompts/{created['id']}", expect=200)
            check(got["prompt"] == prompt and got["response"] == response, f"{name}: verbatim round trip")

        _, again = request("POST", "/api/prompts", {"workspace": WS.upper(), "prompt": SAMPLES[0][1],
                                                     "response": SAMPLES[0][2]}, expect=200)
        check(again["duplicate"] and again["message"] == "Already backed up", "identical exchange is deduplicated")

        _, updated = request("PUT", f"/api/prompts/{ids[0]}", {"tags": ["edited"]}, expect=200)
        check(updated["prompt"] == SAMPLES[0][1] and updated["tags"] == ["edited"], "partial update keeps text")
    finally:
        _, ws = request("GET", "/api/workspaces")
        for w in ws or []:
            if w["name"].lower() == WS:
                request("DELETE", f"/api/workspaces/{w['id']}", expect=204)
        print(f"cleaned up workspace {WS}")


if __name__ == "__main__":
    run(main)
