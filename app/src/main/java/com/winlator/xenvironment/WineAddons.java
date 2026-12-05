package com.winlator.xenvironment;

import android.content.Context;
import android.content.res.AssetManager;

import com.winlator.core.FileUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * 把 Wine Gecko / Wine Mono 的 MSI 从 APK assets 释放到 rootfs。
 *
 * <p>背景：容器开始菜单里的「Wine Gecko (网页服务)」与「Wine Mono (.NET框架)」两项
 * （定义见 {@code assets/wine_startmenu_cn.json}）实际执行
 * {@code control.exe appwiz.cpl install_gecko / install_mono}。Wine 找不到本地 MSI 时
 * 会联网下载（{@code http://source.winehq.org/winegecko.php}），离线环境下必然失败。
 *
 * <p>Wine 查找 MSI 的位置是 {@code <datadir>/wine/<subdir>/}，对应本项目 rootfs 中的
 * {@code opt/wine/share/wine/gecko/} 与 {@code opt/wine/share/wine/mono/}。文件放好后，
 * Wine 会命中本地文件并直接安装，不再联网。
 *
 * <p>版本必须与 Wine 源码硬编码值一致，否则 Wine 的 SHA256 校验会拒绝安装。
 * 取值来自 Wine 10.10 的 {@code dlls/appwiz.cpl/addons.c}：
 * <pre>
 *   #define GECKO_VERSION "2.47.4"
 *   #define MONO_VERSION  "10.1.0"
 * </pre>
 * 升级 Wine 大版本时必须同步核对这两处。
 */
public abstract class WineAddons {
    /** assets 内的存放目录。 */
    public static final String ASSETS_DIR = "wine_addons";

    /** Wine 版本变化时递增，用于触发已存在的 rootfs 重新释放。 */
    private static final int ADDONS_VERSION = 1;

    /** 标记文件：记录已释放的 addon 版本，避免重复拷贝 135MB。 */
    private static final String VERSION_FILE = ".wine_addons_version";

    /**
     * 一个待释放的 addon。
     *
     * @param subdir  Wine 期望的子目录名（gecko / mono），来自 addons_info 的 subdir_name
     * @param msiName MSI 文件名，Wine 按此文件名精确匹配
     */
    public static class Addon {
        public final String subdir;
        public final String msiName;

        Addon(String subdir, String msiName) {
            this.subdir = subdir;
            this.msiName = msiName;
        }
    }

    /**
     * 与 Wine 10.10 硬编码版本对应的两个 addon。
     * 文件名格式：wine-gecko-{version}-{arch}.msi / wine-mono-{version}-{arch}.msi
     */
    public static final Addon[] ADDONS = {
        new Addon("gecko", "wine-gecko-2.47.4-x86.msi"),
        new Addon("mono", "wine-mono-10.1.0-x86.msi")
    };

    /** 释放回调，用于向 UI 汇报进度。 */
    public interface ProgressListener {
        void onProgress(String addonName, long done, long total);
    }

    private static File getAddonsRootDir(File rootDir) {
        return new File(rootDir, "/opt/wine/share/wine");
    }

    private static File getVersionFile(File rootDir) {
        return new File(rootDir, "/opt/wine/share/wine/"+VERSION_FILE);
    }

    /**
     * 判断是否需要释放。rootfs 不存在、addon 缺失或版本号不匹配时都需要。
     */
    public static boolean needsInstall(Context context) {
        File rootDir = RootFS.find(context).getRootDir();
        if (!rootDir.isDirectory()) return false;

        File versionFile = getVersionFile(rootDir);
        if (!versionFile.isFile()) return true;

        try {
            String value = FileUtils.readLines(versionFile).get(0).trim();
            if (Integer.parseInt(value) != ADDONS_VERSION) return true;
        }
        catch (Exception e) {
            return true;
        }

        // 版本号对得上也要确认文件确实都在，rootfs 可能被部分清理过
        for (Addon addon : ADDONS) {
            File msiFile = new File(getAddonsRootDir(rootDir), addon.subdir+"/"+addon.msiName);
            if (!msiFile.isFile() || msiFile.length() == 0) return true;
        }
        return false;
    }

    /**
     * 释放全部 addon 到 rootfs。应在后台线程调用（涉及 135MB 写盘）。
     *
     * @return 全部成功返回 true
     */
    public static boolean install(Context context, ProgressListener listener) {
        File rootDir = RootFS.find(context).getRootDir();
        File addonsRootDir = getAddonsRootDir(rootDir);
        if (!addonsRootDir.isDirectory() && !addonsRootDir.mkdirs()) return false;

        boolean success = true;
        for (Addon addon : ADDONS) {
            File destDir = new File(addonsRootDir, addon.subdir);
            if (!destDir.isDirectory() && !destDir.mkdirs()) {
                success = false;
                continue;
            }

            File destFile = new File(destDir, addon.msiName);
            String assetPath = ASSETS_DIR+"/"+addon.msiName;
            if (!copyAsset(context, assetPath, destFile, addon.msiName, listener)) {
                success = false;
                // 拷贝中断会留下半截文件，Wine 校验 SHA 会失败，必须清掉
                FileUtils.delete(destFile);
            }
        }

        if (success) {
            File versionFile = getVersionFile(rootDir);
            versionFile.getParentFile().mkdirs();
            FileUtils.writeString(versionFile, String.valueOf(ADDONS_VERSION));
        }
        return success;
    }

    /**
     * 流式拷贝单个 asset。不用 {@link FileUtils#copy(Context, String, File)} 是因为
     * 它吞掉 IOException 且不汇报进度，135MB 的大文件需要能感知失败。
     */
    private static boolean copyAsset(Context context, String assetPath, File destFile, String label, ProgressListener listener) {
        AssetManager assetManager = context.getAssets();
        long total;
        try (InputStream in = assetManager.open(assetPath)) {
            total = in.available();
        }
        catch (IOException e) {
            return false;
        }

        try (InputStream in = assetManager.open(assetPath);
             OutputStream out = new FileOutputStream(destFile)) {
            byte[] buffer = new byte[8192];
            long done = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                done += read;
                if (listener != null) listener.onProgress(label, done, total);
            }
            out.flush();
            return destFile.length() > 0;
        }
        catch (IOException e) {
            return false;
        }
    }

    /**
     * 已释放的 addon 版本号，未释放过返回 0。
     */
    public static int getInstalledVersion(Context context) {
        File versionFile = getVersionFile(RootFS.find(context).getRootDir());
        if (!versionFile.isFile()) return 0;
        try {
            return Integer.parseInt(FileUtils.readLines(versionFile).get(0).trim());
        }
        catch (Exception e) {
            return 0;
        }
    }

    /**
     * 供日志与自检使用的摘要信息。
     */
    public static String getStatus(Context context) {
        File rootDir = RootFS.find(context).getRootDir();
        StringBuilder sb = new StringBuilder();
        sb.append("addons v").append(getInstalledVersion(context));
        for (Addon addon : ADDONS) {
            File msiFile = new File(getAddonsRootDir(rootDir), addon.subdir+"/"+addon.msiName);
            sb.append(String.format(Locale.ENGLISH, " | %s %s",
                addon.subdir,
                msiFile.isFile() ? String.valueOf(msiFile.length()) : "missing"));
        }
        return sb.toString();
    }
}
