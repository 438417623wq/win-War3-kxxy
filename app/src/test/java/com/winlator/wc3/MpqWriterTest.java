package com.winlator.wc3;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import static com.winlator.wc3.MapFormatFixtures.*;
import static org.junit.Assert.*;

/**
 * Repack and W3I rewrite behaviour. The fixture builder encrypts tables with its own
 * independent implementation, so a passing round-trip also cross-checks MpqArchive.encryptBlock.
 */
public class MpqWriterTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private File write(byte[] data) throws IOException {
        File file = temporary.newFile();
        Files.write(file.toPath(), data);
        return file;
    }

    @Test public void replacesOneMemberAndKeepsEveryOtherMemberByteIdentical() throws Exception {
        byte[] info = w3i(18);
        byte[] script = "function main takes nothing returns nothing\nendfunction".getBytes(StandardCharsets.UTF_8);
        byte[] terrain = new byte[5000];
        for (int i = 0; i < terrain.length; i++) terrain[i] = (byte) (i * 3);

        byte[] original = archive(512,
            raw("war3map.w3i", info),
            new Member("war3map.j", script, false, true, false, false),
            raw("war3map.w3e", terrain));
        File source = write(original);
        File target = new File(temporary.getRoot(), "patched.w3x");

        byte[] replacement = w3i(18, "TRIGSTR_001", 2, 3);
        MpqWriter.write(source, target, "war3map.w3i", replacement);

        try (MpqArchive mpq = new MpqArchive(target)) {
            assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
            assertArrayEquals(script, mpq.readFile("war3map.j", 1 << 20));
            assertArrayEquals(terrain, mpq.readFile("war3map.w3e", 1 << 20));
            assertNull(mpq.readFile("absent", 16));
        }
        // The source map must never be touched.
        assertArrayEquals(original, Files.readAllBytes(source.toPath()));
    }

    @Test public void preservesEveryStorageAndEncryptionCombination() throws Exception {
        byte[] payload = new byte[3000];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i % 11);

        Member[] members = {
            raw("war3map.w3i", w3i(18)),
            new Member("a.bin", payload, false, true, false, false),
            new Member("b.bin", payload, false, true, true, false),
            new Member("c.bin", payload, false, true, true, true),
            new Member("d.bin", payload, true, true, false, false),
            dclSectors("e.bin", payload),
            dclSingle("f.bin", payload),
        };
        byte[] original = archive(512, members);
        File source = write(original);
        File target = new File(temporary.getRoot(), "patched.w3x");

        byte[] replacement = w3i(25, "TRIGSTR_001", 4, 2);
        MpqWriter.write(source, target, "war3map.w3i", replacement);

        try (MpqArchive mpq = new MpqArchive(target)) {
            assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
            for (Member member : members) {
                if (member.name.equals("war3map.w3i")) continue;
                assertArrayEquals("member " + member.name + " changed",
                    member.plain, mpq.readFile(member.name, 1 << 20));
            }
        }
    }

    @Test public void keepsPrefixAndTrailingBytesIntact() throws Exception {
        byte[] original = archive(1536, raw("war3map.w3i", w3i(18)));
        // Append a detached signature after the archive, as Blizzard maps do.
        byte[] signature = new byte[260];
        Arrays.fill(signature, (byte) 0x5a);
        byte[] withSignature = new byte[original.length + signature.length];
        System.arraycopy(original, 0, withSignature, 0, original.length);
        System.arraycopy(signature, 0, withSignature, original.length, signature.length);

        File source = write(withSignature);
        File target = new File(temporary.getRoot(), "patched.w3x");
        byte[] replacement = w3i(18, "TRIGSTR_001", 2, 2);
        MpqWriter.write(source, target, "war3map.w3i", replacement);

        byte[] result = Files.readAllBytes(target.toPath());
        assertArrayEquals("prefix before the MPQ header must survive",
            Arrays.copyOfRange(withSignature, 0, 1536), Arrays.copyOfRange(result, 0, 1536));
        byte[] tail = Arrays.copyOfRange(result, result.length - signature.length, result.length);
        assertArrayEquals("trailing signature must survive", signature, tail);

        try (MpqArchive mpq = new MpqArchive(target)) {
            assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
        }
    }

    @Test public void handlesGrowthAndShrinkOfTheReplacedMember() throws Exception {
        byte[] original = archive(512, raw("war3map.w3i", w3i(18)), raw("other.bin", new byte[64]));
        File source = write(original);

        for (int players : new int[]{1, 2, 6, 12}) {
            File target = new File(temporary.getRoot(), "patched-" + players + ".w3x");
            byte[] replacement = w3i(18, "TRIGSTR_001", players, players);
            MpqWriter.write(source, target, "war3map.w3i", replacement);
            try (MpqArchive mpq = new MpqArchive(target)) {
                assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
                assertArrayEquals(new byte[64], mpq.readFile("other.bin", 1024));
            }
        }
    }

    @Test public void rejectsMissingMemberWithoutLeavingAFile() throws Exception {
        File source = write(archive(512, raw("war3map.w3i", w3i(18))));
        File target = new File(temporary.getRoot(), "patched.w3x");
        try {
            MpqWriter.write(source, target, "war3map.absent", new byte[]{1, 2, 3});
            fail("expected an IOException for a missing member");
        }
        catch (IOException expected) {
            assertTrue("unexpected message: " + expected.getMessage(),
                expected.getMessage().contains("no member"));
        }
        assertFalse("a failed repack must not leave a target", target.exists());
    }

    @Test public void overwritesAnExistingTarget() throws Exception {
        File source = write(archive(512, raw("war3map.w3i", w3i(18))));
        File target = new File(temporary.getRoot(), "patched.w3x");
        Files.write(target.toPath(), new byte[]{9, 9, 9});

        byte[] replacement = w3i(18, "TRIGSTR_001", 3, 2);
        MpqWriter.write(source, target, "war3map.w3i", replacement);
        try (MpqArchive mpq = new MpqArchive(target)) {
            assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
        }
    }

    @Test public void repackedArchiveIsStableAcrossRepeatedWrites() throws Exception {
        File source = write(archive(512,
            raw("war3map.w3i", w3i(18)),
            new Member("war3map.j", new byte[2048], false, true, false, false)));
        File first = new File(temporary.getRoot(), "first.w3x");
        File second = new File(temporary.getRoot(), "second.w3x");
        byte[] replacement = w3i(18, "TRIGSTR_001", 2, 2);

        MpqWriter.write(source, first, "war3map.w3i", replacement);
        // Repacking an already-patched archive must be just as valid as patching the original.
        MpqWriter.write(first, second, "war3map.w3i", replacement);

        try (MpqArchive mpq = new MpqArchive(second)) {
            assertArrayEquals(replacement, mpq.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
            assertArrayEquals(new byte[2048], mpq.readFile("war3map.j", 1 << 20));
        }
    }

    @Test public void updatesCrcAndMd5WithoutChangingOtherMembersOrTimestamps() throws Exception {
        byte[] before = w3i(18);
        byte[] other = new byte[]{1, 2, 3, 4};
        byte[] attributes = new byte[8 + 3 * (4 + 8 + 16)];
        java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(attributes)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        fields.putInt(0, 100); fields.putInt(4, 7);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(before); fields.putInt(8, (int) crc.getValue());
        crc.reset(); crc.update(other); fields.putInt(12, (int) crc.getValue());
        fields.putLong(20, 123456789L); fields.putLong(28, 987654321L);
        byte[] otherMd5 = java.security.MessageDigest.getInstance("MD5").digest(other);
        System.arraycopy(otherMd5, 0, attributes, 60, 16);
        File source = write(archive(512, raw("war3map.w3i", before),
            raw("other.bin", other), raw("(attributes)", attributes)));
        File target = new File(temporary.getRoot(), "checksummed.w3m");
        byte[] replacement = w3i(18, "Changed", 3, 2);
        MpqWriter.write(source, target, "war3map.w3i", replacement);
        try (MpqArchive mpq = new MpqArchive(target)) {
            byte[] updated = mpq.readFile("(attributes)", 1024);
            java.nio.ByteBuffer actual = java.nio.ByteBuffer.wrap(updated)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            crc.reset(); crc.update(replacement);
            assertEquals((int) crc.getValue(), actual.getInt(8));
            assertEquals(fields.getInt(12), actual.getInt(12));
            assertEquals(0, actual.getInt(16));
            assertArrayEquals(Arrays.copyOfRange(attributes, 20, 44), Arrays.copyOfRange(updated, 20, 44));
            assertArrayEquals(java.security.MessageDigest.getInstance("MD5").digest(replacement),
                Arrays.copyOfRange(updated, 44, 60));
            assertArrayEquals(otherMd5, Arrays.copyOfRange(updated, 60, 76));
            assertArrayEquals(new byte[16], Arrays.copyOfRange(updated, 76, 92));
            assertArrayEquals(other, mpq.readFile("other.bin", 1024));
        }
        try (MpqArchive mpq = new MpqArchive(source)) {
            assertArrayEquals(attributes, mpq.readFile("(attributes)", 1024));
        }
    }

    @Test public void rejectsTruncatedIntegrityAttributesInsteadOfWritingCorruptMap() throws Exception {
        byte[] attributes = new byte[8];
        java.nio.ByteBuffer.wrap(attributes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(100).putInt(1);
        File source = write(archive(512, raw("war3map.w3i", w3i(18)), raw("(attributes)", attributes)));
        File target = new File(temporary.getRoot(), "invalid-checksums.w3m");
        try {
            MpqWriter.write(source, target, "war3map.w3i", w3i(18));
            fail("must reject malformed integrity table");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("attributes"));
        }
        assertFalse(target.exists());
    }

    @Test public void replacesMetadataAndScriptWithBothCrcAndMd5Updated() throws Exception {
        byte[] attributes = new byte[8 + 4 * (4 + 8 + 16)];
        java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(attributes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        fields.putInt(0, 100); fields.putInt(4, 7);
        for (int i=0; i<4; i++) fields.putLong(24 + i*8, 123456L+i);
        byte[] before = w3i(18), other = new byte[]{8,9};
        File source = write(archive(512, raw("war3map.w3i", before), raw("war3map.j", new byte[]{1}),
            raw("other.bin", other), raw("(attributes)", attributes)));
        File target = new File(temporary.getRoot(), "two-members.w3m");
        java.util.Map<String,byte[]> changes = new java.util.LinkedHashMap<>();
        changes.put("war3map.w3i", w3i(18, "Changed", 3, 2));
        changes.put("war3map.j", "function main takes nothing returns nothing\nendfunction".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        MpqWriter.write(source, target, changes);
        try (MpqArchive mpq = new MpqArchive(target)) {
            byte[] updated = mpq.readFile("(attributes)", 1024);
            java.nio.ByteBuffer actual = java.nio.ByteBuffer.wrap(updated).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (java.util.Map.Entry<String,byte[]> e : changes.entrySet()) {
                int index = mpq.blockIndexOf(e.getKey());
                assertArrayEquals(e.getValue(), mpq.readFile(e.getKey(), 1<<20));
                java.util.zip.CRC32 crc = new java.util.zip.CRC32(); crc.update(e.getValue());
                assertEquals(e.getKey(), (int)crc.getValue(), actual.getInt(8+index*4));
                assertArrayEquals(java.security.MessageDigest.getInstance("MD5").digest(e.getValue()),
                    Arrays.copyOfRange(updated, 56+index*16, 72+index*16));
            }
            assertArrayEquals(Arrays.copyOfRange(attributes,24,56), Arrays.copyOfRange(updated,24,56));
            assertArrayEquals(other, mpq.readFile("other.bin",1024));
        }
        try (MpqArchive mpq = new MpqArchive(source)) {
            assertArrayEquals(before, mpq.readFile("war3map.w3i",1<<20));
        }
    }
}
