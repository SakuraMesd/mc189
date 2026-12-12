#!/usr/bin/env bash
# Сборка загрузчика модов (loader/) для macOS/Linux — то же, что build-loader.ps1. Нужен JDK 9+.
set -euo pipefail
cd "$(dirname "$0")"
LIB=loader/lib; OUT=loader/build
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/example"
LWJGL=$LIB/lwjgl-2.9.4-nightly-20150209.jar
[ -f "$LWJGL" ] || curl -sSfo "$LWJGL" https://libraries.minecraft.net/org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar
# игра 1.8.9 и guava — только для сборки своих блоков (loader/src-mc, подклассы классов игры); в git не кладутся
MCJAR=$LIB/minecraft-1.8.9.jar; GUAVA=$LIB/guava-17.0.jar
[ -f "$MCJAR" ] || curl -sSfo "$MCJAR" https://launcher.mojang.com/v1/objects/3870888a6c3d349d3771a3e9d16c9bf5e076b908/client.jar
[ -f "$GUAVA" ] || curl -sSfo "$GUAVA" https://libraries.minecraft.net/com/google/guava/guava/17.0/guava-17.0.jar
CP="$LIB/asm-9.8.jar:$LIB/asm-tree-9.8.jar:$LIB/gson-2.2.4.jar:$LIB/log4j-api-2.0-beta9.jar:$LWJGL"
javac -nowarn -encoding UTF-8 --release 8 -cp "$CP" -d "$OUT/classes" $(find loader/src -name '*.java')
# src-mc — после загрузчика: видят mc189.loader.* (оружие)
javac -nowarn -encoding UTF-8 --release 8 -cp "$MCJAR:$GUAVA:$OUT/classes:$LWJGL:$LIB/gson-2.2.4.jar" -d "$OUT/classes" loader/src-mc/*.java
cp -R loader/res/. "$OUT/classes/"
# метка выпуска загрузчика (docs/CLIENT-UPDATES.md): коммит (+ правки) и время сборки
REV=$(git rev-parse --short=10 HEAD); [ -n "$(git status --porcelain -- loader)" ] && REV="$REV+"
printf '%s' "$REV-$(date -u +%Y%m%d%H%M)" > "$OUT/classes/mc189_build.txt"
# «одно окно» и режимы на 1.21.11 (docs/DUAL.md): два jar внутри загрузчика; LWJGL 3 — только для сборки
mkdir -p "$OUT/dual2" "$OUT/dual3" "$OUT/classes/mc189/dual" dual/lib
for m in lwjgl lwjgl-glfw lwjgl-opengl; do
  [ -f dual/lib/$m-3.3.3.jar ] || curl -sSfo dual/lib/$m-3.3.3.jar https://libraries.minecraft.net/org/lwjgl/$m/3.3.3/$m-3.3.3.jar
done
javac -nowarn -encoding UTF-8 --release 8 -cp "$LWJGL" -d "$OUT/dual2" $(find dual/api dual/lw2 -name '*.java')
cp -R dual/res/. "$OUT/dual2/"
javac -nowarn -encoding UTF-8 --release 21 -cp "dual/lib/lwjgl-3.3.3.jar:dual/lib/lwjgl-glfw-3.3.3.jar:dual/lib/lwjgl-opengl-3.3.3.jar:$LIB/asm-9.8.jar:$OUT/dual2" -d "$OUT/dual3" $(find dual/lw3 -name '*.java')
jar --create --file "$OUT/classes/mc189/dual/lw2.jar" -C "$OUT/dual2" .
jar --create --file "$OUT/classes/mc189/dual/lw3.jar" -C "$OUT/dual3" .
jar --create --file launcher/assets/mc189-loader.jar -C "$OUT/classes" .
javac -nowarn -encoding UTF-8 --release 8 -cp "launcher/assets/mc189-loader.jar:$LWJGL" -d "$OUT/example" $(find mods/example/src -name '*.java')
cp mods/example/mod.json "$OUT/example/mod.json"
jar --create --file mods/example/example-mod.jar -C "$OUT/example" .
echo "loader: launcher/assets/mc189-loader.jar, пример: mods/example/example-mod.jar"
