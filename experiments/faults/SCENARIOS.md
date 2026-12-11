# Fault tests (CF-09, plan §9.3)

What to run in the lab, for **each design (A and B)**, with what we expect written down **before**
each run. Each run has its own run ID, from `run_watch.py` (DP-09).

## The pieces

| Piece | Where it runs | What it leaves |
|---|---|---|
| `benchmarks/search/cluster/run_watch.py` (DP-09) | the load machine, outside the cluster | `runs/<run_id>/`: every search with its time, backend, status and version; outages per phase |
| `experiments/faults/inject.sh` (CF-08) | the machine of the fault | one mark per action, `<UTC time> <what>`, on stdout |
| `experiments/faults/integrity.py` (CF-08) | the load machine | `GET /ops/integrity` of a worker, before, during and after |
| `experiments/faults/add_marks.py` | the load machine | the marks of `inject.sh` in a run that has ended, if they could not go to it live |
| `evidence/build-matrix.py` (CF-06) | the load machine | which node did which task, from the logs of every worker |

`inject.sh` faults:
- `kill`: the process dies without a goodbye.
- `pause`: the process freezes and answers nothing, like a long GC pause or a hung machine.
- `disconnect`: the container loses the network.

Each one is undone by `inject.sh restore` or, with `--for <s>`, by itself. Plan §9.3 asks to note
which one was done: it is in the mark.

## The cluster of the tests

The inventory of `deploy/cluster.env.example`:

| Machine | MongoDB | Hazelcast | Worker roles |
|---|---|---|---|
| backend 1 (`.11`) | primary | member | `coordinator,ingest,index` |
| backend 2 (`.12`) | secondary | member | `coordinator,ingest,index` |
| frontend 1 (`.13`) | secondary | member | `search`, gateway and Consul |
| frontend 2 (`.14`) | — | member | `search` |

- **Two workers with `coordinator`:** one holds the lease and the other waits, so the "leader dies"
  test has someone to take over.
- **`LEASE_SECONDS=30`** in `deploy/design-*/worker.env` on every machine, for these tests only
  (default 120). A book claimed by a dead worker goes back to its queue after the lease plus one
  `LEASE_CHECK_SECONDS` (10), so about 40 s instead of 130 s. Say it in the report.
- **`LEADER_LEASE_SECONDS`** stays at 15 for the coordinator (needs #37), so a dead coordinator is
  replaced in about 20 s.
- **Seeded books:** the same set in every run (`SEED_BOOKS=@...`), with no more than the machines
  ingest in about 5 minutes. That way the faults hit work in progress.

## Declared limits

These are written before measuring. They follow from ADR 0002 and the inventory.

| What is lost | Design A | Design B |
|---|---|---|
| 1 worker (any) | No search outage beyond the retry of the gateway. Its books are requeued after the lease and finished by the other one | The same |
| The coordinator's worker | The other one takes `COORDINATOR` in about 20 s. Nothing is lost | The same |
| 1 machine (worker + MongoDB + Hazelcast) | Search goes on. MongoDB elects a primary in about 10 s if it was `.11`. Hazelcast keeps 3 of 4 (majority), and the books come from the backups | The same; search reads the backups of the members |
| 2 machines at once | Hazelcast has 2 of 4: no majority, so ingest and index stop (`STORAGE_UNAVAILABLE`, not counted as attempts). Search goes on from its local copies. **Limit:** if both are MongoDB members, no primary either | **Beyond the limit: no service.** The search workers are not ready without the majority. Entries whose owner and backup were both on those machines are lost |

## Before each run (the base)

1. Every container is up.
   - `deploy/check.sh` passes.
   - In B, `GET /hazelcast/health` of one member says `clusterSafe: true`.
2. Integrity is `OK`: run `integrity.py --once` (below). The books are `PUBLISHED`, and the
   current version is written down.
3. Write in the run's `--note`:
   - the expected behaviour, from the table above;
   - which fault is done, and on which machine.

## One run

On the load machine, three terminals. `W` is a worker that is NOT going to fail, for example
`http://10.0.0.11:7070` when the fault is on `.12`.

```bash
# 1. The load, following the marks file. It prints the run ID.
python3 benchmarks/search/cluster/run_watch.py --url http://10.0.0.13:8080 \
    --consul http://10.0.0.13:8500 --design A --experiment fault-one-node --repetition 1 \
    --expected runs/expected.tsv --marks runs/marks.txt \
    --note "expected: no search outage; the books of .12 requeued within 40 s; integrity OK at the end"

# 2. Integrity: once before, then every 5 s until the end.
R=runs/<run_id>
python3 experiments/faults/integrity.py --url $W --out $R/integrity.jsonl --label before --once
python3 experiments/faults/integrity.py --url $W --out $R/integrity.jsonl --label during --every 5

# 3. After 30 s of baseline: the fault, for 60 s. The marks go to the file the load follows.
ssh <user>@10.0.0.12 'cd stage_3 && experiments/faults/inject.sh kill worker --for 60' >> runs/marks.txt
```

**Without ssh**, run the injector on the machine of the fault:

```bash
experiments/faults/inject.sh kill worker --for 60 >> faults-$(hostname -s).marks
```

Copy that file to the load machine, and after the run add it with
`python3 experiments/faults/add_marks.py $R faults-<host>.marks`. The clocks must agree (NTP).

**At the end:**

1. Wait until integrity is `OK` again, or until it is clear that it will not be. Then stop the two
   commands: `end` in the first one, Ctrl-C in the second.
2. Run `integrity.py --label after --once` once more.
3. On every machine, save the worker's log:
   `docker logs stage3-worker-7070 > $(hostname -s).log 2>&1`.
   Copy the files into `$R/logs/` on the load machine.
   - Save them **before** restarting a worker, because its container starts with a new log.
   - After a `kill`, the log of the killed worker is still there, because `inject.sh` keeps the
     container.
4. Build the matrix:
   `python3 evidence/build-matrix.py $R/logs --run-id <run_id> > $R/node-task-matrix.md`.

**Restore** to the base before the next run:
- `inject.sh` restores what it did;
- after a `kill` of the whole machine, start its containers with `deploy/`;
- check the base again.

## The runs

In each design, in this order. Each row is one run, so one run ID.

| # | Experiment | Fault | Machine | What it checks |
|---|---|---|---|---|
| 0 | `fault-baseline` | none, 3 minutes | — | the reference: no errors, integrity `OK` |
| 1 | `fault-one-node` | `kill worker --for 60` | `.12` | the mandatory one: tasks taken over after the lease |
| 2 | `fault-one-node` | `disconnect worker --for 60` | `.12` | the same with the network |
| 3 | `fault-leader` | `kill worker --for 60` | the holder of `COORDINATOR` (its log says `coordinator: elected`) | the other takes over; `requeueExpired` keeps running |
| 4 | `fault-search-node` | `kill worker --for 60` | `.14` | search: the gateway and the pool |
| 5 | `fault-hazelcast-member` | `kill hazelcast --for 60` | `.12` | backups; in B, search from them |
| 6 | `fault-two-nodes` | `kill worker` and `kill hazelcast` on both, the whole window | `.12` and `.14` | the declared limit; in B, a limit test |
| 7 | repetitions | runs 1 and 3 again, `--repetition 2` and `3` | | the same integrity results |

## What the report needs, per design (plan §9.3)

Fill this in from `summary.md` (outages) and `integrity.jsonl` (`summary` line):

| Run ID | Fault | Simultaneous losses | Search outage (s) | Longest time not OK (s) | Data lost? |
|---|---|---|---|---|---|

- **Without interruption:** no `http_error`, `timeout` or `connection_error` outside the gateway
  retry, from `summary.md`.
- **Without data loss:** integrity ends `OK` with the same number of published books.
  - In B, also no `wrong` answers in `summary.md`. `/ops/integrity` compares states, documents and
    the manifest, not the contents of the Hazelcast postings: a lost posting list shows up only as
    a wrong answer.
