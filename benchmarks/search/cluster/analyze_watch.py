#!/usr/bin/env python3
"""What happened during a run of run_watch.py: phases, outages and backends (DP-09).

    analyze_watch.py runs/<run_id>            # run_watch.py already does it at the end

Writes summary.md, results.csv (one value per phase, in the column scope) and outages.csv. Phases
are by the time each request was SENT. An outage is a series of requests in a row without one
right answer; it lasts from when the first was sent to when the next right one was sent, so its
precision is 1/rate. A single failed request is listed too, with that same precision.
"""
import csv
import json
import sys
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

import runs as r


def outages(rows):
    """[(from, to or None if it never came back, requests, {outcome: count})]"""
    found, current = [], []
    for row in rows:
        if row["outcome"] != "ok":
            current.append(row)
        elif current:
            found.append((current[0]["t"], row["t"], len(current), Counter(x["outcome"] for x in current)))
            current = []
    if current:
        found.append((current[0]["t"], None, len(current), Counter(x["outcome"] for x in current)))
    return found


def phases(rows, marks):
    """[(name, from, to, rows)]: one per mark, until the next one."""
    out = []
    for n, (at, name) in enumerate(marks):
        to = marks[n + 1][0] if n + 1 < len(marks) else (rows[-1]["t"] + 1e-6 if rows else at)
        out.append((name, at, to, [x for x in rows if at <= x["t"] < to]))
    return out


def clock(t):
    return datetime.fromtimestamp(t, timezone.utc).strftime("%H:%M:%S.%f")[:-3]


def analyze(folder):
    folder = Path(folder)
    manifest = json.loads((folder / "manifest.json").read_text(encoding="utf-8"))
    raw = folder / "raw"
    source = raw / "requests.csv.gz" if (raw / "requests.csv.gz").exists() else raw / "requests.csv"
    rows = sorted(r.requests(source), key=lambda x: x["t"])
    if not rows:
        r.fail("no request was sent")
    with open(raw / "marks.csv", newline="", encoding="utf-8") as f:
        marks = [(r.when(m["at"]).timestamp(), m["what"]) for m in csv.DictReader(f)]
    marks[0] = (min(marks[0][0], rows[0]["t"]), marks[0][1])

    results, table = [], []
    for name, at, to, mine in phases(rows, marks):
        if not mine or to <= at:
            continue
        measured = r.metrics(mine, to - at)
        for metric, value, unit in measured:
            results.append(dict(experiment=manifest["experiment"], component="search", design=manifest["design"],
                                scope=name, instances=len(manifest["instances"]), repetition=manifest["repetition"],
                                run_id=manifest["run_id"], metric=metric, value=round(value, 3), unit=unit))
        m = {x: v for x, v, _ in measured}
        bad = ", ".join(f"{m[o]} {o}" for o in r.OUTCOMES if o != "ok" and m[o]) or "0"
        backends = Counter(x["backend"] for x in mine if x["backend"])
        table.append(f"| {name.replace('|', '/')} | {clock(at)} | {to - at:.1f} | {m['ok']} | {bad} | "
                     f"{m.get('latency_mean') or 0:.1f} | {m.get('latency_p95') or 0:.1f} | {m.get('latency_max') or 0:.1f} | "
                     f"{', '.join(f'{b} {c}' for b, c in sorted(backends.items()))} |")

    gaps = outages(rows)
    total = sum((to or rows[-1]["t"]) - at for at, to, _, _ in gaps)
    failed = sum(x["outcome"] != "ok" for x in rows)
    lines = [f"# {manifest['run_id']}", "", f"{len(rows)} requests, {failed} without a right answer. "
             f"{len(gaps)} interruptions, {total:.2f} s in all.", "",
             "| Phase | From (UTC) | Seconds | Right | Not right | Mean ms | p95 ms | Max ms | Answered by |",
             "|---|---|---|---|---|---|---|---|---|", *table, "", "## Interruptions", ""]
    if not gaps:
        lines.append("None: every request had a right answer.")
    else:
        lines += ["| From (UTC) | Seconds | Requests | What | Phase |", "|---|---|---|---|---|"]
    with open(folder / "outages.csv", "w", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        writer.writerow(["from", "to", "seconds", "requests", "what", "phase"])
        for at, to, count, what in gaps:
            phase = [name for t, name in marks if t <= at][-1]
            kinds = ", ".join(f"{n} {o}" for o, n in what.items())
            seconds = f"{to - at:.2f}" if to else "until the end"
            writer.writerow([clock(at), clock(to) if to else "", seconds, count, kinds, phase])
            if len(lines) < 60:
                lines.append(f"| {clock(at)} | {seconds} | {count} | {kinds} | {phase} |")
    routing = raw / "routing.jsonl"
    if routing.exists():
        lines += ["", "## Routing", "", "| Time (UTC) | Instance | Change |", "|---|---|---|"]
        for line in routing.read_text(encoding="utf-8").splitlines():
            try:
                e = json.loads(line)
            except ValueError:
                continue
            if e["event"] == "health":
                lines.append(f"| {e['t'][11:23]} | {e['instance']} | Consul: {e['from']} → {e['to']} |")
            elif e["event"] == "pool":
                lines.append(f"| {e['t'][11:23]} | {e['instance']} | gateway: {e['change']} |")
    (folder / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    r.save(folder, manifest, results)
    print("\n".join(lines))
    print(f"\n{folder}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    analyze(sys.argv[1])
