#!/usr/bin/env bash
# One member of the MongoDB replica set rs0 (port 27017).
#
#   deploy/infra/mongo.sh start     on EACH machine of MONGO_HOSTS
#   deploy/infra/mongo.sh init      ONCE, on any of them, when all are started
#   deploy/infra/mongo.sh status | stop
#   deploy/infra/mongo.sh wipe      stop and DELETE the data of this member
#
# The first machine of MONGO_HOSTS is the primary whenever it is up, so that experiments can be
# repeated. Without authentication: only for the lab network.
set -euo pipefail
source "$(dirname "$0")/../lib.sh"
need_docker

PORT=${MONGO_PORT:-27017}
shell() { docker exec stage3-mongo mongosh --quiet --port 27017 --eval "$1"; }
remove() { docker stop -t 20 stage3-mongo >/dev/null 2>&1 || true; docker rm -f stage3-mongo >/dev/null 2>&1 || true; }

case ${1:-} in
    start)
        remove
        docker run -d --name stage3-mongo --restart unless-stopped -p "$PORT:27017" -v stage3-mongo:/data/db \
            mongo:8.2.12 --replSet rs0 --bind_ip_all --wiredTigerCacheSizeGB "${MONGO_CACHE_GB:-0.5}" >/dev/null
        for _ in $(seq 60); do
            shell 'db.runCommand({ping: 1}).ok' >/dev/null 2>&1 && { echo "mongod started"; exit 0; }
            sleep 1
        done
        docker logs --tail 20 stage3-mongo >&2
        die "mongod did not start in 60 s" ;;
    init)
        load_inventory
        members="" i=0
        for host in $MONGO_HOSTS; do
            [[ $host == *:* ]] || host=$host:27017
            members+=${members:+, }"{_id: $i, host: '$host', priority: $((i == 0 ? 2 : 1))}"
            i=$((i + 1))
        done
        shell "try { rs.status(); print('already initialized') }
               catch (e) { if (e.codeName !== 'NotYetInitialized') throw e;
                           rs.initiate({_id: 'rs0', members: [$members]}); print('initialized') }"
        for _ in $(seq 60); do
            [[ $(shell 'db.hello().primary ? 1 : 0' 2>/dev/null) == 1 ]] && { "$0" status; exit 0; }
            sleep 1
        done
        die "there is no primary after 60 s: can the machines reach each other on port 27017?" ;;
    status) shell "rs.status().members.forEach(m => print(m.name + '  ' + m.stateStr))" ;;
    stop) remove ;;
    wipe) remove; docker volume rm stage3-mongo >/dev/null 2>&1 || true ;;
    *) die "usage: $0 start|init|status|stop|wipe" ;;
esac
