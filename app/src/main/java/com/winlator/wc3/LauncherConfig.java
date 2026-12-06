package com.winlator.wc3;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.DXWrappers;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.KeyValueSet;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/**
 * 启动器的持久化配置与启动参数生成。
 *
 * <p>设计上刻意只维护一个游戏目录与一个目标容器：WC3 玩家通常只有一份游戏，
 * 多容器多目录只会让界面变复杂。后续调整都在这个容器上进行。
 */
public class LauncherConfig {
    private static final String KEY_GAME_DIR = "wc3_game_dir";
    private static final String KEY_LAST_MAP = "wc3_last_map";
    private static final String KEY_CONTROLS_PROFILE = "wc3_controls_profile";
    private static final String KEY_PRESET = "wc3_preset";
    private static final String KEY_LAUNCH_EXE = "wc3_launch_exe";
    private static final String KEY_FPS_UNLOCK = "wc3_fps_unlock";

    /**
     * 解除 60 帧锁定的命令行开关。
     *
     * <p>WC3 默认以「全屏窗口化」运行，帧率被垂直同步锁在桌面刷新率上；暴雪论坛给出的
     * 官方解法就是用原生全屏启动，绕开窗口化合成。仅对真正的游戏主程序有效。
     */
    public static final String FPS_UNLOCK_ARG = "-nativefullscr";

    /** dxwrapperConfig 里标记「关掉 DXVK 垂直同步」的键，由 DXVKConfigDialog 消费。 */
    public static final String DXWRAPPER_KEY_UNLOCK_FPS = "unlockFps";

    /**
     * graphicsDriverConfig 里标记「Vortek 不锁帧」的键。
     *
     * <p>Vortek 的帧率上限来自 native 层：{@code vk_context.c} 在呈现模式为 FIFO 且帧率为 0 时
     * 会把 {@code maxFramerate} 当成 60 来节流。这个键让 Java 侧在构造 {@code Options} 时
     * 直接把呈现模式改成 MAILBOX、帧率归零，顺便让配置对话框不回退成 60。
     */
    public static final String VORTEK_KEY_UNLOCK_FPS = "unlockFps";

    /** {@code GraphicsDrivers.VORTEK} 的呈现模式序号：IMMEDIATE=0, MAILBOX=1, FIFO=2。 */
    public static final int VORTEK_PRESENT_MODE_MAILBOX = 1;

    /** 目标容器名，固定一个，所有调整都落在它上面。 */
    public static final String CONTAINER_NAME = "WarcraftIII";

    /**
     * 默认启动程序。
     *
     * <p>{@code War3.exe} 才是真正的游戏主程序，{@code Warcraft III.exe} 只是 280KB 的
     * loader（会把参数转发给 War3.exe）。早期版本把默认值写成 loader，实测启动更慢且
     * 行为不稳定，因此默认改为 {@code War3.exe}。
     */
    public static final String WAR3_EXE = "War3.exe";
    public static final String GAME_EXE = "Warcraft III.exe";
    public static final String TFT_EXE = "Frozen Throne.exe";

    /** 用户设置缺失或文件不存在时的回退顺序。 */
    private static final String[] FALLBACK_EXES = {WAR3_EXE, GAME_EXE, TFT_EXE};

    /** 内置虚拟按键方案 id，1 号在 Winlator assets 里就叫 "RTS"。 */
    public static final int DEFAULT_CONTROLS_PROFILE = 1;

    /** 画质预设。 */
    public enum Preset {
        PERFORMANCE("性能", "turnip", "dxvk", "PERFORMANCE", "1280x720"),
        BALANCED("均衡", "turnip", "dxvk", "INTERMEDIATE", "1600x900"),
        COMPATIBILITY("兼容", "vortek,zink", "wined3d", "STABILITY", "1024x768");

        public final String label;
        public final String graphicsDriver;
        public final String dxwrapper;
        public final String box64Preset;
        public final String screenSize;

        Preset(String label, String graphicsDriver, String dxwrapper, String box64Preset, String screenSize) {
            this.label = label;
            this.graphicsDriver = graphicsDriver;
            this.dxwrapper = dxwrapper;
            this.box64Preset = box64Preset;
            this.screenSize = screenSize;
        }
    }

    private final SharedPreferences preferences;

    public LauncherConfig(Context context) {
        this.preferences = PreferenceManager.getDefaultSharedPreferences(context);
    }

    public File getGameDir() {
        String path = preferences.getString(KEY_GAME_DIR, "");
        return path.isEmpty() ? null : new File(path);
    }

    public void setGameDir(File dir) {
        preferences.edit().putString(KEY_GAME_DIR, dir == null ? "" : dir.getPath()).apply();
    }

    public boolean hasGameDir() {
        File dir = getGameDir();
        return dir != null && dir.isDirectory();
    }

    /** 游戏主程序是否存在（按当前设置的启动程序判定）。 */
    public boolean hasGameExe() {
        File dir = getGameDir();
        return dir != null && new File(dir, resolveExeName()).isFile();
    }

    /**
     * 用户设置的启动程序名；未设置时返回默认值 {@link #WAR3_EXE}。
     */
    public String getLaunchExe() {
        String name = preferences.getString(KEY_LAUNCH_EXE, "");
        return name.isEmpty() ? WAR3_EXE : name;
    }

    public void setLaunchExe(String name) {
        preferences.edit().putString(KEY_LAUNCH_EXE, name == null ? "" : name).apply();
    }

    /**
     * 列出游戏根目录下可选的启动程序，供设置对话框使用。
     *
     * <p>只取根目录的 .exe（子目录里的工具不属于启动入口），并把已知主程序排在前面。
     *
     * @return 文件名列表；目录不存在时返回空列表
     */
    public java.util.ArrayList<String> listAvailableExes() {
        java.util.ArrayList<String> result = new java.util.ArrayList<>();
        File dir = getGameDir();
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return result;

        java.util.ArrayList<String> others = new java.util.ArrayList<>();
        for (File file : files) {
            if (!file.isFile()) continue;
            String name = file.getName();
            if (!name.toLowerCase(java.util.Locale.ENGLISH).endsWith(".exe")) continue;
            if (isKnownExe(name)) result.add(name);
            else others.add(name);
        }
        java.util.Collections.sort(result);
        java.util.Collections.sort(others);
        result.addAll(others);
        return result;
    }

    private static boolean isKnownExe(String name) {
        for (String known : FALLBACK_EXES) {
            if (known.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    public String getLastMap() {
        return preferences.getString(KEY_LAST_MAP, "");
    }

    public void setLastMap(String relativePath) {
        preferences.edit().putString(KEY_LAST_MAP, relativePath == null ? "" : relativePath).apply();
    }

    public int getControlsProfile() {
        return preferences.getInt(KEY_CONTROLS_PROFILE, DEFAULT_CONTROLS_PROFILE);
    }

    public void setControlsProfile(int id) {
        preferences.edit().putInt(KEY_CONTROLS_PROFILE, id).apply();
    }

    public Preset getPreset() {
        String name = preferences.getString(KEY_PRESET, Preset.PERFORMANCE.name());
        try {
            return Preset.valueOf(name);
        }
        catch (IllegalArgumentException e) {
            return Preset.PERFORMANCE;
        }
    }

    public void setPreset(Preset preset) {
        preferences.edit().putString(KEY_PRESET, preset.name()).apply();
    }

    /** 「解锁帧率」开关：同时关掉游戏窗口化 vsync 与 DXVK 的垂直同步。 */
    public boolean isFpsUnlockEnabled() {
        return preferences.getBoolean(KEY_FPS_UNLOCK, false);
    }

    public void setFpsUnlockEnabled(boolean enabled) {
        preferences.edit().putBoolean(KEY_FPS_UNLOCK, enabled).apply();
    }

    /**
     * 按开关状态给 exec_args 追加 {@link #FPS_UNLOCK_ARG}。
     *
     * <p>放在最后一并处理，避免每个调用点各自拼接漏掉。
     */
    public String applyFpsUnlock(String execArgs) {
        if (!isFpsUnlockEnabled()) return execArgs;
        return execArgs == null || execArgs.isEmpty() ? FPS_UNLOCK_ARG : execArgs+" "+FPS_UNLOCK_ARG;
    }

    /**
     * 找到（或准备创建）启动器的目标容器。
     *
     * @return 容器对象，未找到时返回 null
     */
    public static Container findTargetContainer(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            if (container.getName().equalsIgnoreCase(CONTAINER_NAME)) return container;
        }
        return null;
    }

    /**
     * 组装启动用的 overrides JSON。
     *
     * <p>键名与取值必须落在 {@code LaunchArgs} 的白名单与校验规则内，否则
     * Winlator 会拒绝整个启动。这里只生成确定合法的值。
     *
     * <p>注意 {@code dxwrapper} 只能取 {@code dxvk} 或 {@code wined3d}——
     * {@code LaunchArgs.normalize} 用 {@code DXWrappers.parseIdentifier} 做等值校验，
     * 传 cnc-ddraw 会被判为非法值。
     *
     * <p>「解锁帧率」打开且走 DXVK 时，会把容器已有的 {@code dxwrapperConfig} 合进
     * overrides（保留 DXVK 版本/显存等设置），只额外关掉垂直同步；走 Vortek 时同理
     * 处理 {@code graphicsDriverConfig}（呈现模式改 MAILBOX、帧率归零）。
     *
     * @param container 目标容器，可为 null（此时不注入驱动配置）
     */
    public JSONObject buildOverrides(Container container) throws JSONException {
        Preset preset = getPreset();
        JSONObject overrides = new JSONObject();
        overrides.put("screenSize", preset.screenSize);
        overrides.put("screenOrientation", "landscape");
        overrides.put("swapResolution", "false");
        overrides.put("graphicsDriver", preset.graphicsDriver);
        overrides.put("dxwrapper", preset.dxwrapper);
        overrides.put("box64Preset", preset.box64Preset);
        overrides.put("forceFullscreen", "1");
        // 保留 Winlator 原生虚拟按键：引用内置方案 id，0 表示显式禁用
        overrides.put("controlsProfile", String.valueOf(getControlsProfile()));

        if (container != null && isFpsUnlockEnabled()) {
            if (DXWrappers.DXVK.equals(preset.dxwrapper)) {
                String config = buildFpsUnlockedDXWrapperConfig(container.getDXWrapperConfig());
                if (!config.isEmpty()) overrides.put("dxwrapperConfig", config);
            }
            if (GraphicsDrivers.VORTEK.equals(GraphicsDrivers.parseIdentifiers(preset.graphicsDriver)[0])) {
                String config = buildFpsUnlockedGraphicsDriverConfig(container.getGraphicsDriverConfig());
                if (!config.isEmpty()) overrides.put("graphicsDriverConfig", config);
            }
        }
        return overrides;
    }

    /**
     * 在容器原有 dxwrapperConfig 上覆盖帧率相关键。
     *
     * <p>格式是「dxwrapper 配置|vkd3d 配置」，只动前半段，后半段原样带回，
     * 否则会丢掉 VKD3D 版本设置。
     */
    static String buildFpsUnlockedDXWrapperConfig(String containerConfig) {
        String raw = containerConfig == null ? "" : containerConfig;
        int separator = raw.indexOf("|");
        String main = separator != -1 ? raw.substring(0, separator) : raw;
        String vkd3d = separator != -1 ? raw.substring(separator+1) : "";

        KeyValueSet config = new KeyValueSet(main);
        // 0 表示不限帧；否则会写成 dxgi/d3d9.maxFrameRate 把帧率重新压回去
        config.put("framerate", "0");
        config.put(DXWRAPPER_KEY_UNLOCK_FPS, "1");

        return separator != -1 ? config.toString()+"|"+vkd3d : config.toString();
    }

    /**
     * 在容器原有 graphicsDriverConfig 上覆盖 Vortek 的帧率相关键。
     *
     * <p>Vortek 这条链路的 60 帧不是 DXVK 造成的，而是 {@code vk_context.c} 的规则：
     * 只要呈现模式是 FIFO（或"帧数限制"选了非 0），native 就会按 60（或所选值）
     * 用 {@code nanosleep} 节流。所以这里把呈现模式固定成 MAILBOX、帧率归零，
     * 并打上 {@link #VORTEK_KEY_UNLOCK_FPS} 让 {@code Options} 侧再兜一层。
     *
     * <p>格式是「Vulkan 驱动配置|OpenGL 驱动配置」，只动前半段，后半段原样带回，
     * 否则会丢掉 Zink / VirGL 的设置。
     */
    static String buildFpsUnlockedGraphicsDriverConfig(String containerConfig) {
        String raw = containerConfig == null ? "" : containerConfig;
        int separator = raw.indexOf("|");
        String main = separator != -1 ? raw.substring(0, separator) : raw;
        // 连分隔符一起保留，第二段（OpenGL 驱动配置）原样透传，哪怕是空段
        String opengl = separator != -1 ? raw.substring(separator) : "";

        KeyValueSet config = new KeyValueSet(main);
        // 0 表示不限帧：非 0 会被 vk_context.c 强制成 FIFO + 帧率节流
        config.put("framerate", "0");
        config.put("presentMode", String.valueOf(VORTEK_PRESENT_MODE_MAILBOX));
        config.put(VORTEK_KEY_UNLOCK_FPS, "1");

        return config.toString()+opengl;
    }

    /**
     * 生成启动游戏主程序的 exec_args。
     *
     * @param map 选中的地图，为 null 时直接进主菜单
     */
    public String buildExecArgs(MapScanner.GameMap map) {
        // 战役包与 Campaigns/ 下的文件不能走 -loadfile，强制退回主菜单
        if (map == null || !map.launchable) return "";
        return map.toExecArgs();
    }

    /**
     * 实际用来启动的 exe 名。
     *
     * <p>优先用用户设置；设置的文件在游戏目录里不存在时按 {@link #FALLBACK_EXES}
     * 回退，仍然找不到就返回用户设置的名字（由调用方报「找不到」）。
     *
     * <p>不再区分「带地图 / 不带地图」：{@code -loadfile} 只有真正的游戏主程序
     * {@code War3.exe} 认，loader 转发参数并不可靠，所以统一走同一个 exe。
     */
    public String resolveExeName() {
        File dir = getGameDir();
        String configured = getLaunchExe();
        if (dir == null) return configured;
        if (new File(dir, configured).isFile()) return configured;
        for (String candidate : FALLBACK_EXES) {
            if (new File(dir, candidate).isFile()) return candidate;
        }
        return configured;
    }
}
