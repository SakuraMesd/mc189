#!/usr/bin/env bash
# Первое включение общей базы аккаунтов на RU (docs/ACCOUNTS.md). Запускать на RU от root, один раз, ПОСЛЕ выкладки прокси
# с поддержкой аккаунтов и ДО перезапуска серверов режимов. Ничего не удаляет; повторный запуск базу не перезаписывает.
set -euo pipefail
B=/root/rollback/accounts-$(date +%Y%m%d-%H%M%S); mkdir -p "$B"
V=/var/lib/pterodactyl/volumes
SAO=$V/173411ac-e251-448b-903e-8b4b843a9b98; CHAM=$V/a078c817-62e2-4618-af8a-126fcdfc812a
P=/opt/mc189-proxy; N=/etc/nginx/sites-enabled/pack.node.hoka.ink; ST=/var/lib/mc189-proxy/accounts.json
cp "$SAO/accounts.json" "$B/sao.json"; cp "$CHAM/accounts.json" "$B/cham.json"; cp "$P/proxy.json" "$B/"; cp "$(readlink -f "$N")" "$B/nginx.conf"
[ -s "$P/accounts_secret" ] || { echo "!! нет $P/accounts_secret — сначала выложи прокси"; exit 1; }
[ -d /var/lib/mc189-proxy/ ] || { echo "!! нет /var/lib/mc189-proxy — прокси ещё старый"; exit 1; }
if [ -s "$ST" ]; then echo "база уже есть: $ST"; else
  # главный — SAO; из «Хамелеона» только те, кого там нет. Разные ключи у одного ника — показать
  python3 - "$B/sao.json" "$B/cham.json" "$ST" <<'PY'
import json, sys
a, b = (json.load(open(p)) for p in sys.argv[1:3])
for n in sorted(set(a) & set(b)):
    if a[n]["key"] != b[n]["key"]: print("разные пароли у", n, "— оставлен от SAO")
m = dict(b); m.update(a)
json.dump(m, open(sys.argv[3], "w"), indent=2); print("в общей базе:", len(m))
PY
  chown --reference=/var/lib/mc189-proxy/ "$ST"; chmod 600 "$ST"   # у службы свой пользователь (DynamicUser)
fi
python3 - "$P/proxy.json" <<'PY'
import json, sys
p = sys.argv[1]; d = json.load(open(p))
d["accounts"] = {"listen": ["127.0.0.1:25690", "172.22.0.1:25690"]}
json.dump(d, open(p, "w"), indent=2, ensure_ascii=False)
PY
systemctl restart mc189-proxy; sleep 2
for d in "$SAO" "$CHAM"; do
  (umask 077; printf '{"addr":"172.22.0.1:25690","secret":"%s"}\n' "$(cat $P/accounts_secret)" > "$d/accounts_remote.json")
  chown --reference="$d/accounts.json" "$d/accounts_remote.json"
done
if ! grep -q 'location /account/' "$N"; then
  python3 - "$(readlink -f "$N")" <<'PY'
import sys
p = sys.argv[1]; s = open(p).read(); a = "    client_max_body_size 512m;\n"; assert s.count(a) == 1
s = s.replace(a, a + """
    # общая база аккаунтов mc189 (docs/ACCOUNTS.md): лаунчеры регистрируют и проверяют пароль. /internal/ наружу не отдавать
    location /account/ {
        proxy_pass http://127.0.0.1:25690;
        proxy_set_header X-Real-IP $remote_addr;
        client_max_body_size 4k;
        proxy_read_timeout 10s;
    }
""")
open(p, "w").write(s)
PY
  nginx -t || { cp "$B/nginx.conf" "$(readlink -f "$N")"; echo "!! nginx: настройка не подошла, вернул прежнюю"; exit 1; }
  systemctl reload nginx
fi
echo "проверка: $(curl -s -m 10 -X POST -d '{"nick":"Takuyamov"}' https://node.hoka.ink:8444/account/check)"
echo "снаружи служебное закрыто: $(curl -s -m 10 -o /dev/null -w '%{http_code}' -X POST -d '{}' https://node.hoka.ink:8444/internal/count)"
echo "готово, откат — $B. Теперь перезапуск серверов: MC189_TARGET=sao|cham tools/deploy.sh"
