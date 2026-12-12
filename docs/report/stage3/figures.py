#!/usr/bin/env python3
"""Figures and numbers of the Stage 3 report, from runs/ (DR-11).

    python3 docs/report/stage3/figures.py                  # figures/*.pdf and tables.md
    python3 docs/report/stage3/figures.py --raw <folder>   # also recomputes the CPU medians

<folder> holds the per-request files of the search runs (<run_id>/raw/c<clients>.csv.gz), which are
too big for the repository. Their only use here is to know when each level of clients was measured.
"""
import argparse
import csv
import datetime as dt
import gzip
import json
import re
import statistics as st
from collections import defaultdict
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

HERE = Path(__file__).resolve().parent
RUNS = HERE.parents[2] / "runs"
SIM = RUNS / "simulated-lab"
OUT = HERE / "figures"
CLIENTS = (1, 8, 32, 64)
INK, MUTED, RULE = "#0b0b0b", "#52514e", "#d8d7d2"
RAMP = {1: "#9dc3f0", 8: "#5f9fe6", 32: "#2a78d6", 64: "#15427a"}  # one hue: the clients are ordered
BLUE, ORANGE, GREY = "#2a78d6", "#eb6834", "#a3a19b"
BASELINE = "2026-12-11T19-44-44Z_A_fault-baseline_r1"
FAULT = "2026-12-11T19-52-05Z_A_fault-one-node_r1"

plt.rcParams.update({
    "font.size": 9, "axes.edgecolor": RULE, "axes.labelcolor": MUTED, "text.color": INK,
    "xtick.color": MUTED, "ytick.color": MUTED, "axes.spines.top": False, "axes.spines.right": False,
    "axes.grid": True, "axes.grid.axis": "y", "grid.color": RULE, "grid.linewidth": 0.6,
    "axes.axisbelow": True, "axes.titlesize": 9.5, "axes.titlelocation": "left", "pdf.fonttype": 42,
})


def moment(text):
    """Nanoseconds and Z to a datetime."""
    return dt.datetime.fromisoformat(re.sub(r"(\.\d{6})\d*", r"\1", text).replace("Z", "+00:00"))


def search():
    """(instances, clients, metric) -> the value of each repetition."""
    values = defaultdict(list)
    for file in sorted(RUNS.glob("*_search-load-*/results.csv")):
        for row in csv.DictReader(file.open()):
            values[int(row["instances"]), int(row["client_concurrency"]), row["metric"]].append(float(row["value"]))
    return values


def search_figure(values):
    fig, axes = plt.subplots(1, 2, figsize=(6.7, 2.75))
    for ax, metric, scale, title in ((axes[0], "throughput", 1000, "Throughput (thousand requests/s)"),
                                     (axes[1], "latency_p95", 1, "p95 latency (ms)")):
        for clients in CLIENTS:
            runs = [values[i, clients, metric] for i in (1, 2, 3, 4)]
            mean = [st.mean(r) / scale for r in runs]
            error = [[m - min(r) / scale for m, r in zip(mean, runs)], [max(r) / scale - m for m, r in zip(mean, runs)]]
            ax.errorbar((1, 2, 3, 4), mean, yerr=error, color=RAMP[clients], marker="o", ms=4.5, lw=2, elinewidth=1, capsize=2)
            ax.annotate(f"{clients} client{'s' * (clients > 1)}", (4, mean[-1]), xytext=(8, 0),
                        textcoords="offset points", va="center", fontsize=8, color=INK)
        ax.set(title=title, xlabel="Search instances, one per machine", xticks=(1, 2, 3, 4), xlim=(0.8, 4.95))
        ax.set_ylim(0)
    fig.tight_layout(w_pad=1.5)
    fig.savefig(OUT / "search_scaling.pdf")


def cpu(raw):
    """Median CPU (in hardware threads) of each container while each level of clients was measured."""
    table = SIM / "cpu-medians.csv"
    if raw:
        with table.open("w", newline="") as out:
            writer = csv.writer(out)
            writer.writerow(["instances", "clients", "samples", "container", "median_threads"])
            for i in (1, 2, 3, 4):
                samples = []
                for line in (SIM / f"cpu-A-{i}i{i}h.log").read_text().splitlines():
                    at = moment(f"2026-12-11T{line[:8]}+00:00")
                    samples.append((at, {n: float(v) for n, v in re.findall(r"(\S+)=([\d.]+)%", line)}))
                for clients in CLIENTS:
                    inside = []
                    for file in raw.glob(f"*_A_search-load-{i}i{i}h_r*/raw/c{clients}.csv.gz"):
                        with gzip.open(file, "rt") as lines:
                            times = [line.split(",", 1)[0] for line in lines][1:]
                        first, last = moment(min(times)), moment(max(times))
                        inside += [s for at, s in samples if first + dt.timedelta(seconds=2) <= at <= last]
                    for name in sorted(inside[0]):
                        writer.writerow([i, clients, len(inside), name, round(st.median(s[name] for s in inside) / 100, 2)])
    return {(int(r["instances"]), int(r["clients"]), r["container"]): float(r["median_threads"])
            for r in csv.DictReader(table.open())}


def cpu_figure(medians):
    fig, axes = plt.subplots(1, 2, figsize=(6.7, 2.6), width_ratios=(1.15, 1))
    x = (1, 2, 3, 4)
    gateway = [medians[i, 64, "f1-stage3-gateway"] for i in x]
    worker = [medians[i, 64, "f1-stage3-worker-7070"] for i in x]
    load = [medians[i, 64, "maq-carga"] for i in x]
    ax = axes[0]
    ax.bar(x, gateway, 0.5, color=BLUE, edgecolor="white", lw=1.5, label="nginx")
    ax.bar(x, worker, 0.5, bottom=gateway, color=ORANGE, edgecolor="white", lw=1.5, label="search worker")
    for i, g, w in zip(x, gateway, worker):
        ax.text(i, g / 2, f"{g:.1f}", ha="center", va="center", color="white", fontsize=8)
        ax.text(i, g + w / 2, f"{w:.1f}", ha="center", va="center", color=INK, fontsize=8)
    ax.axhline(4, color=MUTED, lw=1, ls="--")
    ax.text(0.5, 4.08, "all the threads of frontend 1", fontsize=8, color=MUTED)
    ax.set(title="Frontend 1 (hardware threads in use)", ylim=(0, 5.6), xticks=x, yticks=range(5), xlabel="Search instances")
    ax.legend(frameon=False, fontsize=8, ncols=2, loc="upper left", borderaxespad=0)
    ax = axes[1]
    ax.bar(x, load, 0.5, color=GREY)
    for i, v in zip(x, load):
        ax.text(i, v + 0.15, f"{v:.1f}", ha="center", fontsize=8)
    ax.axhline(8, color=MUTED, lw=1, ls="--")
    ax.text(0.5, 8.15, "all the threads of the load machine", fontsize=8, color=MUTED)
    ax.set(title="Load machine (hardware threads in use)", ylim=(0, 10), xticks=x, yticks=range(0, 9, 2), xlabel="Search instances")
    fig.tight_layout(w_pad=1.5)
    fig.savefig(OUT / "search_cpu.pdf")


def requests(run):
    with gzip.open(RUNS / run / "raw/requests.csv.gz", "rt") as lines:
        return list(csv.DictReader(lines))


def integrity(run):
    """(time, verdict, books not yet published) of each check."""
    for line in (RUNS / run / "integrity.jsonl").read_text().splitlines():
        check = json.loads(line)
        if "books" in check:
            yield moment(check["at"]), check["verdict"], sum(n for s, n in check["books"].items() if s != "PUBLISHED")


def start(run):
    return moment(json.loads((RUNS / run / "manifest.json").read_text())["started_at"])


def fault_figure():
    kill, restored = (moment(line.split()[0]) for line in (RUNS / FAULT / "marks.txt").read_text().splitlines())
    zero = start(FAULT)
    second = lambda at, origin=zero: (at - origin).total_seconds()  # noqa: E731
    fig, (top, low) = plt.subplots(2, 1, figsize=(6.7, 4.1), sharex=True, height_ratios=(1, 1.15))
    for ax in (top, low):
        ax.axvspan(second(kill), second(restored), color="#f1efe9", lw=0)
    answers = requests(FAULT)
    for outcome, colour, size, label in (("ok", BLUE, 3, "answered with the newest version seen"),
                                         ("stale", ORANGE, 18, "answered with the previous version (9)")):
        chosen = [a for a in answers if a["outcome"] == outcome]
        top.scatter([second(moment(a["sent_at"])) for a in chosen], [float(a["latency_ms"]) for a in chosen],
                    s=size, color=colour, lw=0, label=label, zorder=3 if outcome == "stale" else 2)
    top.set_yscale("log")
    top.set_yticks((1, 3, 10, 30), ("1", "3", "10", "30"))
    top.minorticks_off()
    top.set(title="Each search, 20 per second: latency (ms)", ylim=(0.5, 90))
    top.legend(frameon=False, fontsize=8, ncols=2, loc="upper right", markerscale=1.5, borderaxespad=0)
    for run, colour, label, width in ((BASELINE, GREY, "no fault", 1.5), (FAULT, BLUE, "backend 2 killed", 2)):
        checks = list(integrity(run))
        low.step([second(at, start(run)) for at, _, _ in checks], [n for _, _, n in checks], where="post",
                 color=colour, lw=width, label=f"{label} ({run[:20]})")
    low.set(title="Books seeded and not yet published (integrity check every 5 s)", xlabel="Seconds since the start of the run",
            ylim=(0, 1180), xlim=(0, 210))
    low.legend(frameon=False, fontsize=8, loc="upper right")
    low.annotate("19 books in claims\nof the dead worker", (58, 19), xytext=(56, 330), fontsize=8, ha="left",
                 arrowprops={"arrowstyle": "-", "color": MUTED, "lw": 0.8})
    low.annotate("all published", (second(dt.datetime(2026, 12, 11, 19, 53, 28, tzinfo=dt.timezone.utc)), 0), xytext=(94, 240),
                 fontsize=8, arrowprops={"arrowstyle": "-", "color": MUTED, "lw": 0.8})
    low.text(second(kill) + 1, 1090, "worker of backend 2 down", fontsize=8, color=MUTED, va="center")
    fig.tight_layout()
    fig.savefig(OUT / "fault_one_node.pdf")


def p95(values):
    ordered = sorted(values)
    return ordered[int(0.95 * len(ordered))]


def tables(values, medians):
    lines = ["# Numbers of the Stage 3 report", "", "Generated by `figures.py`. Mean of the 3 repetitions [minimum, maximum].", "",
             "| Instances | Clients | req/s | mean ms | p95 ms | p99 ms | max ms | not ok |", "|---|---|---|---|---|---|---|---|"]
    for i in (1, 2, 3, 4):
        for c in CLIENTS:
            cell = lambda m, d: f"{st.mean(values[i, c, m]):,.{d}f} [{min(values[i, c, m]):,.{d}f}, {max(values[i, c, m]):,.{d}f}]"  # noqa: E731
            bad = sum(sum(values[i, c, m]) for m in ("wrong", "stale", "http_error", "timeout", "connection_error"))
            lines.append(f"| {i} | {c} | {cell('throughput', 0)} | {cell('latency_mean', 2)} | {cell('latency_p95', 2)} | "
                         f"{cell('latency_p99', 2)} | {max(values[i, c, 'latency_max']):.1f} | {bad:.0f} |")
    lines += ["", "CPU with 64 clients, median, in hardware threads:", "", "| Instances | nginx F1 | worker F1 | worker F2 | worker B1 | worker B2 | load |", "|---|---|---|---|---|---|---|"]
    names = ["f1-stage3-gateway"] + [f"{m}-stage3-worker-7070" for m in ("f1", "f2", "b1", "b2")] + ["maq-carga"]
    for i in (1, 2, 3, 4):
        lines.append(f"| {i} | " + " | ".join(f"{medians.get((i, 64, n), 0):.2f}" for n in names) + " |")
    lines += ["", "Searches of the fault runs, by the same windows of time:", "", "| Run | Window (s) | Searches | mean ms | p95 ms | stale | other failures |", "|---|---|---|---|---|---|---|"]
    for run in (BASELINE, FAULT):
        answers = [((moment(a["sent_at"]) - start(run)).total_seconds(), a) for a in requests(run)]
        for low, high in ((0, 30), (30, 90), (90, 211)):
            inside = [a for t, a in answers if low <= t < high]
            times = [float(a["latency_ms"]) for a in inside if a["outcome"] == "ok"]
            stale = sum(a["outcome"] == "stale" for a in inside)
            lines.append(f"| `{run}` | {low}-{high} | {len(inside)} | {st.mean(times):.2f} | {p95(times):.2f} | {stale} | {len(inside) - len(times) - stale} |")
    lines += ["", "Work of each worker in the fault runs (the books of the run only, from `logs/`):", "", "| Run | Worker | Ingested | Indexed |", "|---|---|---|---|"]
    for run, first in ((BASELINE, 2004001), (FAULT, 2005001)):
        for worker in ("backend-1", "backend-2"):
            done = {"INGESTION": 0, "INDEXING": 0}
            for line in (RUNS / run / "logs" / f"{worker}.log").read_text().splitlines():
                book = re.search(r"book=(\d+)", line)
                if "status=COMPLETED" in line and book and first <= int(book[1]) < first + 1000:
                    done["INGESTION" if "INGESTION" in line else "INDEXING"] += 1
            lines.append(f"| `{run}` | {worker} | {done['INGESTION']} | {done['INDEXING']} |")
    (HERE / "tables.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--raw", type=Path)
    options = parser.parse_args()
    OUT.mkdir(exist_ok=True)
    results, threads = search(), cpu(options.raw)
    search_figure(results)
    cpu_figure(threads)
    fault_figure()
    tables(results, threads)
