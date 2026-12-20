#!/usr/bin/env bash
# Сервер 26.4.1 (server26) на RU вместо сервера 1.8.9 в тех же слотах панели (запускает tools/deploy26.sh по ssh).
#   deploy26-remote.sh <коммит> test   <цель> — проба: копия живого мира → перевод → server26 на 127.0.0.1:25697 → бот → стоп
#   deploy26-remote.sh <коммит> switch <цель> — замена: стоп сервера, снимок тома в /root/rollback, перевод мира,
#                                                mc189-server → обёртка server26 (1.8.9 остаётся как mc189-server.189), старт
#   deploy26-remote.sh <коммит> update <цель> — новый server26 (+ data26, blocks26.json), перезапуск; мир не трогается
#   deploy26-remote.sh <коммит> rollback <цель> — назад на 1.8.9: mc189-server.189 на место, перезапуск (мир 1.8.9 цел)
# Цели: sao (id 14), cham (id 17). Порты игроков 25591/25592 держит nginx stream (tools/nginx-mc26.conf), не прокси 1.8.9.
set -euo pipefail
REV=${1:?коммит}; MODE=${2:?test|switch|update|rollback}; TARGET=${3:?sao|cham}
case "$TARGET" in
  sao)  UUID=173411ac-e251-448b-903e-8b4b843a9b98 ;;
  cham) UUID=a078c817-62e2-4618-af8a-126fcdfc812a ;;
  *) echo "!! цель $TARGET: можно sao, cham"; exit 1 ;;
esac
VOL=/var/lib/pterodactyl/volumes/$UUID
[ -d "$VOL" ] || { echo "!! нет тома $VOL"; exit 1; }
SRC=/opt/mc189/build26
DATA=/opt/mc189/port26-data           # data26/ и blocks26.json (файлы Mojang и таблица — не в git, кладутся с ПК)
export MC26_DATA=$DATA/data26 MC26_TABLE=$DATA/blocks26.json   # для перевода мира здесь (сервер в контейнере — свои, из обёртки)
PORT=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$UUID" | sed -n 's/^SERVER_PORT=//p' | head -1)
REF="$VOL/players"; [ -e "$REF" ] || REF="$VOL"
exec 9>/tmp/mc189-deploy.lock
flock -w 600 9 || { echo "другая выкладка идёт больше 10 минут"; exit 1; }

TOKEN=$(awk '/^token:/{print $2}' /etc/pterodactyl/config.yml)
api() { curl -sk -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
          -H 'Accept: application/json' "https://127.0.0.1:8081/api/servers/$UUID/$1" -d "$2"; }
wait_port() { # $1 — up|down
  for i in $(seq 1 90); do
    if ss -ltn | grep -q ":$PORT "; then [ "$1" = up ] && { echo "== $TARGET слушает $PORT ($i с)"; return 0; }
    else [ "$1" = down ] && { echo "== $TARGET остановлен ($i с)"; return 0; }; fi
    sleep 1
  done
  echo "!! $TARGET: порт $PORT не стал $1 за 90 с"; return 1
}

if [ "$MODE" = rollback ]; then
  [ -f "$VOL/mc189-server.189" ] || { echo "!! нет $VOL/mc189-server.189 — откатывать не на что"; exit 1; }
  echo "== стоп: $(api power '{"action":"stop"}')"; wait_port down
  mv -f "$VOL/mc189-server.189" "$VOL/mc189-server"
  echo "== старт 1.8.9: $(api power '{"action":"start"}')"; wait_port up
  echo "== откат готов. Порты игроков: вернуть прокси 1.8.9 — tools/deploy26.sh proxy189"; exit 0
fi

# сборка ровно этого коммита (ночной Rust — port26/rust-toolchain.toml)
[ -d "$SRC/.git" ] || git clone -q /srv/git/mc189.git "$SRC"
git -C "$SRC" fetch -q origin '+refs/heads/*:refs/remotes/origin/*'
git -C "$SRC" checkout -q -f "$REV"
echo "== сборка server26 $(git -C "$SRC" log -1 --format='%h %s' "$REV")"
(cd "$SRC/port26" && ~/.cargo/bin/cargo build --release -q -p server26 -p bot26 2>/tmp/mc26-build.err) \
  || { grep -E -A5 '^error' /tmp/mc26-build.err; exit 1; }
BIN="$SRC/port26/target/release/server26"
BOT="$SRC/port26/target/release/bot26"
[ -f "$DATA/blocks26.json" ] && [ -f "$DATA/items26.json" ] && [ -d "$DATA/data26" ] || { echo "!! нет $DATA/data26 или blocks26.json (скопировать с ПК)"; exit 1; }

convert() { # $1 — том или копия: world → world26, world_mapN → world26_mapN
  local d=$1
  rm -rf "$d/world26" "$d"/world26_map*
  "$BIN" port-world "$d/world" "$DATA/blocks26.json" "$d/world26"
  "$BIN" fix-neighbors "$d/world26"
  for m in "$d"/world_map*; do
    [ -d "$m" ] || continue
    local n=${m##*/world_map}
    "$BIN" port-world "$m" "$DATA/blocks26.json" "$d/world26_map$n"
    "$BIN" fix-neighbors "$d/world26_map$n"
  done
}

if [ "$MODE" = test ]; then
  T=$(mktemp -d /tmp/mc26-test-XXXX)
  echo "== проба в $T (живой том не трогается)"
  cp -a "$VOL/world" "$VOL/spawn.json" "$T/"
  for m in "$VOL"/world_map*; do [ -d "$m" ] && cp -a "$m" "$T/"; done
  for f in perms.json modes.json credits.json bans.json; do [ -f "$VOL/$f" ] && cp -a "$VOL/$f" "$T/"; done
  for d in module items heads players; do [ -d "$VOL/$d" ] && cp -a "$VOL/$d" "$T/"; done
  convert "$T"
  cp -a "$DATA/data26" "$DATA/blocks26.json" "$DATA/items26.json" "$T/"
  (cd "$T" && MC26_DATA=data26 MC26_TABLE=blocks26.json MC26_BIND=127.0.0.1:25697 MC26_WORLD=world26 MC26_DATA=data26 MC26_TABLE=blocks26.json MC26_SERVER_ID=$TARGET \
     MC26_HUB_ID=sao "$BIN" > "$T/server.log" 2>&1 < /dev/null 9>&- & echo $! > "$T/pid")
  trap 'kill "$(cat "$T/pid" 2>/dev/null)" 2>/dev/null; fuser -k -n tcp 25697 >/dev/null 2>&1; rm -rf "$T"' EXIT   # оборвалась связь — сервер пробы не висит
  for i in $(seq 1 120); do ss -ltn | grep -q ':25697 ' && break; sleep 1; done
  set +e; timeout 60 "$BOT" 127.0.0.1:25697 BotRU; R=$?; set -e
  kill "$(cat "$T/pid")" 2>/dev/null || true; sleep 2
  fuser -k -n tcp 25697 >/dev/null 2>&1 || true   # на случай, если pid не тот — сервер пробы только на этом порту
  echo "== журнал сервера пробы:"; grep -v '^\[' "$T/server.log" | tail -25
  rm -rf "$T"
  [ $R -eq 0 ] && { echo "== проба $TARGET: бот прошёл"; exit 0; } || { echo "!! проба $TARGET: бот не прошёл ($R)"; exit 1; }
fi

install_bin() {
  install -m 755 "$BIN" "$VOL/server26.new" && mv -f "$VOL/server26.new" "$VOL/server26"
  rm -rf "$VOL/data26.new" && cp -a "$DATA/data26" "$VOL/data26.new" && rm -rf "$VOL/data26" && mv "$VOL/data26.new" "$VOL/data26"
  install -m 644 "$DATA/blocks26.json" "$VOL/blocks26.json"
  install -m 644 "$DATA/items26.json" "$VOL/items26.json"
  mkdir -p "$VOL/client-mods26"
}

if [ "$MODE" = update ]; then
  [ -f "$VOL/mc189-server.189" ] || { echo "!! $TARGET ещё на 1.8.9 — сначала switch"; exit 1; }
  install_bin; chown -R --reference="$REF" "$VOL/server26" "$VOL/data26" "$VOL/blocks26.json" "$VOL/items26.json" "$VOL/client-mods26"
  echo "== перезапуск: $(api power '{"action":"restart"}')"; sleep 3; wait_port up; exit 0
fi

[ "$MODE" = switch ] || { echo "!! режим $MODE: можно test, switch, update, rollback"; exit 1; }
[ -f "$VOL/mc189-server.189" ] && { echo "!! $TARGET уже на 26 (есть mc189-server.189) — update или rollback"; exit 1; }
SNAP=/root/rollback/port26-$TARGET-$(date +%Y%m%d-%H%M%S)
echo "== стоп 1.8.9: $(api power '{"action":"stop"}')"; wait_port down
mkdir -p "$SNAP"
echo "== снимок тома → $SNAP"
tar -C "$VOL" -czf "$SNAP/volume.tgz" --exclude=./heads --exclude='./world26*' .
convert "$VOL"
install_bin
cp -a "$VOL/mc189-server" "$VOL/mc189-server.189"
cat > "$VOL/mc189-server.new" <<'EOF'
#!/bin/bash
# Honoka 26.4.1 (server26) вместо сервера 1.8.9 — tools/deploy26-remote.sh. Откат: tools/deploy26.sh rollback <цель>.
export MC26_BIND=0.0.0.0:${SERVER_PORT:-25691}
export MC26_SERVER_ID=${MC189_SERVER_ID:-sao} MC26_HUB_ID=${MC189_HUB_ID:-sao}
export MC26_SERVERS="sao=node.hoka.ink:25591,cham=node.hoka.ink:25592"
export MC26_PROBE="sao=172.22.0.1:25691,cham=172.22.0.1:25692"
export MC26_WORLD=world26 MC26_DATA=data26 MC26_TABLE=blocks26.json MC26_MODULES=module
export MC26_ACCOUNTS=accounts_remote.json MC26_PROXY_PROTOCOL=1
exec ./server26 "$@"
EOF
chmod 755 "$VOL/mc189-server.new" && mv -f "$VOL/mc189-server.new" "$VOL/mc189-server"
chown -R --reference="$REF" "$VOL/mc189-server" "$VOL/server26" "$VOL/data26" "$VOL/blocks26.json" "$VOL/items26.json" "$VOL/client-mods26" "$VOL"/world26*
echo "== старт server26: $(api power '{"action":"start"}')"; wait_port up
echo "== $TARGET на 26.4.1. Снимок: $SNAP"
