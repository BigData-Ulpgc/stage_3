# Una "máquina" del laboratorio simulado: lo que tenían los Fedora del aula para ejecutar deploy/,
# experiments/ y benchmarks/ (bash, curl, ip, python3, Java 17 y el cliente de Docker).
FROM eclipse-temurin:17-jdk
RUN apt-get update && apt-get install -y --no-install-recommends python3 curl git iproute2 procps less ca-certificates \
    && rm -rf /var/lib/apt/lists/*
ADD https://download.docker.com/linux/static/stable/x86_64/docker-28.3.3.tgz /tmp/docker.tgz
RUN tar xzf /tmp/docker.tgz -C /tmp && mv /tmp/docker/docker /usr/local/bin/docker-real && rm -rf /tmp/docker /tmp/docker.tgz
COPY docker-wrapper.sh /usr/local/bin/docker
COPY maquina.bashrc /etc/maquina.bashrc
RUN chmod 755 /usr/local/bin/docker
