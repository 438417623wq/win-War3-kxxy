package com.winlator.wc3;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.IOException;
import java.io.InterruptedIOException;

/** Bounded TGA and classic BLP preview decoding. A missing/unsupported preview is optional. */
public final class MapPreviewDecoder {
    public static final int MAX_INPUT_BYTES = 8 * 1024 * 1024;
    private static final int MAX_PIXELS = 1024 * 1024;
    private static final int MAX_DIMENSION = 2048;
    private static final int DISPLAY_DIMENSION = 512;
    private static final String[] PREVIEW_NAMES = {
            "war3mapPreview.tga", "war3mapPreview.blp", "war3mapMap.blp", "war3mapMap.tga"
    };

    private MapPreviewDecoder() {}

    /** Tries a custom preview first, then the map's generated minimap. */
    public static Bitmap readPreview(MpqArchive archive) throws IOException {
        return readPreview(archive, true);
    }

    /** Hide-minimap maps still allow their explicitly authored preview image. */
    public static Bitmap readPreview(MpqArchive archive, boolean allowMinimap) throws IOException {
        return readPreview(archive, allowMinimap, new ImageDecoder() {
            @Override public Bitmap decode(byte[] bytes) throws IOException { return MapPreviewDecoder.decode(bytes); }
        });
    }

    interface ImageDecoder { Bitmap decode(byte[] bytes) throws IOException; }

    static Bitmap readPreview(MpqArchive archive, boolean allowMinimap, ImageDecoder decoder) throws IOException {
        for (int index = 0; index < (allowMinimap ? PREVIEW_NAMES.length : 2); index++) {
            String name = PREVIEW_NAMES[index];
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Preview read interrupted");
            try {
                byte[] bytes = archive.readFile(name, MAX_INPUT_BYTES);
                if (bytes != null) return decoder.decode(bytes);
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException | IllegalArgumentException ignored) {
                // An unsupported/corrupt image must not hide readable map metadata.
            }
        }
        return null;
    }

    public static Bitmap decode(byte[] bytes) throws IOException {
        checkInput(bytes);
        Bitmap bitmap;
        if (isMagic(bytes, "BLP1") && intAt(bytes, 4) == 0) {
            bitmap = decodeBlpJpeg(bytes);
        } else {
            Pixels pixels = isMagic(bytes, "BLP1") || isMagic(bytes, "BLP2")
                    ? decodeBlpPixels(bytes) : decodeTgaPixels(bytes);
            bitmap = Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888);
        }
        if (bitmap == null) throw new IOException("Image decoder returned no preview");
        int side = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (side > DISPLAY_DIMENSION) {
            int width = Math.max(1, bitmap.getWidth() * DISPLAY_DIMENSION / side);
            int height = Math.max(1, bitmap.getHeight() * DISPLAY_DIMENSION / side);
            Bitmap scaled = Bitmap.createScaledBitmap(bitmap, width, height, true);
            if (scaled != bitmap) bitmap.recycle();
            bitmap = scaled;
        }
        return bitmap;
    }

    // Pixel decoding is independent of Android, so generated fixtures can exercise the real codecs.
    static final class Pixels {
        final int width;
        final int height;
        final int[] argb;
        Pixels(int width, int height) {
            this.width = width;
            this.height = height;
            this.argb = new int[width * height];
        }
    }

    static Pixels decodeTgaPixels(byte[] bytes) throws IOException {
        checkInput(bytes);
        require(bytes, 0, 18);
        int idLength = bytes[0] & 255;
        int colorMap = bytes[1] & 255;
        int kind = bytes[2] & 255;
        int width = ushortAt(bytes, 12);
        int height = ushortAt(bytes, 14);
        int depth = bytes[16] & 255;
        int descriptor = bytes[17] & 255;
        checkDimensions(width, height);
        if (colorMap != 0 || (kind != 2 && kind != 10) || (depth != 24 && depth != 32)) {
            throw new IOException("Unsupported TGA encoding (expected 24/32-bit RGB or RLE)");
        }
        int alphaBits = descriptor & 15;
        if ((descriptor & 0xc0) != 0 || (alphaBits != 0 && (depth != 32 || alphaBits != 8))) {
            throw new IOException("Unsupported TGA descriptor");
        }
        int at = 18 + idLength;
        require(bytes, 18, idLength);
        int stride = depth / 8;
        Pixels pixels = new Pixels(width, height);
        int index = 0;
        while (index < pixels.argb.length) {
            int run = 1;
            boolean repeat = false;
            if (kind == 10) {
                require(bytes, at, 1);
                int packet = bytes[at++] & 255;
                run = (packet & 127) + 1;
                repeat = (packet & 128) != 0;
            }
            if (run > pixels.argb.length - index) throw new IOException("TGA RLE packet exceeds image bounds");
            require(bytes, at, (repeat ? 1 : run) * stride);
            int repeated = repeat ? color(bytes, at, stride, alphaBits == 8) : 0;
            for (int i = 0; i < run; i++) {
                int pixel = repeat ? repeated : color(bytes, at + i * stride, stride, alphaBits == 8);
                int x = index % width;
                int y = index / width;
                if ((descriptor & 0x10) != 0) x = width - 1 - x;
                if ((descriptor & 0x20) == 0) y = height - 1 - y;
                pixels.argb[y * width + x] = pixel;
                index++;
            }
            at += (repeat ? 1 : run) * stride;
        }
        return pixels;
    }

    /** BLP1/BLP2 indexed RGB with 0/1/4/8-bit alpha, and BLP2 BGRA. */
    static Pixels decodeBlpPixels(byte[] bytes) throws IOException {
        checkInput(bytes);
        boolean blp1 = isMagic(bytes, "BLP1");
        if (!blp1 && !isMagic(bytes, "BLP2")) throw new IOException("Invalid BLP signature");
        int header = blp1 ? 156 : 148;
        require(bytes, 0, header);
        int encoding;
        int alphaDepth;
        int width;
        int height;
        int offset;
        int length;
        if (blp1) {
            if (intAt(bytes, 4) != 1) throw new IOException("Unsupported BLP1 pixel encoding");
            encoding = 1;
            alphaDepth = intAt(bytes, 8);
            width = intAt(bytes, 12);
            height = intAt(bytes, 16);
            offset = intAt(bytes, 28);
            length = intAt(bytes, 92);
        } else {
            if (intAt(bytes, 4) != 1) throw new IOException("Unsupported BLP2 type");
            encoding = bytes[8] & 255;
            alphaDepth = bytes[9] & 255;
            width = intAt(bytes, 12);
            height = intAt(bytes, 16);
            offset = intAt(bytes, 20);
            length = intAt(bytes, 84);
        }
        checkDimensions(width, height);
        if (alphaDepth != 0 && alphaDepth != 1 && alphaDepth != 4 && alphaDepth != 8) {
            throw new IOException("Unsupported BLP alpha depth");
        }
        if (encoding != 1 && (blp1 || encoding != 3)) throw new IOException("Unsupported BLP compression");
        int minimumOffset = header + (encoding == 1 ? 1024 : 0);
        require(bytes, 0, minimumOffset);
        if (offset < minimumOffset) throw new IOException("BLP mip overlaps its header or palette");
        require(bytes, offset, length);
        int count = width * height;
        int needed = encoding == 1 ? count + (count * alphaDepth + 7) / 8 : count * 4;
        if (length != needed) throw new IOException("Invalid BLP mip size");
        Pixels pixels = new Pixels(width, height);
        for (int i = 0; i < count; i++) {
            if (encoding == 3) {
                pixels.argb[i] = color(bytes, offset + i * 4, 4, alphaDepth != 0);
                continue;
            }
            int palette = header + (bytes[offset + i] & 255) * 4;
            int rgb = color(bytes, palette, 4, false) & 0x00ffffff;
            int alpha = 255;
            if (alphaDepth != 0) {
                int bit = i * alphaDepth;
                int packed = bytes[offset + count + bit / 8] & 255;
                int mask = (1 << alphaDepth) - 1;
                alpha = ((packed >>> (bit % 8)) & mask) * 255 / mask;
            }
            pixels.argb[i] = (alpha << 24) | rgb;
        }
        return pixels;
    }

    private static Bitmap decodeBlpJpeg(byte[] bytes) throws IOException {
        require(bytes, 0, 160);
        int width = intAt(bytes, 12);
        int height = intAt(bytes, 16);
        checkDimensions(width, height);
        int shared = intAt(bytes, 156);
        int offset = intAt(bytes, 28);
        int length = intAt(bytes, 92);
        require(bytes, 160, shared);
        require(bytes, offset, length);
        if (offset < 160L + shared || length == 0 || shared > MAX_INPUT_BYTES - length) {
            throw new IOException("Invalid BLP JPEG bounds");
        }
        byte[] jpeg = new byte[shared + length];
        System.arraycopy(bytes, 160, jpeg, 0, shared);
        System.arraycopy(bytes, offset, jpeg, shared, length);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
        checkDimensions(bounds.outWidth, bounds.outHeight);
        if (bounds.outWidth != width || bounds.outHeight != height) throw new IOException("BLP JPEG dimensions disagree");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        if (bitmap == null) throw new IOException("Invalid BLP JPEG data");
        // BLP1 JPEG stores the red and blue components in the opposite order.
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        bitmap.recycle();
        for (int i = 0; i < pixels.length; i++) {
            int value = pixels[i];
            pixels[i] = (value & 0xff00ff00) | ((value & 0xff) << 16) | ((value >>> 16) & 0xff);
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    private static void checkInput(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 8 || bytes.length > MAX_INPUT_BYTES) {
            throw new IOException("Invalid preview input size");
        }
    }

    private static void checkDimensions(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION
                || (long) width * height > MAX_PIXELS) throw new IOException("Preview dimensions exceed limit");
    }

    private static void require(byte[] bytes, int offset, int count) throws IOException {
        if (offset < 0 || count < 0 || offset > bytes.length || count > bytes.length - offset) {
            throw new IOException("Truncated preview data");
        }
    }

    private static boolean isMagic(byte[] bytes, String text) {
        if (bytes.length < 4) return false;
        for (int i = 0; i < 4; i++) if ((bytes[i] & 255) != text.charAt(i)) return false;
        return true;
    }

    private static int color(byte[] bytes, int at, int stride, boolean alpha) {
        return ((alpha && stride == 4 ? bytes[at + 3] & 255 : 255) << 24)
                | ((bytes[at + 2] & 255) << 16) | ((bytes[at + 1] & 255) << 8) | (bytes[at] & 255);
    }

    private static int ushortAt(byte[] bytes, int at) {
        return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8);
    }

    private static int intAt(byte[] bytes, int at) {
        return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8)
                | ((bytes[at + 2] & 255) << 16) | ((bytes[at + 3] & 255) << 24);
    }
}
