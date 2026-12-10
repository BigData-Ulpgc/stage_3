#!/usr/bin/env python3
"""Search benchmark of one scaling configuration of one design (DP-08).

    run_search.py --url http://10.0.0.13:8080 --design A --instances 2 --hosts 2 \\
        --expected runs/expected.tsv [--clients 1,4,16,32] [--repetitions 3]

Run it on a machine that is not part of the cluster. Before measuring it checks that exactly
--instances workers answer, all from the same index. The FIRST run of all writes --expected; the
following ones, of any design, must give the same answers or nothing is measured: that is the
equivalence of A and B (statement 4.1). Each repetition leaves runs/<run_id>/.
"""
import argparse
import subprocess
from pathlib import Path

import runs as r


def equivalence(url, expected, work):
    """The answers now have to be those of the first run: same books, same results."""
    mine = work / "answers.tsv"
    subprocess.run(r.java("expected", url=url, queries=QUERIES, out=mine), check=True)
    if not expected.exists():
        expected.parent.mkdir(parents=True, exist_ok=True)
        expected.write_bytes(mine.read_bytes())
        print(f"expected answers written to {expected}")
        return
    first, second = expected.read_text().splitlines(), mine.read_text().splitlines()
    different = [(a, b) for a, b in zip(first, second) if a != b]
    if different or len(first) != len(second):
        for a, b in different[:5]:
            print(f"expected {a}\n     got {b}")
        r.fail(f"the answers are not those of {expected}: the results could not be compared. "
               "If the corpus changed on purpose, use another --expected for BOTH designs")
    print(f"equivalence: {len(first)} queries give the expected answers")


def main():
    global QUERIES
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--url", required=True)
    p.add_argument("--design", required=True, choices=["A", "B"])
    p.add_argument("--instances", required=True, type=int, help="search workers")
    p.add_argument("--hosts", required=True, type=int, help="physical machines they run on")
    p.add_argument("--expected", required=True, type=Path)
    p.add_argument("--clients", default="1,4,16,32")
    p.add_argument("--repetitions", default=3, type=int)
    p.add_argument("--warmup", default=15, type=int)
    p.add_argument("--window", default=30, type=int)
    p.add_argument("--threads", default=64, type=int, help="HTTP_THREADS of the workers")
    p.add_argument("--books", default="", help="size of the corpus, for the results")
    p.add_argument("--queries", default=str(r.ROOT / "shared/queries.txt"))
    p.add_argument("--experiment", default="search-load")
    p.add_argument("--note", default="", help="anything to remember, for manifest.json")
    p.add_argument("--runs", default=str(r.ROOT / "runs"))
    a = p.parse_args()
    QUERIES = a.queries
    clients = [int(c) for c in a.clients.split(",")]
    if a.repetitions < 3:
        print("WARNING: fewer than 3 repetitions: for a try, not for the report")

    workers, digest = r.serving(a.url, a.instances)
    print(f"{a.instances} instances: {', '.join(workers)}")
    work = Path(a.runs)
    work.mkdir(parents=True, exist_ok=True)
    equivalence(a.url, a.expected, work)

    for repetition in range(1, a.repetitions + 1):
        folder, manifest = r.new_run(
            a.runs, a.design, f"{a.experiment}-{a.instances}i{a.hosts}h", repetition, url=a.url, hosts=a.hosts,
            instances=workers, snapshot_digest=digest, clients=clients, warmup_s=a.warmup, window_s=a.window,
            note=a.note)
        rows = []
        for c in clients:
            raw = folder / "raw" / f"c{c}.csv"
            subprocess.run(r.java("load", url=a.url, queries=a.queries, clients=c, warmup=a.warmup, window=a.window,
                                  expected=a.expected, out=raw), check=True)
            answers = r.requests(raw)
            r.compress(raw)
            measured = r.metrics(answers, a.window)
            measured.append(("backends_seen", len({x["backend"] for x in answers if x["backend"]}), "instances"))
            for metric, value, unit in measured:
                rows.append(dict(experiment=a.experiment, component="search", design=a.design, scope="gateway",
                                 hosts=a.hosts, instances=a.instances, client_concurrency=c, threads=a.threads,
                                 dataset_size=a.books, repetition=repetition, run_id=manifest["run_id"],
                                 metric=metric, value=round(value, 3), unit=unit))
            m = {name: value for name, value, _ in measured}
            bad = sum(m[o] for o in r.OUTCOMES if o != "ok")
            print(f"{a.design} r{repetition} {c:>3} clients: {m['throughput']:8.1f} req/s  "
                  f"p95 {m.get('latency_p95') or 0:8.1f} ms  failed {bad}", flush=True)
            manifest["ended_at"] = r.now().isoformat()
            r.save(folder, manifest, rows)          # after each one: an interrupted run keeps what it did
        print(f"  {folder}")
    r.serving(a.url, a.instances, 5)                # nobody left meanwhile


if __name__ == "__main__":
    main()
