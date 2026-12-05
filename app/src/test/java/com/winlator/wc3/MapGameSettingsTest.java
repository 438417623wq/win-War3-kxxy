package com.winlator.wc3;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class MapGameSettingsTest {
    private static final int MELEE = MapMetadata.FLAG_MELEE;
    private static final int FIXED_FORCES = MapMetadata.FLAG_CUSTOM_FORCES;
    private static final int FIXED_RACE = MapMetadata.FLAG_FIXED_PLAYER_SETTINGS;

    @Test public void meleeDefaultsPreserveSparseIdsAndChooseFirstAuthoredHuman() {
        MapMetadata map = map(MELEE, player(8, 2), player(0, 0), player(6, 3),
                player(7, 4), player(3, 1), player(11, 1));
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertFalse(settings.enabled);
        assertEquals(3, settings.slots.size());
        assertEquals(8, settings.slots.get(0).id);
        assertEquals(3, settings.slots.get(1).id);
        assertEquals(11, settings.slots.get(2).id);
        assertEquals("human", settings.findSlot(3).controller);
        assertEquals("computer", settings.findSlot(8).controller);
        assertEquals("computer", settings.findSlot(11).controller);
        assertNull(settings.findSlot(0));
        assertNull(settings.findSlot(6));
        assertNull(settings.findSlot(7));
        assertEquals(1, settings.humanCount());
        assertEquals(2, settings.computerCount());
        assertEquals(0, settings.openCount());
        for (MapGameSettings.Slot slot : settings.slots) {
            assertEquals(slot.id, slot.color);
            assertEquals(slot.id, slot.team);
            assertEquals(0, slot.race);
            assertEquals(100, slot.handicap);
            assertEquals("normal", slot.difficulty);
        }
        assertNull(settings.validate(map));
        assertTrue(settings.isDefault(map));
    }

    @Test public void customMapKeepsComputerControllersAndOtherHumanSlotsOpen() {
        MapMetadata map = map(0, player(4, 2), player(8, 1), player(10, 1));
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertEquals("computer", settings.findSlot(4).controller);
        assertEquals("human", settings.findSlot(8).controller);
        assertEquals("open", settings.findSlot(10).controller);
        assertEquals(1, settings.humanCount());
        assertEquals(1, settings.computerCount());
        assertEquals(1, settings.openCount());
        assertNull(settings.validate(map));
    }

    @Test public void raceLockedMeleeDoesNotFillAuthoredHumanSlotsWithComputers() {
        MapMetadata map = map(MELEE | FIXED_RACE, player(0, 1), player(5, 1));
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertEquals("open", settings.findSlot(5).controller);
        assertNull(settings.validate(map));
    }

    @Test public void fixedForcesUseOriginalForceIndicesAndOriginalPlayerMaskBits() {
        MapMetadata map = fixedMap(MELEE | FIXED_FORCES);
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertTrue(settings.lockTeams);
        assertEquals(1, settings.findSlot(3).team);
        assertEquals(2, settings.findSlot(9).team);
        assertEquals("open", settings.findSlot(9).controller);
        assertNull(settings.validate(map));
    }

    @Test public void noHumanPlayableSlotDoesNotConvertAScriptComputerToHuman() {
        for (int flags : new int[] {0, MELEE}) {
            MapMetadata map = map(flags, player(8, 2));
            MapGameSettings settings = MapGameSettings.defaults(map);
            assertEquals("computer", settings.findSlot(8).controller);
            assertEquals(0, settings.humanCount());
            assertNotNull(settings.validate(map));
        }
    }

    @Test public void defaultsNeverInventPlayersForMissingMetadataOrNeutralOnlyMaps() {
        MapGameSettings missing = MapGameSettings.defaults(null);
        assertTrue(missing.slots.isEmpty());
        assertFalse(missing.enabled);
        assertNotNull(missing.validate(null));
        MapMetadata neutral = map(0, player(0, 0), player(1, 3), player(2, 4));
        MapGameSettings settings = MapGameSettings.defaults(neutral);
        assertTrue(settings.slots.isEmpty());
        assertNotNull(settings.validate(neutral));
    }

    @Test public void editingTheDraftNeverEnablesItImplicitly() {
        MapMetadata map = standardMap();
        MapGameSettings settings = MapGameSettings.defaults(map);
        settings.findSlot(1).difficulty = "hard";
        settings.visibility = "visible";
        assertFalse(settings.enabled);
        assertFalse(settings.isDefault(map));
        assertNull(settings.validate(map));
    }

    @Test public void localHumanCanMoveBetweenPlayableSlots() {
        MapMetadata map = standardMap();
        MapGameSettings settings = MapGameSettings.defaults(map);
        settings.findSlot(0).controller = "computer";
        settings.findSlot(1).controller = "human";
        assertNull(settings.validate(map));
        assertEquals(1, settings.humanCount());
    }

    @Test public void validationRequiresExactlyOneHumanEvenForDisabledDrafts() {
        assertInvalid(standardMap(), settings -> settings.findSlot(0).controller = "open");
        assertInvalid(standardMap(), settings -> settings.findSlot(1).controller = "human");
    }

    @Test public void validationRejectsMissingRepeatedAndUnavailableIds() {
        MapMetadata map = standardMap();
        assertInvalid(map, settings -> settings.slots.remove(1));
        assertInvalid(map, settings -> settings.slots.add(new MapGameSettings.Slot()));
        assertInvalid(map, settings -> settings.findSlot(1).id = 0);
        assertInvalid(map, settings -> settings.findSlot(1).id = 5);
        assertInvalid(map, settings -> settings.findSlot(1).id = -1);
        assertInvalid(map, settings -> settings.findSlot(1).id = 12);
        assertInvalid(map, settings -> settings.slots.set(1, null));
        assertInvalid(map, settings -> settings.slots = null);
    }

    @Test public void protectedNeutralUnusedAndRescuableSlotsCannotBeAddedBack() {
        MapMetadata map = map(0, player(0, 1), player(1, 1), player(4, 0), player(5, 3), player(6, 4));
        for (int id : new int[] {4, 5, 6}) {
            assertInvalid(map, settings -> settings.findSlot(1).id = id);
        }
    }

    @Test public void unsupportedAndDuplicateAuthoredIdsCannotProduceAValidDraft() {
        MapMetadata unsupported = map(MELEE, player(0, 1), player(12, 1));
        assertNotNull(MapGameSettings.defaults(unsupported).validate(unsupported));
        MapMetadata duplicate = map(MELEE, player(0, 1), player(0, 2));
        assertNotNull(MapGameSettings.defaults(duplicate).validate(duplicate));
        MapMetadata reusedNeutralId = map(MELEE, player(0, 1), player(0, 3));
        assertNotNull(MapGameSettings.defaults(reusedNeutralId).validate(reusedNeutralId));
    }

    @Test public void validationRejectsUnknownAndNullEnumValues() {
        for (String invalid : new String[] {null, "", "HUMAN", "ai", " normal "}) {
            assertInvalid(standardMap(), settings -> settings.findSlot(1).controller = invalid);
            assertInvalid(standardMap(), settings -> settings.findSlot(1).difficulty = invalid);
            assertInvalid(standardMap(), settings -> settings.visibility = invalid);
            assertInvalid(standardMap(), settings -> settings.observers = invalid);
        }
    }

    @Test public void validationRejectsOutOfRangeValuesAndNonTensHandicaps() {
        MapMetadata map = standardMap();
        for (int value : new int[] {-1, 6, Integer.MAX_VALUE}) {
            assertInvalid(map, settings -> settings.findSlot(1).race = value);
        }
        for (int value : new int[] {-1, 12, Integer.MAX_VALUE}) {
            assertInvalid(map, settings -> settings.findSlot(1).team = value);
            assertInvalid(map, settings -> settings.findSlot(1).color = value);
        }
        for (int value : new int[] {-1, 0, 49, 51, 99, 101, Integer.MAX_VALUE}) {
            assertInvalid(map, settings -> settings.findSlot(1).handicap = value);
        }
    }

    @Test public void validationAcceptsAllSupportedRacesAndHandicaps() {
        MapMetadata map = standardMap();
        for (int race = 0; race <= 5; race++) {
            for (int handicap = 50; handicap <= 100; handicap += 10) {
                MapGameSettings settings = MapGameSettings.defaults(map);
                settings.findSlot(1).race = race;
                settings.findSlot(1).handicap = handicap;
                settings.findSlot(1).team = 11;
                settings.findSlot(1).color = 11;
                assertNull(settings.validate(map));
            }
        }
    }

    @Test public void openHumanAndComputerSlotsCannotShareColors() {
        MapMetadata map = standardMap();
        assertInvalid(map, settings -> settings.findSlot(1).color = 0);
        assertInvalid(map, settings -> {
            settings.findSlot(1).controller = "open";
            settings.findSlot(1).color = 0;
        });
        MapGameSettings settings = MapGameSettings.defaults(map);
        settings.findSlot(1).controller = "closed";
        settings.findSlot(1).color = 0;
        assertNull(settings.validate(map));
    }

    @Test public void meleeColorsCanBeSwappedWithoutChangingOriginalIds() {
        MapMetadata map = standardMap();
        MapGameSettings settings = MapGameSettings.defaults(map);
        settings.findSlot(0).color = 1;
        settings.findSlot(1).color = 0;
        assertNull(settings.validate(map));
        assertEquals(0, settings.slots.get(0).id);
        assertEquals(1, settings.slots.get(1).id);
    }

    @Test public void customMapColorsStayBoundToOriginalIdsEvenWhenTheyAreUnique() {
        for (int flags : new int[] {0, FIXED_RACE, MELEE | FIXED_RACE}) {
            assertInvalid(map(flags, player(0, 1), player(1, 1)), settings -> {
                settings.findSlot(0).color = 1;
                settings.findSlot(1).color = 0;
            });
        }
        assertInvalid(fixedMap(FIXED_FORCES), settings -> settings.findSlot(9).color = 5);
    }

    @Test public void customMapAuthoredComputersKeepTheirController() {
        MapMetadata map = map(0, player(0, 1), player(7, 2));
        for (String controller : new String[] {"human", "open", "closed"}) {
            assertInvalid(map, settings -> settings.findSlot(7).controller = controller);
        }
        MapMetadata melee = map(MELEE, player(0, 1), player(7, 2));
        MapGameSettings settings = MapGameSettings.defaults(melee);
        settings.findSlot(7).controller = "closed";
        assertNull(settings.validate(melee));
    }

    @Test public void fixedForcesRejectTeamChangesAndUnlocking() {
        MapMetadata map = fixedMap(FIXED_FORCES);
        assertInvalid(map, settings -> settings.findSlot(3).team = 2);
        assertInvalid(map, settings -> settings.lockTeams = false);
        assertInvalid(map, settings -> {
            settings.findSlot(9).controller = "closed";
            settings.findSlot(9).team = 1;
        });
    }

    @Test public void missingAndOverlappingFixedForceAssignmentsAreInvalid() {
        MapMetadata missing = mapWithForces(FIXED_FORCES,
                new MapMetadata.Player[] {player(0, 1), player(1, 1)},
                new MapMetadata.Force[] {force(1 << 0)});
        assertNotNull(MapGameSettings.defaults(missing).validate(missing));
        MapMetadata overlapping = mapWithForces(FIXED_FORCES,
                new MapMetadata.Player[] {player(0, 1), player(1, 1)},
                new MapMetadata.Force[] {force(3), force(1 << 1)});
        assertNotNull(MapGameSettings.defaults(overlapping).validate(overlapping));
    }

    @Test public void fixedRaceAcceptsMapDefaultAndAuthoredRaceOnly() {
        MapMetadata map = map(FIXED_RACE, new MapMetadata.Player(0, 1, 2, "Orc", true), player(7, 1));
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertEquals(0, settings.findSlot(0).race);
        assertNull(settings.validate(map));
        settings.findSlot(0).race = 2;
        assertNull(settings.validate(map));
        for (int race : new int[] {1, 3, 4, 5}) {
            assertInvalid(map, draft -> draft.findSlot(0).race = race);
        }
        assertInvalid(map, draft -> draft.randomRaces = true);
        // W3I's selectable race (5) is not an instruction to force a random race.
        assertInvalid(map, draft -> draft.findSlot(7).race = 5);
    }

    @Test public void allSupportedAdvancedOptionsValidateOnStandardMelee() {
        MapMetadata map = standardMap();
        for (String visibility : new String[] {"default", "explored", "visible", "hidden"}) {
            for (String observers : new String[] {"none", "defeat", "allowed", "referees"}) {
                MapGameSettings settings = MapGameSettings.defaults(map);
                settings.enabled = true;
                settings.lockTeams = true;
                settings.teamsTogether = true;
                settings.sharedControl = true;
                settings.randomRaces = true;
                settings.randomHeroes = true;
                settings.visibility = visibility;
                settings.observers = observers;
                assertNull(settings.validate(map));
            }
        }
    }

    @Test public void isDefaultComparesEveryAdvancedFieldIncludingExplicitEnabled() {
        MapMetadata map = standardMap();
        assertChanged(map, settings -> settings.enabled = true);
        assertChanged(map, settings -> settings.lockTeams = true);
        assertChanged(map, settings -> settings.teamsTogether = true);
        assertChanged(map, settings -> settings.sharedControl = true);
        assertChanged(map, settings -> settings.randomRaces = true);
        assertChanged(map, settings -> settings.randomHeroes = true);
        assertChanged(map, settings -> settings.visibility = "explored");
        assertChanged(map, settings -> settings.observers = "defeat");
    }

    @Test public void isDefaultComparesEverySlotField() {
        MapMetadata map = standardMap();
        assertChanged(map, settings -> settings.findSlot(1).name = "Edited");
        assertChanged(map, settings -> settings.findSlot(1).controller = "open");
        assertChanged(map, settings -> settings.findSlot(1).difficulty = "easy");
        assertChanged(map, settings -> settings.findSlot(1).race = 5);
        assertChanged(map, settings -> settings.findSlot(1).team = 0);
        assertChanged(map, settings -> settings.findSlot(1).color = 3);
        assertChanged(map, settings -> settings.findSlot(1).handicap = 50);
        assertChanged(map, settings -> settings.findSlot(1).id = 5);
    }

    @Test public void isDefaultUsesSlotIdentityInsteadOfListOrderAndRejectsDuplicateIds() {
        MapMetadata map = standardMap();
        MapGameSettings settings = MapGameSettings.defaults(map);
        Collections.reverse(settings.slots);
        assertTrue(settings.isDefault(map));
        settings.slots.set(1, settings.slots.get(0));
        assertFalse(settings.isDefault(map));
        settings.slots = null;
        assertFalse(settings.isDefault(map));
    }

    @Test public void defaultsAreIndependentMutableCopies() {
        MapMetadata map = standardMap();
        MapGameSettings first = MapGameSettings.defaults(map);
        MapGameSettings second = MapGameSettings.defaults(map);
        first.findSlot(1).controller = "closed";
        first.slots.clear();
        assertEquals(2, second.slots.size());
        assertEquals("computer", second.findSlot(1).controller);
        assertEquals(1, map.players.get(1).controller);
    }

    @Test public void namesAreBoundedAndControlsAreRemovedFromMetadataDefaults() {
        char[] longName = new char[200];
        Arrays.fill(longName, 'x');
        MapMetadata map = map(MELEE, new MapMetadata.Player(0, 1, 0, "\n\t", false),
                new MapMetadata.Player(1, 1, 0, new String(longName), false));
        MapGameSettings settings = MapGameSettings.defaults(map);
        assertEquals("玩家 1", settings.findSlot(0).name);
        assertEquals(MapGameSettings.MAX_NAME_LENGTH, settings.findSlot(1).name.length());
        assertNull(settings.validate(map));
        assertInvalid(map, draft -> draft.findSlot(1).name = new String(longName));
        assertInvalid(map, draft -> draft.findSlot(1).name = "line\nbreak");
        assertInvalid(map, draft -> draft.findSlot(1).name = null);
        assertInvalid(map, draft -> draft.findSlot(1).name = "   ");
    }

    @Test public void countAndLookupHelpersTolerateIncompleteDrafts() {
        MapGameSettings settings = new MapGameSettings();
        settings.slots.add(null);
        assertEquals(0, settings.humanCount());
        assertEquals(0, settings.computerCount());
        assertEquals(0, settings.openCount());
        assertNull(settings.findSlot(0));
        settings.slots = null;
        assertEquals(0, settings.humanCount());
        assertNull(settings.findSlot(0));
    }

    private static void assertInvalid(MapMetadata map, Consumer<MapGameSettings> change) {
        MapGameSettings settings = MapGameSettings.defaults(map);
        change.accept(settings);
        String reason = settings.validate(map);
        assertNotNull("Expected a validation reason", reason);
        assertFalse(reason.trim().isEmpty());
    }

    private static void assertChanged(MapMetadata map, Consumer<MapGameSettings> change) {
        MapGameSettings settings = MapGameSettings.defaults(map);
        change.accept(settings);
        assertFalse(settings.isDefault(map));
    }

    private static MapMetadata standardMap() {
        return map(MELEE, player(0, 1), player(1, 1));
    }

    private static MapMetadata.Player player(int id, int controller) {
        return new MapMetadata.Player(id, controller, 5, "Player " + id, false);
    }

    private static MapMetadata.Force force(int mask) {
        return new MapMetadata.Force(1, mask, "Force");
    }

    private static MapMetadata map(int flags, MapMetadata.Player... players) {
        return mapWithForces(flags, players, new MapMetadata.Force[0]);
    }

    private static MapMetadata fixedMap(int flags) {
        return mapWithForces(flags, new MapMetadata.Player[] {player(3, 1), player(9, 1)},
                new MapMetadata.Force[] {force(1 << 5), force(1 << 3), force(1 << 9)});
    }

    private static MapMetadata mapWithForces(int flags, MapMetadata.Player[] players, MapMetadata.Force[] forces) {
        return new MapMetadata("Map", "Author", "Description", "2", 25, 64, 64, flags, 'L',
                Arrays.asList(players), Arrays.asList(forces));
    }
}
