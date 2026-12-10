#!/usr/bin/env bash
# Is this machine ready? Run it on every machine BEFORE starting anything, and again AFTER: then it
# also says which parts of the cluster it can reach. It changes nothing.
set -uo pipefail
source "$(dirname "$0")/lib.sh"
load_inventory
bad=0
ok() { echo "  ok    $*"; }
no() { echo "  FAIL  $*"; bad=1; }
# Whether a TCP connection opens: curl tells how long it took, and 0 is never.
open() { local took
         took=$(curl -s -o /dev/null --connect-timeout 2 --max-time 3 -w '%{time_connect}' "http://$1:$2/" 2>/dev/null)
         [[ $took == *[1-9]* ]]; }

echo "This machine: $(uname -sm)"
docker info >/dev/null 2>&1 && ok "Docker $(docker version -f '{{.Server.Version}}'), $(docker info -f '{{.NCPU}} CPUs, {{.MemTotal}} bytes of memory')" || no "Docker is not running, or this user cannot use it"
command -v curl >/dev/null && ok curl || no "there is no curl"
[[ -f $DEPLOY_DIR/../apps/worker/target/worker.jar ]] && ok worker.jar || no "there is no worker.jar (mvn -B -DskipTests package, or copy it)"
echo "  --    clock: $(date -u +%H:%M:%S) UTC; it has to be the same on every machine"
echo "The others (FAIL is normal before they are started):"
for host in $MONGO_HOSTS; do [[ $host == *:* ]] || host=$host:27017; open "${host%%:*}" "${host##*:}" && ok "mongo $host" || no "mongo $host"; done
for member in ${HZ_MEMBERS//,/ }; do open "${member%%:*}" "${member##*:}" && ok "hazelcast $member" || no "hazelcast $member"; done
open "$GATEWAY_HOST" 8500 && ok "consul $GATEWAY_HOST:8500" || no "consul $GATEWAY_HOST:8500"
open "$GATEWAY_HOST" 8080 && ok "nginx $GATEWAY_HOST:8080" || no "nginx $GATEWAY_HOST:8080"
exit $bad
