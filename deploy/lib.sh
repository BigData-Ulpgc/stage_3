# Common to the scripts of deploy/; they source it.

DEPLOY_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

die() { echo "error: $*" >&2; exit 1; }

# The inventory: the same file on every machine.
load_inventory() {
    local file=${CLUSTER_ENV:-$DEPLOY_DIR/cluster.env}
    [[ -f $file ]] || die "$file does not exist: copy deploy/cluster.env.example and fill it in"
    # shellcheck disable=SC1090
    source "$file"
    : "${GATEWAY_HOST:?is not in $file}" "${MONGO_HOSTS:?is not in $file}" "${HZ_MEMBERS:?is not in $file}"
}

need_docker() { docker info >/dev/null 2>&1 || die "Docker is not running on this machine"; }

# The address the other machines use to reach this one.
this_host() {
    local ip=""
    case $(uname -s) in
        Darwin) ip=$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || true) ;;
        Linux) ip=$(ip -4 route get 1.1.1.1 2>/dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p' || true) ;;
    esac
    [[ -n $ip ]] || die "cannot tell the address of this machine: say it with --host"
    echo "$ip"
}

# MONGO_READ=secondaryPreferred reads from a secondary (for a worker that only searches).
mongo_uri() {
    local hosts="" host
    for host in $MONGO_HOSTS; do
        [[ $host == *:* ]] || host=$host:27017
        hosts+=${hosts:+,}$host
    done
    echo "mongodb://$hosts/?replicaSet=rs0${MONGO_READ:+&readPreference=$MONGO_READ}"
}
