# Indexing and freshness on the cluster (DR-10)

Two questions of the statement (4.2), for design A and design B:

- **Indexing:** how many books, and how many postings, the cluster indexes per second.
- **Freshness:** how long from the end of an update until **every** eligible backend gives the right
  answer (plan §9).

The JMH benchmarks of the folder above measure the CPU part of indexing alone, on one machine. These
scripts measure the whole cluster, with MongoDB, Hazelcast, the publisher and the search workers.

## How it works

Each repetition seeds a new batch with `POST /ops/jobs` and follows it:

```
seed ──► every book INDEXED ──► every book PUBLISHED ──► every backend in the pool serves it
         end of the update       CURRENT moved            freshness of each backend
```

- **Progress** comes from `GET /ops/jobs?books=…`, every 0.25 s. It reads only the state of the books of
  the batch, so it does not load the cluster during the measurement. `GET /ops/integrity` reads every
  book, so it is used only between measurements: to check that the cluster is idle, and once to learn
  the version that holds the whole batch.
- **Indexing rate:** the books, and postings, indexed between 10 % and 90 % of the batch, divided by
  the time between those two points. The start (ingestion of the first books) and the tail (the last
  indexer to finish) are left out. `update_*` is the whole batch, from the seed.
- **Saturation:** `index_saturated` is the fraction of that window in which some book was waiting for
  an indexer (`DOWNLOADED > 0`). Below 0.8, ingestion was feeding the indexers too slowly: the rate is
  partly that of ingestion, and the script says so.
- **Freshness:** for each backend in `/gateway/pool`, a thread asks `GET /books/{last book}` every 0.2 s.
  A backend is fresh from its first answer 200 whose `X-Index-Version` is the version that holds the
  whole batch. After that, the script asks every backend for every book of the batch: `not_served` must
  be 0.
- **One clock:** every time is taken on the machine that runs the script, so the clocks of the cluster
  do not need to agree. The resolution is `--poll` (0.25 s).

### The same work in every run

A run can only index books the cluster has never seen, and nothing empties the cluster between runs.
`make_corpus.py` therefore gives every batch **the same N texts under new ids**: batch b is
`2000000 + (b-1)·N + 1 … 2000000 + b·N`. The copies are hard links, so they take no extra disk.

- The texts are N synthetic books of DR-16 (seed 42). They are reproducible, and calibrated against
  real ones.
- The postings of a book are its distinct terms, counted with the indexer's own code
  (`CountTerms.java`: `BookSplitter`, then `Tokenizer.standard()`).
- The singles, for freshness after a one-book update, are all the book with the median number of
  postings.

## In the lab

1. On **every machine with the role `ingest`**, and on **the machine that runs the script** (outside the
   cluster), with the same arguments:

   ```bash
   mvn -B -DskipTests package
   python3 benchmarks/indexing/cluster/make_corpus.py --out ~/dr10 --books 300 --batches 30 --singles 60
   ```

   The digest it prints must be the same on every machine.

2. Start the ingest workers with the local source. Books already published stay as they are. On
   Fedora, label the folder for SELinux first:

   ```bash
   chcon -R -t container_file_t ~/dr10/books
   BOOK_SOURCE=local BOOK_SOURCE_DIR=~/dr10/books deploy/run-node.sh --roles ingest,index,coordinator ...
   ```

3. For each design and each configuration, start the index workers it needs, then:

   ```bash
   python3 benchmarks/indexing/cluster/run_indexing.py --worker http://<B1>:7070 --gateway http://<F1>:8080 \
       --corpus ~/dr10/corpus.json --design A --indexers 2 --hosts 2 --threads 2
   ```

   The script waits until the cluster is idle. It refuses a pool whose backends are not ready or not on
   the same version.

4. Freshness of a one-book update, once per design:

   ```bash
   python3 benchmarks/indexing/cluster/run_indexing.py ... --kind single --repetitions 10
   ```

### Configurations

Base plus 3 configurations, the same in A and in B. What changes is the number of index workers, on
separate machines, with `INDEX_THREADS=2`:

| Name | `--indexers` | `--hosts` | `--threads` |
|---|---|---|---|
| base | 1 | 1 | 2 |
| c1 | 2 | 2 | 2 |
| c2 | 3 | 3 | 2 |
| c3 | 4 | 4 | 2 |

With 3 repetitions that is 12 batches per design. 30 batches leave some to spare for runs that go
wrong.

**Write down for each run:**
- `PUBLISH_INTERVAL_MS`: freshness cannot be shorter than the wait for the next publication;
- the size of the index before the run: `index_books_before` in `manifest.json` grows from run to run;
- anything else that was running on the machines.

**Design B:** every batch adds about 1 million postings to the Hazelcast maps, with their backups. Look
at the memory of the members (`docker stats stage3-hazelcast`) after the first runs.

## Output

`runs/<run_id>/` contains:
- `manifest.json`: configuration, books, pool, versions, times and commit;
- `results.csv`: the same columns as the search benchmark, with `component=indexing`;
- `raw/timeline.csv`: the books in each state at each poll;
- `raw/probes.csv.gz`: every question to every backend.

| Metric | Unit | Meaning |
|---|---|---|
| `index_books_per_s`, `index_postings_per_s` | books/s, postings/s | Rate between 10 % and 90 % of the batch |
| `index_window_s`, `index_saturated` | s, fraction | That window, and how much of it the indexers had work waiting |
| `update_s`, `update_books_per_s`, `update_postings_per_s` | s, books/s, postings/s | From the seed until the whole batch is indexed |
| `publish_lag_s` | s | From the end of the update until the whole batch is published |
| `freshness_s` (scope `cluster`) | s | From the end of the update until the **last** backend serves the batch |
| `freshness_s` (scope `<backend>`) | s | The same, for each backend |
| `freshness_min_s`, `propagation_s` | s | The first backend; from the publication until the last backend |
| `books_failed`, `not_served` | books, answers | Must be 0 |

## Limits

- **Postings rate:** it is the rate in books multiplied by the mean postings per book of the batch.
  Every book of a batch is a different text, so a window can hold slightly bigger or smaller books than
  the mean.
- **Freshness of a backend:** it is the first answer at or after the version that holds the whole
  batch, so it is late by at most `--probe` (0.2 s). The end of the update is late by at most `--poll`.
- **Growing index:** each run indexes into a bigger index than the one before. Alternate the order of
  the configurations between repetitions so that size does not favour one of them.
