package com.winlator.wc3;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 把游戏 ZIP 压缩包解压到应用内部存储。
 *
 * <p>只支持 ZIP：Android 自带 {@code java.util.zip}，无需引入第三方依赖。
 * 项目原有的 {@code TarCompressorUtils} 只认 XZ/ZSTD 的 tar 包，不适用于玩家
 * 常见的游戏压缩包。
 *
 * <p>三个必须处理的现实问题：
 * <ul>
 *   <li><b>ZIP 路径穿越</b>：恶意条目名可能含 {@code ../}，写出目标目录之外。
 *       {@link #resolveSafely} 逐条校验解析后的规范路径必须落在目标目录内。</li>
 *   <li><b>多余的顶层目录</b>：玩家打包时常多套一层（如 {@code 游戏包/Warcraft III.exe}），
 *       直接解压会让游戏根多一层而找不到 exe。{@link #findGameRoot} 会向下探测。</li>
 *   <li><b>中文文件名</b>：Windows 压缩的中文名常按 GBK 存且不置 UTF-8 标志位，
 *       按 UTF-8 读会得到乱码目录名。{@link #openWithCharset} 会探测并回退 GBK。</li>
 * </ul>
 */
public class ZipImporter {
    /** 流式落盘的缓冲大小。ZIP 条目通常已压缩，小缓冲即可，避免大文件 OOM。 */
    private static final int BUFFER_SIZE = 64 * 1024;

    /** 向下探测游戏根的最大深度，防止在深层目录里白找。 */
    private static final int MAX_ROOT_DEPTH = 4;

    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Charset GBK = Charset.forName("GBK");

    /** 解压进度回调。 */
    public interface ProgressListener {
        /**
         * @param current 已完成的条目数
         * @param total   条目总数
         * @param name    当前条目名
         */
        void onProgress(int current, int total, String name);
    }

    private ZipImporter() {}

    /** 是否是支持的压缩包扩展名。 */
    public static boolean isSupportedArchive(String name) {
        if (name == null) return false;
        return name.toLowerCase(Locale.ENGLISH).endsWith(".zip");
    }

    /**
     * 打开 ZIP，自动选择正确的文件名编码。
     *
     * <p>先用 UTF-8 打开；若条目名里出现 U+FFFD（替换字符，说明原始字节不是合法
     * UTF-8，典型是 Windows 用 GBK 存的中文名），就改用 GBK 重开。
     *
     * <p>之所以不直接读 ZipEntry 的原始字节：{@code ZipEntry.name} 在 Android 上
     * 已是解码后的 String，拿不到原始字节，只能靠 {@code ZipFile(File, Charset)}
     * （API 24+）指定解码方式。
     *
     * @return 已按正确编码打开的 ZipFile，调用方负责 close
     */
    private static ZipFile openWithCharset(File archive) throws IOException {
        ZipFile zipFile = new ZipFile(archive, UTF_8);
        try {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.indexOf('\uFFFD') >= 0) {
                    zipFile.close();
                    return new ZipFile(archive, GBK);
                }
            }
        }
        catch (IOException | RuntimeException e) {
            zipFile.close();
            throw e;
        }
        return zipFile;
    }

    /**
     * 解压 ZIP 到目标目录。
     *
     * @param archive  ZIP 文件
     * @param destDir  解压目标目录，不存在会自动创建
     * @param listener 进度回调，可为 null
     * @return 解压出的条目数；失败抛 IOException
     */
    public static int extract(File archive, File destDir, ProgressListener listener) throws IOException {
        if (!destDir.isDirectory() && !destDir.mkdirs()) {
            throw new IOException("无法创建目录: " + destDir);
        }
        String canonicalDest = destDir.getCanonicalPath();

        // 先数一遍条目总数，进度条才有分母
        int total = 0;
        try (ZipFile zipFile = openWithCharset(archive)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                entries.nextElement();
                total++;
            }
        }

        int done = 0;
        try (ZipFile zipFile = openWithCharset(archive)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                File target = resolveSafely(destDir, canonicalDest, name);

                if (entry.isDirectory()) {
                    if (!target.isDirectory() && !target.mkdirs()) {
                        throw new IOException("无法创建目录: " + target);
                    }
                }
                else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("无法创建目录: " + parent);
                    }
                    try (InputStream in = zipFile.getInputStream(entry);
                         OutputStream out = new FileOutputStream(target)) {
                        byte[] buffer = new byte[BUFFER_SIZE];
                        int n;
                        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    }
                }

                done++;
                if (listener != null) listener.onProgress(done, total, name);
            }
        }
        return done;
    }

    /**
     * 把条目名解析为目标文件，并拒绝路径穿越。
     *
     * <p>条目名可能是 {@code ../evil}、{@code a/../../evil} 或绝对路径，
     * 逐条校验解析后的规范路径必须仍落在目标目录内。
     */
    private static File resolveSafely(File destDir, String canonicalDest, String entryName)
            throws IOException {
        File target = new File(destDir, entryName);
        String canonicalTarget = target.getCanonicalPath();
        if (!canonicalTarget.equals(canonicalDest)
                && !canonicalTarget.startsWith(canonicalDest + File.separator)) {
            throw new IOException("压缩包含非法路径: " + entryName);
        }
        return target;
    }

    /**
     * 在解压目录里找到游戏根目录。
     *
     * <p>玩家打包时多套一层目录很常见，这里向下探测到第一个含可执行文件的目录。
     *
     * <p>只沿"唯一子目录"下钻：并列多个目录时无法判断该进哪个，
     * 继续猜可能把 Maps、Movies 之类误当游戏根。
     *
     * @return 游戏根目录；找不到可执行文件时返回解压根目录本身
     */
    public static File findGameRoot(File extractRoot) {
        if (extractRoot == null || !extractRoot.isDirectory()) return extractRoot;
        if (hasExe(extractRoot)) return extractRoot;

        File current = extractRoot;
        for (int depth = 0; depth < MAX_ROOT_DEPTH; depth++) {
            File[] children = current.listFiles();
            if (children == null) break;

            File onlyDir = null;
            int dirCount = 0;
            for (File child : children) {
                if (child.isDirectory()) {
                    dirCount++;
                    onlyDir = child;
                }
            }
            if (dirCount != 1) break;

            if (hasExe(onlyDir)) return onlyDir;
            current = onlyDir;
        }
        return extractRoot;
    }

    /** 目录的直接子文件里是否有 WC3 可执行文件（大小写不敏感）。 */
    private static boolean containsExe(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return false;
        for (File file : files) {
            if (!file.isFile()) continue;
            if (isGameExeName(file.getName())) return true;
        }
        return false;
    }

    /** 是否是已知的 WC3 启动程序名（大小写不敏感）。 */
    private static boolean isGameExeName(String name) {
        String lower = name.toLowerCase(Locale.ENGLISH);
        return lower.equals(LauncherConfig.WAR3_EXE.toLowerCase(Locale.ENGLISH))
            || lower.equals(LauncherConfig.GAME_EXE.toLowerCase(Locale.ENGLISH))
            || lower.equals(LauncherConfig.TFT_EXE.toLowerCase(Locale.ENGLISH));
    }

    /** 目录是否含 Maps 子目录。 */
    public static boolean hasMapsDir(File gameRoot) {
        return gameRoot != null && new File(gameRoot, MapScanner.MAPS_DIR).isDirectory();
    }

    /** 目录是否含可执行文件。 */
    public static boolean hasExe(File gameRoot) {
        return gameRoot != null && containsExe(gameRoot);
    }

    /**
     * 预读压缩包，判断它像不像一份游戏包。
     *
     * <p>解压前先看一眼条目名（不解数据），避免用户选了 3GB 的无关压缩包白等一场。
     *
     * @return 是否在其中发现 WC3 可执行文件
     */
    public static boolean looksLikeGameArchive(File archive) {
        try (ZipFile zipFile = openWithCharset(archive)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                // 去掉目录前缀只比文件名，条目可能是 "WarcraftIII/War3.exe"
                String name = entry.getName().toLowerCase(Locale.ENGLISH);
                int slash = name.lastIndexOf('/');
                String fileName = slash >= 0 ? name.substring(slash + 1) : name;
                if (isGameExeName(fileName)) return true;
            }
        }
        catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }
}
