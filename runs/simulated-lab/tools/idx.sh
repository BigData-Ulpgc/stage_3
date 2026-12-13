#!/usr/bin/env bash
# idx.sh <diseño> <n indexers> [args extra de run_indexing.py]
d=$1 n=$2; shift 2
cd ~/stage3-sim
bash local/maquinas.sh en carga "python3 benchmarks/indexing/cluster/run_indexing.py --worker \$W --gateway \$G --corpus ~/dr10/corpus.json --design $d --indexers $n --hosts $n --threads 2 $*"
