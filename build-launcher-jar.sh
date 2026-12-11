#!/usr/bin/env bash
# Лаунчер одним jar-файлом (macOS, Windows, Linux): dist/MC189-Launcher.jar. Нужен JDK 9+ (javac --release 8).
set -euo pipefail
cd "$(dirname "$0")"
[ -f launcher/assets/mc189-loader.jar ] || ./build-loader.sh
OUT=launcher-jar/build
rm -rf "$OUT"; mkdir -p "$OUT/classes" dist
GSON=loader/lib/gson-2.2.4.jar
javac -nowarn -encoding UTF-8 --release 8 -cp "$GSON" -d "$OUT/classes" $(find launcher-jar/src -name '*.java')
(cd "$OUT/classes" && jar xf "../../../$GSON" com)
cp launcher/assets/mc189-loader.jar "$OUT/classes/mc189-loader.jar"
cp launcher/assets/retexture.txt "$OUT/classes/retexture.txt"
cp launcher/assets/modern_sounds.txt "$OUT/classes/modern_sounds.txt"
# оформление (картинки и шрифты Cadance) и номер выпуска для самообновления (publish_client.py ставит MC189_LAUNCHER_SEQ)
cp -r launcher-jar/res "$OUT/classes/res"
[ -n "${MC189_LAUNCHER_SEQ:-}" ] && printf %s "$MC189_LAUNCHER_SEQ" > "$OUT/classes/launcher_seq.txt" || true
jar --create --file dist/MC189-Launcher.jar --main-class mc189.launcher.Main -C "$OUT/classes" .
echo "Лаунчер-jar: dist/MC189-Launcher.jar"
