"""Common to the scripts of this folder: run folders (plan 7.5), the pool, and statistics."""
import csv
import gzip
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
RESULTS_HEADER = ["experiment", "component", "design", "scope", "hosts", "instances", "client_concurrency",
                  "threads", "dataset_size", "repetition", "run_id", "metric", "value", "unit"]
OUTCOMES = ["ok", "wrong", "stale", "http_error", "timeout", "connection_error", "not_sent"]


def fail(message):
    sys.exit(f"error: {message}")


def now():
    return datetime.now(timezone.utc)


def when(text):
    """An ISO time; the fraction is cut to what Python reads (Java writes up to nanoseconds)."""
    text = re.sub(r"(\.\d{6})\d+", r"\1", text.strip().replace("Z", "+00:00"))
    moment = datetime.fromisoformat(text)
    return moment if moment.tzinfo else moment.astimezone()


def get(url, timeout=5):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return r.read().decode(), r.headers


def pool(url):
    return sorted(s["id"] for s in json.loads(get(f"{url}/gateway/pool")[0])["pool"])


def serving(url, instances, seconds=60):
    """Waits until the pool has exactly these instances, all of them answer, and from one index.

    It is what makes the number of instances of a result true. Returns the workers and the digest.
    """
    until = time.monotonic() + seconds
    problem = ""
    while time.monotonic() < until:
        try:
            members = pool(url)
            if len(members) != instances:
                problem = f"the pool has {len(members)} instances {members}, not {instances}"
            else:
                seen = {}
                for _ in range(40 * instances):
                    headers = get(f"{url}/api/search?q=whale&limit=1")[1]
                    seen[headers["X-Served-By"]] = headers["X-Snapshot-Digest"]
                if len(seen) == instances and len(set(seen.values())) == 1:
                    return sorted(seen), next(iter(seen.values()))
                problem = f"the instances that answer, and their index: {seen}"
        except (OSError, ValueError, KeyError) as e:
            problem = str(e)
        time.sleep(1)
    fail(f"after {seconds} s {problem}")


def git(*args):
    r = subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True, text=True)
    return r.stdout.strip() if r.returncode == 0 else ""


def new_run(runs, design, experiment, repetition, **manifest):
    stamp = now()
    run_id = f"{stamp:%Y-%m-%dT%H-%M-%SZ}_{design}_{experiment}_r{repetition}"
    folder = Path(runs) / run_id
    (folder / "raw").mkdir(parents=True)
    manifest = {"run_id": run_id, "design": design, "experiment": experiment, "repetition": repetition,
                "git_tag": git("describe", "--tags", "--exact-match"), "git_sha": git("rev-parse", "HEAD"),
                "git_changes": bool(git("status", "--porcelain", "--untracked-files=no")),
                "started_at": stamp.isoformat(), **manifest}
    return folder, manifest


def save(folder, manifest, rows=None):
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    if rows is not None:
        with open(folder / "results.csv", "w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, RESULTS_HEADER, restval="")
            writer.writeheader()
            writer.writerows(rows)


def java(command, **options):
    args = [os.environ.get("JAVA", "java"), str(HERE / "SearchLoad.java"), command]
    for name, value in options.items():
        if value is not None:
            args += [f"--{name}", str(value)]
    return args


def requests(path):
    opener = gzip.open if str(path).endswith(".gz") else open
    with opener(path, "rt", newline="", encoding="utf-8") as f:
        rows = [r for r in csv.DictReader(f) if r["latency_ms"] is not None]   # not a line cut by a kill
    for r in rows:
        r["t"] = when(r["sent_at"]).timestamp()
        r["ms"] = float(r["latency_ms"]) if r["latency_ms"] else None
    return rows


def compress(path):
    with open(path, "rb") as f, gzip.open(f"{path}.gz", "wb") as out:
        out.writelines(f)
    Path(path).unlink()


def percentile(ordered, p):
    """Nearest rank."""
    return ordered[max(0, -(-len(ordered) * p // 100) - 1)] if ordered else None


def metrics(rows, seconds):
    """The measures of statement 4.2. The latencies are those of the right answers; a failed
    request is in its own count and never makes a design look faster."""
    ordered = sorted(r["ms"] for r in rows if r["outcome"] == "ok")
    out = [("throughput", len(ordered) / seconds, "req/s")]
    if ordered:
        out += [("latency_mean", sum(ordered) / len(ordered), "ms"), ("latency_p50", percentile(ordered, 50), "ms"),
                ("latency_p95", percentile(ordered, 95), "ms"), ("latency_p99", percentile(ordered, 99), "ms"),
                ("latency_max", ordered[-1], "ms")]
    return out + [(o, sum(r["outcome"] == o for r in rows), "requests") for o in OUTCOMES]
