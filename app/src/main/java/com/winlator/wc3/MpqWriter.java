package com.winlator.wc3;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InterruptedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * Repacks an MPQ archive with related members replaced atomically.
 *
 * <p>Block indices are kept stable, so the hash table is copied verbatim: it maps name hashes
 * to block indices and never stores names or offsets. Only the block table and the header
 * offsets change. The integrity attributes are updated with the replacement. Every other member keeps its
 * original stored bytes, codec, flags and
 * encryption, so nothing has to be re-compressed or re-encrypted.
 *
 * <p>The replacement is stored raw (uncompressed, unencrypted, single-unit). That is a plain
 * legal encoding for any reader, and it avoids having to reproduce the original codec.
 * The map prefix before the MPQ header and any trailing signature are preserved byte for byte.
 */
public final class MpqWriter {
    private static final int EXISTS = 0x80000000;
    private static final int SINGLE_UNIT = 0x01000000;
    private static final int MAX_OUTPUT_BYTES = 1024 * 1024 * 1024;

    private MpqWriter() {}

    /**
     * Writes {@code target} as a copy of {@code source} whose {@code memberName} holds
     * {@code content}.
     *
     * @return the patched file
     * @throws IOException when the member is absent, the archive uses an unsupported
     *         header, or the output would exceed the size limit
     */
    public static File write(File source, File target, String memberName, byte[] content)
            throws IOException {
        Map<String, byte[]> members = new LinkedHashMap<>();
        members.put(memberName, content);
        return write(source, target, members);
    }

    /** Replace related members in one archive transaction, updating every integrity digest. */
    public static File write(File source, File target, Map<String, byte[]> members) throws IOException {
        if (source == null || target == null) throw new IOException("Missing MPQ source or target");
        if (members == null || members.isEmpty()) throw new IOException("Missing replacement members");

        try (MpqArchive archive = new MpqArchive(source)) {
            MpqArchive.Layout layout = archive.layout();
            if (layout.headerSize < 32) throw new IOException("Unsupported MPQ header size");

            int blockCount = layout.blocks.length / 4;
            int[] blocks = layout.blocks.clone();
            int[] newBlocks = blocks.clone();
            Map<Integer, byte[]> replacements = new LinkedHashMap<>();
            for (Map.Entry<String, byte[]> member : members.entrySet()) {
                if (member.getKey() == null || member.getKey().isEmpty()) throw new IOException("Missing MPQ member name");
                if (member.getValue() == null) throw new IOException("Missing replacement content");
                int index = archive.blockIndexOf(member.getKey());
                if (index < 0) throw new IOException("MPQ archive has no member: " + member.getKey());
                if ("(attributes)".equalsIgnoreCase(member.getKey())) throw new IOException("Integrity attributes are managed automatically");
                if (replacements.containsKey(index)) throw new IOException("Duplicate MPQ replacement block");
                replacements.put(index, member.getValue());
            }
            for (Map.Entry<Integer, byte[]> member : new LinkedHashMap<>(replacements).entrySet()) {
                updateAttributes(archive, member.getKey(), member.getValue(), replacements);
            }
            byte[] prefix = archive.prefix();
            byte[] trailing = archive.trailing();

            File temporary = new File(target.getParentFile(), target.getName() + ".part");
            try {
                long dataCursor;
                long hashOffset;
                long blockOffset;
                long archiveSize;
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(temporary))) {
                    out.write(prefix);

                    // Header placeholder; offsets are patched once the layout is known.
                    byte[] header = layout.header.clone();
                    out.write(header);
                    dataCursor = layout.headerSize;

                    // The original data area is copied verbatim, so every member keeps its
                    // original offset. That matters: a FIX_KEY member derives its decryption
                    // key from its offset, so relocating it would silently corrupt it.
                    long firstTable = Math.min(layout.hashOffset, layout.blockOffset);
                    byte[] dataArea = archive.dataArea(firstTable - layout.headerSize);
                    out.write(dataArea);
                    dataCursor = firstTable;

                    // Append changed members without relocating any unchanged encrypted block.
                    for (Map.Entry<Integer, byte[]> replacement : replacements.entrySet()) {
                        checkInterrupted();
                        byte[] bytes = replacement.getValue();
                        int padding = (int) ((4 - (dataCursor % 4)) % 4);
                        long contentOffset = dataCursor + padding;
                        if (contentOffset + bytes.length > MAX_OUTPUT_BYTES) {
                            throw new IOException("MPQ repack exceeds size limit");
                        }
                        out.write(new byte[padding]);
                        out.write(bytes);
                        dataCursor = contentOffset + bytes.length;
                        int at = replacement.getKey() * 4;
                        newBlocks[at] = (int) contentOffset;
                        newBlocks[at + 1] = bytes.length;
                        newBlocks[at + 2] = bytes.length;
                        newBlocks[at + 3] = EXISTS | SINGLE_UNIT;
                    }

                    int hashCount = layout.hashes.length / 4;
                    hashOffset = dataCursor;
                    byte[] hashBytes = new byte[hashCount * 16];
                    for (int i = 0; i < hashCount; i++) {
                        for (int field = 0; field < 4; field++) {
                            MpqArchive.putInt(hashBytes, i * 16 + field * 4, layout.hashes[i * 4 + field]);
                        }
                    }
                    MpqArchive.encryptBlock(hashBytes, MpqArchive.hashName("(hash table)", 3));
                    out.write(hashBytes);
                    dataCursor += hashBytes.length;

                    blockOffset = dataCursor;
                    byte[] blockBytes = new byte[blockCount * 16];
                    for (int i = 0; i < blockCount; i++) {
                        for (int field = 0; field < 4; field++) {
                            MpqArchive.putInt(blockBytes, i * 16 + field * 4, newBlocks[i * 4 + field]);
                        }
                    }
                    MpqArchive.encryptBlock(blockBytes, MpqArchive.hashName("(block table)", 3));
                    out.write(blockBytes);
                    dataCursor += blockBytes.length;

                    archiveSize = dataCursor;
                    if (archiveSize > 0xffffffffL) throw new IOException("MPQ repack exceeds 4 GiB");

                    // Patch the reserved header now that the final layout is known.
                    MpqArchive.putInt(header, 8, (int) archiveSize);
                    MpqArchive.putInt(header, 16, (int) hashOffset);
                    MpqArchive.putInt(header, 20, (int) blockOffset);
                    MpqArchive.putInt(header, 24, hashCount);
                    MpqArchive.putInt(header, 28, blockCount);

                    out.write(trailing);
                    out.flush();
                }

                // The header was reserved before the layout was known; fill it in place.
                byte[] patched = new byte[layout.headerSize];
                System.arraycopy(layout.header, 0, patched, 0, layout.headerSize);
                MpqArchive.putInt(patched, 8, (int) archiveSize);
                MpqArchive.putInt(patched, 16, (int) hashOffset);
                MpqArchive.putInt(patched, 20, (int) blockOffset);
                MpqArchive.putInt(patched, 24, layout.hashes.length / 4);
                MpqArchive.putInt(patched, 28, blockCount);

                try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(temporary, "rw")) {
                    file.seek(prefix.length);
                    file.write(patched);
                }

                if (target.exists() && !target.delete()) {
                    throw new IOException("Cannot replace existing MPQ target");
                }
                if (!temporary.renameTo(target)) throw new IOException("Cannot move MPQ repack into place");
                return target;
            }
            catch (IOException | RuntimeException e) {
                // Never leave a half-written archive behind for the game to load.
                if (temporary.exists() && !temporary.delete()) temporary.deleteOnExit();
                throw e;
            }
        }
    }

    /** Storm checks these digests even when our own reader can decode the member. */
    private static void updateAttributes(MpqArchive archive, int changedIndex, byte[] content,
                                         Map<Integer, byte[]> replacements) throws IOException {
        int attributeIndex = archive.blockIndexOf("(attributes)");
        if (attributeIndex < 0 || attributeIndex == changedIndex) return;
        byte[] attributes = replacements.get(attributeIndex);
        if (attributes == null) attributes = archive.readFile("(attributes)", 32 * 1024 * 1024);
        else attributes = attributes.clone();
        int count = archive.layout().blocks.length / 4;
        if (attributes == null || attributes.length < 8) {
            throw new IOException("Invalid MPQ attributes");
        }
        java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(attributes)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int version = fields.getInt(0);
        int flags = fields.getInt(4);
        // Refuse unknown layouts instead of emitting a map with stale integrity data.
        if (version != 100 || (flags & ~7) != 0) {
            throw new IOException("Unsupported MPQ attributes format");
        }
        long expected = 8L + (long) count * (((flags & 1) != 0 ? 4 : 0)
            + ((flags & 2) != 0 ? 8 : 0) + ((flags & 4) != 0 ? 16 : 0));
        if (expected != attributes.length) throw new IOException("Invalid MPQ attributes length");
        int cursor = 8;
        if ((flags & 1) != 0) {
            CRC32 crc = new CRC32();
            crc.update(content);
            fields.putInt(cursor + changedIndex * 4, (int) crc.getValue());
            // The attributes file cannot contain a digest of itself.
            fields.putInt(cursor + attributeIndex * 4, 0);
            cursor += count * 4;
        }
        if ((flags & 2) != 0) cursor += count * 8; // Preserve original FILETIME values.
        if ((flags & 4) != 0) {
            try {
                byte[] digest = MessageDigest.getInstance("MD5").digest(content);
                System.arraycopy(digest, 0, attributes, cursor + changedIndex * 16, 16);
                java.util.Arrays.fill(attributes, cursor + attributeIndex * 16,
                    cursor + (attributeIndex + 1) * 16, (byte) 0);
            }
            catch (NoSuchAlgorithmException e) {
                throw new IOException("MD5 unavailable for MPQ attributes", e);
            }
        }
        replacements.put(attributeIndex, attributes);
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("MPQ repack interrupted");
    }
}
