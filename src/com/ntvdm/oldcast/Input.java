package com.ntvdm.oldcast;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Sends touches and keys, and knows how the screen is rotated. All through hidden system calls. */
final class Input {
    /** InputDevice.SOURCE_TOUCHSCREEN and SOURCE_KEYBOARD, which Android 2.2 and older don't have */
    private static final int TOUCHSCREEN = 0x1002, KEYBOARD = 0x101;

    /** KeyCharacterMap.VIRTUAL_KEYBOARD */
    private static final int VIRTUAL_KEYBOARD = -1;
    private static final int POWER_SCAN_CODE = 116;

    private Object windowManager;
    private Object inputManager;
    /** injectInputEvent(event, mode) from Android 4.1 on */
    private Method inject;
    /** injectPointerEvent / injectKeyEvent(event, sync) before that */
    private Method injectPointer, injectKey;
    private Method getRotation;
    private long downTime;

    Input() {
        try {
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "window");
            windowManager = Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, binder);
            getRotation = windowManager.getClass().getMethod("getRotation");
        } catch (Exception e) {
            System.out.println("rotation unknown: " + e);
        }
        try {
            Class<?> c = Class.forName("android.hardware.input.InputManager");
            inputManager = c.getMethod("getInstance").invoke(null);
            // By name: Android 2.2 and older lack this class, and would reject all of ours for mentioning it
            inject = c.getMethod("injectInputEvent", Class.forName("android.view.InputEvent"), int.class);
        } catch (Exception e) {
            try {
                injectPointer = windowManager.getClass().getMethod("injectPointerEvent", MotionEvent.class, boolean.class);
                injectKey = windowManager.getClass().getMethod("injectKeyEvent", KeyEvent.class, boolean.class);
            } catch (Exception e2) {
                System.out.println("control not available: " + e2);
            }
        }
    }

    /** 0 to 3: quarter turns, as Surface.ROTATION_* */
    int rotation() {
        try {
            return (Integer) getRotation.invoke(windowManager) & 3;
        } catch (Exception e) {
            return 0;
        }
    }

    void touch(int action, float x, float y) throws Exception {
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) downTime = now;
        MotionEvent event = MotionEvent.obtain(downTime, now, action, x, y, 0);
        if (inject != null) {
            MotionEvent.class.getMethod("setSource", int.class).invoke(event, TOUCHSCREEN);
            inject.invoke(inputManager, event, 0);
        } else if (injectPointer != null) {
            try {
                MotionEvent.class.getMethod("setSource", int.class).invoke(event, TOUCHSCREEN);
            } catch (NoSuchMethodException ignored) {
                // Android 2.2 and older have no event sources
            }
            injectPointer.invoke(windowManager, event, false);
        }
        event.recycle();
    }

    /**
     * Presses a button at the hardware level, which adb's user may do on many old phones. Before Android 4.1
     * that is the only way to wake a sleeping phone: injected keys only reach apps.
     */
    private static void pressButton(int scanCode) throws Exception {
        RandomAccessFile device = new RandomAccessFile(deviceWith(scanCode), "rw");
        try {
            for (int pressed = 1; pressed >= 0; pressed--) {
                writeEvent(device, 1, scanCode, pressed);  // EV_KEY
                writeEvent(device, 0, 0, 0);  // EV_SYN: that's all for now
                Thread.sleep(80);
            }
        } finally {
            device.close();
        }
    }

    /** struct input_event on 32-bit: seconds, microseconds, type, code, value */
    private static void writeEvent(RandomAccessFile device, int type, int code, int value) throws IOException {
        ByteBuffer event = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder());
        event.putInt(0).putInt(0).putShort((short) type).putShort((short) code).putInt(value);
        device.write(event.array());
    }

    /** Finds the input device that has this button in its KEY= bitmap (32-bit words, highest first) */
    private static String deviceWith(int scanCode) throws IOException {
        BufferedReader r = new BufferedReader(new FileReader("/proc/bus/input/devices"), 8192);
        try {
            String event = null;
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                if (line.startsWith("H:")) {
                    event = null;
                    for (String word : line.replace('=', ' ').split(" ")) if (word.startsWith("event")) event = word;
                } else if (line.startsWith("B: KEY=") && event != null) {
                    String[] words = line.substring(7).trim().split(" ");
                    int word = words.length - 1 - scanCode / 32;
                    if (word >= 0 && (Long.parseLong(words[word], 16) >> scanCode % 32 & 1) != 0) return "/dev/input/" + event;
                }
            }
        } finally {
            r.close();
        }
        throw new IOException("no input device has button " + scanCode);
    }

    void key(int code, int meta) throws Exception {
        if (code == KeyEvent.KEYCODE_POWER && inject == null) {
            pressButton(POWER_SCAN_CODE);
            return;
        }
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            // The built-in layout: Android 2.2 and older would otherwise use the phone's own keyboard for symbols
            KeyEvent event = new KeyEvent(now, now, action, code, 0, meta, VIRTUAL_KEYBOARD, 0);
            if (inject != null) {
                KeyEvent.class.getMethod("setSource", int.class).invoke(event, KEYBOARD);
                inject.invoke(inputManager, event, 0);
            } else if (injectKey != null) {
                // Waits until the app took the key: slow old phones lose some otherwise
                injectKey.invoke(windowManager, event, true);
            }
        }
    }
}
