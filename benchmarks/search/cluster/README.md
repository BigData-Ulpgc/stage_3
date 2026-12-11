# Search on the cluster: load and faults (DP-08, DP-09, DP-11)

Run these from a machine that is **not** part of the cluster, over the same network, with Java 17
and Python 3. Every run leaves `runs/<run_id>/` (plan 7.5): commit it.

## Benchmark (DP-08)

One call for each configuration and design. The FIRST call of all writes `runs/expected.tsv`; from
then on, a design that gives other answers is not measured.

```bash
python3 benchmarks/search/cluster/run_search.py --url http://<gateway>:8080 --design A \
    --instances 2 --hosts 2 --clients 1,8,32 --warmup 10 --window 20 \
    --books 200 --expected runs/expected.tsv
```

| Configuration | Search workers on |
|---|---|
| 1 instance, 1 machine (baseline) | frontend 1 |
| 2 instances, 2 machines | frontends 1 and 2 |
| 3 instances, 3 machines | and backend 1, with `--roles ingest,index,search` |
| 4 instances, 4 machines | and backend 2 |

The index must not change and nothing must be indexing meanwhile. 4 configurations, 3 repetitions
and 3 levels of clients take about 20 minutes per design. Then:

```bash
python3 benchmarks/search/cluster/analyze_search.py      # docs/report/search: tables and figures
```

## Load during a fault (DP-09)

```bash
python3 benchmarks/search/cluster/run_watch.py --url http://<gateway>:8080 \
    --consul http://<gateway>:8500 --design A --experiment fault-one-node \
    --expected runs/expected.tsv --note "expected: no interruption"
```

Write what you do and press Enter, for example `fault backend-2 stopped`, then
`restored backend-2`, then `end`. `summary.md` says what failed in each phase, for how long, who
answered, and when the pool changed. CF-08 can write the marks to a file instead (`--marks`).

## Does indexing slow search down? (DP-11, FB-4)

The question left from Stage 2: we said MongoDB alone was to blame, without isolating it. Now the
same load, with nothing indexing (phase `baseline`) and while indexing (phase `indexing`), in
three variants, 3 times each, in both designs:

| Variant | Search workers (2) | Indexing workers (2) | What it isolates |
|---|---|---|---|
| `interference-a` | backends 1 and 2 | the same two processes | everything is shared |
| `interference-b` | frontends 1 and 2 | backends 1 and 2 | no CPU, memory or disk shared between workers |
| `interference-c` | as b, started with `MONGO_READ=secondaryPreferred` | as b | nor the MongoDB primary |

a → b is the effect of sharing the machine; b → c, that of the primary. What remains in c comes
from the rest: the network, the download of the new version and, in B, the Hazelcast members.

```bash
# on each machine, meanwhile:  bash scripts/monitor.sh -c stage3-worker-7070 -l interference-b -o runs/monitor
python3 benchmarks/search/cluster/run_watch.py --url http://<gateway>:8080 --design A \
    --experiment interference-b --repetition 1 --rate 100
#   60 s of baseline; start the ingestion and write:  indexing      60 s later:  end
python3 benchmarks/search/cluster/compare_phases.py --out docs/report/search/interference.md
```

Always the same names of phase, the same books in each run, and the index back to the same state
before each one. Two things to say in the report, whatever comes out:

- In Stage 3, search reads the books and the postings from its own memory (A) or from Hazelcast
  (B). From MongoDB it only reads which version is current, and in A, the new version. So c is
  expected to change little: if so, the Stage 2 explanation does not apply to this system.
- Frontend 1 has a MongoDB member (a secondary: `mongo.sh` makes backend 1 the primary) and both
  frontends a Hazelcast member, so b is not a perfect isolation. Look at their CPU in `monitor`.

## What the outcomes mean

`ok`: the only one that counts as successful. `wrong`: same index, other results. `stale`: older
than an answer already received. `http_error`, `timeout` (10 s), `connection_error`: no answer.
Limits: an outage is known with a precision of 1/rate (50 ms); `wrong` is only checked for the
index `expected.tsv` was made with, and while indexing is publishing, `stale` is expected for an
instant, because each worker changes version by itself.

Tests: `cd benchmarks/search/cluster && python3 -m unittest`
