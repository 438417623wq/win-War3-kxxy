package com.winlator.inputcontrols;

import com.winlator.xserver.Pointer;
import com.winlator.xserver.XKeycode;

import java.util.EnumMap;
import java.util.EnumSet;

/** Tracks only inputs owned by the floating layer, including latched modifiers. */
public final class FloatingControlsInput {
    public interface Sink {
        void key(XKeycode key, boolean pressed);
        void button(Pointer.Button button, boolean pressed);
    }

    private final Sink sink;
    private final EnumMap<XKeycode, Integer> keys = new EnumMap<>(XKeycode.class);
    private final EnumMap<Pointer.Button, Integer> buttons = new EnumMap<>(Pointer.Button.class);
    private final EnumSet<XKeycode> latched = EnumSet.noneOf(XKeycode.class);

    public FloatingControlsInput(Sink sink) {
        this.sink = sink;
    }

    public void pressKey(XKeycode key) {
        int count = keys.containsKey(key) ? keys.get(key) : 0;
        keys.put(key, count + 1);
        if (count == 0) sink.key(key, true);
    }

    public void releaseKey(XKeycode key) {
        Integer count = keys.get(key);
        if (count == null) return;
        if (count > 1) keys.put(key, count - 1);
        else {
            keys.remove(key);
            sink.key(key, false);
        }
    }

    public void pressButton(Pointer.Button button) {
        int count = buttons.containsKey(button) ? buttons.get(button) : 0;
        buttons.put(button, count + 1);
        if (count == 0) sink.button(button, true);
    }

    public void releaseButton(Pointer.Button button) {
        Integer count = buttons.get(button);
        if (count == null) return;
        if (count > 1) buttons.put(button, count - 1);
        else {
            buttons.remove(button);
            sink.button(button, false);
        }
    }

    public void toggleLatch(XKeycode key) {
        if (latched.remove(key)) releaseKey(key);
        else {
            latched.add(key);
            pressKey(key);
        }
    }

    public boolean isLatched(XKeycode key) {
        return latched.contains(key);
    }

    public int getLatchCount() {
        return latched.size();
    }

    public boolean isButtonPressed(Pointer.Button button) {
        return buttons.containsKey(button);
    }

    public void releaseAll() {
        for (XKeycode key : keys.keySet()) sink.key(key, false);
        for (Pointer.Button button : buttons.keySet()) sink.button(button, false);
        keys.clear();
        buttons.clear();
        latched.clear();
    }
}
