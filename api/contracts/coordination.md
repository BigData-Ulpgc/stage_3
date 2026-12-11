# Coordination contract v2 (Hazelcast + leader leases)

**Owner:** Carlos Falcón (CF-01). **Port:** `WorkCoordinator` (core/application). **Implemented
by:** `HazelcastWorkCoordinator` in `adapters/coordination-hazelcast` (CF-03, #20); the leader
leases by `LeaderLease` ([ADR 0003](../../docs/adr/0003-leader-lease-in-mongodb.md), CF-04).
**Used by:** every worker role: `ingest` and `index` claim books, `coordinator` seeds and requeues,
the holder of the `PUBLISHER` lease publishes.

**Status: v2.0, minimal.** It replaces v1.5 of Stage 2: no fixed services, no Control Module, no
`index-writer` lock, no datalake. What is not written here is not decided yet. Changing anything
in this file (names, fields, states, transitions) needs the approval of the other two members
(plan §7). A change of the `BookTask` fields also means emptying the Hazelcast cluster: the
stored entries keep the old format.

## 1. Principles

1. **The state of a book is the truth; the queues are only work to do.** An id may be in a queue
   twice, or in a queue while its state says something else: the claim checks the state
   atomically and drops the id if the book is not waiting for that stage.
2. **A state is written only after its evidence is persistent:** `DOWNLOADED` once the book is
   ready in the `DocumentStore`, `INDEXED` once the `IndexWriter` wrote it, `PUBLISHED` once
   `CURRENT` points to a version that contains it.
3. **Every transition is atomic and names the node and the task.** A claim gets a new task id
   (`TaskId`, a UUID) and records the node (`NodeId`, `NODE_ID`, by default the hostname). Every
   log line of a transition carries `book`, `stage`, `task` and `node`, so the node-by-task
   matrix (statement §2.2) can be built from the logs.
4. **A worker that dies keeps its claims until their lease expires**; then the coordinator
   requeues them and any worker takes them. A worker whose claim is no longer in force drops its
   result (`LeaseLostException`): every write of a stage is idempotent, so what it already wrote
   is harmless.

## 2. Structures

| Name | Where | Key → value | Written by | Read by |
|---|---|---|---|---|
| `book-state` | Hazelcast `IMap<Integer, BookTask>` | book id → state of the book (§3) | every role, through `WorkCoordinator` | every role |
| `ingest-queue` | Hazelcast `IQueue<Integer>` | ids of the books waiting for ingestion | `WorkCoordinator` | `ingest` workers (claim) |
| `index-queue` | Hazelcast `IQueue<Integer>` | ids of the books waiting for indexing | `WorkCoordinator` | `index` workers (claim) |
| `leases` | MongoDB, one document per role | `{_id: "COORDINATOR" \| "PUBLISHER", holder, token, until}` | `LeaderLease` | `LeaderLease` |

- The names are written only in `CoordinationNames` (adapter) and `hazelcast/hazelcast.yaml`:
  `backup-count: 1` on each structure and an index on `state`.
- **A book waiting for a stage has its id in that stage's queue.** A transition into `PENDING` or
  `DOWNLOADED` offers the id to `ingest-queue` or `index-queue` in the same transaction.
- `BookTask` uses **Compact serialization**. The members run the official image without our
  classes: they store, compare and query it by its fields. That is why the transitions are
  `replace(id, expected, next)` and not an `EntryProcessor`, which would need our jar on every
  member.
- `index-events` (plan §7.2) is not used by any port yet. If the publisher announces versions,
  the event belongs to [`index-publication.md`](index-publication.md).

## 3. `BookTask`

| Field | Type | Meaning |
|---|---|---|
| `bookId` | `int` | The key, repeated so that a value is self-describing |
| `state` | `String` | A state of §4 (the enum name, so that the members can query it) |
| `owner` | `String` or `null` | `NodeId` of the last claim; kept after it, to see who did the last stage |
| `taskId` | `String` or `null` | Task id of the last claim; kept like `owner` |
| `leaseUntil` | `long` | Epoch ms until which the owner may work on the book; `0` outside `INGESTING` and `INDEXING` |
| `attempts` | `int` | Failed attempts **in the current stage**; back to 0 when a stage completes |
| `lastError` | `String` or `null` | `CODE: message` of the last failure (§5), at most 300 characters |
| `enqueuedAt` | `long` | Epoch ms when the id entered its current queue |
| `startedAt` | `long` | Epoch ms of the last claim |
| `finishedAt` | `long` | Epoch ms when the last stage completed |

`startedAt − enqueuedAt` is the time in the queue and `finishedAt − startedAt` the work time:
the coordination metrics (CF-06). A `Claim` (domain) carries `bookId`, `stage`, `taskId`,
`owner`, `leaseUntil` and `attempt = attempts + 1`.

## 4. States and transitions

```mermaid
stateDiagram-v2
    [*] --> PENDING: T1 seed
    PENDING --> INGESTING: T2 claim
    INGESTING --> DOWNLOADED: T3 complete
    INGESTING --> PENDING: T4 retry
    INGESTING --> FAILED: T5
    DOWNLOADED --> INDEXING: T6 claim
    INDEXING --> INDEXED: T7 complete
    INDEXING --> DOWNLOADED: T8 retry
    INDEXING --> FAILED: T9
    INDEXED --> PUBLISHED: T10 markPublished
```

| # | From → to | Who (method) | Condition and effect | Queue, same transaction |
|---|---|---|---|---|
| T1 | (absent) → `PENDING` | `coordinator` (`seed`) | `putIfAbsent`: a known book is left as it is, so seeding twice duplicates nothing | offer `ingest-queue` |
| T2 | `PENDING` → `INGESTING` | `ingest` worker (`claim`) | New task id, `owner`, `leaseUntil = now + LEASE_SECONDS`, `startedAt` | poll `ingest-queue`; a book not `PENDING` is dropped |
| T3 | `INGESTING` → `DOWNLOADED` | owner (`complete`) | The book is ready in the `DocumentStore`. `attempts = 0`, `finishedAt` | offer `index-queue` |
| T4 | `INGESTING` → `PENDING` | owner (`fail`) or `coordinator` (`requeueExpired`) | A transient error or an expired lease with attempts left; an outage (§5) | offer `ingest-queue` |
| T5 | `INGESTING` → `FAILED` | as T4 | A permanent error, or `attempts` reaches `MAX_ATTEMPTS` | — |
| T6 | `DOWNLOADED` → `INDEXING` | `index` worker (`claim`) | As T2 | poll `index-queue`, as T2 |
| T7 | `INDEXING` → `INDEXED` | owner (`complete`) | The `IndexWriter` wrote the book. `attempts = 0`, `finishedAt` | — |
| T8 | `INDEXING` → `DOWNLOADED` | as T4 | As T4 | offer `index-queue` |
| T9 | `INDEXING` → `FAILED` | as T4 | As T5 | — |
| T10 | `INDEXED` → `PUBLISHED` | holder of `PUBLISHER` (`markPublished`) | After `CURRENT` points to a version that contains the book. Other states are left alone | — |

- `renew`, `complete` and `fail` act only while the claim is **in force**: the book is in the
  working state of its stage with the claim's task id. Otherwise `renew` and `complete` throw
  `LeaseLostException` and `fail` returns `LEASE_LOST`.
- Every change is a compare-and-set on the entry. If the entry changed between the read and the
  write (the owner renewed it), the adapter reads it again and decides again.
- Any other change of state is a bug. There is no way back from `FAILED` yet.

## 5. Leases, errors and attempts

- **Lease of a claim:** `LEASE_SECONDS` (default 120 s, much longer than a download or a batch).
  A worker that needs longer calls `renew`. The owner may still complete a little after
  `leaseUntil`, while nobody has requeued the book.
- **Expired leases:** the holder of `COORDINATOR` calls `requeueExpired` every
  `LEASE_CHECK_SECONDS` (default 10 s): the books `INGESTING` or `INDEXING` with
  `leaseUntil <= now` count a failed attempt, `LEASE_EXPIRED`. In the same check it seeds
  `SEED_BOOKS` again, which adds only the books the cluster does not know (§7, last row).
- **Clocks:** `leaseUntil` is written with the clock of the claiming node and compared with the
  clock of the coordinator: the machines need NTP, and `LEASE_SECONDS` covers the skew.

| Code | Raised by | Kind | Effect |
|---|---|---|---|
| `NOT_FOUND` | ingestion: the source has no such book (404, 410, no local file) | permanent | `FAILED` |
| `INVALID_BOOK` | ingestion: no START/END markers, or larger than the 16 MB of a MongoDB document | permanent | `FAILED` |
| `EMPTY_BOOK` | indexing: no indexable term | permanent | `FAILED` |
| `DOWNLOAD_FAILED` | ingestion: timeout, connection error, 429/403/5xx of the source | transient | retried |
| `NOT_READY` | indexing: the book is not ready in the `DocumentStore` (should not happen) | transient | retried |
| `LEASE_EXPIRED` | `coordinator`: the owner did not finish in time (it died or hung) | transient | retried |
| `INTERNAL_ERROR` | anyone: an unexpected exception | transient | retried |
| `STORAGE_UNAVAILABLE` | anyone: MongoDB does not answer | outage, **not counted** | back to its queue with the same `attempts`; the worker waits, with a growing pause, before its next claim |

`MAX_ATTEMPTS` (default 3) counts failed attempts in one stage: "retried" means back to the
queue while `attempts < MAX_ATTEMPTS`, then `FAILED`. An outage does not count, because it is
not the book's fault: otherwise one outage would fail every book in flight.

## 6. Roles and leader leases

- `WORKER_ROLES` says what a worker runs: `ingest`, `index`, `search`, `coordinator`. Any number
  of workers run `ingest` and `index`; they compete for the queues.
- The jobs that one worker must do at a time take a **leader lease** with a **fencing token**
  (ADR 0003): `COORDINATOR` (seed, `requeueExpired`) and `PUBLISHER` (at each of its turns,
  publish every `INDEXED` book: move `CURRENT`, then T10). So the publisher alone decides when to
  publish. The token grows on every new holder; a write with an old token is
  rejected where it matters (`CURRENT`, ADR 0003 "Who checks the token").
- `LEADER_LEASE_SECONDS` (default 15) for `COORDINATOR`, `PUBLISHER_LEASE_SECONDS` (default 15)
  for `PUBLISHER`: design A raises the second one to build a version, and the first one stays
  short so that a dead coordinator is replaced soon. The holder renews every third of its lease
  and stops acting as soon as a renewal fails.
- **No `WRITER` role.** `IndexWriter` is idempotent and design B writes from several indexers at
  once; in design A the version artifact is built by the publisher, which already holds
  `PUBLISHER` (decided by Daniel R., closing the open question of ADR 0003).

## 7. What happens when a node is lost (statement §7.2)

| What is lost | What happens | Who fixes it |
|---|---|---|
| A worker dies between the poll and the claim | The transaction is rolled back: the id goes back to its queue | Hazelcast |
| A worker dies holding claims | Its books stay `INGESTING` / `INDEXING` until the lease expires; then they are requeued (T4/T8) and redone, idempotently | `coordinator`, within `LEASE_SECONDS + LEASE_CHECK_SECONDS` |
| A late worker comes back | Its `complete` / `fail` find the claim no longer in force and drop the result | The claim check |
| The holder of a leader lease dies | Its lease expires; another worker of that role takes it with `token + 1` | `LeaderLease`, within `LEADER_LEASE_SECONDS` (`PUBLISHER_LEASE_SECONDS` for the publisher) |
| One Hazelcast member (machine) | Nothing is lost: each entry has a backup on another machine (partition groups by host, ADR 0002) | Hazelcast |
| Hazelcast loses its majority | Split-brain protection: the minority side stops answering instead of deciding alone | Restart the members |
| The whole Hazelcast cluster | `book-state` and the queues are lost; the persistent truth stays in MongoDB (ready books, manifests, `CURRENT`), and search keeps serving its version. At its next check the coordinator seeds again the books the cluster forgot: they go through the pipeline once more, without harm (their documents are ready and immutable, and publishing them again changes nothing). `GET /ops/integrity` shows them `LOST` until then | `coordinator`, within `LEASE_CHECK_SECONDS` once Hazelcast answers |

## 8. Configuration

| Variable | Default | Used by |
|---|---|---|
| `NODE_ID` | the hostname | every worker |
| `HZ_MEMBERS`, `HZ_CLUSTER_NAME` | — , `search-engine` | every worker |
| `LEASE_SECONDS` | `120` | `ingest`, `index`, `coordinator` |
| `MAX_ATTEMPTS` | `3` | `ingest`, `index`, `coordinator` |
| `LEASE_CHECK_SECONDS` | `10` | `coordinator` |
| `LEADER_LEASE_SECONDS` | `15` | `coordinator` |
| `PUBLISHER_LEASE_SECONDS` | `15` (`60` in `deploy/design-*/worker.env`) | publisher (`index` role) |

## 9. Verified

By the tests of `adapters/coordination-hazelcast` (#20) on Hazelcast 5.7.0:

- `WorkCoordinatorContract` (the same cases as the in-memory fake) on two embedded members, and
  through a client on the official image **without our classes**: Compact values are compared
  and queried by the members.
- An id queued twice is claimed once; losing one of two members loses no book and no claim.
- A poll of Hazelcast ignores interruption until its time is up: a claim polls at most 1 s at a
  time, so a stopping worker notices within 1 s.

Not verified yet: on the machines of the lab (CF-02).
