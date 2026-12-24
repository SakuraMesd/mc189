#!/usr/bin/env bash
# Cadance26 для macOS — родное приложение на Swift (port26/mac-app) поверх ядра на Rust (port26/launcher26, C API
# src/capi.rs). Одна команда на Mac:
#   bash tools/mac-app/build.sh
# Итог: dist/mac-app/Cadance26.app (Intel x86_64 + Apple Silicon arm64 в одном файле) и dist/mac-app/Cadance26.dmg
# (окно «перетащи в Программы»). Подпись — «для себя» (ad-hoc, без аккаунта разработчика Apple и без нотариата).
#
# Нужно: macOS 11+ с Xcode Command Line Tools (xcode-select --install), git, интернет на первый раз (rustup и crates).
# Rust ставится сам (rustup, только для этого пользователя), если его нет; цели x86_64/aarch64-apple-darwin — тоже.
#
# Переменные (необязательно):
#   CADANCE_BUILD=N        — номер выпуска (как у Windows, upd26::build): по нему ядро понимает, что вышло новее;
#   CADANCE26_LOADER=путь  — свой loader26.jar (рядом — папка lib) вшить в Cadance26.app/Contents/Resources/loader26;
#                            без него загрузчик берётся из подписанных выпусков mc-ru.org/upd26 (как у Windows);
#   ARCHS="x86_64 arm64"   — какие половины собрать (по умолчанию обе);
#   NO_DMG=1               — только .app.
set -euo pipefail
cd "$(dirname "$0")/../.."
ROOT=$(pwd)
[ "$(uname)" = Darwin ] || { echo "Этот скрипт — для macOS"; exit 1; }
xcrun --find swiftc >/dev/null 2>&1 || { echo "Нет swiftc: поставь Xcode Command Line Tools — xcode-select --install"; exit 1; }

CORE="$ROOT/port26/launcher26"
SRC="$ROOT/port26/mac-app"
OUT="$ROOT/dist/mac-app"
TGT="$ROOT/target/mac-app"
ARCHS=${ARCHS:-"x86_64 arm64"}
export MACOSX_DEPLOYMENT_TARGET=11.0
BUILD=${CADANCE_BUILD:-0}
export CADANCE_BUILD="$BUILD"

# ---------------------------------------------------------------- Rust
# нужен именно rustup (cargo +stable, цели x86_64/aarch64): cargo из Homebrew без rustup не подойдёт
if ! command -v rustup >/dev/null 2>&1; then
  [ -x "$HOME/.cargo/bin/rustup" ] || curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal --default-toolchain stable
  # shellcheck disable=SC1091
  . "$HOME/.cargo/env"
fi
# port26/rust-toolchain.toml просит ночной Rust (для azalea); лаунчеру хватает стабильного — как на Windows (+stable)
rustup toolchain install stable --profile minimal >/dev/null 2>&1 || true
SDK=$(xcrun --sdk macosx --show-sdk-path)
SWIFT_LIBS=()
BINS=()
for A in $ARCHS; do
  case "$A" in
    x86_64) RT=x86_64-apple-darwin ;;
    arm64) RT=aarch64-apple-darwin ;;
    *) echo "неизвестная архитектура $A"; exit 1 ;;
  esac
  rustup target add --toolchain stable "$RT" >/dev/null
  echo "== ядро cadance_core ($RT)"
  # только ядро (без окна egui): staticlib libcadance_core.a; native-static-libs — что ему нужно от системы
  NOTE=$(cd "$CORE" && cargo +stable rustc --release --locked --lib --no-default-features --target "$RT" \
          --target-dir "$TGT/rust" --crate-type staticlib -- --print native-static-libs 2>&1 | tee /dev/stderr | \
          sed -n 's/.*native-static-libs: //p' | tail -1)
  LIB="$TGT/rust/$RT/release/libcadance_core.a"
  [ -f "$LIB" ] || { echo "нет $LIB"; exit 1; }
  # запасной список, если cargo не напечатал (уже собрано): то, что зовут keyring, rustls-native-certs и std
  [ -n "$NOTE" ] || NOTE="-framework Security -framework CoreFoundation -liconv -lSystem -lc -lm"
  read -r -a SYS <<< "$NOTE"

  echo "== окно Swift ($A)"
  mkdir -p "$TGT/$A"
  xcrun swiftc -O -whole-module-optimization \
    -target "$A-apple-macos11.0" -sdk "$SDK" \
    -I "$SRC/core" -L "$(dirname "$LIB")" \
    -module-name Cadance26 \
    "$SRC"/Sources/*.swift \
    -framework AppKit -framework CoreText -framework CoreImage -framework QuartzCore -framework Security -framework SystemConfiguration \
    "${SYS[@]}" \
    -o "$TGT/$A/Cadance26"
  BINS+=("$TGT/$A/Cadance26")
done

# ---------------------------------------------------------------- Cadance26.app
APP="$OUT/Cadance26.app"
rm -rf "$OUT" && mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
if [ ${#BINS[@]} -gt 1 ]; then
  lipo -create "${BINS[@]}" -output "$APP/Contents/MacOS/Cadance26"
else
  cp "${BINS[0]}" "$APP/Contents/MacOS/Cadance26"
fi
lipo -info "$APP/Contents/MacOS/Cadance26"

# картинки и шрифт окна — те же файлы, что у Windows (port26/launcher26/assets/ui)
cp -R "$CORE/assets/ui" "$APP/Contents/Resources/ui"

# свой загрузчик (необязательно): loader26.jar + lib/
if [ -n "${CADANCE26_LOADER:-}" ]; then
  [ -f "$CADANCE26_LOADER" ] && [ -d "$(dirname "$CADANCE26_LOADER")/lib" ] || { echo "CADANCE26_LOADER: нужен loader26.jar и папка lib рядом"; exit 1; }
  mkdir -p "$APP/Contents/Resources/loader26"
  cp "$CADANCE26_LOADER" "$APP/Contents/Resources/loader26/loader26.jar"
  cp -R "$(dirname "$CADANCE26_LOADER")/lib" "$APP/Contents/Resources/loader26/lib"
fi

# значок: icons/icon.png (256×256) → icns (sips + iconutil есть в каждом macOS)
ICONSET="$OUT/Cadance26.iconset"; mkdir -p "$ICONSET"
for s in 16 32 128 256 512; do
  sips -z $s $s "$CORE/icons/icon.png" --out "$ICONSET/icon_${s}x${s}.png" >/dev/null
  d=$((s*2)); sips -z $d $d "$CORE/icons/icon.png" --out "$ICONSET/icon_${s}x${s}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/Cadance26.icns" && rm -rf "$ICONSET"

VER=$BUILD
[ "$VER" != 0 ] || VER=$(git log -1 --format=%ct 2>/dev/null || date +%s)
sed "s/@BUILD@/$VER/g" "$SRC/Info.plist" > "$APP/Contents/Info.plist"
plutil -lint "$APP/Contents/Info.plist" >/dev/null
printf 'APPL????' > "$APP/Contents/PkgInfo"

# подпись «для себя»: без неё arm64 вообще не запустит бинарник; Gatekeeper всё равно спросит при первом запуске
codesign --force --deep --sign - --timestamp=none "$APP"
codesign --verify --deep --strict "$APP" && echo "== подпись на месте (ad-hoc)"

# ---------------------------------------------------------------- Cadance26.dmg
if [ "${NO_DMG:-0}" != 1 ]; then
  STAGE="$OUT/dmg"; rm -rf "$STAGE"; mkdir -p "$STAGE"
  cp -R "$APP" "$STAGE/"
  ln -s /Applications "$STAGE/Программы"
  DMG="$OUT/Cadance26.dmg"
  RW="$OUT/rw.dmg"
  hdiutil create -volname "Cadance" -srcfolder "$STAGE" -fs HFS+ -format UDRW -ov "$RW" >/dev/null
  # раскладка окна «перетащи в Программы»: значки рядом, крупно (Finder через AppleScript; не вышло — просто окно)
  MNT=$(hdiutil attach -readwrite -noverify -noautoopen "$RW" | sed -n 's|.*\(/Volumes/.*\)$|\1|p' | tail -1)
  if [ -n "$MNT" ]; then
    osascript <<OSA >/dev/null 2>&1 || echo "раскладка окна dmg не задана (нет доступа к Finder) — dmg всё равно рабочий"
tell application "Finder"
  tell disk "$(basename "$MNT")"
    open
    set current view of container window to icon view
    set toolbar visible of container window to false
    set statusbar visible of container window to false
    set the bounds of container window to {200, 120, 760, 460}
    set opts to the icon view options of container window
    set arrangement of opts to not arranged
    set icon size of opts to 128
    set position of item "Cadance26.app" of container window to {150, 170}
    set position of item "Программы" of container window to {410, 170}
    close
  end tell
end tell
OSA
    sync
    # «Resource busy» бывает у Spotlight/Finder сразу после записи — несколько попыток, потом -force
    sync; ok=0
    for i in 1 2 3 4 5; do
      if hdiutil detach "$MNT" >/dev/null 2>&1 || hdiutil detach -force "$MNT" >/dev/null 2>&1; then ok=1; break; fi
      sleep 2
    done
    [ "$ok" = 1 ] || { echo "не удалось отключить $MNT"; exit 1; }
  fi
  rm -f "$DMG"
  hdiutil convert "$RW" -format UDZO -imagekey zlib-level=9 -o "$DMG" >/dev/null
  rm -f "$RW"; rm -rf "$STAGE"
  codesign --force --sign - "$DMG" >/dev/null 2>&1 || true
  echo "== готово: $DMG ($(du -h "$DMG" | cut -f1)), sha256 $(shasum -a 256 "$DMG" | cut -d' ' -f1)"
fi
echo "== приложение: $APP"
echo "Первый запуск у игрока: правой кнопкой по Cadance → «Открыть» (подпись «для себя», без нотариата Apple)."
