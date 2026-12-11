# Deploying the cluster

The same steps for both designs; only `--design` changes. Owner: Daniel Perdomo (DP-07).

Our lab is **4 machines**, 2 of backend and 2 of frontend:

| | Backend 1 | Backend 2 | Frontend 1 | Frontend 2 | Port |
|---|---|---|---|---|---|
| Worker, roles | `ingest,index` | `ingest,index` | `search` | `search` | 7070 |
| MongoDB (`rs0`) | yes | yes | yes | | 27017 |
| Hazelcast member | yes | yes | yes | yes | 5701 |
| Consul | | | yes | | 8500 |
| nginx | | | main | second | 8080 |

Every service runs twice, on different machines. MongoDB and Hazelcast also use the frontends:
with only two members, losing one machine would leave no majority and no service. The roles are only configuration, so
any worker can take any of them. Every machine must reach the others on those ports.

## Requirements

Docker, Bash and `curl` on each machine. To build: Java 17 and Maven (on one; the jar can be
copied). For the traces: Python 3.

## Steps

1. **On one machine,** build the jar, and write the inventory:
   ```bash
   mvn -B -DskipTests package
   cp deploy/cluster.env.example deploy/cluster.env      # and edit it: the addresses
   ```
   Every machine needs the repository with the same `deploy/cluster.env` and
   `apps/worker/target/worker.jar`. `deploy/check.sh` says if a machine is ready.
2. **MongoDB:** `deploy/infra/mongo.sh start` on the 3 machines of `MONGO_HOSTS`. Then, once and
   on one of them, `deploy/infra/mongo.sh init`: it ends showing one PRIMARY and two SECONDARY.
3. **Hazelcast:** `deploy/infra/hazelcast.sh start` on each machine of `HZ_MEMBERS`; then
   `deploy/infra/hazelcast.sh status` lists them all. It needs four of our jars, which step 1
   builds (copy their `target` folders too): design B runs its lookups and the merge of its
   posting lists inside the members.
4. **Gateway:** `deploy/infra/gateway.sh start` on the machine of `GATEWAY_HOST`, and
   `deploy/infra/gateway.sh second` on the other frontend.
5. **Workers,** on each machine, with the roles it must have (each role on 2 machines or more):
   ```bash
   deploy/run-node.sh --roles ingest,index --design A --node-id backend-1      # on a backend
   deploy/run-node.sh --roles search       --design A --node-id frontend-1     # on a frontend
   ```
6. **Check:**
   ```bash
   deploy/infra/gateway.sh status                             # the workers in the pool
   curl -i 'http://<gateway>:8080/api/search?q=whale'         # X-Served-By says which one answered
   curl http://<worker>:7070/health/ready                     # 503 says why it is not ready
   ```

To change design: `deploy/run-node.sh --stop` on every machine and step 5 with the other one.

| | Design A | Design B |
|---|---|---|
| Settings of the workers | `deploy/design-a/worker.env` | `deploy/design-b/worker.env` |
| The index is in | each search worker | the Hazelcast members |

Before the indexing exists, `DemoIndex` (in the tests of `apps/worker`) publishes a made-up index.

## Failures: what to expect

| What fails | What happens |
|---|---|
| A worker | The gateway tries another one at once; out of the pool in about 2 s. It comes back by itself when it is ready |
| Two MongoDB machines of 3 | No primary: nothing new is ingested or indexed. Searches go on with the version already loaded; `/health/ready` says `mongodb: unavailable`. A worker started meanwhile has nothing to serve |
| A MongoDB machine of 3 | A new primary in about 10 s; searches go on |
| A Hazelcast member of 4 (design B) | Searches go on, from the backups |
| Two Hazelcast members of 4 (design B) | **No service**: a worker needs the majority of `HZ_MEMBERS`, 3 of 4 (ADR 0002). Entries whose owner and only backup both went are lost. To recover: start the members; if data was lost, index again and restart every search worker (`deploy/run-node.sh --stop` and start it) |
| Consul | nginx keeps the last pool; workers register again when it is back |
| The main nginx | The second one answers, at its own address: clients have to change address, and the report must say so |

Fault tests: `deploy/run-node.sh --kill` (no goodbye) or `--stop` (orderly). Meanwhile,
`scripts/trace_routing.py --gateway http://<gateway>:8080 --consul http://<gateway>:8500 --out <file>`
records every change of the pool and how long it took.

## If something does not work

- **The worker is not in the pool:** `curl http://<worker>:7070/health/ready` says why. If it is
  ready, Consul cannot reach it: look at `http://<gateway>:8500`, and check `--host` and the firewall.
- **`--host`:** the script guesses the address of the machine. If it has several, say it.
- **macOS:** Docker runs in a virtual machine (Colima: `colima start --cpu 4 --memory 6`).
- **No security:** MongoDB, Hazelcast and Consul have no passwords. Only on the lab network.
