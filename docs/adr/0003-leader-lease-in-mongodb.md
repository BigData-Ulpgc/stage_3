# ADR 0003 — The leader lease lives in MongoDB (R3, CF-04)

**Status:** proposed in PR `contract/CF-02-adr-r2-r3`; accepted when the three of us approve it.
**Owner:** Carlos Falcón (plan §0, decision R3; task CF-04). Port: `LeaderLease` (ADR 0001).

## Context

Two jobs must be done by one worker at a time: `COORDINATOR` (seeds, requeues expired tasks)
and `PUBLISHER` (at each of its turns publishes every `INDEXED` book and moves `CURRENT`; it alone
decides when to publish). Holding a lease is not enough: a
holder can lose it without noticing (a GC pause, a partition) and keep writing. So each
acquisition gives a **fencing token** that grows, and the store rejects writes with an old one
(FB-2).

Hazelcast cannot give us that token in the free edition: `FencedLock` and the CP data structures
are Enterprise in 5.x (measured in Stage 2: `UnsupportedOperationException`, no unsafe mode), and
`IMap.lock()` has no token.

## Decision

**One document per role in the collection `leases` of MongoDB, changed only with conditional
single-document updates, `w: majority`.** The token is a counter in that document. The adapter is
`MongoLeaderLease` in `adapters/coordination-hazelcast`, which already has the MongoDB driver
(ADR 0001).

```
leases   {_id: "COORDINATOR" | "PUBLISHER", holder: <NodeId>, token: <long>, until: <Date>}
```

| Operation | One atomic update on `{_id: role}` | Result |
|---|---|---|
| first `tryAcquire` of a worker | insert `{holder: null, token: 0, until: epoch}`, duplicate key ignored | Every role has its document; no upserts afterwards |
| `tryAcquire(role, node)` | `findOneAndUpdate` where `holder = node` and `until > now`: set `until = now + lease`. Else `findOneAndUpdate` where `until <= now`: set `holder = node`, `until = now + lease`, `token + 1` | The token, or empty if another node holds it |
| `renew(token)` | `updateOne` where `holder` and `token` match and `until > now`; set `until = now + lease` | `false`: stop acting at once |
| `release(token)` | `updateOne` where `holder` and `token` match; set `until = epoch` | The next holder gets `token + 1` without waiting |

This passes `LeaderLeaseContract` by construction: tokens only grow, one document means one
holder, and a stale token matches nothing.

**Time is the worker's clock (`now`), as for the leases of the tasks.** Amended with CF-04: the
first version used MongoDB's `$$NOW`, but then `LeaderLeaseContract`, which expires leases with a
clock the test moves, could not check the real adapter. The leases of the tasks (coordination
contract v2, §5) already compare the clocks of different machines, so the lab needs NTP anyway
(plan §12, risk "relojes distintos"). A skew of a few seconds shortens or lengthens one lease; the
token still protects the writes.

**Durations:** `LEADER_LEASE_SECONDS` (default 15) for `COORDINATOR` and `PUBLISHER_LEASE_SECONDS`
(default 15) for `PUBLISHER`, apart because design A holds `PUBLISHER` while it builds a version; the holder renews every third of it and the
other workers retry `tryAcquire` at the same pace, so a dead leader is replaced within
lease + one third (≈ 20 s), the "done when" of CF-04.

## Who checks the token

- **`PUBLISHER`:** `IndexPublisher` (DR-07) calls `fence(token)` right after acquiring and compares
  the token in the `CURRENT` CAS (ADR 0001, decision 1). It lives in the same MongoDB, so the check
  and the token come from one store.
- **`COORDINATOR`:** its writes are already safe if two coordinators overlap for a moment: seeding
  is `putIfAbsent`, requeueing is a `replace` on the expected `BookTask` (CAS), and a book queued
  twice is resolved by the claim (contract §7.2). Hazelcast does not need to check its token; it is
  logged with each action as evidence.
- **No `WRITER` role.** `IndexWriter` is idempotent and design B writes from several indexers at
  once. Design A's version artifact is built by the publisher, which already holds `PUBLISHER`
  (decided by Daniel R., 2026-12-10).

## Consequences

- The leader roles depend on the majority of the replica set: without it nobody seeds or publishes,
  but searches go on with the published version. It is one of the dependencies declared in plan
  §4.2.
- Task leases (`leaseUntil` of each book in `book-state`) stay in Hazelcast as in Stage 2; the
  coordination contract v2 (CF-01) describes them.
- Rejected: `IMap.lock()` (no token, released when the client disconnects), and a counter in an
  `IMap` (two operations, not atomic with the lock).
