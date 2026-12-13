# Laboratorio simulado en un solo ordenador

Cuatro máquinas (B1, B2, F1, F2) y la de carga, cada una un contenedor con **su propia IP** y **sus
propios núcleos físicos**. Lo que cada máquina arranca con los scripts del proyecto (MongoDB,
Hazelcast, Consul, nginx, workers) comparte la red y los núcleos de esa máquina, como en un ordenador
de verdad. El código es el del laboratorio, `v0.3-lab` (`c7b42b1`), sin cambios.

| Máquina | IP | Qué lleva (como en el laboratorio) |
|---|---|---|
| b1 | 172.30.0.11 | MongoDB (primario), Hazelcast, worker backend |
| b2 | 172.30.0.12 | MongoDB, Hazelcast, worker backend |
| f1 | 172.30.0.13 | MongoDB, Hazelcast, Consul, nginx, worker de búsqueda |
| f2 | 172.30.0.14 | Hazelcast, nginx secundario, worker de búsqueda |
| carga | 172.30.0.20 | los benchmarks y las pruebas de fallo (no lleva servicios) |

## Qué necesita el ordenador

- Linux con Docker (o Windows con WSL2 y Docker Desktop), `bash`, `git` e internet.
- Al menos 6 núcleos físicos y 16 GB de RAM (mejor 24 GB o más). Con más núcleos, cada máquina recibe más.
- Java y Maven no hacen falta: si no están, se compila en un contenedor.
- En macOS no funciona tal cual (su `bash` es demasiado antiguo).

## Uso

```bash
bash maquinas.sh prepara      # código, jars, inventario, imagen, red y las 5 máquinas (unos minutos)
bash maquinas.sh estado       # IPs, núcleos y lo que corre en cada máquina
```

Después, **una terminal por máquina**, igual que en el laboratorio:

```bash
bash maquinas.sh entra b1     # el prompt dice [B1 172.30.0.11]; ya estás en el repositorio
```

Dentro, los comandos de la guía son los mismos, con estas IPs: `deploy/infra/mongo.sh start`,
`deploy/infra/hazelcast.sh start`, `deploy/run-node.sh ...`, `deploy/check.sh`... En la terminal de
`carga` ya están `$G`, `$C`, `$W` y las funciones `lote`, `sembrar` y `progreso`.

## Fallos

- Matar un proceso: en la terminal de esa máquina, `experiments/faults/inject.sh kill worker --for 60`
  (igual con `hazelcast` o `mongo`, y `pause`).
- Quitar el cable de red a una máquina entera: en el ordenador (fuera de las máquinas),
  `bash maquinas.sh desconecta b2 --for 60 >> ~/stage3-local/runs/marks.txt`.
  (`inject.sh disconnect` no sirve aquí: lo que tiene red es la máquina, no cada contenedor.)
- Apagón de una máquina: `bash maquinas.sh apaga b2`.

## Al terminar

```bash
bash maquinas.sh borra --si   # borra máquinas, contenedores, datos y la red
```

## Para el informe

Todo comparte un procesador, la memoria, el disco y una red virtual sin el límite de 1 Gbit/s del
aula. Los núcleos sí están separados por máquina. Valen la funcionalidad, las pruebas de fallo y la
comparación A frente a B (mismas condiciones); el escalado entre máquinas es solo orientativo.
