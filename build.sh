#!/usr/bin/env bash
# Builds oldcast-server.jar, the helper oldcast.py runs on the phone: javac -> d8.
# Usage: ./build.sh   (run from Git Bash; needs Android SDK + a JDK on PATH)
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS:-30.0.3}"
JAR="$SDK/platforms/android-26/android.jar"
D8="$BT/d8"; [ -f "$D8.bat" ] && D8="$D8.bat"
win() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }

rm -rf build && mkdir -p build/classes build/dex
javac -source 8 -target 8 -encoding UTF-8 -bootclasspath "$(win "$JAR")" \
    -d build/classes $(find src -name '*.java')
"$D8" --min-api 4 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar cf ../../oldcast-server.jar classes.dex)
echo "Built $(pwd)/oldcast-server.jar"
