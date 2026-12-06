package com.winlator.renderer;

import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.Window;

import org.junit.Test;

import static org.junit.Assert.*;

public class FullscreenTransformationTest {
    private static FullscreenTransformation fit(Window window, int width, int height) {
        FullscreenTransformation transform = new FullscreenTransformation(window);
        transform.update(new ScreenInfo(width, height), window.getWidth(), window.getHeight());
        window.setFullscreenTransformation(transform);
        return transform;
    }

    @Test public void fourByThreeGameInWidescreenDesktop() {
        Window game = new Window(1, null, 0, 0, 800, 600, null);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertEquals(160, transform.x);
        assertEquals(960, transform.width);
        assertArrayEquals(new short[]{400, 300}, transform.transformPointerCoords((short)640, (short)360));
        assertArrayEquals(new short[]{640, 360}, transform.inverseTransformPointerCoords((short)400, (short)300));
    }

    @Test public void nestedWindowUsesAbsoluteRenderedRectangle() {
        Window parent = new Window(1, null, 30, 20, 800, 600, null);
        Window game = new Window(2, null, 10, 15, 800, 600, null);
        parent.addChild(game);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertArrayEquals(new short[]{440, 335}, transform.transformPointerCoords((short)640, (short)360));
        assertArrayEquals(new short[]{640, 360}, transform.inverseTransformPointerCoords((short)440, (short)335));
    }

    @Test public void largerGameResolutionScalesDown() {
        Window game = new Window(1, null, 0, 0, 1920, 1080, null);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertArrayEquals(new short[]{960, 540}, transform.transformPointerCoords((short)640, (short)360));
        assertArrayEquals(new short[]{640, 360}, transform.inverseTransformPointerCoords((short)960, (short)540));
    }

    @Test public void equalWidthDifferentHeightStillMapsCorrectly() {
        Window game = new Window(1, null, 0, 0, 1280, 600, null);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertEquals(60, transform.y);
        assertArrayEquals(new short[]{640, 300}, transform.transformPointerCoords((short)640, (short)360));
    }

    @Test public void cursorIsClampedAtBothGameEdges() {
        Window game = new Window(1, null, 50, 40, 800, 600, null);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertArrayEquals(new short[]{50, 40}, transform.transformPointerCoords((short)0, (short)-10));
        assertArrayEquals(new short[]{849, 639}, transform.transformPointerCoords((short)1280, (short)900));
    }

    @Test public void nestedInputWindowUsesGameTransformAndHitTesting() {
        Window game = new Window(1, null, 0, 0, 800, 600, null);
        Window child = new Window(2, null, 200, 150, 400, 300, null);
        game.addChild(child);
        FullscreenTransformation transform = fit(game, 1280, 720);
        assertSame(transform, child.getInputTransformation());
        assertTrue(child.containsPoint((short)640, (short)360, true));
        assertFalse(child.containsPoint((short)200, (short)100, true));
        assertFalse(game.containsPoint((short)159, (short)360, true));
        assertFalse(game.containsPoint((short)1120, (short)360, true));
    }

    @Test public void changingGameModeRebuildsMapping() {
        Window game = new Window(1, null, 0, 0, 800, 600, null);
        FullscreenTransformation transform = fit(game, 1280, 720);
        game.setWidth((short)1280);
        game.setHeight((short)720);
        transform.update(new ScreenInfo(1280, 720), game.getWidth(), game.getHeight());
        assertArrayEquals(new short[]{640, 360}, transform.transformPointerCoords((short)640, (short)360));
        game.setFullscreenTransformation(null);
        assertNull(game.getInputTransformation());
    }

    @Test public void warpingAndQueryingRoundTripAcrossTheGame() {
        Window game = new Window(1, null, 32, 24, 1024, 768, null);
        FullscreenTransformation transform = fit(game, 1600, 900);
        for (short x = 32; x < 1056; x += 97) {
            for (short y = 24; y < 792; y += 83) {
                short[] display = transform.inverseTransformPointerCoords(x, y);
                short[] guest = transform.transformPointerCoords(display[0], display[1]);
                assertTrue(Math.abs(x - guest[0]) <= 1);
                assertTrue(Math.abs(y - guest[1]) <= 1);
            }
        }
    }
}
