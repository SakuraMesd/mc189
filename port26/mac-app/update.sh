#!/bin/sh
# Помощник самообновления Cadance26.app (README «Самообновление»). Исходник — port26/mac-app/update.sh; ядро вшивает
# его (launcher26/src/macupd.rs, include_str!), кладёт копию в ~/Library/Application Support/Cadance26/upd26/mac/apply.sh
# и запускает отдельным процессом (cad_mac_apply), а окно сразу закрывается. Дальше здесь:
#   1. дождаться, пока окно (pid) закроется;
#   2. ещё раз сверить sha256 скачанного .dmg с подписанным списком (ядро уже сверило — на случай подмены на диске);
#   3. подключить .dmg без значка в Finder (hdiutil attach -nobrowse), в нём — Cadance26.app того же bundle id
#      и того же выпуска, подпись цела (codesign --verify);
#   4. скопировать его рядом с прежним под временным именем (ditto), снять карантин только с этой копии (она из нашей
#      проверенной загрузки), поменять местами: прежнее → .old, новое → на место; прежнее удаляется только после успеха;
#   5. отключить .dmg, записать итог в <папка>/result («ok N» | «fail N причина») и открыть приложение.
# Любая ошибка — прежнее приложение остаётся (или возвращается) на месте и открывается снова; причина — в result и
# apply.log, окно покажет её при запуске (cad_mac_state).
#
#   apply.sh <pid> <dmg> <путь к .app> <sha256> <выпуск> <папка>
# Проверка без Mac: port26/mac-app/update-test.sh (заглушки hdiutil, ditto, codesign…; Git Bash или macOS).
set -u
[ $# -eq 6 ] || { echo "apply.sh <pid> <dmg> <app> <sha256> <build> <dir>" >&2; exit 2; }
PID=$1
DMG=$2
APP=$3
SHA=$4
BUILD=$5
DIR=$6
# системные программы, не что попало в PATH; проверка подставляет заглушки впереди
PATH=/usr/bin:/bin:/usr/sbin:/sbin:/usr/libexec
[ -n "${CAD_UPD_TEST_PATH:-}" ] && PATH="$CAD_UPD_TEST_PATH:$PATH"
export PATH
LOG="$DIR/apply.log"
BUNDLE_ID=org.mc-ru.cadance26
MNT=""
NEW=""
OLD=""

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG"; }

detach() {
  if [ -n "$MNT" ]; then
    hdiutil detach "$MNT" -quiet >/dev/null 2>&1 || hdiutil detach "$MNT" -force -quiet >/dev/null 2>&1
    rmdir "$MNT" 2>/dev/null
    MNT=""
  fi
}

relaunch() {
  [ -d "$APP" ] && open "$APP" >/dev/null 2>&1
  return 0
}

fail() {
  log "ОШИБКА: $*"
  [ -n "$NEW" ] && rm -rf "$NEW"
  if [ -n "$OLD" ] && [ -d "$OLD" ] && [ ! -e "$APP" ]; then
    mv "$OLD" "$APP" && log "прежнее приложение на месте"
  fi
  detach
  printf 'fail %s %s\n' "$BUILD" "$*" > "$DIR/result"
  relaunch
  exit 1
}

# окно закрывается — мы живём дальше (выход из сессии терминала нас не касается)
trap '' HUP
trap 'fail "прервано"' INT TERM

log "обновление до выпуска $BUILD: $APP"
case "$APP" in
  /*.app) ;;
  *) fail "не тот путь к приложению: $APP" ;;
esac
[ -d "$APP" ] || fail "нет приложения $APP"
case "$SHA" in
  *[!0-9a-f]*) fail "sha256 не тот" ;;
esac
[ ${#SHA} -eq 64 ] || fail "sha256 не тот"

# 1. окно закрылось (до минуты)
i=0
while kill -0 "$PID" 2>/dev/null; do
  i=$((i + 1))
  [ $i -gt 600 ] && fail "окно Cadance не закрылось за минуту"
  sleep 0.1
done

# 2. тот самый файл
[ -f "$DMG" ] || fail "нет скачанного $DMG"
GOT=$(shasum -a 256 "$DMG" | cut -d' ' -f1 | tr 'A-F' 'a-f')
[ "$GOT" = "$SHA" ] || fail "sha256 скачанного .dmg не сошёлся (на диске подменён или испорчен)"
# с файла, который мы сами скачали и сверили, — карантин не нужен (обычно его и нет: качал не браузер)
xattr -d com.apple.quarantine "$DMG" >/dev/null 2>&1

# 3. подключить без значка в Finder, только чтение
MNT=$(mktemp -d "${TMPDIR:-/tmp}/cadance-upd.XXXXXX") || fail "нет временной папки"
hdiutil attach "$DMG" -nobrowse -noautoopen -noverify -readonly -mountpoint "$MNT" -quiet >>"$LOG" 2>&1 \
  || { rmdir "$MNT" 2>/dev/null; MNT=""; fail "не подключился .dmg"; }
SRC=""
for a in "$MNT"/*.app; do
  if [ -d "$a" ]; then SRC=$a; break; fi
done
[ -n "$SRC" ] || fail "в .dmg нет приложения"
ID=$(PlistBuddy -c 'Print :CFBundleIdentifier' "$SRC/Contents/Info.plist" 2>/dev/null)
[ "$ID" = "$BUNDLE_ID" ] || fail "в .dmg чужое приложение ($ID)"
VER=$(PlistBuddy -c 'Print :CFBundleVersion' "$SRC/Contents/Info.plist" 2>/dev/null)
[ "$VER" = "$BUILD" ] || fail "в .dmg выпуск $VER, а в списке $BUILD"
[ -x "$SRC/Contents/MacOS/Cadance26" ] || fail "в .dmg приложение без Contents/MacOS/Cadance26"
codesign --verify --deep --strict "$SRC" >>"$LOG" 2>&1 || fail "подпись приложения в .dmg не сошлась"

# 4. копия рядом с прежним (та же папка — тот же диск, переименование мгновенное) и обмен
PARENT=$(dirname "$APP")
NAME=$(basename "$APP")
NEW="$PARENT/.$NAME.new.$$"
OLD_NAME="$PARENT/.$NAME.old.$$"
rm -rf "$NEW" "$OLD_NAME"
ditto "$SRC" "$NEW" >>"$LOG" 2>&1 || fail "не скопировал новое приложение в $PARENT (место на диске, права?)"
xattr -dr com.apple.quarantine "$NEW" >/dev/null 2>&1
codesign --verify --deep --strict "$NEW" >>"$LOG" 2>&1 || fail "подпись копии не сошлась"
detach
OLD=$OLD_NAME
mv "$APP" "$OLD" || { OLD=""; fail "не убрал прежнее приложение (права на $PARENT?)"; }
mv "$NEW" "$APP" || fail "не поставил новое приложение на место"
NEW=""
if [ ! -x "$APP/Contents/MacOS/Cadance26" ]; then
  rm -rf "$APP"
  fail "новое приложение на месте неполное"
fi
rm -rf "$OLD"
OLD=""

# 5. итог
rm -f "$DMG" "$DIR/staged.json"
printf 'ok %s\n' "$BUILD" > "$DIR/result"
log "готово: выпуск $BUILD на месте"
relaunch
exit 0
