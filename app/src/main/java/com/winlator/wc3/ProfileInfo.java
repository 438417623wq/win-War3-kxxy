package com.winlator.wc3;

import android.content.Context;

import com.winlator.core.FileUtils;
import com.winlator.inputcontrols.ControlsProfile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Locale;

/**
 * 虚拟按键方案的只读摘要。
 *
 * <p>{@link ControlsProfile#getElements()} 需要一个 {@code InputControlsView} 才能填充，
 * 而本页只是展示，不该为此创建重量级的按键画布。所以这里直接读 {@code .icp} 文件统计。
 */
public class ProfileInfo {
    /** 显式关闭虚拟按键的哨兵 id，与 Winlator 原生约定一致。 */
    public static final int ID_DISABLED = 0;

    public final int id;
    public final String name;
    public final int buttons;
    public final int sticks;
    public final int trackpads;
    public final int total;
    public final float cursorSpeed;
    public final byte touchpadMode;
    public final boolean disableMouseInput;
    public final boolean template;

    private ProfileInfo(int id, String name, int buttons, int sticks, int trackpads,
                        float cursorSpeed, byte touchpadMode, boolean disableMouseInput,
                        boolean template) {
        this.id = id;
        this.name = name;
        this.buttons = buttons;
        this.sticks = sticks;
        this.trackpads = trackpads;
        this.total = buttons + sticks + trackpads;
        this.cursorSpeed = cursorSpeed;
        this.touchpadMode = touchpadMode;
        this.disableMouseInput = disableMouseInput;
        this.template = template;
    }

    /** 「关闭虚拟按键」这一项。 */
    public static ProfileInfo disabled() {
        return new ProfileInfo(ID_DISABLED, "", 0, 0, 0, 1.0f, (byte)0, false, false);
    }

    public boolean isDisabled() {
        return id == ID_DISABLED;
    }

    /** 读取方案文件并统计元素构成；文件损坏时返回 null。 */
    public static ProfileInfo read(Context context, ControlsProfile profile) {
        if (profile == null) return null;

        File file = ControlsProfile.getProfileFile(context, profile.id);
        if (!file.isFile()) return null;

        int buttons = 0;
        int sticks = 0;
        int trackpads = 0;
        float cursorSpeed = profile.getCursorSpeed();
        byte touchpadMode = profile.getTouchpadMode();
        boolean disableMouseInput = profile.isDisableMouseInput();

        try {
            JSONObject data = new JSONObject(FileUtils.readString(file));
            if (data.has("cursorSpeed")) cursorSpeed = (float)data.getDouble("cursorSpeed");
            if (data.has("touchpadMode")) touchpadMode = (byte)data.getInt("touchpadMode");
            if (data.has("disableMouseInput")) disableMouseInput = data.getBoolean("disableMouseInput");

            JSONArray elements = data.optJSONArray("elements");
            if (elements != null) {
                for (int i = 0; i < elements.length(); i++) {
                    String type = elements.getJSONObject(i).optString("type", "");
                    switch (type) {
                        case "D_PAD":
                        case "STICK":
                            sticks++;
                            break;
                        case "TRACKPAD":
                            trackpads++;
                            break;
                        default:
                            // BUTTON / RANGE_BUTTON / RADIAL_MENU 都算按键
                            buttons++;
                            break;
                    }
                }
            }
        }
        catch (Exception e) {
            return null;
        }

        return new ProfileInfo(profile.id, profile.getName(), buttons, sticks, trackpads,
            cursorSpeed, touchpadMode, disableMouseInput, profile.isTemplate());
    }

    /** 一行摘要，如 {@code 14 按键 · 2 摇杆}。 */
    public String toMeta() {
        StringBuilder sb = new StringBuilder();
        if (buttons > 0) sb.append(buttons).append(" 按键");
        if (sticks > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(sticks).append(" 摇杆");
        }
        if (trackpads > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(trackpads).append(" 触控板");
        }
        if (sb.length() == 0) sb.append("空方案");
        return sb.toString();
    }

    /** 光标速度的百分比文本。 */
    public String cursorSpeedText() {
        return String.format(Locale.ENGLISH, "%.0f%%", cursorSpeed * 100f);
    }
}
