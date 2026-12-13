# Node × task matrix

Run `2026-12-11T19-52-05Z_A_fault-one-node_r1`. Built by `evidence/build-matrix.py` from 4 log file(s).

Each cell gives how many tasks of that kind the node finished, and the first one: look its ID up
in that node's log. Ingest and index count `COMPLETED` books; search counts answers 200 to
`/search`.

| Node | Ingest | Index | Search | Published | Coordinator | All three |
|---|---|---|---|---|---|---|
| `backend-1` | 1262 · book 2004011, task `da5a5ea7-6b3e-4d09-b17a-ff1e385da0df` | 1266 · book 2004009, task `4249807d-3fee-49a3-898c-e338593e7550` | — | v10 (token 4), v11 (token 4), v12 (token 4) … (4 in all) | `COORDINATOR#3@backend-1` | ❌ no search |
| `backend-2` | 241 · book 2005008, task `98fb362b-3af1-48a7-8ef9-62ece94a9c0b` | 224 · book 2005010, task `491f32e2-a867-4564-b8c9-7992c768df6e` | — | — | — | ❌ no search |
| `frontend-1` | — | — | 6261 · request `trace-000001` | — | — | ❌ no ingest, index |
| `frontend-2` | — | — | 6262 · request `trace-000003` | — | — | ❌ no ingest, index |

**0 of 4 nodes ingested, indexed and searched.**
