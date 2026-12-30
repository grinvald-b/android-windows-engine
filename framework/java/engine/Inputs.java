// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

/** IInputManager: a keyboard and a touch screen. */
final class Inputs {
    static final int TOUCH = 1;

    int[] getInputDeviceIds() {
        return new int[] {KeyCharacterMap.VIRTUAL_KEYBOARD, TOUCH};
    }

    InputDevice getInputDevice(int id) {
        InputDevice.Builder device = new InputDevice.Builder().setId(id).setEnabled(true);
        if (id == TOUCH) {
            return device.setName("screen").setDescriptor("screen").setSources(InputDevice.SOURCE_TOUCHSCREEN)
                    .setKeyCharacterMap(KeyCharacterMap.obtainEmptyMap(id))
                    .addMotionRange(0, InputDevice.SOURCE_TOUCHSCREEN, 0, Screen.sWidth, 0, 0, 0)
                    .addMotionRange(1, InputDevice.SOURCE_TOUCHSCREEN, 0, Screen.sHeight, 0, 0, 0).build();
        }
        return device.setName("Virtual").setDescriptor("virtual").setIsVirtualDevice(true)
                .setSources(InputDevice.SOURCE_KEYBOARD).setKeyboardType(InputDevice.KEYBOARD_TYPE_ALPHABETIC)
                .setKeyCharacterMap(keys()).build();
    }

    /**
     * What each key types.  Android has a way to read that only for an "overlay" of another map.  The other one has to
     * be a map without keys: what Android calls "empty" is no map at all, and nothing can be laid over that.
     */
    private static KeyCharacterMap keys() {
        android.os.Parcel none = android.os.Parcel.obtain();
        none.writeInt(KeyCharacterMap.VIRTUAL_KEYBOARD);
        none.writeInt(1);     // there is a map
        none.writeString8("");  // read from no file
        none.writeInt(4);     // KeyCharacterMap.FULL
        for (int i = 0; i < 5; i++) none.writeInt(0);  // nothing is laid over it, and it has no keys and no other names for keys
        none.setDataPosition(0);
        KeyCharacterMap empty = (KeyCharacterMap) KeyCharacterMap.CREATOR.createFromParcel(none);
        none.recycle();
        try {
            String text = new String(Files.readAllBytes(Paths.get("/system/usr/keychars/Virtual.kcm")));
            text = text.replaceFirst("(?m)^type .*$", "type OVERLAY");
            Object full = Native.call(Native.method(KeyCharacterMap.class, "nativeObtainMapWithOverlay", long.class,
                    String.class, String.class), null, Native.call(Native.method(java.lang.reflect.Field.class,
                    "getLong", Object.class), Native.field(KeyCharacterMap.class, "mPtr"), empty), "virtual", text);
            if (full != null && ((KeyCharacterMap) full).get(android.view.KeyEvent.KEYCODE_A, 0) == 'a') return (KeyCharacterMap) full;
            System.err.println("engine: the map of the keyboard has no letters: " + full + " of " + text.length());
        } catch (IOException e) {
            Log.e("engine", "no keyboard map", e);
        }
        return empty;
    }
}
