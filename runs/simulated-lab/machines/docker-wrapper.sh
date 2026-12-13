#!/usr/bin/env bash
# El comando "docker" dentro de una máquina simulada. Es el Docker del portátil, pero lo que arranca
# esta máquina vive como si estuviera en ella:
#   - en la red de la máquina (--network container:maq-<m>): su IP y sus puertos, sin -p;
#   - en sus núcleos (--cpuset-cpus);
#   - con sus nombres: el stage3-mongo de b1 es b1-stage3-mongo (contenedores, volúmenes, imágenes).
# Así deploy/, experiments/ y benchmarks/ se usan sin cambiar nada.
set -uo pipefail
real=/usr/local/bin/docker-real
m=${MAQUINA:?falta MAQUINA}

(($#)) || exec "$real"
sub=$1; shift

# La red "stage3" de gateway.sh: aquí todo lo de la máquina ya comparte su red.
if [[ $sub == network && ${1:-} == create && ${2:-} == stage3 ]]; then exit 0; fi

renombra() {
    local a=$1
    case $a in
        stage3-*) a="$m-$a" ;;
        name=stage3-*) a="name=$m-${a#name=}" ;;
    esac
    a=${a//=stage3-consul:/=127.0.0.1:}    # el Consul de esta misma máquina (gateway.sh start)
    printf '%s' "$a"
}

args=()
if [[ $sub == run || $sub == create ]]; then
    args+=(--network "container:maq-$m" --cpuset-cpus "${CPUSET:?falta CPUSET}")
    quitar=0 valor=0 imagen=0
    for a in "$@"; do
        if ((quitar)); then quitar=0; continue; fi
        if ((valor)); then args+=("$(renombra "$a")"); valor=0; continue; fi
        if ((imagen)); then args+=("$(renombra "$a")"); continue; fi      # la orden del contenedor
        case $a in
            -p | --publish | --network | --net | --hostname | -h) quitar=1 ;;
            -p=* | --publish=* | --network=* | --net=* | --hostname=*) ;;
            -d | --detach | --rm | -i | -t | -it | -ti | --init | --read-only | --privileged | -q | --quiet) args+=("$a") ;;
            -*=*) args+=("$(renombra "$a")") ;;
            -*) args+=("$a"); valor=1 ;;                                    # -v x, -e x, --name x...
            *) args+=("$(renombra "$a")"); imagen=1 ;;                     # la imagen
        esac
    done
else
    for a in "$@"; do args+=("$(renombra "$a")"); done
fi
exec "$real" "$sub" "${args[@]}"
