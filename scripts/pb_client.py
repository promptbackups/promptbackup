"""Tiny stdlib-only helpers shared by the smoke scripts (no pip install needed)."""
import json
import sys
import urllib.error
import urllib.request

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:18080").rstrip("/")


def request(method, path, body=None, headers=None, expect=None):
    data = None if body is None else json.dumps(body).encode("utf-8")
    hdrs = {"Accept": "application/json"}
    if body is not None:
        hdrs["Content-Type"] = "application/json"
    hdrs.update(headers or {})
    req = urllib.request.Request(BASE + path, data=data, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            status, raw = resp.status, resp.read()
    except urllib.error.HTTPError as e:
        status, raw = e.code, e.read()
    if expect is not None and status != expect:
        raise AssertionError(f"{method} {path}: expected {expect}, got {status}: {raw[:400]!r}")
    if not raw:
        return status, None
    try:
        return status, json.loads(raw.decode("utf-8"))
    except ValueError:
        return status, raw.decode("utf-8", "replace")


def check(condition, message):
    if not condition:
        raise AssertionError(message)
    print(f"ok - {message}")


def run(main):
    try:
        main()
    except AssertionError as e:
        print(f"FAIL - {e}")
        sys.exit(1)
    print("all checks passed")
