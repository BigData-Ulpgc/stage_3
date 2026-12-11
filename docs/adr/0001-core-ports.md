# ADR 0001 — Ports of the core (DR-02)

**Status:** proposed in PR `contract/DR-02-ports`; accepted when the three of us approve it.
**Owner:** Daniel Rodríguez. Each port owner reviews and completes theirs (plan §7.1).

## Context

The plan (§4.1, §7.1) makes the Java ports the main contract between the three of us: they
compile, have Javadoc, a fake in memory and an abstract contract test that the fake and the real
adapter both pass. This ADR records where the ports differ from the starting proposal of §7.1
and why. The Javadoc of each port is the contract; this file only explains the decisions.

## The ports

| Port | Owner | Adapters | Contract test |
|---|---|---|---|
| `BookSource` | Carlos | source-gutenberg, source-local | `BookSourceContract` |
| `DocumentStore` | Carlos | documents-mongo | `DocumentStoreContract` |
| `WorkCoordinator` | Carlos | coordination-hazelcast | `WorkCoordinatorContract` |
| `LeaderLease` | Carlos | coordination-hazelcast (lease in MongoDB, R3) | `LeaderLeaseContract` |
| `IndexWriter` | Daniel R. | index-local (A), index-hazelcast (B) | `IndexWriterContract` |
| `IndexPublisher` | Daniel R. | index-local (A), index-hazelcast (B) | `IndexPublisherContract` |
| `IndexReader` | Daniel P. | search-local (A), search-hazelcast (B) | `IndexReaderContract` |
| `ServiceRegistry` | Daniel P. | registry-consul | `ServiceRegistryContract` |

Fakes: `core/application/src/test/.../fake`; contracts: `.../contract`. Both are published in
`core-application-tests.jar`. An adapter uses them like this:

```xml
<dependency>
    <groupId>es.ulpgc.bigdata</groupId>
    <artifactId>core-application</artifactId>
    <type>test-jar</type>
    <scope>test</scope>
</dependency>
```
```java
class MongoDocumentStoreTest extends DocumentStoreContract {
    @Override protected DocumentStore newStore() { return new MongoDocumentStore(...); }
}
```

## Decisions (differences with plan §7.1)

1. **`IndexPublisher.fence(token)` is new (FB-2).** Comparing the token only with the one stored
   in `CURRENT` leaves a hole: a new holder takes the lease but has not published yet, so
   `CURRENT` still has the old token, and the old holder (paused by a GC, partitioned) can still
   publish. The new holder must call `fence` right after acquiring the lease; from then on the
   store rejects the old token. Regression: `aFencedStoreRejectsTheOldHolderBeforeTheNewOnePublishes`.
2. **Version 0 is `Manifest.EMPTY`.** `current()` always returns a manifest, never an empty
   Optional: before the first publication the cluster serves version 0 with no books, and a
   search worker can be ready with it. Publishing only known books creates no version.
3. **`BookSource.fetch` returns the raw text (`String`), not a `RawBook`.** Splitting header and
   body (the Gutenberg START marker) is a domain rule: done once in the core, not in every source.
   It is what Stage 2 did (`BookSplitter`).
4. **No `Clock` port: the core uses `java.time.Clock`.** It is part of the JDK, so the core may use
   it, and it is already injectable (`MutableClock` in the fakes moves it by hand).
5. **`NodeIdentity` is a domain record (`NodeId` + host), not a port.** It has nothing to adapt:
   apps/worker builds it from `NODE_ID` and the hostname at start-up.
6. **`WorkCoordinator` has the operations the use cases need**, taken from Stage 2's
   `Coordination`: `seed`, `claim` (with a wait), `renew`, `complete`, `fail`, `requeueExpired`,
   `markPublished`, `idsIn`, `state`. Every claim has a new `TaskId` (one per attempt).
7. **`IndexReader` works on one snapshot** and returns data, not results: `postings(snapshot,
   terms)` and `books(snapshot)` (the metadata, for results and filters). The AND, the filters,
   the paging and the ranking stay in the core, the same code for A and B, so the comparison is
   fair. The previous snapshot stays readable until the next swap, so a query that started before
   a swap can finish.
8. **The design B index format is not in the ports.** `index-hazelcast` writes the IMap that
   `search-hazelcast` reads, but adapters cannot depend on each other. The names of the maps and
   the stored value must be agreed before DR-09/DP-05: either as domain types in `core/domain`
   (the posting list is already `List<BookId>`) or in a small shared module. **Open: Daniel R. +
   Daniel P.**
9. **Errors are domain exceptions** (`...core.domain.error`): `BookNotFoundException`,
   `SourceUnavailableException`, `DocumentNotReadyException`, `StorageUnavailableException`,
   `LeaseLostException`, `StaleTokenException`, `IndexUnavailableException`. The names of §7.1
   plus the `Exception` suffix, and `StorageUnavailable` for an outage of a store.

10. **`DocumentStore.readyIds()` (CF-08, #34).** The integrity check must know which books have a
    ready document. Asking `findReady` for each one would download every book; `readyIds()` reads
    only the ids (`{ready: true}`, projected to `_id` in MongoDB). Added to the contract test and
    to the in-memory fake.

## Consequences

- Changing a port after this PR needs a short ADR and a PR with only that change (plan §7.6).
- A new case of a port goes into its contract, never only into one adapter's test, so the fake
  and every adapter keep passing the same rules.
