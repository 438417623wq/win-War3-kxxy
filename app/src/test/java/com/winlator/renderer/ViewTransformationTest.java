package com.winlator.renderer;

import com.winlator.math.XForm;

import org.junit.Test;

import static org.junit.Assert.*;

public class ViewTransformationTest {
    private static void assertMapping(int outerWidth, int outerHeight, int innerWidth, int innerHeight) {
        ViewTransformation viewport = new ViewTransformation();
        viewport.update(outerWidth, outerHeight, innerWidth, innerHeight);
        float[] inverse = XForm.getInstance();
        viewport.setInverseTransform(inverse, innerWidth, innerHeight);
        assertArrayEquals(new float[]{0, 0}, XForm.transformPoint(inverse, viewport.viewOffsetX, viewport.viewOffsetY), 0.001f);
        assertArrayEquals(new float[]{innerWidth, innerHeight}, XForm.transformPoint(inverse,
            viewport.viewOffsetX + viewport.viewWidth, viewport.viewOffsetY + viewport.viewHeight), 0.001f);
        assertArrayEquals(new float[]{innerWidth / 2f, innerHeight / 2f}, XForm.transformPoint(inverse,
            viewport.viewOffsetX + viewport.viewWidth / 2f, viewport.viewOffsetY + viewport.viewHeight / 2f), 0.001f);
    }

    @Test public void ultrawidePhoneWithPillarboxing() {
        assertMapping(2400, 1080, 1280, 720);
        assertMapping(2400, 1080, 1024, 768);
    }

    @Test public void tabletWithLetterboxing() {
        assertMapping(1920, 1200, 1600, 900);
    }

    @Test public void fractionalViewportUsesSamePixelsAsRendering() {
        assertMapping(2341, 1081, 1024, 768);
        assertMapping(1921, 1201, 1600, 900);
    }

    @Test public void orientationAndLayoutResize() {
        assertMapping(1080, 2340, 1280, 720);
        assertMapping(1987, 932, 1600, 900);
    }

    @Test public void unmeasuredViewKeepsFiniteTransform() {
        ViewTransformation viewport = new ViewTransformation();
        viewport.update(0, 0, 1280, 720);
        float[] inverse = XForm.getInstance();
        viewport.setInverseTransform(inverse, 1280, 720);
        assertArrayEquals(new float[]{23, 45}, XForm.transformPoint(inverse, 23, 45), 0);
    }
}
