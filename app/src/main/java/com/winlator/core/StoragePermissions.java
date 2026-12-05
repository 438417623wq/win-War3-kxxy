package com.winlator.core;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

/**
 * 外部存储读取权限的统一入口。
 *
 * <p>应用 targetSdk 为 28，走的是旧版存储模型：只要拿到
 * {@code READ_EXTERNAL_STORAGE} 就能用 {@code java.io.File} 直接列 /sdcard。
 * 重装后系统会把运行时权限全部重置为 denied，而桌面入口
 * {@code Wc3LauncherActivity} 从不申请，于是文件选择器只能列出空目录——
 * 用户看到的是「读不到手机的文件」，实际是权限没给。
 *
 * <p>这里把三件事收在一处：判断是否已授权、发起申请、被永久拒绝后跳系统设置。
 */
public final class StoragePermissions {
    /** 申请码，宿主 Activity 在 onRequestPermissionsResult 里据此识别。 */
    public static final int REQUEST_CODE = 4101;

    private static final String[] PERMISSIONS = {
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE,
    };

    private StoragePermissions() {}

    /** 是否已拿到读取外部存储所需的全部权限。 */
    public static boolean hasStorageAccess(Context context) {
        for (String permission : PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(context, permission)
                != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    /** 发起申请。已授权时返回 false，调用方无需再处理结果。 */
    public static boolean request(Activity activity) {
        if (hasStorageAccess(activity)) return false;
        ActivityCompat.requestPermissions(activity, PERMISSIONS, REQUEST_CODE);
        return true;
    }

    /**
     * 申请被永久拒绝后系统不会再弹框，只能引导用户去应用设置页手动打开。
     *
     * @return 是否已经跳转
     */
    public static boolean openAppSettings(Activity activity) {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.fromParts("package", activity.getPackageName(), null));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            return true;
        }
        catch (Exception e) {
            return false;
        }
    }

    /**
     * 授权回调的结果判定。
     *
     * @param grantResults onRequestPermissionsResult 传入的数组
     * @return true 表示全部通过
     */
    public static boolean isGranted(int[] grantResults) {
        if (grantResults == null || grantResults.length == 0) return false;
        for (int result : grantResults) {
            if (result != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }
}
