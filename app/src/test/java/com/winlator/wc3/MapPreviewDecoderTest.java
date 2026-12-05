package com.winlator.wc3;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.winlator.wc3.MapFormatFixtures.putInt;
import static org.junit.Assert.*;

public class MapPreviewDecoderTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void hiddenMinimapStillTriesCustomPreviewsAndSkipsFallback() throws Exception {
        File file = temporary.newFile();
        Files.write(file.toPath(), MapFormatFixtures.archive(0,
                MapFormatFixtures.raw("war3mapPreview.tga", new byte[]{1}),
                MapFormatFixtures.raw("war3mapPreview.blp", new byte[]{2}),
                MapFormatFixtures.raw("war3mapMap.blp", new byte[]{3}),
                MapFormatFixtures.raw("war3mapMap.tga", new byte[]{4})));
        List<Integer> attempted = new ArrayList<>();
        MapPreviewDecoder.ImageDecoder decoder = bytes -> {
            attempted.add((int) bytes[0]);
            throw new IOException("Unsupported fixture image");
        };
        try (MpqArchive archive = new MpqArchive(file)) {
            assertNull(MapPreviewDecoder.readPreview(archive, false, decoder));
            assertEquals(Arrays.asList(1, 2), attempted);
            attempted.clear();
            assertNull(MapPreviewDecoder.readPreview(archive, true, decoder));
            assertEquals(Arrays.asList(1, 2, 3, 4), attempted);
        }
    }

    @Test public void decodesTgaRgbAllFourOrientations() throws Exception {
        int[] expected = {0xffff0000, 0xff00ff00, 0xff0000ff, 0xffffffff};
        for (int descriptor : new int[]{0, 0x10, 0x20, 0x30}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(header(2, 2, 2, 24, descriptor));
            for (int i = 0; i < 4; i++) {
                int x = (descriptor & 0x10) != 0 ? 1 - i % 2 : i % 2;
                int y = (descriptor & 0x20) != 0 ? i / 2 : 1 - i / 2;
                bgr(out, expected[y * 2 + x]);
            }
            MapPreviewDecoder.Pixels pixels = MapPreviewDecoder.decodeTgaPixels(out.toByteArray());
            assertEquals(2, pixels.width); assertEquals(2, pixels.height);
            assertArrayEquals(expected, pixels.argb);
        }
    }

    @Test public void decodesMixedRlePacketsAndAlpha() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header(10, 3, 1, 32, 0x28));
        out.write(0x81); // repeat two pixels
        bgr(out, 0xff0000); out.write(127);
        out.write(0); // one literal pixel
        bgr(out, 0x00ff00); out.write(255);
        assertArrayEquals(new int[]{0x7fff0000, 0x7fff0000, 0xff00ff00}, MapPreviewDecoder.decodeTgaPixels(out.toByteArray()).argb);
    }

    @Test public void ignoresUnusedAlphaAndHonorsImageId() throws Exception {
        byte[] head = header(2, 1, 1, 32, 0x20);
        head[0] = 3;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(head); out.write(new byte[]{8, 7, 6}); out.write(new byte[]{3, 2, 1, 0});
        assertEquals(0xff010203, MapPreviewDecoder.decodeTgaPixels(out.toByteArray()).argb[0]);
    }

    @Test public void rejectsTruncatedTgaAndRunOverflow() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header(2, 2, 1, 24, 0)); out.write(new byte[6]);
        byte[] full = out.toByteArray();
        for (int size = 0; size < full.length; size++) {
            byte[] truncated = Arrays.copyOf(full, size);
            assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(truncated));
        }
        out.reset(); out.write(header(10, 1, 1, 24, 0)); out.write(0xff); out.write(new byte[3]);
        byte[] overflow = out.toByteArray();
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(overflow));
    }

    @Test public void rejectsUnsupportedTgaAndPixelBombs() {
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(header(1, 1, 1, 24, 0)));
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(header(2, 1, 1, 16, 0)));
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(header(2, 2048, 2048, 24, 0)));
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(header(2, 0, 1, 24, 0)));
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(header(2, 1, 1, 24, 0x40)));
        byte[] indexed = header(2, 1, 1, 24, 0); indexed[1] = 1;
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeTgaPixels(indexed));
    }

    @Test public void decodesBlp1AndBlp2PaletteWithEachAlphaDepth() throws Exception {
        for (boolean first : new boolean[]{true, false}) {
            for (int alphaDepth : new int[]{0, 1, 4, 8}) {
                byte[] bytes = palette(first, alphaDepth);
                MapPreviewDecoder.Pixels pixels = MapPreviewDecoder.decodeBlpPixels(bytes);
                assertEquals(2, pixels.width);
                assertEquals(1, pixels.height);
                assertEquals(alphaDepth == 0 ? 0xffff0000 : 0x00ff0000, pixels.argb[0]);
                assertEquals(0xff00ff00, pixels.argb[1]);
            }
        }
    }

    @Test public void decodesBlp2RawBgraAndRejectsBadMipBounds() throws Exception {
        byte[] bytes = new byte[152];
        bytes[0] = 'B'; bytes[1] = 'L'; bytes[2] = 'P'; bytes[3] = '2';
        putInt(bytes, 4, 1); bytes[8] = 3; bytes[9] = 8;
        putInt(bytes, 12, 1); putInt(bytes, 16, 1); putInt(bytes, 20, 148); putInt(bytes, 84, 4);
        putInt(bytes, 148, 0x7f102030);
        assertEquals(0x7f102030, MapPreviewDecoder.decodeBlpPixels(bytes).argb[0]);
        putInt(bytes, 20, 147);
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(bytes));
        putInt(bytes, 20, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(bytes));
    }

    @Test public void rejectsUnsupportedAndTruncatedBlp() throws Exception {
        byte[] bytes = palette(true, 8);
        for (int size = 0; size < bytes.length; size += 17) {
            byte[] truncated = Arrays.copyOf(bytes, size);
            assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(truncated));
        }
        byte[] dxt = palette(false, 8); dxt[8] = 2;
        assertTrue(assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(dxt)).getMessage().contains("Unsupported"));
        byte[] badAlpha = palette(true, 8); putInt(badAlpha, 8, 3);
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(badAlpha));
        byte[] bomb = palette(true, 8); putInt(bomb, 12, Integer.MAX_VALUE);
        assertThrows(IOException.class, () -> MapPreviewDecoder.decodeBlpPixels(bomb));
    }

    private static byte[] header(int kind, int width, int height, int depth, int descriptor) {
        byte[] bytes = new byte[18]; bytes[2] = (byte) kind;
        bytes[12] = (byte) width; bytes[13] = (byte) (width >>> 8);
        bytes[14] = (byte) height; bytes[15] = (byte) (height >>> 8);
        bytes[16] = (byte) depth; bytes[17] = (byte) descriptor;
        return bytes;
    }

    private static void bgr(ByteArrayOutputStream out, int color) {
        out.write(color); out.write(color >>> 8); out.write(color >>> 16);
    }

    private static byte[] palette(boolean first, int alphaDepth) {
        int header = first ? 156 : 148;
        int offset = header + 1024;
        int length = 2 + (2 * alphaDepth + 7) / 8;
        byte[] bytes = new byte[offset + length];
        bytes[0] = 'B'; bytes[1] = 'L'; bytes[2] = 'P'; bytes[3] = (byte) (first ? '1' : '2');
        putInt(bytes, 4, 1);
        if (first) putInt(bytes, 8, alphaDepth);
        else { bytes[8] = 1; bytes[9] = (byte) alphaDepth; }
        putInt(bytes, 12, 2); putInt(bytes, 16, 1);
        putInt(bytes, first ? 28 : 20, offset); putInt(bytes, first ? 92 : 84, length);
        putInt(bytes, header, 0x00ff0000); putInt(bytes, header + 4, 0x0000ff00);
        bytes[offset] = 0; bytes[offset + 1] = 1;
        if (alphaDepth == 1) bytes[offset + 2] = 2;
        else if (alphaDepth == 4) bytes[offset + 2] = (byte) 0xf0;
        else if (alphaDepth == 8) bytes[offset + 3] = (byte) 255;
        return bytes;
    }
}
