package com.winlator.wc3;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 扫描游戏目录下的地图与战役文件。
 *
 * <p>只认 Warcraft III 的三种扩展名：
 * <ul>
 *   <li>{@code .w3x} — 冰封王座地图</li>
 *   <li>{@code .w3m} — 混乱之治地图</li>
 *   <li>{@code .w3n} — 战役包</li>
 * </ul>
 *
 * <p>扫描范围限定在游戏的 {@code Maps/} 目录内，这是刻意的：
 * {@code -loadfile} 要求地图位于 WC3 的 Maps 目录下且使用相对路径，
 * 启动参数必须包含 Maps 前缀（见 {@link GameMap#toLoadFileArg}）。
 *
 * <p>战役另有一处来源：游戏根目录的 {@code Campaigns/}（官方战役包默认放这里）。
 * 那里面的文件同样会被扫出来供浏览，但**不可直接进图**——见 {@link GameMap#launchable}。
 */
public class MapScanner {
    public static final String MAPS_DIR = "Maps";
    public static final String CAMPAIGNS_DIR = "Campaigns";

    /** Convert a Maps-relative index path to a quoted game-root-relative launch argument. */
    public static String mapExecArgs(String relativePath) {
        return "-loadfile \"" + MAPS_DIR + "\\" + relativePath + "\"";
    }

    private static final String[] EXTENSIONS = {".w3x", ".w3m", ".w3n"};

    /** 战役包扩展名。战役要走游戏内菜单选择，不能用 -loadfile 直接进。 */
    private static final String EXT_CAMPAIGN = ".w3n";

    /** 大类：战役 / 普通地图。 */
    public enum Category {
        /** 战役包（.w3n）。 */
        CAMPAIGN,
        /** 地图（.w3x / .w3m）。 */
        MAP
    }

    /** 文件来源目录。 */
    public enum Source {
        /** 游戏根下的 Maps/，可用 -loadfile 直接进图。 */
        MAPS,
        /** 游戏根下的 Campaigns/，仅供浏览。 */
        CAMPAIGNS
    }

    /** 一张地图或一个战役包。 */
    public static class GameMap {
        /** 文件的绝对路径（宿主侧）。 */
        public final File file;
        /** 相对所属来源目录的路径，使用 DOS 分隔符。 */
        public final String relativePath;
        /** 不含扩展名的显示名。 */
        public final String name;
        /** 小写扩展名，含点，如 ".w3x"。 */
        public final String extension;
        /** 所在子目录，位于来源根下时为空串。使用 DOS 分隔符。 */
        public final String folder;
        /** 大类：战役还是地图。 */
        public final Category category;
        /** 来源目录。 */
        public final Source source;
        /**
         * 能否用 {@code -loadfile} 直接进。
         *
         * <p>只有 {@code Maps/} 下的 {@code .w3x}/{@code .w3m} 才可以。
         * 战役包（{@code .w3n}）与 {@code Campaigns/} 下的文件都不行：
         * 前者要经游戏内战役菜单加载，后者不在 Maps 目录内会导致黑屏。
         */
        public final boolean launchable;

        GameMap(File file, String relativePath, String name, String extension,
                String folder, Source source) {
            this.file = file;
            this.relativePath = relativePath;
            this.name = name;
            this.extension = extension;
            this.folder = folder;
            this.source = source;
            this.category = EXT_CAMPAIGN.equals(extension) ? Category.CAMPAIGN : Category.MAP;
            this.launchable = source == Source.MAPS && !EXT_CAMPAIGN.equals(extension);
        }

        public long size() {
            return file.isFile() ? file.length() : 0;
        }

        /**
         * 生成 {@code -loadfile} 用的参数值。
         *
         * <p>文件索引仍相对 Maps；传给游戏时必须补齐 Maps 前缀，形成相对游戏
         * 根目录的路径。省略前缀会让方案子目录中的地图停在黑屏。
         */
        public String toLoadFileArg() {
            return MAPS_DIR + "\\" + relativePath;
        }

        /** 拼出完整的 exec_args。文件名含空格时必须加引号。 */
        public String toExecArgs() {
            return mapExecArgs(relativePath);
        }

        /** 展示用的子目录名，把 DOS 分隔符换成斜杠，根下返回空串。 */
        public String displayFolder() {
            return folder.isEmpty() ? "" : folder.replace('\\', '/');
        }
    }

    private static boolean isMapFile(String name) {
        String lower = name.toLowerCase(Locale.ENGLISH);
        for (String ext : EXTENSIONS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    private static String extensionOf(String name) {
        String lower = name.toLowerCase(Locale.ENGLISH);
        for (String ext : EXTENSIONS) {
            if (lower.endsWith(ext)) return ext;
        }
        return "";
    }

    /**
     * 扫描游戏目录下的地图与战役。
     *
     * <p>排序：战役在前，地图在后；同类内先按子目录再按名称。
     *
     * @param gameDir 游戏根目录，其下应存在 Warcraft III.exe 与 Maps/
     * @return 列表；目录不存在时返回空列表
     */
    public static ArrayList<GameMap> scan(File gameDir) {
        ArrayList<GameMap> result = new ArrayList<>();
        if (gameDir == null) return result;

        File mapsDir = new File(gameDir, MAPS_DIR);
        if (mapsDir.isDirectory()) collect(mapsDir, "", Source.MAPS, result);

        File campaignsDir = new File(gameDir, CAMPAIGNS_DIR);
        if (campaignsDir.isDirectory()) collect(campaignsDir, "", Source.CAMPAIGNS, result);

        Collections.sort(result, new Comparator<GameMap>() {
            @Override
            public int compare(GameMap a, GameMap b) {
                // 战役整体排在地图之前
                int byCategory = a.category.compareTo(b.category);
                if (byCategory != 0) return byCategory;

                int bySource = a.source.compareTo(b.source);
                if (bySource != 0) return bySource;

                int byFolder = a.folder.compareToIgnoreCase(b.folder);
                if (byFolder != 0) return byFolder;

                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return result;
    }

    /** 只取可直接进图的地图，用于「开始游戏」页的直达列表。 */
    public static ArrayList<GameMap> scanLaunchable(File gameDir) {
        ArrayList<GameMap> result = new ArrayList<>();
        for (GameMap map : scan(gameDir)) {
            if (map.launchable) result.add(map);
        }
        return result;
    }

    /** 按大类拆分。 */
    public static ArrayList<GameMap> filterByCategory(ArrayList<GameMap> maps, Category category) {
        ArrayList<GameMap> result = new ArrayList<>();
        for (GameMap map : maps) {
            if (map.category == category) result.add(map);
        }
        return result;
    }

    /**
     * 按子目录分组，保持传入列表已有的顺序。
     *
     * @return 键为子目录（DOS 分隔符，根下为空串），值为该目录下的地图
     */
    public static Map<String, ArrayList<GameMap>> groupByFolder(ArrayList<GameMap> maps) {
        Map<String, ArrayList<GameMap>> groups = new LinkedHashMap<>();
        for (GameMap map : maps) {
            ArrayList<GameMap> group = groups.get(map.folder);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(map.folder, group);
            }
            group.add(map);
        }
        return groups;
    }

    /** 列表总占用字节数。 */
    public static long totalSize(ArrayList<GameMap> maps) {
        long total = 0;
        for (GameMap map : maps) total += map.size();
        return total;
    }

    private static void collect(File dir, String relativePrefix, Source source, ArrayList<GameMap> out) {
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File file : files) {
            if (Thread.currentThread().isInterrupted()) return;
            if (file.isDirectory()) {
                // Generated setup copies live in a reserved folder and must never appear as maps.
                if (source == Source.MAPS && file.getName().equals(MapSetupPatcher.PATCH_DIR)) continue;
                String nextPrefix = relativePrefix.isEmpty()
                    ? file.getName()
                    : relativePrefix+"\\"+file.getName();
                collect(file, nextPrefix, source, out);
            }
            else if (file.isFile() && isMapFile(file.getName())) {
                String ext = extensionOf(file.getName());
                String baseName = file.getName().substring(0, file.getName().length()-ext.length());
                String relativePath = relativePrefix.isEmpty()
                    ? file.getName()
                    : relativePrefix+"\\"+file.getName();
                out.add(new GameMap(file, relativePath, baseName, ext, relativePrefix, source));
            }
        }
    }
}
