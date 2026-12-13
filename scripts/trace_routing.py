#!/usr/bin/env python3
"""Trace of how backends join, leave and recover (DP-06, statement 3.3): for the report and video.

    scripts/trace_routing.py --gateway http://10.0.0.10:8080 --consul http://10.0.0.10:8500 \
        --out runs/<run_id>/raw/routing.jsonl            # until Ctrl-C

Every 100 ms it looks at the health of each instance in Consul, the pool nginx is really using
(/gateway/pool) and one search through the gateway. It prints and saves one JSON line per CHANGE:

    {"t": ..., "event": "health",  "instance": "search-pc2", "from": "passing", "to": "critical"}
    {"t": ..., "event": "pool",    "instance": "search-pc2", "change": "out", "after_health_s": 0.12}
    {"t": ..., "event": "request", "outcome": "pc1 200 v7", "request_id": "trace-000123"}

On Ctrl-C it prints the propagation times (from the change in Consul to the change in the pool) and
how many requests failed. Only Python 3, no packages.
"""
import argparse
import json
import signal
import sys
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone


def get(url, headers=None, timeout=10):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers=headers or {}), timeout=timeout) as r:
            return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


def health(entry):
    """As Consul decides it: the worst of the checks; maintenance is told apart."""
    checks = entry["Checks"]
    if any(c["CheckID"].startswith("_service_maintenance") for c in checks):
        return "maintenance"
    states = {c["Status"] for c in checks}
    return "critical" if "critical" in states else "warning" if "warning" in states else "passing"


class Trace:
    def __init__(self, out):
        self.out, self.lock, self.stop = out, threading.Lock(), threading.Event()
        self.health, self.pool, self.changed_at = {}, None, {}
        self.times, self.requests, self.failed = [], 0, 0

    def event(self, kind, **fields):
        line = json.dumps({"t": datetime.now(timezone.utc).isoformat(timespec="milliseconds"), "event": kind, **fields})
        with self.lock:
            print(line, flush=True)
            if self.out:
                print(line, file=self.out, flush=True)

    def every(self, seconds, work, name):
        problem = None
        while not self.stop.is_set():
            try:
                work()
                now = None
            except Exception as e:      # an observer that stops observing is worse than a wrong line
                now = f"{type(e).__name__}: {e}"
            if now != problem:
                self.event("observer", source=name, problem=now)
                problem = now
            self.stop.wait(seconds)

    def watch_consul(self, consul):
        status, body, _ = get(f"{consul}/v1/health/service/search")
        if status != 200:
            raise RuntimeError(f"Consul answered {status}")
        seen = {e["Service"]["ID"]: health(e) for e in json.loads(body)}
        for instance in sorted(seen.keys() | self.health.keys()):
            before, after = self.health.get(instance, "absent"), seen.get(instance, "absent")
            if before != after:
                self.changed_at[instance] = time.monotonic()
                self.event("health", instance=instance, **{"from": before, "to": after})
        self.health = seen

    def watch_pool(self, gateway):
        status, body, _ = get(f"{gateway}/gateway/pool")
        if status != 200:
            raise RuntimeError(f"the gateway answered {status}")
        seen = {s["id"] for s in json.loads(body)["pool"]}
        before = self.pool if self.pool is not None else set()
        for instance in sorted(seen ^ before):
            change = "in" if instance in seen else "out"
            took = None
            if self.pool is not None and instance in self.changed_at:
                took = round(time.monotonic() - self.changed_at[instance], 3)
                self.times.append((instance, change, took))
            self.event("pool", instance=instance, change=change, after_health_s=took)
        self.pool = seen

    def probe(self, url):
        last = [None]

        def once():
            self.requests += 1
            request_id = f"trace-{self.requests:06d}"
            try:
                status, body, headers = get(url, {"X-Request-Id": request_id})
                outcome = f"{status} v{headers.get('X-Index-Version', '-')}"
                who = headers.get("X-Served-By", "-")
            except Exception as e:
                status, outcome, who = 0, type(e).__name__, "-"
            if status != 200:
                self.failed += 1
            # Which worker answers changes all the time: a change is a new outcome, or a new version.
            if outcome != last[0]:
                self.event("request", outcome=outcome, served_by=who, request_id=request_id)
                last[0] = outcome
        return once


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--gateway", default="http://localhost:8080")
    parser.add_argument("--consul", default="http://localhost:8500")
    parser.add_argument("--query", default="/api/search?q=whale&limit=1")
    parser.add_argument("--out", type=argparse.FileType("a"))
    parser.add_argument("--seconds", type=float, help="stop by itself after this time")
    args = parser.parse_args()
    trace = Trace(args.out)
    for seconds, work, name in ((0.1, lambda: trace.watch_consul(args.consul), "consul"),
                                (0.1, lambda: trace.watch_pool(args.gateway), "gateway"),
                                (0.1, trace.probe(args.gateway + args.query), "probe")):
        threading.Thread(target=trace.every, args=(seconds, work, name), daemon=True).start()
    for stop in (signal.SIGINT, signal.SIGTERM):
        signal.signal(stop, lambda *_: trace.stop.set())
    trace.stop.wait(args.seconds)
    trace.stop.set()
    time.sleep(0.2)
    print(f"\nrequests: {trace.requests}, not 200: {trace.failed}", file=sys.stderr)
    for instance, change, took in trace.times:
        print(f"{instance} {change}: {took:.2f} s after its health changed in Consul", file=sys.stderr)


if __name__ == "__main__":
    main()
