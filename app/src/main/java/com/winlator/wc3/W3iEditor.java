package com.winlator.wc3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Rewrites the player and force sections of a classic RoC/TFT {@code war3map.w3i}.
 *
 * <p>Only what a {@code -loadfile} launch actually honours is written: the controller and
 * race of each slot, and which force each slot belongs to. Everything else — the header,
 * strings, camera bounds, upgrade/technology/random tables — is copied through untouched.
 *
 * <p>Slots that are not playable in the original map (neutral, rescuable) are never
 * modified. Colors are not written because {@code w3i} has no color field: the game derives
 * a player's color from its slot ID.
 *
 * <p>The force section is rebuilt rather than patched, because a map may declare fewer
 * forces than the setup asks for. Force names are preserved where possible so the map's
 * own team labels still show up in game.
 */
public final class W3iEditor {
    /** W3I controller values. */
    private static final int CONTROLLER_HUMAN = 1;
    private static final int CONTROLLER_COMPUTER = 2;
    /** W3I race values: 5 lets the player choose, 1-4 are the four races. */
    private static final int RACE_SELECTABLE = 5;
    private static final int RACE_HUMAN = 1;
    private static final int RACE_ORC = 2;
    private static final int RACE_UNDEAD = 3;
    private static final int RACE_NIGHT_ELF = 4;

    private W3iEditor() {}

    /**
     * Applies {@code settings} to {@code w3i}.
     *
     * @return a new W3I byte array; the input is never modified
     * @throws IOException when the map cannot be patched safely, in which case the caller
     *         must fall back to the original map
     */
    public static byte[] apply(byte[] w3i, MapGameSettings settings, MapMetadata metadata)
            throws IOException {
        if (w3i == null || settings == null || metadata == null) {
            throw new IOException("Missing W3I patch input");
        }
        if (metadata.formatVersion != 18 && metadata.formatVersion != 25) {
            throw new IOException("Unsupported W3I version: " + metadata.formatVersion);
        }
        // Custom-forces maps drive teams from their own scripts; rewriting forces would
        // fight the map's logic rather than configure it.
        if (metadata.hasFixedForces()) {
            throw new IOException("Map fixes its own forces; team layout cannot be applied");
        }
        String validation = settings.validate(metadata);
        if (validation != null) throw new IOException("Setup draft is not valid: " + validation);

        Cursor cursor = new Cursor(w3i);
        cursor.walkToPlayers();

        int playerCount = cursor.count();
        if (playerCount != metadata.players.size()) {
            throw new IOException("W3I player count does not match parsed metadata");
        }

        byte[] patched = w3i.clone();
        // Force the direct-load session to use the authored roster instead of its default 1v1.
        putInt(patched, cursor.mapFlagsOffset, metadata.flags
            | MapMetadata.FLAG_CUSTOM_FORCES | MapMetadata.FLAG_FIXED_PLAYER_SETTINGS);
        int[] forceOfPlayer = new int[MapGameSettings.MAX_SLOTS];
        java.util.Arrays.fill(forceOfPlayer, -1);

        for (int i = 0; i < playerCount; i++) {
            int id = cursor.integer();
            int controller = cursor.integer();
            int raceOffset = cursor.position;
            cursor.integer(); // race
            cursor.integer(); // flags
            cursor.string();
            cursor.skip(16); // start x/y and ally priority masks
            if (id < 0 || id >= MapGameSettings.MAX_SLOTS) {
                throw new IOException("W3I player slot is out of range");
            }
            // Neutral and rescuable slots are part of the map's design, not player slots.
            if (controller != CONTROLLER_HUMAN && controller != CONTROLLER_COMPUTER) continue;

            MapGameSettings.Slot slot = settings.findSlot(id);
            if (slot == null) throw new IOException("Setup draft has no slot for player " + id);

            putInt(patched, raceOffset, settings.randomRaces ? RACE_SELECTABLE : w3iRace(slot, metadata));
            // The controller field sits 4 bytes before the race field.
            putInt(patched, raceOffset - 4, w3iController(slot.controller, controller));
            if ("human".equals(slot.controller) || "computer".equals(slot.controller)) forceOfPlayer[id] = slot.team;
        }

        int forcesCountOffset = cursor.position;
        int originalForceCount = cursor.count();
        cursor.skipForces(originalForceCount);
        int afterForces = cursor.position;

        List<Force> forces = buildForces(forceOfPlayer, settings.sharedControl, cursor.forceNames);
        byte[] head = new byte[forcesCountOffset + 4];
        System.arraycopy(patched, 0, head, 0, head.length);
        putInt(head, forcesCountOffset, forces.size());

        byte[] middle = encodeForces(forces);
        byte[] tail = new byte[w3i.length - afterForces];
        System.arraycopy(w3i, afterForces, tail, 0, tail.length);

        byte[] result = new byte[head.length + middle.length + tail.length];
        System.arraycopy(head, 0, result, 0, head.length);
        System.arraycopy(middle, 0, result, head.length, middle.length);
        System.arraycopy(tail, 0, result, head.length + middle.length, tail.length);
        return result;
    }

    private static int w3iController(String controller, int original) {
        if ("human".equals(controller)) return CONTROLLER_HUMAN;
        if ("computer".equals(controller)) return CONTROLLER_COMPUTER;
        // No remote player can join a direct-load single-player session.
        return 0;
    }

    private static int w3iRace(MapGameSettings.Slot slot, MapMetadata metadata) {
        if (metadata.hasFixedRace()) return originalRace(metadata, slot.id);
        if (slot.race == 0) return originalRace(metadata, slot.id);
        if (slot.race >= RACE_HUMAN && slot.race <= RACE_NIGHT_ELF) return slot.race;
        // 5 is the draft's "random"; W3I expresses that as a selectable race.
        return RACE_SELECTABLE;
    }

    private static int originalRace(MapMetadata metadata, int id) {
        for (MapMetadata.Player player : metadata.players) {
            if (player.id == id) return player.race;
        }
        return RACE_SELECTABLE;
    }

    private static List<Force> buildForces(int[] forceOfPlayer, boolean sharedControl,
                                           List<String> originalNames) {
        int highest = -1;
        for (int team : forceOfPlayer) if (team > highest) highest = team;
        if (highest < 0) highest = 0;

        List<Force> forces = new ArrayList<>();
        for (int team = 0; team <= highest; team++) {
            int mask = 0;
            for (int id = 0; id < forceOfPlayer.length; id++) {
                if (forceOfPlayer[id] == team) mask |= 1 << id;
            }
            if (mask == 0) continue;
            String name = team < originalNames.size() && !originalNames.get(team).isEmpty()
                ? originalNames.get(team)
                : "队伍 " + (team + 1);
            // Allies share vision/victory; unit control is opt-in.
            forces.add(new Force(0x00000001 | 0x00000002 | 0x00000008 | (sharedControl ? 0x30 : 0),
                mask, name));
        }
        if (forces.isEmpty()) {
            // A map with no playable slots keeps a single empty force so the file stays valid.
            String name = originalNames.isEmpty() ? "队伍 1" : originalNames.get(0);
            forces.add(new Force(0, 0, name));
        }
        return forces;
    }

    private static byte[] encodeForces(List<Force> forces) {
        int size = 0;
        byte[][] names = new byte[forces.size()][];
        for (int i = 0; i < forces.size(); i++) {
            names[i] = forces.get(i).name.getBytes(StandardCharsets.UTF_8);
            size += 8 + names[i].length + 1;
        }
        byte[] out = new byte[size];
        int at = 0;
        for (int i = 0; i < forces.size(); i++) {
            putInt(out, at, forces.get(i).flags);
            putInt(out, at + 4, forces.get(i).mask);
            at += 8;
            System.arraycopy(names[i], 0, out, at, names[i].length);
            at += names[i].length;
            out[at++] = 0;
        }
        return out;
    }

    private static final class Force {
        final int flags;
        final int mask;
        final String name;

        Force(int flags, int mask, String name) {
            this.flags = flags;
            this.mask = mask;
            this.name = name;
        }
    }

    private static void putInt(byte[] data, int at, int value) {
        data[at] = (byte) value;
        data[at + 1] = (byte) (value >>> 8);
        data[at + 2] = (byte) (value >>> 16);
        data[at + 3] = (byte) (value >>> 24);
    }

    /** Mirrors {@link W3iParser}'s field order, but records offsets and force names. */
    private static final class Cursor {
        private final byte[] bytes;
        private int position;
        private int mapFlagsOffset;
        final List<String> forceNames = new ArrayList<>();

        Cursor(byte[] bytes) { this.bytes = bytes; }

        void walkToPlayers() throws IOException {
            int version = integer();
            if (version != 18 && version != 25) throw new IOException("Unsupported W3I version: " + version);
            skip(8); // editor save count and editor version
            for (int i = 0; i < 4; i++) string(); // name, author, description, suggested players
            skip(8 * 4 + 4 * 4); // camera bounds and complements
            integer(); // width
            integer(); // height
            mapFlagsOffset = position;
            integer(); // flags
            skip(1); // tileset
            integer(); // loading screen background
            if (version == 25) string();
            for (int i = 0; i < 3; i++) string();
            integer(); // game data set
            if (version == 25) string();
            for (int i = 0; i < 3; i++) string();
            if (version == 25) {
                skip(4 + 3 * 4 + 4);
                integer();
                string();
                skip(1 + 4);
            }
        }

        int count() throws IOException {
            int value = integer();
            if (value < 0 || value > 32) throw new IOException("Invalid W3I section count");
            return value;
        }

        void skipForces(int count) throws IOException {
            for (int i = 0; i < count; i++) {
                integer(); // flags
                integer(); // player mask
                forceNames.add(string());
            }
        }

        int integer() throws IOException {
            skip(4);
            int at = position - 4;
            return (bytes[at] & 255) | ((bytes[at + 1] & 255) << 8)
                | ((bytes[at + 2] & 255) << 16) | ((bytes[at + 3] & 255) << 24);
        }

        String string() throws IOException {
            int start = position;
            while (position < bytes.length && bytes[position] != 0) {
                if (position - start >= 65536) throw new IOException("W3I string exceeds length limit");
                position++;
            }
            if (position == bytes.length) throw new IOException("Unterminated W3I string");
            String value = new String(bytes, start, position - start, StandardCharsets.UTF_8);
            position++;
            return value;
        }

        void skip(int count) throws IOException {
            if (count < 0 || count > bytes.length - position) throw new IOException("Truncated W3I data");
            position += count;
        }
    }
}
