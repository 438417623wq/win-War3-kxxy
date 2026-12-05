package com.winlator.wc3;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 地图的用户分类与收藏不改变地图文件或所属目录。 */
public final class MapLibraryStore {
    private static final String CATEGORIES = "categories";
    private static final List<String> DEFAULT_CATEGORIES =
        Arrays.asList("对战", "角色扮演", "防守", "对抗");
    private final SharedPreferences preferences;

    public MapLibraryStore(Context context) {
        preferences = context.getSharedPreferences("wc3_map_library", Context.MODE_PRIVATE);
    }

    public List<String> getCategories() {
        ArrayList<String> result = new ArrayList<>(DEFAULT_CATEGORIES);
        try {
            JSONArray saved = new JSONArray(preferences.getString(CATEGORIES, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                String value = saved.optString(i).trim();
                if (isCategoryName(value) && !result.contains(value)) result.add(value);
            }
        }
        catch (Exception ignored) {}
        return result;
    }

    public boolean addCategory(String value) {
        value = value == null ? "" : value.trim();
        List<String> categories = getCategories();
        if (!isCategoryName(value) || categories.contains(value) || categories.size() >= 40) return false;
        categories.add(value);
        preferences.edit().putString(CATEGORIES, new JSONArray(categories).toString()).apply();
        return true;
    }

    private static boolean isCategoryName(String value) {
        return !value.isEmpty() && value.length() <= 20 && !value.equals("全部")
            && !value.equals("收藏") && !value.equals("未分类")
            && !value.contains("\n") && !value.contains("\r");
    }

    public String getCategory(File file) {
        return preferences.getString("category." + fileKey(file), "");
    }

    public void setCategory(File file, String category) {
        if (category == null || category.isEmpty() || category.equals("未分类")) {
            preferences.edit().remove("category." + fileKey(file)).apply();
        }
        else if (getCategories().contains(category)) {
            preferences.edit().putString("category." + fileKey(file), category).apply();
        }
    }

    public boolean isFavorite(File file) {
        return preferences.getBoolean("favorite." + fileKey(file), false);
    }

    public void setFavorite(File file, boolean favorite) {
        SharedPreferences.Editor editor = preferences.edit();
        if (favorite) editor.putBoolean("favorite." + fileKey(file), true);
        else editor.remove("favorite." + fileKey(file));
        editor.apply();
    }

    public String getSetup(File file) {
        String key = fileKey(file);
        String revision = file.length() + ":" + file.lastModified();
        if (!revision.equals(preferences.getString("revision." + key, ""))) return "";
        return preferences.getString("setup." + key, "");
    }

    public void saveSetup(File file, String setup) {
        String key = fileKey(file);
        preferences.edit().putString("revision." + key, file.length() + ":" + file.lastModified())
            .putString("setup." + key, setup).apply();
    }

    public void clearSetup(File file) {
        String key = fileKey(file);
        preferences.edit().remove("setup." + key).remove("revision." + key).apply();
    }

    static String fileKey(File file) {
        String path;
        try { path = file.getCanonicalPath(); }
        catch (IOException e) { path = file.getAbsolutePath(); }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte value : digest) {
                result.append(Character.forDigit((value >>> 4) & 15, 16));
                result.append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        }
        catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required", e);
        }
    }
}
