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
# «одно окно» и режимы на 26.3 (docs/DUAL.md): окно на SDL, 26.3 через Fabric с нашим модом — три jar внутри загрузчика
mkdir -p "$OUT/dual2" "$OUT/dual3" "$OUT/dualmod" "$OUT/classes/mc189/dual" dual/lib
D=dual/lib
get() { [ -f "$D/$1" ] || curl -sSfo "$D/$1" "$2"; }
get lwjgl-3.4.3.jar https://libraries.minecraft.net/org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar
get lwjgl-sdl-3.4.3.jar https://libraries.minecraft.net/org/lwjgl/lwjgl-sdl/3.4.3/lwjgl-sdl-3.4.3.jar
get lwjgl-opengl-3.4.3.jar https://libraries.minecraft.net/org/lwjgl/lwjgl-opengl/3.4.3/lwjgl-opengl-3.4.3.jar
get fabric-loader-0.20.1.jar https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar
get fabric-api-0.168.0.jar https://cdn.modrinth.com/data/P7dR8mSH/versions/MkVuWdxf/fabric-api-0.168.0%2B26.3.jar
get netty-buffer-4.2.16.jar https://libraries.minecraft.net/io/netty/netty-buffer/4.2.16.Final/netty-buffer-4.2.16.Final.jar
get netty-common-4.2.16.jar https://libraries.minecraft.net/io/netty/netty-common/4.2.16.Final/netty-common-4.2.16.Final.jar
get minecraft-26.3.jar https://piston-data.mojang.com/v1/objects/e877b6a07acd633fb3bb475002175cec036e7b87/client.jar
get sponge-mixin-0.17.5+mixin.0.8.7.jar https://maven.fabricmc.net/net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar
# Fabric API — набор jar внутри jar: для javac достать вложенные (модули режима на 26.3, docs/MODULES26.md)
[ -d "$D/fapi/META-INF/jars" ] || (mkdir -p "$D/fapi" && cd "$D/fapi" && jar xf ../fabric-api-0.168.0.jar META-INF/jars)
FA="$D/fapi/META-INF/jars/*:$D/fabric-loader-0.20.1.jar:$D/netty-buffer-4.2.16.jar:$D/netty-common-4.2.16.jar:loader/lib/gson-2.2.4.jar"
L3="$D/lwjgl-3.4.3.jar:$D/lwjgl-sdl-3.4.3.jar:$D/lwjgl-opengl-3.4.3.jar"
javac -nowarn -encoding UTF-8 --release 8 -cp "$LWJGL" -d "$OUT/dual2" $(find dual/api dual/lw2 -name '*.java')
cp -R dual/res/. "$OUT/dual2/"
cp launcher-jar/res/fonts/Monocraft* "$OUT/dual2/mc189/dual/" # шрифт заставки и его лицензия
javac -nowarn -encoding UTF-8 --release 21 -cp "$L3:$OUT/dual2" -d "$OUT/dual3" $(find dual/lw3 -name '*.java')
javac -nowarn -encoding UTF-8 --release 25 -proc:none -cp "$D/minecraft-26.3.jar:$D/sponge-mixin-0.17.5+mixin.0.8.7.jar:$L3:$OUT/dual3:$FA" -d "$OUT/dualmod" $(find dual/mod/src -name '*.java')
cp -R dual/mod/res/. "$OUT/dualmod/"
cp dual/mods.json "$OUT/classes/mc189/dual/mods.json" # моды Fabric (tools/dual_mods.py или dual_pack.py)
[ -f dual/config.zip ] && cp dual/config.zip "$OUT/classes/mc189/dual/config.zip" # их настройки
jar --create --file "$OUT/classes/mc189/dual/lw2.jar" -C "$OUT/dual2" .
jar --create --file "$OUT/classes/mc189/dual/lw3.jar" -C "$OUT/dual3" .
jar --create --file "$OUT/classes/mc189/dual/honoka-dual.jar" -C "$OUT/dualmod" .
jar --create --file launcher/assets/mc189-loader.jar --manifest loader/manifest.txt -C "$OUT/classes" .
javac -nowarn -encoding UTF-8 --release 8 -cp "launcher/assets/mc189-loader.jar:$LWJGL" -d "$OUT/example" $(find mods/example/src -name '*.java')
cp mods/example/mod.json "$OUT/example/mod.json"
jar --create --file mods/example/example-mod.jar -C "$OUT/example" .
echo "loader: launcher/assets/mc189-loader.jar, пример: mods/example/example-mod.jar"
