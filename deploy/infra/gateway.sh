#!/usr/bin/env bash
# The gateway: Consul (port 8500) and nginx (port 8080).
#
#   deploy/infra/gateway.sh start       on GATEWAY_HOST
#   deploy/infra/gateway.sh second      on another machine: one more nginx, with the same Consul
#   deploy/infra/gateway.sh stop | status
set -euo pipefail
source "$(dirname "$0")/../lib.sh"
need_docker

remove() { docker rm -f stage3-gateway stage3-consul >/dev/null 2>&1 || true; }

case ${1:-} in
    start | second)
        load_inventory
        remove
        consul=$GATEWAY_HOST:8500
        [[ $1 == start ]] && consul=stage3-consul:8500
        docker network create stage3 >/dev/null 2>&1 || true
        docker build -q -t stage3-gateway "$DEPLOY_DIR/infra/gateway" >/dev/null
        [[ $1 == second ]] || docker run -d --name stage3-consul --restart unless-stopped --network stage3 -p 8500:8500 \
            hashicorp/consul:1.20 agent -server -bootstrap-expect=1 -ui -client=0.0.0.0 -node=gateway >/dev/null
        docker run -d --name stage3-gateway --restart unless-stopped --network stage3 -p 8080:8080 \
            -e CONSUL_HTTP_ADDR="$consul" stage3-gateway >/dev/null
        for _ in $(seq 30); do
            if curl -fs http://localhost:8080/gateway/pool >/dev/null; then
                echo "nginx on port 8080 of this machine; Consul: http://$GATEWAY_HOST:8500"
                exit 0
            fi
            sleep 1
        done
        docker logs --tail 20 stage3-gateway >&2
        die "the gateway did not start in 30 s" ;;
    stop) remove ;;
    status)
        docker ps --filter name=stage3-consul --filter name=stage3-gateway --format '{{.Names}}  {{.Status}}'
        echo "pool: $(curl -fs http://localhost:8080/gateway/pool || echo 'nginx does not answer')" ;;
    *) die "usage: $0 start|second|stop|status" ;;
esac
