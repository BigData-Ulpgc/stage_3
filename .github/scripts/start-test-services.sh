#!/usr/bin/env bash
# Starts the stores the adapter tests use (DR-04): MongoDB as a single-node replica set (the
# design uses a replica set; transactions and change streams need one) and one Hazelcast member.
# Versions come from .env, the same as the Stage 2 deployment, so CI and laptops test the same.
#
#   .github/scripts/start-test-services.sh          # start and wait until both are ready
#   .github/scripts/start-test-services.sh stop     # remove the two containers
#
# Then: MONGO_URI=mongodb://localhost:27017/?replicaSet=rs0&directConnection=true
#       HZ_MEMBERS=localhost:5701  HZ_CLUSTER_NAME=search-engine-test
set -euo pipefail

cd "$(dirname "$0")/../.."
MONGO_VERSION=$(grep -E '^MONGO_VERSION=' .env | cut -d= -f2)
HAZELCAST_VERSION=$(grep -E '^HAZELCAST_VERSION=' .env | cut -d= -f2)
MONGO_PORT=${MONGO_PORT:-27017}
HZ_PORT=${HZ_PORT:-5701}

if [[ "${1:-}" == "stop" ]]; then
    docker rm -f ci-mongo ci-hazelcast >/dev/null 2>&1 || true
    exit 0
fi

wait_for() {    # wait_for <what> <command...>: retries for 60 s
    local what=$1; shift
    for _ in $(seq 1 60); do
        if "$@" >/dev/null 2>&1; then echo "$what ready"; return 0; fi
        sleep 1
    done
    echo "$what did not become ready in 60 s" >&2
    docker logs --tail 50 "${what}" >&2 || true
    return 1
}

docker run -d --name ci-mongo -p "${MONGO_PORT}:27017" "mongo:${MONGO_VERSION}" \
    --replSet rs0 --bind_ip_all >/dev/null
docker run -d --name ci-hazelcast -p "${HZ_PORT}:5701" \
    -e HZ_CLUSTERNAME=search-engine-test "hazelcast/hazelcast:${HAZELCAST_VERSION}" >/dev/null

wait_for ci-mongo docker exec ci-mongo mongosh --quiet --eval 'quit(db.runCommand({ping: 1}).ok ? 0 : 1)'
# The member announces the port it listens on INSIDE the container; the tests connect with
# directConnection=true, so they never use that address and any host port works.
docker exec ci-mongo mongosh --quiet --eval \
    "rs.initiate({_id: 'rs0', members: [{_id: 0, host: 'localhost:27017'}]})" >/dev/null
wait_for ci-mongo docker exec ci-mongo mongosh --quiet --eval 'quit(db.hello().isWritablePrimary ? 0 : 1)'
wait_for ci-hazelcast bash -c "docker logs ci-hazelcast 2>&1 | grep -q 'is STARTED'"
