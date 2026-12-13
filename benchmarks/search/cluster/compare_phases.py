#!/usr/bin/env python3
"""Phases of several runs of run_watch.py side by side (DP-11).

    compare_phases.py --experiment interference --runs runs --out docs/report/search/interference.md

Takes the experiments whose name starts with --experiment. For each phase, the mean and standard
deviation of the repetitions, and how the p95 changed from the baseline of the SAME run.
"""
import argparse
import csv
import statistics
from collections import defaultdict
from pathlib import Path


def table(runs, prefix):
    by_run = defaultdict(dict)                  # (design, experiment, run) -> {(phase, metric): value}
    for path in sorted(Path(runs).glob("*/results.csv")):
        with open(path, newline="", encoding="utf-8") as f:
            for row in csv.DictReader(f):
                if row["experiment"].startswith(prefix):
                    by_run[row["design"], row["experiment"], row["run_id"]][row["scope"], row["metric"]] = float(row["value"])
    cells = defaultdict(lambda: defaultdict(list))
    for (design, experiment, _), values in by_run.items():
        for (phase, metric), value in values.items():
            cells[design, experiment, phase][metric].append(value)
        base = values.get(("baseline", "latency_p95"))
        for phase in {p for p, _ in values}:
            mine = values.get((phase, "latency_p95"))
            if base and mine is not None:
                cells[design, experiment, phase]["change"].append(100 * (mine / base - 1))

    def show(values, unit=""):
        if not values:
            return "–"
        sd = statistics.stdev(values) if len(values) > 1 else 0
        return f"{statistics.mean(values):.1f} ± {sd:.1f}{unit}"

    lines = ["| Design | Experiment | Phase | Runs | Mean ms | p95 ms | p95 against the baseline | Not right |",
             "|---|---|---|---|---|---|---|---|"]
    for (design, experiment, phase), m in sorted(cells.items(), key=lambda x: (x[0][0], x[0][1], x[0][2] != "baseline", x[0][2])):
        bad = sum(sum(m[o]) for o in ("wrong", "stale", "http_error", "timeout", "connection_error", "not_sent"))
        lines.append(f"| {design} | {experiment} | {phase} | {len(m['throughput'])} | {show(m['latency_mean'])} | "
                     f"{show(m['latency_p95'])} | {show(m['change'], ' %')} | {int(bad)} |")
    return lines, sorted(run for _, _, run in by_run)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--experiment", default="interference")
    p.add_argument("--runs", default="runs")
    p.add_argument("--out", type=Path)
    a = p.parse_args()
    lines, sources = table(a.runs, a.experiment)
    if not sources:
        raise SystemExit(f"there is no run of {a.experiment}* in {a.runs}")
    text = "\n".join(lines) + "\n\nRuns:\n\n" + "".join(f"- `{x}`\n" for x in sources)
    print(text)
    if a.out:
        a.out.parent.mkdir(parents=True, exist_ok=True)
        a.out.write_text(text, encoding="utf-8")


if __name__ == "__main__":
    main()
