#!/usr/bin/env python3
"""Small command line client for the orchestrator. Run with no arguments for help."""
import json, os, sys, urllib.request, urllib.error

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASE = "http://localhost:8080/api"
HELP = """orc.py start SCENARIO "requirement" [--claude|--local|--replay] [--inject-failure]
orc.py status RUN            orc.py show RUN NODE       orc.py events RUN
orc.py approve RUN YOUR_NAME "reason"                   orc.py reject RUN YOUR_NAME "reason"
orc.py answer RUN "answers"  orc.py change RUN "new requirement"
orc.py retry RUN [live|claude|local|replay]   orc.py cancel RUN      orc.py metrics"""

def call(path, body=None, post=False):
    headers = {"Content-Type": "application/json"}
    if body is not None or post:
        with open(os.path.join(ROOT, "runs", "reviewer-token")) as f:
            headers["X-Reviewer-Token"] = f.read().strip()
    data = json.dumps(body or {}).encode() if body is not None or post else None
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + path, data, headers)) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        sys.exit(f"{e.code}: {e.read().decode()}")

def show(run):
    print(f"run {run['id']}  {run['status']}  revision {run['revision']}  mode {run['mode']}")
    for n in run["nodes"]:
        print(f"  {n['id']:14} {n['state']:17} attempts {n['attempts']}")

def main(a):
    if not a: return print(HELP)
    cmd, rest = a[0], a[1:]
    if cmd == "start":
        show(call("/runs", {"scenario": rest[0], "requirement": rest[1],
                            "mode": "replay" if "--replay" in rest else "local" if "--local" in rest else "claude" if "--claude" in rest else "live",
                            "injectFailure": "--inject-failure" in rest}))
    elif cmd == "status": show(call(f"/runs/{rest[0]}"))
    elif cmd == "show": print(json.dumps(call(f"/runs/{rest[0]}/artifacts/{rest[1]}"), indent=2))
    elif cmd == "events":
        for e in call(f"/runs/{rest[0]}/events"):
            print(e["seq"], e["actor"], e.get("node") or "-", e["to"], e["reason"][:160].replace("\n", " "))
    elif cmd in ("approve", "reject"):
        run = call(f"/runs/{rest[0]}")
        waiting = [n["id"] for n in run["nodes"] if n["state"] == "WAITING_APPROVAL"]
        if not waiting: sys.exit("Nothing is waiting for approval")
        show(call(f"/runs/{rest[0]}/approve", {"node": waiting[0], "approved": cmd == "approve", "reviewer": rest[1],
                  "reason": rest[2], "revision": run["revision"], "planHash": run["planHash"]}))
    elif cmd == "answer": show(call(f"/runs/{rest[0]}/clarify", {"text": rest[1]}))
    elif cmd == "change": show(call(f"/runs/{rest[0]}/replan", {"text": rest[1]}))
    elif cmd == "retry": show(call(f"/runs/{rest[0]}/retry", {"text": rest[1] if len(rest) > 1 else ""}))
    elif cmd == "cancel": show(call(f"/runs/{rest[0]}/cancel", post=True))
    elif cmd == "metrics": print(json.dumps(call("/metrics"), indent=2))
    else: print(HELP)

if __name__ == "__main__":
    main(sys.argv[1:])
