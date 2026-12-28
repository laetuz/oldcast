#!/usr/bin/env bash
# Builds a single oldcast.exe with the helper jar (and adb) inside, so `oldcast` works anywhere.
# Then copy it onto a folder on your PATH (e.g. ~/.local/bin) and type `oldcast`.
#
#   ./build-exe.sh          full, self-contained exe (adb bundled; ~21 MB)
#   LITE=1 ./build-exe.sh   lite exe (no adb, needs adb on the PATH; fits Discord's 20 MB)
#   UPX=/path/to/upxdir ./build-exe.sh   also shrink with UPX (or just put upx on PATH)
#   SKIP_JAR=1 ./build-exe.sh            reuse the checked-in helper jar (CI)
#
# Usage: run from Git Bash on Windows; needs Python + pip.
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1
export LOCALAPPDATA="${LOCALAPPDATA:-C:/Users/$USERNAME/AppData/Local}"

# Refresh the helper jar first unless the prebuilt one is being reused
if [ -z "${SKIP_JAR:-}" ]; then
    bash build.sh
fi

python -m pip install --quiet --upgrade -r requirements-build.txt

PT="${PLATFORM_TOOLS:-$(cygpath "$LOCALAPPDATA")/Android/Sdk/platform-tools}"
B=build-exe
rm -rf "$B"
mkdir "$B"
cp oldcast.py oldcast-server.jar "$B/"

NAME=oldcast
PI_ADB=()
if [ -n "${LITE:-}" ]; then
    # No adb inside: smaller exe, but the PC must already have adb on its PATH (scrcpy ships one)
    NAME=oldcast-lite
    echo "LITE build: adb is NOT bundled (the PC needs adb on its PATH)"
else
    # adb.exe needs its two DLLs beside it to talk to the phone over USB
    cp "$PT/adb.exe" "$PT/AdbWinApi.dll" "$PT/AdbWinUsbApi.dll" "$B/"
    PI_ADB=(--add-binary "adb.exe;." --add-binary "AdbWinApi.dll;." --add-binary "AdbWinUsbApi.dll;.")
fi

# Smaller still when UPX is available: put upx on the PATH, or set UPX to the folder holding upx.exe
PI_UPX=()
UPXBIN="$(command -v upx || true)"
[ -z "$UPXBIN" ] && [ -n "${UPX:-}" ] && UPXBIN="$UPX/upx.exe"
if [ -n "$UPXBIN" ] && [ -x "$UPXBIN" ]; then
    # vcruntime140.dll and python3.dll can corrupt under UPX, so leave those two alone
    PI_UPX=(--upx-dir "$(cygpath -w "$(dirname "$UPXBIN")")" --upx-exclude vcruntime140.dll --upx-exclude python3.dll)
    echo "Using UPX: $UPXBIN"
else
    echo "UPX not found; building without compression (bigger exe)"
fi

# --console so shell output (phone log, errors) still shows; the Tk window opens alongside, like scrcpy
( cd "$B" && python -m PyInstaller --onefile --console --name "$NAME" \
    "${PI_UPX[@]}" "${PI_ADB[@]}" \
    --add-data "oldcast-server.jar;." \
    --exclude-module numpy --exclude-module PIL.ImageQt \
    --hidden-import PIL._tkinter_finder \
    oldcast.py )

mkdir -p dist
cp "$B/dist/$NAME.exe" "dist/$NAME.exe"
echo "Built $(pwd)/dist/$NAME.exe"
