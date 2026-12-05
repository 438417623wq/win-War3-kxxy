package com.winlator.wc3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Applies setup to the actual config/main entry points, not only editor metadata. */
public final class JassSetupEditor {
    public static final int MAX_SCRIPT_BYTES = 8 * 1024 * 1024;
    static final String PREFIX = "WlSetup_";
    private JassSetupEditor() {}

    public static byte[] apply(byte[] input, MapGameSettings settings, MapMetadata metadata) throws IOException {
        if (settings == null || metadata == null) throw new IOException("缺少开局方案或地图资料。");
        if (input == null || input.length > MAX_SCRIPT_BYTES) throw new IOException("地图缺少可处理的 JASS 开局脚本。");
        if (!metadata.isMelee() || metadata.hasFixedForces()) throw new IOException("目前仅支持普通对战地图的开局方案；自定义脚本地图不可安全改写。");
        String validation = settings.validate(metadata);
        if (validation != null) throw new IOException(validation);
        // Byte-preserving transport: existing script strings may use legacy encodings.
        String source = new String(input, StandardCharsets.ISO_8859_1);
        String code = maskCommentsAndStrings(source);
        if (code.contains(PREFIX)) throw new IOException("地图已经包含启动器方案脚本，请从原图生成。");
        Entry config = entry(code, "config"), main = entry(code, "main");
        List<MapGameSettings.Slot> slots = new ArrayList<>(settings.slots);
        slots.sort(Comparator.comparingInt(slot -> slot.id));
        List<Edit> edits = new ArrayList<>();
        edits.add(new Edit(Math.min(config.start, main.start), helpers(slots, settings, metadata)));
        edits.add(new Edit(config.end, "\n    call " + PREFIX + "Config()\n"));
        // JASS requires local declarations before statements.
        Matcher first = Pattern.compile("(?m)^[ \\t]*(?:call|set|if|loop|return)\\b").matcher(code);
        first.region(main.body, main.end);
        if (!first.find()) throw new IOException("地图 main 函数没有可识别的初始化语句。");
        edits.add(new Edit(first.start(), "    call " + PREFIX + "Runtime()\n"));
        edits.add(new Edit(main.end, "\n    call " + PREFIX + "Runtime()\n"));
        edits.sort((a, b) -> Integer.compare(b.at, a.at));
        StringBuilder result = new StringBuilder(source);
        for (Edit edit : edits) result.insert(edit.at, edit.text);
        byte[] output = result.toString().getBytes(StandardCharsets.ISO_8859_1);
        if (output.length > MAX_SCRIPT_BYTES) throw new IOException("方案脚本过大。");
        return output;
    }

    private static String helpers(List<MapGameSettings.Slot> slots, MapGameSettings settings, MapMetadata metadata) {
        StringBuilder b = new StringBuilder("\n// Launcher setup: original map stays unchanged.\n");
        b.append("function ").append(PREFIX).append("Config takes nothing returns nothing\n");
        int active = 0, teams = 1;
        for (MapGameSettings.Slot s : slots) if (active(s)) { active++; teams = Math.max(teams, s.team + 1); }
        call(b, "SetPlayers(" + active + ")");
        call(b, "SetTeams(" + teams + ")");
        call(b, "SetGameTypeSupported(GAME_TYPE_USE_MAP_SETTINGS, true)");
        call(b, "SetGamePlacement(" + (settings.teamsTogether ? "MAP_PLACEMENT_TEAMS_TOGETHER" : "MAP_PLACEMENT_USE_MAP_SETTINGS") + ")");
        flag(b, "MAP_LOCK_ALLIANCE_CHANGES", settings.lockTeams);
        flag(b, "MAP_RANDOM_HERO", settings.randomHeroes);
        flag(b, "MAP_RANDOM_RACES", settings.randomRaces);
        flag(b, "MAP_SHARED_ADVANCED_CONTROL", settings.sharedControl);
        flag(b, "MAP_USE_HANDICAPS", true);
        flag(b, "MAP_FOG_ALWAYS_VISIBLE", "visible".equals(settings.visibility));
        flag(b, "MAP_FOG_MAP_EXPLORED", "explored".equals(settings.visibility));
        flag(b, "MAP_FOG_HIDE_TERRAIN", "hidden".equals(settings.visibility));
        for (MapGameSettings.Slot s : slots) {
            String p = "Player(" + s.id + ")";
            String controller = "human".equals(s.controller) ? "MAP_CONTROL_USER" : "computer".equals(s.controller) ? "MAP_CONTROL_COMPUTER" : "MAP_CONTROL_NONE";
            call(b, "SetPlayerController(" + p + ", " + controller + ")");
            call(b, "SetPlayerSlotAvailable(" + p + ", " + controller + ")");
            call(b, "SetPlayerTeam(" + p + ", " + s.team + ")");
            call(b, "SetPlayerColor(" + p + ", ConvertPlayerColor(" + s.color + "))");
            call(b, "SetPlayerRacePreference(" + p + ", " + race(s, settings, metadata) + ")");
            call(b, "SetPlayerRaceSelectable(" + p + ", false)");
        }
        alliances(b, slots, settings);
        b.append("endfunction\n\nfunction ").append(PREFIX).append("Runtime takes nothing returns nothing\n");
        // Reapply after melee initialization, which can reset alliances/shared control.
        for (MapGameSettings.Slot s : slots) if (active(s)) {
            call(b, "SetPlayerTeam(Player(" + s.id + "), " + s.team + ")");
            call(b, "SetPlayerColor(Player(" + s.id + "), ConvertPlayerColor(" + s.color + "))");
            call(b, "SetPlayerHandicap(Player(" + s.id + "), " + String.format(java.util.Locale.ROOT, "%.2f", s.handicap / 100.0) + ")");
            call(b, "SetPlayerState(Player(" + s.id + "), PLAYER_STATE_ALLIED_VICTORY, 1)");
        }
        alliances(b, slots, settings);
        if ("visible".equals(settings.visibility)) {
            call(b, "FogMaskEnable(false)"); call(b, "FogEnable(false)");
        } else if ("explored".equals(settings.visibility)) {
            call(b, "FogMaskEnable(false)"); call(b, "FogEnable(true)");
        } else {
            call(b, "FogMaskEnable(true)"); call(b, "FogEnable(true)");
        }
        b.append("endfunction\n\n");
        return b.toString();
    }

    private static void alliances(StringBuilder b, List<MapGameSettings.Slot> slots, MapGameSettings settings) {
        for (MapGameSettings.Slot from : slots) for (MapGameSettings.Slot to : slots) {
            if (from.id == to.id) continue;
            boolean allied = active(from) && active(to) && from.team == to.team;
            String pair = "Player(" + from.id + "), Player(" + to.id + "), ";
            for (String type : new String[]{"PASSIVE", "HELP_REQUEST", "HELP_RESPONSE", "SHARED_XP", "SHARED_VISION"})
                call(b, "SetPlayerAlliance(" + pair + "ALLIANCE_" + type + ", " + allied + ")");
            call(b, "SetPlayerAlliance(" + pair + "ALLIANCE_SHARED_CONTROL, " + (allied && settings.sharedControl) + ")");
            call(b, "SetPlayerAlliance(" + pair + "ALLIANCE_SHARED_ADVANCED_CONTROL, " + (allied && settings.sharedControl) + ")");
        }
    }
    private static boolean active(MapGameSettings.Slot s) { return "human".equals(s.controller) || "computer".equals(s.controller); }
    private static String race(MapGameSettings.Slot s, MapGameSettings settings, MapMetadata metadata) {
        int value = settings.randomRaces ? 5 : s.race;
        if (value == 0) for (MapMetadata.Player p : metadata.players) if (p.id == s.id) { value = p.race; break; }
        switch (value) {
            case 1: return "RACE_PREF_HUMAN";
            case 2: return "RACE_PREF_ORC";
            case 3: return "RACE_PREF_UNDEAD";
            case 4: return "RACE_PREF_NIGHTELF";
            default: return "RACE_PREF_RANDOM";
        }
    }
    private static void call(StringBuilder b, String call) { b.append("    call ").append(call).append('\n'); }
    private static void flag(StringBuilder b, String flag, boolean value) { call(b, "SetMapFlag(" + flag + ", " + value + ")"); }

    /** Keep offsets/newlines but mask strings/comments so fake function tokens never become hooks. */
    static String maskCommentsAndStrings(String source) throws IOException {
        char[] chars = source.toCharArray();
        boolean string = false, comment = false, escaped = false;
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (comment) { if (c == '\n' || c == '\r') comment = false; else chars[i] = ' '; continue; }
            if (string) {
                chars[i] = (c == '\n' || c == '\r') ? c : ' ';
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') string = false;
                continue;
            }
            if (c == '"') { string = true; chars[i] = ' '; }
            else if (c == '/' && i + 1 < chars.length && chars[i + 1] == '/') { comment = true; chars[i] = ' '; }
        }
        if (string) throw new IOException("地图脚本字符串未闭合。");
        return new String(chars);
    }
    private static Entry entry(String code, String name) throws IOException {
        Matcher m = Pattern.compile("(?m)^[ \\t]*function\\s+" + name + "\\s+takes\\s+nothing\\s+returns\\s+nothing\\b").matcher(code);
        if (!m.find()) throw new IOException("地图缺少标准 " + name + " 开局函数。");
        int start = m.start(), body = m.end();
        if (m.find()) throw new IOException("地图包含重复的 " + name + " 函数。");
        Matcher end = Pattern.compile("(?m)^[ \\t]*endfunction\\b").matcher(code);
        end.region(body, code.length());
        if (!end.find()) throw new IOException("地图 " + name + " 函数未结束。");
        int finish = end.start();
        String bodyCode = code.substring(body, finish);
        if (Pattern.compile("(?m)^[ \t]*(?:function|return)\\b").matcher(bodyCode).find()) {
            throw new IOException("地图 " + name + " 函数包含不支持的提前返回或嵌套函数。");
        }
        return new Entry(start, body, finish);
    }
    private static final class Entry {
        final int start, body, end;
        Entry(int start, int body, int end) { this.start = start; this.body = body; this.end = end; }
    }
    private static final class Edit {
        final int at; final String text;
        Edit(int at, String text) { this.at = at; this.text = text; }
    }
}
