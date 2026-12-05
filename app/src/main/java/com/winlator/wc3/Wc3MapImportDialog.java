package com.winlator.wc3;

import android.app.Dialog;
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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;

/**
 * 导入地图文件的对话框。
 *
 * <p>只处理 Warcraft III 的三种地图格式，直接复制文件，不做解压：
 * <ul>
 *   <li>{@code .w3x} / {@code .w3m} — 地图，复制到游戏的 {@code Maps/}</li>
 *   <li>{@code .w3n} — 战役包，复制到游戏的 {@code Campaigns/}</li>
 * </ul>
 *
 * <p>这三种格式本身都是 MPQ 归档，不是压缩包，所以只需按扩展名分流到对应目录。
 * 战役必须放 {@code Campaigns/}：它不能靠 {@code -loadfile} 直接进图，
 * 只能由游戏内菜单读取。
 *
 * <p>同名文件直接覆盖——导入地图的常见场景是更新旧版本。
 */
public class Wc3MapImportDialog extends Dialog {
    /** 导入完成回调，参数为实际导入的文件数。 */
    public interface OnImported {
        void onImported(int count);
    }

    private static final String[] MAP_EXTENSIONS = {"w3x", "w3m", "w3n"};

    private final OnImported onImported;
    private final Wc3LauncherActivity host;
    private final File gameDir;

    private TextView fileNameText;
    private TextView hintText;
    private TextView progressText;
    private ProgressBar progressBar;
    private View confirmButton;
    private View pickButton;

    private final ArrayList<File> selectedFiles = new ArrayList<>();
    private boolean importing;

    public Wc3MapImportDialog(@NonNull Wc3LauncherActivity host, File gameDir, OnImported onImported) {
        super(host, R.style.ContentDialog);
        this.host = host;
        this.gameDir = gameDir;
        this.onImported = onImported;

        requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(host).inflate(R.layout.wc3_map_import_dialog, null);
        setContentView(view);

        // 与游戏导入对话框一致：显式给宽度，否则横屏下会被压成竖窄条
        Window window = getWindow();
        if (window != null) {
            DisplayMetrics metrics = host.getResources().getDisplayMetrics();
            int shortSide = Math.min(metrics.widthPixels, metrics.heightPixels);
            int width = (int)(shortSide * 0.78f);
            int minPx = (int)(320 * metrics.density);
            int maxPx = (int)(560 * metrics.density);
            width = Math.max(minPx, Math.min(maxPx, width));
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }

        fileNameText = view.findViewById(R.id.MapImportFileName);
        hintText = view.findViewById(R.id.MapImportHint);
        progressText = view.findViewById(R.id.MapImportProgressText);
        progressBar = view.findViewById(R.id.MapImportProgress);
        confirmButton = view.findViewById(R.id.MapImportConfirm);
        pickButton = view.findViewById(R.id.MapImportPick);

        view.findViewById(R.id.MapImportCancel).setOnClickListener((v) -> dismiss());
        pickButton.setOnClickListener((v) -> pickFiles());
        confirmButton.setOnClickListener((v) -> startImport());

        setCancelable(true);
        setCanceledOnTouchOutside(true);
        updateIdleState();
    }

    /** 扩展名是否为地图格式（不含点，小写）。 */
    private static String mapExtensionOf(String name) {
        String lower = name.toLowerCase(Locale.ENGLISH);
        for (String ext : MAP_EXTENSIONS) {
            if (lower.endsWith("." + ext)) return ext;
        }
        return null;
    }

    private void updateIdleState() {
        progressBar.setVisibility(View.GONE);
        progressText.setVisibility(View.GONE);
        pickButton.setEnabled(true);

        if (selectedFiles.isEmpty()) {
            fileNameText.setText(R.string.wc3_map_import_no_file);
            hintText.setText(R.string.wc3_map_import_pick_hint);
            hintText.setTextColor(0xFF9AA6BA);
            confirmButton.setEnabled(false);
            return;
        }

        if (selectedFiles.size() == 1) {
            fileNameText.setText(selectedFiles.get(0).getName());
        }
        else {
            fileNameText.setText(host.getString(
                R.string.wc3_map_import_selected, selectedFiles.size()));
        }

        // 提示战役会分流到 Campaigns，避免用户以为放错了地方
        boolean hasCampaign = false;
        for (File file : selectedFiles) {
            if ("w3n".equals(mapExtensionOf(file.getName()))) { hasCampaign = true; break; }
        }
        hintText.setText(hasCampaign
            ? R.string.wc3_map_import_desc
            : R.string.wc3_map_import_overwrite);
        hintText.setTextColor(0xFF9AA6BA);
        confirmButton.setEnabled(true);
    }

    /** 打开文件选择器，可多选，只列地图格式。 */
    private void pickFiles() {
        if (importing) return;

        Intent intent = new Intent(host, ImageFilePickerActivity.class);
        intent.putExtra(ImageFilePickerActivity.EXTRA_MODE, ImageFilePickerActivity.MODE_FILE);
        intent.putExtra(ImageFilePickerActivity.EXTRA_ALLOW_MULTIPLE, true);
        intent.putExtra(ImageFilePickerActivity.EXTRA_FILE_FILTER, "w3x,w3m,w3n");

        host.launchFilePicker(intent, (paths) -> {
            if (paths == null || paths.isEmpty()) return;

            selectedFiles.clear();
            for (String path : paths) {
                File file = new File(path);
                if (file.isFile() && mapExtensionOf(file.getName()) != null) selectedFiles.add(file);
            }

            if (selectedFiles.isEmpty()) {
                fileNameText.setText(R.string.wc3_map_import_no_file);
                hintText.setText(R.string.wc3_map_import_bad_format);
                hintText.setTextColor(0xFFE0625C);
                confirmButton.setEnabled(false);
                progressBar.setVisibility(View.GONE);
                progressText.setVisibility(View.GONE);
                return;
            }
            updateIdleState();
        });
    }

    private void startImport() {
        if (importing || selectedFiles.isEmpty() || gameDir == null) return;

        importing = true;
        confirmButton.setEnabled(false);
        pickButton.setEnabled(false);
        progressBar.setVisibility(View.VISIBLE);
        progressText.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText("");
        hintText.setText(R.string.wc3_map_import_running);
        hintText.setTextColor(0xFF9AA6BA);

        final ArrayList<File> files = new ArrayList<>(selectedFiles);
        final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

        new Thread(() -> {
            String error = null;
            int imported = 0;

            try {
                File mapsDir = new File(gameDir, MapScanner.MAPS_DIR);
                File campaignsDir = new File(gameDir, MapScanner.CAMPAIGNS_DIR);

                for (int i = 0; i < files.size(); i++) {
                    File source = files.get(i);
                    String ext = mapExtensionOf(source.getName());
                    if (ext == null) continue;

                    File targetDir = "w3n".equals(ext) ? campaignsDir : mapsDir;
                    if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
                        throw new IOException("无法创建目录: " + targetDir.getName());
                    }

                    copyFile(source, new File(targetDir, source.getName()));
                    imported++;

                    final int done = i + 1;
                    final int total = files.size();
                    final int percent = (int)(done * 100L / total);
                    mainHandler.post(() -> {
                        progressBar.setProgress(percent);
                        progressText.setText(percent + "%  " + done + "/" + total);
                    });
                }
            }
            catch (Exception e) {
                error = e.getMessage();
            }

            final String finalError = error;
            final int finalCount = imported;
            mainHandler.post(() -> {
                importing = false;
                if (finalError != null) {
                    progressBar.setVisibility(View.GONE);
                    progressText.setVisibility(View.GONE);
                    pickButton.setEnabled(true);
                    confirmButton.setEnabled(true);
                    hintText.setText(host.getString(R.string.wc3_map_import_failed, finalError));
                    hintText.setTextColor(0xFFE0625C);
                    return;
                }
                if (onImported != null) onImported.onImported(finalCount);
                dismiss();
            });
        }, "wc3-map-import").start();
    }

    /** 复制单个文件，同名直接覆盖。 */
    private static void copyFile(File source, File target) throws IOException {
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        }
    }
}
