package com.winlator.wc3;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.winlator.ImageFilePickerActivity;
import com.winlator.R;

import java.io.File;

/**
 * 导入游戏压缩包的对话框。
 *
 * <p>流程：选本地 ZIP → 预检是否像游戏包 → 解压到应用内部存储 → 定位游戏根。
 * 解压在后台线程进行，界面只更新进度。
 *
 * <p>解压到应用内部存储（{@code getFilesDir()/wc3}）而非外部存储：不依赖存储权限、
 * 不会被清理软件删掉。代价是占用应用空间且卸载即丢。
 */
public class Wc3ImportDialog extends Dialog {
    /** 导入完成回调，参数为定位到的游戏根目录。 */
    public interface OnImported {
        void onImported(File gameRoot);
    }

    private final OnImported onImported;
    private final File extractRoot;
    /** 宿主 Activity：Dialog 自己拿不到 ActivityResultLauncher，文件选择要靠它转发。 */
    private final Wc3LauncherActivity host;

    private TextView fileNameText;
    private TextView hintText;
    private TextView progressText;
    private ProgressBar progressBar;
    private View confirmButton;
    private View pickButton;

    private File selectedArchive;
    private boolean importing;

    public Wc3ImportDialog(@NonNull Wc3LauncherActivity host, OnImported onImported) {
        super(host, R.style.ContentDialog);
        this.host = host;
        this.onImported = onImported;
        this.extractRoot = new File(host.getFilesDir(), "wc3");

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(host).inflate(R.layout.wc3_import_dialog, null);
        setContentView(view);

        // 必须显式给窗口宽度：不设时 Dialog 会按内容收缩，横屏下会被压成竖窄条、
        // 文字逐字换行。取屏幕短边的 78%，并限制在 320~560dp 之间。
        Window window = getWindow();
        if (window != null) {
            DisplayMetrics metrics = host.getResources().getDisplayMetrics();
            int shortSide = Math.min(metrics.widthPixels, metrics.heightPixels);
            int width = (int) (shortSide * 0.78f);
            int minPx = (int) (320 * metrics.density);
            int maxPx = (int) (560 * metrics.density);
            width = Math.max(minPx, Math.min(maxPx, width));
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }

        fileNameText = view.findViewById(R.id.FileNameText);
        hintText = view.findViewById(R.id.HintText);
        progressText = view.findViewById(R.id.ProgressText);
        progressBar = view.findViewById(R.id.ProgressBar);
        confirmButton = view.findViewById(R.id.BTConfirm);
        pickButton = view.findViewById(R.id.BTPick);

        view.findViewById(R.id.BTCancel).setOnClickListener((v) -> dismiss());
        pickButton.setOnClickListener((v) -> pickArchive());
        confirmButton.setOnClickListener((v) -> startImport());

        // 导入中不让点返回，否则后台线程还在写文件
        setCancelable(true);
        setCanceledOnTouchOutside(true);
        updateIdleState();
    }

    private void updateIdleState() {
        progressBar.setVisibility(View.GONE);
        progressText.setVisibility(View.GONE);
        pickButton.setEnabled(true);

        if (selectedArchive == null) {
            fileNameText.setText(R.string.wc3_import_no_file);
            // 描述已在标题下方常驻，这里只提示下一步，避免同一句话出现两次
            hintText.setText(R.string.wc3_import_pick_hint);
            hintText.setTextColor(0xFF9AA6BA);
            confirmButton.setEnabled(false);
            return;
        }

        fileNameText.setText(selectedArchive.getName());

        if (!ZipImporter.isSupportedArchive(selectedArchive.getName())) {
            hintText.setText(R.string.wc3_import_hint_bad_format);
            hintText.setTextColor(0xFFE0625C);
            confirmButton.setEnabled(false);
            return;
        }

        if (!ZipImporter.looksLikeGameArchive(selectedArchive)) {
            // 预检只警告不阻止：包内可能用了改名或非常规布局
            hintText.setText(R.string.wc3_import_hint_no_exe_in_zip);
            hintText.setTextColor(0xFFE0A030);
            confirmButton.setEnabled(true);
            return;
        }

        hintText.setText(R.string.wc3_import_hint_ok);
        hintText.setTextColor(0xFF3FBF7F);
        confirmButton.setEnabled(true);
    }

    /** 打开项目自带的文件选择器，只列 zip。 */
    private void pickArchive() {
        if (importing) return;

        // 必须用构造时传入的 host，不能用 getContext()：Dialog 的 getContext() 返回
        // ContextThemeWrapper（主题包装过），instanceof Wc3LauncherActivity 会是 false，
        // 点击被静默吞掉、选择器不打开。
        Intent intent = new Intent(host, ImageFilePickerActivity.class);
        intent.putExtra(ImageFilePickerActivity.EXTRA_MODE, ImageFilePickerActivity.MODE_FILE);
        intent.putExtra(ImageFilePickerActivity.EXTRA_ALLOW_MULTIPLE, false);
        intent.putExtra(ImageFilePickerActivity.EXTRA_FILE_FILTER, "zip");

        host.launchFilePicker(intent, (paths) -> {
            if (paths != null && !paths.isEmpty()) {
                selectedArchive = new File(paths.get(0));
                updateIdleState();
            }
        });
    }

    /** 用户已确认，开始解压。 */
    private void startImport() {
        if (importing || selectedArchive == null) return;
        if (!ZipImporter.isSupportedArchive(selectedArchive.getName())) return;

        importing = true;
        confirmButton.setEnabled(false);
        pickButton.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        progressText.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText(R.string.wc3_import_preparing);
        hintText.setText(R.string.wc3_import_extracting);
        hintText.setTextColor(0xFF9AA6BA);

        // 进度回调在后台线程，切回主线程更新界面
        final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

        new Thread(() -> {
            String error = null;
            File gameRoot = null;
            try {
                // 每次导入都清空旧内容，避免新旧文件混在一起
                if (extractRoot.exists() && !com.winlator.core.FileUtils.clear(extractRoot)) {
                    throw new java.io.IOException("无法清空旧的游戏目录");
                }

                ZipImporter.extract(selectedArchive, extractRoot, (current, total, name) -> {
                    final int percent = total > 0 ? (int) (current * 100L / total) : 0;
                    mainHandler.post(() -> {
                        progressBar.setProgress(percent);
                        progressText.setText(percent + "%  " + current + "/" + total);
                    });
                });

                gameRoot = ZipImporter.findGameRoot(extractRoot);
            }
            catch (Exception e) {
                error = e.getMessage();
            }

            final String finalError = error;
            final File finalRoot = gameRoot;
            mainHandler.post(() -> {
                importing = false;
                if (finalError != null || finalRoot == null) {
                    progressBar.setVisibility(View.GONE);
                    progressText.setVisibility(View.GONE);
                    pickButton.setEnabled(true);
                    confirmButton.setEnabled(true);
                    hintText.setText(getContext().getString(
                        R.string.wc3_import_failed, finalError == null ? "未知错误" : finalError));
                    hintText.setTextColor(0xFFE0625C);
                    return;
                }
                if (onImported != null) onImported.onImported(finalRoot);
                dismiss();
            });
        }, "wc3-import").start();
    }
}
