package com.ntvdm.oldcast;

import android.graphics.Bitmap;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;

/**
 * Finds what changed since the last frame and packs only that. The screen is split into strips whose
 * checksums are compared: CRC32 is native code, so this is cheap even without a JIT.
 *
 * Changed strips go out as raw pixels or, if that is estimated to be quicker, as one JPEG from the first
 * to the last of them. Once the screen is still, raw pixels replace what was sent as JPEG.
 *
 * Packed as regions: byte kind (0 raw, 1 JPEG), short y, short height, int size, then the data.
 */
final class Changes {
    private static final int STRIP = 16;
    /** Unchanged frames before the picture is cleaned up */
    private static final int STILL_FRAMES = 3;
    private static final int CLEAN_UP_MS = 15;
    private static final int RAW = 0, JPEG = 1;

    private final int width, height, stride, quality;
    private final Bitmap.Config config;
    private final CRC32 crc = new CRC32();
    private final long[] sums;
    private final boolean[] changed;
    /** Strips the PC only has as JPEG */
    private final boolean[] lossy;
    private int still;

    /** Measured while running, to choose between raw and JPEG */
    private volatile float usbBytesPerMs = 2000;
    private float jpegMsPerPixel = 0.0004f, jpegBytesPerPixel = 0.12f;

    private final Buffer packed = new Buffer();
    private final Buffer jpeg = new Buffer();

    Changes(Capture capture, int frameBytes, int quality) {
        height = capture.fullHeight;
        stride = frameBytes / height;
        width = stride / (capture.rgb565 ? 2 : 4);
        config = capture.rgb565 ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
        // Only seen while things move, exact pixels follow
        this.quality = Math.max(1, quality * 2 / 3);
        int strips = (height + STRIP - 1) / STRIP;
        sums = new long[strips];
        java.util.Arrays.fill(sums, -1);
        changed = new boolean[strips];
        lossy = new boolean[strips];
    }

    void usbSpeed(int bytes, long ms) {
        usbBytesPerMs = 0.7f * usbBytesPerMs + 0.3f * bytes / Math.max(1, ms);
    }

    /** Null if there is nothing to send. The result is reused by the next call. */
    ByteArrayOutputStream pack(byte[] pixels) throws IOException {
        int first = -1, last = -1, rows = 0;
        for (int i = 0; i < sums.length; i++) {
            crc.reset();
            crc.update(pixels, i * STRIP * stride, rows(i) * stride);
            changed[i] = crc.getValue() != sums[i];
            if (changed[i]) {
                sums[i] = crc.getValue();
                if (first < 0) first = i;
                last = i;
                rows += rows(i);
            }
        }
        packed.reset();
        if (first < 0) {
            if (++still < STILL_FRAMES || !pickLossy()) return null;
            packRaw(pixels);
            return packed;
        }
        still = 0;
        int top = first * STRIP, range = last * STRIP + rows(last) - top;
        float rawMs = rows * stride / usbBytesPerMs;
        float jpegMs = range * width * (jpegMsPerPixel + jpegBytesPerPixel / usbBytesPerMs);
        // The way not taken isn't measured, so it slowly gets the benefit of the doubt until it is tried again
        if (rawMs <= jpegMs) {
            packRaw(pixels);
            jpegMsPerPixel *= 0.97f;
        } else {
            packJpeg(pixels, top, range);
            usbBytesPerMs *= 1.01f;
        }
        return packed;
    }

    private int rows(int strip) {
        return Math.min(STRIP, height - strip * STRIP);
    }

    /** Selects a few JPEG strips to replace, little enough to not delay the next change */
    private boolean pickLossy() {
        float budget = usbBytesPerMs * CLEAN_UP_MS;
        boolean any = false;
        for (int i = 0; i < lossy.length; i++) {
            if (!lossy[i] || any && budget < rows(i) * stride) continue;
            changed[i] = any = true;
            budget -= rows(i) * stride;
        }
        return any;
    }

    /** Neighbouring changed strips share a region */
    private void packRaw(byte[] pixels) throws IOException {
        for (int i = 0; i < changed.length; i++) {
            if (!changed[i]) continue;
            int top = i * STRIP, h = 0;
            for (; i < changed.length && changed[i]; i++) {
                h += rows(i);
                lossy[i] = false;
            }
            header(RAW, top, h, h * stride);
            packed.write(pixels, top * stride, h * stride);
        }
    }

    private void packJpeg(byte[] pixels, int top, int h) throws IOException {
        long start = SystemClock.uptimeMillis();
        Bitmap part = Bitmap.createBitmap(width, h, config);
        ByteBuffer source = ByteBuffer.wrap(pixels);
        source.position(top * stride);
        part.copyPixelsFromBuffer(source);
        jpeg.reset();
        part.compress(Bitmap.CompressFormat.JPEG, quality, jpeg);
        part.recycle();
        header(JPEG, top, h, jpeg.size());
        jpeg.writeTo(packed);
        for (int i = top / STRIP; i * STRIP < top + h; i++) lossy[i] = true;
        float count = width * h;
        jpegMsPerPixel = 0.8f * jpegMsPerPixel + 0.2f * (SystemClock.uptimeMillis() - start) / count;
        jpegBytesPerPixel = 0.8f * jpegBytesPerPixel + 0.2f * jpeg.size() / count;
    }

    private void header(int kind, int top, int h, int size) throws IOException {
        DataOutputStream out = new DataOutputStream(packed);
        out.writeByte(kind);
        out.writeShort(top);
        out.writeShort(h);
        out.writeInt(size);
        out.flush();
    }

    private static final class Buffer extends ByteArrayOutputStream {
        Buffer() {
            super(64 * 1024);
        }
    }
}
