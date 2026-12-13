#!/usr/bin/env bash
# El laboratorio simulado en un solo ordenador: 4 máquinas y la de carga, cada una un contenedor con
# su propia IP en la red lab-stage3 y su propio núcleo físico. Lo que cada máquina arranca con los
# scripts del proyecto (MongoDB, Hazelcast, pasarela, workers) vive en la red y en los núcleos de esa
# máquina, como en un ordenador de verdad.
#
#   bash maquinas.sh prepara           código (v0.3-lab), jars, inventario, imagen, red y las 5 máquinas
#   bash maquinas.sh entra <m>         una terminal "en" la máquina: b1, b2, f1, f2 o carga
#   bash maquinas.sh en <m> '<orden>'  ejecuta una orden en la máquina, en el repositorio, y vuelve
#   bash maquinas.sh estado            máquinas, IPs, núcleos y lo que corre en cada una
#   bash maquinas.sh desconecta <m> [--for <s>]   quita el cable de red a la máquina (y lo vuelve a poner)
#   bash maquinas.sh conecta <m>       vuelve a poner el cable
#   bash maquinas.sh apaga <m>         mata todo lo que corre en la máquina, sin avisar (apagón)
#   bash maquinas.sh borra --si        borra el laboratorio simulado entero (contenedores, datos, red)
#
# desconecta y apaga escriben una marca "<hora UTC> <qué>" en stdout, como experiments/faults/inject.sh,
# para el fichero de marcas de run_watch.py.
set -euo pipefail

AQUI=$(cd "$(dirname "$0")" && pwd)
REPO=${REPO:-$HOME/stage3-local}
ORIGEN=${ORIGEN:-https://github.com/BigData-Ulpgc/stage_3.git}
ETIQUETA=v0.3-lab
RED=lab-stage3
SUBRED=172.30.0.0/24
IMAGEN=stage3-maquina

MAQUINAS=(b1 b2 f1 f2 carga)
declare -A IP=([b1]=172.30.0.11 [b2]=172.30.0.12 [f1]=172.30.0.13 [f2]=172.30.0.14 [carga]=172.30.0.20)

# Núcleos: cada máquina recibe núcleos FÍSICOS enteros (con sus hilos), los mismos para las 4, y la
# carga se queda con el resto. Con 6 núcleos: 1 por máquina y 2 para la carga; con 12: 2 y 4; con 16: 3 y 4.
# NUCLEOS_POR_MAQUINA=<n> lo fija a mano.
declare -A CPUS
reparte_nucleos() {
    local -a nucleos=() hilos_de=()
    local cpu core n por i m
    declare -A hilos
    while IFS=, read -r cpu core; do
        [[ $cpu == \#* || -z $cpu ]] && continue
        [[ -n ${hilos[$core]:-} ]] || nucleos+=("$core")
        hilos[$core]+="${hilos[$core]:+,}$cpu"
    done < <(lscpu -p=CPU,CORE 2>/dev/null || seq 0 $(($(nproc) - 1)) | awk '{print $1","$1}')
    n=${#nucleos[@]}
    por=${NUCLEOS_POR_MAQUINA:-$(( n >= 10 ? (n - 4) / 4 : 1 ))}
    (( 4 * por < n )) || die "$n núcleos físicos: no llegan para 4 máquinas de $por núcleo(s) y la carga"
    i=0
    for m in b1 b2 f1 f2 carga; do
        CPUS[$m]=""
        local hasta=$(( i + por ))
        [[ $m == carga ]] && hasta=$n
        while (( i < hasta )); do CPUS[$m]+="${CPUS[$m]:+,}${hilos[${nucleos[$i]}]}"; i=$((i + 1)); done
    done
}
reparte_nucleos

die() { echo "maquinas.sh: $*" >&2; exit 1; }
marca() { echo "$(date -u +%Y-%m-%dT%H:%M:%S.%3NZ) $*"; }
es_maquina() { [[ -n ${IP[${1:-}]:-} ]] || die "máquina desconocida '${1:-}': b1, b2, f1, f2 o carga"; }

prepara() {
    echo "== código en $REPO ($ETIQUETA)"
    [[ -d $REPO/.git ]] || git clone -q "$ORIGEN" "$REPO"
    git -C "$REPO" fetch -q --tags origin 2>/dev/null || true
    git -C "$REPO" -c advice.detachedHead=false switch -q --detach "$ETIQUETA"
    echo "   $(git -C "$REPO" rev-parse --short HEAD)"
    if [[ ! -f $REPO/apps/worker/target/worker.jar ]]; then
        echo "== compilando (unos minutos)"
        if command -v mvn >/dev/null && java -version 2>&1 | grep -q -E 'version "(1[7-9]|2[0-9])'; then
            (cd "$REPO" && mvn -B -q -DskipTests package)
        else    # sin Java o Maven en este ordenador: se compila en un contenedor
            docker run --rm --user "$(id -u):$(id -g)" -v "$REPO:$REPO" -w "$REPO" -e HOME=/tmp \
                -v "$HOME/.m2:/tmp/.m2" maven:3.9-eclipse-temurin-17 mvn -B -q -DskipTests package
        fi
    fi
    echo "== inventario deploy/cluster.env"
    cat > "$REPO/deploy/cluster.env" <<EOF
# Laboratorio simulado (lab/local/maquinas.sh): b1 ${IP[b1]}, b2 ${IP[b2]}, f1 ${IP[f1]}, f2 ${IP[f2]}
GATEWAY_HOST=${IP[f1]}
MONGO_HOSTS="${IP[b1]} ${IP[b2]} ${IP[f1]}"
HZ_MEMBERS=${IP[b1]}:5701,${IP[b2]}:5701,${IP[f1]}:5701,${IP[f2]}:5701
HZ_CLUSTER_NAME=search-engine
EOF
    cat > "$HOME/lab-local.env" <<'EOF'
# Variables y funciones de la máquina de carga (como ~/lab.env en el laboratorio).
export G=http://172.30.0.13:8080 C=http://172.30.0.13:8500 W=http://172.30.0.11:7070
lote()    { python3 -c "import json,sys; c=json.load(open('$HOME/dr10/corpus.json')); a,b=c['batches'][int(sys.argv[1])-1]; print(','.join(map(str,range(a,b+1))))" "$1"; }
sembrar() { curl -s -X POST "$W/ops/jobs" -H 'Content-Type: application/json' -d "{\"book_ids\":[$(lote "$1")]}"; echo; }
progreso(){ a=$(lote "$1"); curl -s "$W/ops/jobs?books=${a%%,*}-${a##*,}"; echo; }
# Un ajuste de los workers (deploy/design-*/worker.env). El repositorio es el mismo para las 5
# máquinas: basta con hacerlo una vez, y vale cuando se reinicia cada worker.
ajusta()  { local d f; for d in a b; do f=$REPO/deploy/design-$d/worker.env; sed -i "/^$1=/d" "$f"; echo "$1=$2" >> "$f"; done; }
EOF
    echo "== imagen $IMAGEN"
    docker build -q -t "$IMAGEN" "$AQUI" >/dev/null
    echo "== red $RED ($SUBRED)"
    docker network inspect "$RED" >/dev/null 2>&1 || docker network create --subnet "$SUBRED" "$RED" >/dev/null
    echo "== máquinas"
    local m
    for m in "${MAQUINAS[@]}"; do
        if docker container inspect "maq-$m" >/dev/null 2>&1; then
            docker start "maq-$m" >/dev/null
        else
            docker run -d --name "maq-$m" --hostname "$m" --network "$RED" --ip "${IP[$m]}" \
                --cpuset-cpus "${CPUS[$m]}" --restart unless-stopped \
                --user "$(id -u):$(id -g)" --group-add "$(stat -c %g /var/run/docker.sock)" \
                -v /var/run/docker.sock:/var/run/docker.sock -v "$HOME:$HOME" \
                -e HOME="$HOME" -e MAQUINA="$m" -e CPUSET="${CPUS[$m]}" -e MI_IP="${IP[$m]}" -e REPO="$REPO" \
                "$IMAGEN" sleep infinity >/dev/null
        fi
        echo "   $m  ${IP[$m]}  núcleos ${CPUS[$m]}"
    done
    echo "listo: en cada terminal, bash $0 entra <b1|b2|f1|f2|carga>"
}

case ${1:-} in
    prepara) prepara ;;
    entra)
        es_maquina "${2:-}"
        exec docker exec -it "maq-$2" bash --rcfile /etc/maquina.bashrc -i ;;
    en)
        es_maquina "${2:-}"; m=$2; shift 2
        (($#)) || die "en <m> '<orden>'"
        exec docker exec -i -w "$REPO" "maq-$m" bash -c \
            '[[ -f $HOME/lab-local.env ]] && source "$HOME/lab-local.env"; eval "$1"' _ "$*" ;;
    estado)
        for m in "${MAQUINAS[@]}"; do
            estado=$(docker inspect -f '{{.State.Status}}' "maq-$m" 2>/dev/null || echo "no existe")
            red=$(docker inspect -f "{{with index .NetworkSettings.Networks \"$RED\"}}con red{{else}}SIN RED{{end}}" "maq-$m" 2>/dev/null || true)
            echo "$m  ${IP[$m]}  núcleos ${CPUS[$m]}  $estado, $red"
            docker ps --filter "name=^$m-stage3-" --format '    {{.Names}}  {{.Status}}'
        done ;;
    desconecta)
        es_maquina "${2:-}"
        docker network disconnect "$RED" "maq-$2"
        marca "disconnect machine $2"
        if [[ ${3:-} == --for ]]; then
            sleep "${4:?--for necesita segundos}"
            docker network connect --ip "${IP[$2]}" "$RED" "maq-$2"
            marca "restore disconnect machine $2"
        fi ;;
    conecta)
        es_maquina "${2:-}"
        docker network connect --ip "${IP[$2]}" "$RED" "maq-$2"
        marca "restore disconnect machine $2" ;;
    apaga)
        es_maquina "${2:-}"
        ids=$(docker ps -q --filter "name=^$2-stage3-")
        [[ -n $ids ]] && docker kill $ids >/dev/null
        marca "power off machine $2" ;;
    borra)
        [[ ${2:-} == --si ]] || die "borra TODO el laboratorio simulado (datos incluidos): bash $0 borra --si"
        for m in "${MAQUINAS[@]}"; do
            ids=$(docker ps -aq --filter "name=^$m-stage3-")
            [[ -n $ids ]] && docker rm -f $ids >/dev/null
            vols=$(docker volume ls -q --filter "name=^$m-stage3-")
            [[ -n $vols ]] && docker volume rm $vols >/dev/null
            docker rm -f "maq-$m" >/dev/null 2>&1 || true
        done
        docker network rm "$RED" >/dev/null 2>&1 || true
        echo "borrado" ;;
    *) sed -n '2,16s/^# \{0,1\}//p' "$0"; exit 2 ;;
esac
