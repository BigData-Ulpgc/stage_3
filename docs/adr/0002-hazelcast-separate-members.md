# ADR 0002 — Hazelcast members as separate processes (R2, CF-02)

**Status:** proposed in PR `contract/CF-02-adr-r2-r3`; accepted when the three of us approve it.
**Owner:** Carlos Falcón (plan §0, decision R2; task CF-02).

## Context

Design B keeps the index in Hazelcast, and every role coordinates through it. A worker can run
Hazelcast in two ways:

- **Embedded:** each worker is a member; the index is split among the workers themselves.
- **Separate:** one member per machine, in its own process; the workers are clients.

Two needs of design B run code inside the members: the per-term lookup of `search-hazelcast`
(`IExecutorService`, DP-05) and the `EntryProcessor` that appends postings (DR-09). Hazelcast 5.x
open source has no supported way to ship classes to a running member (User Code Deployment is
deprecated, User Code Namespaces is Enterprise), so the classes must be on the member's classpath.
Daniel P. checked that a separate member does run them when their jars are mounted in
`/opt/hazelcast/bin/user-lib` (#2, #11).

## Decision

**One Hazelcast member per machine, as a process apart from the worker** (the plan's proposal, and
what Stage 2 did). The workers connect as clients to `HZ_MEMBERS`. `deploy/infra/hazelcast.sh` (DP-07)
starts it with the jars of the adapters whose classes run inside the members.

## Why

1. **A worker restart is not a cluster change.** Changing roles means restarting the worker
   (statement §2.2), and the failure tests kill workers on purpose. With embedded members every
   restart would migrate partitions and, for a moment, leave some of them without a backup.
2. **Failures stay separate in the evidence.** "A worker died" and "a member died" are two
   scenarios with two expected behaviours (CF-09). Embedded, they are always the same event.
3. **A stable membership.** The number of members is the number of machines, not the number of
   workers, so the quorum (below) does not change when we scale the workers of one role.
4. **No GC interference.** A long pause of a worker's heap (design A keeps a whole index in it)
   cannot make a member miss its heartbeats and be suspected.
5. **Nothing new to build:** the deploy script exists (#11) and Stage 2's client code is reused.

## What it costs

- **One more process per machine** (`HZ_JAVA_OPTS`, 768 MB of heap by default).
- **The classes that run in the members are deployed with them.** A change in
  `adapter-search-hazelcast`, `adapter-index-hazelcast` (DR-09 adds it to the mounts), `core-domain`
  or `core-application` needs the members restarted with the new jars. Measures are taken on a tag
  (plan §9.1), so a run never mixes versions.
- **One network hop more in design B**: an embedded worker could sometimes read a partition it owns.
  The A/B comparison measures B as deployed, and the report says so.

## Configuration that follows (CF-02)

| Setting | Value | Why |
|---|---|---|
| Discovery | TCP/IP with the fixed list `HZ_MEMBERS`; multicast and auto-detection off | The university network must not join other groups' clusters |
| Backups | `backup-count: 1` on every map and queue | Losing one machine loses no entry |
| Partition groups | `HOST_AWARE` | The backup of a partition is always on another machine, even if two members ever share one |
| Split-brain protection | Minimum cluster size = majority of `HZ_MEMBERS` (3 of 4, 2 of 3) on the coordination and index structures (`deploy/infra/hazelcast.yaml`) | The minority side of a partition rejects reads and writes instead of diverging: a stale read there could hand out a book again. The workers take it as an outage, not counted |
| Readiness | `HZ_MIN_MEMBERS` (DP-01) equal to that majority | A search worker in B is ready only on the majority side |

## Rejected: embedded members

It would put the index literally in the workers and avoid mounting jars, but points 1 to 3 above
weigh more in the experiments we must run: the failure tests would mostly measure partition
migrations. If embedded is ever wanted, only `apps/worker` and the deploy scripts change: the ports
and the adapters' code are the same.
