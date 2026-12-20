#!/usr/bin/env bash
# Выкладка на RU (запускает tools/deploy.sh по ssh): сборка коммита из git → сервер MC189 в панели Pterodactyl.
#   deploy-remote.sh <коммит> all      — ядро + модули, перезапуск сервера
#   deploy-remote.sh <коммит> modules  — только модули, без перезапуска (module reload в консоли)
#   третий аргумент — цель: space (по умолчанию, космос, id 13) или sao («SAO: Bullet Ascension», docs/SAO-MODE.md §9)
# Мир не трогается. Две выкладки сразу (ПК и Mac) не мешают друг другу — общая блокировка.
set -euo pipefail
REV=${1:?коммит}; MODE=${2:-all}; TARGET=${3:-space}
# цели: экземпляр в панели и его порт (бинарник и сборка — общие)
case "$TARGET" in
  space) UUID=f1d52094-1b8b-4da0-8d1d-121ee3572eac; PORT=25590 ;;   # сервер MC189 в панели (id 13), космос
  sao)   UUID=173411ac-e251-448b-903e-8b4b843a9b98; PORT=25591 ;;                 # «SAO: Bullet Ascension» (id 14)
  cham)  UUID=a078c817-62e2-4618-af8a-126fcdfc812a; PORT=25592 ;;                 # мини-режим «Хамелеон» (id 17, docs/CHAMELEON-MODE.md)
  proxy) UUID=-; PORT=25591 ;;                                                    # mc189-proxy на хосте RU (docs/BRIDGE.md)
  *) echo "!! неизвестная цель $TARGET (можно: space, sao, cham, proxy)"; exit 1 ;;
esac
SRC=/opt/mc189/build                                  # рабочая копия для сборки
REPO=/srv/git/mc189.git
if [ "$TARGET" = proxy ]; then
  # прокси (как Velocity): сборка, установка в /opt/mc189-proxy, перезапуск службы mc189-proxy (systemd)
  exec 9>/tmp/mc189-deploy.lock
  flock -w 600 9 || { echo "другая выкладка идёт больше 10 минут"; exit 1; }
  [ -d "$SRC/.git" ] || git clone -q "$REPO" "$SRC"
  git -C "$SRC" fetch -q origin '+refs/heads/*:refs/remotes/origin/*'
  git -C "$SRC" checkout -q -f "$REV"
  echo "== сборка прокси $(git -C "$SRC" log -1 --format='%h %s' "$REV")"
  cd "$SRC" && ~/.cargo/bin/cargo build --release -q -p mc189-proxy
  mkdir -p /opt/mc189-proxy
  [ -f /opt/mc189-proxy/proxy.json ] || { echo "!! нет /opt/mc189-proxy/proxy.json (docs/BRIDGE.md)"; exit 1; }
  install -m 755 target/release/mc189-proxy /opt/mc189-proxy/mc189-proxy.new && mv -f /opt/mc189-proxy/mc189-proxy.new /opt/mc189-proxy/mc189-proxy
  # секрет базы аккаунтов (docs/ACCOUNTS.md): тот же — в accounts_remote.json серверов режимов
  [ -s /opt/mc189-proxy/accounts_secret ] || (umask 077; head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' > /opt/mc189-proxy/accounts_secret)
  # режимы в лаунчере (docs/LAUNCHER-MODES.md): первый раз — образец, дальше правят на месте
  [ -s /opt/mc189-proxy/launcher-modes.json ] || install -m 644 tools/launcher-modes.json /opt/mc189-proxy/launcher-modes.json
  install -m 644 tools/mc189-proxy.service /etc/systemd/system/mc189-proxy.service
  # адреса из настроек: заняты чужим процессом — не запускать (прокси бы падал и перезапускался по кругу)
  PORTS=$(grep -o '"addr"[^,}]*' /opt/mc189-proxy/proxy.json | grep -o '[0-9]*"' | tr -d '"')
  for p in $PORTS; do
    if ss -ltnpH "sport = :$p" | grep -v mc189-proxy | grep -q .; then echo "!! порт $p занят не прокси: $(ss -ltnpH "sport = :$p" | head -1)"; exit 1; fi
  done
  systemctl daemon-reload && systemctl enable -q mc189-proxy && systemctl restart mc189-proxy
  sleep 3
  systemctl is-active -q mc189-proxy || { echo "!! прокси не работает — journalctl -u mc189-proxy"; exit 1; }
  for p in $PORTS; do
    ss -ltnpH "sport = :$p" | grep -q mc189-proxy || { echo "!! прокси не слушает $p — journalctl -u mc189-proxy"; exit 1; }
  done
  echo "== прокси слушает: $(echo $PORTS)"; exit 0
fi
[ -n "$UUID" ] && [ -n "$PORT" ] || { echo "!! у цели $TARGET не задан uuid/порт сервера в tools/deploy-remote.sh"; exit 1; }
VOL=/var/lib/pterodactyl/volumes/$UUID
[ -d "$VOL" ] || { echo "!! нет тома $VOL (цель $TARGET)"; exit 1; }
# слот уже на 26.4.1 (tools/deploy26.sh switch): ядро 1.8.9 сюда не класть — затёрло бы обёртку server26.
# Модули (mode modules) — те же .so, их server26 грузит как есть, выкладка модулей работает.
if [ -f "$VOL/mc189-server.189" ] && [ "$MODE" != modules ]; then
  echo "!! $TARGET работает на 26.4.1 (server26): ядро — tools/deploy26.sh update $TARGET, назад на 1.8.9 — tools/deploy26.sh rollback $TARGET"; exit 1
fi
# порт — тот, что панель дала контейнеру (SERVER_PORT): за прокси серверы режимов на внутренних портах (docs/BRIDGE.md)
P2=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$UUID" 2>/dev/null | sed -n 's/^SERVER_PORT=//p' | head -1 || true)
[ -n "$P2" ] && PORT=$P2
exec 9>/tmp/mc189-deploy.lock
flock -w 600 9 || { echo "другая выкладка идёт больше 10 минут"; exit 1; }

[ -d "$SRC/.git" ] || git clone -q "$REPO" "$SRC"
git -C "$SRC" fetch -q origin '+refs/heads/*:refs/remotes/origin/*'
git -C "$SRC" checkout -q -f "$REV"
echo "== сборка $(git -C "$SRC" log -1 --format='%h %s' "$REV")"
cd "$SRC"
MODS=$(ls modules | grep -vx hello)   # hello — пример для разработчика, игрокам не нужен
ARGS=""; for m in $MODS; do ARGS="$ARGS -p $m"; done
~/.cargo/bin/cargo build --release -q -p mc189-server $ARGS

OWN=$(stat -c '%u:%g' /var/lib/pterodactyl/volumes 2>/dev/null)
OWN=$(stat -c '%u:%g' "$VOL/mc189-server" 2>/dev/null || echo "$OWN")
mkdir -p "$VOL/module"
# владелец файлов тома (пользователь контейнера): как у бинарника сервера, на новом томе — как у самого тома
REF="$VOL/mc189-server"; [ -e "$REF" ] || REF="$VOL"
# какие модули изменились: перезагружать будем только их (перезагрузка сбрасывает состояние модуля в памяти)
CHANGED=""; NEW=""
for m in $MODS; do
  if [ ! -f "$VOL/module/lib$m.so" ]; then NEW="$NEW lib$m.so"
  elif ! cmp -s "target/release/lib$m.so" "$VOL/module/lib$m.so"; then CHANGED="$CHANGED lib$m.so"; fi
  install -m 644 "target/release/lib$m.so" "$VOL/module/lib$m.so"
done
chown -R --reference="$REF" "$VOL/module"

TOKEN=$(awk '/^token:/{print $2}' /etc/pterodactyl/config.yml)
api() { curl -sk -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
          -H 'Accept: application/json' "https://127.0.0.1:8081/api/servers/$UUID/$1" -d "$2"; }

if [ "$MODE" = modules ]; then
  if [ -z "$CHANGED$NEW" ]; then echo "== модули: изменений нет, ничего не перезагружаю"; exit 0; fi
  for f in $CHANGED; do echo "== модуль $f изменён → module reload $f: $(api commands "{\"commands\":[\"module reload $f\"]}")"; done
  for f in $NEW; do echo "== модуль $f новый → module load $f: $(api commands "{\"commands\":[\"module load $f\"]}")"; done
  exit 0
fi
cp "target/release/mc189-server" "$VOL/mc189-server.new"
chmod 755 "$VOL/mc189-server.new"
chown --reference="$REF" "$VOL/mc189-server.new"
mv -f "$VOL/mc189-server.new" "$VOL/mc189-server"     # на месте: работающий процесс держит старый файл
echo "== перезапуск: $(api power '{"action":"restart"}')"
for i in $(seq 1 30); do
  sleep 1
  if ss -ltn | grep -q ":$PORT "; then echo "== сервер $TARGET слушает $PORT ($i с)"; exit 0; fi
done
echo "!! сервер не поднялся за 30 с — смотри консоль в панели"; exit 1
