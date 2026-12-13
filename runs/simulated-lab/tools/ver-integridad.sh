#!/usr/bin/env bash
# Muestra la integridad del run en curso (la última línea de su integrity.jsonl), cada 2 s.
while :; do
  f=~/stage3-local/runs/$(cat ~/sim-tools/ultimo-run)/integrity.jsonl
  clear; echo "run $(cat ~/sim-tools/ultimo-run)"; echo
  [[ -f $f ]] && grep -v summary "$f" | tail -8 | python3 -c "
import json,sys
for l in sys.stdin:
    d=json.loads(l); b=d.get(\"books\") or {}
    busy={k:v for k,v in b.items() if v and k!=\"PUBLISHED\"}
    print(d[\"at\"][11:19], d[\"label\"].ljust(7), (d.get(\"verdict\") or \"?\").ljust(9), \"published\", b.get(\"PUBLISHED\"), \"v%s\" % d.get(\"current_version\"), busy or \"\")"
  sleep 2
done
