#!/usr/bin/env bash
# bench.sh <nombre> <diseño> <instancias>: run_search.py en carga + muestreo de CPU cada 5 s
n=$1 d=$2 i=$3
cd ~/stage3-sim
( while :; do echo "$(date -u +%H:%M:%S) $(docker stats --no-stream --format "{{.Name}}={{.CPUPerc}}" $(docker ps --format "{{.Names}}" | grep -E "maq-carga|worker|gateway") | tr "\n" " ")"; sleep 3; done ) > ~/sim-tools/cpu-$n.log 2>&1 &
CPID=$!
bash local/maquinas.sh en carga "python3 benchmarks/search/cluster/run_search.py --url \$G --design $d --instances $i --hosts $i --clients 1,8,32,64 --warmup 10 --window 20 --books 200 --expected runs/expected.tsv --note \"laboratorio simulado en un ordenador (WSL2, 2 nucleos fisicos por maquina); generador en la maquina carga (4 nucleos fisicos)\"" 2>&1 | tee ~/sim-tools/search-$n.log
kill $CPID
