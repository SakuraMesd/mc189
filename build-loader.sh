#!/usr/bin/env bash
# Сборка загрузчика модов (loader/) для macOS/Linux — то же, что build-loader.ps1. Нужен JDK 9+.
set -euo pipefail
cd "$(dirname "$0")"
LIB=loader/lib; OUT=loader/build
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/example"
LWJGL=$LIB/lwjgl-2.9.4-nightly-20150209.jar
[ -f "$LWJGL" ] || curl -sSfo "$LWJGL" https://libraries.minecraft.net/org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar
CP="$LIB/asm-9.8.jar:$LIB/asm-tree-9.8.jar:$LIB/gson-2.2.4.jar:$LIB/log4j-api-2.0-beta9.jar:$LWJGL"
javac -nowarn -encoding UTF-8 --release 8 -cp "$CP" -d "$OUT/classes" $(find loader/src -name '*.java')
cp -R loader/res/. "$OUT/classes/"
jar --create --file launcher/assets/mc189-loader.jar -C "$OUT/classes" .
javac -nowarn -encoding UTF-8 --release 8 -cp "launcher/assets/mc189-loader.jar:$LWJGL" -d "$OUT/example" $(find mods/example/src -name '*.java')
cp mods/example/mod.json "$OUT/example/mod.json"
jar --create --file mods/example/example-mod.jar -C "$OUT/example" .
echo "loader: launcher/assets/mc189-loader.jar, пример: mods/example/example-mod.jar"
