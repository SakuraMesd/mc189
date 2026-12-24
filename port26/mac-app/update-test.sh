#!/bin/sh
# Проверка помощника самообновления update.sh без Mac и без настоящего .dmg: заглушки hdiutil (подключение = распаковка
# tar в точку подключения), ditto, codesign, xattr, PlistBuddy, open — впереди PATH (CAD_UPD_TEST_PATH).
# Запуск: sh port26/mac-app/update-test.sh   (Git Bash на Windows или macOS). Итог — «update-test: всё верно».
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
T=$(mktemp -d "${TMPDIR:-/tmp}/cad-upd-test.XXXXXX")
trap 'rm -rf "$T"' EXIT
BIN="$T/bin"
mkdir -p "$BIN"
FAILS=0

cat > "$BIN/hdiutil" <<'EOF'
#!/bin/sh
cmd=$1; shift
case "$cmd" in
  attach)
    dmg=$1; shift; mnt=""
    while [ $# -gt 0 ]; do [ "$1" = -mountpoint ] && mnt=$2; shift; done
    for f in -nobrowse; do :; done
    tar -xf "$dmg" -C "$mnt" || exit 1
    echo "$mnt" >> "$CAD_T/attached" ;;
  detach)
    rm -rf "$1"/* ; echo "$1" >> "$CAD_T/detached" ;;
esac
EOF
cat > "$BIN/ditto" <<'EOF'
#!/bin/sh
cp -R "$1" "$2"
EOF
cat > "$BIN/codesign" <<'EOF'
#!/bin/sh
for a; do p=$a; done
[ -x "$p/Contents/MacOS/Cadance26" ] && [ ! -e "$p/Contents/BADSIG" ]
EOF
cat > "$BIN/xattr" <<'EOF'
#!/bin/sh
echo "$*" >> "$CAD_T/xattr"
EOF
cat > "$BIN/PlistBuddy" <<'EOF'
#!/bin/sh
key=$(echo "$2" | sed 's/^Print ://')
sed -n "s/^$key=//p" "$3"
EOF
cat > "$BIN/open" <<'EOF'
#!/bin/sh
echo "$1" >> "$CAD_T/opened"
EOF
# в Git Bash shasum не в /usr/bin — через sha256sum (на Mac заглушка не нужна)
if [ ! -x /usr/bin/shasum ]; then
  printf '#!/bin/sh\n[ "$1" = -a ] && shift 2\nsha256sum "$@"\n' > "$BIN/shasum"
fi
chmod +x "$BIN"/*
export CAD_UPD_TEST_PATH="$BIN" CAD_T="$T"

# приложение: Info.plist — «ключ=значение» (заглушка PlistBuddy), маркер версии внутри
mkapp() { # <папка .app> <id> <build> <метка>
  mkdir -p "$1/Contents/MacOS"
  printf 'CFBundleIdentifier=%s\nCFBundleVersion=%s\n' "$2" "$3" > "$1/Contents/Info.plist"
  printf '#!/bin/sh\necho %s\n' "$4" > "$1/Contents/MacOS/Cadance26"
  chmod +x "$1/Contents/MacOS/Cadance26"
}
mkdmg() { # <dmg> <id> <build> [badsig]
  rm -rf "$T/src" && mkdir -p "$T/src"
  mkapp "$T/src/Cadance26.app" "$2" "$3" new
  [ "${4:-}" = badsig ] && touch "$T/src/Cadance26.app/Contents/BADSIG"
  (cd "$T/src" && tar -cf "$1" Cadance26.app)
}
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }

check() { # <имя> <условие…>
  name=$1; shift
  if "$@"; then echo "ok  $name"; else echo "BAD $name"; FAILS=$((FAILS + 1)); fi
}

# путь к приложению — «/…»: в Git Bash /tmp/… тоже такой
run_case() { # <имя> <ждём ok|fail> <dmg> <sha> <build> [слово из причины]
  rm -rf "$T/Apps" "$T/stage" "$T/opened"; mkdir -p "$T/Apps" "$T/stage"
  mkapp "$T/Apps/Cadance26.app" org.mc-ru.cadance26 44 old
  cp "$3" "$T/stage/Cadance26-$5.dmg"
  sleep 0.5 & pid=$!
  sh "$HERE/update.sh" "$pid" "$T/stage/Cadance26-$5.dmg" "$T/Apps/Cadance26.app" "$4" "$5" "$T/stage"
  code=$?
  res=$(cat "$T/stage/result" 2>/dev/null)
  ver=$("$T/Apps/Cadance26.app/Contents/MacOS/Cadance26" 2>/dev/null)
  left=$(ls -A "$T/Apps" | tr '\n' ' ')
  if [ "$2" = ok ]; then
    check "$1: выход 0, итог ok" [ "$code" = 0 ] && [ "${res%% *}" = ok ]
    check "$1: новое на месте" [ "$ver" = new ]
    check "$1: dmg удалён" [ ! -e "$T/stage/Cadance26-$5.dmg" ]
  else
    check "$1: выход 1, итог fail ($res)" [ "$code" = 1 ] && [ "${res%% *}" = fail ]
    check "$1: прежнее на месте" [ "$ver" = old ]
    check "$1: причина «$6»" sh -c "grep -q '$6' '$T/stage/result'"
  fi
  check "$1: рядом ничего лишнего ($left)" [ "$left" = "Cadance26.app " ]
  check "$1: открыто снова" grep -q "Cadance26.app" "$T/opened"
}

mkdmg "$T/good.dmg" org.mc-ru.cadance26 45
GOOD=$(sha "$T/good.dmg")
run_case "обычное обновление" ok "$T/good.dmg" "$GOOD" 45
check "карантин снят только с копии и dmg" sh -c "! grep -v -e '/stage/Cadance26-45.dmg' -e '.Cadance26.app.new.' '$T/xattr'"
check "dmg отключён" [ "$(wc -l < "$T/attached")" = "$(wc -l < "$T/detached")" ]

run_case "sha256 не тот" fail "$T/good.dmg" "$(echo "$GOOD" | tr '0-9a-f' '1-9a-f0')" 45 "sha256"
run_case "не тот выпуск" fail "$T/good.dmg" "$GOOD" 46 "выпуск 45"
mkdmg "$T/alien.dmg" com.evil.app 45
run_case "чужой bundle id" fail "$T/alien.dmg" "$(sha "$T/alien.dmg")" 45 "чужое"
mkdmg "$T/bad.dmg" org.mc-ru.cadance26 45 badsig
run_case "подпись не сошлась" fail "$T/bad.dmg" "$(sha "$T/bad.dmg")" 45 "подпись"
check "dmg отключён и после ошибок" [ "$(wc -l < "$T/attached")" = "$(wc -l < "$T/detached")" ]

# не .app — сразу отказ
mkdir -p "$T/stage"
sh "$HERE/update.sh" 1 "$T/good.dmg" "$T/Apps" "$GOOD" 45 "$T/stage" >/dev/null 2>&1
check "путь не .app — отказ" [ $? = 1 ]

if [ $FAILS = 0 ]; then echo "update-test: всё верно"; else echo "update-test: ошибок $FAILS"; exit 1; fi
