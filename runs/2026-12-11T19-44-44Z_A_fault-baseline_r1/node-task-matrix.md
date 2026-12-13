# Node × task matrix

Run `2026-12-11T19-44-44Z_A_fault-baseline_r1`. Built by `evidence/build-matrix.py` from 4 log file(s).

Each cell gives how many tasks of that kind the node finished, and the first one: look its ID up
in that node's log. Ingest and index count `COMPLETED` books; search counts answers 200 to
`/search`.

| Node | Ingest | Index | Search | Published | Coordinator | All three |
|---|---|---|---|---|---|---|
| `backend-1` | 503 · book 2004011, task `da5a5ea7-6b3e-4d09-b17a-ff1e385da0df` | 490 · book 2004009, task `4249807d-3fee-49a3-898c-e338593e7550` | — | v10 (token 4), v11 (token 4) | — | ❌ no search |
| `backend-2` | 497 · book 2004008, task `c6f18427-a18e-4ce9-8711-34ac201da60c` | 510 · book 2004011, task `d8e13f40-5780-4dad-a700-720374704c51` | — | — | `COORDINATOR#2@backend-2` | ❌ no search |
| `frontend-1` | — | — | 3127 · request `trace-000001` | — | — | ❌ no ingest, index |
| `frontend-2` | — | — | 3131 · request `trace-000003` | — | — | ❌ no ingest, index |

**0 of 4 nodes ingested, indexed and searched.**
