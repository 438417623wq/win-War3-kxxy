package com.winlator.wc3;

import com.winlator.xserver.ScreenInfo;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class WarcraftDisplayConfigTest {
    @Test public void recognizesUnixAndWindowsGamePaths() {
        assertTrue(WarcraftDisplayConfig.shouldSync("Other", "/games/War3.exe"));
        assertTrue(WarcraftDisplayConfig.shouldSync("Other", "W:\\Games\\WARCRAFT III.EXE"));
        assertTrue(WarcraftDisplayConfig.shouldSync("Other", "Frozen Throne.exe"));
        assertFalse(WarcraftDisplayConfig.shouldSync("Other", "/games/notwar3.exe"));
        assertFalse(WarcraftDisplayConfig.shouldSync("Other", "/games/war3.exe.bak"));
    }

    @Test public void dedicatedContainerSupportsCustomGameLoaders() {
        assertTrue(WarcraftDisplayConfig.shouldSync("warcraftiii", "/games/custom.exe"));
        assertFalse(WarcraftDisplayConfig.shouldSync("WarcraftIII", null));
        assertFalse(WarcraftDisplayConfig.shouldSync("WarcraftIII", ""));
    }

    @Test public void everyPresetOverridesStaleGameResolutionOnly() {
        for (LauncherConfig.Preset preset : LauncherConfig.Preset.values()) {
            Map<String, Integer> settings = new HashMap<>();
            settings.put("reswidth", 800);
            settings.put("resheight", 600);
            settings.put("colordepth", 32);
            settings.put("WindowMode", 1);
            ScreenInfo screen = new ScreenInfo(preset.screenSize);
            WarcraftDisplayConfig.syncResolution(screen, (key, name, value) -> {
                assertEquals("Software\\Blizzard Entertainment\\Warcraft III\\Video", key);
                settings.put(name, value);
            });
            assertEquals(Integer.valueOf(screen.width), settings.get("reswidth"));
            assertEquals(Integer.valueOf(screen.height), settings.get("resheight"));
            assertEquals(Integer.valueOf(32), settings.get("colordepth"));
            assertEquals(Integer.valueOf(1), settings.get("WindowMode"));
            assertEquals(4, settings.size());
        }
    }

    @Test public void usesResolvedSessionDimensionsIncludingOrientation() {
        Map<String, Integer> settings = new HashMap<>();
        WarcraftDisplayConfig.syncResolution(new ScreenInfo(720, 1280), (key, name, value) -> settings.put(name, value));
        assertEquals(Integer.valueOf(720), settings.get("reswidth"));
        assertEquals(Integer.valueOf(1280), settings.get("resheight"));
    }
}
