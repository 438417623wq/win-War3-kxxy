package com.winlator.wc3;

import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.io.File;

import static org.junit.Assert.*;

/** W3I rewriting against real maps: what a -loadfile launch honours, and what is refused. */
public class W3iEditorTest {

    private byte[] w3iOf(String resource) throws IOException {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull("missing test resource " + resource, in);
            File temporary = File.createTempFile("w3i", ".bin");
            Files.copy(in, temporary.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (MpqArchive archive = new MpqArchive(temporary)) {
                return archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            }
            finally {
                temporary.delete();
            }
        }
    }

    private MapGameSettings draft(MapMetadata metadata) {
        MapGameSettings settings = MapGameSettings.defaults(metadata);
        settings.enabled = true;
        return settings;
    }

    @Test public void writesControllersRacesAndTeamsThatSurviveReparsing() throws Exception {
        byte[] original = w3iOf("bootybay.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        assertEquals(2, metadata.players.size());

        MapGameSettings settings = draft(metadata);
        settings.slots.get(0).controller = "human";
        settings.slots.get(0).team = 0;
        settings.slots.get(0).race = 1;
        settings.slots.get(1).controller = "computer";
        settings.slots.get(1).team = 1;
        settings.slots.get(1).race = 2;
        assertNull(settings.validate(metadata));

        MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));

        assertEquals("player count must not change", 2, result.players.size());
        assertEquals(1, result.players.get(0).controller);
        assertEquals(2, result.players.get(1).controller);
        assertEquals(1, result.players.get(0).race);
        assertEquals(2, result.players.get(1).race);
        assertEquals("each player gets its own team", 2, result.forces.size());
        assertEquals(0b01, result.forces.get(0).playerMask);
        assertEquals(0b10, result.forces.get(1).playerMask);
        for (MapMetadata.Force force : result.forces) {
            assertTrue("teams must be allied", (force.flags & 0x1) != 0);
            assertTrue("teams must share victory", (force.flags & 0x2) != 0);
        }
    }

    @Test public void keepsEverythingOutsidePlayersAndForcesUntouched() throws Exception {
        byte[] original = w3iOf("icecrown.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        MapGameSettings settings = draft(metadata);

        MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));

        assertEquals(metadata.name, result.name);
        assertEquals(metadata.author, result.author);
        assertEquals(metadata.description, result.description);
        assertEquals(metadata.suggestedPlayers, result.suggestedPlayers);
        assertEquals(metadata.formatVersion, result.formatVersion);
        assertEquals(metadata.width, result.width);
        assertEquals(metadata.height, result.height);
        assertEquals(metadata.flags | MapMetadata.FLAG_CUSTOM_FORCES | MapMetadata.FLAG_FIXED_PLAYER_SETTINGS, result.flags);
        assertEquals(metadata.tileset, result.tileset);
        assertEquals(metadata.players.size(), result.players.size());
        for (int i = 0; i < metadata.players.size(); i++) {
            assertEquals("slot id must not move", metadata.players.get(i).id, result.players.get(i).id);
            assertEquals("slot name must survive",
                metadata.players.get(i).name, result.players.get(i).name);
            assertEquals("start-position flag must survive",
                metadata.players.get(i).rawFlags, result.players.get(i).rawFlags);
        }
    }

    @Test public void randomRaceBecomesSelectable() throws Exception {
        byte[] original = w3iOf("bootybay.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        MapGameSettings settings = draft(metadata);
        settings.slots.get(1).race = 5;
        assertNull(settings.validate(metadata));

        MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));
        assertEquals("random maps to the selectable race value", 5, result.players.get(1).race);
    }

    @Test public void raceZeroKeepsTheMapsOwnRace() throws Exception {
        byte[] original = w3iOf("bootybay.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        int mapRace = metadata.players.get(1).race;
        MapGameSettings settings = draft(metadata);
        settings.slots.get(1).race = 0;
        assertNull(settings.validate(metadata));

        MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));
        assertEquals("race 0 means keep the map default", mapRace, result.players.get(1).race);
    }

    @Test public void refusesMapsThatFixTheirOwnForces() throws Exception {
        byte[] custom = MapFormatFixtures.w3i(18, "TRIGSTR_001", 2, 1);
        MapMetadata metadata = W3iParser.parse(custom);
        assertTrue("fixture should be a custom-forces map", metadata.hasFixedForces());

        MapGameSettings settings = MapGameSettings.defaults(metadata);
        settings.enabled = true;
        try {
            W3iEditor.apply(custom, settings, metadata);
            fail("a map that fixes its own forces must not be rewritten");
        }
        catch (IOException expected) {
            assertTrue(expected.getMessage().contains("forces"));
        }
    }

    @Test public void refusesAnInvalidDraft() throws Exception {
        byte[] original = w3iOf("bootybay.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        MapGameSettings settings = draft(metadata);
        // Two humans violates the single-local-player rule.
        settings.slots.get(0).controller = "human";
        settings.slots.get(1).controller = "human";
        try {
            W3iEditor.apply(original, settings, metadata);
            fail("an invalid draft must not produce a map");
        }
        catch (IOException expected) {
            assertTrue(expected.getMessage().contains("not valid"));
        }
    }

    @Test public void supportsBothClassicAndExpansionFormats() throws Exception {
        for (int version : new int[]{18, 25}) {
            byte[] original = MapFormatFixtures.w3i(version, "TRIGSTR_001", 3, 1);
            MapMetadata metadata = W3iParser.parse(original);
            if (metadata.hasFixedForces()) continue; // fixture flags are fixed; covered above
            MapGameSettings settings = draft(metadata);
            MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));
            assertEquals("version " + version, 3, result.players.size());
            assertFalse("version " + version, result.forces.isEmpty());
        }
    }

    @Test public void closesInactiveSlotsAndMakesSharedControlOptIn() throws Exception {
        byte[] original = w3iOf("icecrown.w3m");
        MapMetadata metadata = W3iParser.parse(original);
        MapGameSettings settings = draft(metadata);
        settings.slots.get(1).team = settings.slots.get(0).team;
        settings.slots.get(2).controller = "closed";
        settings.slots.get(3).controller = "open";
        for (boolean shared : new boolean[]{false,true}) {
            settings.sharedControl = shared;
            MapMetadata result = W3iParser.parse(W3iEditor.apply(original, settings, metadata));
            assertEquals(0, result.players.get(2).controller);
            assertEquals(0, result.players.get(3).controller);
            for (MapMetadata.Force f : result.forces) {
                assertEquals(0, f.playerMask & 0b1100);
                assertEquals(shared ? 0x30 : 0, f.flags & 0x30);
            }
            assertTrue(result.hasFixedForces());
            assertTrue((result.flags & MapMetadata.FLAG_FIXED_PLAYER_SETTINGS) != 0);
        }
    }
    @Test public void globalRandomRacesOverridesIndividualChoice() throws Exception {
        byte[] original = w3iOf("bootybay.w3m"); MapMetadata m = W3iParser.parse(original);
        MapGameSettings s = draft(m); s.randomRaces = true; s.slots.get(0).race = 1;
        MapMetadata after = W3iParser.parse(W3iEditor.apply(original,s,m));
        for (MapMetadata.Player p : after.players) assertEquals(5,p.race);
    }
}
