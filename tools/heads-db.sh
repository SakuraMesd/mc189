#!/usr/bin/env bash
# База голов (docs/HEADS.md, CC0) — на сервер RU в папки серверов режимов: tools/heads-db.sh
set -euo pipefail
ssh honoka-ru 'set -e
tmp=$(mktemp); curl -fsSL -o "$tmp" https://raw.githubusercontent.com/TheSilentPro/heads/main/heads.json
python3 -c "import json,sys; d=json.load(open(sys.argv[1])); assert len(d) > 1000 and d[0][\"texture\"]; print(\"голов:\", len(d))" "$tmp"
for u in 173411ac-e251-448b-903e-8b4b843a9b98 a078c817-62e2-4618-af8a-126fcdfc812a; do
  v=/var/lib/pterodactyl/volumes/$u; [ -d "$v" ] || continue
  mkdir -p "$v/heads"; install -m 644 -o "$(stat -c %u "$v/mc189-server")" -g "$(stat -c %g "$v/mc189-server")" "$tmp" "$v/heads/heads.json.new"
  mv -f "$v/heads/heads.json.new" "$v/heads/heads.json"; chown "$(stat -c %u:%g "$v/mc189-server")" "$v/heads"; echo "→ $v/heads/heads.json"
done; rm -f "$tmp"'
