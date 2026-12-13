# Runs of Stage 3

One folder per run, `<UTC start>_<design>_<experiment>_r<repetition>/`: `manifest.json` (commit,
configuration, times), `results.csv` and, depending on the experiment, `raw/`, `logs/`,
`integrity.jsonl`, `summary.md` and `node-task-matrix.md`.

All the runs here are of **design A**, on the **simulated laboratory** (`simulated-lab/`: five isolated
machines on one computer), on 11 December 2026 and commit `c7b42b1` (tag `v0.3-lab`). There are no runs
of design B. What was done on the real machines is in [`lab-2026-12-11.md`](lab-2026-12-11.md).

| Runs | Experiment | In the report |
|---|---|---|
| `*_A_search-load-{1i1h,2i2h,3i3h,4i4h}_r{1,2,3}` | Search with 1 to 4 instances, 3 repetitions | Section 5.3, Figures 3 and 4, Table 9 |
| `*_A_index-batch-1i1h2t_r1` (three) | Calibration of indexing and freshness | Section 5.5, Table 12 |
| `2026-12-11T19-44-44Z_A_fault-baseline_r1` | Baseline of the fault test | Section 5.4, Table 11, Figure 5 |
| `2026-12-11T19-52-05Z_A_fault-one-node_r1` | Worker of backend 2 killed for 60 s | Section 5.4, Tables 10 and 11, Figure 5 |

- `expected.tsv`: the right answers of `shared/queries.txt` over the 200 books of `shared/book_ids.txt`.
- **Requests of the search runs** (`raw/c<clients>.csv.gz`, 250 MB): too big for the repository. They are
  the file `stage3-search-raw.zip` of the release `v1.0`.
- `python3 docs/report/stage3/figures.py` makes the figures and `tables.md` of the report from this folder.
- `node-task-matrix.md` counts the whole log of each worker. In the fault run, the log of `backend-1` also
  has the batch of the baseline: `tables.md` counts only the books of each run.
- `2026-12-11T19-30-58Z_A_index-batch-1i1h2t_r1` is not here: the worker ran out of memory and the run
  left no data (Section 5.7).
