#!/usr/bin/env python3
"""Asks GET /ops/integrity (CF-08) of a worker, once or every few seconds, during a fault test.

    integrity.py --url http://10.0.0.11:7070 --out runs/<run_id>/integrity.jsonl --label before --once
    integrity.py --url http://10.0.0.11:7070 --out runs/<run_id>/integrity.jsonl --label during --every 5

Each answer is one JSON line: the time, the label, the HTTP status and the report. A worker that
does not answer is NO_ANSWER: the worker itself is down, which says nothing about the data. The
summary at the end says how long the cluster was not OK and whether it ended OK.
Stdlib only; Ctrl-C ends a periodic run.
"""
import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

OK = "OK"
NO_ANSWER = "NO_ANSWER"
TIMEOUT_S = 30


def ask(url, books=None, sample=None):
    """One check: (status, report). The report is the body of the answer, or a NO_ANSWER one."""
    query = {k: v for k, v in (("books", books), ("sample", sample)) if v is not None}
    target = url.rstrip("/") + "/ops/integrity" + ("?" + urllib.parse.urlencode(query) if query else "")
    try:
        with urllib.request.urlopen(target, timeout=TIMEOUT_S) as answer:
            return answer.status, json.load(answer)
    except urllib.error.HTTPError as e:      # 503 UNREACHABLE still has a report; 400 an error body
        with e:
            return e.code, json.load(e)
    except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
        return 0, {"verdict": NO_ANSWER, "error": str(getattr(e, "reason", e))}


def record(at, label, status, report):
    return {"at": at.isoformat(), "label": label, "status": status, **report}


def line(entry):
    """What a person reads: the verdict, the version and the problems that count."""
    problems = ", ".join(f"{p['kind']}={p['count']}" for p in entry.get("problems", []))
    version = entry.get("current_version")
    shown = f" v{version} ({entry.get('current_books')} books)" if version is not None else ""
    where = f" [{entry['unreachable']}]" if entry.get("unreachable") else ""
    error = f" {entry['error']}" if entry.get("error") else ""
    return f"{entry['at'][11:19]} {entry['label']:<8} {entry['verdict']}{where}{shown}{' ' + problems if problems else ''}{error}"


def summary(entries):
    """How long the cluster was not OK, from the first answer that was not to the next OK one."""
    if not entries:
        return "no checks"
    not_ok, longest, last = None, 0.0, entries[-1]
    for entry in entries:
        at = datetime.fromisoformat(entry["at"]).timestamp()
        if entry["verdict"] != OK and not_ok is None:
            not_ok = at
        elif entry["verdict"] == OK and not_ok is not None:
            longest, not_ok = max(longest, at - not_ok), None
    still = " and it is still not OK" if last["verdict"] != OK else ""
    return (f"{len(entries)} checks; longest time not OK: {longest:.0f} s{still}; "
            f"last: {last['verdict']} version {last.get('current_version')}")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--url", required=True, help="a worker, not the gateway: /ops is not routed")
    p.add_argument("--out", required=True, type=Path, help="JSON lines, appended")
    p.add_argument("--label", default="check", help="before, during, after...")
    p.add_argument("--books", help="the seeded books, as SEED_BOOKS: 1-500,1342")
    p.add_argument("--sample", type=int, help="books whose content is checked (default of the worker: 50)")
    p.add_argument("--every", type=float, default=5, help="seconds between checks")
    p.add_argument("--seconds", type=float, help="end after this time")
    p.add_argument("--once", action="store_true")
    a = p.parse_args()

    a.out.parent.mkdir(parents=True, exist_ok=True)
    entries, started = [], time.monotonic()
    try:
        while True:
            status, report = ask(a.url, a.books, a.sample)
            entry = record(datetime.now(timezone.utc), a.label, status, report)
            entries.append(entry)
            with open(a.out, "a", encoding="utf-8") as f:
                f.write(json.dumps(entry) + "\n")
            print(line(entry), flush=True)
            if a.once or (a.seconds is not None and time.monotonic() - started >= a.seconds):
                break
            time.sleep(a.every)
    except KeyboardInterrupt:
        pass
    print(summary(entries))
    return 0 if entries and entries[-1]["verdict"] == OK else 1


if __name__ == "__main__":
    sys.exit(main())
