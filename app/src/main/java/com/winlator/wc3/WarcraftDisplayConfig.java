package com.winlator.wc3;

import com.winlator.xserver.ScreenInfo;

/** Keeps the game's saved video mode aligned with the desktop used for this session. */
public final class WarcraftDisplayConfig {
    public static final String VIDEO_KEY = "Software\\Blizzard Entertainment\\Warcraft III\\Video";

    private WarcraftDisplayConfig() {}

    public interface DwordWriter {
        void set(String key, String name, int value);
    }

    public static boolean shouldSync(String containerName, String executablePath) {
        if (executablePath == null || executablePath.isEmpty()) return false;
        if (LauncherConfig.CONTAINER_NAME.equalsIgnoreCase(containerName)) return true;
        String name = executablePath.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        return LauncherConfig.WAR3_EXE.equalsIgnoreCase(name)
            || LauncherConfig.GAME_EXE.equalsIgnoreCase(name)
            || LauncherConfig.TFT_EXE.equalsIgnoreCase(name);
    }

    public static void syncResolution(ScreenInfo screenInfo, DwordWriter registry) {
        registry.set(VIDEO_KEY, "reswidth", screenInfo.width);
        registry.set(VIDEO_KEY, "resheight", screenInfo.height);
    }
}
