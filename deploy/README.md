# Deploying the cluster

The same steps for both designs; only `--design` changes. At least **3 machines** on the same
network. Owner: Daniel Perdomo (DP-07).

| What | Where | Port |
|---|---|---|
| Consul + nginx (the gateway) | 1 machine | 8500, 8080 |
| MongoDB, replica set `rs0` | 3 machines | 27017 |
| Hazelcast member | 3 machines (CF-02) | 5701 |
| Worker | every machine | 7070 |

They can share machines: 3 are enough for everything. Every machine must reach the others on
those ports.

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
   `apps/worker/target/worker.jar`.
2. **MongoDB:** `deploy/infra/mongo.sh start` on the 3 machines of `MONGO_HOSTS`. Then, once and
   on one of them, `deploy/infra/mongo.sh init`: it ends showing one PRIMARY and two SECONDARY.
3. **Hazelcast:** one member on each machine of `HZ_MEMBERS` (CF-02).
   - Each member has to announce the address the others use (`HZ_NETWORK_PUBLICADDRESS`).
   - Design B runs its lookups inside the members, so they need three of our jars in
     `/opt/hazelcast/bin/user-lib`: `adapter-search-hazelcast.jar`, `core-domain.jar` and
     `core-application.jar`. Without them, use `SEARCH_B_MODE=remote-read`.
4. **Gateway:** `deploy/infra/gateway.sh start` on the machine of `GATEWAY_HOST`.
5. **Workers,** on each machine, with the roles it must have (each role on 2 machines or more):
   ```bash
   deploy/run-node.sh --roles ingest,search --design A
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
| A MongoDB machine of 3 | A new primary in about 10 s; searches go on |
| A Hazelcast member of 3 (design B) | Searches go on, from the backups |
| A Hazelcast member of **2** (design B) | **No service**: `HZ_MIN_MEMBERS` is 2. That is why 3 are needed |
| Consul | nginx keeps the last pool; workers register again when it is back |
| The gateway machine | No service: it is a single point of failure, and the report must say so |

Fault tests: `deploy/run-node.sh --kill` (no goodbye) or `--stop` (orderly). Meanwhile,
`scripts/trace_routing.py --gateway http://<gateway>:8080 --consul http://<gateway>:8500 --out <file>`
records every change of the pool and how long it took.

## If something does not work

- **The worker is not in the pool:** `curl http://<worker>:7070/health/ready` says why. If it is
  ready, Consul cannot reach it: look at `http://<gateway>:8500`, and check `--host` and the firewall.
- **`--host`:** the script guesses the address of the machine. If it has several, say it.
- **macOS:** Docker runs in a virtual machine (Colima: `colima start --cpu 4 --memory 6`).
- **No security:** MongoDB, Hazelcast and Consul have no passwords. Only on the lab network.
