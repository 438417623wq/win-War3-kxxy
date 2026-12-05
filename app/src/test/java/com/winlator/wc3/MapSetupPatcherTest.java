package com.winlator.wc3;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;

import static org.junit.Assert.*;

/**
 * End-to-end patching against real Blizzard maps. These are the maps the launcher actually
 * has to handle: standard melee maps whose slots are all authored as human players.
 */
public class MapSetupPatcherTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private File map(String name) throws IOException {
        File file = temporary.newFile(name);
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(name)) {
            assertNotNull("missing test resource " + name, in);
            Files.copy(in, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    private MapScanner.GameMap gameMap(File file) {
        String name = file.getName();
        String extension = name.substring(name.lastIndexOf('.'));
        String base = name.substring(0, name.length() - extension.length());
        return new MapScanner.GameMap(file, name, base, extension, "",
            MapScanner.Source.MAPS);
    }

    private MapGameSettings draftFor(MapMetadata metadata) {
        MapGameSettings settings = MapGameSettings.defaults(metadata);
        settings.enabled = true;
        return settings;
    }

    private File gameDirWith(File mapFile) throws IOException {
        File gameDir = temporary.newFolder("game");
        File maps = new File(gameDir, MapScanner.MAPS_DIR);
        assertTrue(maps.mkdirs());
        File placed = new File(maps, mapFile.getName());
        Files.copy(mapFile.toPath(), placed.toPath());
        return gameDir;
    }

    @Test public void patchesARealMeleeMapAndKeepsItReadable() throws Exception {
        File source = map("bootybay.w3m");
        MapScanner.GameMap original = gameMap(source);
        MapMetadata metadata;
        byte[] w3i;
        try (MpqArchive archive = new MpqArchive(source)) {
            w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            byte[] wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            metadata = wts == null ? W3iParser.parse(w3i) : W3iParser.parse(w3i, wts);
        }
        assertFalse("official melee map must not fix its forces", metadata.hasFixedForces());

        MapGameSettings settings = draftFor(metadata);
        assertNull("default draft must be valid", settings.validate(metadata));

        File gameDir = gameDirWith(source);
        File patched = MapSetupPatcher.createPatchedMap(gameDir, original, settings);
        assertTrue(patched.isFile());
        assertTrue("the original map must be untouched", source.isFile());

        try (MpqArchive archive = new MpqArchive(patched)) {
            byte[] patchedW3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            MapMetadata result = W3iParser.parse(patchedW3i);
            assertEquals(metadata.players.size(), result.players.size());
            assertEquals("exactly one human must survive", 1, countControllers(result, 1));
            assertEquals("every other slot becomes a computer",
                metadata.players.size() - 1, countControllers(result, 2));
            assertFalse("teams must be rebuilt", result.forces.isEmpty());
        }
    }

    @Test public void appliesChosenTeamsAndRacesOnATwelvePlayerMap() throws Exception {
        File source = map("icecrown.w3m");
        MapScanner.GameMap original = gameMap(source);
        MapMetadata metadata;
        try (MpqArchive archive = new MpqArchive(source)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            byte[] wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            metadata = wts == null ? W3iParser.parse(w3i) : W3iParser.parse(w3i, wts);
        }

        MapGameSettings settings = draftFor(metadata);
        // Two teams of six, and everyone gets an explicit race.
        for (int i = 0; i < settings.slots.size(); i++) {
            MapGameSettings.Slot slot = settings.slots.get(i);
            slot.team = i < 6 ? 0 : 1;
            slot.race = (i % 4) + 1;
        }
        assertNull(settings.validate(metadata));

        File gameDir = gameDirWith(source);
        File patched = MapSetupPatcher.createPatchedMap(gameDir, original, settings);

        try (MpqArchive archive = new MpqArchive(patched)) {
            MapMetadata result = W3iParser.parse(
                archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
            assertEquals(2, result.forces.size());
            assertEquals("first six players form team one", 0b111111, result.forces.get(0).playerMask);
            assertEquals("last six form team two", 0b111111000000, result.forces.get(1).playerMask);
            for (int i = 0; i < result.players.size(); i++) {
                assertEquals("race of slot " + i, (i % 4) + 1, result.players.get(i).race);
            }
        }
    }

    @Test public void everyOtherMapMemberSurvivesTheRepack() throws Exception {
        File source = map("adrenaline.w3m");
        MapScanner.GameMap original = gameMap(source);
        MapMetadata metadata;
        try (MpqArchive archive = new MpqArchive(source)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            byte[] wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            metadata = wts == null ? W3iParser.parse(w3i) : W3iParser.parse(w3i, wts);
        }
        File gameDir = gameDirWith(source);
        File patched = MapSetupPatcher.createPatchedMap(gameDir, original, draftFor(metadata));

        String[] members = {"war3map.w3e", "war3map.doo", "war3map.wts",
            "war3map.wpm", "war3mapMap.blp", "war3mapPreview.tga", "war3mapMisc.txt"};
        try (MpqArchive before = new MpqArchive(source);
             MpqArchive after = new MpqArchive(patched)) {
            for (String member : members) {
                byte[] a = before.readFile(member, 8 << 20);
                byte[] b = after.readFile(member, 8 << 20);
                if (a == null) { assertNull(member + " must stay absent", b); continue; }
                assertArrayEquals(member + " must be byte identical", a, b);
            }
        }
    }

    @Test public void refusesACustomForcesMap() throws Exception {
        // A fixture with custom-forces flags stands in for a scripted map.
        byte[] custom = MapFormatFixtures.w3i(18, "TRIGSTR_001", 4, 2);
        MapMetadata metadata = W3iParser.parse(custom);
        assertTrue(metadata.hasFixedForces());

        File gameDir = temporary.newFolder("game");
        File maps = new File(gameDir, MapScanner.MAPS_DIR);
        assertTrue(maps.mkdirs());
        File source = new File(maps, "custom.w3m");
        Files.write(source.toPath(), MapFormatFixtures.archive(512,
            MapFormatFixtures.raw("war3map.w3i", custom)));

        MapGameSettings settings = MapGameSettings.defaults(metadata);
        settings.enabled = true;
        try {
            MapSetupPatcher.createPatchedMap(gameDir, gameMap(source), settings);
            fail("a custom-forces map must not be patched");
        }
        catch (IOException expected) {
            assertTrue(expected.getMessage().contains("对局方案"));
        }
    }

    @Test public void refusesADisabledDraft() throws Exception {
        File source = map("bootybay.w3m");
        MapMetadata metadata;
        try (MpqArchive archive = new MpqArchive(source)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            metadata = W3iParser.parse(w3i);
        }
        MapGameSettings settings = MapGameSettings.defaults(metadata);
        settings.enabled = false;
        File gameDir = gameDirWith(source);
        try {
            MapSetupPatcher.createPatchedMap(gameDir, gameMap(source), settings);
            fail("a disabled draft must not produce a map");
        }
        catch (IOException expected) {
            assertTrue(expected.getMessage().contains("未启用"));
        }
    }

    @Test public void patchedCopiesStayOutOfTheScannedMapList() throws Exception {
        File source = map("bootybay.w3m");
        MapMetadata metadata;
        try (MpqArchive archive = new MpqArchive(source)) {
            metadata = W3iParser.parse(archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
        }
        File gameDir = gameDirWith(source);
        MapSetupPatcher.createPatchedMap(gameDir, gameMap(source), draftFor(metadata));

        int visible = 0;
        for (MapScanner.GameMap scanned : MapScanner.scan(gameDir)) {
            assertFalse("generated copy leaked into the map list: " + scanned.relativePath,
                MapSetupPatcher.isPatchPath(scanned.relativePath));
            visible++;
        }
        assertEquals("only the original map should be listed", 1, visible);
    }

    private static int countControllers(MapMetadata metadata, int controller) {
        int count = 0;
        for (MapMetadata.Player player : metadata.players) {
            if (player.controller == controller) count++;
        }
        return count;
    }

    @Test public void realMapIntegrityMatchesModifiedPlayerMetadata() throws Exception {
        File source = map("bootybay.w3m");
        MapMetadata metadata;
        byte[] sourceBytes = Files.readAllBytes(source.toPath());
        try (MpqArchive archive = new MpqArchive(source)) {
            metadata = W3iParser.parse(archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES));
        }
        File patched = MapSetupPatcher.createPatchedMap(gameDirWith(source), gameMap(source), draftFor(metadata));
        try (MpqArchive archive = new MpqArchive(patched)) {
            for (String member : new String[]{"war3map.w3i", "war3map.j"}) {
            byte[] data = archive.readFile(member, JassSetupEditor.MAX_SCRIPT_BYTES);
            byte[] attributes = archive.readFile("(attributes)", 1024 * 1024);
            assertNotNull("official map fixture must exercise integrity metadata", attributes);
            java.nio.ByteBuffer fields = java.nio.ByteBuffer.wrap(attributes)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            assertTrue((fields.getInt(4) & 1) != 0);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32(); crc.update(data);
            assertEquals("Storm must see the CRC of the rewritten W3I", (int) crc.getValue(),
                fields.getInt(8 + archive.blockIndexOf(member) * 4));
            }
            String script = new String(archive.readFile("war3map.j", JassSetupEditor.MAX_SCRIPT_BYTES), java.nio.charset.StandardCharsets.ISO_8859_1);
            assertTrue(script.contains("call WlSetup_Config()"));
            assertTrue(script.contains("call WlSetup_Runtime()"));
        }
        assertArrayEquals("original map must remain byte-identical", sourceBytes, Files.readAllBytes(source.toPath()));
    }
}
