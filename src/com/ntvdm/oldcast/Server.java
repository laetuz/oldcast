package com.ntvdm.oldcast;

import android.graphics.Bitmap;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.zip.CRC32;

/**
 * The phone side of oldcast, started over adb with app_process (see oldcast.py). Sends the screen
 * as JPEGs and takes touches and keys, over one local socket that adb forwards to the PC.
 *
 * Arguments: screenshot mode (auto, screenshot, fb), max height (0 = full), JPEG quality,
 * framebuffer format (auto, rgba, bgra), 1 to also send unchanged frames,
 * name of the local socket, what to send (auto, changes, jpeg, raw).
 *
 * Frame: int size, short width, short height, byte rotation, byte flags (1 = red/blue swapped,
 * 2 = raw pixels, 4 = RGB565, 8 = only changes), short grab ms, short compress ms, then the JPEG, the
 * pixels or the changes (see Changes).
 * From the PC: 'A' (frame received), 'T' action x y (0-65535 of the picture), 'K' key code, meta state.
 */
public final class Server {
    /** Frames on the way to the PC at once: two keep USB busy without building up delay */
    private static final int WINDOW = 2;
    /** After this many unchanged frames the screen counts as still, and is only checked now and then */
    private static final int STILL_FRAMES = 15;
    private static final int IDLE_MS = 40;
    /** Checking without a pause would take CPU time from the apps, which then draw fewer frames */
    private static final int YIELD_MS = 15;
    /** For a moment after a touch or key a change is likely, so it is looked for more often */
    private static final int REACTION_FRAMES = 12;
    private static final int REACTION_MS = 4;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    /** Smaller frames say too little about the USB speed */
    private static final int TIMED_BYTES = 8 * 1024;

    private static volatile Changes changes;
    /** {start time, bytes} of the frames on their way to the PC */
    private static final ConcurrentLinkedQueue<long[]> onTheWay = new ConcurrentLinkedQueue<long[]>();
    private static long lastArrival;

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Throwable t) {
            t.printStackTrace(System.out);
        }
        System.exit(0);
    }

    private static void run(String[] args) throws Exception {
        final Capture capture = Capture.open(args[0], Integer.parseInt(args[1]), args[3]);
        int quality = Integer.parseInt(args[2]);
        boolean sendAll = args[4].equals("1");
        final Input input = new Input();

        LocalServerSocket server = new LocalServerSocket(args[5]);
        System.out.println("ready: " + capture.name() + " " + capture.width + "x" + capture.height);
        System.out.flush();
        final LocalSocket socket = accept(server);

        final Semaphore window = new Semaphore(WINDOW);
        final DataInputStream in = new DataInputStream(socket.getInputStream());
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) control(in, input, capture, window);
                } catch (Throwable t) {
                    // The PC disconnected, so there is nothing left to do
                    System.exit(0);
                }
            }
        }).start();

        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        try {
            String send = args[6];
            // Changes are found in full-size pixels. The default until it has been tried on 32-bit screens:
            if (send.equals("auto")) send = capture.rgb565 && capture.height == capture.fullHeight ? "changes" : "jpeg";
            System.out.println("sending: " + send);
            if (send.equals("changes")) streamChanges(capture, input, out, window, quality, sendAll);
            else stream(capture, input, out, window, quality, sendAll, send.equals("raw"));
        } catch (IOException e) {
            if (!"Broken pipe".equals(e.getMessage())) throw e;
            // the PC disconnected
        }
    }

    private static void stream(Capture capture, Input input, DataOutputStream out, Semaphore window,
                               int quality, boolean sendAll, boolean raw) throws Exception {
        Bytes jpeg = new Bytes();
        byte[] last = new byte[0];
        int lastRotation = -1;
        int unchanged = 0;
        CRC32 checksum = new CRC32();
        long lastChecksum = -1;
        while (true) {
            window.acquire();
            while (true) {
                long t0 = SystemClock.uptimeMillis();
                int rotation = input.rotation();
                Bitmap frame = null;
                byte[] pixels = null;
                if (raw) pixels = capture.grabRaw();
                else frame = capture.grab();
                if (frame == null && pixels == null) {
                    Thread.sleep(IDLE_MS);
                    continue;
                }
                long t1 = SystemClock.uptimeMillis();
                boolean same;
                if (raw) {
                    checksum.reset();
                    checksum.update(pixels);
                    same = checksum.getValue() == lastChecksum;
                } else {
                    jpeg.reset();
                    frame.compress(Bitmap.CompressFormat.JPEG, quality, jpeg);
                    capture.release(frame);
                    same = jpeg.same(last);
                }
                long t2 = SystemClock.uptimeMillis();
                if (!sendAll && rotation == lastRotation && same) {
                    pause(++unchanged);
                    continue;
                }
                unchanged = 0;
                last = raw ? pixels : jpeg.toByteArray();
                lastChecksum = checksum.getValue();
                lastRotation = rotation;

                header(out, last.length, raw ? capture.fullWidth : capture.width,
                        raw ? capture.fullHeight : capture.height, rotation,
                        (raw ? 2 : 0) | colours(capture), t1 - t0, t2 - t1);
                out.write(last);
                out.flush();
                break;
            }
        }
    }

    private static void streamChanges(Capture capture, Input input, DataOutputStream out, Semaphore window,
                                      int quality, boolean sendAll) throws Exception {
        int lastRotation = -1;
        int unchanged = 0;
        while (true) {
            window.acquire();
            while (true) {
                long t0 = SystemClock.uptimeMillis();
                int rotation = input.rotation();
                byte[] pixels = capture.grabRaw();
                if (pixels == null) {
                    Thread.sleep(IDLE_MS);
                    continue;
                }
                if (changes == null) changes = new Changes(capture, pixels.length, quality);
                long t1 = SystemClock.uptimeMillis();
                ByteArrayOutputStream packed = changes.pack(pixels);
                long t2 = SystemClock.uptimeMillis();
                if (packed == null && !sendAll && rotation == lastRotation) {
                    pause(++unchanged);
                    continue;
                }
                unchanged = 0;
                lastRotation = rotation;
                int size = packed == null ? 0 : packed.size();
                onTheWay.add(new long[]{t2, size});
                header(out, size, capture.fullWidth, capture.fullHeight, rotation, 8 | colours(capture), t1 - t0, t2 - t1);
                if (packed != null) packed.writeTo(out);
                out.flush();
                break;
            }
        }
    }

    /** Frames left to check quickly; guarded by the lock that also wakes pause() */
    private static int reactionFrames;
    private static final Object inputLock = new Object();

    private static void inputArrived() {
        synchronized (inputLock) {
            reactionFrames = REACTION_FRAMES;
            inputLock.notifyAll();
        }
    }

    /** Between two looks at an unchanged screen; input ends it early */
    private static void pause(int unchanged) throws InterruptedException {
        synchronized (inputLock) {
            if (reactionFrames > 0) {
                reactionFrames--;
                inputLock.wait(REACTION_MS);
            } else {
                inputLock.wait(unchanged < STILL_FRAMES ? YIELD_MS : IDLE_MS);
            }
        }
    }

    private static int colours(Capture capture) {
        return (capture.bgr ? 1 : 0) | (capture.rgb565 ? 4 : 0);
    }

    private static void header(DataOutputStream out, int size, int width, int height, int rotation, int flags,
                               long grabMs, long packMs) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream(14);
        DataOutputStream h = new DataOutputStream(header);
        h.writeInt(size);
        h.writeShort(width);
        h.writeShort(height);
        h.writeByte(rotation);
        h.writeByte(flags);
        h.writeShort((int) grabMs);
        h.writeShort((int) packMs);
        out.write(header.toByteArray());
    }

    /** Any app on the phone could connect to the socket, so only adb (shell or root) is let in */
    private static LocalSocket accept(LocalServerSocket server) throws IOException {
        Thread timeout = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(CONNECT_TIMEOUT_MS);
                    System.out.println("nobody connected");
                    System.exit(1);
                } catch (InterruptedException ignored) {
                    // connected in time
                }
            }
        });
        timeout.start();
        while (true) {
            LocalSocket socket = server.accept();
            int uid = socket.getPeerCredentials().getUid();
            if (uid == 0 || uid == 2000) {
                timeout.interrupt();
                server.close();
                return socket;
            }
            socket.close();
        }
    }

    private static void control(DataInputStream in, Input input, Capture capture, Semaphore window) throws IOException {
        int type = in.readByte();
        if (type == 'A') {
            long[] frame = onTheWay.poll();
            if (frame != null) {
                long now = SystemClock.uptimeMillis();
                // It could only start once the frame before it had arrived
                if (frame[1] >= TIMED_BYTES) changes.usbSpeed((int) frame[1], now - Math.max(frame[0], lastArrival));
                lastArrival = now;
            }
            window.release();
        } else if (type == 'T') {
            int action = in.readByte();
            int x = in.readUnsignedShort(), y = in.readUnsignedShort();
            boolean sideways = input.rotation() % 2 == 1;
            int w = sideways ? capture.fullHeight : capture.fullWidth;
            int h = sideways ? capture.fullWidth : capture.fullHeight;
            try {
                input.touch(action, x * w / 65536f, y * h / 65536f);
                inputArrived();
            } catch (Exception e) {
                System.out.println("touch failed: " + e);
            }
        } else if (type == 'K') {
            int code = in.readUnsignedShort(), meta = in.readUnsignedShort();
            try {
                input.key(code, meta);
                inputArrived();
            } catch (Exception e) {
                System.out.println("key failed: " + e);
            }
        } else {
            throw new IOException("unknown message " + type);
        }
    }

    private static final class Bytes extends ByteArrayOutputStream {
        Bytes() {
            super(128 * 1024);
        }

        boolean same(byte[] other) {
            if (count != other.length) return false;
            return Arrays.equals(toByteArray(), other);
        }
    }
}
