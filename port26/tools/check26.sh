#!/usr/bin/env bash
# Общая проверка server26 ботом (docs/PORT26-NIGHT.md): чистый мир + мир SAO с модулями. Клиент Minecraft не нужен.
#   port26/tools/check26.sh            — всё
# Нужны: собранные target/release/server26(.exe) и bot26, папка port26-ext (миры, sao-test) рядом с рабочей копией.
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
EXT=${PORT26_EXT:-$ROOT/../../port26-ext}
S=$ROOT/target/release/server26; B=$ROOT/target/release/bot26
[ -x "$S.exe" ] && S=$S.exe; [ -x "$B.exe" ] && B=$B.exe
PASS=0; FAIL=0; LOG=$(mktemp -d)
stop() { if command -v powershell >/dev/null; then powershell -c "Get-Process server26 -EA 0 | Stop-Process -Force" >/dev/null 2>&1; else pkill -f server26 || true; fi; sleep 1; }
run() { # имя, переменные…, ник
  local name=$1; shift; local nick=${@: -1}; local envs=("${@:1:$#-1}")
  if env "${envs[@]}" "$B" 127.0.0.1:25699 "$nick" > "$LOG/$name.txt" 2>&1 && grep -q "ГОТОВО" "$LOG/$name.txt"; then
    PASS=$((PASS+1)); echo "  да   $name"
  else
    FAIL=$((FAIL+1)); echo "  НЕТ  $name — $(grep -E 'ПРОВАЛ' "$LOG/$name.txt" | tail -1)"
  fi
}
# ожидаемый отказ: бот должен написать ПРОВАЛ с этим текстом (запрет сработал)
deny() { # имя, ожидаемый текст, переменные…, ник
  local name=$1 want=$2; shift 2; local nick=${@: -1}; local envs=("${@:1:$#-1}")
  env "${envs[@]}" "$B" 127.0.0.1:25699 "$nick" > "$LOG/$name.txt" 2>&1
  if grep -q "ПРОВАЛ.*$want" "$LOG/$name.txt"; then PASS=$((PASS+1)); echo "  да   $name (запрещено, как надо)"
  else FAIL=$((FAIL+1)); echo "  НЕТ  $name — ждали отказ «$want»: $(tail -1 "$LOG/$name.txt")"; fi
}
stop
echo "== чистый мир"
T=$(mktemp -d); echo '{"ops":["bote","botr"]}' > "$T/perms.json"
(cd "$T" && MC26_WORLD="$T/w" MC189_PERMS="$T/perms.json" "$S" > "$LOG/server-flat.txt" 2>&1 &); sleep 8
run вход_мир_чат _=1 BotA
run стройка BOT_CMD="gm 1|Режим" BOT_EDIT=1 BotE
run выпадение_подбор BOT_DROP=1 BotC
run падение_смерть BOT_FALL=1 BotF
run сундук BOT_CMD="gm 1|Режим" BOT_CHEST=put BotE
run редактор BOT_ED=1 BotE
run редактор_65536 BOT_ED=big BotE
run выделение BOT_CMD="/pos1|Точка 1;;/pos2|Точка 2" BotR
run пустота_в_хаб BOT_VOID=1 BotV
stop
echo "== мир SAO + 15 модулей"
# профили ТЕСТОВЫХ ботов (bot*.json) — с чистого листа: иначе бот входит туда, где закончил прошлый прогон (мир карты)
rm -f "$EXT"/sao-test/players/bot*.json
(cd "$EXT/sao-test" && MC26_WORLD="$EXT/worlds/sao26" MC26_MODULES="$EXT/sao-test/module" MC189_PERMS="$EXT/sao-test/perms.json" "$S" > "$LOG/server-sao.txt" 2>&1 &); sleep 15
run sao_вход _=1 BotH
run sao_модули BOT_CMD="modules|Модули (15)" BotA
run sao_hello BOT_CMD="hello|Привет" BotA
run sao_меню_голов BOT_MENU=heads BotA
deny sao_бочка_регион_нельзя "открыт false" BOT_CHEST="check 1070 11 -195" BotG
deny sao_бочка_открылась_свободному "камней нет" BOT_CHEST="check 1070 11 -195" BotA
run sao_строитель BOT_SEND="honoka:hohello=01" BOT_CMD="gm 1|Режим;;hobuild|включён;;hobuild off|выключен;;gm 2|Режим" BotA
run sao_карта_w12 BOT_WORLD="12 -119.5 67 -184.5" BotA
stop
echo "== «Хамелеон»: раунд тремя ботами (короткие раунды в cham-test)"
rm -f "$EXT"/cham-test/players/bot*.json
(cd "$EXT/cham-test" && MC26_WORLD="$EXT/worlds/cham26" MC26_MODULES="$EXT/cham-test/module" MC189_PERMS="$EXT/cham-test/perms.json" "$S" > "$LOG/server-cham.txt" 2>&1 &); sleep 16
for n in BotP1 BotP2 BotP3; do (BOT_HUNT=1 BOT_MODE=cham:4 BOT_STAY=60 "$B" 127.0.0.1:25699 $n > "$LOG/cham-$n.txt" 2>&1 &); sleep 1; done
sleep 75
if grep -q 'won\\":\\"hunters' "$LOG"/cham-BotP*.txt && grep -q "ударил" "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_раунд (охотник поймал, победа охотников)"
elif grep -q 'state\\":\\"end' "$LOG"/cham-BotP*.txt; then
  PASS=$((PASS+1)); echo "  да   cham_раунд (дошёл до конца; поимки не было)"
else
  FAIL=$((FAIL+1)); echo "  НЕТ  cham_раунд — раунд не дошёл до конца"
fi
rm -f "$EXT"/cham-test/players/bot*.json
stop
echo "== переход между режимами (Transfer)"
L="sao=127.0.0.1:25699,cham=127.0.0.1:25698"; T1=$(mktemp -d); T2=$(mktemp -d)
(cd "$T1" && MC26_SERVER_ID=sao MC26_SERVERS=$L MC26_WORLD="$T1/w" "$S" > "$LOG/server-t1.txt" 2>&1 &)
(cd "$T2" && MC26_BIND=127.0.0.1:25698 MC26_SERVER_ID=cham MC26_SERVERS=$L MC26_WORLD="$T2/w" "$S" > "$LOG/server-t2.txt" 2>&1 &)
sleep 8
if BOT_GO=cham BOT_STAY=5 "$B" 127.0.0.1:25699 BotT > "$LOG/transfer.txt" 2>&1 && grep -q "после переноса" "$LOG/transfer.txt"; then
  PASS=$((PASS+1)); echo "  да   переход sao → cham"
else FAIL=$((FAIL+1)); echo "  НЕТ  переход sao → cham — $(tail -1 "$LOG/transfer.txt")"; fi
stop
echo "итог: да $PASS, нет $FAIL (журналы: $LOG)"
[ "$FAIL" = 0 ]
