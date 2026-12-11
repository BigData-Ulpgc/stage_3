#!/usr/bin/env python3
"""Adds the marks of inject.sh to a run of run_watch.py that has ended, and analyzes it again.

    add_marks.py runs/<run_id> faults-lab-pc12.marks [more.marks...]

For when inject.sh could not write straight to the --marks file of run_watch.py (no ssh from the
load machine): run it on the machine of the fault with  >> faults-<host>.marks , copy the file, and
add it here. The marks keep their own time, so the clocks of the machines must agree (NTP).
"""
import csv
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
WATCH = HERE.parents[1] / "benchmarks/search/cluster"


def read_marks(path):
    """The '<ISO time> <what>' lines of a marks file; other lines are skipped."""
    marks = []
    for text in Path(path).read_text(encoding="utf-8").splitlines():
        at, _, what = text.strip().partition(" ")
        if what and at[:4].isdigit() and "T" in at:
            marks.append((at, what))
    return marks


def merge(folder, new):
    """Writes raw/marks.csv and the manifest with the new marks too, in time order, once each."""
    folder = Path(folder)
    with open(folder / "raw/marks.csv", newline="", encoding="utf-8") as f:
        old = [(m["at"], m["what"]) for m in csv.DictReader(f)]
    baseline, rest = old[0], old[1:]             # the first one is the start of the run: it stays first
    merged = [baseline, *sorted(set(rest) | set(new), key=lambda m: normalised(m[0]))]
    with open(folder / "raw/marks.csv", "w", newline="", encoding="utf-8") as f:
        csv.writer(f).writerows([["at", "what"], *merged])
    manifest_file = folder / "manifest.json"
    if manifest_file.exists():
        manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
        manifest["marks"] = [f"{at} {what}" for at, what in merged]
        manifest_file.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return merged


def normalised(at):
    """The same instant written by Python (+00:00) and by date (Z) sorts the same."""
    return at.replace("Z", "+00:00")


def main(argv):
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    folder, files = Path(argv[1]), argv[2:]
    merged = merge(folder, [m for f in files for m in read_marks(f)])
    print(f"{len(merged)} marks in {folder / 'raw/marks.csv'}")
    sys.path.insert(0, str(WATCH))
    try:
        import analyze_watch
    except ImportError:
        print(f"analyze it with {WATCH / 'analyze_watch.py'}", file=sys.stderr)
        return 0
    analyze_watch.analyze(folder)
    print(f"analyzed again: {folder / 'summary.md'}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
