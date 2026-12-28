#!/usr/bin/env python3
"""oldcast: shows and controls the screen of old Androids (before 5.0) on the PC, without root or an app.

    oldcast                mirror the connected device
    oldcast -s SERIAL      pick a device (see: adb devices)
    oldcast -m 400         smaller picture, more frames
    oldcast --mode fb      read the framebuffer instead of taking screenshots
    oldcast --bench 10     no window, just measure for 10 seconds

Mouse: left = touch, right = Back, middle = Home, wheel = scroll.
Keys: typing goes to the phone, Esc = Back, F1 = Menu, F2 = Home, F3 = Recents, F4 = Power,
F5/F6 = volume down/up, F12 = save a screenshot in the current folder.

Runs on Windows, macOS and Linux. Needs adb on the PATH (a standalone build bundles it). Use scrcpy for 5.0+.
Tried on Android 1.6 and 4.1. If the picture stands still, the phone may be asleep: F4 wakes it.
"""
import argparse
import base64
import hashlib
import io
import os
import queue
import secrets
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import tkinter as tk

from PIL import Image, ImageTk

HERE = os.path.dirname(os.path.abspath(__file__))


def resource_path(name):
    """A bundled file: beside the script normally, or inside the PyInstaller binary when frozen."""
    return os.path.join(getattr(sys, "_MEIPASS", HERE), name)


# adb bundled beside a standalone build wins over one on the PATH; else "adb" from the PATH (every OS).
_ADB_NAME = "adb.exe" if os.name == "nt" else "adb"
ADB = resource_path(_ADB_NAME) if os.path.exists(resource_path(_ADB_NAME)) else "adb"
# Screenshots (F12) land where the user launched us, not in a frozen build's temporary unpack folder
SAVE_DIR = os.getcwd()
REMOTE = "/data/local/tmp/"

# The helper jar (~12 KB) is embedded as base64 so this stays one file that pip installs on any OS.
# A real oldcast-server.jar beside the script wins (for development); embed-jar.py refreshes the blob.
SERVER_B64 = """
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
"""  # @@JAR@@


def server_jar():
    """The helper jar's bytes: a real jar beside us if present, else the embedded copy."""
    beside = resource_path("oldcast-server.jar")
    if os.path.exists(beside):
        with open(beside, "rb") as f:
            return f.read()
    if not SERVER_B64:
        raise DeviceError("No helper jar: build it with build.sh, or embed it with embed-jar.py.")
    return base64.b64decode(SERVER_B64)
HEADER = struct.Struct(">IHHBBHH")
REGION = struct.Struct(">BHHI")
# Turning the panel's picture upright, by Surface.ROTATION_*
UPRIGHT = {1: Image.Transpose.ROTATE_90, 2: Image.Transpose.ROTATE_180, 3: Image.Transpose.ROTATE_270}
DOWN, UP, MOVE = 0, 1, 2


class DeviceError(Exception):
    pass


class Device:
    def __init__(self, args):
        """Starts the helper on the phone and connects to it; raises DeviceError if that fails"""
        self.adb = [ADB] + (["-s", args.serial] if args.serial else [])
        self.lock = threading.Lock()
        self.process = self.sock = self.port = None
        self.log = []

        sdk = self.shell("getprop ro.build.version.sdk")
        self.name = self.shell("getprop ro.product.model") or "Android"
        if not sdk.isdigit():
            raise DeviceError("No device found. Connect one, or pick it with -s SERIAL (see: adb devices).")
        args.serial = args.serial or self.run("get-serialno")  # the same one again when reconnecting
        if int(sdk) >= 21:
            print("This device has Android 5.0 or newer: scrcpy will work better.")

        # Several copies can run at once, so each gets its own socket
        self.socket_name = "oldcast-" + secrets.token_hex(4)
        helper = self._install()
        # dalvikvm needs a folder it may write its optimised code to
        command = (
            "mkdir /data/local/tmp/dalvik-cache 2>/dev/null; "
            f"ANDROID_DATA=/data/local/tmp CLASSPATH={helper} exec app_process /system/bin com.ntvdm.oldcast.Server "
            f"{args.mode} {args.max_height} {args.quality} {args.fb_format} {int(args.bench > 0)} {self.socket_name} {args.send}"
        )
        self.process = subprocess.Popen(self.adb + ["shell", command], stdin=subprocess.DEVNULL,
                                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        ready = threading.Event()
        threading.Thread(target=self._read_log, args=(ready,), daemon=True).start()
        if not ready.wait(20) or not self.log or not self.log[-1].startswith("ready"):
            self.close()
            raise DeviceError("The helper didn't start on the phone:\n" + "\n".join(self.log))

        self.port = int(self.run("forward", "tcp:0", "localabstract:" + self.socket_name) or 0) or self._forward_fixed()
        try:
            self.sock = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        except OSError:
            self.close()
            raise
        self.sock.settimeout(None)
        self.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

    def _install(self):
        """Copies the helper to the phone if this version isn't there yet, and returns its path. An existing
        file is never overwritten: another copy may be running from it, and would crash."""
        data = server_jar()
        name = f"oldcast-server-{hashlib.sha256(data).hexdigest()[:8]}.jar"
        if name not in self.shell("ls " + REMOTE).split():
            jar = tempfile.NamedTemporaryFile(prefix="oldcast-", suffix=".jar", delete=False)
            try:
                jar.write(data)
                jar.close()
                partial = f"{REMOTE}{self.socket_name}.part"
                self.run("push", jar.name, partial)
                self.shell(f"mv {partial} {REMOTE}{name}")
            finally:
                os.unlink(jar.name)
        return REMOTE + name

    def _forward_fixed(self):
        """For adb versions that can't pick a free port themselves"""
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            port = s.getsockname()[1]
        self.run("forward", f"tcp:{port}", "localabstract:" + self.socket_name)
        return port

    def _read_log(self, ready):
        for line in self.process.stdout:
            line = line.decode("utf-8", "replace").strip()
            if line:
                print("[phone]", line)
                self.log.append(line)
            if line.startswith("ready"):
                ready.set()
        ready.set()

    def run(self, *command):
        result = subprocess.run(self.adb + list(command), capture_output=True, text=True, timeout=30)
        if result.returncode and command[0] == "push":
            raise DeviceError(result.stderr.strip() or "adb push failed")
        return result.stdout.strip()

    def shell(self, command):
        return self.run("shell", command)

    def _receive(self, size):
        data = bytearray(size)
        view = memoryview(data)
        while view:
            n = self.sock.recv_into(view)
            if not n:
                raise ConnectionError("the phone closed the connection")
            view = view[n:]
        return data

    @staticmethod
    def _decode(data, h, flags):
        """Turns raw pixels or a JPEG into an RGB picture"""
        if flags & 2:
            line = len(data) // h
            if flags & 4:
                return Image.frombytes("RGB", (line // 2, h), bytes(data), "raw", "BGR;16", line)
            return Image.frombytes("RGB", (line // 4, h), bytes(data), "raw", "BGRX" if flags & 1 else "RGBX", line)
        image = Image.open(io.BytesIO(data)).convert("RGB")
        if flags & 1:
            r, g, b = image.split()
            image = Image.merge("RGB", (b, g, r))
        return image

    def _apply(self, panel, data, flags):
        """Draws the changed regions into the panel's picture (padding at the right is cut off)"""
        at = 0
        while at < len(data):
            kind, y, h, size = REGION.unpack_from(data, at)
            at += REGION.size
            panel.paste(self._decode(data[at:at + size], h, flags & 5 | (0 if kind else 2)), (0, y))
            at += size

    def frames(self):
        """Yields (upright picture, bytes sent, grab ms, compress ms)"""
        panel = None  # what the phone shows, when it only sends changes
        while True:
            size, w, h, rotation, flags, grab, compress = HEADER.unpack(self._receive(HEADER.size))
            data = self._receive(size)
            self.send(b"A")
            try:
                if flags & 8:
                    if panel is None:
                        panel = Image.new("RGB", (w, h))
                    self._apply(panel, data, flags)
                    image = panel.copy()
                else:
                    image = self._decode(data, h, flags)
            except (OSError, ValueError) as e:
                print("Skipped a broken frame:", e)
                continue
            if image.size != (w, h):  # padded framebuffer lines
                image = image.crop((0, 0, w, h))
            if rotation in UPRIGHT:
                image = image.transpose(UPRIGHT[rotation])
            yield image, size, grab, compress

    def send(self, message):
        with self.lock:
            self.sock.sendall(message)

    def touch(self, action, x, y):
        """x and y from 0 to 1"""
        x, y = (min(65535, max(0, int(v * 65536))) for v in (x, y))
        self.send(struct.pack(">cBHH", b"T", action, x, y))

    def key(self, code, shift=False):
        self.send(struct.pack(">cHH", b"K", code, 0x41 if shift else 0))

    def close(self):
        if self.sock:
            self.sock.close()  # the helper quits by itself when this ends
        if self.port:
            try:
                self.run("forward", "--remove", f"tcp:{self.port}")
            except subprocess.TimeoutExpired:
                pass
        if self.process:
            try:
                self.process.wait(2)
            except subprocess.TimeoutExpired:
                self.process.kill()


def bench(device, seconds, save):
    times, sizes, grabs, compresses = [], [], [], []
    image = None
    for image, size, grab, compress in device.frames():
        times.append(time.perf_counter())
        sizes.append(size)
        grabs.append(grab)
        compresses.append(compress)
        if times[-1] - times[0] >= seconds:
            break
    n = len(times) - 1
    fps = n / (times[-1] - times[0])
    print(f"{fps:.1f} fps at {image.width}x{image.height}: grab {sum(grabs) / len(grabs):.0f} ms, "
          f"pack {sum(compresses) / len(compresses):.0f} ms, {sum(sizes) / len(sizes) / 1024:.0f} KB per frame, "
          f"{sum(sizes) / (times[-1] - times[0]) / 1e6:.1f} MB/s")
    if save:
        image.save(save)


# Android key codes
BACK, HOME, MENU, RECENTS, POWER, VOLUME_DOWN, VOLUME_UP = 4, 3, 82, 187, 26, 25, 24
SPECIAL = {"Escape": BACK, "F1": MENU, "F2": HOME, "F3": RECENTS, "F4": POWER, "F5": VOLUME_DOWN, "F6": VOLUME_UP,
           "BackSpace": 67, "Return": 66, "KP_Enter": 66, "Tab": 61, "Up": 19, "Down": 20, "Left": 21, "Right": 22}
# Characters as (key code, shift), on Android's built-in virtual keyboard
CHARS = {" ": (62, 0), ",": (55, 0), ".": (56, 0), "-": (69, 0), "_": (69, 1), "=": (70, 0), "+": (70, 1), "/": (76, 0),
         "?": (76, 1), ";": (74, 0), ":": (74, 1), "'": (75, 0), '"': (75, 1), "@": (77, 0), "#": (18, 0), "*": (17, 0),
         "!": (8, 1), "$": (11, 1), "%": (12, 1), "&": (14, 1), "(": (16, 1), ")": (7, 1)}
CHARS.update({chr(ord("a") + i): (29 + i, 0) for i in range(26)})
CHARS.update({chr(ord("A") + i): (29 + i, 1) for i in range(26)})
CHARS.update({str(i): (7 + i, 0) for i in range(10)})


class Window:
    def __init__(self, device, args):
        self.device = device
        self.args = args
        self.latest = queue.Queue(maxsize=1)
        self.image = self.photo = None
        self.area = (0, 0, 1, 1)  # where the picture is inside the window
        self.arrived = []
        self.problem = None  # shown over the picture while there is no connection
        self.closing = False

        if sys.platform == "win32":
            # Otherwise Windows scales the whole window up and blurs it
            import ctypes
            ctypes.windll.user32.SetProcessDPIAware()
        self.root = tk.Tk()
        self.root.title(device.name)
        self.root.protocol("WM_DELETE_WINDOW", self.close)
        self.timer = None
        self.canvas = tk.Canvas(self.root, bg="black", highlightthickness=0)
        self.canvas.pack(fill="both", expand=True)
        self.item = self.canvas.create_image(0, 0, anchor="center")
        self.message = self.canvas.create_text(0, 0, fill="white", justify="center", font="TkDefaultFont")
        self.shape = None

        c = self.canvas
        c.bind("<ButtonPress-1>", lambda e: self.touch(DOWN, e))
        c.bind("<B1-Motion>", lambda e: self.touch(MOVE, e))
        c.bind("<ButtonRelease-1>", lambda e: self.touch(UP, e))
        c.bind("<Button-2>", lambda e: self.key(HOME))
        c.bind("<Button-3>", lambda e: self.key(BACK))
        c.bind("<MouseWheel>", self.wheel)  # Windows and macOS
        c.bind("<Button-4>", self.wheel)    # Linux wheel up
        c.bind("<Button-5>", self.wheel)    # Linux wheel down
        c.bind("<Configure>", lambda e: self.draw())
        self.root.bind("<Key>", self.typed)
        self.root.bind("<<Frame>>", lambda e: self.show())

        threading.Thread(target=self.receive, daemon=True).start()
        self.timer = self.root.after(100, self.update)

    def close(self):
        self.closing = True
        self.root.after_cancel(self.timer)
        self.root.destroy()

    def receive(self):
        """Runs in its own thread for as long as the window is open"""
        while not self.closing:
            try:
                for image, *_ in self.device.frames():
                    self.arrived.append(time.perf_counter())
                    try:
                        self.latest.get_nowait()  # the window is behind: drop the older frame
                    except queue.Empty:
                        pass
                    self.latest.put(image)
                    try:
                        self.root.event_generate("<<Frame>>", when="tail")  # draws it right away
                    except (RuntimeError, tk.TclError):
                        pass  # the window is opening or closing; update() catches up
            except (OSError, ValueError) as e:
                if not self.closing:
                    self.reconnect(e)

    def reconnect(self, error):
        said = [line for line in self.device.log if not line.startswith("ready")]
        self.problem = "Connection lost, reconnecting..."
        print(time.strftime("%H:%M:%S"), "Connection lost:", error, *(["| phone said:"] + said[-5:] if said else []))
        self.device.close()
        while not self.closing:
            try:
                device = Device(self.args)
            except (DeviceError, OSError, subprocess.SubprocessError):
                time.sleep(2)
            else:
                self.device = device
                self.problem = None
                print(time.strftime("%H:%M:%S"), "Connected again")
                return

    def show(self):
        """Draws the newest picture, if it isn't on screen yet"""
        try:
            self.image = self.latest.get_nowait()
        except queue.Empty:
            pass
        else:
            if self.image.size != self.shape:
                self.fit_window()
            self.draw()

    def update(self):
        """Everything besides the pictures: message, frame rate, and frames whose event got lost"""
        self.show()
        self.canvas.coords(self.message, self.canvas.winfo_width() / 2, self.canvas.winfo_height() / 2)
        self.canvas.itemconfig(self.message, text=self.problem or "")
        self.canvas.itemconfig(self.item, state="hidden" if self.problem else "normal")
        now = time.perf_counter()
        self.arrived = [t for t in self.arrived if now - t < 1]
        self.root.title(f"{self.device.name} - {len(self.arrived)} fps")
        self.timer = self.root.after(100, self.update)

    def fit_window(self):
        """New picture size (first frame or phone turned): match the window to it, within the PC's screen"""
        self.shape = w, h = self.image.size
        scale = min(1, (self.root.winfo_screenheight() - 120) / h, (self.root.winfo_screenwidth() - 40) / w)
        self.root.geometry(f"{round(w * scale)}x{round(h * scale)}")

    def draw(self):
        if not self.image:
            return
        cw, ch = self.canvas.winfo_width(), self.canvas.winfo_height()
        iw, ih = self.image.size
        scale = min(cw / iw, ch / ih)
        w, h = max(1, round(iw * scale)), max(1, round(ih * scale))
        shown = self.image if (w, h) == (iw, ih) else self.image.resize((w, h), Image.Resampling.BILINEAR)
        self.area = ((cw - w) / 2, (ch - h) / 2, w, h)
        self.photo = ImageTk.PhotoImage(shown)
        self.canvas.coords(self.item, cw / 2, ch / 2)
        self.canvas.itemconfig(self.item, image=self.photo)

    def send(self, action, *args):
        """action is a Device method's name; input is dropped while there is no connection"""
        if self.problem:
            return
        try:
            getattr(self.device, action)(*args)
        except OSError:
            pass  # the receiving side notices too and reconnects

    def position(self, event):
        x, y, w, h = self.area
        return (event.x - x) / w, (event.y - y) / h

    def touch(self, action, event):
        self.send("touch", action, *self.position(event))

    def wheel(self, event):
        """A short swipe under the mouse"""
        x, y = self.position(event)
        # Windows/macOS report direction in event.delta; Linux as button 4 (up) / 5 (down)
        up = getattr(event, "num", 0) == 4 or event.delta > 0
        step = 0.05 if up else -0.05
        self.send("touch", DOWN, x, y)
        for i in range(1, 5):
            self.root.after(i * 12, self.send, "touch", MOVE, x, y + i * step)
        self.root.after(60, self.send, "touch", UP, x, y + 4 * step)

    def key(self, code, shift=False):
        self.send("key", code, shift)

    def typed(self, event):
        if event.keysym == "F12":
            if self.image:
                path = os.path.join(SAVE_DIR, time.strftime("screenshot-%Y%m%d-%H%M%S.png"))
                self.image.save(path)
                print("Saved", path)
        elif event.keysym in SPECIAL:
            self.key(SPECIAL[event.keysym])
        elif event.char in CHARS:
            self.key(*CHARS[event.char])


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", "--serial", help="device serial, if several are connected")
    parser.add_argument("-m", "--max-height", type=int, default=0, metavar="PX", help="scale the picture down to this height")
    parser.add_argument("-q", "--quality", type=int, default=60, help="JPEG quality, 1-100 (default 60)")
    parser.add_argument("--mode", choices=("auto", "screenshot", "fb"), default="auto",
                        help="auto takes screenshots and falls back to the framebuffer")
    parser.add_argument("--fb-format", choices=("auto", "rgba", "bgra"), default="auto",
                        help="set this if red and blue are swapped in framebuffer mode")
    parser.add_argument("--send", choices=("auto", "changes", "jpeg", "raw"), default="auto",
                        help="only what changed, whole JPEGs, or whole uncompressed frames; auto sends changes on "
                             "16-bit framebuffers and JPEGs otherwise")
    parser.add_argument("--raw", dest="send", action="store_const", const="raw", help="same as --send raw")
    parser.add_argument("--bench", type=float, default=0, metavar="SECONDS", help="only measure the speed")
    parser.add_argument("--save", metavar="FILE", help="with --bench: save the last frame")
    args = parser.parse_args()
    if args.max_height and args.send in ("changes", "raw"):
        parser.error("--max-height only works with JPEGs")

    try:
        device = Device(args)
    except FileNotFoundError:
        sys.exit("adb not found. Install Android's platform-tools and put them on the PATH.")
    except (DeviceError, OSError, subprocess.SubprocessError) as e:
        sys.exit(str(e))
    window = None
    try:
        if args.bench:
            bench(device, args.bench, args.save)
        else:
            window = Window(device, args)
            window.root.mainloop()
    except KeyboardInterrupt:
        pass
    finally:
        (window.device if window else device).close()


if __name__ == "__main__":
    main()
