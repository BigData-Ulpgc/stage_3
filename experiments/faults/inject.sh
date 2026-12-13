#!/usr/bin/env bash
# Fault injector (CF-08, used by the fault tests of CF-09). Run it ON the machine of the fault: it
# acts on the containers that deploy/ started there, and leaves them as they were when it restores.
#
#   experiments/faults/inject.sh <fault> <target> [--for <seconds>]
#   experiments/faults/inject.sh restore <fault> <target>
#
#   fault   kill        the process dies without a goodbye (SIGKILL); restore starts the same container
#           pause       the process freezes: it holds its connections but answers nothing
#           disconnect  the container loses the network; restore connects it again
#   target  worker[:<port>] (7070) | hazelcast | mongo
#
# Each action prints one mark on stdout, "<UTC ISO time> <what>", and nothing else (messages go to
# stderr), so the marks can go straight to the file that run_watch.py --marks follows:
#   ssh lab-pc12 'stage_3/experiments/faults/inject.sh kill worker --for 60' >> runs/marks.txt
# With --for, it restores by itself after that many seconds; without it, call "restore" later.
set -euo pipefail

die() { echo "inject.sh: $*" >&2; exit 1; }
usage() { sed -n '4,18s/^# \{0,1\}//p' "$0" >&2; exit 2; }

container_of() {
    case $1 in
        worker) echo stage3-worker-7070 ;;
        worker:*) echo "stage3-worker-${1#worker:}" ;;
        hazelcast) echo stage3-hazelcast ;;
        mongo) echo stage3-mongo ;;
        *) die "unknown target $1 (worker[:<port>], hazelcast or mongo)" ;;
    esac
}

# Milliseconds with GNU date (the lab); whole seconds where date has no %N.
mark() {
    local at
    at=$(date -u +%Y-%m-%dT%H:%M:%S.%3NZ)
    [[ $at == *N* ]] && at=$(date -u +%Y-%m-%dT%H:%M:%SZ)
    echo "$at $*"
}

network_of() { docker inspect -f '{{range $name, $_ := .NetworkSettings.Networks}}{{$name}} {{end}}' "$1"; }

# The networks a disconnected container had, kept so that restore puts it back in the same ones.
saved_networks() { echo "${TMPDIR:-/tmp}/inject-$1.networks"; }

inject() {    # inject <fault> <container>
    case $1 in
        kill) docker kill "$2" >/dev/null ;;
        pause) docker pause "$2" >/dev/null ;;
        disconnect)
            network_of "$2" >"$(saved_networks "$2")"
            for network in $(cat "$(saved_networks "$2")"); do docker network disconnect "$network" "$2"; done ;;
        *) die "unknown fault $1 (kill, pause or disconnect)" ;;
    esac
}

restore() {    # restore <fault> <container>
    case $1 in
        kill) docker start "$2" >/dev/null ;;
        pause) docker unpause "$2" >/dev/null ;;
        disconnect)
            [[ -f $(saved_networks "$2") ]] || die "no record of the networks of $2: was it disconnected here?"
            for network in $(cat "$(saved_networks "$2")"); do docker network connect "$network" "$2"; done
            rm -f "$(saved_networks "$2")" ;;
        *) die "unknown fault $1 (kill, pause or disconnect)" ;;
    esac
}

(($# >= 2)) || usage
host=$(hostname -s)
if [[ $1 == restore ]]; then
    (($# == 3)) || usage
    container=$(container_of "$3")
    restore "$2" "$container"
    mark "restored $host $3 after $2"
    exit 0
fi

fault=$1 target=$2 seconds=""
shift 2
if (($#)); then
    [[ $1 == --for && $# == 2 && $2 =~ ^[0-9]+$ ]] || usage
    seconds=$2
fi
container=$(container_of "$target")
docker inspect "$container" >/dev/null 2>&1 || die "there is no container $container on $host"

inject "$fault" "$container"
mark "fault $host $target $fault${seconds:+ for ${seconds}s}"
if [[ -n $seconds ]]; then
    sleep "$seconds"
    restore "$fault" "$container"
    mark "restored $host $target after $fault"
fi
