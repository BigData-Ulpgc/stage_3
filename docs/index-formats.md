# Index formats: what the writers leave and the readers read

The index adapters cannot depend on each other, so this is their contract: Daniel R. writes
(DR-08, DR-09), Daniel P. reads (DP-04, DP-05). **Proposed in DP-04/DP-05; Daniel R. confirms.**

Both readers get the version to serve from `IndexPublisher.current()` (the manifest CURRENT
points to), so the collections `index_manifests` and `index_meta` (plan §7.3) are known only to
the publishers.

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

The encoder the tests use is `TestArtifacts` in `adapters/search-local/src/test`.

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
- The writer is `HazelcastIndexWriter` in index-hazelcast (DR-09). It puts the metadata of the
  batch with `putAll`, and merges the ids into each posting list on the member that owns the term,
  with an entry processor (`AddPostings`) that receives only the terms of its partition. Two
  indexers adding to the same term cannot lose each other's ids, and writing a batch again
  changes nothing. The members need `adapter-index-hazelcast.jar` (deploy/infra/hazelcast.sh); a
  member without it makes `add` fail with an `IllegalStateException` that says so.
- `DesignsGiveTheSameAnswersTest` (apps/worker) writes design B with this writer and checks that
  every query gets the same answer as in design A.
