# The simulated laboratory

Five "machines" on one computer. Each is a container with its own address and its own physical cores, and
what it starts with the scripts of `deploy/` shares only that address and those cores. The code is the one
of the laboratory (`v0.3-lab`), unchanged. The scripts are in Spanish: they were written for our own use
when the laboratory session was interrupted.

| Path | What it is |
|---|---|
| `machines/` | `maquinas.sh prepara` creates the machines; `maquinas.sh en <machine> '<command>'` runs a command in one. Its `README.md` (Spanish) has the details |
| `tools/bench.sh` | One configuration of the search benchmark, sampling the CPU meanwhile |
| `tools/fallo.sh` | One fault experiment: load, batch of books, fault, integrity checks, logs and matrix |
| `tools/*.log` | What the search benchmark printed |
| `worker.env.diff` | The settings of the workers that differ from the tag, the same for A and B |
| `cpu-A-*.log` | `docker stats` every few seconds during each search configuration (100 % = one thread) |
| `cpu-medians.csv` | The median of those samples in each measurement window (made by `figures.py --raw`) |

**Limits:** the machines share memory, disk and power, and their network is virtual and much faster than
the one of the laboratory. It is valid for functional behaviour and for recovery from a killed process. It
does not prove deployment across machines, and its scaling figures are only indicative.
