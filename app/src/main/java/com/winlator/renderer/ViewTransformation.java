package com.winlator.renderer;

import com.winlator.math.XForm;

public class ViewTransformation {
    public int viewOffsetX;
    public int viewOffsetY;
    public int viewWidth;
    public int viewHeight;
    public float aspect;
    public float sceneScaleX;
    public float sceneScaleY;
    public float sceneOffsetX;
    public float sceneOffsetY;

    public void update(int outerWidth, int outerHeight, int innerWidth, int innerHeight) {
        if (outerWidth <= 0 || outerHeight <= 0 || innerWidth <= 0 || innerHeight <= 0) return;
        aspect = Math.min((float)outerWidth / innerWidth, (float)outerHeight / innerHeight);
        viewWidth = Math.min(outerWidth, (int)Math.ceil(innerWidth * aspect));
        viewHeight = Math.min(outerHeight, (int)Math.ceil(innerHeight * aspect));
        viewOffsetX = (outerWidth - viewWidth) / 2;
        viewOffsetY = (outerHeight - viewHeight) / 2;

        sceneScaleX = (innerWidth * aspect) / outerWidth;
        sceneScaleY = (innerHeight * aspect) / outerHeight;
        sceneOffsetX = (innerWidth - innerWidth * sceneScaleX) * 0.5f;
        sceneOffsetY = (innerHeight - innerHeight * sceneScaleY) * 0.5f;
    }

    /** Inverse of the integer viewport used by GL, in Android's top-left coordinates. */
    public void setInverseTransform(float[] xform, int innerWidth, int innerHeight) {
        if (viewWidth <= 0 || viewHeight <= 0) return;
        float scaleX = (float)innerWidth / viewWidth;
        float scaleY = (float)innerHeight / viewHeight;
        XForm.set(xform, -viewOffsetX * scaleX, -viewOffsetY * scaleY, scaleX, scaleY);
    }
}
