#!/usr/bin/env bash
# Выкладка на RU (запускает tools/deploy.sh по ssh): сборка коммита из git → сервер MC189 в панели Pterodactyl.
#   deploy-remote.sh <коммит> all      — ядро + модули, перезапуск сервера
#   deploy-remote.sh <коммит> modules  — только модули, без перезапуска (module reload в консоли)
# Мир не трогается. Две выкладки сразу (ПК и Mac) не мешают друг другу — общая блокировка.
set -euo pipefail
REV=${1:?коммит}; MODE=${2:-all}
UUID=f1d52094-1b8b-4da0-8d1d-121ee3572eac           # сервер MC189 в панели (id 13)
VOL=/var/lib/pterodactyl/volumes/$UUID
SRC=/opt/mc189/build                                  # рабочая копия для сборки
REPO=/srv/git/mc189.git
exec 9>/tmp/mc189-deploy.lock
flock -w 600 9 || { echo "другая выкладка идёт больше 10 минут"; exit 1; }

[ -d "$SRC/.git" ] || git clone -q "$REPO" "$SRC"
git -C "$SRC" fetch -q origin '+refs/heads/*:refs/remotes/origin/*'
git -C "$SRC" checkout -q -f "$REV"
echo "== сборка $(git -C "$SRC" log -1 --format='%h %s' "$REV")"
cd "$SRC"
MODS=$(ls modules)
ARGS=""; for m in $MODS; do ARGS="$ARGS -p $m"; done
~/.cargo/bin/cargo build --release -q -p mc189-server $ARGS

OWN=$(stat -c '%u:%g' /var/lib/pterodactyl/volumes 2>/dev/null)
OWN=$(stat -c '%u:%g' "$VOL/mc189-server" 2>/dev/null || echo "$OWN")
mkdir -p "$VOL/module"
# какие модули изменились: перезагружать будем только их (перезагрузка сбрасывает состояние модуля в памяти)
CHANGED=""; NEW=""
for m in $MODS; do
  if [ ! -f "$VOL/module/lib$m.so" ]; then NEW="$NEW lib$m.so"
  elif ! cmp -s "target/release/lib$m.so" "$VOL/module/lib$m.so"; then CHANGED="$CHANGED lib$m.so"; fi
  install -m 644 "target/release/lib$m.so" "$VOL/module/lib$m.so"
done
chown -R --reference=/var/lib/pterodactyl/volumes/1d6c2bf7-91c7-4d22-91a3-85f411f1a4b7/server.jar "$VOL/module"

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
chown --reference=/var/lib/pterodactyl/volumes/1d6c2bf7-91c7-4d22-91a3-85f411f1a4b7/server.jar "$VOL/mc189-server.new"
mv -f "$VOL/mc189-server.new" "$VOL/mc189-server"     # на месте: работающий процесс держит старый файл
echo "== перезапуск: $(api power '{"action":"restart"}')"
for i in $(seq 1 30); do
  sleep 1
  if ss -ltn | grep -q ':25590 '; then echo "== сервер слушает 25590 ($i с)"; exit 0; fi
done
echo "!! сервер не поднялся за 30 с — смотри консоль в панели"; exit 1
