package com.winlator.wc3;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.winlator.core.KeyValueSet;

import org.junit.Test;

/**
 * 「解锁帧率」开关在 dxwrapperConfig 上的改写规则。
 *
 * <p>这段逻辑会随启动 overrides 下发，写错就会把 DXVK 版本或 VKD3D 配置弄丢，
 * 或者留下 maxFrameRate 把帧率重新压回 60，所以单独覆盖。
 */
public class LauncherConfigFpsUnlockTest {

    private static KeyValueSet mainConfig(String config) {
        int separator = config.indexOf("|");
        return new KeyValueSet(separator != -1 ? config.substring(0, separator) : config);
    }

    @Test
    public void emptyConfigStillGetsBothKeys() {
        String result = LauncherConfig.buildFpsUnlockedDXWrapperConfig("");

        assertEquals("0", mainConfig(result).get("framerate"));
        assertEquals("1", mainConfig(result).get(LauncherConfig.DXWRAPPER_KEY_UNLOCK_FPS));
    }

    @Test
    public void existingFramerateIsForcedToUnlimited() {
        String result = LauncherConfig.buildFpsUnlockedDXWrapperConfig("version=2.7.1-binsem-gpl,framerate=60");

        KeyValueSet config = mainConfig(result);
        assertEquals("0", config.get("framerate"));
        assertEquals("1", config.get(LauncherConfig.DXWRAPPER_KEY_UNLOCK_FPS));
        // 版本必须保留，否则 DXVK 会掉回默认版本
        assertEquals("2.7.1-binsem-gpl", config.get("version"));
    }

    @Test
    public void vkd3dPartIsPassedThroughUntouched() {
        String vkd3d = "version=2.14,features=all";
        String result = LauncherConfig.buildFpsUnlockedDXWrapperConfig("version=2.7.1|"+vkd3d);

        int separator = result.indexOf("|");
        assertTrue(separator != -1);
        assertEquals(vkd3d, result.substring(separator+1));
        assertEquals("2.7.1", mainConfig(result).get("version"));
    }

    @Test
    public void nullConfigDoesNotCrash() {
        String result = LauncherConfig.buildFpsUnlockedDXWrapperConfig(null);

        assertEquals("0", mainConfig(result).get("framerate"));
        assertFalse(mainConfig(result).isEmpty());
    }

    @Test
    public void unlockArgIsNativeFullscreen() {
        assertEquals("-nativefullscr", LauncherConfig.FPS_UNLOCK_ARG);
    }

    @Test
    public void graphicsConfigForcesMailboxAndUnlimited() {
        String result = LauncherConfig.buildFpsUnlockedGraphicsDriverConfig("presentMode=2,framerate=60,vkMaxVersion=1.3");

        KeyValueSet config = mainConfig(result);
        assertEquals(String.valueOf(LauncherConfig.VORTEK_PRESENT_MODE_MAILBOX), config.get("presentMode"));
        assertEquals("0", config.get("framerate"));
        assertEquals("1", config.get(LauncherConfig.VORTEK_KEY_UNLOCK_FPS));
        // Vulkan 版本设置必须保留
        assertEquals("1.3", config.get("vkMaxVersion"));
    }

    @Test
    public void graphicsConfigKeepsOpenGlSection() {
        String result = LauncherConfig.buildFpsUnlockedGraphicsDriverConfig("presentMode=2|presentMode=1");

        int separator = result.indexOf("|");
        assertTrue(separator != -1);
        assertEquals("presentMode=1", result.substring(separator+1));
        // 第一段（Vulkan）被改，第二段（OpenGL）不受影响
        assertEquals(String.valueOf(LauncherConfig.VORTEK_PRESENT_MODE_MAILBOX), mainConfig(result).get("presentMode"));
    }

    @Test
    public void mailboxIndexMatchesPresentModeEnum() {
        // native 的 supportedPresentModes 与 GPUHelper.VkPresentMode 顺序一致，序号错了会变成 FIFO/IMMEDIATE
        assertEquals(com.winlator.core.GPUHelper.VkPresentMode.MAILBOX.ordinal(),
            LauncherConfig.VORTEK_PRESENT_MODE_MAILBOX);
    }
}
