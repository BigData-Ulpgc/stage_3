# Endpoint inventory

Every HTTP route of the Stage 3 system (DP-01), separated as the statement asks (§3.3): the
**public** search API that the gateway publishes, the **health** checks that Consul uses, and
the **internal operations** of the cluster. Each route is in exactly one OpenAPI file and has one
owner, who reviews any change to it.

| Specification | What | Owner |
|---|---|---|
| [`search-openapi.yaml`](search-openapi.yaml) | Public search API, through nginx | Daniel Perdomo |
| [`worker-openapi.yaml`](worker-openapi.yaml) | Health and operations of every worker (not published by nginx) | each route says its owner (`x-owner`) |

There is one kind of process, the **worker** (`apps/worker`): one HTTP server per worker on
`WORKER_HTTP_PORT` (default **7070**), whatever its roles. Supporting infrastructure (nginx,
Consul, MongoDB, Hazelcast) is listed apart from the workers, as §2.2 of the statement asks.

## Public: through the gateway

Clients only use the gateway: `http://<gateway-host>:8080`. nginx removes the `/api` prefix and
sends the request to one worker of its pool: the workers registered in Consul as `search` whose
`GET /health/ready` passes. Any other path answers 404 `NOT_FOUND` from nginx, so `/health` and
`/ops` are never reachable from outside.

| Public route (nginx) | Internal route (worker) | Purpose | Owner |
|---|---|---|---|
| `GET /api/search` | `GET /search` | Keyword search with author, language and year filters, paginated | Daniel P. |
| `GET /api/books/{book_id}` | `GET /books/{book_id}` | Metadata of one published book | Daniel P. |
| `GET /api/search/filters` | `GET /search/filters` | Languages and year range of the served version | Daniel P. |

Every answer carries `index_version` and `snapshot_digest` (body and headers), `X-Served-By`
(the worker's `node_id`) and `X-Request-Id`. When no worker can answer, nginx itself answers
502/503/504 with code `NO_BACKEND` and the same error schema. nginx retries a request on another
worker only on a connection error or timeout (the routes are read-only), never on a 503 from a
worker.

## Health: for Consul and the routing trace

| Route (worker) | Consul uses it for | Answers | Owner |
|---|---|---|---|
| `GET /health/live` | service `worker` (every worker), check every 5 s | 200 while the process runs; never depends on the stores | Daniel P. |
| `GET /health/ready` | service `search` (workers with the search role), check every 2 s | 200 ready / 503 not ready, with `index_version`, `current_version`, `snapshot_digest`, `reasons` | Daniel P. |

Ready means "can serve the current index version": snapshot loaded (the current one, or the
previous one for at most `READY_STALE_GRACE_S` while the new one loads) and, in design B, Hazelcast
with quorum and no data lost. MongoDB not answering, partition migrations and queue lengths are
never part of it, so losing a node cannot empty the pool at once. The full rule is in `worker-openapi.yaml`.

## Internal operations

Served by every worker (they read and change the shared state), only inside the lab network.

| Route (worker) | Consumers | Purpose | Completion | Owner |
|---|---|---|---|---|
| `GET /ops/node` | matrix script, operators | This worker: host, roles, threads, leases it holds, current claims | done (read-only) | Daniel P. (with CF-06) |
| `POST /ops/jobs` | operators, benchmarks (DR-10), validation | Seed books (`{"book_ids": [...]}`) | accepted (202): follow it with `GET /ops/jobs` | Carlos (route: Daniel R.) |
| `GET /ops/jobs?books=` | indexing and freshness benchmarks (DR-10) | The books named, counted by state (`UNKNOWN`: never seen); reads only those books | done (read-only) | Daniel R. |
| `GET /ops/pipeline` | operators, benchmarks, chaos | Books per state, queue lengths, lease holders and tokens, current version | done (read-only) | Carlos |
| `GET /ops/tasks/{book_id}` | matrix script, integrity check | State of a book and every attempt (task id, stage, node, outcome) | done (read-only) | Carlos |
| `POST /ops/retry-failed` | operators | FAILED books back to the queue of the stage that failed | accepted (202) | Carlos |
| `GET /ops/index` | operators, freshness benchmark | The manifest `CURRENT` points to | done (read-only) | Daniel R. |
| `GET /ops/index/versions/{version}` | integrity check | One published manifest and its book ids | done (read-only) | Daniel R. |
| `GET /ops/integrity` | failure tests (CF-09) | Integrity check: lost books, documents and checksums, CURRENT against the book states; 503 when a store does not answer | done (read-only) | Carlos |

The `/ops` routes are the proposal of DP-01: their owners confirm or change them in the review of
this PR, and later changes follow plan §7.6 (OpenAPI and `http/` in the same PR).

## Interactions that are not HTTP

Most of the work between workers goes through Hazelcast and MongoDB, not HTTP. Their contracts:
`api/contracts/coordination.md` (coordination v2, Carlos, CF-01) and the ports of
`core/application/port` with `docs/adr/0001-core-ports.md` (Daniel R.).

---

# Stage 2 (legacy)

The rest of this file and the files `openapi.yaml`, `indexing-openapi.yaml`,
`ingestion-openapi.yaml` and `control-openapi.yaml` describe the **Stage 2 services**, which stay in
the repository (Maven profile `stage2`) until their code is moved into the hexagonal core
(DR-05). They are not part of the Stage 3 system and are removed with their modules.

All the HTTP endpoints of the Stage 2 system, separated into front-end, internal and
operational, as the assignment asks (§3.3). Each provider documents its endpoints in its own
OpenAPI file: every service has a `GET /status`, and one OpenAPI document cannot hold the same
path twice.

| Provider | Specification | Owner |
|---|---|---|
| Search Service | [`openapi.yaml`](openapi.yaml) | Daniel Perdomo |
| Indexing Service | [`indexing-openapi.yaml`](indexing-openapi.yaml) | Daniel Rodríguez |
| Ingestion Service | [`ingestion-openapi.yaml`](ingestion-openapi.yaml) | Carlos Falcón |
| Control Module | [`control-openapi.yaml`](control-openapi.yaml) | Carlos Falcón |

**Completion** says what a successful answer means: *done* (the work is finished when the
response arrives) or *accepted* (the work continues in the background; the row says how to
follow it). Every route is implemented. Every service answers errors with the same `Error`
schema, also for a route that does not exist (404 `NOT_FOUND`).

Only nginx (port 8080) and the Control Module (port 7000) are published outside Docker; the
rest of the services are reached by name inside the Docker network.

### Front-end

Consumed by the search front-end, always through nginx.

| Provider | Method and route | Consumers | Purpose | Completion |
|---|---|---|---|---|
| Search | `GET /search` | front-end | Keyword search with author, language and year filters, paginated | done (read-only) |
| Search | `GET /books/{book_id}` | front-end | Metadata of one published book | done (read-only) |
| Search | `GET /search/filters` | front-end | Languages and year range present in the published index | done (read-only) |

### Internal

Consumed by another service or by an operator, never by the front-end.

| Provider | Method and route | Consumers | Purpose | Completion |
|---|---|---|---|---|
| Indexing | `POST /index/update/{book_id}` | operators, validation | Index one complete book (metadata + posting lists + `index_log`) | done: indexed, visible after the next publish |
| Indexing | `POST /index/publish` | Control Module | Publish the indexed books as a new index version (`CURRENT`) | done: `CURRENT` points to the returned version; visible `INDEXED` books become `PUBLISHED` and a new version is announced with `IndexPublished` (without Hazelcast it still publishes) |
| Indexing | `POST /index/rebuild` | operators | Rebuild the whole index from the datalake into a new collection | done (DR-10): accepted (202), follow `rebuild` in `GET /index/status` of any replica |
| Indexing | `GET /index/status` | Control Module, operators | Books indexed and published, index size, rebuild progress | done (read-only) |
| Ingestion | `POST /ingest/{book_id}` | operators, validation | Download a book, split it into header and body and store it in the datalake | done: stored (`downloaded`), or it already was (`already_available`) |
| Ingestion | `GET /ingest/status/{book_id}` | operators, validation | Whether a book is complete in the datalake | done (read-only) |
| Ingestion | `GET /ingest/list` | operators, validation | Every book complete in the datalake | done (read-only) |
| Control | `POST /control/jobs` | operators, validation, benchmarks | Seed books to ingest, index and publish (`{"book_ids": [...]}`, up to 100,000) | accepted (202): follow `GET /control/status` and `GET /control/tasks/{book_id}` |
| Control | `GET /control/status` | operators, validation, benchmarks | Books per state, queue lengths, last publication, expired-lease check | done (read-only) |
| Control | `GET /control/tasks/{book_id}` | operators, validation | State of one book (its `book-state` entry) | done (read-only) |
| Control | `POST /control/retry-failed` | operators | Put the FAILED books back in the queue of the stage that failed (T11) | accepted: the books are back in their queue |

### Operational

| Provider | Method and route | Consumers | Purpose | Completion |
|---|---|---|---|---|
| every service | `GET /status` | Docker healthcheck, Control Module | Liveness of the process (it does not depend on MongoDB or Hazelcast) | done (read-only) |

Search adds the loaded `index_version` to its `GET /status`, and Ingestion its book `source`,
its `coordination` (`connecting` until the cluster answers: `/status` never waits for it) and
what its `ingest-queue` workers did. The Control adds its `coordination` too; its `/control`
routes answer 503 `COORDINATION_UNAVAILABLE` while it is not `connected`.

### Interactions that are not HTTP

Most of the work between services goes through Hazelcast and MongoDB instead of HTTP calls.
Those contracts are documented separately:

| Contract | Between | Where |
|---|---|---|
| `book-state`, `ingest-queue`, `index-queue` (consumed by the Indexing writer that holds `index-writer`), `index-events` (`IndexPublished`), lock `index-writer` (`IMap.lock`, not CP), `coordination-meta` | Control, Ingestion, Indexing, Search | [`api/contracts/coordination.md`](contracts/coordination.md) (CF-02) |
| Datalake by ranges and `<id>._READY` | Ingestion → Indexing, Control | [`api/contracts/datalake-readiness.md`](contracts/datalake-readiness.md) (CF-07) |
| Book metadata (A: `index_segments` and the artifact; B: IMap `books`) | `index` workers → `PUBLISHER` holder, search workers | [`api/contracts/index-publication.md`](contracts/index-publication.md) §3 (DR) |
| `index_manifests`, `index_meta` (`CURRENT`), `index_segments`, GridFS `index_artifacts` (A), IMap `postings` (B) | `index` workers → `PUBLISHER` holder → search workers | [`api/contracts/index-publication.md`](contracts/index-publication.md) (DR) |
