#!/usr/bin/env bash
# Builds a single-file `oldcast` binary for THIS OS with PyInstaller. Run it on each OS you want a
# binary for (PyInstaller can't cross-compile). The helper jar is embedded in oldcast.py, so only
# adb is optional.
#   ./build-binary.sh          bundle this OS's adb if found (self-contained)
#   LITE=1 ./build-binary.sh   don't bundle adb (smaller; the PC needs adb on its PATH)
# On Windows, build-exe.sh is better (it also copies adb's two USB DLLs).
set -euo pipefail
cd "$(dirname "$0")"

python -m pip install --quiet --upgrade -r requirements-build.txt

# PyInstaller's --add-binary separator is ';' on Windows, ':' elsewhere
SEP=":"; case "${OSTYPE:-}" in msys*|cygwin*|win*) SEP=";";; esac
ADD=()
if [ -z "${LITE:-}" ]; then
    ADBPATH="$(command -v adb || true)"
    if [ -n "$ADBPATH" ]; then
        ADD=(--add-binary "$ADBPATH$SEP.")
        echo "bundling adb from $ADBPATH"
    else
        echo "no adb found; building lite (the PC will need adb on its PATH)"
    fi
fi

# macOS only: TARGET_ARCH=universal2 builds a fat binary (needs a universal2 Python and libraries)
TARGET=()
if [ -n "${TARGET_ARCH:-}" ]; then
    TARGET=(--target-arch "$TARGET_ARCH")
fi

# ${ADD[@]+...} so an empty array is safe under set -u on old bash (macOS ships 3.2)
python -m PyInstaller --onefile --console --name oldcast ${ADD[@]+"${ADD[@]}"} \
    ${TARGET[@]+"${TARGET[@]}"} --hidden-import PIL._tkinter_finder oldcast.py

echo "Built $(pwd)/dist/oldcast (oldcast.exe on Windows)"
