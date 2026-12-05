package com.winlator.wc3;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * Builds a launchable copy of a map whose {@code war3map.w3i} carries the saved setup.
 *
 * <p>The original map file is never modified. A patched copy is written next to it under a
 * dedicated sub-directory of {@code Maps/}, and launch arguments include the {@code Maps/} prefix
 * relative to the game root.
 *
 * <p>Anything that cannot be honoured is refused rather than silently approximated: a map
 * that fixes its own forces, an unsupported W3I version, or a draft that fails validation.
 * Callers fall back to the original map when this throws.
 */
public final class MapSetupPatcher {
    /** Sub-directory of Maps/ holding generated copies. Scanned maps skip it. */
    public static final String PATCH_DIR = "WinlatorSetup";
    private static final String TAG = "Wc3SetupPatch";

    private MapSetupPatcher() {}

    /** Whether a scanned path belongs to a generated copy and must stay out of the map list. */
    public static boolean isPatchPath(String relativePath) {
        if (relativePath == null) return false;
        String normalized = relativePath.replace('/', '\\');
        return normalized.equals(PATCH_DIR) || normalized.startsWith(PATCH_DIR + "\\");
    }

    /**
     * Writes a patched copy of {@code map} and returns it.
     *
     * @param gameDir game root containing {@code Maps/}
     * @throws IOException with a user-presentable message when no patch can be produced
     */
    public static File createPatchedMap(File gameDir, MapScanner.GameMap map,
                                        MapGameSettings settings) throws IOException {
        if (gameDir == null || map == null || settings == null) {
            throw new IOException("缺少地图或对局方案。");
        }
        if (!settings.enabled) throw new IOException("该地图未启用对局方案。");

        File mapsDir = new File(gameDir, MapScanner.MAPS_DIR);
        if (!mapsDir.isDirectory()) throw new IOException("找不到游戏的 Maps 目录。");

        File patchDir = new File(mapsDir, PATCH_DIR);
        if (!patchDir.isDirectory() && !patchDir.mkdirs()) {
            throw new IOException("无法创建方案地图目录。");
        }

        // Read the map's own metadata so the patch is validated against what is really in the file.
        MapMetadata metadata;
        byte[] w3i;
        byte[] script;
        String scriptName;
        try (MpqArchive archive = new MpqArchive(map.file)) {
            w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            if (w3i == null) throw new IOException("地图缺少 war3map.w3i。");
            scriptName = "war3map.j";
            script = archive.readFile(scriptName, JassSetupEditor.MAX_SCRIPT_BYTES);
            if (script == null) {
                scriptName = "Scripts\\war3map.j";
                script = archive.readFile(scriptName, JassSetupEditor.MAX_SCRIPT_BYTES);
            }
            byte[] wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            try {
                metadata = wts == null ? W3iParser.parse(w3i) : W3iParser.parse(w3i, wts);
            }
            catch (IOException e) {
                throw new IOException("无法解析地图信息：" + e.getMessage());
            }
        }

        byte[] patched;
        byte[] patchedScript;
        try {
            patched = W3iEditor.apply(w3i, settings, metadata);
            patchedScript = JassSetupEditor.apply(script, settings, metadata);
        }
        catch (IOException e) {
            throw new IOException("该地图不支持应用对局方案：" + e.getMessage());
        }

        File target = new File(patchDir, patchFileName(map));
        java.util.Map<String, byte[]> replacements = new java.util.LinkedHashMap<>();
        replacements.put("war3map.w3i", patched);
        replacements.put(scriptName, patchedScript);
        File written = MpqWriter.write(map.file, target, replacements);

        // Prove the result is readable and carries the intended players before handing it to the game.
        verify(written, metadata, patched, scriptName, patchedScript);
        android.util.Log.i(TAG, "patched map written: " + written.getAbsolutePath()
            + " (" + written.length() + " bytes) from " + map.file.getName());
        return written;
    }

    /** Rebuilds the patched copy's metadata and confirms it still parses to the same slot count. */
    private static void verify(File patched, MapMetadata original, byte[] expectedW3i,
                               String scriptName, byte[] expectedScript) throws IOException {
        try (MpqArchive archive = new MpqArchive(patched)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            if (!java.util.Arrays.equals(expectedW3i, w3i)
                    || !java.util.Arrays.equals(expectedScript, archive.readFile(scriptName, JassSetupEditor.MAX_SCRIPT_BYTES))) {
                throw new IOException("方案地图的玩家资料或开局脚本校验失败。");
            }
            MapMetadata result;
            try {
                result = W3iParser.parse(w3i);
            }
            catch (IOException e) {
                throw new IOException("方案地图校验失败：" + e.getMessage());
            }
            if (result.players.size() != original.players.size()) {
                throw new IOException("方案地图的玩家数量与原图不一致。");
            }
            if (result.forces.isEmpty()) throw new IOException("方案地图缺少队伍信息。");
        }
    }

    private static String patchFileName(MapScanner.GameMap map) {
        String base = map.name;
        StringBuilder clean = new StringBuilder(base.length());
        for (int i = 0; i < base.length() && clean.length() < 96; i++) {
            char c = base.charAt(i);
            // Keep the name shell- and path-safe: -loadfile is passed as a quoted argument.
            if (c == '"' || c == '\\' || c == '/' || c == ':' || c == '*' || c == '?'
                    || c == '<' || c == '>' || c == '|' || Character.isISOControl(c)) {
                clean.append('_');
            }
            else clean.append(c);
        }
        if (clean.length() == 0) clean.append("map");
        return clean + " (方案)" + map.extension;
    }

    /** Path relative to Maps for validation; launch arguments must add the Maps prefix. */
    public static String relativePath(File patched) {
        return PATCH_DIR + "\\" + patched.getName();
    }

    /** Removes generated copies for a map; used when a draft is cleared or the map changes. */
    public static void deletePatchedMap(File gameDir, MapScanner.GameMap map) {
        if (gameDir == null || map == null) return;
        File patchDir = new File(new File(gameDir, MapScanner.MAPS_DIR), PATCH_DIR);
        File target = new File(patchDir, patchFileName(map));
        if (target.isFile() && !target.delete()) target.deleteOnExit();
    }

    static String describe(File file) {
        return String.format(Locale.ENGLISH, "%s (%d KB)", file.getName(), file.length() / 1024);
    }
}
