# Un sistema antiguo a propósito: lo que se compila aquí funciona también en los más nuevos.
FROM ubuntu:22.04
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    build-essential nasm curl ca-certificates gnupg xz-utils rpm fakeroot binutils && rm -rf /var/lib/apt/lists/*
