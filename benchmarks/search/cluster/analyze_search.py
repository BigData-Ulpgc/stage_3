#!/usr/bin/env python3
"""Tables and figures of the search benchmark for the report (DP-08).

    analyze_search.py [--runs runs] [--out docs/report/search]

Writes search.md (mean and standard deviation of the repetitions), figures.md (which runs each
figure comes from) and, with matplotlib, throughput.png and latency_p95.png. It flags the problems
it sees and interprets nothing.
"""
import argparse
import csv
import statistics
from collections import defaultdict
from pathlib import Path

COLORS = ["#2a78d6", "#eb6834", "#1baf7a", "#eda100"]      # the same as benchmarks/plot.py
MARKERS = ["o", "s", "^", "D"]
MUTED, GRID = "#52514e", "#e4e3df"
FAILURES = ["wrong", "stale", "http_error", "timeout", "connection_error"]


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--runs", default="runs", type=Path)
    p.add_argument("--out", default="docs/report/search", type=Path)
    p.add_argument("--experiment", default="search-load")
    a = p.parse_args()

    values, ids = defaultdict(list), defaultdict(set)
    for path in sorted(a.runs.glob("*/results.csv")):
        with open(path, newline="", encoding="utf-8") as f:
            for row in csv.DictReader(f):
                if row["experiment"] == a.experiment:
                    key = (row["design"], int(row["instances"]), int(row["hosts"]), int(row["client_concurrency"]))
                    values[key, row["metric"]].append(float(row["value"]))
                    ids[key].add(row["run_id"])
    if not ids:
        raise SystemExit(f"there is no run of {a.experiment} in {a.runs}")

    def stat(key, metric):
        v = values.get((key, metric), [])
        return (statistics.mean(v), statistics.stdev(v) if len(v) > 1 else 0.0) if v else None

    def cell(key, metric):
        s = stat(key, metric)
        return f"{s[0]:.1f} ± {s[1]:.1f}" if s else "–"

    a.out.mkdir(parents=True, exist_ok=True)
    lines = ["| Design | Instances | Machines | Clients | Runs | Successful req/s | Mean ms | p95 ms | Max ms | Failed |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    problems = []
    for key in sorted(ids):
        design, instances, hosts, clients = key
        failed = int(sum(sum(values.get((key, m), [])) for m in FAILURES))
        worst = max(values.get((key, "latency_max"), [0]))
        lines.append(f"| {design} | {instances} | {hosts} | {clients} | {len(ids[key])} | {cell(key, 'throughput')} | "
                     f"{cell(key, 'latency_mean')} | {cell(key, 'latency_p95')} | {worst:.1f} | {failed} |")
        name = f"{design}, {instances} instances, {clients} clients"
        if failed:
            problems.append(f"{name}: {failed} failed requests")
        if len(ids[key]) < 3:
            problems.append(f"{name}: only {len(ids[key])} repetitions")
    configurations = {(d, i, h) for d, i, h, _ in ids}
    for design in "AB":
        count = sum(d == design for d, _, _ in configurations)
        if count < 4:
            problems.append(f"design {design}: {count} configurations; a baseline and at least 3 more are needed")
    unpaired = {(i, h, c) for d, i, h, c in ids if d == "A"} ^ {(i, h, c) for d, i, h, c in ids if d == "B"}
    if unpaired:
        problems.append(f"{len(unpaired)} points were measured in only one design")
    if problems:
        lines += ["", "Problems:", ""] + [f"- {x}" for x in problems]
    (a.out / "search.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))

    sources = sorted(set().union(*ids.values()))
    (a.out / "figures.md").write_text("`throughput.png`, `latency_p95.png` and `search.md` come from:\n\n"
                                      + "".join(f"- `{x}`\n" for x in sources), encoding="utf-8")
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        print("matplotlib is not installed: no figures")
        return
    for metric, label in (("throughput", "Successful requests per second"), ("latency_p95", "p95 latency (ms)")):
        fig, axes = plt.subplots(1, 2, figsize=(8.4, 3.6), sharey=True)
        for ax, design in zip(axes, "AB"):
            mine = sorted({(i, h) for d, i, h in configurations if d == design})
            for n, (instances, hosts) in enumerate(mine):
                points = [(k[3], stat(k, metric)) for k in sorted(ids) if k[:3] == (design, instances, hosts)]
                points = [(x, s) for x, s in points if s]
                ax.errorbar([x for x, _ in points], [s[0] for _, s in points], yerr=[s[1] for _, s in points],
                            color=COLORS[n % 4], marker=MARKERS[n % 4], markersize=5, linewidth=1.8, capsize=3,
                            label=f"{instances} instance{'s' * (instances > 1)}, {hosts} machine{'s' * (hosts > 1)}")
            ax.set_title(f"Design {design}", fontsize=10, loc="left")
            ax.set_xlabel("Concurrent clients", color=MUTED)
            ax.set_ylim(bottom=0)
            ax.grid(axis="y", color=GRID)
            ax.set_axisbelow(True)
            for side in ("top", "right"):
                ax.spines[side].set_visible(False)
            if mine:
                ax.legend(frameon=False, fontsize=8)
        axes[0].set_ylabel(label, color=MUTED)
        fig.tight_layout()
        fig.savefig(a.out / f"{metric}.png", dpi=200)
        plt.close(fig)


if __name__ == "__main__":
    main()
