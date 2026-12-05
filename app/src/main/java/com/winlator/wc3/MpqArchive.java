package com.winlator.wc3;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Bounded, read-only MPQ version 0 reader. Supports raw/zlib/PKWARE-DCL members,
 * encrypted tables and members, and single-unit/sector storage. Other codecs fail
 * explicitly. Archive offsets are relative to the embedded MPQ header, never to the
 * map prefix.
 */
public final class MpqArchive implements Closeable {
    public static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_TABLE_ENTRIES = 131072;
    private static final int MAX_HEADER_SCAN_BYTES = 1024 * 1024;
    private static final int MAX_SECTORS = 65536;
    private static final int EXISTS = 0x80000000;
    private static final int IMPLODE = 0x00000100;
    private static final int COMPRESS = 0x00000200;
    private static final int ENCRYPTED = 0x00010000;
    private static final int FIX_KEY = 0x00020000;
    private static final int SINGLE_UNIT = 0x01000000;
    private static final int SECTOR_CRC = 0x04000000;
    private static final int SUPPORTED_FLAGS = EXISTS | IMPLODE | COMPRESS | ENCRYPTED | FIX_KEY
            | SINGLE_UNIT | SECTOR_CRC;
    private static final int[] CRYPT = createCryptTable();

    // PKWARE DCL (implode) tables from the published format. Binary mode only; ASCII
    // mode is rejected explicitly because Warcraft III maps use binary mode.
    private static final int[] DCL_DIST_BITS = {
            2, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 6, 6, 6, 6, 6,
            6, 6, 6, 6, 6, 6, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
            7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7,
            8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8
    };
    private static final int[] DCL_DIST_CODE = {
            0x03, 0x0D, 0x05, 0x19, 0x09, 0x11, 0x01, 0x3E, 0x1E, 0x2E, 0x0E, 0x36, 0x16, 0x26, 0x06, 0x3A,
            0x1A, 0x2A, 0x0A, 0x32, 0x12, 0x22, 0x42, 0x02, 0x7C, 0x3C, 0x5C, 0x1C, 0x6C, 0x2C, 0x4C, 0x0C,
            0x74, 0x34, 0x54, 0x14, 0x64, 0x24, 0x44, 0x04, 0x78, 0x38, 0x58, 0x18, 0x68, 0x28, 0x48, 0x08,
            0xF0, 0x70, 0xB0, 0x30, 0xD0, 0x50, 0x90, 0x10, 0xE0, 0x60, 0xA0, 0x20, 0xC0, 0x40, 0x80, 0x00
    };
    private static final int[] DCL_EX_LEN_BITS = {0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8};
    private static final int[] DCL_LEN_BASE = {
            0x0000, 0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006, 0x0007,
            0x0008, 0x000A, 0x000E, 0x0016, 0x0026, 0x0046, 0x0086, 0x0106
    };
    private static final int[] DCL_LEN_BITS = {3, 2, 3, 3, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 7, 7};
    private static final int[] DCL_LEN_CODE = {
            0x05, 0x03, 0x01, 0x06, 0x0A, 0x02, 0x0C, 0x14,
            0x04, 0x18, 0x08, 0x30, 0x10, 0x20, 0x40, 0x00
    };
    private static final int[] DCL_LENGTH_CODES = new int[256];
    private static final int[] DCL_DIST_POS_CODES = new int[256];
    static {
        fillDclTable(DCL_LENGTH_CODES, DCL_LEN_CODE, DCL_LEN_BITS);
        fillDclTable(DCL_DIST_POS_CODES, DCL_DIST_CODE, DCL_DIST_BITS);
    }

    private final RandomAccessFile file;
    private long headerOffset;
    private long archiveSize;
    private int headerSize;
    private int sectorSize;
    private int[] hashes;
    private int[] blocks;
    private boolean closed;

    public MpqArchive(File source) throws IOException {
        if (source == null) throw new IOException("Missing MPQ file");
        file = new RandomAccessFile(source, "r");
        try {
            readHeaderAndTables();
        } catch (IOException | RuntimeException e) {
            try { file.close(); } catch (IOException closeError) { e.addSuppressed(closeError); }
            throw e;
        }
    }

    /** Returns null only when the requested member is absent. */
    public synchronized byte[] readFile(String name, int maxBytes) throws IOException {
        checkOpen();
        checkInterrupted();
        if (maxBytes < 0) throw new IOException("Negative MPQ output limit");
        String normalized = normalizeName(name);
        int blockIndex = findBlock(normalized);
        if (blockIndex < 0) return null;
        int at = blockIndex * 4;
        long offset = unsigned(blocks[at]);
        long packedSize = unsigned(blocks[at + 1]);
        long outputSize = unsigned(blocks[at + 2]);
        int flags = blocks[at + 3];
        if ((flags & EXISTS) == 0) throw new IOException("MPQ hash references a missing block");
        if ((flags & ~SUPPORTED_FLAGS) != 0) throw new IOException("Unsupported MPQ member flags");
        if ((flags & FIX_KEY) != 0 && (flags & ENCRYPTED) == 0) {
            throw new IOException("MPQ fixed key without encryption");
        }
        boolean single = (flags & SINGLE_UNIT) != 0;
        boolean legacyImplode = (flags & IMPLODE) != 0;
        boolean compressed = (flags & COMPRESS) != 0;
        if (legacyImplode && compressed) throw new IOException("Conflicting MPQ compression flags");
        compressed = compressed || legacyImplode;
        boolean hasCrc = (flags & SECTOR_CRC) != 0;
        if (hasCrc && (single || !compressed)) throw new IOException("Invalid MPQ sector checksum flags");
        if (outputSize > Math.min(maxBytes, MAX_FILE_BYTES)) throw new IOException("MPQ member exceeds output limit");
        checkRange(offset, packedSize);
        int size = (int) outputSize;
        if (size == 0) {
            if (packedSize != 0) throw new IOException("Invalid empty MPQ member");
            return new byte[0];
        }
        int key = hash(normalized.substring(normalized.lastIndexOf('\\') + 1), 3);
        if ((flags & FIX_KEY) != 0) key = (key + (int) offset) ^ size;
        boolean encrypted = (flags & ENCRYPTED) != 0;
        if (single) {
            if (packedSize > size || packedSize == 0) throw new IOException("Invalid MPQ single-unit size");
            byte[] data = readAt(offset, (int) packedSize);
            if (encrypted) decrypt(data, key);
            return decodeSector(data, size, compressed, legacyImplode);
        }

        int count = (int) ((outputSize + sectorSize - 1) / sectorSize);
        if (count > MAX_SECTORS) throw new IOException("Too many MPQ sectors");
        if (!compressed) {
            if (packedSize != size) throw new IOException("Invalid raw MPQ member size");
            byte[] result = readAt(offset, size);
            if (encrypted) {
                for (int i = 0, start = 0; i < count; i++, start += sectorSize) {
                    checkInterrupted();
                    decrypt(result, start, Math.min(sectorSize, size - start), key + i);
                }
            }
            return result;
        }

        int tableBytes = (count + 1 + (hasCrc ? 1 : 0)) * 4;
        long maximumPacked = outputSize + tableBytes + (hasCrc ? count * 4L : 0);
        if (packedSize < tableBytes || packedSize > maximumPacked) {
            throw new IOException("Invalid MPQ sector table size");
        }
        byte[] offsets = readAt(offset, tableBytes);
        if (encrypted) decrypt(offsets, key - 1);
        long previous = unsigned(intAt(offsets, 0));
        if (previous != tableBytes) throw new IOException("Invalid MPQ first sector offset");
        for (int i = 1; i < tableBytes / 4; i++) {
            long next = unsigned(intAt(offsets, i * 4));
            if (next < previous || next > packedSize) throw new IOException("Invalid MPQ sector offsets");
            previous = next;
        }
        if (previous != packedSize) throw new IOException("MPQ sectors do not span the block");
        if (hasCrc) {
            long crcBytes = packedSize - unsigned(intAt(offsets, count * 4));
            if (crcBytes > count * 4L) throw new IOException("Invalid MPQ checksum sector size");
        }
        byte[] result = new byte[size];
        int written = 0;
        for (int i = 0; i < count; i++) {
            checkInterrupted();
            long start = unsigned(intAt(offsets, i * 4));
            long end = unsigned(intAt(offsets, (i + 1) * 4));
            int expected = Math.min(sectorSize, size - written);
            if (end <= start || end - start > expected) throw new IOException("Invalid MPQ sector length");
            byte[] sector = readAt(offset + start, (int) (end - start));
            if (encrypted) decrypt(sector, key + i);
            byte[] decoded = decodeSector(sector, expected, true, legacyImplode);
            System.arraycopy(decoded, 0, result, written, expected);
            written += expected;
        }
        return result;
    }

    private void readHeaderAndTables() throws IOException {
        long length = file.length();
        if (length < 32 || length > 0xffffffffL + MAX_HEADER_SCAN_BYTES) {
            throw new IOException("Invalid MPQ file size");
        }
        headerOffset = -1;
        byte[] signature = new byte[4];
        for (long position = 0; position <= Math.min(length - 32, MAX_HEADER_SCAN_BYTES); position += 512) {
            checkInterrupted();
            file.seek(position);
            file.readFully(signature);
            if (intAt(signature, 0) == 0x1a51504d) {
                headerOffset = position;
                break;
            }
        }
        if (headerOffset < 0) throw new IOException("No MPQ header in the first MiB of the map");
        byte[] header = new byte[32];
        file.seek(headerOffset);
        file.readFully(header);
        headerSize = intAt(header, 4);
        archiveSize = unsigned(intAt(header, 8));
        int version = ushortAt(header, 12);
        int shift = ushortAt(header, 14);
        if (version != 0) throw new IOException("Unsupported MPQ version: " + version);
        if (headerSize < 32 || headerSize > 4096 || archiveSize < headerSize
                || archiveSize > length - headerOffset || shift > 11) {
            throw new IOException("Invalid MPQ header bounds");
        }
        sectorSize = 512 << shift;
        int hashCount = checkedCount(unsigned(intAt(header, 24)));
        int blockCount = checkedCount(unsigned(intAt(header, 28)));
        if (hashCount == 0 || (hashCount & (hashCount - 1)) != 0) {
            throw new IOException("MPQ hash table size must be a power of two");
        }
        long hashOffset = unsigned(intAt(header, 16));
        long blockOffset = unsigned(intAt(header, 20));
        hashTableOffset = hashOffset;
        blockTableOffset = blockOffset;
        long hashEnd = hashOffset + hashCount * 16L;
        long blockEnd = blockOffset + blockCount * 16L;
        if (blockCount > 0 && hashOffset < blockEnd && blockOffset < hashEnd) {
            throw new IOException("Overlapping MPQ tables");
        }
        hashes = readTable(hashOffset, hashCount, "(hash table)");
        blocks = readTable(blockOffset, blockCount, "(block table)");
        for (int i = 0; i < hashCount; i++) {
            int index = hashes[i * 4 + 3];
            if (index != -1 && index != -2 && (index < 0 || index >= blockCount)) {
                throw new IOException("Invalid MPQ hash block index");
            }
        }
        for (int i = 0; i < blockCount; i++) {
            int at = i * 4;
            if ((blocks[at + 3] & EXISTS) != 0) {
                long offset = unsigned(blocks[at]);
                long packed = unsigned(blocks[at + 1]);
                checkRange(offset, packed);
                if (packed != 0 && ((offset < hashEnd && hashOffset < offset + packed)
                        || (offset < blockEnd && blockOffset < offset + packed))) {
                    throw new IOException("MPQ member overlaps a table");
                }
            }
        }
    }

    private int[] readTable(long offset, int count, String name) throws IOException {
        byte[] bytes = readAt(offset, count * 16);
        decrypt(bytes, hash(name, 3));
        int[] values = new int[count * 4];
        for (int i = 0; i < values.length; i++) values[i] = intAt(bytes, i * 4);
        return values;
    }

    /** Pack-internal view used by {@link MpqWriter} to repack without re-parsing. */
    static final class Layout {
        final long headerOffset;
        final int headerSize;
        final long archiveSize;
        final int sectorSize;
        final int[] hashes;
        final int[] blocks;
        final byte[] header;
        final long hashOffset;
        final long blockOffset;

        Layout(long headerOffset, int headerSize, long archiveSize, int sectorSize,
               int[] hashes, int[] blocks, byte[] header, long hashOffset, long blockOffset) {
            this.headerOffset = headerOffset;
            this.headerSize = headerSize;
            this.archiveSize = archiveSize;
            this.sectorSize = sectorSize;
            this.hashes = hashes;
            this.blocks = blocks;
            this.header = header;
            this.hashOffset = hashOffset;
            this.blockOffset = blockOffset;
        }
    }

    private long hashTableOffset;
    private long blockTableOffset;

    synchronized Layout layout() throws IOException {
        checkOpen();
        // The header is not part of the data area, so it is read directly rather than via readAt.
        byte[] header = new byte[headerSize];
        file.seek(headerOffset);
        file.readFully(header);
        return new Layout(headerOffset, headerSize, archiveSize, sectorSize, hashes, blocks, header,
            hashTableOffset, blockTableOffset);
    }

    /** The whole data area verbatim, from the end of the header to the first table. */
    synchronized byte[] dataArea(long length) throws IOException {
        checkOpen();
        if (length < 0 || length > MAX_FILE_BYTES) throw new IOException("Invalid MPQ data area size");
        if (length == 0) return new byte[0];
        byte[] data = new byte[(int) length];
        file.seek(headerOffset + headerSize);
        file.readFully(data);
        return data;
    }

    /** Resolves a member to its block index, or -1. Package-visible for {@link MpqWriter}. */
    synchronized int blockIndexOf(String name) throws IOException {
        checkOpen();
        return findBlock(normalizeName(name));
    }

    /** Raw stored bytes of a block, exactly as they sit in the archive. */
    synchronized byte[] rawBlock(int blockIndex) throws IOException {
        checkOpen();
        if (blockIndex < 0 || blockIndex >= blocks.length / 4) throw new IOException("Invalid MPQ block index");
        int at = blockIndex * 4;
        long offset = unsigned(blocks[at]);
        long packedSize = unsigned(blocks[at + 1]);
        if ((blocks[at + 3] & EXISTS) == 0) return new byte[0];
        checkRange(offset, packedSize);
        return readAt(offset, (int) packedSize);
    }

    /** File length and the bytes preceding the MPQ header, preserved verbatim by a repack. */
    synchronized byte[] prefix() throws IOException {
        checkOpen();
        if (headerOffset <= 0) return new byte[0];
        byte[] data = new byte[(int) headerOffset];
        file.seek(0);
        file.readFully(data);
        return data;
    }

    /** Bytes after the declared archive end, such as a detached signature. */
    synchronized byte[] trailing() throws IOException {
        checkOpen();
        long start = headerOffset + archiveSize;
        long length = file.length() - start;
        if (length <= 0) return new byte[0];
        if (length > MAX_FILE_BYTES) throw new IOException("MPQ trailing data exceeds limit");
        byte[] data = new byte[(int) length];
        file.seek(start);
        file.readFully(data);
        return data;
    }

    static int hashName(String name, int kind) { return hash(name, kind); }

    static void encryptBlock(byte[] bytes, int key) { encrypt(bytes, key); }

    private static void encrypt(byte[] bytes, int key) {
        // StormLib EncryptBlock: the seed advances from the plaintext word, which is what
        // separates it from decryption. Both use the same table and key schedule.
        int seed = 0xeeeeeeee;
        for (int i = 0; i + 4 <= bytes.length; i += 4) {
            seed += CRYPT[0x400 + (key & 255)];
            int plain = intAt(bytes, i);
            int value = plain ^ (key + seed);
            key = ((~key << 21) + 0x11111111) | (key >>> 11);
            seed = plain + seed + (seed << 5) + 3;
            bytes[i] = (byte) value;
            bytes[i + 1] = (byte) (value >>> 8);
            bytes[i + 2] = (byte) (value >>> 16);
            bytes[i + 3] = (byte) (value >>> 24);
        }
    }

    static void putInt(byte[] data, int at, int value) {
        data[at] = (byte) value;
        data[at + 1] = (byte) (value >>> 8);
        data[at + 2] = (byte) (value >>> 16);
        data[at + 3] = (byte) (value >>> 24);
    }

    private int findBlock(String name) {
        int count = hashes.length / 4;
        int start = hash(name, 0) & (count - 1);
        int a = hash(name, 1);
        int b = hash(name, 2);
        int fallback = -1;
        for (int probe = 0; probe < count; probe++) {
            int at = ((start + probe) & (count - 1)) * 4;
            int block = hashes[at + 3];
            if (block == -1) break;
            if (block == -2 || hashes[at] != a || hashes[at + 1] != b) continue;
            if (hashes[at + 2] == 0) return block;
            if (fallback < 0) fallback = block;
        }
        return fallback;
    }

    private byte[] readAt(long offset, int length) throws IOException {
        checkRange(offset, length);
        byte[] data = new byte[length];
        file.seek(headerOffset + offset);
        file.readFully(data);
        return data;
    }

    private void checkRange(long offset, long length) throws IOException {
        if (offset < headerSize || length < 0 || offset > archiveSize || length > archiveSize - offset) {
            throw new IOException("MPQ data lies outside the archive");
        }
    }

    private static int checkedCount(long value) throws IOException {
        if (value > MAX_TABLE_ENTRIES) throw new IOException("MPQ table exceeds entry limit");
        return (int) value;
    }

    private static byte[] decodeSector(byte[] data, int expected, boolean compressed,
                                       boolean legacyImplode) throws IOException {
        if (!compressed) {
            if (data.length != expected) throw new IOException("Invalid MPQ stored sector size");
            return data;
        }
        // MPQ may store an incompressible sector verbatim even when compression is flagged.
        if (data.length == expected) return data;
        if (data.length < 2 || data.length > expected) {
            throw new IOException("Invalid MPQ compressed sector size");
        }
        if (legacyImplode) return explodeDcl(data, 0, data.length, expected);
        int mask = data[0] & 255;
        if (mask == 0x02) return inflateZlib(data, 1, data.length, expected);
        if (mask == 0x08) return explodeDcl(data, 1, data.length, expected);
        throw new IOException("Unsupported MPQ compression mask: 0x" + Integer.toHexString(mask));
    }

    private static byte[] inflateZlib(byte[] data, int offset, int end, int expected) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data, offset, end - offset);
            byte[] result = new byte[expected];
            int done = 0;
            while (done < expected && !inflater.finished()) {
                checkInterrupted();
                int count = inflater.inflate(result, done, expected - done);
                if (count == 0) throw new IOException("Truncated or invalid MPQ zlib stream");
                done += count;
            }
            // An exact-size output must also consume its checksum/end marker, without extra output.
            if (done == expected && !inflater.finished()) {
                if (inflater.inflate(new byte[1]) != 0 || !inflater.finished()) {
                    throw new IOException("MPQ zlib output exceeds declared size");
                }
            }
            if (done != expected || !inflater.finished() || inflater.getRemaining() != 0) {
                throw new IOException("MPQ zlib stream length mismatch");
            }
            return result;
        } catch (DataFormatException e) {
            throw new IOException("Invalid MPQ zlib data", e);
        } finally {
            inflater.end();
        }
    }

    /**
     * Decodes legacy PKWARE Data Compression Library (DCL) binary streams. The
     * algorithm and constant tables follow the public format and Apache Commons
     * Compress' ExplodingInputStream (Apache-2.0); this implementation is bounded
     * by the caller's declared output size and rejects truncation/overproduction.
     */
    private static byte[] explodeDcl(byte[] data, int offset, int end, int expected) throws IOException {
        int available = end - offset;
        if (available < 4) throw new IOException("Truncated PKWARE DCL header");
        int compressionType = data[offset] & 255;
        if (compressionType != 0) {
            throw new IOException("Unsupported PKWARE DCL mode: " + compressionType);
        }
        int dictionaryBits = data[offset + 1] & 255;
        if (dictionaryBits < 4 || dictionaryBits > 6) {
            throw new IOException("Invalid PKWARE DCL dictionary size");
        }
        // DCL selector 4/5/6 denotes 1 KiB, 2 KiB or 4 KiB of history.
        int dictionarySize = 1024 << (dictionaryBits - 4);
        DclBitReader bits = new DclBitReader(data, offset + 2, end);
        byte[] history = new byte[1 << 16];
        int write = 0;
        byte[] result = new byte[expected];
        int output = 0;
        while (true) {
            checkInterrupted();
            int decision = bits.readBits(1);
            if (decision < 0) throw new IOException("Truncated PKWARE DCL stream");
            if (decision == 0) {
                if (output >= expected) throw new IOException("PKWARE DCL output exceeds declared size");
                int literal = bits.readBits(8);
                if (literal < 0) throw new IOException("Truncated PKWARE DCL literal");
                result[output++] = (byte) literal;
                history[write++ & 0xffff] = (byte) literal;
                continue;
            }

            int lengthCode = DCL_LENGTH_CODES[bits.peekBits(8)];
            bits.skip(DCL_LEN_BITS[lengthCode]);
            int token;
            int extraBits = DCL_EX_LEN_BITS[lengthCode];
            if (extraBits == 0) {
                token = lengthCode + 0x100;
            } else {
                int extra = bits.readBits(extraBits);
                if (extra < 0) throw new IOException("Truncated PKWARE DCL length");
                token = DCL_LEN_BASE[lengthCode] + extra + 0x100;
            }
            if (token >= 0x305) {
                if (token == 0x305 && output == expected) return result;
                throw new IOException(token == 0x305
                        ? "PKWARE DCL stream ended before declared size"
                        : "Invalid PKWARE DCL token");
            }

            int repeatLength = token - 0xfe;
            int distanceCode = DCL_DIST_POS_CODES[bits.peekBits(8)];
            bits.skip(DCL_DIST_BITS[distanceCode]);
            int lowBits = repeatLength == 2 ? 2 : dictionaryBits;
            int low = bits.readBits(lowBits);
            if (low < 0) throw new IOException("Truncated PKWARE DCL distance");
            int distance = ((distanceCode << lowBits) | (low & ((1 << lowBits) - 1))) + 1;
            if (distance > dictionarySize) throw new IOException("Invalid PKWARE DCL distance");
            if (output > expected - repeatLength) {
                throw new IOException("PKWARE DCL output exceeds declared size");
            }
            int source = write - distance;
            for (int i = 0; i < repeatLength; i++) {
                byte value = history[source++ & 0xffff];
                result[output++] = value;
                history[write++ & 0xffff] = value;
            }
        }
    }

    private static final class DclBitReader {
        private final byte[] data;
        private final int end;
        private int position;
        private int buffer;
        private int count;

        DclBitReader(byte[] data, int position, int end) {
            this.data = data;
            this.position = position;
            this.end = end;
        }

        /** Reads exactly n (0..8) bits, or returns -1 when the stream is exhausted. */
        int readBits(int n) {
            while (count < n) {
                if (position >= end) return -1;
                buffer |= (data[position++] & 255) << count;
                count += 8;
            }
            int value = buffer & ((1 << n) - 1);
            buffer >>>= n;
            count -= n;
            return value;
        }

        /** Peeks up to 8 bits, zero-padding only for table indexing; skip validates. */
        int peekBits(int n) {
            while (count < n && position < end) {
                buffer |= (data[position++] & 255) << count;
                count += 8;
            }
            return buffer & ((1 << n) - 1);
        }

        void skip(int n) throws IOException {
            if (readBits(n) < 0) throw new IOException("Truncated PKWARE DCL bit stream");
        }
    }

    private static void fillDclTable(int[] positions, int[] codes, int[] lengths) {
        for (int i = 0; i < codes.length; i++) {
            int step = 1 << lengths[i];
            for (int index = codes[i]; index < 256; index += step) positions[index] = i;
        }
    }

    private static String normalizeName(String name) throws IOException {
        if (name == null || name.isEmpty() || name.length() > 1024) throw new IOException("Invalid MPQ filename");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == 0 || c > 127) throw new IOException("Unsupported MPQ filename encoding");
        }
        return name.replace('/', '\\');
    }

    private static int hash(String name, int kind) {
        int seed1 = 0x7fed7fed;
        int seed2 = 0xeeeeeeee;
        for (byte value : name.getBytes(StandardCharsets.US_ASCII)) {
            int c = value & 255;
            if (c >= 'a' && c <= 'z') c -= 32;
            seed1 = CRYPT[(kind << 8) + c] ^ (seed1 + seed2);
            seed2 = c + seed1 + seed2 + (seed2 << 5) + 3;
        }
        return seed1;
    }

    private static void decrypt(byte[] bytes, int key) {
        decrypt(bytes, 0, bytes.length, key);
    }

    private static void decrypt(byte[] bytes, int offset, int length, int key) {
        int seed = 0xeeeeeeee;
        for (int i = offset; i + 4 <= offset + length; i += 4) {
            seed += CRYPT[0x400 + (key & 255)];
            int value = intAt(bytes, i) ^ (key + seed);
            key = ((~key << 21) + 0x11111111) | (key >>> 11);
            seed = value + seed + (seed << 5) + 3;
            bytes[i] = (byte) value;
            bytes[i + 1] = (byte) (value >>> 8);
            bytes[i + 2] = (byte) (value >>> 16);
            bytes[i + 3] = (byte) (value >>> 24);
        }
    }

    private static int[] createCryptTable() {
        int[] result = new int[0x500];
        long seed = 0x100001;
        for (int i = 0; i < 256; i++) {
            for (int j = 0; j < 5; j++) {
                seed = (seed * 125 + 3) % 0x2aaaab;
                int high = (int) (seed & 0xffff) << 16;
                seed = (seed * 125 + 3) % 0x2aaaab;
                result[i + j * 256] = high | (int) (seed & 0xffff);
            }
        }
        return result;
    }

    private static int intAt(byte[] data, int at) {
        return (data[at] & 255) | ((data[at + 1] & 255) << 8)
                | ((data[at + 2] & 255) << 16) | ((data[at + 3] & 255) << 24);
    }

    private static int ushortAt(byte[] data, int at) {
        return (data[at] & 255) | ((data[at + 1] & 255) << 8);
    }

    private static long unsigned(int value) { return value & 0xffffffffL; }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("MPQ read interrupted");
    }

    private void checkOpen() throws IOException {
        if (closed) throw new IOException("MPQ archive is closed");
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            file.close();
        }
    }
}
