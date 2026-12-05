package com.winlator.xenvironment;

import android.content.Context;

import androidx.appcompat.app.AppCompatActivity;

import com.winlator.R;
import com.winlator.SettingsFragment;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.core.DownloadProgressDialog;
import com.winlator.core.FileUtils;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.TarCompressorUtils;
import com.winlator.core.WineInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public abstract class RootFSInstaller {
    public static final byte LATEST_VERSION = 23; // TODO increment it on rootfs update
    public static final byte UPDATE_WINEPREFIX_VERSION = 16; // set it if main wine version change
    public static final String FILENAME = "rootfs.tzst";

    private static void resetContainerRFSVersions(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            String rfsVersion = container.getExtra("rfsVersion");
            String wineVersion = container.getWineVersion();
            if (!rfsVersion.isEmpty() && WineInfo.isMainWineVersion(wineVersion) && Short.parseShort(rfsVersion) <= UPDATE_WINEPREFIX_VERSION) {
                container.putExtra("wineprefixNeedsUpdate", "t");
            }

            container.putExtra("rfsVersion", null);
            container.saveData();
        }
    }

    /**
     * 释放 rootfs 系统文件。
     *
     * <p>参数是 {@code AppCompatActivity} 而非 {@code MainActivity}：桌面入口
     * {@code Wc3LauncherActivity} 也需要释放环境（重装后 rootfs 随数据目录一起消失），
     * 早先写死 MainActivity 导致只有「进入 Winlator 原界面」才会释放，是启动器
     * 一直显示「环境就绪」却无法启动游戏的原因。
     * 内部依赖的 DownloadProgressDialog / TarCompressorUtils / WineAddons
     * 都只要求 Activity 或 Context。
     *
     * @param onFinished 完成后在主线程回调，参数为是否成功。传 null 表示不关心结果。
     */
    public static void install(final AppCompatActivity activity, final Callback<Boolean> onFinished) {
        AppUtils.keepScreenOn(activity);
        RootFS rootFS = RootFS.find(activity);
        final File rootDir = rootFS.getRootDir();

        SettingsFragment.resetPreferenceVersions(activity);

        final DownloadProgressDialog dialog = new DownloadProgressDialog(activity);
        dialog.show(R.string.installing_system_files);
        Executors.newSingleThreadExecutor().execute(() -> {
            clearRootDir(rootDir);
            final long contentLength = TarCompressorUtils.getContentLength(TarCompressorUtils.Type.ZSTD, activity, FILENAME, rootDir);
            AtomicLong totalSizeRef = new AtomicLong();

            boolean success = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, activity, FILENAME, rootDir, (file, size) -> {
                if (size > 0) {
                    long totalSize = totalSizeRef.addAndGet(size);
                    final int progress = (int)(((float)totalSize / contentLength) * 100);
                    activity.runOnUiThread(() -> dialog.setProgress(progress));
                }
                return file;
            });

            if (success) {
                rootFS.createRFSVersionFile(LATEST_VERSION);
                // rootfs 解压完成后立刻释放 Wine Gecko / Mono 的 MSI。
                // 必须放在这里：clearOptDir() 会清空 opt/（仅保留 installed-wine），
                // 早于它释放会被删掉。失败不回滚 rootfs——Gecko/Mono 缺失只影响
                // 网页服务与 .NET 程序，不该让整个系统文件安装失败。
                if (!WineAddons.install(activity, (addonName, done, total) -> {
                    if (total > 0) {
                        final int progress = (int)(((float)done / total) * 100);
                        activity.runOnUiThread(() -> dialog.setProgress(progress));
                    }
                })) {
                    AppUtils.showToast(activity, R.string.unable_to_install_wine_addons);
                }
                resetContainerRFSVersions(activity);
            }
            else AppUtils.showToast(activity, R.string.unable_to_install_system_files);

            dialog.closeOnUiThread();
            if (onFinished != null) {
                final boolean result = success;
                activity.runOnUiThread(() -> onFinished.call(result));
            }
        });
    }

    /** 不关心结果的便捷重载，行为与原版一致。 */
    public static void install(final AppCompatActivity activity) {
        install(activity, null);
    }

    /**
     * 释放 rootfs 或补装 addon，按当前状态二选一。
     *
     * @param onFinished 完成后在主线程回调，参数为环境是否可用。传 null 表示不关心结果。
     */
    public static void installIfNeeded(final AppCompatActivity activity, final Callback<Boolean> onFinished) {
        RootFS rootFS = RootFS.find(activity);
        if (!rootFS.isValid() || rootFS.getVersion() < LATEST_VERSION) {
            install(activity, onFinished);
        }
        else {
            // rootfs 已就绪，只可能缺 addon：不需要进度回调之外的额外处理。
            installWineAddonsIfNeeded(activity);
            if (onFinished != null) activity.runOnUiThread(() -> onFinished.call(true));
        }
    }

    public static void installIfNeeded(final AppCompatActivity activity) {
        installIfNeeded(activity, null);
    }

    /**
     * 为已安装过 rootfs 的用户补装 Wine Gecko / Mono。
     *
     * <p>rootfs 版本没变时 {@link #install} 不会执行，但 addon 是新增内容，
     * 老用户必须单独补装一次，否则开始菜单里那两项仍会联网下载。
     */
    public static void installWineAddonsIfNeeded(final AppCompatActivity activity) {
        if (!WineAddons.needsInstall(activity)) return;

        final DownloadProgressDialog dialog = new DownloadProgressDialog(activity);
        dialog.show(R.string.installing_wine_addons);
        Executors.newSingleThreadExecutor().execute(() -> {
            boolean success = WineAddons.install(activity, (addonName, done, total) -> {
                if (total > 0) {
                    final int progress = (int)(((float)done / total) * 100);
                    activity.runOnUiThread(() -> dialog.setProgress(progress));
                }
            });
            if (!success) AppUtils.showToast(activity, R.string.unable_to_install_wine_addons);
            dialog.closeOnUiThread();
        });
    }

    private static void clearOptDir(File optDir) {
        File[] files = optDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().equals("installed-wine")) continue;
                FileUtils.delete(file);
            }
        }
    }

    private static void clearRootDir(File rootDir) {
        if (rootDir.isDirectory()) {
            File[] files = rootDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory()) {
                        String name = file.getName();
                        if (name.equals("home") || name.equals("opt")) {
                            if (name.equals("opt")) clearOptDir(file);
                            continue;
                        }
                    }
                    FileUtils.delete(file);
                }
            }
        }
        else rootDir.mkdirs();
    }

    public static void generateCompactContainerPattern(final AppCompatActivity activity) {
        AppUtils.keepScreenOn(activity);
        PreloaderDialog preloaderDialog = new PreloaderDialog(activity);
        preloaderDialog.show(R.string.loading);
        Executors.newSingleThreadExecutor().execute(() -> {
            File[] srcFiles, dstFiles;
            File rootDir = RootFS.find(activity).getRootDir();
            File wineSystem32Dir = new File(rootDir, "/opt/wine/lib/wine/x86_64-windows");
            File wineSysWoW64Dir = new File(rootDir, "/opt/wine/lib/wine/i386-windows");

            File containerPatternDir = new File(activity.getCacheDir(), "container_pattern");
            FileUtils.delete(containerPatternDir);
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, activity, "container_pattern.tzst", containerPatternDir);

            File containerSystem32Dir = new File(containerPatternDir, ".wine/drive_c/windows/system32");
            File containerSysWoW64Dir = new File(containerPatternDir, ".wine/drive_c/windows/syswow64");

            dstFiles = containerSystem32Dir.listFiles();
            srcFiles = wineSystem32Dir.listFiles();

            ArrayList<String> system32Files = new ArrayList<>();
            ArrayList<String> syswow64Files = new ArrayList<>();

            for (File dstFile : dstFiles) {
                for (File srcFile : srcFiles) {
                    if (dstFile.getName().equals(srcFile.getName())) {
                        if (FileUtils.contentEquals(srcFile, dstFile)) system32Files.add(srcFile.getName());
                        break;
                    }
                }
            }

            dstFiles = containerSysWoW64Dir.listFiles();
            srcFiles = wineSysWoW64Dir.listFiles();

            for (File dstFile : dstFiles) {
                for (File srcFile : srcFiles) {
                    if (dstFile.getName().equals(srcFile.getName())) {
                        if (FileUtils.contentEquals(srcFile, dstFile)) syswow64Files.add(srcFile.getName());
                        break;
                    }
                }
            }

            try {
                JSONObject data = new JSONObject();

                JSONArray system32JSONArray = new JSONArray();
                for (String name : system32Files) {
                    FileUtils.delete(new File(containerSystem32Dir, name));
                    system32JSONArray.put(name);
                }
                data.put("system32", system32JSONArray);

                JSONArray syswow64JSONArray = new JSONArray();
                for (String name : syswow64Files) {
                    FileUtils.delete(new File(containerSysWoW64Dir, name));
                    syswow64JSONArray.put(name);
                }
                data.put("syswow64", syswow64JSONArray);

                FileUtils.writeString(new File(activity.getCacheDir(), "common_dlls.json"), data.toString());

                File outputFile = new File(activity.getCacheDir(), "container_pattern.tzst");
                FileUtils.delete(outputFile);
                TarCompressorUtils.compress(TarCompressorUtils.Type.ZSTD, new File(containerPatternDir, ".wine"), outputFile, 22);

                FileUtils.delete(containerPatternDir);
                preloaderDialog.closeOnUiThread();
            }
            catch (JSONException e) {}
        });
    }
}
