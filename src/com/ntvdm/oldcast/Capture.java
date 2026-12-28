package com.ntvdm.oldcast;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** Grabs the screen, always in the panel's own orientation. */
abstract class Capture {
    /** Full size of the screen, and the size frames are delivered in */
    int fullWidth, fullHeight, width, height;

    /** Red and blue are swapped in the frames; the PC swaps them back, which is cheaper than doing it here */
    boolean bgr;

    /** A frame, or null if there is none right now (some devices do that while the screen is off) */
    abstract Bitmap grab() throws Exception;

    abstract void release(Bitmap frame);

    /** The pixels at full size, unprocessed; the array is reused. Null as in grab(). */
    abstract byte[] grabRaw() throws Exception;

    /** Raw pixels are 16-bit RGB565, otherwise 32-bit */
    boolean rgb565;

    abstract String name();

    void scaleTo(int maxHeight) {
        int h = maxHeight > 0 && maxHeight < fullHeight ? maxHeight : fullHeight;
        height = h;
        width = Math.max(1, Math.round((float) fullWidth * h / fullHeight));
    }

    /** @param mode auto, screenshot or fb */
    static Capture open(String mode, int maxHeight, String fbFormat) throws Exception {
        if (!mode.equals("fb")) {
            try {
                Capture c = new Screenshot();
                c.scaleTo(maxHeight);
                return c;
            } catch (Throwable t) {
                if (mode.equals("screenshot")) throw new Exception("screenshot function not usable: " + t, t);
                System.out.println("screenshot function not usable (" + t + "), reading the framebuffer");
            }
        }
        Framebuffer c = new Framebuffer(fbFormat);
        c.scaleTo(maxHeight);
        return c;
    }

    /** The hidden screenshot(width, height): in Surface up to Android 4.2, in SurfaceControl on 4.3 and 4.4 */
    private static final class Screenshot extends Capture {
        private final Method screenshot;
        private byte[] rawPixels;

        Screenshot() throws Exception {
            Method m = null;
            for (String name : new String[]{"android.view.SurfaceControl", "android.view.Surface"}) {
                try {
                    m = Class.forName(name).getMethod("screenshot", int.class, int.class);
                    break;
                } catch (ClassNotFoundException ignored) {
                    // next one
                } catch (NoSuchMethodException ignored) {
                    // next one
                }
            }
            if (m == null) throw new NoSuchMethodException("screenshot(int, int)");
            screenshot = m;
            Bitmap full = null;
            for (int i = 0; i < 3 && full == null; i++) {
                if (i > 0) Thread.sleep(200);
                full = (Bitmap) screenshot.invoke(null, 0, 0);
            }
            if (full == null) throw new IOException("no picture returned");
            fullWidth = full.getWidth();
            fullHeight = full.getHeight();
            full.recycle();
        }

        @Override
        Bitmap grab() throws Exception {
            // 0, 0 means full size and skips the scaling
            boolean full = height == fullHeight;
            return (Bitmap) screenshot.invoke(null, full ? 0 : width, full ? 0 : height);
        }

        @Override
        void release(Bitmap frame) {
            frame.recycle();
        }

        @Override
        byte[] grabRaw() throws Exception {
            Bitmap frame = (Bitmap) screenshot.invoke(null, 0, 0);
            if (frame == null) return null;
            if (rawPixels == null) rawPixels = new byte[frame.getRowBytes() * frame.getHeight()];
            frame.copyPixelsToBuffer(ByteBuffer.wrap(rawPixels));
            frame.recycle();
            return rawPixels;
        }

        @Override
        String name() {
            return "screenshot (" + screenshot.getDeclaringClass().getName() + ")";
        }
    }

    /**
     * Reads /dev/graphics/fb0. Works on very old Androids too, but can tear, and misses anything the
     * hardware lays over the framebuffer (often video). Java can't ask the driver for the colour
     * order, so it is found by comparing with a screenshot; without one, 32 bits count as BGRA.
     */
    private static final class Framebuffer extends Capture {
        private static final String SYS = "/sys/class/graphics/fb0/";

        private final RandomAccessFile file;
        private final FileChannel fb;
        private byte[] rawPixels;
        private final ByteBuffer pixels;
        private final int stride;
        private final Bitmap raw;
        private Bitmap scaled;
        private Canvas scaler;
        private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);

        Framebuffer(String format) throws Exception {
            String[] virtual = read("virtual_size").split(",");
            int bytes = Integer.parseInt(read("bits_per_pixel")) / 8;
            if (bytes != 2 && bytes != 4) throw new IOException("unsupported framebuffer: " + bytes * 8 + " bits");
            fullWidth = Integer.parseInt(virtual[0]);
            fullHeight = visibleHeight(fullWidth, Integer.parseInt(virtual[1]));
            stride = strideOf(fullWidth * bytes);
            file = new RandomAccessFile("/dev/graphics/fb0", "r");
            fb = file.getChannel();
            rgb565 = bytes == 2;
            pixels = ByteBuffer.allocateDirect(stride * fullHeight);
            // Lines can be padded, so this bitmap may be wider than the screen
            raw = Bitmap.createBitmap(stride / bytes, fullHeight,
                    bytes == 2 ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
            scaleTo(0);
            if (bytes == 4) bgr = format.equals("auto") ? looksSwapped() : format.equals("bgra");
        }

        private boolean looksSwapped() {
            try {
                Bitmap mine = grab();
                Screenshot reference = new Screenshot();
                reference.scaleTo(0);
                Bitmap real = reference.grab();
                long asIs = 0, swapped = 0;
                for (int y = 8; y < fullHeight; y += 16) {
                    for (int x = 8; x < fullWidth; x += 16) {
                        int a = mine.getPixel(x, y), b = real.getPixel(x, y);
                        asIs += Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.blue(a) - Color.blue(b));
                        swapped += Math.abs(Color.red(a) - Color.blue(b)) + Math.abs(Color.blue(a) - Color.red(b));
                    }
                }
                real.recycle();
                return swapped <= asIs;
            } catch (Throwable t) {
                return true;
            }
        }

        @Override
        Bitmap grab() throws Exception {
            long offset = shownBuffer();
            pixels.clear();
            while (pixels.hasRemaining()) {
                if (fb.read(pixels, offset + pixels.position()) <= 0) throw new IOException("framebuffer ended early");
            }
            pixels.rewind();
            raw.copyPixelsFromBuffer(pixels);
            if (raw.getWidth() == width && height == fullHeight) return raw;
            if (scaled == null) {
                scaled = Bitmap.createBitmap(width, height, raw.getConfig());
                scaler = new Canvas(scaled);
            }
            scaler.drawBitmap(raw, new Rect(0, 0, fullWidth, fullHeight), new Rect(0, 0, width, height), smooth);
            return scaled;
        }

        /** The driver flips between two or three buffers in the same memory; pan says which one is shown */
        private long shownBuffer() {
            try {
                return Long.parseLong(read("pan").split(",")[1]) * stride;
            } catch (Exception e) {
                return 0;  // no pan file: take the first buffer
            }
        }

        @Override
        void release(Bitmap frame) {
            // both bitmaps are reused
        }

        @Override
        byte[] grabRaw() throws Exception {
            if (rawPixels == null) rawPixels = new byte[stride * fullHeight];
            file.seek(shownBuffer());
            file.readFully(rawPixels);
            return rawPixels;
        }

        @Override
        String name() {
            return "framebuffer (" + (raw.getConfig() == Bitmap.Config.RGB_565 ? "rgb565" : bgr ? "bgra" : "rgba") + ")";
        }

        private static int strideOf(int fallback) {
            try {
                int s = Integer.parseInt(read("stride"));
                return s > 0 ? s : fallback;
            } catch (Exception e) {
                return fallback;
            }
        }

        /** The virtual height covers all buffers. "modes" has the real one (U:480x800p-60), but not on every device. */
        private static int visibleHeight(int width, int virtualHeight) {
            for (String file : new String[]{"mode", "modes"}) {
                try {
                    String[] size = read(file).replaceAll("^.*:", "").split("[^0-9]+");
                    int h = Integer.parseInt(size[1]);
                    if (Integer.parseInt(size[0]) == width && h > 0 && h <= virtualHeight) return h;
                } catch (Exception ignored) {
                    // guess below
                }
            }
            // No screen is taller than about twice its width on devices this old
            int buffers = 1;
            while (virtualHeight / buffers > width * 2.1) buffers++;
            return virtualHeight / buffers;
        }

        private static String read(String file) throws IOException {
            BufferedReader r = new BufferedReader(new FileReader(SYS + file));
            try {
                String line = r.readLine();
                if (line == null) throw new IOException(file + " is empty");
                return line.trim();
            } finally {
                r.close();
            }
        }
    }
}
