#!/usr/bin/env python3
"""
Reborn outage monitor. Runs every few minutes on GitHub Actions.

Checks the Reborn server and keeps status.json up to date automatically:
  - server not answering at all, on every attempt  -> "outage"
  - server answers but a live channel won't play    -> "issue"   (needs MONITOR_USER / MONITOR_PASS)
  - all fine                                        -> "ok"

A message written by hand (level not "ok" and no "auto": true) is never overwritten,
so you can still post your own notices.

Prints CHANGED=1 to $GITHUB_OUTPUT when status.json was rewritten.
"""
import json
import os
import socket
import sys
import time
import urllib.parse
import urllib.request
import urllib.error
from datetime import datetime, timezone

SERVER = os.environ.get("PROVIDER_SERVER", "").strip().rstrip("/")
USER = os.environ.get("MONITOR_USER", "").strip()
PASS = os.environ.get("MONITOR_PASS", "").strip()
STATUS_FILE = os.environ.get("STATUS_FILE", "status.json")
UA = "RebornDoctor-Monitor/1.0"

OUTAGE_MSG = "Reborn is having a problem right now and we're already working on it. You don't need to change anything — it'll come back on its own."
ISSUE_MSG = "Some channels may not be loading properly right now. We're looking into it."


def log(*a):
    print(datetime.now(timezone.utc).strftime("%H:%M:%S"), *a, flush=True)


def request(url, timeout=12, read_bytes=None, read_seconds=None):
    """Returns (status_code, body_bytes). status_code 0 = no answer at all (DNS/connect/timeout)."""
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:   # follows redirects, incl. http->https
            if read_seconds:
                got = b""
                end = time.time() + read_seconds
                while time.time() < end and len(got) < (read_bytes or 10**9):
                    chunk = r.read(64 * 1024)
                    if not chunk:
                        break
                    got += chunk
                return r.status, got
            return r.status, r.read(read_bytes or 2_000_000)
    except urllib.error.HTTPError as e:
        return e.code, b""
    except (urllib.error.URLError, socket.timeout, TimeoutError, ConnectionError, OSError) as e:
        log("  no answer:", type(e).__name__, str(e)[:120])
        return 0, b""


def server_answers():
    """Any HTTP reply counts as 'up' (even 403 — some servers block data-centre IPs like GitHub's)."""
    url = f"{SERVER}/player_api.php"
    if USER:
        url += "?" + urllib.parse.urlencode({"username": USER, "password": PASS})
    for attempt in range(4):           # ~90 seconds of retries before calling it an outage
        code, body = request(url)
        log(f"server attempt {attempt + 1}: HTTP {code}")
        if code and code < 500:
            return True, code, body
        time.sleep(25)
    return False, 0, b""


def stream_plays(body):
    """With a test login: does a real live channel deliver data? Returns True/False/None (couldn't test)."""
    try:
        info = json.loads(body or b"{}")
        if int((info.get("user_info") or {}).get("auth", 0)) != 1:
            log("monitor login not accepted — skipping stream test")
            return None
    except Exception:
        return None
    q = urllib.parse.urlencode({"username": USER, "password": PASS})
    code, cats = request(f"{SERVER}/player_api.php?{q}&action=get_live_categories")
    if code != 200:
        return None
    try:
        cats = json.loads(cats)
        pick = next((c for c in cats if any(w in c.get("category_name", "").lower() for w in ("news", "entertain"))), cats[0])
        code, streams = request(f"{SERVER}/player_api.php?{q}&action=get_live_streams&category_id={pick['category_id']}")
        streams = json.loads(streams)
    except Exception:
        return None
    for s in streams[:3]:              # try up to 3 channels before blaming the server
        sid = s.get("stream_id")
        u = f"{SERVER}/live/{urllib.parse.quote(USER)}/{urllib.parse.quote(PASS)}/{sid}.ts"
        code, data = request(u, timeout=15, read_bytes=3_000_000, read_seconds=8)
        log(f"stream {sid}: HTTP {code}, {len(data)} bytes")
        if code == 403:
            return None                # probably GitHub's IP being refused — can't judge
        if code == 200 and len(data) > 150_000:
            return True
    return False


def main():
    if not SERVER:
        log("PROVIDER_SERVER secret not set — nothing to check")
        return
    try:
        with open(STATUS_FILE) as f:
            current = json.load(f)
    except Exception:
        current = {"level": "ok", "message": ""}

    if current.get("level", "ok") != "ok" and not current.get("auto"):
        log("Manual notice in place — leaving it alone:", current.get("message"))
        return

    up, code, body = server_answers()
    if not up:
        new = {"level": "outage", "message": OUTAGE_MSG}
    elif USER:
        plays = stream_plays(body)
        new = {"level": "issue", "message": ISSUE_MSG} if plays is False else {"level": "ok", "message": ""}
    else:
        new = {"level": "ok", "message": ""}

    if new["level"] == current.get("level", "ok") and new["message"] == current.get("message", ""):
        log("No change:", new["level"])
        return

    if new["level"] != "ok":
        new["auto"] = True
        new["since"] = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    with open(STATUS_FILE, "w") as f:
        json.dump(new, f, indent=2)
        f.write("\n")
    log("STATUS CHANGED ->", new["level"])
    out = os.environ.get("GITHUB_OUTPUT")
    if out:
        with open(out, "a") as f:
            f.write("CHANGED=1\n")
            f.write(f"LEVEL={new['level']}\n")


if __name__ == "__main__":
    main()
