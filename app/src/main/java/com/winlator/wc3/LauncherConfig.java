package com.winlator.wc3;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;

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
     */
    public JSONObject buildOverrides() throws JSONException {
        Preset preset = getPreset();
        JSONObject overrides = new JSONObject();
        overrides.put("screenSize", preset.screenSize);
        overrides.put("screenOrientation", "landscape");
        overrides.put("graphicsDriver", preset.graphicsDriver);
        overrides.put("dxwrapper", preset.dxwrapper);
        overrides.put("box64Preset", preset.box64Preset);
        overrides.put("forceFullscreen", "1");
        // 保留 Winlator 原生虚拟按键：引用内置方案 id，0 表示显式禁用
        overrides.put("controlsProfile", String.valueOf(getControlsProfile()));
        return overrides;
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
