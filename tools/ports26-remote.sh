#!/usr/bin/env bash
# Порты игроков на RU (tools/deploy26.sh ports26|proxy189).
#   ports26  — прокси 1.8.9 уходит с 25591/25592 на внутренние 127.0.0.1:25581/25582 (база аккаунтов в нём же работает
#              дальше), порты игроков берёт nginx stream: 25591 → SAO 172.22.0.1:25691, 25592 → «Хамелеон» :25692,
#              настоящий IP игрока — строкой PROXY v1 (server26: MC26_PROXY_PROTOCOL=1)
#   proxy189 — обратно: nginx stream выключен, прокси 1.8.9 снова на 0.0.0.0:25591/25592
set -euo pipefail
MODE=${1:?ports26|proxy189}
CFG=/opt/mc189-proxy/proxy.json
NG=/etc/nginx/mc26-stream.conf
B=/root/rollback/ports26-$(date +%Y%m%d-%H%M%S); mkdir -p "$B"; cp -a "$CFG" "$B/"; cp -a /etc/nginx/nginx.conf "$B/"
echo "== снимок настроек: $B"
if [ "$MODE" = ports26 ]; then
  dpkg -s libnginx-mod-stream >/dev/null 2>&1 || DEBIAN_FRONTEND=noninteractive apt-get install -y -q libnginx-mod-stream >/dev/null
  python3 - "$CFG" <<'EOF'
import json, sys
p = sys.argv[1]; c = json.load(open(p))
for l in c["listen"]:
    l["addr"] = {"0.0.0.0:25591": "127.0.0.1:25581", "0.0.0.0:25592": "127.0.0.1:25582"}.get(l["addr"], l["addr"])
json.dump(c, open(p + ".new", "w"), ensure_ascii=False, indent=2)
EOF
  mv -f "$CFG.new" "$CFG"
  cat > "$NG" <<'EOF'
# Honoka 26.4.1: порты игроков → серверы 26 в панели (tools/ports26-remote.sh). Настоящий IP — PROXY v1.
stream {
    server { listen 25591; listen [::]:25591; proxy_pass 172.22.0.1:25691; proxy_protocol on; proxy_connect_timeout 5s; proxy_timeout 10m; }
    server { listen 25592; listen [::]:25592; proxy_pass 172.22.0.1:25692; proxy_protocol on; proxy_connect_timeout 5s; proxy_timeout 10m; }
}
EOF
  grep -q 'mc26-stream.conf' /etc/nginx/nginx.conf || echo 'include /etc/nginx/mc26-stream.conf;' >> /etc/nginx/nginx.conf
  systemctl restart mc189-proxy; sleep 2
  nginx -t && systemctl reload nginx; sleep 2
else
  sed -i '\#include /etc/nginx/mc26-stream.conf;#d' /etc/nginx/nginx.conf
  nginx -t && systemctl reload nginx; sleep 2
  python3 - "$CFG" <<'EOF'
import json, sys
p = sys.argv[1]; c = json.load(open(p))
for l in c["listen"]:
    l["addr"] = {"127.0.0.1:25581": "0.0.0.0:25591", "127.0.0.1:25582": "0.0.0.0:25592"}.get(l["addr"], l["addr"])
json.dump(c, open(p + ".new", "w"), ensure_ascii=False, indent=2)
EOF
  mv -f "$CFG.new" "$CFG"; systemctl restart mc189-proxy; sleep 2
fi
systemctl is-active -q mc189-proxy || { echo "!! прокси не работает — journalctl -u mc189-proxy"; exit 1; }
echo "== слушают:"; ss -ltnpH | grep -E ':(2559[12]|2558[12]|25690) ' | awk '{print $4, $6}'
