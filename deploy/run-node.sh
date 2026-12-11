#!/usr/bin/env bash
# Starts a worker on this machine, in Docker, with the jar that Maven built.
#
#   deploy/run-node.sh --roles search,index --design A
#   deploy/run-node.sh --stop          orderly: it leaves the pool first
#   deploy/run-node.sh --kill          like a failure: no goodbye (fault tests)
#
#   --host <ip>     how the others reach this machine (default: its address)
#   --node-id <id>  identity in logs and results (default: the host name)
#   --port <n>      7070; another one to run several workers on ONE machine, for tests only
#
# What else a role needs goes in the environment (SEED_BOOKS=@file reads one id per line):
#   SEED_BOOKS=@shared/book_ids.txt deploy/run-node.sh --roles coordinator,ingest,index --design A
#   BOOK_SOURCE=local BOOK_SOURCE_DIR=/folder/of/pg-files deploy/run-node.sh --roles ingest ...
set -euo pipefail
source "$(dirname "$0")/lib.sh"

roles="" design="" host="" node_id="" port=7070 action=start
while (($#)); do
    case $1 in
        --stop) action=stop; shift; continue ;;
        --kill) action=kill; shift; continue ;;
        -h | --help) sed -n '2,15s/^# \{0,1\}//p' "$0"; exit 0 ;;
        --roles | --design | --host | --node-id | --port) (($# > 1)) || die "$1 needs a value" ;;
        *) die "unknown option $1 (see --help)" ;;
    esac
    case $1 in
        --roles) roles=$2 ;;
        --design) design=$(tr '[:lower:]' '[:upper:]' <<<"$2") ;;
        --host) host=$2 ;;
        --node-id) node_id=$2 ;;
        --port) port=$2 ;;
    esac
    shift 2
done
need_docker
name=stage3-worker-$port

if [[ $action != start ]]; then
    docker "$action" "$name" >/dev/null
    docker rm -f "$name" >/dev/null 2>&1 || true
    echo "$name: $action"
    exit 0
fi

load_inventory
[[ -n $roles ]] || die "say the roles: --roles search,index,ingest,coordinator"
[[ $design == A || $design == B ]] || die "say the design: --design A or --design B"
jar=$DEPLOY_DIR/../apps/worker/target/worker.jar
[[ -f $jar ]] || die "there is no worker.jar: run  mvn -B -DskipTests package"
host=${host:-$(this_host)}
node_id=${node_id:-$(hostname -s)}

IFS=, read -ra members <<<"$HZ_MEMBERS"
min_members=$((${#members[@]} / 2 + 1))       # the majority

extra=()
if [[ ${SEED_BOOKS:-} == @* ]]; then
    [[ -f ${SEED_BOOKS#@} ]] || die "there is no file ${SEED_BOOKS#@}"
    SEED_BOOKS=$(sed 's/#.*//' "${SEED_BOOKS#@}" | tr -s '[:space:]' ',' | sed 's/^,//; s/,$//')
fi
[[ -z ${SEED_BOOKS:-} ]] || extra+=(-e SEED_BOOKS="$SEED_BOOKS")
[[ -z ${BOOK_SOURCE:-} ]] || extra+=(-e BOOK_SOURCE="$BOOK_SOURCE")
if [[ -n ${BOOK_SOURCE_DIR:-} ]]; then
    [[ -d $BOOK_SOURCE_DIR ]] || die "there is no folder $BOOK_SOURCE_DIR"
    extra+=(-v "$(cd "$BOOK_SOURCE_DIR" && pwd):/data/books:ro" -e BOOK_SOURCE_DIR=/data/books)
fi

docker rm -f "$name" >/dev/null 2>&1 || true
docker run -d --name "$name" --restart on-failure -p "$port:$port" \
    -v "$(cd "$(dirname "$jar")" && pwd)/worker.jar:/app/worker.jar:ro" -v "stage3-index-$port:/data/index" \
    --env-file "$DEPLOY_DIR/design-$(tr '[:upper:]' '[:lower:]' <<<"$design")/worker.env" \
    -e NODE_ID="$node_id" -e WORKER_ROLES="$roles" -e ADVERTISE_HOST="$host" -e WORKER_HTTP_PORT="$port" \
    -e CONSUL_ADDR="http://$GATEWAY_HOST:8500" -e MONGO_URI="$(mongo_uri)" \
    -e HZ_MEMBERS="$HZ_MEMBERS" -e HZ_MIN_MEMBERS="$min_members" -e HZ_CLUSTER_NAME="${HZ_CLUSTER_NAME:-search-engine}" -e RUN_ID="${RUN_ID:-}" ${extra[@]+"${extra[@]}"} \
    eclipse-temurin:17-jre java -jar /app/worker.jar >/dev/null

for _ in $(seq 60); do
    if curl -fs "http://localhost:$port/health/live" >/dev/null 2>&1; then
        echo "worker $node_id at $host:$port (roles $roles, design $design)"
        echo "ready? curl http://localhost:$port/health/ready    logs: docker logs -f $name"
        exit 0
    fi
    [[ $(docker inspect -f '{{.State.Running}}' "$name") == true ]] || break
    sleep 1
done
docker logs --tail 30 "$name" >&2
die "the worker did not start"
