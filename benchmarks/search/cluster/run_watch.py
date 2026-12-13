#!/usr/bin/env python3
"""Constant search load, with the time of what is done meanwhile (DP-09; also DP-11).

    run_watch.py --url http://10.0.0.13:8080 --consul http://10.0.0.13:8500 --design A \\
        --experiment fault-one-node

It sends --rate searches a second and traces the routing. While it runs, write what happens and
press Enter: the line is saved with its time, and starts a new PHASE of the results.

    fault backend-2 stopped           <- when it is done
    restored backend-2
    end                               <- finishes, and prints the summary

Scripts can do the same: --marks <file> follows a file where each line is "<ISO time> <text>" or
just text (CF-08's injector can write to it), and --seconds ends by itself. Only the lines added
during the run count: the file may have those of earlier runs. Leave 30 s or more
before the first mark: that phase, "baseline", is the reference. Everything goes to runs/<run_id>/.
"""
import argparse
import csv
import select
import signal
import subprocess
import sys
import time
from pathlib import Path

import analyze_watch
import runs as r


class Follower:
    """The lines added to a file from now on. It may not exist yet."""

    def __init__(self, path):
        self.path = path
        self.read = len(self.lines())

    def lines(self):
        return self.path.read_text().splitlines() if self.path and self.path.exists() else []

    def new(self):
        lines = self.lines()
        fresh, self.read = lines[self.read:], len(lines)
        return fresh


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--url", required=True)
    p.add_argument("--consul", help="to trace the routing too")
    p.add_argument("--design", required=True, choices=["A", "B"])
    p.add_argument("--experiment", required=True, help="for example fault-one-node")
    p.add_argument("--repetition", default=1, type=int)
    p.add_argument("--rate", default=20, type=int, help="searches a second")
    p.add_argument("--seconds", type=int, help="end by itself after this time")
    p.add_argument("--marks", type=Path)
    p.add_argument("--expected", type=Path, help="the file of run_search.py, to find wrong answers")
    p.add_argument("--queries", default=str(r.ROOT / "shared/queries.txt"))
    p.add_argument("--note", default="", help="what is expected to happen, written BEFORE")
    p.add_argument("--runs", default=str(r.ROOT / "runs"))
    a = p.parse_args()

    if a.expected and not a.expected.exists():
        r.fail(f"{a.expected} does not exist")
    try:
        members = r.pool(a.url)
    except OSError as e:
        r.fail(f"the gateway does not answer: {e}")
    folder, manifest = r.new_run(a.runs, a.design, a.experiment, a.repetition, url=a.url, instances=members,
                                 rate=a.rate, note=a.note)
    r.save(folder, manifest)
    raw = folder / "raw"
    marks, follower = [(r.now(), "baseline")], Follower(a.marks)
    children = [subprocess.Popen(r.java("watch", url=a.url, queries=a.queries, rate=a.rate, expected=a.expected,
                                        out=raw / "requests.csv"), start_new_session=True)]
    if a.consul:
        children.append(subprocess.Popen(
            [sys.executable, str(r.ROOT / "scripts/trace_routing.py"), "--gateway", a.url, "--consul", a.consul,
             "--out", str(raw / "routing.jsonl")], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            start_new_session=True))
    print(f"run {manifest['run_id']}: {a.rate} searches/s, {len(members)} instances. "
          "Write what you do and press Enter; 'end' to finish.", flush=True)

    def mark(text, at=None):
        marks.append((at or r.now(), text))
        print(f"  {marks[-1][0]:%H:%M:%S} UTC  {text}", flush=True)

    ending, started, keyboard = False, time.monotonic(), True
    try:
        while not ending and (a.seconds is None or time.monotonic() - started < a.seconds):
            if children[0].poll() is not None:
                print("the load stopped by itself")
                break
            if keyboard and select.select([sys.stdin], [], [], 0.2)[0]:
                line = sys.stdin.readline()
                keyboard = line != ""           # "" is the end of the input: no keyboard
                line = line.strip()
                if line == "end":
                    ending = True
                elif line:
                    mark(line)
            elif not keyboard:
                time.sleep(0.2)
            for line in follower.new():
                time_text, _, rest = line.partition(" ")
                try:
                    mark(rest, r.when(time_text))
                except ValueError:
                    if line.strip():
                        mark(line.strip())
    except KeyboardInterrupt:
        pass
    for child in children:
        child.send_signal(signal.SIGTERM)
        try:
            child.wait(10)
        except subprocess.TimeoutExpired:
            child.kill()
    with open(folder / "raw/marks.csv", "w", newline="", encoding="utf-8") as f:
        csv.writer(f).writerows([["at", "what"], *[(t.isoformat(), text) for t, text in sorted(marks)]])
    manifest["ended_at"] = r.now().isoformat()
    manifest["marks"] = [f"{t.isoformat()} {text}" for t, text in sorted(marks)]
    r.save(folder, manifest)
    if (raw / "requests.csv").exists():
        r.compress(raw / "requests.csv")
    analyze_watch.analyze(folder)


if __name__ == "__main__":
    main()
