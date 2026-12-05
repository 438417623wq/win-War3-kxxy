package com.winlator.wc3;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.Deflater;

/** Small on-disk-format fixtures: no external maps, tools or downloads are required. */
final class MapFormatFixtures {
    static final int EXISTS = 0x80000000;
    static final int COMPRESS = 0x200;
    static final int IMPLODE = 0x100;
    static final int ENCRYPTED = 0x10000;
    static final int FIX_KEY = 0x20000;
    static final int SINGLE = 0x1000000;
    private static final int[] CRYPT = cryptTable();

    private MapFormatFixtures() {}

    /** Optional local smoke probe; the normal unit suite never depends on an external map. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass one map path");
        try (MpqArchive archive = new MpqArchive(new java.io.File(args[0]))) {
            byte[] info = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            byte[] strings = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            MapMetadata metadata = W3iParser.parse(info, strings);
            System.out.println("name=" + metadata.name + ", version=" + metadata.formatVersion
                    + ", dimensions=" + metadata.width + "x" + metadata.height
                    + ", players=" + metadata.players.size() + ", forces=" + metadata.forces.size()
                    + ", flags=" + metadata.flags);
            for (String name : new String[]{"war3mapPreview.tga", "war3mapMap.blp"}) {
                byte[] image = archive.readFile(name, MapPreviewDecoder.MAX_INPUT_BYTES);
                System.out.println(name + "=" + (image == null ? "missing" : image.length + " bytes"));
                if (image != null) {
                    MapPreviewDecoder.Pixels pixels = name.endsWith("tga")
                            ? MapPreviewDecoder.decodeTgaPixels(image) : MapPreviewDecoder.decodeBlpPixels(image);
                    System.out.println("decoded=" + pixels.width + "x" + pixels.height);
                }
            }
        }
    }

    static final class Member {
        final String name;
        final byte[] plain;
        final boolean single;
        final boolean compressed;
        final boolean encrypted;
        final boolean fixed;
        final boolean implode;
        final boolean dclMask;
        byte[] stored;
        int extraFlags;
        Member(String name, byte[] plain, boolean single, boolean compressed, boolean encrypted, boolean fixed) {
            this(name, plain, single, compressed, encrypted, fixed, false, false);
        }
        Member(String name, byte[] plain, boolean single, boolean compressed, boolean encrypted,
               boolean fixed, boolean implode) {
            this(name, plain, single, compressed, encrypted, fixed, implode, false);
        }
        Member(String name, byte[] plain, boolean single, boolean compressed, boolean encrypted,
               boolean fixed, boolean implode, boolean dclMask) {
            this.name = name;
            this.plain = plain;
            this.single = single;
            this.compressed = compressed;
            this.encrypted = encrypted;
            this.fixed = fixed;
            this.implode = implode;
            this.dclMask = dclMask;
        }
    }

    static Member raw(String name, byte[] content) {
        return new Member(name, content, true, false, false, false);
    }

    /** Legacy MPQ_FILE_IMPLODE (no per-sector compression byte). */
    static Member dcl(String name, byte[] content, boolean single) {
        return new Member(name, content, single, false, false, false, true);
    }

    /** Modern single-unit COMPRESS with a 0x08 prefix. */
    static Member dclSingle(String name, byte[] content) {
        return new Member(name, content, true, true, false, false, false, true);
    }

    /** Modern multi-sector COMPRESS with a 0x08 prefix on each sector. */
    static Member dclSectors(String name, byte[] content) {
        return new Member(name, content, false, true, false, false, false, true);
    }

    static byte[] archive(int prefix, Member... members) throws IOException {
        int hashCount = 8;
        while (hashCount < members.length * 2) hashCount *= 2;
        byte[] hashes = new byte[hashCount * 16];
        Arrays.fill(hashes, (byte) 0xff);
        byte[] blocks = new byte[members.length * 16];
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (int i = 0; i < members.length; i++) {
            Member member = members[i];
            int offset = 32 + payload.size();
            int key = hash(member.name.substring(member.name.lastIndexOf('\\') + 1), 3);
            if (member.fixed) key = (key + offset) ^ member.plain.length;
            byte[] stored = member.stored != null ? member.stored : store(member, key);
            payload.write(stored);
            putInt(blocks, i * 16, offset);
            putInt(blocks, i * 16 + 4, stored.length);
            putInt(blocks, i * 16 + 8, member.plain.length);
            int flags = EXISTS | member.extraFlags | (member.single ? SINGLE : 0)
                    | (member.compressed ? COMPRESS : 0) | (member.implode ? IMPLODE : 0)
                    | (member.encrypted ? ENCRYPTED : 0) | (member.fixed ? FIX_KEY : 0);
            putInt(blocks, i * 16 + 12, flags);
            int slot = hash(member.name, 0) & (hashCount - 1);
            while (getInt(hashes, slot * 16 + 12) != -1) slot = (slot + 1) & (hashCount - 1);
            putInt(hashes, slot * 16, hash(member.name, 1));
            putInt(hashes, slot * 16 + 4, hash(member.name, 2));
            putInt(hashes, slot * 16 + 8, 0);
            putInt(hashes, slot * 16 + 12, i);
        }
        int hashOffset = 32 + payload.size();
        int blockOffset = hashOffset + hashes.length;
        byte[] result = new byte[prefix + blockOffset + blocks.length];
        if (prefix >= 4) System.arraycopy(new byte[]{'H', 'M', '3', 'W'}, 0, result, 0, 4);
        putInt(result, prefix, 0x1a51504d);
        putInt(result, prefix + 4, 32);
        putInt(result, prefix + 8, result.length - prefix);
        result[prefix + 14] = 0; // 512-byte sectors exercise multiple-sector paths in small fixtures
        putInt(result, prefix + 16, hashOffset);
        putInt(result, prefix + 20, blockOffset);
        putInt(result, prefix + 24, hashCount);
        putInt(result, prefix + 28, members.length);
        System.arraycopy(payload.toByteArray(), 0, result, prefix + 32, payload.size());
        encrypt(hashes, 0, hashes.length, hash("(hash table)", 3));
        encrypt(blocks, 0, blocks.length, hash("(block table)", 3));
        System.arraycopy(hashes, 0, result, prefix + hashOffset, hashes.length);
        System.arraycopy(blocks, 0, result, prefix + blockOffset, blocks.length);
        return result;
    }

    private static byte[] store(Member member, int key) throws IOException {
        if (member.single) {
            byte[] bytes;
            if (member.dclMask) {
                byte[] compressed = dclCompress(member.plain);
                bytes = compressed.length < member.plain.length ? prefix(8, compressed) : member.plain.clone();
            }
            else if (member.implode) bytes = dclCompress(member.plain);
            else if (member.compressed) bytes = compressOrRaw(member.plain);
            else bytes = member.plain.clone();
            if (member.encrypted) encrypt(bytes, 0, bytes.length, key);
            return bytes;
        }
        int count = (member.plain.length + 511) / 512;
        if (!member.compressed && !member.implode) {
            byte[] bytes = member.plain.clone();
            if (member.encrypted) {
                for (int i = 0; i < count; i++) encrypt(bytes, i * 512, Math.min(512, bytes.length - i * 512), key + i);
            }
            return bytes;
        }
        byte[] offsets = new byte[(count + 1) * 4];
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int i = 0; i < count; i++) {
            putInt(offsets, i * 4, offsets.length + data.size());
            byte[] plain = Arrays.copyOfRange(member.plain, i * 512, Math.min(member.plain.length, (i + 1) * 512));
            byte[] sector;
            if (member.implode) sector = dclOrRaw(plain);
            else if (member.dclMask) sector = dclOrRaw(plain);
            else sector = compressOrRaw(plain);
            if (member.dclMask && sector.length < plain.length) sector = prefix(8, sector);
            if (member.encrypted) encrypt(sector, 0, sector.length, key + i);
            data.write(sector);
        }
        putInt(offsets, count * 4, offsets.length + data.size());
        if (member.encrypted) encrypt(offsets, 0, offsets.length, key - 1);
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        packed.write(offsets);
        data.writeTo(packed);
        return packed.toByteArray();
    }

    static byte[] prefix(int value, byte[] bytes) {
        byte[] result = new byte[bytes.length + 1];
        result[0] = (byte) value;
        System.arraycopy(bytes, 0, result, 1, bytes.length);
        return result;
    }

    private static byte[] dclOrRaw(byte[] plain) {
        byte[] compressed = dclCompress(plain);
        return compressed.length < plain.length ? compressed : plain.clone();
    }

    static byte[] zlib(byte[] data) {
        Deflater deflater = new Deflater(9);
        try {
            deflater.setInput(data);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(2);
            byte[] chunk = new byte[1024];
            while (!deflater.finished()) {
                int count = deflater.deflate(chunk);
                out.write(chunk, 0, count);
            }
            return out.toByteArray();
        } finally { deflater.end(); }
    }

    private static final int[] LEN_BASE = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 0x0A, 0x0E, 0x16, 0x26, 0x46, 0x86, 0x106
    };
    private static final int[] LEN_BITS = {3, 2, 3, 3, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 7, 7};
    private static final int[] LEN_CODE = {5, 3, 1, 6, 0x0A, 2, 0x0C, 0x14, 4, 0x18, 8, 0x30, 0x10, 0x20, 0x40, 0};
    private static final int[] EX_LEN_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8};

    /** Minimal binary-mode DCL encoder: literal runs and distance-1 matches. */
    static byte[] dclCompress(byte[] plain) {
        DclWriter writer = new DclWriter();
        int at = 0;
        while (at < plain.length) {
            int run = 1;
            while (at + run < plain.length && plain[at + run] == plain[at] && run < 519) run++;
            if (run >= 3) {
                writer.literal(plain[at] & 255);
                int remaining = run - 1;
                at++;
                while (remaining > 0) {
                    int chunk = Math.min(remaining, 518);
                    writer.match(chunk, 1);
                    remaining -= chunk;
                    at += chunk;
                }
            } else {
                writer.literal(plain[at] & 255);
                at++;
            }
        }
        writer.end();
        return writer.finish();
    }

    private static final class DclWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int current;
        private int count;

        void literal(int value) {
            bit(0);
            bits(value, 8);
        }

        void match(int length, int distance) {
            int value = length - 2;
            int code = -1;
            for (int i = 0; i < 16; i++) {
                int maximum = LEN_BASE[i] + (1 << EX_LEN_BITS[i]) - 1;
                if (value >= LEN_BASE[i] && value <= maximum) { code = i; break; }
            }
            if (code < 0) throw new IllegalArgumentException("DCL match length");
            bit(1);
            bits(LEN_CODE[code], LEN_BITS[code]);
            bits(value - LEN_BASE[code], EX_LEN_BITS[code]);
            if (distance < 1 || distance > 4096) throw new IllegalArgumentException("DCL distance");
            int lowBits = length == 2 ? 2 : 4;
            int distanceValue = distance - 1;
            int codeIndex = distanceValue >>> lowBits;
            int distanceCode = DIST_CODE[codeIndex];
            bits(distanceCode, DIST_BITS[codeIndex]);
            bits(distanceValue & ((1 << lowBits) - 1), lowBits);
        }

        void end() {
            // Token 0x305: length code 15 with extra 0xFF.
            bit(1);
            bits(LEN_CODE[15], LEN_BITS[15]);
            bits(0xFF, EX_LEN_BITS[15]);
        }

        private void bit(int value) {
            current |= (value & 1) << count;
            if (++count == 8) {
                out.write(current);
                current = 0;
                count = 0;
            }
        }

        private void bits(int value, int count) {
            for (int i = 0; i < count; i++) bit(value >>> i);
        }

        byte[] finish() {
            if (count != 0) out.write(current);
            byte[] stream = out.toByteArray();
            byte[] result = new byte[stream.length + 2];
            result[0] = 0; // binary mode
            result[1] = 4; // 1 KiB dictionary
            System.arraycopy(stream, 0, result, 2, stream.length);
            return result;
        }
    }

    private static final int[] DIST_BITS = {
            2, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 6, 6, 6, 6, 6,
            6, 6, 6, 6, 6, 6, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
            7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
            8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8
    };
    private static final int[] DIST_CODE = {
            0x03, 0x0D, 0x05, 0x19, 0x09, 0x11, 0x01, 0x3E, 0x1E, 0x2E, 0x0E, 0x36, 0x16, 0x26, 0x06, 0x3A,
            0x1A, 0x2A, 0x0A, 0x32, 0x12, 0x22, 0x42, 0x02, 0x7C, 0x3C, 0x5C, 0x1C, 0x6C, 0x2C, 0x4C, 0x0C,
            0x74, 0x34, 0x54, 0x14, 0x64, 0x24, 0x44, 0x04, 0x78, 0x38, 0x58, 0x18, 0x68, 0x28, 0x48, 0x08,
            0xF0, 0x70, 0xB0, 0x30, 0xD0, 0x50, 0x90, 0x10, 0xE0, 0x60, 0xA0, 0x20, 0xC0, 0x40, 0x80, 0x00
    };

    private static byte[] compressOrRaw(byte[] plain) {
        byte[] compressed = zlib(plain);
        return compressed.length < plain.length ? compressed : plain.clone();
    }

    static byte[] w3i(int version) throws IOException { return w3i(version, "TRIGSTR_001", 2, 1); }

    static byte[] w3i(int version, String name, int playerCount, int forceCount) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        integer(out, version); integer(out, 3); integer(out, 6061);
        string(out, name); string(out, "TRIGSTR_2"); string(out, "TRIGSTR_3"); string(out, "2 players");
        out.write(new byte[48]);
        integer(out, 96); integer(out, 64); integer(out, 4 | 32 | 64);
        out.write('L'); integer(out, -1);
        if (version == 25) string(out, "loading.mdx");
        string(out, "load text"); string(out, "load title"); string(out, "load subtitle");
        integer(out, 0);
        if (version == 25) string(out, "prologue.mdx");
        string(out, "prologue text"); string(out, "prologue title"); string(out, "prologue subtitle");
        if (version == 25) {
            out.write(new byte[24]); string(out, "Default"); out.write('L'); out.write(new byte[4]);
        }
        integer(out, playerCount);
        if (playerCount >= 0 && playerCount <= 32) {
            for (int i = 0; i < playerCount; i++) {
                integer(out, i); integer(out, i == 0 ? 1 : 2); integer(out, i == 0 ? 1 : 5);
                integer(out, i == 0 ? 2 : 1); string(out, "TRIGSTR_4"); out.write(new byte[16]);
            }
        }
        integer(out, forceCount);
        if (forceCount >= 0 && forceCount <= 32) {
            for (int i = 0; i < forceCount; i++) {
                integer(out, 0x09); integer(out, 3); string(out, "TRIGSTR_5");
            }
        }
        return out.toByteArray();
    }

    static byte[] wts() {
        return ("\ufeff// fixture\r\nSTRING 001\r\n{\r\n|cffffcc00测试地图|r\r\n}\r\n"
                + "STRING 2 {Author}\nSTRING 3\n{\nLine one\nLine {two}\n}\n"
                + "STRING 4 {Player}\nSTRING 5 {Team}").getBytes(StandardCharsets.UTF_8);
    }

    static void integer(ByteArrayOutputStream out, int value) {
        out.write(value); out.write(value >>> 8); out.write(value >>> 16); out.write(value >>> 24);
    }

    static void string(ByteArrayOutputStream out, String value) throws IOException {
        out.write(value.getBytes(StandardCharsets.UTF_8)); out.write(0);
    }

    static void putInt(byte[] bytes, int at, int value) {
        for (int i = 0; i < 4; i++) bytes[at + i] = (byte) (value >>> (i * 8));
    }

    static int getInt(byte[] bytes, int at) {
        return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8)
                | ((bytes[at + 2] & 255) << 16) | ((bytes[at + 3] & 255) << 24);
    }

    // Independent encryptor used only to generate standard MPQ tables/sectors.
    static int hash(String name, int type) {
        int first = 0x7fed7fed;
        int second = 0xeeeeeeee;
        for (int i = 0; i < name.length(); i++) {
            int c = Character.toUpperCase(name.charAt(i));
            first = CRYPT[(type << 8) + c] ^ (first + second);
            second = c + first + second * 33 + 3;
        }
        return first;
    }

    static void encrypt(byte[] bytes, int offset, int length, int key) {
        int seed = 0xeeeeeeee;
        for (int at = offset; at + 4 <= offset + length; at += 4) {
            seed += CRYPT[0x400 + (key & 255)];
            int plain = getInt(bytes, at);
            putInt(bytes, at, plain ^ (key + seed));
            key = ((~key << 21) + 0x11111111) | (key >>> 11);
            seed = plain + seed * 33 + 3;
        }
    }

    private static int[] cryptTable() {
        int[] values = new int[1280];
        int seed = 0x100001;
        for (int i = 0; i < 256; i++) {
            for (int j = 0; j < 5; j++) {
                seed = (seed * 125 + 3) % 0x2aaaab;
                int upper = (seed & 0xffff) << 16;
                seed = (seed * 125 + 3) % 0x2aaaab;
                values[j * 256 + i] = upper | (seed & 0xffff);
            }
        }
        return values;
    }
}
