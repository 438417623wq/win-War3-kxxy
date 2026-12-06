package com.winlator.xserver.requests;

import com.winlator.renderer.FullscreenTransformation;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.Window;

import org.junit.Test;

import static org.junit.Assert.*;

public class PointerTransformationTest {
    private static Window drawableWindow(int id, int width, int height) {
        return new Window(id, null, 0, 0, width, height, null) {
            @Override public boolean isInputOutput() { return true; }
        };
    }

    @Test public void queryAndWarpUseSameTransformForRootGameAndChild() {
        Window root = drawableWindow(1, 1280, 720);
        Window game = new Window(2, null, 50, 40, 800, 600, null);
        Window input = new Window(3, null, 100, 100, 600, 400, null);
        root.addChild(game);
        game.addChild(input);
        FullscreenTransformation transform = new FullscreenTransformation(game);
        transform.update(new ScreenInfo(1280, 720), game.getWidth(), game.getHeight());
        game.setFullscreenTransformation(transform);

        for (Window requested : new Window[]{root, game, input}) {
            FullscreenTransformation selected = requested.getInputTransformation(input, game);
            assertSame(transform, selected);
            short[] guest = selected.transformPointerCoords((short)640, (short)360);
            short[] local = requested.rootPointToLocal(guest[0], guest[1]);
            short[] guestRoot = requested.localPointToRoot(local[0], local[1]);
            assertArrayEquals(new short[]{640, 360}, selected.inverseTransformPointerCoords(guestRoot[0], guestRoot[1]));
        }
        short[] guest = transform.transformPointerCoords((short)640, (short)360);
        assertArrayEquals(new short[]{450, 340}, root.rootPointToLocal(guest[0], guest[1]));
        assertArrayEquals(new short[]{400, 300}, game.rootPointToLocal(guest[0], guest[1]));
        assertArrayEquals(new short[]{300, 200}, input.rootPointToLocal(guest[0], guest[1]));
    }

    @Test public void ordinaryDesktopHasNoExtraScaling() {
        Window root = drawableWindow(1, 1280, 720);
        Window window = new Window(2, null, 10, 20, 800, 600, null);
        root.addChild(window);
        assertNull(root.getInputTransformation(window, window));
        assertNull(window.getInputTransformation(null, null));
    }

    @Test public void invisibleWineClipWindowUsesFocusedGameCoordinates() {
        Window root = drawableWindow(1, 1280, 720);
        Window game = new Window(2, null, 0, 0, 800, 600, null);
        Window clip = new Window(3, null, 0, 0, 800, 600, null);
        root.addChild(game);
        root.addChild(clip);
        FullscreenTransformation transform = new FullscreenTransformation(game);
        transform.update(new ScreenInfo(1280, 720), game.getWidth(), game.getHeight());
        game.setFullscreenTransformation(transform);
        assertSame(transform, clip.getInputTransformation(clip, game));
        assertSame(transform, root.getInputTransformation(clip, game));
        assertArrayEquals(new short[]{400, 300}, clip.getInputTransformation(clip, game)
            .transformPointerCoords((short)640, (short)360));
    }

    @Test public void unrelatedVisibleWindowKeepsItsOwnCoordinates() {
        Window root = drawableWindow(1, 1280, 720);
        Window game = drawableWindow(2, 800, 600);
        Window other = drawableWindow(3, 640, 480);
        root.addChild(game);
        root.addChild(other);
        FullscreenTransformation transform = new FullscreenTransformation(game);
        transform.update(new ScreenInfo(1280, 720), game.getWidth(), game.getHeight());
        game.setFullscreenTransformation(transform);
        assertNull(other.getInputTransformation(game, game));
        assertNull(root.getInputTransformation(root, game));
    }
}
