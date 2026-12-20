#!/usr/bin/env bash
# Общая проверка server26 ботом (docs/PORT26-NIGHT.md): чистый мир + мир SAO с модулями. Клиент Minecraft не нужен.
#   port26/tools/check26.sh            — всё
#   PORT26_PORT=25696 (по умолчанию) — свой порт; второй сервер (Transfer) — порт+1. Гасит ТОЛЬКО свои серверы (по PID),
#   чужие server26 (живой на 25699) не трогает.
# Нужны: собранные target/release/server26(.exe) и bot26, папка port26-ext (миры, sao-test) рядом с рабочей копией.
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
EXT=${PORT26_EXT:-$ROOT/../../port26-ext}
BIN=${PORT26_BIN:-$ROOT/target/release}   # другая папка сборки: PORT26_BIN=<target-dir>/release
S=$BIN/server26; B=$BIN/bot26
[ -x "$S.exe" ] && S=$S.exe; [ -x "$B.exe" ] && B=$B.exe
PASS=0; FAIL=0; LOG=$(mktemp -d)
PORT=${PORT26_PORT:-25696}; PORT2=$((PORT+1)); ADDR=127.0.0.1:$PORT
if [ "$PORT" = 25699 ] || [ "$PORT2" = 25699 ]; then echo "Порт 25699 занят живым сервером"; exit 2; fi
PIDS=$LOG/pids
# запуск своего сервера: папка, журнал, переменные… — PID в список (Windows-номер для taskkill, если есть)
start() { # папка, журнал, переменные…
  local dir=$1 log=$2; shift 2
  (cd "$dir" && exec env MC26_BIND="${MC26_BIND_OVERRIDE:-$ADDR}" "$@" "$S" > "$log" 2>&1) &
  local pid=$!; echo "$pid" >> "$PIDS"
}
stop() {
  [ -f "$PIDS" ] || { sleep 1; return; }
  while read -r pid; do
    local w; w=$(cat /proc/$pid/winpid 2>/dev/null || true)
    if [ -n "$w" ] && command -v taskkill >/dev/null; then taskkill //F //T //PID "$w" >/dev/null 2>&1; fi
    kill "$pid" 2>/dev/null || true
  done < "$PIDS"
  rm -f "$PIDS"; sleep 1
}
trap 'stop; rm -rf "$LOG"/sao-test "$LOG"/sao26* "$LOG"/cham-test "$LOG"/cham26*' EXIT
run() { # имя, переменные…, ник
  local name=$1; shift; local nick=${@: -1}; local envs=("${@:1:$#-1}")
  if env "${envs[@]}" "$B" $ADDR "$nick" > "$LOG/$name.txt" 2>&1 && grep -q "ГОТОВО" "$LOG/$name.txt"; then
    PASS=$((PASS+1)); echo "  да   $name"
  else
    FAIL=$((FAIL+1)); echo "  НЕТ  $name — $(grep -E 'ПРОВАЛ' "$LOG/$name.txt" | tail -1)"
  fi
}
# ожидаемый отказ: бот должен написать ПРОВАЛ с этим текстом (запрет сработал)
deny() { # имя, ожидаемый текст, переменные…, ник
  local name=$1 want=$2; shift 2; local nick=${@: -1}; local envs=("${@:1:$#-1}")
  env "${envs[@]}" "$B" $ADDR "$nick" > "$LOG/$name.txt" 2>&1
  if grep -q "ПРОВАЛ.*$want" "$LOG/$name.txt"; then PASS=$((PASS+1)); echo "  да   $name (запрещено, как надо)"
  else FAIL=$((FAIL+1)); echo "  НЕТ  $name — ждали отказ «$want»: $(tail -1 "$LOG/$name.txt")"; fi
}
stop
echo "== чистый мир"
T=$(mktemp -d); echo '{"ops":["bote","botr","boto","botitems"]}' > "$T/perms.json"
start "$T" "$LOG/server-flat.txt" MC26_WORLD="$T/w" MC189_PERMS="$T/perms.json"; sleep 8
run вход_мир_чат _=1 BotA
# плащ (W2-cape): BotCapeR ждёт, BotCapeS шлёт скин с плащом — сервер должен разослать плащ (honoka:skin версии 2)
BOT_CAPE_FROM=BotCapeS "$B" $ADDR BotCapeR > "$LOG/cape-recv.txt" 2>&1 &
CR=$!; sleep 5
run плащ_отправлен BOT_SKIN=cape BotCapeS
wait $CR
if grep -q "ГОТОВО" "$LOG/cape-recv.txt" && grep -q "плащ от BotCapeS получен" "$LOG/cape-recv.txt"; then
  PASS=$((PASS+1)); echo "  да   плащ_получен вторым ботом"
else FAIL=$((FAIL+1)); echo "  НЕТ  плащ_получен — $(grep -E 'ПРОВАЛ' "$LOG/cape-recv.txt" | tail -1)"; fi
run стройка BOT_CMD="gm 1|Режим" BOT_EDIT=1 BotE
run выпадение_подбор BOT_DROP=1 BotC
run падение_смерть BOT_FALL=1 BotF
run сундук BOT_CMD="gm 1|Режим" BOT_CHEST=put BotE
run редактор BOT_ED=1 BotE
run редактор_65536 BOT_ED=big BotE
run выделение BOT_CMD="/pos1|Точка 1;;/pos2|Точка 2" BotR
run пустота_в_хаб BOT_VOID=1 BotV
# вторая рука (W2-server-inv): F — камни уходят во вторую руку (45) и после перезахода приходят из профиля
run вторая_рука_F BOT_CMD="gm 1|Режим" BOT_OFF=put BotO
run вторая_рука_перезаход BOT_OFF=check BotO
# свои предметы (W3-items-hands): itemshave нулями → пакет (хэш сходится), /item give → бумага с моделью honoka:item_5100;
# второй бот со свежим хэшем — пакет не присылается
run предметы_пакет BOT_ITEMS=get BOT_ITEMS_GIVE=laser_drill BotItems
IH=$(grep -o 'хэш [0-9a-f]\{64\} сходится' "$LOG/предметы_пакет.txt" | cut -d' ' -f2)
run предметы_кэш_свежий BOT_ITEMS="${IH:-0000000000000000000000000000000000000000000000000000000000000000}" BotItemsB
stop
echo "== модули клиента 26 (W2-mods): список с подписью (временный ключ проверки), куски файла, обновление на ходу"
M=$(mktemp -d); MP=$("$B" --mods-fixture "$M/client-mods26")
start "$T" "$LOG/server-mods.txt" MC26_WORLD="$T/w" MC189_PERMS="$T/perms.json" MC26_CLIENT_MODS="$M/client-mods26"; sleep 8
run модули_список BOT_MODS=1 BOT_MODS_PUB="$MP" BOT_MODS_WANT=1 BotModsA
if grep -q "модуль check 1.0.0: подпись верна, файл 70000 байт кусками 3, sha сходится" "$LOG/модули_список.txt" \
   && grep -q "модуль bad 1.0.0: подпись НЕВЕРНА — отклонён" "$LOG/модули_список.txt"; then
  PASS=$((PASS+1)); echo "  да   модули_подпись (check скачан 3 кусками, bad с чужой подписью отклонён)"
else FAIL=$((FAIL+1)); echo "  НЕТ  модули_подпись — $(grep 'модуль' "$LOG/модули_список.txt" | tr '\n' ' ')"; fi
# ключ обновлений (как в игре) временную подпись не принимает
run модули_чужой_ключ BOT_MODS=1 BOT_MODS_WANT=0 BotModsK
BOT_MODS=again BOT_MODS_PUB="$MP" BOT_MODS_WANT=1 "$B" $ADDR BotModsU > "$LOG/mods-again.txt" 2>&1 &
MA=$!; sleep 6; "$B" --mods-fixture "$M/client-mods26" v2 > /dev/null; wait $MA
if grep -q "ГОТОВО" "$LOG/mods-again.txt" && grep -q "список обновлён на ходу" "$LOG/mods-again.txt" && grep -q "модуль check 1.0.1: подпись верна" "$LOG/mods-again.txt"; then
  PASS=$((PASS+1)); echo "  да   модули_на_ходу (файл заменили — новый список, check 1.0.1)"
else FAIL=$((FAIL+1)); echo "  НЕТ  модули_на_ходу — $(grep -E 'ПРОВАЛ|модул' "$LOG/mods-again.txt" | tail -2 | tr '\n' ' ')"; fi
stop
echo "== общая папка профилей с 1.8.9 (тестовая копия): кредиты, начисленные «1.8.9» во время игры на 26, не теряются"
P=$(mktemp -d); mkdir -p "$P/players"; echo '{"name":"BotK","world":0,"gamemode":0,"credits":77,"skills":{"mining":2},"inventory":[]}' > "$P/players/botk.json"
start "$T" "$LOG/server-shared.txt" MC26_WORLD="$T/w" MC189_PERMS="$T/perms.json" MC26_PLAYERS="$P/players"; sleep 8
BOT_STAY=6 "$B" $ADDR BotK > "$LOG/shared.txt" 2>&1 &
sleep 4; sed -i 's/"credits": *77/"credits": 150/' "$P/players/botk.json"   # «сервер 1.8.9» начислил кредиты в тот же файл
wait $!; sleep 1
if grep -q "ГОТОВО" "$LOG/shared.txt" && grep -q '"credits": *150' "$P/players/botk.json" && grep -q '"x":' "$P/players/botk.json" \
   && grep -q '"mining": *2' "$P/players/botk.json" && ! ls "$P/players" | grep -q 'lock\|tmp'; then
  PASS=$((PASS+1)); echo "  да   общий профиль: кредиты 150 от «1.8.9» на месте, место от 26 записано"
else FAIL=$((FAIL+1)); echo "  НЕТ  общий профиль — $(tr -d '\n ' < "$P/players/botk.json" | head -c 300)"; fi
stop
echo "== мир SAO + 15 модулей"
# настройки и мир — копии (живой сервер держит те же папки и файлы); профили ботов — с чистого листа
cp -r "$EXT/sao-test" "$LOG/sao-test"; for w in "$EXT"/worlds/sao26 "$EXT"/worlds/sao26_map*; do cp -r "$w" "$LOG/"; done
rm -f "$LOG"/sao-test/players/bot*.json
start "$LOG/sao-test" "$LOG/server-sao.txt" MC26_WORLD="$LOG/sao26" MC26_MODULES="$LOG/sao-test/module" MC189_PERMS="$LOG/sao-test/perms.json"; sleep 15
run sao_вход _=1 BotH
# Живая проверка C21: окна, каналы, модели и анимация по клику на копии SAO.
run sao_холст_режимы BOT_LOBBY=1 BotCanvas
# Старый bot26 игнорирует BOT_LOBBY и возвращает успех после одного входа.
if grep -Eq 'honoka:npcbox: [1-9][0-9]+ НПС' "$LOG/sao_холст_режимы.txt" && grep -q 'honoka:canvas op 6 ' "$LOG/sao_холст_режимы.txt" \
   && grep -q 'honoka:canvas op 1 modes,' "$LOG/sao_холст_режимы.txt" && grep -q 'honoka:canvas op 1 menu,' "$LOG/sao_холст_режимы.txt"; then
  PASS=$((PASS+1)); echo "  да   sao_ответы_canvas"
else FAIL=$((FAIL+1)); echo "  НЕТ  sao_ответы_canvas — проверьте сборку bot26"; fi
# В исходной копии ни у одного НПС не задана анимация клика. Только на копии, до перехода BotA в мир 12.
run sao_настроить_анимацию BOT_CMD="npc clickanim case1 animation.legendary_crate.open|По клику" BotA
run sao_нпс BOT_NPC=10 BotNpc
run sao_кейсы BOT_CMD="case|Кейсы" BOT_MENU="case open common" BotCase
run sao_зона BOT_ZONE=1 BotZone
run sao_модули BOT_CMD="modules|Модули (15)" BotA
run sao_hello BOT_CMD="hello|Привет" BotA
run sao_меню_голов BOT_MENU=heads BotA
deny sao_бочка_регион_нельзя "открыт false" BOT_CHEST="check 1070 11 -195" BotG
deny sao_бочка_открылась_свободному "камней нет" BOT_CHEST="check 1070 11 -195" BotA
run sao_строитель BOT_SEND="honoka:hohello=01" BOT_CMD="gm 1|Режим;;hobuild|включён;;hobuild off|выключен;;gm 2|Режим" BotA
run sao_карта_w12 BOT_WORLD="12 -119.5 67 -184.5" BotA
run sao_F_на_компасе BOT_OFF=lock BotH
# стойки (W3-stands-fit): у 6 вещей стоек SAO есть fit — приходит строкой «hoka» в custom_data (рука и голова), левой руке — нет
run sao_стойки_fit BOT_STANDS=6 BotStand
# границы регионов (W2-regions, свежий ник — BotA уже в мире 12): /rg show on — до ответа приходит honoka:regions op map со списком регионов мира
run sao_rg_show BOT_CMD="rg show on|Границы регионов видны;;rg show off|Границы скрыты" BotS
if grep 'канал honoka:regions кусок 0/' "$LOG/sao_rg_show.txt" | grep '"op":"map"' | grep '"on":true' | grep -q '\["spawn"'; then
  PASS=$((PASS+1)); echo "  да   sao_rg_пакет_границ (op map, spawn в списке)"
else FAIL=$((FAIL+1)); echo "  НЕТ  sao_rg_пакет_границ — $(grep -c 'honoka:regions' "$LOG/sao_rg_show.txt") кусков"; fi
stop
echo "== «Хамелеон»: раунд тремя ботами (короткие раунды в cham-test)"
cp -r "$EXT/cham-test" "$LOG/cham-test"; for w in "$EXT"/worlds/cham26 "$EXT"/worlds/cham26_map*; do cp -r "$w" "$LOG/"; done
rm -f "$LOG"/cham-test/players/bot*.json
start "$LOG/cham-test" "$LOG/server-cham.txt" MC26_WORLD="$LOG/cham26" MC26_MODULES="$LOG/cham-test/module" MC189_PERMS="$LOG/cham-test/perms.json"; sleep 16
for n in BotP1 BotP2 BotP3; do (BOT_HUNT=1 BOT_POSE=3 BOT_PAINT=1 BOT_MODE=cham:4 BOT_STAY=60 "$B" $ADDR $n > "$LOG/cham-$n.txt" 2>&1 &); sleep 1; done
sleep 75
if grep -q 'won\\":\\"hunters' "$LOG"/cham-BotP*.txt && grep -q "ударил" "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_раунд (охотник поймал, победа охотников)"
elif grep -q 'state\\":\\"end' "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_раунд (дошёл до конца; поимки не было)"
else
  FAIL=$((FAIL+1)); echo "  НЕТ  cham_раунд — раунд не дошёл до конца"
fi
if grep -q 'канал honoka:scale' "$LOG"/cham-BotP*.txt && grep -q 'канал honoka:toast:' "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_рост_и_тосты"
else FAIL=$((FAIL+1)); echo "  НЕТ  cham_рост_и_тосты"; fi
# позы (W2-cham-world): прячущийся лёг (posec 22 байта) — всем honoka:pose с местом; удар охотника — по рамке позы (set_hitbox)
if grep -q 'канал honoka:pose: {.*"pose":3.*"x":' "$LOG"/cham-BotP*.txt && grep -q "по рамке" "$LOG/server-cham.txt"; then
  PASS=$((PASS+1)); echo "  да   cham_поза (лёг с местом, удар по рамке: $(grep -c 'по рамке' "$LOG/server-cham.txt"))"
else
  FAIL=$((FAIL+1)); echo "  НЕТ  cham_поза — $(grep -c 'honoka:pose' "$LOG"/cham-BotP*.txt | tr '\n' ' ') рамка: $(grep -c 'по рамке' "$LOG/server-cham.txt")"
fi
# раскраска (W2-cham-ui): прячущийся шлёт 200 пикселей пачками honoka:paintc (≤8/с) — сервер разослал скин с теми же пикселями
if grep -q "раскраска: сервер разослал 200 из 200" "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_раскраска ($(grep -h 'раскраска: 200 пикселей' "$LOG"/cham-BotP*.txt | head -1 | sed 's/.*раскраска: //'))"
else
  FAIL=$((FAIL+1)); echo "  НЕТ  cham_раскраска — $(grep -h 'раскраска' "$LOG"/cham-BotP*.txt | tail -2 | tr '\n' ' ')"
fi
stop
echo "== переход между режимами (Transfer)"
L="sao=$ADDR,cham=127.0.0.1:$PORT2"; T1=$(mktemp -d); T2=$(mktemp -d)
start "$T1" "$LOG/server-t1.txt" MC26_SERVER_ID=sao MC26_SERVERS=$L MC26_WORLD="$T1/w"
MC26_BIND_OVERRIDE=127.0.0.1:$PORT2 start "$T2" "$LOG/server-t2.txt" MC26_SERVER_ID=cham MC26_SERVERS=$L MC26_WORLD="$T2/w"
sleep 8
if BOT_GO=cham BOT_STAY=5 "$B" $ADDR BotT > "$LOG/transfer.txt" 2>&1 && grep -q "после переноса" "$LOG/transfer.txt"; then
  PASS=$((PASS+1)); echo "  да   переход sao → cham"
else FAIL=$((FAIL+1)); echo "  НЕТ  переход sao → cham — $(tail -1 "$LOG/transfer.txt")"; fi
stop
echo "== вход по аккаунту на всех серверах: SAO → «Хамелеон» → /hub (MC26_ACCOUNTS; бот отвечает HMAC, как loader26)"
# свой ключ только на эту проверку (не аккаунты игроков)
KEY=$(od -An -tx1 -N32 /dev/urandom | tr -d ' \n'); A=$(mktemp -d); echo "{\"botauth\":{\"key\":\"$KEY\"}}" > "$A/accounts.json"
T3=$(mktemp -d); T4=$(mktemp -d)
start "$T3" "$LOG/server-a1.txt" MC26_SERVER_ID=sao MC26_SERVERS=$L MC26_WORLD="$T3/w" MC26_ACCOUNTS="$A/accounts.json"
MC26_BIND_OVERRIDE=127.0.0.1:$PORT2 start "$T4" "$LOG/server-a2.txt" MC26_SERVER_ID=cham MC26_SERVERS=$L MC26_WORLD="$T4/w" MC26_ACCOUNTS="$A/accounts.json"
sleep 8
if BOT_KEY=$KEY BOT_GO=cham BOT_GO_NEXT=hub BOT_STAY=5 "$B" $ADDR BotAuth > "$LOG/auth-hops.txt" 2>&1 && grep -q "переходов 2" "$LOG/auth-hops.txt" \
   && grep -q "канал honoka:transfer" "$LOG/auth-hops.txt"; then
  PASS=$((PASS+1)); echo "  да   аккаунт: sao → cham → hub (заставка honoka:transfer, вход по ключу на обоих)"
else FAIL=$((FAIL+1)); echo "  НЕТ  аккаунт: sao → cham → hub — $(grep -E 'ПРОВАЛ' "$LOG/auth-hops.txt" | tail -1)"; fi
deny аккаунт_без_ключа "Не удалось проверить аккаунт" _=1 BotAuth
stop
echo "== цель лежит: игрок остаётся в лобби, тост «Сейчас недоступно»"
T5=$(mktemp -d)
start "$T5" "$LOG/server-down.txt" MC26_SERVER_ID=sao MC26_SERVERS=$L MC26_WORLD="$T5/w"
sleep 8
BOT_GO=cham BOT_STAY=4 "$B" $ADDR BotDown > "$LOG/down.txt" 2>&1
if grep -q "ГОТОВО" "$LOG/down.txt" && grep -q "канал honoka:switchno" "$LOG/down.txt" && grep -q "Сейчас недоступно" "$LOG/down.txt" \
   && ! grep -q "перенос" "$LOG/down.txt"; then
  PASS=$((PASS+1)); echo "  да   цель лежит (switchno, тост, остался)"
else FAIL=$((FAIL+1)); echo "  НЕТ  цель лежит — $(tail -1 "$LOG/down.txt")"; fi
stop
echo "== метка выпуска загрузчика (honoka:hohello) против client_build26.txt"
T6=$(mktemp -d); printf 'new-1' > "$T6/client_build26.txt"
hex() { printf '%s' "$1" | od -An -tx1 | tr -d ' \n'; }
start "$T6" "$LOG/server-build.txt" MC26_WORLD="$T6/w" MC26_CLIENT_BUILD="$T6/client_build26.txt"
sleep 8
# старый выпуск: сервер шлёт отказ с текстом и рвёт соединение; на Windows разрыв (10053) иногда опережает чтение
# текста ботом — тогда текст отказа сверяем по журналу сервера (сам текст — тест login.rs build_refusal), бот должен вылететь
BOT_SEND="honoka:hohello=01$(hex old-1)" BOT_KICK_WAIT=1 "$B" $ADDR BotOld > "$LOG/выпуск_старый.txt" 2>&1
if grep -q "BotOld: старый клиент old-1 — отказ" "$LOG/server-build.txt" && ! grep -q "не выкинул" "$LOG/выпуск_старый.txt" \
   && grep -qE "ПРОВАЛ.*(перезапусти лаунчер|оборвал соединение)" "$LOG/выпуск_старый.txt"; then
  PASS=$((PASS+1)); echo "  да   выпуск_старый (запрещено, как надо: $(grep -q 'перезапусти лаунчер' "$LOG/выпуск_старый.txt" && echo 'текст отказа прочитан' || echo 'отказ в журнале сервера, соединение оборвано'))"
else FAIL=$((FAIL+1)); echo "  НЕТ  выпуск_старый — ждали отказ: $(tail -1 "$LOG/выпуск_старый.txt")"; fi
run выпуск_тот_же BOT_SEND="honoka:hohello=01$(hex new-1)" BOT_KICK_WAIT=1 BotNew
stop
echo "итог: да $PASS, нет $FAIL (журналы: $LOG)"
[ "$FAIL" = 0 ]
