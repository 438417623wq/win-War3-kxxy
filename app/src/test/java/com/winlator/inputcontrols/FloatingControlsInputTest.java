package com.winlator.inputcontrols;

import com.winlator.xserver.Pointer;
import com.winlator.xserver.XKeycode;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class FloatingControlsInputTest {
    private static final class RecordingSink implements FloatingControlsInput.Sink {
        final List<String> events = new ArrayList<>();
        @Override public void key(XKeycode key, boolean pressed) { events.add(key + ":" + pressed); }
        @Override public void button(Pointer.Button button, boolean pressed) { events.add(button + ":" + pressed); }
    }

    @Test public void releasingOneSourceKeepsLatchedModifierDown() {
        RecordingSink sink = new RecordingSink();
        FloatingControlsInput input = new FloatingControlsInput(sink);
        input.toggleLatch(XKeycode.KEY_SHIFT_L);
        input.pressKey(XKeycode.KEY_SHIFT_L);
        input.releaseKey(XKeycode.KEY_SHIFT_L);
        assertTrue(input.isLatched(XKeycode.KEY_SHIFT_L));
        assertEquals(1, input.getLatchCount());
        assertEquals(Arrays.asList("KEY_SHIFT_L:true"), sink.events);
        input.toggleLatch(XKeycode.KEY_SHIFT_L);
        assertEquals(Arrays.asList("KEY_SHIFT_L:true", "KEY_SHIFT_L:false"), sink.events);
    }

    @Test public void releasingLatchDoesNotReleaseAnotherHeldSource() {
        RecordingSink sink = new RecordingSink();
        FloatingControlsInput input = new FloatingControlsInput(sink);
        input.pressKey(XKeycode.KEY_CTRL_L);
        input.toggleLatch(XKeycode.KEY_CTRL_L);
        input.toggleLatch(XKeycode.KEY_CTRL_L);
        assertFalse(input.isLatched(XKeycode.KEY_CTRL_L));
        assertEquals(Arrays.asList("KEY_CTRL_L:true"), sink.events);
        input.releaseKey(XKeycode.KEY_CTRL_L);
        assertEquals("KEY_CTRL_L:false", sink.events.get(1));
    }

    @Test public void backgroundCleanupReleasesEveryOwnedInputOnce() {
        RecordingSink sink = new RecordingSink();
        FloatingControlsInput input = new FloatingControlsInput(sink);
        input.toggleLatch(XKeycode.KEY_SHIFT_L);
        input.toggleLatch(XKeycode.KEY_ALT_L);
        input.pressKey(XKeycode.KEY_A);
        input.pressButton(Pointer.Button.BUTTON_LEFT);
        input.pressButton(Pointer.Button.BUTTON_LEFT);
        input.pressButton(Pointer.Button.BUTTON_RIGHT);
        sink.events.clear();
        input.releaseAll();
        assertEquals(5, sink.events.size());
        assertTrue(sink.events.contains("KEY_A:false"));
        assertTrue(sink.events.contains("KEY_SHIFT_L:false"));
        assertTrue(sink.events.contains("KEY_ALT_L:false"));
        assertTrue(sink.events.contains("BUTTON_LEFT:false"));
        assertTrue(sink.events.contains("BUTTON_RIGHT:false"));
        assertEquals(0, input.getLatchCount());
        assertFalse(input.isButtonPressed(Pointer.Button.BUTTON_RIGHT));
        sink.events.clear();
        input.releaseAll();
        input.releaseKey(XKeycode.KEY_A);
        input.releaseButton(Pointer.Button.BUTTON_LEFT);
        assertTrue(sink.events.isEmpty());
    }

    @Test public void mouseButtonRemainsDownUntilItsLastSourceReleases() {
        RecordingSink sink = new RecordingSink();
        FloatingControlsInput input = new FloatingControlsInput(sink);
        input.pressButton(Pointer.Button.BUTTON_RIGHT);
        input.pressButton(Pointer.Button.BUTTON_RIGHT);
        input.releaseButton(Pointer.Button.BUTTON_RIGHT);
        assertTrue(input.isButtonPressed(Pointer.Button.BUTTON_RIGHT));
        assertEquals(Arrays.asList("BUTTON_RIGHT:true"), sink.events);
        input.releaseButton(Pointer.Button.BUTTON_RIGHT);
        assertFalse(input.isButtonPressed(Pointer.Button.BUTTON_RIGHT));
        assertEquals(Arrays.asList("BUTTON_RIGHT:true", "BUTTON_RIGHT:false"), sink.events);
    }

    @Test public void newSessionCanPressKeysAfterCleanup() {
        RecordingSink sink = new RecordingSink();
        FloatingControlsInput input = new FloatingControlsInput(sink);
        input.toggleLatch(XKeycode.KEY_SHIFT_L);
        input.releaseAll();
        input.toggleLatch(XKeycode.KEY_SHIFT_L);
        assertTrue(input.isLatched(XKeycode.KEY_SHIFT_L));
        assertEquals(Arrays.asList("KEY_SHIFT_L:true", "KEY_SHIFT_L:false", "KEY_SHIFT_L:true"), sink.events);
    }
}
