package com.winlator.wc3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable, display-ready metadata from war3map.w3i and war3map.wts. */
public final class MapMetadata {
    public static final int FLAG_MELEE = 0x0004;
    public static final int FLAG_FIXED_PLAYER_SETTINGS = 0x0020;
    public static final int FLAG_CUSTOM_FORCES = 0x0040;

    public final String name;
    public final String author;
    public final String description;
    public final String suggestedPlayers;
    public final int formatVersion;
    public final int width;
    public final int height;
    public final int flags;
    public final char tileset;
    public final List<Player> players;
    public final List<Force> forces;

    public MapMetadata(String name, String author, String description, String suggestedPlayers,
                       int formatVersion, int width, int height, int flags, char tileset,
                       List<Player> players, List<Force> forces) {
        this.name = name == null ? "" : name;
        this.author = author == null ? "" : author;
        this.description = description == null ? "" : description;
        this.suggestedPlayers = suggestedPlayers == null ? "" : suggestedPlayers;
        this.formatVersion = formatVersion;
        this.width = width;
        this.height = height;
        this.flags = flags;
        this.tileset = tileset;
        this.players = Collections.unmodifiableList(new ArrayList<>(players));
        this.forces = Collections.unmodifiableList(new ArrayList<>(forces));
    }

    public boolean isMelee() {
        return (flags & FLAG_MELEE) != 0;
    }

    /** The map uses its authored forces rather than player-selected teams. */
    public boolean hasFixedForces() {
        return (flags & FLAG_CUSTOM_FORCES) != 0;
    }

    public boolean hasFixedRace() {
        return (flags & FLAG_FIXED_PLAYER_SETTINGS) != 0;
    }

    public static final class Player {
        /** Slot ID, not the index in the players list. */
        public final int id;
        /** W3I controller: 1 human, 2 computer, 3 neutral, 4 rescuable. */
        public final int controller;
        /** W3I race: 1 human, 2 orc, 3 undead, 4 night elf, 5 selectable. */
        public final int race;
        public final String name;
        public final int rawFlags;
        public final boolean fixedStartPosition;

        public Player(int id, int controller, int race, String name, boolean fixedStartPosition) {
            this(id, controller, race, name, fixedStartPosition ? 1 : 0);
        }

        public Player(int id, int controller, int race, String name, int rawFlags) {
            this.id = id;
            this.controller = controller;
            this.race = race;
            this.name = name == null ? "" : name;
            this.rawFlags = rawFlags;
            this.fixedStartPosition = (rawFlags & 1) != 0;
        }
    }

    public static final class Force {
        public final int flags;
        public final int playerMask;
        public final String name;

        public Force(int flags, int playerMask, String name) {
            this.flags = flags;
            this.playerMask = playerMask;
            this.name = name == null ? "" : name;
        }
    }
}
