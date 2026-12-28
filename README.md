# oldcast

Mirror and control the screen of **pre-5.0 Android** phones from your PC — like scrcpy, but for the
old devices scrcpy doesn't support (Android 1.6–4.4). No root, and nothing installed on the phone.

It captures the screen with Android's hidden screenshot call (or the raw framebuffer on the oldest
phones), sends JPEG / changed-region frames over adb, and sends your mouse and keyboard back as
touches and keys. Runs on **Windows, macOS and Linux**.

## Install

You need **adb** on your PATH (the Android platform-tools — scrcpy already ships one).
On Linux you also need Tk: `sudo apt install python3-tk` (or your distro's package).

Then, with Python 3.8+:

    pipx install oldcast          # or:  pip install --user oldcast
    pipx install .                # from a checkout

That puts an `oldcast` command on your PATH on every OS. Or use a standalone binary (below) that needs
nothing installed at all.

## Use

    oldcast                  mirror the connected phone
    oldcast -s SERIAL        pick one (see: adb devices)
    oldcast --mode fb        force the framebuffer (fastest on the oldest phones)
    oldcast --send changes   send only what changed (default on 16-bit screens)
    oldcast -m 400           scale down for more fps
    oldcast --bench 10       measure speed, no window

Mouse: left = touch, right = Back, middle = Home, wheel = scroll.
Keys: typing goes to the phone; Esc = Back, F1 = Menu, F2 = Home, F3 = Recents, F4 = Power (wakes it),
F5/F6 = volume, F12 = save a screenshot.

## Standalone binary (no Python needed)

Download builds from the [Releases page](https://github.com/laetuz/oldcast/releases). Every release has
single-file builds for Windows x64, macOS (one universal build for Apple Silicon and Intel) and Linux
x64. The normal build includes adb; the smaller `-lite` build uses adb from your PATH. Linux builds
target glibc 2.31, so they run on MX Linux 21 and newer.

PyInstaller can't cross-compile, so build on each OS you want a binary for:

    ./build-binary.sh            # macOS / Linux: one file dist/oldcast, host adb bundled
    LITE=1 ./build-binary.sh     # smaller, uses adb from the PATH

On Windows use `build-exe.sh` instead (it also copies adb's two DLLs). GitHub Actions builds and
releases all platforms from `.github/workflows/build.yml`.

## How it's built

`src/` is the ~12 KB Android helper (Java → `oldcast-server.jar` via `build.sh`). `embed-jar.py` bakes
that jar into `oldcast.py` as base64, so the Python side is a single self-contained file.
