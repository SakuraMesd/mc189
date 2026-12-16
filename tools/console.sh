#!/usr/bin/env bash
# Команды в консоль боевого сервера MC189 (панель Pterodactyl, Wings API на RU): tools/console.sh "op Ник" "ops"
# Ответ сервера — в консоли панели (panel.hoka.ink) или: ssh honoka-ru tail логов не нужен, команда просто выполняется.
# MC189_TARGET=sao tools/console.sh … — сервер «SAO: Bullet Ascension» (по умолчанию space — космос, id 13).
set -euo pipefail
case "${MC189_TARGET:-space}" in
  space) UUID=f1d52094-1b8b-4da0-8d1d-121ee3572eac ;;
  sao)   UUID=173411ac-e251-448b-903e-8b4b843a9b98 ;;   # «SAO: Bullet Ascension» (id 14, порт 25591)
  cham)  UUID=a078c817-62e2-4618-af8a-126fcdfc812a ;;   # мини-режим «Хамелеон» (id 17, порт 25592)
  paper) UUID=811f1186-3c7e-45ee-8d7f-ff07beb2db52 ;;   # «Призон», настоящий Paper 26.3 (id 18, порт 25593)
  *) echo "Неизвестная цель MC189_TARGET=$MC189_TARGET (можно: space, sao, cham, paper)"; exit 1 ;;
esac
[ -n "$UUID" ] || { echo "У цели ${MC189_TARGET} не задан uuid сервера в tools/console.sh"; exit 1; }
[ $# -gt 0 ] || { echo "tools/console.sh \"команда\" [\"команда\"…]"; exit 1; }
json=$(python3 -c 'import json,sys; print(json.dumps({"commands": sys.argv[1:]}))' "$@" 2>/dev/null || python -c 'import json,sys; print(json.dumps({"commands": sys.argv[1:]}))' "$@")
ssh honoka-ru "TOKEN=\$(awk '/^token:/{print \$2}' /etc/pterodactyl/config.yml); curl -sk -o /dev/null -w 'HTTP %{http_code}\n' -X POST -H \"Authorization: Bearer \$TOKEN\" -H 'Content-Type: application/json' -d '$json' https://127.0.0.1:8081/api/servers/$UUID/commands"
