#!/usr/bin/env bash
# Залить сервер на RU (2.152.87.39, служба mc189, порт 25590): исходники → сборка там → перезапуск.
# Мир (/opt/mc189/world) не трогается; при остановке сервер сам сохраняет чанки (SIGINT).
set -e
cd "$(dirname "$0")"
T=$(mktemp -d)
cp -r server Cargo.lock "$T/"
printf '[workspace]\nresolver = "2"\nmembers = ["server"]\n\n[profile.release]\nopt-level = 3\n' > "$T/Cargo.toml"
tar --force-local -C "$T" -czf "$T.tgz" .
scp -q "$T.tgz" honoka-ru:/tmp/mc189src.tgz
rm -rf "$T" "$T.tgz"
ssh honoka-ru 'set -e; cd /opt/mc189/src && rm -rf server && tar xzf /tmp/mc189src.tgz \
  && ~/.cargo/bin/cargo build --release -p mc189-server 2>&1 | tail -1 \
  && systemctl stop mc189 && install -m 755 target/release/mc189-server /opt/mc189/mc189-server \
  && systemctl start mc189 && sleep 1 && systemctl is-active mc189'
