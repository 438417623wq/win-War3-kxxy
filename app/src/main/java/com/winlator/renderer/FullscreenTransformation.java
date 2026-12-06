package com.winlator.renderer;

import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.Window;

public class FullscreenTransformation {
    public short x;
    public short y;
    public short width;
    public short height;
    private final Window window;

    public FullscreenTransformation(Window window) {
        this.window = window;
    }

    public void update(ScreenInfo screenInfo, short originWidth, short originHeight) {
        short targetHeight = (short)Math.min(screenInfo.height, ((float)screenInfo.width / originWidth) * originHeight);
        short targetWidth = (short)(((float)targetHeight / originHeight) * originWidth);
        this.x = (short)((screenInfo.width - targetWidth) * 0.5f);
        this.y = (short)((screenInfo.height - targetHeight) * 0.5f);
        this.width = targetWidth;
        this.height = targetHeight;
    }

    public short[] transformPointerCoords(short x, short y) {
        if (width <= 0 || height <= 0) return new short[]{x, y};
        float scaleX = (float)window.getWidth() / this.width;
        float scaleY = (float)window.getHeight() / this.height;
        // Rendering uses an absolute desktop rectangle, even for a reparented window.
        short transformedX = (short)(clamp((x - this.x) * scaleX, window.getWidth() - 1) + window.getRootX());
        short transformedY = (short)(clamp((y - this.y) * scaleY, window.getHeight() - 1) + window.getRootY());
        return new short[]{transformedX, transformedY};
    }

    /** Inverse used when a game recenters or warps its cursor in guest root coordinates. */
    public short[] inverseTransformPointerCoords(short x, short y) {
        if (width <= 0 || height <= 0) return new short[]{x, y};
        short displayX = (short)(this.x + clamp((x - window.getRootX()) * (float)width / window.getWidth(), width - 1));
        short displayY = (short)(this.y + clamp((y - window.getRootY()) * (float)height / window.getHeight(), height - 1));
        return new short[]{displayX, displayY};
    }

    private static float clamp(float value, int max) {
        return Math.max(0, Math.min(max, value));
    }
}
