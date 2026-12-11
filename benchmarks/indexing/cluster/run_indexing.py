#!/usr/bin/env python3
"""Indexing and freshness benchmark of one configuration of one design (DR-10).

    run_indexing.py --worker http://10.0.0.11:7070 --gateway http://10.0.0.13:8080 \\
        --corpus ~/dr10/corpus.json --design A --indexers 2 --hosts 2 --threads 2 [--kind batch]

Run it on a machine that is not part of the cluster, after make_corpus.py, with the ingest workers on
BOOK_SOURCE=local and BOOK_SOURCE_DIR=<out>/books. Each repetition seeds a NEW batch (POST /ops/jobs)
of the same texts, and follows it until every eligible backend serves it:

    seed ──► every book INDEXED ──► every book PUBLISHED ──► every backend of the pool serves it
             (end of the update)    (CURRENT moved)          (freshness of each backend)

Indexing: books and postings per second while 10 % to 90 % of the batch gets indexed (the start and
the tail are left out), and the whole batch from the seed. Freshness (plan §9): from the end of the
update to the first correct answer of each backend: GET /books/{id} is 200 and X-Index-Version is the
version that holds the whole batch. Every time is taken on THIS machine's clock, so the clocks of the
cluster do not need to agree; the resolution is --poll.

--kind single seeds one book instead (freshness of a small update). Each repetition leaves
runs/<run_id>/ with manifest.json, results.csv and raw/ (the timeline of the states, every probe).
"""
import argparse
import csv
import gzip
import json
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "search/cluster"))
import runs as r  # noqa: E402  (shared with the search benchmark: run folders and results.csv)

STATES = ["PENDING", "INGESTING", "DOWNLOADED", "INDEXING", "INDEXED", "PUBLISHED", "FAILED", "UNKNOWN"]
BUSY = ["PENDING", "INGESTING", "DOWNLOADED", "INDEXING", "INDEXED"]


def call(url, body=None, timeout=10):
    """(status, headers, text); an HTTP error is an answer, not an exception."""
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"} if data else {})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, response.headers, response.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.headers, e.read().decode(errors="replace")


def ranges(unit):
    return f"{unit[0]}-{unit[-1]}" if len(unit) > 1 else str(unit[0])


def progress(worker, unit):
    status, _, text = call(f"{worker}/ops/jobs?books={ranges(unit)}")
    if status != 200:
        raise OSError(f"GET /ops/jobs answered {status}: {text[:200]}")
    return json.loads(text)["books"]


def units(corpus, kind):
    if kind == "batch":
        return [list(range(first, last + 1)) for first, last in corpus["batches"]]
    return [[book] for book in corpus["singles"]]


def next_unit(worker, corpus, kind):
    """The first batch (or single) the cluster has never seen."""
    for unit in units(corpus, kind):
        if progress(worker, unit)["UNKNOWN"] == len(unit):
            return unit
    r.fail(f"every {kind} of the corpus is used: run make_corpus.py with more --batches/--singles")


def cluster(worker):
    """Books in flight in the whole cluster, and the published index. The integrity check reads every
    book, so it runs only between measurements."""
    status, _, text = call(f"{worker}/ops/integrity?sample=0", timeout=60)
    report = json.loads(text)
    if status != 200:
        r.fail(f"the cluster cannot be checked: {report.get('unreachable')}")
    busy = sum(report["books"].get(s, 0) for s in BUSY)
    return busy, report["current_version"], report["current_books"]


def wait_idle(worker, seconds):
    until = time.monotonic() + seconds
    while True:
        busy, version, books = cluster(worker)
        if busy == 0:
            return version, books
        if time.monotonic() > until:
            r.fail(f"after {seconds} s the cluster still has {busy} books in flight: it is not idle")
        print(f"  waiting: {busy} books in flight", flush=True)
        time.sleep(5)


def backends(gateway):
    """The pool nginx is using, and the index each backend serves: all ready, all on one version."""
    status, _, text = call(f"{gateway}/gateway/pool")
    members = json.loads(text)["pool"] if status == 200 else []
    if not members:
        r.fail(f"the gateway has no backend in its pool ({status})")
    versions = {}
    for m in members:
        status, _, text = call(f"http://{m['address']}/health/ready")
        if status != 200:
            r.fail(f"{m['id']} at {m['address']} is in the pool but not ready ({status}): {text[:200]}")
        versions[m["id"]] = json.loads(text)["index_version"]
    if len(set(versions.values())) != 1:
        r.fail(f"the backends serve different versions {versions}: wait until they agree")
    return members, versions


class Probe(threading.Thread):
    """Asks one backend for one book of the update, every `every` seconds, until stopped."""

    def __init__(self, member, book, every):
        super().__init__(daemon=True)
        self.member, self.book, self.every = member, book, every
        self.seen = []                      # (t, status, index version)
        self.stop = threading.Event()

    def run(self):
        url = f"http://{self.member['address']}/books/{self.book}"
        while not self.stop.is_set():
            t = time.time()
            try:
                status, headers, _ = call(url, timeout=2)
                version = headers.get("X-Index-Version")
                self.seen.append((t, status, int(version) if version else None))
            except OSError as e:
                self.seen.append((t, f"error {type(e).__name__}", None))
            self.stop.wait(self.every)

    def visible(self, version):
        """The first time this backend answered the book from `version` or later."""
        return next((t for t, s, v in self.seen if s == 200 and v is not None and v >= version), None)


def at_fraction(timeline, column_sum, target):
    """The first poll where the count reached `target`: (t, count)."""
    return next(((row["t"], column_sum(row)) for row in timeline if column_sum(row) >= target), (None, None))


def measure(a, corpus, unit, folder, manifest):
    size = len(unit)
    version_before, books_before = wait_idle(a.worker, a.idle_timeout)
    members, versions = backends(a.gateway)
    manifest.update(books=[unit[0], unit[-1]], size=size, pool=members, version_before=version_before,
                    index_books_before=books_before)
    probes = [Probe(m, unit[-1], a.probe) for m in members]
    for p in probes:
        p.start()

    t_seed = time.time()
    status, _, text = call(f"{a.worker}/ops/jobs", {"book_ids": unit}, timeout=30)
    if status != 202 or json.loads(text)["new"] != size:
        for p in probes:
            p.stop.set()
        r.fail(f"POST /ops/jobs answered {status} {text[:200]}: the batch was not new")

    timeline, t_indexed, t_published, version_all, visible = [], None, None, None, {}
    deadline = time.monotonic() + a.timeout
    while time.monotonic() < deadline:
        t = time.time()
        try:
            counts = progress(a.worker, unit)
        except OSError as e:
            print(f"  progress: {e}", flush=True)
            time.sleep(a.poll)
            continue
        timeline.append({"t": t, **{s: counts.get(s, 0) for s in STATES}})
        done = counts["INDEXED"] + counts["PUBLISHED"] + counts["FAILED"]
        if t_indexed is None and done == size:
            t_indexed = t
        if t_indexed is not None and t_published is None and counts["PUBLISHED"] + counts["FAILED"] == size:
            t_published = t
            version_all = cluster(a.worker)[1]          # once: nothing else is published meanwhile
        if version_all is not None:
            visible = {p.member["id"]: p.visible(version_all) for p in probes}
            if all(visible.values()):
                break
        time.sleep(a.poll)
    for p in probes:
        p.stop.set()
    for p in probes:
        p.join(5)
    manifest["ended_at"] = r.now().isoformat()
    manifest.update(seeded_at=t_seed, indexed_at=t_indexed, published_at=t_published, version_all=version_all)

    with open(folder / "raw" / "timeline.csv", "w", newline="") as f:
        w = csv.DictWriter(f, ["t", *STATES])
        w.writeheader()
        w.writerows(timeline)
    with gzip.open(folder / "raw" / "probes.csv.gz", "wt", newline="") as f:
        w = csv.writer(f)
        w.writerow(["backend", "t", "status", "index_version"])
        for p in probes:
            w.writerows((p.member["id"], *row) for row in p.seen)

    failed = timeline[-1]["FAILED"] if timeline else size
    if t_indexed is None or t_published is None or not all(visible.values()):
        manifest["problem"] = (f"not finished after {a.timeout} s: indexed={t_indexed is not None} "
                               f"published={t_published is not None} visible={visible}")
        print(f"  WARNING: {manifest['problem']}", flush=True)

    # Correct answers: once visible, every backend must serve EVERY book of the update.
    missing = {}
    if version_all is not None:
        for m in members:
            missing[m["id"]] = sum(call(f"http://{m['address']}/books/{b}")[0] != 200 for b in unit)
    return metrics(corpus, size, failed, t_seed, t_indexed, t_published, visible, missing, timeline, a), manifest


def metrics(corpus, size, failed, t_seed, t_indexed, t_published, visible, missing, timeline, a):
    ok = size - failed
    per_book = corpus["postings_per_batch"] / corpus["books_per_batch"] if size > 1 else corpus["postings_per_single"]
    out = [("books", size, "books"), ("books_failed", failed, "books")]
    if t_indexed is not None:
        makespan = t_indexed - t_seed
        out += [("update_s", makespan, "s"), ("update_books_per_s", ok / makespan, "books/s"),
                ("update_postings_per_s", ok * per_book / makespan, "postings/s")]
    if size >= 10 and ok >= 10:
        indexed = lambda row: row["INDEXED"] + row["PUBLISHED"]  # noqa: E731
        t10, n10 = at_fraction(timeline, indexed, 0.1 * ok)
        t90, n90 = at_fraction(timeline, indexed, 0.9 * ok)
        if t10 is not None and t90 is not None and t90 > t10:
            rate = (n90 - n10) / (t90 - t10)
            window = [row for row in timeline if t10 <= row["t"] <= t90]
            waiting = sum(row["DOWNLOADED"] > 0 for row in window) / len(window)
            out += [("index_books_per_s", rate, "books/s"), ("index_postings_per_s", rate * per_book, "postings/s"),
                    ("index_window_s", t90 - t10, "s"), ("index_saturated", waiting, "fraction")]
            if waiting < 0.8:
                print(f"  WARNING: the indexers waited for ingestion {100 - 100 * waiting:.0f} % of the window: "
                      "this rate is partly that of ingestion (more INGEST_THREADS, or a bigger --books)", flush=True)
            if t90 - t10 < 20 * a.poll:
                print(f"  WARNING: the window is {t90 - t10:.1f} s, under 20 polls: use bigger batches", flush=True)
    if t_indexed is not None and t_published is not None:
        out.append(("publish_lag_s", t_published - t_indexed, "s"))
        seen = {b: t - t_indexed for b, t in visible.items() if t is not None}
        for backend, fresh in sorted(seen.items()):
            out.append((f"freshness_s@{backend}", fresh, "s"))
        if seen and len(seen) == len(visible):
            out += [("freshness_s", max(seen.values()), "s"), ("freshness_min_s", min(seen.values()), "s"),
                    ("propagation_s", max(visible.values()) - t_published, "s")]
    out += [("backends", len(visible), "instances"), ("not_served", sum(missing.values()), "book answers"),
            ("resolution_s", a.poll, "s")]
    return out


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--worker", required=True, help="any worker, for /ops (port 7070)")
    p.add_argument("--gateway", required=True, help="the main nginx, for the pool")
    p.add_argument("--corpus", required=True, type=Path, help="corpus.json of make_corpus.py")
    p.add_argument("--design", required=True, choices=["A", "B"])
    p.add_argument("--indexers", required=True, type=int, help="workers with the role index")
    p.add_argument("--hosts", required=True, type=int, help="physical machines they run on")
    p.add_argument("--threads", required=True, type=int, help="INDEX_THREADS of each")
    p.add_argument("--kind", choices=["batch", "single"], default="batch")
    p.add_argument("--repetitions", type=int, default=3)
    p.add_argument("--poll", type=float, default=0.25, help="seconds between two reads of the progress")
    p.add_argument("--probe", type=float, default=0.2, help="seconds between two questions to a backend")
    p.add_argument("--timeout", type=float, default=900, help="seconds for one repetition")
    p.add_argument("--idle-timeout", type=float, default=300, help="to wait for the previous books")
    p.add_argument("--experiment", default=None, help="default index-batch or index-single")
    p.add_argument("--note", default="")
    p.add_argument("--runs", default=str(r.ROOT / "runs"))
    a = p.parse_args()
    a.worker, a.gateway = a.worker.rstrip("/"), a.gateway.rstrip("/")
    corpus = json.loads(a.corpus.read_text())
    experiment = a.experiment or f"index-{a.kind}"
    if a.repetitions < 3:
        print("WARNING: fewer than 3 repetitions: for a try, not for the report")

    for repetition in range(1, a.repetitions + 1):
        unit = next_unit(a.worker, corpus, a.kind)
        folder, manifest = r.new_run(
            a.runs, a.design, f"{experiment}-{a.indexers}i{a.hosts}h{a.threads}t", repetition, worker=a.worker,
            gateway=a.gateway, kind=a.kind, indexers=a.indexers, hosts=a.hosts, threads=a.threads,
            corpus_digest=corpus["base"]["digest"], poll_s=a.poll, probe_s=a.probe, note=a.note)
        measured, manifest = measure(a, corpus, unit, folder, manifest)
        rows = [dict(experiment=experiment, component="indexing", design=a.design,
                     scope=metric.split("@")[1] if "@" in metric else "cluster", hosts=a.hosts,
                     instances=a.indexers, client_concurrency="", threads=a.threads, dataset_size=len(unit),
                     repetition=repetition, run_id=manifest["run_id"], metric=metric.split("@")[0],
                     value=round(value, 4), unit=unit_name)
                for metric, value, unit_name in measured]
        r.save(folder, manifest, rows)
        m = {name: value for name, value, _ in measured}
        rate = (f"{m['index_books_per_s']:7.1f} books/s {m['index_postings_per_s']:10.0f} postings/s  "
                if "index_books_per_s" in m else "")
        print(f"{a.design} r{repetition} books {ranges(unit)}: {rate}"
              f"publish {m.get('publish_lag_s', float('nan')):5.1f} s  freshness {m.get('freshness_s', float('nan')):5.1f} s  "
              f"failed {m['books_failed']}  not served {m['not_served']}", flush=True)
        print(f"  {folder}")


if __name__ == "__main__":
    main()
