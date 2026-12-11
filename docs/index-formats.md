# Index formats: what the writers leave and the readers read

The index adapters cannot depend on each other, so this is their contract: Daniel R. writes
(DR-07, DR-08, DR-09), Daniel P. reads (DP-04, DP-05, DP-07). Proposed in DP-04/DP-05 and
confirmed by Daniel R. in the reviews of #8 and #9.

## The versions: manifests in MongoDB (both designs)

Written by `MongoIndexPublisher` (`adapters/index-local`, DR-07), the publisher of both designs;
read by `MongoManifests` (`adapters/search-local`, DP-07) until the workers read through
`IndexPublisher.current()`. `apps/worker`'s `SearchReadsWhatThePublisherWritesTest` checks that
one reads what the other writes.

```
index_manifests  {_id: 42, books: [84, 2701, ...], books_digest: "sha256:…", token: 17,
                  artifact: {file_id: ObjectId, sha256: "sha256:…", bytes: 48211932}   (design A only),
                  published_by: "lab-pc08", published_at: Date}
index_meta       {_id: "CURRENT", version: 42, token: 17}
```

- `_id` and `version` are `long`; `books` are the ids, ascending; `books_digest` is
  `Manifest.digestOf(books)`, and a reader rejects a manifest whose books do not match it.
- Version 0 has no document: it is `Manifest.EMPTY`. CURRENT starts at `{version: 0, token: 0}`.
- `index_meta.CURRENT.token` is the newest PUBLISHER token seen. `fence(t)` raises it to `t`
  (or fails if it is higher); the publication of V+1 inserts the manifest and then moves CURRENT
  with `{_id: CURRENT, version: V, token ≤ t}`.
- **A manifest is never modified, and search only follows CURRENT.** The only manifest ever
  deleted is an orphan: number V+1 while CURRENT is V, left by an older token (fenced out, it can
  never become current) or by a crash of the same token more than 30 s ago. CURRENT never pointed
  to it.
- Writes are `w: majority`; reads are `majority` from the primary.

## Design A: the artifact of a version (GridFS)

- Bucket `index_artifacts`; `IndexArtifact.location` is the file id, 24 hexadecimal digits.
- `IndexArtifact.sha256` (`Digests.sha256(bytes)`, with the `sha256:` prefix) and `bytes` are of the file **as stored** (compressed): the reader checks
  both before it opens the file.
- A gzip of UTF-8 text, lines ended by `\n`:

```
{"format": 1, "version": 42, "books": 2, "terms": 3}
{"id": 84, "title": "Frankenstein", "author": "Mary Shelley", "language": "en", "year": 1993, "year_source": "release_date", "release_date": "October 1, 1993"}
{"id": 2701, "title": "Moby Dick", "author": null, "language": "en", "year": null, "year_source": null, "release_date": null}
monster<TAB>84 2701
sea<TAB>2701
whale<TAB>2701
```

1. The header: how many book lines and term lines follow. A file with fewer or more is rejected.
2. One JSON line per book, **exactly** the books of the manifest. Unknown fields are `null`.
3. One line per term: the term, a tab, and the ids of its books separated by one space, ascending,
   without repetitions, only of books of the version. A term appears once; no empty lists.

Terms and ids are in ascending order, and so are the book lines (by id), so the same books always
give the same bytes. The writer is `ArtifactFormat` in index-local (DR-08): `ArtifactFormatTest`
checks that it writes the example above byte for byte, and `SearchLoadsWhatDesignAWritesTest`
(apps/worker) that `LocalIndexReader` serves what it stores. The search-local tests use their own
encoder, `TestArtifacts`.

### How the artifact is built (DR-08)

- **Segments.** An indexer's `IndexWriter` (`MongoSegmentWriter`) stores one document per book in
  `index_segments`, with a majority write concern, before the book is marked INDEXED:
  `{_id: 84, title, author, language, year, year_source, release_date, terms: ["creature", "monster"]}`.
  The fields are those of the book line, plus the sorted terms. Writing the book again replaces
  the document. The segments are in MongoDB, not on the indexer's disk, so the publisher, on
  another worker, can still read them after the indexer has died.
- **Artifact.** The holder of the PUBLISHER lease (`GridFsVersionArtifacts`, called inside
  `MongoIndexPublisher.publish`) reads the segments of the version's books, encodes the artifact,
  and uploads it as `v<version>` with metadata `{version, books}`. Only then is the manifest that
  points to it inserted. The holder keeps the segments it has already read, so each publication
  reads only the new books.
- **Clean-up.** Storing version V deletes the artifacts with `metadata.version < V - 5`. Those are
  the old versions, and also the uploads for a version number that another publication won. Search
  workers always download the version CURRENT points to. A worker misses its file only if 5 more
  versions are published between the moment it reads CURRENT and the end of its download. Then
  the load fails, the version it serves stays the same, and its next refresh loads the new CURRENT.

## Design B: two maps in Hazelcast

Agreed in #2 (comments of 8 and 9 December).

| Map | Key | Value |
|---|---|---|
| `postings` | the term (`String`) | `int[]` of book ids, ascending, without repetitions |
| `books` | the book id (`Integer`) | `BookMetadata` (Hazelcast serializes the record as Compact) |

- The maps have no versions: a posting list only grows. The reader ignores the books that are not
  in the manifest of the version it serves, so a book written but not published stays invisible.
- A book of the manifest that is missing from `books` is an error (the version is not served).
- Both maps need at least one backup: losing a partition makes the reader answer 503, never an
  empty result.
- One backup survives one failure **once the cluster is safe** (all backups in sync). A member
  killed while partitions are still migrating, for example just after a member joined or left,
  can lose postings: in a test on a just-formed 3-member cluster, 7 of 15 kills lost some terms.
  Waiting until the cluster is safe before each kill lost none in 15. The failure tests kill one
  member at a time, and only when `PartitionService.isClusterSafe()` is true again.
- The writer is `HazelcastIndexWriter` in index-hazelcast (DR-09). It puts the metadata of the
  batch with `putAll`, and merges the ids into each posting list on the member that owns the term,
  with an entry processor (`AddPostings`) that receives only the terms of its partition. Two
  indexers adding to the same term cannot lose each other's ids, and writing a batch again
  changes nothing. The members need `adapter-index-hazelcast.jar` (deploy/infra/hazelcast.sh); a
  member without it makes `add` fail with an `IllegalStateException` that says so.
- `DesignsGiveTheSameAnswersTest` (apps/worker) writes the same batches with both writers,
  publishes one version with the real publisher, and checks that every query gets the same answer
  in design A and in design B.
