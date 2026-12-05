package com.winlator.wc3;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static com.winlator.wc3.MapFormatFixtures.*;
import static org.junit.Assert.*;

public class W3iParserTest {
    @Test public void readsRocAndTftMetadataAndResolvesAllStringFields() throws Exception {
        for (int version : new int[]{18, 25}) {
            MapMetadata map = W3iParser.parse(w3i(version), wts());
            assertEquals(version, map.formatVersion);
            assertEquals("测试地图", map.name);
            assertEquals("Author", map.author);
            assertEquals("Line one\nLine {two}", map.description);
            assertEquals("2 players", map.suggestedPlayers);
            assertEquals(96, map.width);
            assertEquals(64, map.height);
            assertEquals('L', map.tileset);
            assertTrue(map.isMelee());
            assertTrue(map.hasFixedForces());
            assertTrue(map.hasFixedRace());
            assertEquals(2, map.players.size());
            assertEquals(0, map.players.get(0).id);
            assertEquals(1, map.players.get(0).controller);
            assertEquals(1, map.players.get(0).race);
            assertEquals(2, map.players.get(0).rawFlags);
            assertFalse(map.players.get(0).fixedStartPosition);
            assertTrue(map.players.get(1).fixedStartPosition);
            assertEquals(2, map.players.get(1).controller);
            assertEquals(5, map.players.get(1).race);
            assertEquals("Player", map.players.get(1).name);
            assertEquals(1, map.forces.size());
            assertEquals(9, map.forces.get(0).flags);
            assertEquals(3, map.forces.get(0).playerMask);
            assertEquals("Team", map.forces.get(0).name);
            assertThrows(UnsupportedOperationException.class, () -> map.players.clear());
            assertThrows(UnsupportedOperationException.class, () -> map.forces.clear());
        }
    }

    @Test public void resolvesMissingAndChainedWtsReferencesWithBoundedCycles() throws Exception {
        assertEquals("TRIGSTR_001", W3iParser.parse(w3i(25)).name);
        byte[] wts = "STRING 1 {TRIGSTR_2}\nSTRING 2 {|cff112233Resolved|r}".getBytes(StandardCharsets.UTF_8);
        assertEquals("Resolved", W3iParser.parse(w3i(25), wts).name);
        byte[] cycle = "STRING 1 {TRIGSTR_2}\nSTRING 2 {TRIGSTR_1}".getBytes(StandardCharsets.UTF_8);
        assertTrue(W3iParser.parse(w3i(25), cycle).name.startsWith("TRIGSTR_"));
        assertEquals("TRIGSTR_999999999999999999999999", W3iParser.parse(w3i(18, "TRIGSTR_999999999999999999999999", 0, 0)).name);
    }

    @Test public void stripsOnlyValidColorCodesAndHonorsEscapedPipes() {
        assertEquals("Red\nPlain", W3iParser.stripColorCodes("|cFFFF0000Red|R|nPlain"));
        assertEquals("|czzzzzzzztext|q", W3iParser.stripColorCodes("|czzzzzzzztext|q"));
        assertEquals("|cffff0000literal|r", W3iParser.stripColorCodes("||cffff0000literal||r"));
        assertEquals("", W3iParser.stripColorCodes(null));
    }

    @Test public void parsesWtsBomCommentsEmptyStringsAndWhitespace() throws Exception {
        String source = "\ufeff // comment\r\nSTRING 1 // id comment\n{\n}\n"
                + "STRING 2\n{\n  meaningful spaces  \ntext with {braces}\n}\n"
                + "// comment\nSTRING 003 {inline}";
        Map<Integer, String> strings = W3iParser.parseWts(source.getBytes(StandardCharsets.UTF_8));
        assertEquals("", strings.get(1));
        assertEquals("  meaningful spaces  \ntext with {braces}", strings.get(2));
        assertEquals("inline", strings.get(3));
        assertTrue(W3iParser.parseWts(null).isEmpty());
    }

    @Test public void rejectsMalformedWtsGrammarAndCounts() throws Exception {
        String[] malformed = {"STRING -1 {x}", "STRING 2147483648 {x}", "STRING1 {x}", "STRING 1 x",
                "STRING 1 {x", "STRING 1 {x} STRING 1 {y}", "OTHER 1 {x}", "STRING {x}", "STRING 1 {x} junk"};
        for (String value : malformed) {
            assertThrows(value, IOException.class, () -> W3iParser.parseWts(value.getBytes(StandardCharsets.UTF_8)));
        }
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= 8192; i++) many.append("STRING ").append(i).append(" {x}\n");
        assertThrows(IOException.class, () -> W3iParser.parseWts(many.toString().getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> W3iParser.parseWts(new byte[W3iParser.MAX_WTS_BYTES + 1]));
    }

    @Test public void rejectsUnsupportedVersionCountsAndDuplicatePlayerIds() throws Exception {
        for (int count : new int[]{-1, 33, Integer.MAX_VALUE}) {
            assertThrows(IOException.class, () -> W3iParser.parse(w3i(25, "name", count, 1)));
            assertThrows(IOException.class, () -> W3iParser.parse(w3i(18, "name", 1, count)));
        }
        byte[] newer = w3i(25);
        putInt(newer, 0, 31);
        assertThrows(IOException.class, () -> W3iParser.parse(newer));
        byte[] duplicate = w3i(18);
        // Each generated player occupies four ints, TRIGSTR_4 + NUL, and four more ints.
        int firstPlayer = find(duplicate, new byte[]{0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0});
        assertTrue(firstPlayer > 0);
        putInt(duplicate, firstPlayer + 41, 0);
        assertThrows(IOException.class, () -> W3iParser.parse(duplicate));
    }

    @Test public void rejectsEveryTruncationOfMetadataThroughForces() throws Exception {
        for (int version : new int[]{18, 25}) {
            byte[] original = w3i(version);
            for (int length = 0; length < original.length; length++) {
                byte[] shortFile = Arrays.copyOf(original, length);
                assertThrows("v" + version + " prefix " + length, IOException.class, () -> W3iParser.parse(shortFile));
            }
        }
    }

    @Test public void rejectsUnterminatedOversizedAndInvalidUtf8Strings() throws Exception {
        byte[] unterminated = new byte[80];
        Arrays.fill(unterminated, (byte) 'A'); putInt(unterminated, 0, 18);
        assertThrows(IOException.class, () -> W3iParser.parse(unterminated));
        char[] longName = new char[65537]; Arrays.fill(longName, 'a');
        assertThrows(IOException.class, () -> W3iParser.parse(w3i(18, new String(longName), 0, 0)));
        byte[] invalid = w3i(18);
        invalid[12] = (byte) 0xc3; invalid[13] = 0x28;
        assertThrows(IOException.class, () -> W3iParser.parse(invalid));
        assertThrows(IOException.class, () -> W3iParser.parseWts(new byte[]{(byte) 0xc3, 0x28}));
        assertThrows(IOException.class, () -> W3iParser.parse(new byte[W3iParser.MAX_W3I_BYTES + 1]));
    }

    @Test public void rejectsInvalidDimensions() throws Exception {
        byte[] bytes = w3i(18);
        int width = find(bytes, new byte[]{96, 0, 0, 0, 64, 0, 0, 0});
        assertTrue(width > 0);
        for (int value : new int[]{0, -1, 8193, Integer.MAX_VALUE}) {
            putInt(bytes, width, value);
            assertThrows(IOException.class, () -> W3iParser.parse(bytes));
        }
    }

    private static int find(byte[] data, byte[] pattern) {
        outer: for (int i = 0; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) if (data[i + j] != pattern[j]) continue outer;
            return i;
        }
        return -1;
    }
}
