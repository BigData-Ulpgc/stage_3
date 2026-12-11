# Index publication contract (Stage 3)

**Owner:** Daniel Rodríguez. **Writers:** the workers with the `index` role (posting lists) and the
holder of the `PUBLISHER` lease (versions). **Readers:** the workers with the `search` role, and
the `/ops/index/*` routes of every worker (`worker-openapi.yaml`). **Implemented by:**
`core/application` (`IndexFromQueue`, `PublishVersion`, `SnapshotRefresher`), `adapters/index-local`
(`MongoSegmentWriter`, `GridFsVersionArtifacts`, `MongoIndexPublisher`),
`adapters/index-hazelcast` (`HazelcastIndexWriter`), `adapters/search-local` and
`adapters/search-hazelcast` (the readers, DP-04, DP-05, DP-07).

**Status: v2.0.** It replaces the Stage 2 contract (one `inverted_index` collection,
`index_books`, `POST /index/publish`), which no Stage 3 code uses. It writes down plan §4.4 and
§7.3 as `develop` implements them (DR-05 to DR-09, DP-04 to DP-07). The bytes of each structure
(artifact lines, segment documents, map values) are in
[`docs/index-formats.md`](../../docs/index-formats.md), which this file does not repeat. Changing
anything here (collections, maps, fields, the order of the writes, the visibility rule) needs the
approval of the other two members (plan §5.3).

It answers statement §3.2.2 (*"publish a completed update before search can read it"*) and §3.3
(the shared-state layout and its synchronization rules, as the contract of a non-HTTP
interaction). The book states and their transitions are in [`coordination.md`](coordination.md);
the leases and their fencing tokens are in [ADR 0003](../../docs/adr/0003-leader-lease-in-mongodb.md).

## 1. Principles

- **A version is an immutable manifest.** Version V is the complete, sorted set of its books,
  written once (insert-only) before anything points to it, with the sha256 of that set
  (`books_digest`). Two search replicas that serve V serve exactly the same books, whenever they
  loaded it (FB-2: in Stage 2 a second publisher could still add books to a published version).
- **A book is visible if and only if it is in the manifest that `CURRENT` points to.** Every
  reader applies this rule; nothing else makes a book visible.
- **One atomic switch.** `CURRENT` is one document, moved by a compare-and-set. A reader sees all
  of V or all of V+1, never part of V+1.
- **Only the holder of the `PUBLISHER` lease publishes, and an old holder cannot.** Each
  publication carries the holder's fencing token. A new holder fences the store before it does
  anything else, and the compare-and-set rejects an older token (`StaleTokenException`).
- **Writing is not publishing.** Indexers may write books that are not visible yet, or that never
  will be. The readers always start from the manifest.
- **A book state follows its evidence.** A book becomes `INDEXED` only after its posting lists are
  durable, and `PUBLISHED` only after `CURRENT` points to a version that contains it.

## 2. Where everything is

| Structure | Store | One entry | Written by | Read by | Design |
|---|---|---|---|---|---|
| `index_manifests` | MongoDB | per version: its manifest (§6) | the `PUBLISHER` holder, insert-only | search workers, `/ops/index/*` | A and B |
| `index_meta` | MongoDB | only `CURRENT` (§6) | the `PUBLISHER` holder, compare-and-set | search workers, `/ops/index/*` | A and B |
| `index_segments` | MongoDB | per indexed book: metadata and terms (§5) | `index` workers, upsert | the `PUBLISHER` holder | A |
| `index_artifacts` (GridFS) | MongoDB | per version: the complete copy of the index (§4) | the `PUBLISHER` holder | search workers (download) | A |
| `postings` | Hazelcast IMap | per term: its posting list (§4) | `index` workers, entry processor | search workers (on the owner member) | B |
| `books` | Hazelcast IMap | per book: its metadata (§3) | `index` workers, `putAll` | search workers | B |

Everything in MongoDB is in the database `MONGO_DATABASE` (`search_engine`) of the replica set,
written with `w: majority` and read with `readConcern: majority` from the primary. A version
acknowledged by the publisher survives a failover, and a new primary never shows an older
`CURRENT`. The Hazelcast maps have one synchronous backup on another machine (§9).

## 3. Book metadata

The fields are those of `BookMetadata`: `id`, `title`, `author`, `language`, `year`,
`year_source`, `release_date`. A missing value is an explicit `null`. The parser (DR-03, FB-1)
reads them from the header only. It keeps the Stage 2 rules (`author` from `Author:` or else
`Creator:`; `language` as the ISO 639-1 code of the first language; `year` from
`Original publication` or else `Release date`, with `year_source` saying which), and fixes FB-1:
an empty header field no longer absorbs the next line.

Design A keeps them in each segment and in each artifact's book lines; design B keeps them in the
`books` map (Compact serialization of the record). The search workers read them once per version
and keep them in memory.

## 4. Posting lists

A posting list is the ascending list of the ids of the books whose **body** contains a term,
without repetitions. The terms come from the `Tokenizer` of `core/domain` (DR-05): the same rules
as in Stage 2, applied to the body only, so header words are not searchable. Search tokenizes the
query with the same class. Changing the tokenizer or its stopwords means re-indexing every book.

- **Design A:** the posting lists of version V exist only inside its artifact, a gzip in
  `index_artifacts` whose sha256 and size are in the manifest. The `PUBLISHER` holder builds it
  from the segments of exactly the books of V, so its book lines and posting lists are those of V
  and nothing else.
- **Design B:** one `postings` entry per term, partitioned by term. A list only grows: the ids of
  a batch are merged into it on the member that owns the term. It may hold books that are not in
  the version being served, and the reader drops them (§8).

## 5. What an indexer writes, and in which order

One turn of an `index` worker (`IndexFromQueue`):

1. Claim up to a batch of books from the indexing queue (coordination contract).
2. For each one, read it from the `DocumentStore` only if it is `READY`, and check its sha256. Parse
   the header into metadata and tokenize the body. A book with no terms left fails with
   `EMPTY_BOOK` and nothing is written for it. The other errors and their codes are in the
   coordination contract.
3. Write all the prepared books in one `IndexBatch`:
   - design A: one segment per book in `index_segments` (`MongoSegmentWriter`, an upsert);
   - design B: the metadata in `books`, then the ids merged into `postings` (`HazelcastIndexWriter`).
4. **Only then** mark each book `INDEXED`. A worker whose lease on a book expired gets
   `LEASE_LOST`, and its result does not count.

Writing is idempotent: writing a batch again replaces the same segments (A), or replaces the same
metadata and merges ids that are already there (B). If step 3 fails, the whole batch fails with
the write's error code and is retried. A store that is down (`STORAGE_UNAVAILABLE`) does not use
up an attempt.

## 6. Publication documents

```
index_manifests  {_id: 42, books: [84, 1342, 2701], books_digest: "sha256:…", token: 17,
                  artifact: {file_id: "…", sha256: "sha256:…", bytes: 81234},   (design A only)
                  published_by: "lab-pc08", published_at: ISODate("2026-12-10T09:15:12.345Z")}
index_meta       {_id: "CURRENT", version: 42, token: 17}
```

| Document | Field | Meaning |
|---|---|---|
| manifest | `_id` | The version: they start at 1 and grow by 1 |
| | `books` | Every book of the version, ascending: the previous version's plus the new ones |
| | `books_digest` | `Manifest.digestOf(books)`: sha256 of the sorted ids, one per line. It is the `snapshot_digest` that `/health/ready` shows |
| | `token` | The fencing token of the holder that published it |
| | `artifact` | Design A only: GridFS file id, sha256 and size of the file as stored |
| | `published_by`, `published_at` | The holder's node id, and the time of the insert (milliseconds) |
| `CURRENT` | `version` | The visible version |
| | `token` | The highest token that has fenced the store: an older one cannot publish |

A manifest is never modified. Without `CURRENT`, or with `version: 0`, nothing has been published:
the readers serve version 0, an empty manifest.

## 7. Publishing version V+1

One turn of the publisher loop (`PublishVersion`) on the worker that tries to hold the `PUBLISHER`
lease:

1. Take or renew the lease. If another node holds it, the turn ends.
2. With a token this instance has not fenced yet, **fence** the store:
   `CURRENT.token := max(CURRENT.token, token)`. If a newer token is there, the turn ends with
   `FENCED_OUT` and the lease is released.
3. Read the `INDEXED` books. If there are none, the turn ends.
4. Publish them (`MongoIndexPublisher.publish`):
   1. fence again, and read `CURRENT` = V. If every book is already in V, return V (a retry after
      step 5 failed);
   2. design A: build and upload the artifact of V+1 (§4);
   3. **insert** the manifest of V+1. If that number is taken, see §9 (orphans) and try again;
   4. **compare-and-set** `{_id: "CURRENT", version: V, token ≤ t}` → `{version: V+1, token: t}`.
      This is the moment the books become visible, all at once. If it matches nothing, a newer
      holder fenced the store: `StaleTokenException`, and the manifest of V+1 is an orphan that no
      reader ever reads.
5. Mark `PUBLISHED` the books that are in the new manifest.

## 8. Reading (search workers)

`SnapshotRefresher` polls `CURRENT` (`INDEX_POLL_MS`) and, when it is newer than the version
loaded, reads its manifest and has the reader load it. The poll and the load run in different
threads: a slow download does not hide a newer version or a store that went down.

- **Design A** (`LocalIndexReader`): download the artifact to `INDEX_DIR`, check its size and
  sha256 **before** reading it, check that its books are exactly the manifest's, then swap the
  snapshot with one write. A failed load leaves the served version as it was.
- **Design B** (`HazelcastIndexReader`): read from `books` the metadata of the books that are new
  in the version, and keep the manifest's ids. Each query reads the posting lists of its terms on
  the members that own them, and drops the ids that are not in the manifest. If a book of the
  manifest is missing from `books`, the version is not loaded and the worker keeps the previous
  one: it never serves a version with books it cannot show.

Both report the version they serve and its `books_digest` in every response and in `/health/ready`.
The visibility rule of statement §3.2.2 is then: a search sees an update when the backend that
answers has loaded a manifest that contains it.

## 9. Failures and recovery

| Failure | What happens | Who fixes it |
|---|---|---|
| An indexer dies before step 3 of §5 | Nothing written, the book is not `INDEXED` | Its lease expires and another worker indexes it |
| It dies between steps 3 and 4 of §5 | Segments or postings written, the book still not `INDEXED`: invisible | The same: indexing it again writes the same data |
| The publisher dies after inserting V+1 and before the compare-and-set | A manifest V+1 that `CURRENT` never pointed to (an orphan): invisible | The next holder deletes it if it was left by an older token, or by its own token more than 30 s ago (`ORPHAN_AFTER`), and publishes V+1 again |
| It dies after the compare-and-set and before marking `PUBLISHED` | Visible, but still `INDEXED` | The next turn finds them all in `CURRENT` and marks them |
| An old holder wakes up after a pause | Its fence or its compare-and-set fails with `StaleTokenException`: it publishes nothing | Nobody: it releases the lease and stops |
| MongoDB has no primary | Indexing (both designs read the books from MongoDB), publishing and loading fail with `STORAGE_UNAVAILABLE` and are retried. Search keeps serving the version it has loaded | The replica set elects a primary; acknowledged versions survive (`w: majority`) |
| A Hazelcast member dies (B) | Its partitions are served from their backups, and no posting list is lost **if the cluster was safe** (no migrations) | Hazelcast promotes the backups and makes new ones. The failure tests kill one member at a time, and only when `isClusterSafe()` is true again (`docs/index-formats.md`) |
| A partition of `postings` or `books` is lost (B) | The reader answers 503, never an empty result | Re-index the books of the version |
| A search worker falls more than 5 versions behind while downloading (A) | Its artifact may have been deleted: the load fails and it keeps its version | Its next poll loads the new `CURRENT` |

## 10. Configuration

| Variable | Default | Used by |
|---|---|---|
| `MONGO_URI`, `MONGO_DATABASE` | `mongodb://localhost:27017/?replicaSet=rs0`, `search_engine` | every worker |
| `HZ_MEMBERS`, `HZ_CLUSTER_NAME` | `localhost:5701`, `search-engine` | design B, and the coordination of both designs |
| `DESIGN` | (required) | `A` or `B`: which writer and which reader the worker mounts |
| `INDEX_DIR` | `data/index` | design A search workers: where the downloaded versions are kept |
| `INDEX_POLL_MS` | 1000 | search workers: how often they check `CURRENT` |

The variables of the `index` role and of the publisher loop (batch size, threads, how often a
turn runs) come with the wiring of those roles in `apps/worker`, which will add them here.

## 11. Limits

- A MongoDB document is at most 16 MB: one manifest holds about a million book ids (BSON spends
  about 12 bytes on each element of an array), and one segment a book with several hundred
  thousand distinct terms. A Gutenberg book has tens of thousands at most.
- Design A rebuilds the whole artifact on every publication, so publishing gets slower as the
  index grows. The holder keeps the segments it has already read, so it reads only the new ones
  from MongoDB. DR-10 measures the cost.
- Design A keeps the artifacts of the last 5 versions (`GridFsVersionArtifacts.KEEP_VERSIONS`).
- Design B's posting lists only grow. Re-indexing a book with fewer terms leaves its id in the old
  lists, which is harmless for a book whose content never changes once it is `READY`.
