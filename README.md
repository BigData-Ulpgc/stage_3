# Stage 3 — Distributed Search Cluster

Big Data · Grado en Ciencia e Ingeniería de Datos · ULPGC · 2026-2027 · Group **BigData-Ulpgc**

A search engine for Project Gutenberg books that runs on a cluster, with every service on at least
two machines, and the comparison of two designs:

| | Design A | Design B |
|---|---|---|
| Where the index is | A complete copy in each search worker | Split among the members of a Hazelcast cluster, with a backup of each part |
| How a search reads it | From its own memory | The terms are looked up on the members that have them |
| How a new version arrives | Each worker downloads it and checks it before using it | It is in the shared maps; each worker changes the books it accepts |

**Video:** _pending (DP-12)_ · **Report:** _pending (CF-10)_

| I want to... | Go to |
|---|---|
| Deploy it on the machines of the lab | [`deploy/README.md`](deploy/README.md) |
| Try it on one computer | [Quick start](#quick-start) |
| Know the API | [`api/endpoints.md`](api/endpoints.md) |
| Repeat the search benchmarks and the fault tests | [`benchmarks/search/cluster/README.md`](benchmarks/search/cluster/README.md) |
| Know the format of the index | [`docs/index-formats.md`](docs/index-formats.md) |
| Read about Stage 2 | [`docs/stage2.md`](docs/stage2.md) |

## Requirements

| What | Version | For |
|---|---|---|
| Docker | 24 or newer | Every machine of the cluster |
| Bash and `curl` | any | The scripts of `deploy/` (on Windows, inside WSL 2) |
| Java (JDK) | 17 | Building, and the load generator |
| Maven | 3.9 | Building |
| Python | 3.9 or newer | The measurements; `matplotlib` only for the figures |

The images are downloaded by the scripts: MongoDB 8.2.12, Hazelcast 5.7.0, Consul 1.20, nginx
(see [`deploy/infra/gateway/Dockerfile`](deploy/infra/gateway/Dockerfile)) and Eclipse Temurin 17.

## How it works

```mermaid
flowchart LR
    client([Client]) -->|/api/search| nginx
    consul[Consul] -.->|which are ready| nginx
    nginx -->|/search| s1[Worker: search]
    nginx -->|/search| s2[Worker: search]
    w1[Worker: ingest, index] --> mongo[(MongoDB<br/>replica set)]
    w2[Worker: ingest, index] --> mongo
    mongo -->|A: index and versions<br/>B: versions| s1 & s2
    hz[(Hazelcast members)] -->|B: index| s1 & s2
    w1 & w2 -->|work, B: index| hz
    s1 & s2 -.->|health| consul
```

- **One program for everything.** The same `worker.jar` runs on every machine; `WORKER_ROLES`
  (`ingest`, `index`, `search`, `coordinator`) and `DESIGN` (`A` or `B`) say what it does.
- **Only workers that are ready get searches.** A worker is ready if it can serve the published
  version; Consul asks it every 2 seconds and nginx changes its list by itself.
- **One public route.** nginx turns `/api/search` into the worker's `/search`. Health
  (`/health/*`) and operation (`/ops/*`) are not reachable through it.
- **Every answer is traceable**: `X-Request-Id`, `X-Served-By` (which worker), `X-Index-Version`
  and `X-Snapshot-Digest` (which index).

The code is hexagonal, and ArchUnit checks it on every build:

| Path | What it is |
|---|---|
| `core/domain`, `core/application` | The rules and the use cases, without frameworks; the ports |
| `adapters/*` | One module per technology: HTTP, search in A and B, Consul, MongoDB, Hazelcast |
| `apps/worker` | The program: it connects the adapters of its roles |
| `architecture` | The rules of dependency |
| `api/`, `http/` | OpenAPI, contracts and executable examples |
| `deploy/` | How to run it on the cluster |
| `benchmarks/`, `runs/` | The measurements, and their raw data by run ID |

## Quick start

On one computer, with everything in containers and an index of made-up books:

```bash
mvn -B -DskipTests install
cp deploy/cluster.env.example deploy/cluster.env     # and edit it: the address of this computer, and ONE machine in MONGO_HOSTS
deploy/infra/mongo.sh start && deploy/infra/mongo.sh init
deploy/infra/gateway.sh start
deploy/run-node.sh --roles search --design A --node-id one --port 7070
deploy/run-node.sh --roles search --design A --node-id two --port 7071
MONGO_URI='mongodb://localhost:27017/?directConnection=true' mvn -B -q -pl apps/worker exec:java \
    -Dexec.mainClass=es.ulpgc.bigdata.worker.search.DemoIndex -Dexec.classpathScope=test -Dexec.args=200
curl -i 'http://localhost:8080/api/search?q=whale'
```

Several processes on one computer are only for trying: the assignment asks for several machines.

## Configuration of a worker

`deploy/run-node.sh` sets what changes between machines; the rest is in
[`deploy/design-a/worker.env`](deploy/design-a/worker.env) and
[`deploy/design-b/worker.env`](deploy/design-b/worker.env).

| Variable | Default | What it is |
|---|---|---|
| `NODE_ID` | host name | Identity in logs, answers and evidence |
| `WORKER_ROLES`, `DESIGN` | required | What it does |
| `WORKER_HTTP_PORT`, `HTTP_THREADS` | 7070, 64 | Its HTTP server |
| `ADVERTISE_HOST` | host name | How the other machines reach it |
| `CONSUL_ADDR` | none: not registered | Consul |
| `MONGO_URI`, `MONGO_DATABASE` | `localhost`, `search_engine` | MongoDB |
| `HZ_MEMBERS`, `HZ_CLUSTER_NAME` | `localhost:5701`, `search-engine` | Hazelcast |
| `HZ_MIN_MEMBERS` | 2 | B: with fewer members, the worker is not ready |
| `SEARCH_B_MODE` | `executor` | B: `executor` looks the terms up on the members; `remote-read` fetches them |
| `INDEX_DIR` | `data/index` | A: where the copies of the index are |
| `INDEX_POLL_MS` | 1000 | How often it looks for a new version |
| `READY_STALE_GRACE_S` | 30 | How long it may serve an old version and still be ready |

## Tests

```bash
mvn -B verify                 # Stage 3 and the rules of architecture
mvn -B -Pstage2 verify        # also the modules of Stage 2
```

The tests against MongoDB, Hazelcast and Consul need `MONGO_URI`, `CONSUL_ADDR`... and are skipped
without them.

## Contributing: branches, pull requests and protection rules

### Branches

| Branch | Role |
|---|---|
| `main` | Stable. Only receives a PR from `develop` when a milestone closes (v0.1 … v1.0), then it is tagged. Always builds and starts. |
| `develop` | Integration. Every work branch starts here and comes back through a PR. |
| `feature/<area>/<ID>-<desc>` | One task of the plan, e.g. `feature/common/DR-02-migrate-stage1`, `feature/search/DP-04-filters`. |
| `infra/…`, `contract/…`, `test/…`, `bench/…`, `docs/…`, `fix/…` | Docker/Hazelcast/MongoDB config, changes in `api/`, validation, experiments, report, fixes. |

### Rules enforced by GitHub on `develop` and `main`

Configured in *Settings → Branches*. They apply to everyone, administrators included.

| Rule | What it means for you |
|---|---|
| Require a pull request before merging | `git push` directly to `develop` or `main` is rejected: every change goes through a PR. |
| Required approvals: 1 | The PR cannot be merged until **another** member clicks *Approve* (the author's own approval does not count). |
| Dismiss stale approvals when new commits are pushed | If you push a new commit after the approval, the PR has to be approved again: what is merged is exactly what was reviewed. |
| Do not allow bypassing the above settings | Nobody, not even an admin, can merge skipping the rules. |
| No force pushes, no deletions | Nobody can rewrite the history of `develop`/`main` or delete them. |
| Require status checks to pass *(when CI exists)* | Only PRs with `mvn -B verify` green can be merged. |

### Team agreements (not enforced by GitHub)

- A PR that touches `common/`, the parent `pom.xml`, `api/`, `hazelcast/`, the MongoDB collections or
  `docker-compose.yml` needs the approval of **both** other members. On this plan GitHub lets us request
  only one reviewer: request one and mention the other (`@user`) in the PR; any member can approve.
- PRs to `main` only come from `develop`.
- Merge with **Create a merge commit** (never *Squash*), so the history shows each person's commits.
- Do not delete `develop` when GitHub offers *Delete branch* after a merge (feature branches, yes).
- Conventional Commits with scope: `feat(search): …`, `build(docker): …`, `test(chaos): …`.

### Daily workflow

```bash
git checkout develop && git pull                       # start from the latest develop
git checkout -b feature/indexing/DR-05-api             # one branch per task
# ... commits ...
git pull origin develop                                # keep it up to date (every morning; a merge, no force push needed)
git push -u origin feature/indexing/DR-05-api          # then open the PR against develop
```

Review: in the PR, *Files changed* → comment on lines if needed → *Review changes* →
*Approve* / *Request changes*. Changes are made with new commits on the same branch.
