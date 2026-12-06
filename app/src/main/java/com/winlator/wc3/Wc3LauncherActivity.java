package com.winlator.wc3;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.winlator.ControlsEditorActivity;
import com.winlator.ExternalLaunchActivity;
import com.winlator.ImageFilePickerActivity;
import com.winlator.MainActivity;
import com.winlator.R;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.core.LocaleHelper;
import com.winlator.core.StoragePermissions;
import com.winlator.inputcontrols.ControlsProfile;
import com.winlator.inputcontrols.InputControlsManager;
import com.winlator.xenvironment.RootFS;
import com.winlator.xenvironment.RootFSInstaller;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

/**
 * 冰封王座启动器主界面。
 *
 * <p>抽屉导航在三个页面间切换：开始游戏、操控管理、模组管理，另有「进入 Winlator 原界面」。
 * 地图选择与对局方案全部在「开始游戏」右半屏的 {@link Wc3MapPanel} 内完成；
 * 整页的地图管理（批量删除、文件夹树、统计）不再占抽屉入口，从面板 ⋯ 菜单进入。
 * 所有环境（容器、Wine、Box64、虚拟按键）都沿用 Winlator 原生机制，
 * 本界面只负责选择目标与组装启动参数。
 */
public class Wc3LauncherActivity extends AppCompatActivity {
    private static final int PAGE_HOME = 0;
    private static final int PAGE_MAPS = 1;
    private static final int PAGE_CONTROLS = 2;
    private static final int PAGE_MODS = 3;

    private LauncherConfig config;
    private int currentPage = PAGE_HOME;

    /** 文件选择回调，由导入对话框通过 {@link #launchFilePicker} 设置。 */
    private Callback<ArrayList<String>> filePickerCallback;

    private final ActivityResultLauncher<Intent> filePickerLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            Callback<ArrayList<String>> callback = filePickerCallback;
            filePickerCallback = null;
            if (callback == null) return;

            if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                callback.call(result.getData().getStringArrayListExtra(
                    ImageFilePickerActivity.EXTRA_SELECTED_FILES));
            }
            else callback.call(null);
        });

    private final ActivityResultLauncher<String[]> storagePermissionLauncher =
        registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
            if (!StoragePermissions.hasStorageAccess(this)) {
                // 启动器是桌面入口，首次进入时权限未给：导入游戏、导入地图都读不到手机文件。
                // 这里只提示，不阻断——不导文件的用户仍可正常用启动器。
                AppUtils.showToast(this, R.string.storage_permission_denied_toast);
            }
        });

    private DrawerLayout drawerLayout;
    private TextView launchSubtitle;
    private TextView gamePathText;
    private TextView profileValue;
    private TextView presetValue;
    private TextView fpsValue;
    private TextView exeValue;
    private Wc3MapPanel homeMapPanel;
    private MapLibraryStore mapLibraryStore;

    private View pageHome;
    private View pageMaps;
    private View pageControls;
    private View pageMods;

    private View navHome;
    private View navMaps;
    private View navControls;
    private View navMods;
    private TextView navMapsCount;

    /** 首页地图列表：只放能直接进图的。 */
    private ArrayList<MapScanner.GameMap> maps = new ArrayList<>();
    private MapScanner.GameMap selectedMap;
    private final java.util.concurrent.ExecutorService mapScanExecutor =
        new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(1),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private int mapScanGeneration;
    private boolean launching;
    private boolean sessionStarted;
    /** rootfs 系统文件是否已释放完成。false 时导入与启动都会被拦住。 */
    private boolean environmentReady;
    private static final String TAG = "Wc3Launcher";

    /** 地图管理页：全部地图 + 文件夹树 + 当前文件夹下的地图。 */
    private ArrayList<MapScanner.GameMap> allMaps = new ArrayList<>();
    private ArrayList<TreeNode> treeNodes = new ArrayList<>();
    private ArrayList<MapScanner.GameMap> visibleMaps = new ArrayList<>();
    private TreeAdapter treeAdapter;
    private MapPageAdapter mapPageAdapter;
    private View mapsPageList;
    private View mapsPageEmpty;
    private TextView mapsPageEmptyText;
    private TextView mapsCurrentFolder;
    private TextView mapsCurrentCount;
    private TextView statMapsValue;
    private TextView statCampaignsValue;
    private TextView statFoldersValue;
    private TextView statSizeValue;

    /** 地图管理页筛选状态：分类 Tab、搜索词、当前选中的树节点。 */
    private static final int TAB_ALL = 0;
    private static final int TAB_MAPS = 1;
    private static final int TAB_CAMPAIGNS = 2;
    private int currentTab = TAB_ALL;
    private String searchQuery = "";
    private String selectedFolderKey = "";
    private boolean hasSelectedFolder = false;

    /** 删除态：勾选集合（按 relativePath 记）与开关。 */
    private boolean deleteMode = false;
    private final java.util.HashSet<String> checkedPaths = new java.util.HashSet<>();

    /** 操控管理页。 */
    private ArrayList<ProfileInfo> profiles = new ArrayList<>();
    private ProfileAdapter profileAdapter;
    private ProfileInfo selectedProfile;
    private TextView profileCountText;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.setSystemLocale(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppUtils.setActivityTheme(this);
        setContentView(R.layout.wc3_launcher_activity);

        config = new LauncherConfig(this);

        drawerLayout = findViewById(R.id.DrawerLayout);
        launchSubtitle = findViewById(R.id.LaunchSubtitle);
        gamePathText = findViewById(R.id.GamePathText);
        profileValue = findViewById(R.id.ProfileValue);
        presetValue = findViewById(R.id.PresetValue);
        fpsValue = findViewById(R.id.FpsValue);
        exeValue = findViewById(R.id.ExeValue);
        mapLibraryStore = new MapLibraryStore(this);

        pageHome = findViewById(R.id.PageHome);
        pageMaps = findViewById(R.id.PageMaps);
        pageControls = findViewById(R.id.PageControls);
        pageMods = findViewById(R.id.PageMods);

        navHome = findViewById(R.id.NavHome);
        navMaps = findViewById(R.id.NavMaps);
        navControls = findViewById(R.id.NavControls);
        navMods = findViewById(R.id.NavMods);
        navMapsCount = findViewById(R.id.NavMapsCount);

        findViewById(R.id.DrawerToggle).setOnClickListener((v) -> drawerLayout.openDrawer(findViewById(R.id.DrawerPanel)));
        findViewById(R.id.DrawerClose).setOnClickListener((v) -> drawerLayout.closeDrawers());
        findViewById(R.id.LaunchButton).setOnClickListener((v) -> launchGame());
        findViewById(R.id.PresetCard).setOnClickListener((v) -> cyclePreset());
        findViewById(R.id.ProfileCard).setOnClickListener((v) -> cycleProfile());
        findViewById(R.id.FpsCard).setOnClickListener((v) -> toggleFpsUnlock());
        findViewById(R.id.ExeButton).setOnClickListener((v) -> showExePicker());
        findViewById(R.id.OpenWinlatorButton).setOnClickListener((v) -> openWinlator());

        navHome.setOnClickListener((v) -> showPage(PAGE_HOME));
        navMaps.setOnClickListener((v) -> showPage(PAGE_MAPS));
        navControls.setOnClickListener((v) -> showPage(PAGE_CONTROLS));
        navMods.setOnClickListener((v) -> showPage(PAGE_MODS));

        homeMapPanel = new Wc3MapPanel(this, new Wc3MapPanel.Listener() {
            @Override
            public void onMapSelected(MapScanner.GameMap map) {
                selectedMap = map;
                config.setLastMap(map.relativePath);
                updateLaunchSubtitle();
                if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();
            }

            @Override
            public void onClearSelection() { clearMapSelection(false); }

            @Override
            public void onImportGame() { openImportDialog(); }

            @Override
            public void onImportMaps() { openMapImportDialog(); }

            @Override
            public void onManageMaps() { showPage(PAGE_MAPS); }

            @Override
            public void onRefresh() { reloadMaps(); }

            @Override
            public void onConfigurationChanged() { updateLaunchSubtitle(); }
        });
        ((FrameLayout)findViewById(R.id.HomeMapPanelHost)).addView(homeMapPanel,
            new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        setupMapsPage();
        setupControlsPage();

        showPage(PAGE_HOME);

        // 重装后系统会把存储权限重置为 denied，而本界面是桌面入口，
        // 不在这里申请就永远拿不到，文件选择器只会列出空目录。
        requestStoragePermissionIfNeeded();

        // 桌面入口必须自己准备运行环境：rootfs 随应用数据目录一起被重装清掉，
        // 而「环境就绪」此前是写死的静态文案，导致用户以为环境好了却启动不了游戏。
        prepareEnvironment();
    }

    /** 首次进入（或重装后）主动申请存储权限；已授权时什么也不做。 */
    private void requestStoragePermissionIfNeeded() {
        if (StoragePermissions.hasStorageAccess(this)) return;
        storagePermissionLauncher.launch(new String[]{
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
        });
    }

    // ================= 环境准备 =================

    /**
     * 确保 rootfs 系统文件已释放，未释放则现在就释放。
     *
     * <p>为什么必须在启动器里做：应用重装后 {@code files/rootfs} 会随数据目录一起消失，
     * 而释放逻辑此前只在 {@code MainActivity}（「进入 Winlator 原界面」）里触发。
     * 桌面入口从不释放，环境就绪的 chip 又是写死的，于是用户看到「环境就绪」
     * 却怎么都启动不了游戏。
     *
     * <p>释放期间导入游戏/导入地图/启动都会被拦住（{@link #environmentReady} 为 false），
     * 避免在系统文件缺失时解压游戏或创建容器。
     */
    private void prepareEnvironment() {
        RootFS rootFS = RootFS.find(this);
        final boolean needsInstall = !rootFS.isValid()
            || rootFS.getVersion() < RootFSInstaller.LATEST_VERSION;
        android.util.Log.i(TAG, "prepareEnvironment: rootDir=" + rootFS.getRootDir()
            + " valid=" + rootFS.isValid() + " version=" + rootFS.getVersion()
            + " latest=" + RootFSInstaller.LATEST_VERSION + " needsInstall=" + needsInstall);

        if (!needsInstall) {
            environmentReady = true;
            updateEnvChip();
            // rootfs 已就绪时仍可能缺 Gecko/Mono（老用户升级），补装一次。
            RootFSInstaller.installWineAddonsIfNeeded(this);
            return;
        }

        environmentReady = false;
        updateEnvChip();
        AppUtils.showToast(this, R.string.wc3_env_installing_toast);

        RootFSInstaller.installIfNeeded(this, (success) -> {
            if (isFinishing() || isDestroyed()) return;
            environmentReady = Boolean.TRUE.equals(success);
            updateEnvChip();
            if (environmentReady) AppUtils.showToast(this, R.string.wc3_env_install_done_toast);
            else AppUtils.showToast(this, R.string.wc3_env_install_failed_toast);
        });
    }

    /** 把右上角环境 chip 换成真实状态，替代原先写死的「环境就绪」。 */
    private void updateEnvChip() {
        TextView chip = findViewById(R.id.EnvChip);
        if (chip == null) return;
        if (environmentReady) {
            chip.setText(R.string.wc3_env_ready);
            chip.setTextColor(0xFF3FBF7F);
            chip.setBackgroundResource(R.drawable.wc3_chip_ok);
        }
        else {
            chip.setText(R.string.wc3_env_installing);
            chip.setTextColor(0xFFE0A030);
            chip.setBackgroundResource(R.drawable.wc3_chip_warn);
        }
    }

    /** 环境未就绪时拦住操作，并说明原因。 */
    private boolean requireEnvironment() {
        if (environmentReady) return true;
        AppUtils.showToast(this, R.string.wc3_env_not_ready);
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (sessionStarted) {
            sessionStarted = false;
            launching = false;
        }
        refreshUI();
        if (currentPage == PAGE_CONTROLS) loadProfiles();
    }

    // ================= 页面切换 =================

    private void showPage(int page) {
        currentPage = page;
        pageHome.setVisibility(page == PAGE_HOME ? View.VISIBLE : View.GONE);
        pageMaps.setVisibility(page == PAGE_MAPS ? View.VISIBLE : View.GONE);
        pageControls.setVisibility(page == PAGE_CONTROLS ? View.VISIBLE : View.GONE);
        pageMods.setVisibility(page == PAGE_MODS ? View.VISIBLE : View.GONE);

        applyNavState(navHome, R.id.NavHomeText, page == PAGE_HOME);
        applyNavState(navMaps, R.id.NavMapsText, page == PAGE_MAPS);
        applyNavState(navControls, R.id.NavControlsText, page == PAGE_CONTROLS);
        applyNavState(navMods, R.id.NavModsText, page == PAGE_MODS);

        if (page == PAGE_CONTROLS) loadProfiles();

        drawerLayout.closeDrawers();
    }

    /** 导航项选中态：背景走 selector，文字与图标在这里切色。 */
    private void applyNavState(View nav, int textId, boolean selected) {
        nav.setSelected(selected);
        int color = selected ? 0xFF8FD0FF : 0xFF9AA6BA;
        ((TextView)nav.findViewById(textId)).setTextColor(color);
        ViewGroup group = (ViewGroup)nav;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ImageView) {
                ((ImageView)child).setImageTintList(
                    android.content.res.ColorStateList.valueOf(color));
            }
        }
    }

    // ================= 开始游戏页 =================

    private void refreshUI() {
        if (isFinishing() || isDestroyed()) return;
        if (!config.hasGameDir()) {
            mapScanGeneration++;
            maps.clear();
            allMaps.clear();
            selectedMap = null;
            homeMapPanel.setMaps(maps, null, false);
            navMapsCount.setText("");
            gamePathText.setText(R.string.wc3_no_game_selected);
            launchSubtitle.setText(R.string.wc3_import_game_first);
            updateQuickCards();
            rebuildMapsPage();
            return;
        }

        gamePathText.setText(config.getGameDir().getPath());
        reloadMaps();
        updateQuickCards();
    }

    private void reloadMaps() {
        if (isFinishing() || isDestroyed() || mapScanExecutor.isShutdown()) return;
        final File gameDir = config.getGameDir();
        final int generation = ++mapScanGeneration;
        mapScanExecutor.execute(() -> {
            ArrayList<MapScanner.GameMap> scanned = MapScanner.scan(gameDir);
            ArrayList<MapScanner.GameMap> launchable = new ArrayList<>();
            for (MapScanner.GameMap map : scanned) {
                if (map.launchable) launchable.add(map);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != mapScanGeneration) return;
                allMaps = scanned;
                maps = launchable;
                navMapsCount.setText(String.valueOf(allMaps.size()));

                // 重新扫描只替换数据；已删除的地图不可继续作为启动目标。
                String lastMap = config.getLastMap();
                selectedMap = null;
                for (MapScanner.GameMap map : maps) {
                    if (map.relativePath.equals(lastMap)) {
                        selectedMap = map;
                        break;
                    }
                }
                if (selectedMap == null && !lastMap.isEmpty()) config.setLastMap("");
                homeMapPanel.setMaps(maps, selectedMap, config.hasGameDir());
                updateLaunchSubtitle();
                rebuildMapsPage();
            });
        });
    }

    private void updateLaunchSubtitle() {
        if (!config.hasGameExe()) {
            launchSubtitle.setText(getString(R.string.wc3_exe_not_found, config.resolveExeName()));
        }
        else if (selectedMap != null) {
            launchSubtitle.setText(hasMapSetupDraft(selectedMap)
                ? getString(R.string.wc3_map_launch_draft_subtitle, selectedMap.name)
                : getString(R.string.wc3_launch_with_map, selectedMap.name));
        }
        else {
            launchSubtitle.setText(R.string.wc3_launch_main_menu);
        }
    }

    private boolean hasMapSetupDraft(MapScanner.GameMap map) {
        if (map == null) return false;
        try {
            String saved = mapLibraryStore.getSetup(map.file);
            return !saved.isEmpty() && new JSONObject(saved).optBoolean("enabled", false);
        }
        catch (Exception ignored) {
            return false;
        }
    }

    /** 清空地图选择，回到「进主菜单」启动。 */
    private void clearMapSelection(boolean notify) {
        if (selectedMap == null && config.getLastMap().isEmpty()) return;

        selectedMap = null;
        config.setLastMap("");
        updateLaunchSubtitle();
        homeMapPanel.setMaps(maps, selectedMap, config.hasGameDir());
        if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();

        if (notify) AppUtils.showToast(this, R.string.wc3_clear_map_done);
    }

    /** 选中一张地图；再点同一张则取消。不可直进的战役不会走到这里。 */
    private void toggleMapSelection(MapScanner.GameMap map) {
        if (map == null || !map.launchable) return;

        boolean same = selectedMap != null && selectedMap.relativePath.equals(map.relativePath);
        if (same) {
            clearMapSelection(false);
            return;
        }

        selectedMap = map;
        config.setLastMap(map.relativePath);
        updateLaunchSubtitle();
        homeMapPanel.setMaps(maps, selectedMap, config.hasGameDir());
        if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();
    }

    private void updateQuickCards() {
        LauncherConfig.Preset preset = config.getPreset();
        presetValue.setText(preset.label + " · " + preset.screenSize);
        profileValue.setText(getProfileLabel(config.getControlsProfile()));
        exeValue.setText(config.resolveExeName());

        boolean fpsUnlock = config.isFpsUnlockEnabled();
        fpsValue.setText(fpsUnlock ? R.string.wc3_fps_unlocked : R.string.wc3_fps_locked);
        fpsValue.setTextColor(fpsUnlock ? 0xFF8FD0FF : 0xFFE8ECF4);
    }

    /**
     * 切换「解锁帧率」。
     *
     * <p>同时做两件事：启动参数追加 {@code -nativefullscr}（绕开窗口化 vsync），
     * 并在 dxvk.conf 里关掉垂直同步（覆盖游戏请求）。下次启动生效。
     */
    private void toggleFpsUnlock() {
        boolean enabled = !config.isFpsUnlockEnabled();
        config.setFpsUnlockEnabled(enabled);
        updateQuickCards();
        AppUtils.showToast(this, enabled ? R.string.wc3_fps_unlock_on : R.string.wc3_fps_unlock_off);
    }

    /** 弹出启动程序选择框：列出游戏根目录下的 .exe，选中后持久化。 */
    private void showExePicker() {
        if (!config.hasGameDir()) {
            AppUtils.showToast(this, R.string.wc3_exe_picker_no_game);
            return;
        }

        ArrayList<String> exes = config.listAvailableExes();
        if (exes.isEmpty()) {
            new AlertDialog.Builder(this)
                .setTitle(R.string.wc3_exe_picker_title)
                .setMessage(R.string.wc3_exe_picker_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show();
            return;
        }

        String current = config.resolveExeName();
        int checked = exes.indexOf(current);
        String[] items = exes.toArray(new String[0]);

        new AlertDialog.Builder(this)
            .setTitle(R.string.wc3_exe_picker_title)
            .setSingleChoiceItems(items, checked, (d, which) -> {
                String picked = items[which];
                config.setLaunchExe(picked);
                d.dismiss();
                updateQuickCards();
                updateLaunchSubtitle();
                AppUtils.showToast(this, getString(R.string.wc3_exe_changed, picked));
            })
            .setNegativeButton(R.string.wc3_cancel, null)
            .show();
    }

    private String getProfileLabel(int id) {
        if (id == ProfileInfo.ID_DISABLED) return getString(R.string.wc3_profile_disabled);
        for (ProfileInfo info : profiles) {
            if (info.id == id) return info.name;
        }
        switch (id) {
            case 1: return "RTS";
            case 2: return "Template";
            case 3: return "Virtual Gamepad";
            case 4: return "FPS";
            case 5: return "暗黑走路摇杆";
            default: return getString(R.string.wc3_profile_disabled);
        }
    }

    private void cyclePreset() {
        LauncherConfig.Preset[] presets = LauncherConfig.Preset.values();
        int next = (config.getPreset().ordinal()+1) % presets.length;
        config.setPreset(presets[next]);
        updateQuickCards();
    }

    private void cycleProfile() {
        // 只在内置方案间轮换，0 表示显式禁用虚拟按键
        int[] ids = {1, 3, 5, 0};
        int current = config.getControlsProfile();
        int nextIndex = 0;
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] == current) {
                nextIndex = (i+1) % ids.length;
                break;
            }
        }
        config.setControlsProfile(ids[nextIndex]);
        updateQuickCards();
        launchSubtitle.setText(getString(R.string.wc3_profile_changed, getProfileLabel(ids[nextIndex])));
    }

    /** 进入 Winlator 原界面，原有功能全部保留。 */
    private void openWinlator() {
        drawerLayout.closeDrawers();
        startActivity(new Intent(this, MainActivity.class));
    }

    private void openImportDialog() {
        if (!requireEnvironment()) return;
        Wc3ImportDialog dialog = new Wc3ImportDialog(this, (gameRoot) -> {
            if (isFinishing() || isDestroyed()) return;
            config.setGameDir(gameRoot);
            config.setLastMap("");
            selectedMap = null;
            maps.clear();
            allMaps.clear();
            homeMapPanel.setMaps(maps, null, true);
            rebuildMapsPage();
            refreshUI();
        });
        dialog.show();
    }

    /** 导入地图文件：地图进 Maps，战役进 Campaigns。 */
    private void openMapImportDialog() {
        if (!requireEnvironment()) return;
        File gameDir = config.getGameDir();
        if (gameDir == null || !gameDir.isDirectory()) {
            AppUtils.showToast(this, R.string.wc3_map_import_no_game);
            return;
        }

        Wc3MapImportDialog dialog = new Wc3MapImportDialog(this, gameDir, (count) -> {
            if (isFinishing() || isDestroyed()) return;
            AppUtils.showToast(this, count > 0
                ? getString(R.string.wc3_map_import_done, count)
                : getString(R.string.wc3_map_import_done_none));
            reloadMaps();
        });
        dialog.show();
    }

    /**
     * 替对话框启动文件选择器并回传结果。
     *
     * <p>Dialog 不是 Activity，拿不到 ActivityResultLauncher，
     * 所以由宿主 Activity 代为注册并在回调里转发。
     *
     * @param intent   文件选择 Intent
     * @param callback 选中的文件路径列表，为 null 表示取消
     */
    public void launchFilePicker(Intent intent, Callback<ArrayList<String>> callback) {
        filePickerCallback = callback;
        filePickerLauncher.launch(intent);
    }

    // ================= 地图管理页 =================

    private void setupMapsPage() {
        mapsPageList = findViewById(R.id.MapsPageList);
        mapsPageEmpty = findViewById(R.id.MapsPageEmpty);
        mapsPageEmptyText = findViewById(R.id.MapsPageEmptyText);
        mapsCurrentFolder = findViewById(R.id.MapsCurrentFolder);
        mapsCurrentCount = findViewById(R.id.MapsCurrentCount);
        statMapsValue = findViewById(R.id.StatMapsValue);
        statCampaignsValue = findViewById(R.id.StatCampaignsValue);
        statFoldersValue = findViewById(R.id.StatFoldersValue);
        statSizeValue = findViewById(R.id.StatSizeValue);

        findViewById(R.id.MapsRefreshButton).setOnClickListener((v) -> reloadMaps());
        findViewById(R.id.MapsImportButton).setOnClickListener((v) -> openImportDialog());
        findViewById(R.id.MapsImportMapsButton).setOnClickListener((v) -> openMapImportDialog());
        findViewById(R.id.MapsDeleteModeButton).setOnClickListener((v) -> setDeleteMode(!deleteMode));
        findViewById(R.id.MapsSelectAll).setOnClickListener((v) -> toggleSelectAll());
        findViewById(R.id.MapsDeleteSelected).setOnClickListener((v) -> confirmDeleteChecked());

        // 搜索：点搜索栏弹输入框。
        // 不把 EditText 直接放进页面——横屏下软键盘会以全屏编辑模式顶掉整个页面。
        findViewById(R.id.MapsSearchBar).setOnClickListener((v) -> openSearchDialog());
        findViewById(R.id.MapsSearchClear).setOnClickListener((v) -> {
            searchQuery = "";
            updateSearchBar();
            rebuildMapsPage();
        });

        // 分类 Tab
        findViewById(R.id.TabAll).setOnClickListener((v) -> setTab(TAB_ALL));
        findViewById(R.id.TabMaps).setOnClickListener((v) -> setTab(TAB_MAPS));
        findViewById(R.id.TabCampaigns).setOnClickListener((v) -> setTab(TAB_CAMPAIGNS));

        RecyclerView tree = findViewById(R.id.MapsTreeList);
        tree.setLayoutManager(new LinearLayoutManager(this));
        treeAdapter = new TreeAdapter();
        tree.setAdapter(treeAdapter);

        RecyclerView list = (RecyclerView)mapsPageList;
        list.setLayoutManager(new LinearLayoutManager(this));
        mapPageAdapter = new MapPageAdapter();
        list.setAdapter(mapPageAdapter);

        applyTabState();
        updateSearchBar();
    }

    /** 弹出搜索输入框。输入时实时过滤，确定后关闭。 */
    private void openSearchDialog() {
        EditText input = new EditText(this);
        input.setText(searchQuery);
        input.setHint(R.string.wc3_maps_search_hint);
        input.setSingleLine(true);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        input.setTextColor(0xFFE8ECF4);
        input.setHintTextColor(0xFF566178);

        int pad = dp(16);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(input);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.wc3_maps_search_hint)
            .setView(box)
            .setNegativeButton(R.string.wc3_cancel, (d, w) -> hideKeyboard(input))
            .setPositiveButton(R.string.wc3_ok, (d, w) -> hideKeyboard(input))
            .create();

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c2) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c2) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s.toString().trim();
                updateSearchBar();
                rebuildMapsPage();
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard(input);
                dialog.dismiss();
                return true;
            }
            return false;
        });

        dialog.setOnDismissListener((d) -> hideKeyboard(input));
        dialog.show();
        input.requestFocus();
    }

    private void hideKeyboard(View view) {
        android.view.inputmethod.InputMethodManager imm =
            (android.view.inputmethod.InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    /** 搜索栏显示当前搜索词；为空时显示占位提示。 */
    private void updateSearchBar() {
        TextView input = findViewById(R.id.MapsSearchInput);
        View clear = findViewById(R.id.MapsSearchClear);

        if (searchQuery.isEmpty()) {
            input.setText(R.string.wc3_maps_search_hint);
            input.setTextColor(0xFF566178);
            clear.setVisibility(View.GONE);
        }
        else {
            input.setText(searchQuery);
            input.setTextColor(0xFFE8ECF4);
            clear.setVisibility(View.VISIBLE);
        }
    }

    private void setTab(int tab) {
        if (currentTab == tab) return;
        currentTab = tab;
        // 换分类后原文件夹可能不存在，回到「全部」
        hasSelectedFolder = false;
        selectedFolderKey = "";
        applyTabState();
        rebuildMapsPage();
    }

    private void applyTabState() {
        int[] ids = {R.id.TabAll, R.id.TabMaps, R.id.TabCampaigns};
        int[] tabs = {TAB_ALL, TAB_MAPS, TAB_CAMPAIGNS};
        for (int i = 0; i < ids.length; i++) {
            View v = findViewById(ids[i]);
            boolean on = currentTab == tabs[i];
            v.setSelected(on);
            ((TextView)v).setTextColor(on ? 0xFF8FD0FF : 0xFF9AA6BA);
        }
    }

    /** 重建文件夹树与右侧列表。搜索词与分类 Tab 都会影响结果。 */
    private void rebuildMapsPage() {
        // 统计始终基于全量，不随筛选变化
        ArrayList<MapScanner.GameMap> campaigns =
            MapScanner.filterByCategory(allMaps, MapScanner.Category.CAMPAIGN);
        ArrayList<MapScanner.GameMap> normalMaps =
            MapScanner.filterByCategory(allMaps, MapScanner.Category.MAP);
        statMapsValue.setText(String.valueOf(normalMaps.size()));
        statCampaignsValue.setText(String.valueOf(campaigns.size()));
        statFoldersValue.setText(String.valueOf(countFolders(allMaps)));
        statSizeValue.setText(formatSize(MapScanner.totalSize(allMaps)));

        // 先按分类与搜索词过滤出候选
        ArrayList<MapScanner.GameMap> filtered = new ArrayList<>();
        String query = searchQuery.toLowerCase(Locale.ENGLISH);
        for (MapScanner.GameMap map : allMaps) {
            if (currentTab == TAB_MAPS && map.category != MapScanner.Category.MAP) continue;
            if (currentTab == TAB_CAMPAIGNS && map.category != MapScanner.Category.CAMPAIGN) continue;
            if (!query.isEmpty() && !map.name.toLowerCase(Locale.ENGLISH).contains(query)) continue;
            filtered.add(map);
        }

        // 重建文件夹树：按来源 + 子目录逐层展开
        treeNodes.clear();
        buildTree(filtered);

        // 选中的节点若已不存在，回退到根节点
        if (hasSelectedFolder) {
            boolean stillThere = false;
            for (TreeNode node : treeNodes) {
                if (node.key.equals(selectedFolderKey)) { stillThere = true; break; }
            }
            if (!stillThere) {
                hasSelectedFolder = false;
                selectedFolderKey = "";
            }
        }

        // 右侧列表：选中节点下的地图；未选中则显示全部筛选结果
        visibleMaps.clear();
        for (MapScanner.GameMap map : filtered) {
            if (!hasSelectedFolder || matchesFolder(map, selectedFolderKey)) visibleMaps.add(map);
        }

        // 清掉已不存在的勾选项
        if (deleteMode) {
            java.util.HashSet<String> alive = new java.util.HashSet<>();
            for (MapScanner.GameMap map : allMaps) alive.add(map.relativePath);
            checkedPaths.retainAll(alive);
        }

        updateFolderHeader();
        boolean empty = visibleMaps.isEmpty();
        mapsPageList.setVisibility(empty ? View.GONE : View.VISIBLE);
        mapsPageEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) {
            mapsPageEmptyText.setText(searchQuery.isEmpty()
                ? R.string.wc3_maps_page_empty
                : R.string.wc3_maps_search_empty);
        }

        if (treeAdapter != null) treeAdapter.notifyDataSetChanged();
        if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();
        updateDeleteBar();
    }

    /** 统计去重后的文件夹数（来源根也算一个）。 */
    private int countFolders(ArrayList<MapScanner.GameMap> maps) {
        java.util.HashSet<String> keys = new java.util.HashSet<>();
        for (MapScanner.GameMap map : maps) keys.add(map.source + "|" + map.folder);
        return keys.size();
    }

    /** 某张地图是否属于某个树节点（节点键为 来源|子目录）。 */
    private boolean matchesFolder(MapScanner.GameMap map, String key) {
        return key.equals(map.source + "|" + map.folder);
    }

    /**
     * 建文件夹树。
     *
     * <p>第一层是来源目录（Maps / Campaigns），下面按子目录逐级展开，
     * 每层都能点选；根节点「全部」显示当前筛选下的所有地图。
     */
    private void buildTree(ArrayList<MapScanner.GameMap> maps) {
        // 根节点：全部
        treeNodes.add(TreeNode.root(getString(
            currentTab == TAB_CAMPAIGNS ? R.string.wc3_tree_all_campaigns : R.string.wc3_tree_all_maps),
            maps.size()));

        // 按来源分组，Maps 在前
        for (MapScanner.Source source : new MapScanner.Source[]{
                MapScanner.Source.MAPS, MapScanner.Source.CAMPAIGNS}) {
            ArrayList<MapScanner.GameMap> ofSource = new ArrayList<>();
            for (MapScanner.GameMap map : maps) {
                if (map.source == source) ofSource.add(map);
            }
            if (ofSource.isEmpty()) continue;

            String sourceLabel = source == MapScanner.Source.MAPS
                ? getString(R.string.wc3_folder_root)
                : getString(R.string.wc3_folder_campaigns_root);
            treeNodes.add(TreeNode.folder(sourceLabel, source + "|", ofSource.size(), 1));

            // 该来源下的直接子目录（第一层）
            ArrayList<String> level1 = new ArrayList<>();
            for (MapScanner.GameMap map : ofSource) {
                if (map.folder.isEmpty()) continue;
                String top = map.folder.split("\\\\")[0];
                if (!level1.contains(top)) level1.add(top);
            }
            Collections.sort(level1, String.CASE_INSENSITIVE_ORDER);

            for (String top : level1) {
                int count = 0;
                for (MapScanner.GameMap map : ofSource) {
                    if (map.folder.equals(top) || map.folder.startsWith(top + "\\")) count++;
                }
                treeNodes.add(TreeNode.folder(top, source + "|" + top, count, 2));

                // 第二层子目录，只在被包含时才列出
                ArrayList<String> level2 = new ArrayList<>();
                for (MapScanner.GameMap map : ofSource) {
                    if (!map.folder.startsWith(top + "\\")) continue;
                    String rest = map.folder.substring(top.length() + 1);
                    String second = rest.contains("\\") ? rest.split("\\\\")[0] : rest;
                    String key = top + "\\" + second;
                    if (!level2.contains(key)) level2.add(key);
                }
                Collections.sort(level2, String.CASE_INSENSITIVE_ORDER);

                for (String second : level2) {
                    int c2 = 0;
                    for (MapScanner.GameMap map : ofSource) {
                        if (map.folder.equals(second) || map.folder.startsWith(second + "\\")) c2++;
                    }
                    String label = second.substring(top.length() + 1);
                    treeNodes.add(TreeNode.folder(label, source + "|" + second, c2, 3));
                }
            }

            // 直接散在来源根下的文件
            int rootCount = 0;
            for (MapScanner.GameMap map : ofSource) {
                if (map.folder.isEmpty()) rootCount++;
            }
            if (rootCount > 0) {
                treeNodes.add(TreeNode.folder(getString(R.string.wc3_tree_loose), source + "|", rootCount, 2));
            }
        }
    }

    private void updateFolderHeader() {
        String title;
        if (!hasSelectedFolder) {
            title = getString(currentTab == TAB_CAMPAIGNS
                ? R.string.wc3_tree_all_campaigns : R.string.wc3_tree_all_maps);
        }
        else {
            title = selectedFolderKey;
            int bar = title.indexOf('|');
            String folder = bar >= 0 ? title.substring(bar + 1) : title;
            title = folder.isEmpty() ? getString(R.string.wc3_tree_loose) : folder.replace('\\', '/');
        }
        if (!searchQuery.isEmpty()) title = title + " · " + searchQuery;
        mapsCurrentFolder.setText(title);
        mapsCurrentCount.setText(String.valueOf(visibleMaps.size()));
    }

    // ================= 删除 =================

    private void setDeleteMode(boolean on) {
        deleteMode = on;
        if (!on) checkedPaths.clear();

        TextView modeButton = findViewById(R.id.MapsDeleteModeButton);
        modeButton.setText(on ? R.string.wc3_delete_mode_done : R.string.wc3_delete_mode);
        modeButton.setTextColor(on ? 0xFFE0A030 : 0xFF9AA6BA);

        findViewById(R.id.MapsCurrentFolder).setVisibility(on ? View.GONE : View.VISIBLE);
        findViewById(R.id.MapsCurrentCount).setVisibility(on ? View.GONE : View.VISIBLE);
        findViewById(R.id.MapsDeleteCount).setVisibility(on ? View.VISIBLE : View.GONE);
        findViewById(R.id.MapsSelectAll).setVisibility(on ? View.VISIBLE : View.GONE);
        findViewById(R.id.MapsDeleteSelected).setVisibility(on ? View.VISIBLE : View.GONE);

        updateDeleteBar();
        if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();
    }

    private void updateDeleteBar() {
        if (!deleteMode) return;
        ((TextView)findViewById(R.id.MapsDeleteCount))
            .setText(getString(R.string.wc3_delete_count, checkedPaths.size()));
        findViewById(R.id.MapsDeleteSelected)
            .setAlpha(checkedPaths.isEmpty() ? 0.45f : 1f);
    }

    /** 全选 / 取消全选当前右侧列表。 */
    private void toggleSelectAll() {
        boolean allChecked = !visibleMaps.isEmpty();
        for (MapScanner.GameMap map : visibleMaps) {
            if (!checkedPaths.contains(map.relativePath)) { allChecked = false; break; }
        }

        if (allChecked) {
            for (MapScanner.GameMap map : visibleMaps) checkedPaths.remove(map.relativePath);
        }
        else {
            for (MapScanner.GameMap map : visibleMaps) checkedPaths.add(map.relativePath);
        }
        updateDeleteBar();
        if (mapPageAdapter != null) mapPageAdapter.notifyDataSetChanged();
    }

    private void confirmDeleteChecked() {
        if (checkedPaths.isEmpty()) {
            AppUtils.showToast(this, R.string.wc3_delete_none);
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle(R.string.wc3_delete_batch_title)
            .setMessage(getString(R.string.wc3_delete_batch_confirm, checkedPaths.size()))
            .setNegativeButton(R.string.wc3_cancel, null)
            .setPositiveButton(R.string.wc3_map_delete, (d, w) -> deleteChecked())
            .show();
    }

    private void deleteChecked() {
        ArrayList<MapScanner.GameMap> targets = new ArrayList<>();
        for (MapScanner.GameMap map : allMaps) {
            if (checkedPaths.contains(map.relativePath)) targets.add(map);
        }

        int deleted = 0;
        for (MapScanner.GameMap map : targets) {
            if (deleteMapFile(map)) deleted++;
        }

        checkedPaths.clear();
        if (deleted > 0) {
            AppUtils.showToast(this, getString(R.string.wc3_delete_batch_done, deleted));
            reloadMaps();
        }
    }

    private void confirmDeleteSingle(MapScanner.GameMap map) {
        new AlertDialog.Builder(this)
            .setTitle(R.string.wc3_map_delete_title)
            .setMessage(getString(R.string.wc3_map_delete_confirm, map.name))
            .setNegativeButton(R.string.wc3_cancel, null)
            .setPositiveButton(R.string.wc3_map_delete, (d, w) -> {
                if (deleteMapFile(map)) {
                    AppUtils.showToast(this, getString(R.string.wc3_map_delete_done, map.name));
                    reloadMaps();
                }
            })
            .show();
    }

    /** 删除单个地图文件，并清掉空掉的父目录。 */
    private boolean deleteMapFile(MapScanner.GameMap map) {
        File file = map.file;
        try {
            if (!file.isFile() || !file.delete()) {
                AppUtils.showToast(this, getString(R.string.wc3_map_delete_failed, map.name));
                return false;
            }
        }
        catch (Exception e) {
            AppUtils.showToast(this, getString(R.string.wc3_map_delete_failed, map.name));
            return false;
        }

        // 立即同步选择，后台重扫尚未结束时也不能保留失效的启动目标。
        maps.removeIf(item -> item.file.equals(file));
        allMaps.removeIf(item -> item.file.equals(file));
        if (selectedMap != null && selectedMap.file.equals(file)) {
            selectedMap = null;
            config.setLastMap("");
        }
        mapLibraryStore.clearSetup(file);
        updateLaunchSubtitle();
        homeMapPanel.setMaps(maps, selectedMap, config.hasGameDir());

        pruneEmptyParents(file.getParentFile());
        return true;
    }

    /** 逐级删掉已空的目录，直到游戏根目录为止。 */
    private void pruneEmptyParents(File dir) {
        File gameDir = config.getGameDir();
        if (dir == null || gameDir == null) return;

        File cur = dir;
        while (cur != null && !cur.equals(gameDir) && cur.getPath().startsWith(gameDir.getPath())) {
            String[] kids = cur.list();
            if (kids == null || kids.length > 0) break;
            File parent = cur.getParentFile();
            if (!cur.delete()) break;
            cur = parent;
        }
    }

    // ================= 地图管理页：树与列表 =================

    /** 文件夹树的一个节点。 */
    private static class TreeNode {
        /** 节点键：来源|子目录；根节点为空串。 */
        final String key;
        final String label;
        final int count;
        /** 层级，0 为根。 */
        final int depth;

        private TreeNode(String key, String label, int count, int depth) {
            this.key = key;
            this.label = label;
            this.count = count;
            this.depth = depth;
        }

        static TreeNode root(String label, int count) {
            return new TreeNode("", label, count, 0);
        }

        static TreeNode folder(String label, String key, int count, int depth) {
            return new TreeNode(key, label, count, depth);
        }
    }

    /** 左侧文件夹树适配器。 */
    private class TreeAdapter extends RecyclerView.Adapter<TreeAdapter.ViewHolder> {
        class ViewHolder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView count;
            final ImageView icon;
            final View indent;

            ViewHolder(View v) {
                super(v);
                name = v.findViewById(R.id.TreeName);
                count = v.findViewById(R.id.TreeCount);
                icon = v.findViewById(R.id.TreeIcon);
                indent = v.findViewById(R.id.TreeIndent);
            }
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.wc3_tree_item, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            TreeNode node = treeNodes.get(position);

            holder.indent.getLayoutParams().width = dp(node.depth * 12);
            holder.name.setText(node.label);
            holder.count.setText(String.valueOf(node.count));

            boolean selected = node.key.isEmpty()
                ? !hasSelectedFolder
                : (hasSelectedFolder && node.key.equals(selectedFolderKey));
            holder.itemView.setSelected(selected);

            int color = selected ? 0xFF8FD0FF : 0xFFC4CCDA;
            holder.name.setTextColor(color);
            holder.icon.setImageTintList(
                android.content.res.ColorStateList.valueOf(selected ? 0xFF8FD0FF : 0xFF66728A));

            holder.itemView.setOnClickListener((v) -> {
                if (node.key.isEmpty()) {
                    hasSelectedFolder = false;
                    selectedFolderKey = "";
                }
                else {
                    hasSelectedFolder = true;
                    selectedFolderKey = node.key;
                }
                rebuildMapsPage();
            });
        }

        @Override
        public int getItemCount() {
            return treeNodes.size();
        }
    }

    /** 右侧地图列表适配器。 */
    private class MapPageAdapter extends RecyclerView.Adapter<MapPageAdapter.ViewHolder> {
        class ViewHolder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView meta;
            final TextView badge;
            final ImageView icon;
            final ImageView delete;
            final CheckBox check;

            ViewHolder(View v) {
                super(v);
                name = v.findViewById(R.id.MapName);
                meta = v.findViewById(R.id.MapMeta);
                badge = v.findViewById(R.id.MapBadge);
                icon = v.findViewById(R.id.MapIcon);
                delete = v.findViewById(R.id.MapDelete);
                check = v.findViewById(R.id.MapCheck);
            }
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.wc3_map_compact_item, parent, false);
            return new ViewHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            MapScanner.GameMap map = visibleMaps.get(position);

            holder.name.setText(map.name);
            holder.meta.setText(formatSize(map.size()));
            holder.badge.setVisibility(map.launchable ? View.GONE : View.VISIBLE);
            holder.icon.setAlpha(map.launchable ? 1f : 0.45f);

            boolean selected = selectedMap != null
                && selectedMap.relativePath.equals(map.relativePath);
            holder.itemView.setSelected(selected);

            holder.check.setVisibility(deleteMode ? View.VISIBLE : View.GONE);
            holder.check.setChecked(checkedPaths.contains(map.relativePath));
            holder.delete.setVisibility(deleteMode ? View.GONE : View.VISIBLE);

            holder.itemView.setOnClickListener((v) -> {
                if (deleteMode) {
                    if (checkedPaths.contains(map.relativePath)) checkedPaths.remove(map.relativePath);
                    else checkedPaths.add(map.relativePath);
                    updateDeleteBar();
                    notifyDataSetChanged();
                    return;
                }
                if (!map.launchable) {
                    AppUtils.showToast(Wc3LauncherActivity.this, R.string.wc3_section_campaign_sub);
                    return;
                }
                toggleMapSelection(map);
            });

            holder.delete.setOnClickListener((v) -> confirmDeleteSingle(map));
        }

        @Override
        public int getItemCount() {
            return visibleMaps.size();
        }
    }

    private int dp(int value) {
        return (int)(value * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ================= 操控管理页 =================

    private void setupControlsPage() {
        profileCountText = findViewById(R.id.ProfileCountText);

        findViewById(R.id.ProfileRefreshButton).setOnClickListener((v) -> loadProfiles());
        findViewById(R.id.ApplyProfileButton).setOnClickListener((v) -> applySelectedProfile());
        findViewById(R.id.EditProfileButton).setOnClickListener((v) -> editSelectedProfile());

        RecyclerView list = findViewById(R.id.ProfileList);
        list.setLayoutManager(new LinearLayoutManager(this));
        profileAdapter = new ProfileAdapter();
        list.setAdapter(profileAdapter);
    }

    /** 从 Winlator 原生方案库读取全部方案。 */
    private void loadProfiles() {
        profiles.clear();
        profiles.add(ProfileInfo.disabled());

        InputControlsManager manager = new InputControlsManager(this);
        manager.loadProfiles(false);
        for (ControlsProfile profile : manager.getProfiles()) {
            ProfileInfo info = ProfileInfo.read(this, profile);
            if (info != null) profiles.add(info);
        }

        profileCountText.setText(getString(R.string.wc3_map_count, profiles.size() - 1));

        int activeId = config.getControlsProfile();
        selectedProfile = null;
        for (ProfileInfo info : profiles) {
            if (info.id == activeId) {
                selectedProfile = info;
                break;
            }
        }
        if (selectedProfile == null) selectedProfile = profiles.get(0);

        profileAdapter.notifyDataSetChanged();
        updateProfileDetail();
        updateQuickCards();
    }

    private void updateProfileDetail() {
        TextView name = findViewById(R.id.DetailName);
        TextView badge = findViewById(R.id.DetailBadge);
        TextView idText = findViewById(R.id.DetailId);
        TextView buttons = findViewById(R.id.DetailButtons);
        TextView sticks = findViewById(R.id.DetailSticks);
        TextView trackpads = findViewById(R.id.DetailTrackpads);
        TextView cursorSpeed = findViewById(R.id.DetailCursorSpeed);
        TextView touchpadMode = findViewById(R.id.DetailTouchpadMode);
        TextView mouseInput = findViewById(R.id.DetailMouseInput);
        View applyButton = findViewById(R.id.ApplyProfileButton);
        View editButton = findViewById(R.id.EditProfileButton);

        ProfileInfo info = selectedProfile;
        if (info == null) {
            name.setText(R.string.wc3_ctrl_none_selected);
            badge.setVisibility(View.GONE);
            idText.setText("");
            buttons.setText("-");
            sticks.setText("-");
            trackpads.setText("-");
            cursorSpeed.setText("-");
            touchpadMode.setText("-");
            mouseInput.setText("-");
            applyButton.setEnabled(false);
            editButton.setEnabled(false);
            return;
        }

        boolean active = info.id == config.getControlsProfile();
        badge.setVisibility(active ? View.VISIBLE : View.GONE);

        if (info.isDisabled()) {
            name.setText(R.string.wc3_ctrl_disabled);
            idText.setText(R.string.wc3_ctrl_disabled_desc);
            buttons.setText("0");
            sticks.setText("0");
            trackpads.setText("0");
            cursorSpeed.setText("-");
            touchpadMode.setText("-");
            mouseInput.setText("-");
            applyButton.setEnabled(!active);
            editButton.setEnabled(false);
            editButton.setAlpha(0.4f);
            return;
        }

        name.setText(info.name);
        idText.setText("#" + info.id + (info.template ? " · Template" : ""));
        buttons.setText(String.valueOf(info.buttons));
        sticks.setText(String.valueOf(info.sticks));
        trackpads.setText(String.valueOf(info.trackpads));
        cursorSpeed.setText(info.cursorSpeedText());

        String[] modes = getResources().getStringArray(R.array.touchpad_mode_entries);
        int mode = info.touchpadMode;
        touchpadMode.setText(mode >= 0 && mode < modes.length ? modes[mode] : String.valueOf(mode));
        mouseInput.setText(info.disableMouseInput
            ? getString(R.string.wc3_ctrl_mouse_off)
            : getString(R.string.wc3_ctrl_mouse_on));

        applyButton.setEnabled(!active);
        editButton.setEnabled(true);
        editButton.setAlpha(1f);
    }

    private void applySelectedProfile() {
        if (selectedProfile == null) return;
        config.setControlsProfile(selectedProfile.id);
        profileAdapter.notifyDataSetChanged();
        updateProfileDetail();
        updateQuickCards();
        AppUtils.showToast(this, getString(R.string.wc3_ctrl_apply_done,
            selectedProfile.isDisabled()
                ? getString(R.string.wc3_ctrl_disabled)
                : selectedProfile.name));
    }

    private void editSelectedProfile() {
        if (selectedProfile == null || selectedProfile.isDisabled()) return;
        Intent intent = new Intent(this, ControlsEditorActivity.class);
        intent.putExtra("profile_id", selectedProfile.id);
        startActivity(intent);
    }

    /** 虚拟按键方案列表适配器。 */
    private class ProfileAdapter extends RecyclerView.Adapter<ProfileAdapter.ViewHolder> {
        class ViewHolder extends RecyclerView.ViewHolder {
            final TextView name;
            final TextView meta;
            final TextView badge;
            final ImageView icon;

            ViewHolder(View itemView) {
                super(itemView);
                name = itemView.findViewById(R.id.ProfileName);
                meta = itemView.findViewById(R.id.ProfileMeta);
                badge = itemView.findViewById(R.id.ProfileBadge);
                icon = itemView.findViewById(R.id.ProfileIcon);
            }
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.wc3_profile_item, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            ProfileInfo info = profiles.get(position);

            if (info.isDisabled()) {
                holder.name.setText(R.string.wc3_ctrl_disabled);
                holder.meta.setText(R.string.wc3_ctrl_disabled_desc);
                holder.icon.setImageResource(R.drawable.wc3_ic_close);
            }
            else {
                holder.name.setText(info.name);
                holder.meta.setText(info.toMeta());
                holder.icon.setImageResource(R.drawable.wc3_ic_gamepad);
            }

            boolean active = info.id == config.getControlsProfile();
            holder.badge.setVisibility(active ? View.VISIBLE : View.GONE);
            holder.itemView.setSelected(selectedProfile != null && selectedProfile.id == info.id);

            holder.itemView.setOnClickListener((v) -> {
                selectedProfile = info;
                notifyDataSetChanged();
                updateProfileDetail();
            });
        }

        @Override
        public int getItemCount() {
            return profiles.size();
        }
    }

    // ================= 启动 =================

    /**
     * 找到目标容器，没有就按启动器预设自动创建。
     *
     * <p>单容器设计：整个启动器只围绕一个名为 WarcraftIII 的容器工作，
     * 后续所有配置调整都落在它上面。
     *
     * <p>创建是异步的（{@code createContainerAsync} 内部解压 container_pattern），
     * 因此以回调返回，不能在主线程同步等待——回调本身也要回到主线程。
     */
    private void ensureContainer(Callback<Container> callback) {
        Container container = LauncherConfig.findTargetContainer(this);
        if (container != null) {
            callback.call(container);
            return;
        }

        LauncherConfig.Preset preset = config.getPreset();
        try {
            JSONObject data = new JSONObject();
            data.put("name", LauncherConfig.CONTAINER_NAME);
            data.put("screenSize", preset.screenSize);
            data.put("screenOrientation", "landscape");
            data.put("graphicsDriver", preset.graphicsDriver);
            data.put("dxwrapper", preset.dxwrapper);
            data.put("box64Preset", preset.box64Preset);

            new ContainerManager(this).createContainerAsync(data, callback);
        }
        catch (Exception e) {
            callback.call(null);
        }
    }

    private void launchGame() {
        if (launching) return;
        if (!requireEnvironment()) return;
        if (!config.hasGameDir()) {
            AppUtils.showToast(this, R.string.wc3_import_game_first);
            return;
        }
        if (!config.hasGameExe()) {
            AppUtils.showToast(this, getString(R.string.wc3_exe_not_found, config.resolveExeName()));
            return;
        }

        // 有对局方案时生成一份改写 war3map.w3i 的副本再进图；原地图文件始终不动。
        final MapScanner.GameMap launchMap = selectedMap;
        if (hasMapSetupDraft(launchMap)) {
            launching = true;
            AppUtils.showToast(this, R.string.wc3_map_setup_patching);
            mapScanExecutor.execute(() -> {
                File patched = null;
                String failure = null;
                try {
                    patched = buildPatchedMap(launchMap);
                }
                catch (Exception e) {
                    failure = e.getMessage() == null ? e.toString() : e.getMessage();
                    android.util.Log.w("Wc3SetupPatch", "patch failed for " + launchMap.name, e);
                }
                final File result = patched;
                final String error = failure;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (result == null) {
                        // 生成失败时明确告知，并让玩家决定是否按原图进。
                        new AlertDialog.Builder(this)
                            .setTitle(R.string.wc3_map_setup_patch_failed_title)
                            .setMessage(getString(R.string.wc3_map_setup_patch_failed_message,
                                launchMap.name, error == null ? "" : error))
                            .setPositiveButton(R.string.wc3_map_launch_original,
                                (dialog, which) -> launchWithMap(launchMap))
                            .setNegativeButton(android.R.string.cancel, (dialog, which) -> launching = false)
                            .setOnCancelListener(dialog -> launching = false)
                            .show();
                        return;
                    }
                    launching = false;
                    launchWithPatchedMap(launchMap, result);
                });
            });
        }
        else launchWithMap(launchMap);
    }

    /** Loads the saved draft and writes a patched copy; returns null when there is nothing to apply. */
    private File buildPatchedMap(MapScanner.GameMap map) throws java.io.IOException {
        File gameDir = config.getGameDir();
        if (gameDir == null || map == null) return null;
        MapMetadata metadata;
        try (MpqArchive archive = new MpqArchive(map.file)) {
            byte[] w3i = archive.readFile("war3map.w3i", W3iParser.MAX_W3I_BYTES);
            if (w3i == null) throw new java.io.IOException("地图缺少 war3map.w3i。");
            byte[] wts = archive.readFile("war3map.wts", W3iParser.MAX_WTS_BYTES);
            metadata = wts == null ? W3iParser.parse(w3i) : W3iParser.parse(w3i, wts);
        }
        MapGameSettings settings = new MapSettingsStore(this).load(map.file, metadata);
        if (!settings.enabled) return null;
        return MapSetupPatcher.createPatchedMap(gameDir, map, settings);
    }

    /** Launches the patched copy while keeping the selection pointed at the original map. */
    private void launchWithPatchedMap(MapScanner.GameMap original, File patched) {
        if (launching) return;
        if (!patched.isFile()) {
            launchWithMap(original);
            return;
        }
        launching = true;
        final File gameDir = config.getGameDir();
        ensureContainer((container) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (container == null) {
                launching = false;
                AppUtils.showToast(this, R.string.wc3_container_not_found);
                return;
            }
            if (gameDir == null || !gameDir.equals(config.getGameDir())) {
                launching = false;
                return;
            }
            startSessionWithFile(container, gameDir, patched, MapSetupPatcher.relativePath(patched));
        }));
    }

    private void launchWithMap(MapScanner.GameMap launchMap) {
        if (launching) return;
        if (launchMap != null && !launchMap.file.isFile()) {
            AppUtils.showToast(this, R.string.wc3_map_launch_missing);
            reloadMaps();
            return;
        }
        launching = true;
        final File gameDir = config.getGameDir();
        ensureContainer((container) -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (container == null) {
                launching = false;
                AppUtils.showToast(this, R.string.wc3_container_not_found);
                return;
            }
            if (gameDir == null || !gameDir.equals(config.getGameDir())) {
                launching = false;
                return;
            }
            startSession(container, gameDir, launchMap);
        }));
    }

    private void startSession(Container container, File gameDir, MapScanner.GameMap launchMap) {
        if (launchMap != null && !isMapLaunchTargetValid(gameDir, launchMap)) {
            launching = false;
            AppUtils.showToast(this, R.string.wc3_map_launch_missing);
            reloadMaps();
            return;
        }
        String exeName = config.resolveExeName();
        File exeFile = new File(gameDir, exeName);
        if (!exeFile.isFile()) exeFile = new File(gameDir, LauncherConfig.WAR3_EXE);

        String execArgs = config.applyFpsUnlock(config.buildExecArgs(launchMap));

        try {
            JSONObject overrides = config.buildOverrides(container);
            android.util.Log.i("Wc3Launcher", "launch exe=" + exeFile.getName()
                + " args=" + execArgs + " overrides=" + overrides);

            Intent intent = new Intent(this, ExternalLaunchActivity.class);
            intent.putExtra("container_id", container.id);
            // 传 unix 绝对路径：ExternalLaunchActivity 会自动把未映射的目录临时挂载为 W:
            intent.putExtra("exe_path", exeFile.getPath());
            if (!execArgs.isEmpty()) intent.putExtra("exec_args", execArgs);
            intent.putExtra("overrides", overrides.toString());
            intent.putExtra("confirm", false);
            intent.putExtra("save", false);
            sessionStarted = true;
            startActivity(intent);
        }
        catch (Exception e) {
            sessionStarted = false;
            launching = false;
            AppUtils.showToast(this, R.string.wc3_launch_failed);
        }
    }

    private static boolean isMapLaunchTargetValid(File gameDir, MapScanner.GameMap map) {
        if (!map.launchable || !map.file.isFile()) return false;
        for (int i = 0; i < map.relativePath.length(); i++) {
            char value = map.relativePath.charAt(i);
            if (value == '"' || Character.isISOControl(value)) return false;
        }
        try {
            File mapsDir = new File(gameDir, MapScanner.MAPS_DIR).getCanonicalFile();
            File expected = new File(mapsDir,
                map.relativePath.replace('\\', File.separatorChar)).getCanonicalFile();
            return expected.equals(map.file.getCanonicalFile())
                && expected.getPath().startsWith(mapsDir.getPath() + File.separator);
        }
        catch (java.io.IOException e) {
            return false;
        }
    }

    /**
     * Starts a session on an already-validated file inside Maps/, used for generated setup copies.
     * The path is re-checked here so a stale or moved file can never reach the game.
     */
    private void startSessionWithFile(Container container, File gameDir, File mapFile,
                                      String relativePath) {
        if (!isPatchedTargetValid(gameDir, mapFile, relativePath)) {
            launching = false;
            AppUtils.showToast(this, R.string.wc3_map_launch_missing);
            return;
        }
        // -loadfile 只有真正的游戏主程序认，必须用它而不是 loader。
        File exeFile = new File(gameDir, config.resolveExeName());

        String execArgs = config.applyFpsUnlock(MapScanner.mapExecArgs(relativePath));
        android.util.Log.i("Wc3SetupPatch", "launching patched map: exe=" + exeFile.getPath()
            + " args=" + execArgs);

        try {
            JSONObject overrides = config.buildOverrides(container);

            Intent intent = new Intent(this, ExternalLaunchActivity.class);
            intent.putExtra("container_id", container.id);
            intent.putExtra("exe_path", exeFile.getPath());
            intent.putExtra("exec_args", execArgs);
            intent.putExtra("overrides", overrides.toString());
            intent.putExtra("confirm", false);
            intent.putExtra("save", false);
            sessionStarted = true;
            startActivity(intent);
        }
        catch (Exception e) {
            sessionStarted = false;
            launching = false;
            AppUtils.showToast(this, R.string.wc3_launch_failed);
        }
    }

    private static boolean isPatchedTargetValid(File gameDir, File mapFile, String relativePath) {
        if (mapFile == null || !mapFile.isFile() || relativePath == null) return false;
        for (int i = 0; i < relativePath.length(); i++) {
            char value = relativePath.charAt(i);
            if (value == '"' || Character.isISOControl(value)) return false;
        }
        try {
            File mapsDir = new File(gameDir, MapScanner.MAPS_DIR).getCanonicalFile();
            File expected = new File(mapsDir,
                relativePath.replace('\\', File.separatorChar)).getCanonicalFile();
            return expected.equals(mapFile.getCanonicalFile())
                && expected.getPath().startsWith(mapsDir.getPath() + File.separator);
        }
        catch (java.io.IOException e) {
            return false;
        }
    }

    @Override
    protected void onDestroy() {
        mapScanGeneration++;
        mapScanExecutor.shutdownNow();
        if (homeMapPanel != null) homeMapPanel.close();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (drawerLayout.isDrawerOpen(findViewById(R.id.DrawerPanel))) {
            drawerLayout.closeDrawers();
        }
        else if (currentPage == PAGE_HOME && homeMapPanel.onBackPressed()) {
            // 先关闭右半屏的设置，再让系统处理退出。
        }
        else if (currentPage != PAGE_HOME) showPage(PAGE_HOME);
        else super.onBackPressed();
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "0 KB";
        if (bytes < 1024 * 1024) return String.format(Locale.ENGLISH, "%d KB", bytes / 1024);
        return String.format(Locale.ENGLISH, "%.1f MB", bytes / (1024f * 1024f));
    }
}
