package com.winlator.wc3;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

import static com.winlator.wc3.MapFormatFixtures.*;
import static org.junit.Assert.*;

public class MpqArchiveTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private File write(byte[] data) throws IOException {
        File file = temporary.newFile();
        Files.write(file.toPath(), data);
        return file;
    }

    @Test public void readsRawEmbeddedAndBareHeadersWithoutChangingSource() throws Exception {
        for (int prefix : new int[]{0, 512, 1536}) {
            byte[] content = new byte[]{1, 2, 3, 4, 5};
            byte[] original = archive(prefix, raw("Dir\\File.bin", content));
            File file = write(original);
            try (MpqArchive mpq = new MpqArchive(file)) {
                assertArrayEquals(content, mpq.readFile("dir/file.BIN", 5));
                assertNull(mpq.readFile("absent", 5));
            }
            assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void readsAllStorageAndEncryptionCombinations() throws Exception {
        byte[] payload = new byte[1537];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i % 7);
        for (boolean single : new boolean[]{false, true}) {
            for (boolean compressed : new boolean[]{false, true}) {
                for (boolean encrypted : new boolean[]{false, true}) {
                    for (boolean fixed : new boolean[]{false, true}) {
                        if (fixed && !encrypted) continue;
                        Member member = new Member("dir\\war3map.w3i", payload, single, compressed, encrypted, fixed);
                        try (MpqArchive mpq = new MpqArchive(write(archive(512, member)))) {
                            assertArrayEquals("single=" + single + ", compressed=" + compressed + ", encrypted=" + encrypted,
                                    payload, mpq.readFile("DIR/war3map.w3i", payload.length));
                        }
                    }
                }
            }
        }
    }

    @Test public void supportsRawFallbackInsideCompressedMembers() throws Exception {
        byte[] bytes = new byte[1700];
        new Random(135).nextBytes(bytes);
        for (boolean single : new boolean[]{true, false}) {
            Member member = new Member("random", bytes, single, true, true, false);
            try (MpqArchive mpq = new MpqArchive(write(archive(0, member)))) {
                assertArrayEquals(bytes, mpq.readFile("random", bytes.length));
            }
        }
    }

    @Test public void readsMultipleMembersAndDistinguishesEmptyFromMissing() throws Exception {
        try (MpqArchive mpq = new MpqArchive(write(archive(0,
                raw("first", new byte[]{9}), raw("empty", new byte[0]), raw("last", new byte[]{7}))))) {
            assertArrayEquals(new byte[]{9}, mpq.readFile("FIRST", 1));
            assertArrayEquals(new byte[]{7}, mpq.readFile("last", 1));
            assertArrayEquals(new byte[0], mpq.readFile("empty", 0));
            assertNull(mpq.readFile("none", 0));
        }
    }

    @Test public void enforcesCallerAndHardOutputLimitsBeforeAllocation() throws Exception {
        byte[] data = archive(0, raw("data", new byte[50]));
        try (MpqArchive mpq = new MpqArchive(write(data))) {
            assertThrows(IOException.class, () -> mpq.readFile("data", 49));
            assertThrows(IOException.class, () -> mpq.readFile("data", -1));
        }
        rewriteBlock(data, 32, 50, Integer.MAX_VALUE, EXISTS | SINGLE);
        try (MpqArchive mpq = new MpqArchive(write(data))) {
            assertThrows(IOException.class, () -> mpq.readFile("data", Integer.MAX_VALUE));
        }
    }

    @Test public void rejectsUnknownCompressionRatherThanReturningCompressedBytes() throws Exception {
        // 0x08 is PKWARE DCL and is covered by dedicated tests below.
        for (int mask : new int[]{0, 1, 0x10, 0x11, 0x12, 0x22}) {
            Member member = new Member("data", new byte[512], true, true, false, false);
            member.stored = new byte[]{(byte) mask, 4, 5, 6};
            try (MpqArchive mpq = new MpqArchive(write(archive(0, member)))) {
                IOException error = assertThrows(IOException.class, () -> mpq.readFile("data", 512));
                assertTrue(error.getMessage().contains("Unsupported MPQ compression"));
            }
        }
        Member version = new Member("data", new byte[512], true, true, false, false);
        version.stored = new byte[]{8, 1, 0, 0, 0};
        try (MpqArchive mpq = new MpqArchive(write(archive(0, version)))) {
            assertTrue(assertThrows(IOException.class, () -> mpq.readFile("data", 512)).getMessage().contains("PKWARE DCL mode"));
        }
    }

    @Test public void readsLegacyImplodeAndCompressDclInSingleUnitAndMultiSectorForms() throws Exception {
        byte[] small = new byte[500];
        Arrays.fill(small, (byte) 'q');
        byte[] heavy = new byte[3000];
        Arrays.fill(heavy, (byte) 'x');
        byte[] medium = new byte[5000];
        for (int i = 0; i < medium.length; i++) medium[i] = (byte) ("warcraft".charAt(i % 8));
        byte[] mixed = new byte[1200];
        Arrays.fill(mixed, 0, 600, (byte) 'a');
        for (int i = 600; i < mixed.length; i++) mixed[i] = (byte) (i * 73 + 11);
        for (Member member : new Member[]{
                dcl("single.legacy", heavy, true),
                dclSingle("preview.tga", small),
                dclSectors("multisector", medium),
                dclSectors("mixed", mixed),
                dcl("sectors.legacy", medium, false)}) {
            try (MpqArchive mpq = new MpqArchive(write(archive(512, member)))) {
                assertArrayEquals(member.name + " -> " + member.plain.length,
                        member.plain, mpq.readFile(member.name, member.plain.length));
            }
        }
    }

    @Test public void validatesDclStreamsAndDeclaredOutputBound() throws Exception {
        byte[] plain = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".getBytes("US-ASCII");
        byte[] encoded = dclCompress(plain);
        for (int cut : new int[]{0, 1, 2, 3, encoded.length - 1}) {
            Member member = dclSingle("data", plain);
            member.stored = Arrays.copyOf(encoded, Math.min(cut, encoded.length));
            try (MpqArchive mpq = new MpqArchive(write(archive(0, member)))) {
                assertThrows("cut " + cut, IOException.class, () -> mpq.readFile("data", plain.length));
            }
        }
        Member tooSmall = dclSingle("data", plain);
        tooSmall.stored = prefix(8, dclCompress(Arrays.copyOf(plain, plain.length - 1)));
        try (MpqArchive mpq = new MpqArchive(write(archive(0, tooSmall)))) {
            assertThrows(IOException.class, () -> mpq.readFile("data", plain.length));
        }
        Member tooLarge = dclSingle("data", plain);
        tooLarge.stored = prefix(8, dclCompress(Arrays.copyOf(plain, plain.length + 1)));
        try (MpqArchive mpq = new MpqArchive(write(archive(0, tooLarge)))) {
            assertThrows(IOException.class, () -> mpq.readFile("data", plain.length));
        }
        Member truncated = new Member("data", plain, false, true, false, false);
        byte[] packed = archive(0, truncated);
        // Corrupt the only sector offset so it ends before it begins.
        putInt(packed, 32 + getInt(packed, 32), 0);
        try (MpqArchive mpq = new MpqArchive(write(packed))) {
            assertThrows(IOException.class, () -> mpq.readFile("data", plain.length));
        }
    }

    @Test public void rejectsCorruptTruncatedAndOverproducingZlib() throws Exception {
        byte[] original = zlib(new byte[512]);
        byte[] corrupt = original.clone(); corrupt[corrupt.length - 1] ^= 1;
        byte[] trailing = Arrays.copyOf(original, original.length + 1);
        byte[][] bad = {corrupt, Arrays.copyOf(original, original.length - 1), trailing, zlib(new byte[513]), zlib(new byte[511])};
        for (byte[] stored : bad) {
            Member member = new Member("data", new byte[512], true, true, false, false);
            member.stored = stored;
            try (MpqArchive mpq = new MpqArchive(write(archive(0, member)))) {
                assertThrows(IOException.class, () -> mpq.readFile("data", 512));
            }
        }
    }

    @Test public void rejectsMalformedSectorOffsets() throws Exception {
        for (int value : new int[]{0, 3, 100000, -1}) {
            Member member = new Member("data", new byte[1024], false, true, false, false);
            byte[] bytes = archive(0, member);
            putInt(bytes, 32, value);
            try (MpqArchive mpq = new MpqArchive(write(bytes))) {
                assertThrows(IOException.class, () -> mpq.readFile("data", 1024));
            }
        }
    }

    @Test public void rejectsVersionOversizedCountsAndNonPowerOfTwoHashes() throws Exception {
        int[][] fields = {{12, 1}, {14, 12}, {24, Integer.MAX_VALUE}, {24, 3}, {24, 0}, {28, -1}, {4, 31}};
        for (int[] mutation : fields) {
            byte[] bytes = archive(0, raw("data", new byte[]{1}));
            if (mutation[0] == 12 || mutation[0] == 14) bytes[mutation[0]] = (byte) mutation[1];
            else putInt(bytes, mutation[0], mutation[1]);
            File file = write(bytes);
            assertThrows(IOException.class, () -> new MpqArchive(file));
        }
    }

    @Test public void rejectsOutOfBoundsAndOverlappingTablesAndBlocks() throws Exception {
        for (int offset : new int[]{0, -1, 32}) {
            byte[] bytes = archive(0, raw("data", new byte[]{1}));
            putInt(bytes, 16, offset);
            File file = write(bytes);
            assertThrows(IOException.class, () -> new MpqArchive(file));
        }
        byte[] bytes = archive(0, raw("data", new byte[]{1}));
        rewriteBlock(bytes, getInt(bytes, 16), 1, 1, EXISTS | SINGLE);
        File overlap = write(bytes);
        assertThrows(IOException.class, () -> new MpqArchive(overlap));
        rewriteBlock(bytes, Integer.MAX_VALUE, Integer.MAX_VALUE, 1, EXISTS | SINGLE);
        File outside = write(bytes);
        assertThrows(IOException.class, () -> new MpqArchive(outside));
    }

    @Test public void rejectsInvalidHashBlockIndex() throws Exception {
        byte[] bytes = archive(0, raw("data", new byte[]{1}));
        byte[] hashes = new byte[8 * 16];
        Arrays.fill(hashes, (byte) 0xff);
        putInt(hashes, 12, 9000);
        encrypt(hashes, 0, hashes.length, hash("(hash table)", 3));
        System.arraycopy(hashes, 0, bytes, getInt(bytes, 16), hashes.length);
        File file = write(bytes);
        assertThrows(IOException.class, () -> new MpqArchive(file));
    }

    @Test public void rejectsEveryTruncationOfSmallArchive() throws Exception {
        byte[] bytes = archive(0, raw("data", new byte[]{1, 2, 3}));
        File file = temporary.newFile();
        for (int length = 0; length < bytes.length; length++) {
            Files.write(file.toPath(), Arrays.copyOf(bytes, length));
            assertThrows("prefix length " + length, IOException.class, () -> new MpqArchive(file));
        }
    }

    @Test public void handlesClosureAndInvalidNames() throws Exception {
        MpqArchive mpq = new MpqArchive(write(archive(0, raw("data", new byte[]{1}))));
        assertThrows(IOException.class, () -> mpq.readFile("bad\u0000name", 1));
        assertThrows(IOException.class, () -> mpq.readFile(null, 1));
        mpq.close();
        mpq.close();
        assertThrows(IOException.class, () -> mpq.readFile("data", 1));
    }

    @Test public void readsRealMetadataThroughEncryptedMpqTables() throws Exception {
        Member info = new Member("war3map.w3i", w3i(25), false, true, true, true);
        try (MpqArchive mpq = new MpqArchive(write(archive(512, info, raw("war3map.wts", wts()))))) {
            MapMetadata metadata = W3iParser.parse(mpq.readFile("war3map.w3i", 10000), mpq.readFile("war3map.wts", 10000));
            assertEquals("测试地图", metadata.name);
            assertEquals(2, metadata.players.size());
            assertEquals("Team", metadata.forces.get(0).name);
        }
    }

    private static void rewriteBlock(byte[] archive, int offset, int packed, int unpacked, int flags) {
        byte[] table = new byte[16];
        putInt(table, 0, offset); putInt(table, 4, packed); putInt(table, 8, unpacked); putInt(table, 12, flags);
        encrypt(table, 0, table.length, hash("(block table)", 3));
        System.arraycopy(table, 0, archive, getInt(archive, 20), table.length);
    }
}
