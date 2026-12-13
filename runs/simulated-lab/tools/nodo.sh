#!/usr/bin/env bash
# nodo.sh <maquina> <diseño> <roles|stop|kill> [env extra...]   arranca/para el worker de una máquina
set -euo pipefail
m=$1 d=$2 roles=$3; shift 3
declare -A ID=([b1]=backend-1 [b2]=backend-2 [f1]=frontend-1 [f2]=frontend-2)
cd ~/stage3-sim
if [[ $roles == stop || $roles == kill ]]; then exec bash local/maquinas.sh en "$m" "deploy/run-node.sh --$roles"; fi
env=""
for kv in "$@"; do env+="$kv "; done
[[ $roles == *ingest* ]] && env+="SEED_BOOKS=@shared/book_ids.txt "
exec bash local/maquinas.sh en "$m" "$env deploy/run-node.sh --roles $roles --design $d --node-id ${ID[$m]}"
