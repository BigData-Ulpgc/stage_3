#!/usr/bin/env bash
# fallo.sh <diseño> <experimento> <repetición> <dónde: b1|b2|f1|f2|host|none> "<orden del fallo>" "<nota>" [W] [segundos]
#   dónde=host: la orden se ejecuta en el ordenador (maquinas.sh desconecta ...); none: sin fallo
set -uo pipefail
D=$1 EXP=$2 REP=$3 DONDE=$4 ORDEN=$5 NOTA=$6 WURL=${7:-http://172.30.0.11:7070} SECS=${8:-210}
cd ~/stage3-sim
REPO=~/stage3-local; M="bash local/maquinas.sh en"
declare -A ID=([b1]=backend-1 [b2]=backend-2 [f1]=frontend-1 [f2]=frontend-2)
NOTE_ALL="$NOTA | laboratorio simulado en un ordenador (WSL2); LEASE_SECONDS=30; -Xmx2g; lote de 1000 libros sembrado a los 27 s; fallo a los 30 s"
rm -f $REPO/runs/marks.txt; touch $REPO/runs/marks.txt
LOTE=$(cat ~/sim-tools/next-lote); echo $((LOTE+1)) > ~/sim-tools/next-lote
t0=$(date +%s)
$M carga "python3 benchmarks/search/cluster/run_watch.py --url \$G --consul \$C --design $D --experiment $EXP --repetition $REP --expected runs/expected.tsv --marks runs/marks.txt --seconds $SECS --note \"$NOTE_ALL\"" </dev/null > ~/sim-tools/watch.out 2>&1 &
WPID=$!
for i in $(seq 20); do R=$(ls -td $REPO/runs/*_${D}_${EXP}_r${REP} 2>/dev/null | head -1); [[ -n $R && $(stat -c %Y "$R") -ge $((t0-2)) ]] && break; R=""; sleep 0.5; done
[[ -n $R ]] || { echo "no encuentro la carpeta del run"; cat ~/sim-tools/watch.out; exit 1; }
RID=$(basename $R); RR=runs/$RID
echo "RUN $RID  (lote $LOTE)"; echo "$RID" > ~/sim-tools/ultimo-run
$M carga "python3 experiments/faults/integrity.py --url $WURL --out $RR/integrity.jsonl --label before --once" | tail -1
$M carga "exec python3 experiments/faults/integrity.py --url $WURL --out $RR/integrity.jsonl --label during --every 5 --sample 0" >/dev/null 2>&1 &
IPID=$!
sleep $(( t0 + 27 - $(date +%s) ))
$M carga "W=$WURL; sembrar $LOTE" | head -c 200; echo
sleep $(( t0 + 30 - $(date +%s) ))
case $DONDE in
  none) echo "(sin fallo)";;
  host) echo "FALLO (ordenador): $ORDEN"; ( eval "$ORDEN" >> $REPO/runs/marks.txt ) & ;;
  *) echo "FALLO en $DONDE: $ORDEN"; $M $DONDE "$ORDEN >> runs/marks.txt" & ;;
esac
sleep 3; [[ $DONDE == none || $DONDE == host ]] || docker ps -a --filter "name=^$DONDE-stage3-" --format "  3 s después: {{.Names}} {{.Status}}"
wait $WPID; echo "fin de la carga"; tail -25 ~/sim-tools/watch.out
for i in $(seq 36); do v=$($M carga "curl -s \"$WURL/ops/integrity?sample=0\""); grep -q "\"verdict\":\"OK\"" <<<"$v" && break; sleep 5; done
pkill -f "integrity.py --url $WURL --out $RR" ; kill $IPID 2>/dev/null
$M carga "python3 experiments/faults/integrity.py --url $WURL --out $RR/integrity.jsonl --label after --once" | tail -2
mkdir -p $R/logs; for m in b1 b2 f1 f2; do docker logs $m-stage3-worker-7070 > $R/logs/${ID[$m]}.log 2>&1; done
cp $REPO/runs/marks.txt $R/marks.txt
$M carga "python3 evidence/build-matrix.py $RR/logs --run-id $RID > $RR/node-task-matrix.md"; cat $R/node-task-matrix.md | head -20
echo "== integridad"; grep -h summary $R/integrity.jsonl | tail -1 | cut -c1-400
echo "FIN $RID"
