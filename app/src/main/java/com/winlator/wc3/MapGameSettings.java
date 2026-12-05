package com.winlator.wc3;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** A mutable setup draft. This model never applies changes to a map or a running game. */
public final class MapGameSettings {
    public static final int MAX_SLOTS = 12;
    public static final int MAX_NAME_LENGTH = 128;

    /** Explicit draft marker; creating defaults or loading absent settings never enables it. */
    public boolean enabled = false;
    public List<Slot> slots = new ArrayList<>();
    public boolean lockTeams;
    public boolean teamsTogether;
    public boolean sharedControl;
    public boolean randomRaces;
    public boolean randomHeroes;
    public String visibility = "default";
    public String observers = "none";

    public static final class Slot {
        /** The original W3I player ID, never the row index in the draft. */
        public int id;
        public String name = "";
        public String controller = "open";
        public String difficulty = "normal";
        /** 0 keeps the map's race; 1..4 are races and 5 is random. */
        public int race;
        public int team;
        public int color;
        public int handicap = 100;
    }

    public static MapGameSettings defaults(MapMetadata metadata) {
        MapGameSettings result = new MapGameSettings();
        if (metadata == null) return result;
        result.lockTeams = metadata.hasFixedForces();
        boolean localHumanAssigned = false;
        boolean[] seen = new boolean[MAX_SLOTS];
        for (MapMetadata.Player player : metadata.players) {
            if (!isPlayable(player) || player.id < 0 || player.id >= MAX_SLOTS || seen[player.id]) continue;
            seen[player.id] = true;
            Slot slot = new Slot();
            slot.id = player.id;
            slot.name = defaultName(player);
            slot.color = player.id;
            int force = metadata.hasFixedForces() ? forceFor(metadata, player.id) : -1;
            slot.team = force >= 0 && force < MAX_SLOTS ? force : player.id;
            if (player.controller == 1 && !localHumanAssigned) {
                slot.controller = "human";
                localHumanAssigned = true;
            }
            else if (player.controller == 2 || isStandardMelee(metadata)) {
                slot.controller = "computer";
            }
            result.slots.add(slot);
        }
        return result;
    }

    /** Returns a user-facing reason, or null when this draft is valid. Disabled drafts are checked too. */
    public String validate(MapMetadata metadata) {
        if (metadata == null) return "无法读取地图的玩家信息。";
        if (slots == null || slots.size() > MAX_SLOTS) return "玩家槽位列表无效。";
        MapMetadata.Player[] available = new MapMetadata.Player[MAX_SLOTS];
        boolean[] originalIds = new boolean[MAX_SLOTS];
        int expectedCount = 0;
        for (MapMetadata.Player player : metadata.players) {
            if (player == null) return "地图的玩家信息无效。";
            if (player.id < 0 || player.id >= MAX_SLOTS) {
                if (isPlayable(player)) return "当前仅支持原始编号为 0–11 的玩家槽位。";
                continue;
            }
            if (originalIds[player.id]) return "地图包含重复的玩家编号。";
            originalIds[player.id] = true;
            if (isPlayable(player)) {
                available[player.id] = player;
                expectedCount++;
            }
        }
        if (expectedCount == 0) return "地图没有可配置的玩家槽位。";
        if (slots.size() != expectedCount) return "玩家槽位与地图不匹配，请恢复默认设置。";
        if (!oneOf(visibility, "default", "explored", "visible", "hidden")) return "地图可见性设置无效。";
        if (!oneOf(observers, "none", "defeat", "allowed", "referees")) return "观察者设置无效。";
        if (metadata.hasFixedForces()) {
            if (!lockTeams) return "该地图使用固定队伍，不能解除队伍锁定。";
            if (metadata.forces.size() > MAX_SLOTS) return "地图的固定队伍信息无效。";
        }
        if (metadata.hasFixedRace() && randomRaces) return "该地图锁定了种族，不能启用随机种族。";

        boolean[] seen = new boolean[MAX_SLOTS];
        boolean[] colors = new boolean[MAX_SLOTS];
        boolean standardMelee = isStandardMelee(metadata);
        for (Slot slot : slots) {
            if (slot == null || slot.id < 0 || slot.id >= MAX_SLOTS || available[slot.id] == null) {
                return "设置包含地图中不存在或不可编辑的玩家槽位。";
            }
            if (seen[slot.id]) return "设置包含重复的玩家槽位。";
            seen[slot.id] = true;
            MapMetadata.Player player = available[slot.id];
            String label = "玩家 " + (slot.id + 1) + "：";
            if (!validName(slot.name)) return label + "名称无效或超过 128 个字符。";
            if (!oneOf(slot.controller, "human", "computer", "open", "closed")) return label + "玩家类型无效。";
            if (!oneOf(slot.difficulty, "easy", "normal", "hard")) return label + "电脑难度无效。";
            if (slot.race < 0 || slot.race > 5) return label + "种族设置无效。";
            if (slot.team < 0 || slot.team >= MAX_SLOTS) return label + "队伍编号必须在 1–12 之间。";
            if (slot.color < 0 || slot.color >= MAX_SLOTS) return label + "颜色设置无效。";
            if (slot.handicap < 50 || slot.handicap > 100 || slot.handicap % 10 != 0) {
                return label + "生命值比例必须为 50–100 之间的整十数。";
            }
            // Custom maps often refer to these computers and colors directly from their scripts.
            if (!standardMelee && player.controller == 2 && !"computer".equals(slot.controller)) {
                return label + "地图预设的电脑槽位不能更改玩家类型。";
            }
            if (!standardMelee && slot.color != player.id) return label + "该地图必须保留原始玩家颜色。";
            if (metadata.hasFixedForces()) {
                int team = forceFor(metadata, player.id);
                if (team < 0) return label + "地图的固定队伍归属缺失或重复。";
                if (slot.team != team) return label + "该地图的队伍由地图作者固定。";
            }
            if (metadata.hasFixedRace() && slot.race != 0
                    && !(player.race >= 1 && player.race <= 4 && slot.race == player.race)) {
                return label + "该地图的种族由地图作者固定。";
            }
            // An open slot still reserves its color for a player who could occupy it.
            if (!"closed".equals(slot.controller)) {
                if (colors[slot.color]) return "未关闭的玩家槽位不能使用相同颜色。";
                colors[slot.color] = true;
            }
        }
        if (humanCount() != 1) return "单机设置必须且只能包含一名本地玩家。";
        return null;
    }

    /** Includes the explicit draft marker; row order does not change a slot's identity. */
    public boolean isDefault(MapMetadata metadata) {
        MapGameSettings baseline = defaults(metadata);
        if (enabled != baseline.enabled || lockTeams != baseline.lockTeams
                || teamsTogether != baseline.teamsTogether || sharedControl != baseline.sharedControl
                || randomRaces != baseline.randomRaces || randomHeroes != baseline.randomHeroes
                || !Objects.equals(visibility, baseline.visibility) || !Objects.equals(observers, baseline.observers)
                || slots == null || slots.size() != baseline.slots.size()) return false;
        boolean[] seen = new boolean[MAX_SLOTS];
        for (Slot slot : slots) {
            if (slot == null || slot.id < 0 || slot.id >= MAX_SLOTS || seen[slot.id]) return false;
            seen[slot.id] = true;
            Slot original = baseline.findSlot(slot.id);
            if (original == null || !Objects.equals(slot.name, original.name)
                    || !Objects.equals(slot.controller, original.controller)
                    || !Objects.equals(slot.difficulty, original.difficulty)
                    || slot.race != original.race || slot.team != original.team
                    || slot.color != original.color || slot.handicap != original.handicap) return false;
        }
        return true;
    }

    public int humanCount() { return count("human"); }
    public int computerCount() { return count("computer"); }
    public int openCount() { return count("open"); }

    public Slot findSlot(int id) {
        if (slots != null) for (Slot slot : slots) if (slot != null && slot.id == id) return slot;
        return null;
    }

    private int count(String controller) {
        int count = 0;
        if (slots != null) for (Slot slot : slots) if (slot != null && controller.equals(slot.controller)) count++;
        return count;
    }

    private static boolean isPlayable(MapMetadata.Player player) {
        return player != null && (player.controller == 1 || player.controller == 2);
    }

    private static boolean isStandardMelee(MapMetadata metadata) {
        return metadata.isMelee() && !metadata.hasFixedForces() && !metadata.hasFixedRace();
    }

    /** -1 means missing or ambiguous; never invent a force for an authored fixed-force map. */
    private static int forceFor(MapMetadata metadata, int id) {
        int result = -1;
        for (int i = 0; i < metadata.forces.size(); i++) {
            MapMetadata.Force force = metadata.forces.get(i);
            if (force != null && (force.playerMask & (1 << id)) != 0) {
                if (result != -1) return -1;
                result = i;
            }
        }
        return result;
    }

    static boolean oneOf(String value, String... choices) {
        for (String choice : choices) if (choice.equals(value)) return true;
        return false;
    }

    static boolean validName(String name) {
        if (name == null || name.length() > MAX_NAME_LENGTH || name.trim().isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i))) return false;
        return true;
    }

    private static String defaultName(MapMetadata.Player player) {
        StringBuilder clean = new StringBuilder();
        String name = player.name == null ? "" : player.name;
        for (int i = 0; i < name.length() && clean.length() < MAX_NAME_LENGTH; i++) {
            char character = name.charAt(i);
            if (!Character.isISOControl(character)) clean.append(character);
        }
        if (clean.length() > 0 && Character.isHighSurrogate(clean.charAt(clean.length() - 1))) {
            clean.setLength(clean.length() - 1);
        }
        String result = clean.toString().trim();
        return result.isEmpty() ? "玩家 " + (player.id + 1) : result;
    }
}
