#!/usr/bin/env bash
# Команды в консоль боевого сервера MC189 (панель Pterodactyl, Wings API на RU): tools/console.sh "op Ник" "ops"
# Ответ сервера — в консоли панели (panel.hoka.ink) или: ssh honoka-ru tail логов не нужен, команда просто выполняется.
set -euo pipefail
[ $# -gt 0 ] || { echo "tools/console.sh \"команда\" [\"команда\"…]"; exit 1; }
json=$(python3 -c 'import json,sys; print(json.dumps({"commands": sys.argv[1:]}))' "$@" 2>/dev/null || python -c 'import json,sys; print(json.dumps({"commands": sys.argv[1:]}))' "$@")
ssh honoka-ru "TOKEN=\$(awk '/^token:/{print \$2}' /etc/pterodactyl/config.yml); curl -sk -o /dev/null -w 'HTTP %{http_code}\n' -X POST -H \"Authorization: Bearer \$TOKEN\" -H 'Content-Type: application/json' -d '$json' https://127.0.0.1:8081/api/servers/f1d52094-1b8b-4da0-8d1d-121ee3572eac/commands"
