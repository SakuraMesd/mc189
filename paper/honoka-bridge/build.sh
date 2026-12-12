#!/usr/bin/env bash
# Сборка плагина HonokaBridge без Maven (Mac/Linux). Нужен JDK 25+ в PATH и curl.
#   ./build.sh            — скачать недостающие jar в lib/, собрать build/HonokaBridge.jar и прогнать самотест
#   ./build.sh --no-test  — без самотеста
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
LIB="$ROOT/lib"
BUILD="$ROOT/build"
REPO="https://repo.papermc.io/repository/maven-public"
mkdir -p "$LIB"

get_lib() { # имя url
    [ -f "$LIB/$1" ] && return 0
    echo "Качаю $1"
    curl -fsSL -o "$LIB/$1.part" "$2"
    mv -f "$LIB/$1.part" "$LIB/$1"
}

# paper-api: последняя стабильная сборка 26.3 (у 26.x версии вида 26.3.build.N-stable, не SNAPSHOT;
# точная версия — в lib/paper-api.version). При смене версии удалить lib/, чтобы скачалось заново.
MC=26.3
# lib/ от другой версии (например, 1.21.11) — выкидываем целиком, иначе останутся старые jar зависимостей
if [ -d "$LIB" ] && ! grep -q "^$MC\.build\." "$LIB/paper-api.version" 2>/dev/null && ls "$LIB"/*.jar >/dev/null 2>&1; then
    echo "lib/ от другой версии Paper — качаю заново"
    rm -f "$LIB"/*.jar "$LIB/paper-api.version"
fi
if [ ! -f "$LIB/paper-api.jar" ]; then
    BASE="$REPO/io/papermc/paper/paper-api"
    N="$(curl -fsSL "$BASE/maven-metadata.xml" | sed -n "s:.*<version>$MC\.build\.\([0-9]*\)-stable</version>.*:\1:p" | sort -n | tail -1)"
    [ -n "$N" ] || { echo "Не нашёл paper-api $MC в $BASE"; exit 1; }
    VER="$MC.build.$N-stable"
    get_lib paper-api.jar "$BASE/$VER/paper-api-$VER.jar"
    echo "$VER" > "$LIB/paper-api.version"
fi
# Зависимости paper-api, без которых не проходит javac (версии — из pom paper-api 26.3 и adventure 5.2.0)
get_lib adventure-api.jar   "$REPO/net/kyori/adventure-api/5.2.0/adventure-api-5.2.0.jar"
get_lib adventure-key.jar   "$REPO/net/kyori/adventure-key/5.2.0/adventure-key-5.2.0.jar"
get_lib bungeecord-chat.jar "$REPO/net/md-5/bungeecord-chat/1.21-R0.2-deprecated%2Bbuild.21/bungeecord-chat-1.21-R0.2-deprecated%2Bbuild.21.jar"
get_lib annotations.jar     "$REPO/org/jetbrains/annotations/26.1.0/annotations-26.1.0.jar"
get_lib jspecify.jar        "$REPO/org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar"

CP="$(ls "$LIB"/*.jar | tr '\n' ':')"
rm -rf "$BUILD/classes" "$BUILD/test-classes"
mkdir -p "$BUILD/classes" "$BUILD/test-classes"

echo "Компилирую"
find "$ROOT/src/main/java" -name '*.java' > "$BUILD/sources.txt"
javac --release 25 -encoding UTF-8 -Xlint:all -cp "$CP" -d "$BUILD/classes" @"$BUILD/sources.txt"
cp -R "$ROOT/src/main/resources/." "$BUILD/classes/"
rm -f "$BUILD/HonokaBridge.jar"
jar --create --file "$BUILD/HonokaBridge.jar" --manifest "$ROOT/src/manifest.txt" -C "$BUILD/classes" .
echo "Готово: $BUILD/HonokaBridge.jar"

if [ "${1:-}" != "--no-test" ]; then
    find "$ROOT/src/test/java" -name '*.java' > "$BUILD/test-sources.txt"
    javac --release 25 -encoding UTF-8 -cp "$BUILD/classes" -d "$BUILD/test-classes" @"$BUILD/test-sources.txt"
    java -cp "$BUILD/classes:$BUILD/test-classes" ink.hoka.bridge.TicketSelfTest
fi
