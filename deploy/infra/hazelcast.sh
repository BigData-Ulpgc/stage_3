#!/usr/bin/env bash
# One Hazelcast member (port 5701), as a process apart from the worker, with the classes design B
# runs inside the members. Minimal, so that design B can be tried: CF-02 owns the configuration.
#
#   deploy/infra/hazelcast.sh start [--host <ip>]     on EACH machine of HZ_MEMBERS
#   deploy/infra/hazelcast.sh status | stop | kill
set -euo pipefail
source "$(dirname "$0")/../lib.sh"
need_docker
name=stage3-hazelcast

case ${1:-} in
    start)
        load_inventory
        host=""
        [[ ${2:-} == --host ]] && host=${3:?--host needs a value}
        host=${host:-$(this_host)}
        address=""
        for member in ${HZ_MEMBERS//,/ }; do
            [[ -z $address && ${member%%:*} == "$host" ]] && address=$member
        done
        [[ -n $address ]] || die "$host is not in HZ_MEMBERS ($HZ_MEMBERS); say the address with --host"
        port=${address##*:}
        root=$DEPLOY_DIR/..
        mounts=()
        # search-hazelcast: the query tasks (TermLookup); index-hazelcast: the merge of posting
        # lists (AddPostings, DR-09); core: the classes they carry (BookMetadata...).
        for jar in adapters/search-hazelcast/target/adapter-search-hazelcast.jar \
                   adapters/index-hazelcast/target/adapter-index-hazelcast.jar \
                   core/domain/target/core-domain.jar core/application/target/core-application.jar; do
            [[ -f $root/$jar ]] || die "there is no $jar: run  mvn -B -DskipTests package"
            mounts+=(-v "$(cd "$root" && pwd)/$jar:/opt/hazelcast/bin/user-lib/$(basename "$jar"):ro")
        done
        docker rm -f "$name" >/dev/null 2>&1 || true
        docker run -d --name "$name" -p "$port:$port" "${mounts[@]}" \
            -e HZ_CLUSTERNAME="${HZ_CLUSTER_NAME:-search-engine}" -e HZ_NETWORK_PORT_PORT="$port" \
            -e HZ_NETWORK_PORT_AUTOINCREMENT=false -e HZ_NETWORK_PUBLICADDRESS="$address" \
            -e HZ_NETWORK_JOIN_MULTICAST_ENABLED=false -e HZ_NETWORK_JOIN_AUTODETECTION_ENABLED=false \
            -e HZ_NETWORK_JOIN_TCPIP_ENABLED=true -e HZ_NETWORK_JOIN_TCPIP_MEMBERS="$HZ_MEMBERS" \
            -e JAVA_OPTS="${HZ_JAVA_OPTS:--Xms256m -Xmx768m}" hazelcast/hazelcast:5.7.0 >/dev/null
        echo "hazelcast member at $address; 'status' shows the members it sees" ;;
    status)
        docker ps --filter name="$name" --format '{{.Names}}  {{.Status}}'
        docker logs "$name" 2>&1 | awk '/Members \{size/ {list = ""; on = 1} on {list = list $0 "\n"} on && /^\]/ {on = 0} END {printf "%s", list}' ;;
    stop) docker stop "$name" >/dev/null; docker rm -f "$name" >/dev/null ;;
    kill) docker rm -f "$name" >/dev/null ;;
    *) die "usage: $0 start [--host <ip>] | status | stop | kill" ;;
esac
