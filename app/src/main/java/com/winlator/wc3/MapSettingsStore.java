package com.winlator.wc3;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/** Persists setup drafts under MapLibraryStore's path and file-revision fingerprint. */
public final class MapSettingsStore {
    private static final int VERSION = 1;
    private static final int MAX_JSON_LENGTH = 32768;
    private final MapLibraryStore library;

    public MapSettingsStore(Context context) {
        library = new MapLibraryStore(context);
    }

    public MapGameSettings load(File file, MapMetadata metadata) {
        MapGameSettings defaults = MapGameSettings.defaults(metadata);
        // Metadata can be temporarily unavailable; do not erase a draft without its slot identity.
        if (metadata == null) return defaults;
        try {
            String saved = library.getSetup(file);
            if (saved == null || saved.isEmpty()) return defaults;
            if (saved.length() > MAX_JSON_LENGTH) return reset(file, defaults);
            JSONObject object = new JSONObject(saved);
            if (integer(object, "version", VERSION, VERSION, VERSION) != VERSION) return reset(file, defaults);
            Object rawSlots = object.opt("slots");
            if (!(rawSlots instanceof JSONArray)) return reset(file, defaults);
            JSONArray array = (JSONArray) rawSlots;
            if (array.length() != defaults.slots.size() || array.length() > MapGameSettings.MAX_SLOTS) {
                return reset(file, defaults);
            }
            MapGameSettings settings = MapGameSettings.defaults(metadata);
            settings.enabled = bool(object, "enabled", false);
            settings.lockTeams = bool(object, "lockTeams", settings.lockTeams);
            settings.teamsTogether = bool(object, "teamsTogether", settings.teamsTogether);
            settings.sharedControl = bool(object, "sharedControl", settings.sharedControl);
            settings.randomRaces = bool(object, "randomRaces", settings.randomRaces);
            settings.randomHeroes = bool(object, "randomHeroes", settings.randomHeroes);
            settings.visibility = choice(object.opt("visibility"), settings.visibility,
                    "default", "explored", "visible", "hidden");
            settings.observers = choice(object.opt("observers"), settings.observers,
                    "none", "defeat", "allowed", "referees");
            boolean[] seen = new boolean[MapGameSettings.MAX_SLOTS];
            for (int i = 0; i < array.length(); i++) {
                Object rawSlot = array.opt(i);
                if (!(rawSlot instanceof JSONObject)) return reset(file, defaults);
                JSONObject entry = (JSONObject) rawSlot;
                int id = integer(entry, "id", -1, 0, MapGameSettings.MAX_SLOTS - 1);
                if (id < 0 || seen[id]) return reset(file, defaults);
                seen[id] = true;
                MapGameSettings.Slot slot = settings.findSlot(id);
                if (slot == null) return reset(file, defaults);
                slot.name = name(entry, slot.name);
                slot.controller = slotChoice(entry, "controller", slot.controller, "human", "computer", "open", "closed");
                slot.difficulty = slotChoice(entry, "difficulty", slot.difficulty, "easy", "normal", "hard");
                slot.race = integer(entry, "race", slot.race, 0, 5);
                slot.team = integer(entry, "team", slot.team, 0, MapGameSettings.MAX_SLOTS - 1);
                slot.color = integer(entry, "color", slot.color, 0, MapGameSettings.MAX_SLOTS - 1);
                slot.handicap = integer(entry, "handicap", slot.handicap, 50, 100);
            }
            // Do not partially restore an invalid roster or leave its enabled marker behind.
            return settings.validate(metadata) == null ? settings : reset(file, defaults);
        }
        catch (JSONException | RuntimeException ignored) {
            return reset(file, defaults);
        }
    }

    public void save(File file, MapGameSettings settings) {
        if (!validSlots(settings)) {
            clear(file);
            return;
        }
        try {
            JSONObject object = new JSONObject();
            object.put("version", VERSION);
            object.put("enabled", settings.enabled);
            object.put("lockTeams", settings.lockTeams);
            object.put("teamsTogether", settings.teamsTogether);
            object.put("sharedControl", settings.sharedControl);
            object.put("randomRaces", settings.randomRaces);
            object.put("randomHeroes", settings.randomHeroes);
            object.put("visibility", choice(settings.visibility, "default", "default", "explored", "visible", "hidden"));
            object.put("observers", choice(settings.observers, "none", "none", "defeat", "allowed", "referees"));
            JSONArray array = new JSONArray();
            for (MapGameSettings.Slot slot : settings.slots) {
                JSONObject entry = new JSONObject();
                entry.put("id", slot.id);
                entry.put("name", slot.name);
                entry.put("controller", slot.controller);
                entry.put("difficulty", slot.difficulty);
                entry.put("race", slot.race);
                entry.put("team", slot.team);
                entry.put("color", slot.color);
                entry.put("handicap", slot.handicap);
                array.put(entry);
            }
            object.put("slots", array);
            String serialized = object.toString();
            if (serialized == null || serialized.length() > MAX_JSON_LENGTH) clear(file);
            else library.saveSetup(file, serialized);
        }
        catch (JSONException ignored) {
            clear(file);
        }
    }

    public void clear(File file) {
        library.clearSetup(file);
    }

    private MapGameSettings reset(File file, MapGameSettings defaults) {
        clear(file);
        return defaults;
    }

    /** JSONObject's optBoolean/optInt coerce strings; saved values must have the declared type. */
    private static boolean bool(JSONObject object, String key, boolean fallback) {
        Object value = object.opt(key);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private static int integer(JSONObject object, String key, int fallback, int min, int max) throws JSONException {
        if (!object.has(key)) return fallback;
        Object value = object.opt(key);
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            if (number >= min && number <= max && number == Math.rint(number)) return (int) number;
        }
        throw new JSONException("Invalid integer: " + key);
    }

    private static String choice(Object value, String fallback, String... choices) {
        return value instanceof String && MapGameSettings.oneOf((String) value, choices) ? (String) value : fallback;
    }

    private static String slotChoice(JSONObject object, String key, String fallback, String... choices) throws JSONException {
        if (!object.has(key)) return fallback;
        String value = choice(object.opt(key), null, choices);
        if (value == null) throw new JSONException("Invalid slot choice: " + key);
        return value;
    }

    private static String name(JSONObject object, String fallback) throws JSONException {
        if (!object.has("name")) return fallback;
        Object value = object.opt("name");
        if (value instanceof String && MapGameSettings.validName((String) value)) return (String) value;
        throw new JSONException("Invalid slot name");
    }

    /** Checks what can be verified without metadata; load additionally enforces the map's locks. */
    private static boolean validSlots(MapGameSettings settings) {
        if (settings == null || settings.slots == null || settings.slots.isEmpty()
                || settings.slots.size() > MapGameSettings.MAX_SLOTS || settings.humanCount() != 1) return false;
        boolean[] ids = new boolean[MapGameSettings.MAX_SLOTS];
        boolean[] colors = new boolean[MapGameSettings.MAX_SLOTS];
        for (MapGameSettings.Slot slot : settings.slots) {
            if (slot == null || slot.id < 0 || slot.id >= MapGameSettings.MAX_SLOTS || ids[slot.id]
                    || !MapGameSettings.validName(slot.name)
                    || !MapGameSettings.oneOf(slot.controller, "human", "computer", "open", "closed")
                    || !MapGameSettings.oneOf(slot.difficulty, "easy", "normal", "hard")
                    || slot.race < 0 || slot.race > 5 || slot.team < 0 || slot.team >= MapGameSettings.MAX_SLOTS
                    || slot.color < 0 || slot.color >= MapGameSettings.MAX_SLOTS
                    || slot.handicap < 50 || slot.handicap > 100 || slot.handicap % 10 != 0) return false;
            ids[slot.id] = true;
            if (!"closed".equals(slot.controller)) {
                if (colors[slot.color]) return false;
                colors[slot.color] = true;
            }
        }
        return true;
    }
}
