package com.winlator.wc3;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.ContextThemeWrapper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.winlator.R;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Native, independently scrolling map library and setup draft editor for the home pane. */
public final class Wc3MapPanel extends FrameLayout {
    public interface Listener {
        void onMapSelected(MapScanner.GameMap map);
        void onClearSelection();
        void onImportGame();
        void onImportMaps();
        void onManageMaps();
        void onRefresh();
        void onConfigurationChanged();
    }

    private static final int PANEL = 0xff141a24, INSET = 0xff10151e, LINE = 0xff2a3446;
    private static final int TEXT = 0xffe8ecf4, MUTED = 0xff9aa6ba, DIM = 0xff748299;
    private static final int ICE = 0xff8fd0ff, SELECTED = 0xff14283a, GOLD = 0xffe0b66e;
    private static final int GREEN = 0xff63cba1, CONTROL = 0xff1b2432;
    /** 「计划」项：可选择但 -loadfile 直进地图不会生效，描边用虚线区分。 */
    private static final int PLAN_LINE = 0xff5a4a26, PLAN_TEXT = 0xffe6cf9e, PLAN_FILL = 0xff211b10;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String[] RACES = {"地图默认", "人族", "兽族", "不死族", "暗夜精灵", "随机"};
    /** Row-width labels; the 66dp dropdown cannot fit the full race names. */
    private static final String[] RACE_SHORT = {"默认", "人族", "兽族", "不死", "暗夜", "随机"};
    private static final String[] DIFFICULTIES = {"easy", "normal", "hard"};
    private static final String[] DIFFICULTY_NAMES = {"简单", "中等", "困难"};
    private static final String[] COLOR_NAMES = {"红色", "蓝色", "青色", "紫色", "黄色", "橙色", "绿色", "粉色", "灰色", "浅蓝", "深绿", "棕色"};
    private static final int[] PLAYER_COLORS = {0xffe65050, 0xff487bf2, 0xff28cbb6, 0xffa96ee0,
        0xffedc34d, 0xfff08b42, 0xff60b35e, 0xffdf87bd, 0xff8e9aa8, 0xff63badd, 0xff387d63, 0xff86624a};

    private final Activity activity;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MapLibraryStore libraryStore;
    private final MapSettingsStore settingsStore;
    private final MapMetadataRepository repository = new MapMetadataRepository();
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final ArrayList<Entry> maps = new ArrayList<>();
    private final LruCache<String, Bitmap> previews = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
    };
    private final MapAdapter adapter = new MapAdapter();
    private final int[] tabScroll = new int[3];
    private final TextView[] tabs = new TextView[3];
    private LinearLayout library, setup, chips, content, empty;
    private RecyclerView list;
    private ScrollView contentScroll;
    private HorizontalScrollView categoryScroll;
    private TextView mapCount, searchButton, directoryButton, selectedLabel, configureButton, clearButton;
    private TextView setupTitle, setupMeta, savedStatus, resetButton;
    private Thumbnail setupThumbnail;
    private Entry selected;
    private MapGameSettings settings;
    private String settingsKey = "", category = "全部", directory = "", query = "", saveError = "";
    private boolean hasGame, showingSetup, closed, indexing;
    private int activeTab, selectionGeneration, indexGeneration, contentGeneration;
    private FrameLayout shade;
    private View sheetFocus;
    private AlertDialog dialog;
    private final Runnable filterAfterMetadata = () -> { if (!closed) applyFilters(false); };

    public Wc3MapPanel(Activity activity, Listener listener) {
        super(activity);
        this.activity = activity;
        this.listener = listener;
        libraryStore = new MapLibraryStore(activity);
        settingsStore = new MapSettingsStore(activity);
        setBackground(box(PANEL, LINE, 10));
        setClipToOutline(true);
        setContentDescription("地图选择与对局方案");
        buildLibrary();
        buildSetup();
        setup.setVisibility(GONE);
        refreshCategories();
        applyFilters(false);
        updateLibraryFooter();
    }

    /** Same-file refreshes intentionally preserve the active tab, editor and both scroll positions. */
    public void setMaps(List<MapScanner.GameMap> values, MapScanner.GameMap selectedMap, boolean hasGame) {
        if (closed) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final ArrayList<MapScanner.GameMap> copy = values == null ? new ArrayList<>() : new ArrayList<>(values);
            ui.post(() -> setMaps(copy, selectedMap, hasGame));
            return;
        }
        this.hasGame = hasGame;
        LinkedHashMap<String, Entry> next = new LinkedHashMap<>();
        if (values != null) for (MapScanner.GameMap map : values) {
            if (map == null || map.file == null) continue;
            Entry entry = existingOrNew(map);
            next.put(path(map.file), entry);
        }
        Entry nextSelected = selectedMap == null ? null : next.get(path(selectedMap.file));
        if (selectedMap != null && nextSelected == null) nextSelected = existingOrNew(selectedMap);
        boolean changed = !sameEntry(selected, nextSelected);
        entries.clear();
        entries.putAll(next);
        maps.clear();
        maps.addAll(next.values());
        if (nextSelected != null) entries.put(path(nextSelected.map.file), nextSelected);
        selected = nextSelected;
        if (changed) {
            closeSheet();
            dismissDialog();
            selectionGeneration++;
            settings = null;
            settingsKey = "";
            saveError = "";
            Arrays.fill(tabScroll, 0);
            activeTab = 0;
        }
        if (!directory.isEmpty()) {
            boolean found = false;
            for (Entry entry : maps) if (directory.equals(folder(entry.map))) found = true;
            if (!found) directory = "";
        }
        if (!Arrays.asList("全部", "收藏", "未分类").contains(category)
                && !libraryStore.getCategories().contains(category)) category = "全部";
        refreshCategories();
        applyFilters(false);
        adapter.notifyDataSetChanged();
        updateLibraryFooter();
        if (selected == null && showingSetup) showLibrary();
        else if (showingSetup && changed) prepareSetup();
        else if (showingSetup) updateSetupHeader();
        startSearchIndex();
    }

    /** Opens an externally selected map without feeding the selection callback back to its host. */
    public void showSelectedMap(MapScanner.GameMap map) {
        if (closed || map == null || map.file == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> showSelectedMap(map));
            return;
        }
        Entry entry = existingOrNew(map);
        Entry previous = entries.put(path(map.file), entry);
        if (previous != null && previous != entry) {
            // A changed file must also replace the row instance so pending loads cannot strand it.
            int position = maps.indexOf(previous);
            if (position >= 0) maps.set(position, entry);
            previous.waiters.clear();
            previous.loading = false;
            indexGeneration++;
            indexing = false;
            applyFilters(false);
            startSearchIndex();
        }
        openMap(entry, false);
    }

    public boolean onBackPressed() {
        if (closed) return false;
        if (dialog != null && dialog.isShowing()) { dismissDialog(); return true; }
        if (shade != null) { closeSheet(); return true; }
        if (showingSetup) { showLibrary(); return true; }
        return false;
    }

    public void close() {
        if (closed) return;
        closed = true;
        selectionGeneration++;
        indexGeneration++;
        ui.removeCallbacksAndMessages(null);
        dismissDialog();
        closeSheet();
        repository.close();
        list.setAdapter(null);
        for (Entry entry : entries.values()) entry.waiters.clear();
        entries.clear();
        maps.clear();
        previews.evictAll(); // Repository/view bitmaps can be shared; never recycle them here.
        selected = null;
        settings = null;
    }

    private void buildLibrary() {
        library = column();
        addView(library, new FrameLayout.LayoutParams(MATCH, MATCH));
        LinearLayout header = row();
        header.setPadding(dp(10), 0, dp(4), 0);
        TextView title = label("我的地图", 13, TEXT);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, lp(WRAP, MATCH));
        mapCount = label("", 10, DIM);
        mapCount.setPadding(dp(8), 0, 0, 0);
        header.addView(mapCount, weight(1, MATCH));
        header.addView(button("导入地图", "导入地图文件到游戏 Maps 目录", () -> listener.onImportMaps()), lp(dp(76), MATCH));
        header.addView(button("分类", "管理地图分类", this::showCategoryManager), lp(dp(52), MATCH));
        header.addView(button("⋯", "地图操作：管理全部地图、刷新、导入或更换游戏", this::showLibraryActions), lp(dp(40), MATCH));
        library.addView(header, lp(MATCH, dp(40)));

        categoryScroll = new HorizontalScrollView(activity);
        categoryScroll.setHorizontalScrollBarEnabled(false);
        categoryScroll.setFillViewport(false);
        chips = row();
        chips.setPadding(dp(8), dp(2), dp(8), dp(2));
        categoryScroll.addView(chips, new HorizontalScrollView.LayoutParams(WRAP, MATCH));
        library.addView(categoryScroll, lp(MATCH, dp(44)));

        LinearLayout filters = row();
        filters.setPadding(dp(8), dp(2), dp(8), dp(2));
        searchButton = button("搜索名称 / 作者 / 文件名", "搜索地图", this::showSearch);
        searchButton.setGravity(Gravity.CENTER_VERTICAL);
        searchButton.setTextColor(MUTED);
        filters.addView(searchButton, weight(1, MATCH));
        directoryButton = button("全部目录 ▾", "筛选地图目录", this::showDirectories);
        LinearLayout.LayoutParams folderParams = lp(dp(108), MATCH);
        folderParams.leftMargin = dp(6);
        filters.addView(directoryButton, folderParams);
        library.addView(filters, lp(MATCH, dp(44)));

        FrameLayout listHost = new FrameLayout(activity);
        list = new RecyclerView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        list.setClipToPadding(false);
        list.setPadding(dp(6), 0, dp(6), dp(4));
        list.setContentDescription("地图列表");
        listHost.addView(list, new FrameLayout.LayoutParams(MATCH, MATCH));
        ScrollView emptyScroll = new ScrollView(activity);
        emptyScroll.setFillViewport(true);
        empty = column();
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(12), dp(6), dp(12), dp(6));
        emptyScroll.addView(empty, new ScrollView.LayoutParams(MATCH, WRAP));
        listHost.addView(emptyScroll, new FrameLayout.LayoutParams(MATCH, MATCH));
        emptyScroll.setTag("empty");
        library.addView(listHost, new LinearLayout.LayoutParams(MATCH, 0, 1));

        LinearLayout footer = row();
        footer.setPadding(dp(10), dp(2), dp(4), dp(2));
        footer.setBackground(box(INSET, LINE, 0));
        selectedLabel = label("", 10, MUTED);
        selectedLabel.setMaxLines(2);
        footer.addView(selectedLabel, weight(1, MATCH));
        configureButton = button("配置", "打开已选地图的对局方案", () -> { if (selected != null) openMap(selected, false); });
        clearButton = button("×", "清除地图选择，恢复游戏主菜单", this::clearSelection);
        footer.addView(configureButton, lp(dp(52), MATCH));
        footer.addView(clearButton, lp(dp(40), MATCH));
        library.addView(footer, lp(MATCH, dp(48)));
    }

    private void buildSetup() {
        setup = column();
        addView(setup, new FrameLayout.LayoutParams(MATCH, MATCH));
        LinearLayout header = row();
        header.setPadding(dp(4), dp(3), dp(8), dp(3));
        header.setBackgroundColor(0xff182330);
        header.addView(button("‹", "返回地图库，保留已选地图", this::showLibrary), lp(dp(38), MATCH));
        setupThumbnail = new Thumbnail(44);
        setupThumbnail.setOnClickListener(v -> showPreview(selected));
        setupThumbnail.setFocusable(true);
        setupThumbnail.setContentDescription("放大当前地图预览");
        header.addView(setupThumbnail, lp(dp(44), dp(44)));
        LinearLayout copy = column();
        copy.setGravity(Gravity.CENTER_VERTICAL);
        copy.setPadding(dp(8), 0, 0, 0);
        setupTitle = label("", 13, TEXT);
        setupTitle.setTypeface(null, Typeface.BOLD);
        setupMeta = label("", 10, MUTED);
        copy.addView(setupTitle, lp(MATCH, dp(21)));
        copy.addView(setupMeta, lp(MATCH, dp(17)));
        header.addView(copy, weight(1, MATCH));
        setup.addView(header, lp(MATCH, dp(50)));
        LinearLayout tabBar = row();
        tabBar.setBackground(box(INSET, LINE, 0));
        String[] names = {"玩家与队伍", "地图信息", "高级选项"};
        for (int i = 0; i < names.length; i++) {
            final int tab = i;
            tabs[i] = button(names[i], names[i] + "页签", () -> switchTab(tab));
            tabs[i].setMinHeight(dp(34));
            tabBar.addView(tabs[i], weight(1, MATCH));
        }
        setup.addView(tabBar, lp(MATCH, dp(38)));
        contentScroll = new ScrollView(activity);
        contentScroll.setFillViewport(true);
        contentScroll.setClipToPadding(false);
        content = column();
        content.setPadding(dp(10), dp(5), dp(10), dp(5));
        contentScroll.addView(content, new ScrollView.LayoutParams(MATCH, WRAP));
        setup.addView(contentScroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        LinearLayout footer = row();
        footer.setPadding(dp(10), 0, dp(6), 0);
        footer.setBackground(box(INSET, LINE, 0));
        savedStatus = label("", 10, MUTED);
        savedStatus.setMaxLines(1);
        savedStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(savedStatus, weight(1, MATCH));
        resetButton = button("恢复默认", "清除当前地图的草稿，恢复默认设置", this::confirmReset);
        resetButton.setMinHeight(dp(32));
        footer.addView(resetButton, lp(dp(80), dp(32)));
        setup.addView(footer, lp(MATCH, dp(38)));
    }

    private void refreshCategories() {
        int scroll = categoryScroll.getScrollX();
        chips.removeAllViews();
        ArrayList<String> categories = new ArrayList<>();
        categories.add("全部");
        categories.addAll(libraryStore.getCategories());
        categories.add("收藏");
        categories.add("未分类");
        for (String name : categories) {
            int count = 0;
            for (Entry entry : maps) if (inCategory(entry, name)) count++;
            TextView chip = button(name + " " + count, "分类：" + name + "，" + count + " 张地图", () -> {
                category = name;
                refreshCategories();
                applyFilters(true);
            });
            chip.setSelected(name.equals(category));
            chip.setTextColor(chip.isSelected() ? ICE : MUTED);
            chip.setBackground(touchBackground(chip.isSelected() ? SELECTED : INSET,
                chip.isSelected() ? 0xff356186 : LINE, 6));
            LinearLayout.LayoutParams params = lp(WRAP, MATCH);
            params.rightMargin = dp(6);
            chips.addView(chip, params);
        }
        categoryScroll.scrollTo(scroll, 0);
    }

    private boolean inCategory(Entry entry, String value) {
        if ("全部".equals(value)) return true;
        if ("收藏".equals(value)) return entry.favorite;
        if ("未分类".equals(value)) return entry.category.isEmpty();
        return value.equals(entry.category);
    }

    private void applyFilters(boolean scrollToTop) {
        if (closed) return;
        ArrayList<Entry> filtered = new ArrayList<>();
        String term = query.toLowerCase(Locale.ROOT);
        for (Entry entry : maps) {
            if (!inCategory(entry, category) || (!directory.isEmpty() && !directory.equals(folder(entry.map)))) continue;
            String searchable = title(entry) + "\n" + entry.map.file.getName() + "\n" + entry.map.relativePath;
            if (entry.metadata != null) searchable += "\n" + entry.metadata.author + "\n" + entry.metadata.suggestedPlayers;
            if (term.isEmpty() || searchable.toLowerCase(Locale.ROOT).contains(term)) filtered.add(entry);
        }
        adapter.replace(filtered);
        if (scrollToTop) list.scrollToPosition(0);
        mapCount.setText(filtered.size() + "/" + maps.size() + (indexing ? " · 检索中" : " 张"));
        searchButton.setText(query.isEmpty() ? "搜索名称 / 作者 / 文件名" : "搜索：" + query);
        searchButton.setContentDescription(query.isEmpty() ? "搜索地图名称、作者或文件名" : "当前搜索：" + query + "，点击修改或清空");
        directoryButton.setText(directory.isEmpty() ? "全部目录 ▾" : directory + " ▾");
        directoryButton.setContentDescription("地图目录：" + (directory.isEmpty() ? "全部目录" : directory));
        View emptyHost = (View) empty.getParent();
        boolean noResults = filtered.isEmpty();
        emptyHost.setVisibility(noResults ? VISIBLE : GONE);
        list.setVisibility(noResults ? GONE : VISIBLE);
        if (noResults) {
            empty.removeAllViews();
            String heading = !hasGame ? "尚未导入游戏" : maps.isEmpty() ? "地图库还是空的" : indexing ? "正在检索地图资料…" : "没有符合筛选条件的地图";
            TextView text = label(heading, 12, TEXT);
            text.setGravity(Gravity.CENTER);
            empty.addView(text, lp(MATCH, dp(27)));
            TextView hint = paragraph(!hasGame ? "先导入 Warcraft III，再浏览与配置地图。"
                : maps.isEmpty() ? "可导入 w3x / w3m 地图，或刷新扫描结果。" : "可搜索作者和文件名，或清空分类、目录与搜索。", 10, MUTED);
            hint.setGravity(Gravity.CENTER);
            empty.addView(hint, lp(MATCH, WRAP));
            LinearLayout actions = row();
            actions.setGravity(Gravity.CENTER);
            if (!hasGame) actions.addView(button("导入游戏", "导入游戏", listener::onImportGame), lp(WRAP, dp(40)));
            else if (maps.isEmpty()) {
                actions.addView(button("导入地图", "导入地图", listener::onImportMaps), lp(WRAP, dp(40)));
                actions.addView(button("刷新", "重新扫描地图", this::refreshMaps), lp(WRAP, dp(40)));
            }
            else actions.addView(button("清空筛选", "清空全部地图筛选", () -> {
                category = "全部"; directory = ""; query = "";
                refreshCategories(); startSearchIndex(); applyFilters(true);
            }), lp(WRAP, dp(40)));
            empty.addView(actions, lp(MATCH, dp(44)));
        }
    }

    private void startSearchIndex() {
        final int generation = ++indexGeneration;
        indexing = !query.isEmpty() && !maps.isEmpty();
        if (indexing) indexNext(new ArrayList<>(maps), 0, generation);
        else applyFilters(false);
    }

    private void indexNext(List<Entry> snapshot, int start, int generation) {
        if (closed || generation != indexGeneration) return;
        int index = start;
        while (index < snapshot.size() && snapshot.get(index).complete) index++;
        if (index == snapshot.size()) { indexing = false; applyFilters(false); return; }
        Entry entry = snapshot.get(index);
        final int next = index + 1;
        request(entry, false, () -> ui.post(() -> indexNext(snapshot, next, generation)));
    }

    private void updateLibraryFooter() {
        selectedLabel.setText(selected == null ? "点地图设置对局方案\n未选地图 · 启动后进入游戏主菜单" : "已选：" + title(selected));
        selectedLabel.setContentDescription(selectedLabel.getText());
        configureButton.setVisibility(selected == null ? GONE : VISIBLE);
        clearButton.setVisibility(selected == null ? GONE : VISIBLE);
    }

    private void openMap(Entry entry, boolean notifyHost) {
        if (closed) return;
        entry = existingOrNew(entry.map);
        entries.put(path(entry.map.file), entry);
        if (!entry.map.launchable) {
            toast("战役包需要在游戏内战役菜单中选择。");
            return;
        }
        boolean changed = !sameEntry(selected, entry);
        if (!changed && showingSetup) {
            updateSetupHeader();
            if (notifyHost) listener.onMapSelected(entry.map);
            return;
        }
        closeSheet();
        if (changed) {
            selected = entry;
            settings = null;
            settingsKey = "";
            saveError = "";
            Arrays.fill(tabScroll, 0);
            activeTab = 0;
            selectionGeneration++;
        }
        showingSetup = true;
        library.setVisibility(GONE);
        setup.setVisibility(VISIBLE);
        updateLibraryFooter();
        adapter.notifyDataSetChanged();
        prepareSetup();
        if (notifyHost) listener.onMapSelected(entry.map);
    }

    private void showLibrary() {
        if (closed) return;
        closeSheet();
        tabScroll[activeTab] = contentScroll.getScrollY();
        showingSetup = false;
        setup.setVisibility(GONE);
        library.setVisibility(VISIBLE);
        updateLibraryFooter();
    }

    private void clearSelection() {
        selected = null;
        settings = null;
        settingsKey = "";
        selectionGeneration++;
        showLibrary();
        updateLibraryFooter();
        adapter.notifyDataSetChanged();
        listener.onClearSelection();
    }

    private void prepareSetup() {
        if (selected == null) return;
        // Never read a draft against metadata from a file that was replaced in place.
        if (!fileUnchanged(selected)) {
            refreshedEntry(selected);
            adapter.notifyDataSetChanged();
        }
        final Entry entry = selected;
        final int generation = selectionGeneration;
        if (entry.metadata != null) loadSettings(entry);
        updateSetupHeader();
        renderTab(false);
        if (entry.complete && (!entry.hadPreview || previews.get(entry.key) != null)) return;
        request(entry, true, () -> {
            if (closed || generation != selectionGeneration || selected != entry) return;
            loadSettings(entry);
            updateSetupHeader();
            updateLibraryFooter();
            if (showingSetup) renderTab(true);
        });
    }

    /** Replaces a changed file's row instance and abandons loads bound to the old fingerprint. */
    private Entry refreshedEntry(Entry previous) {
        Entry replacement = new Entry(previous.map);
        int position = maps.indexOf(previous);
        if (position >= 0) maps.set(position, replacement);
        entries.put(path(previous.map.file), replacement);
        if (selected == previous) selected = replacement;
        previous.waiters.clear();
        previous.loading = false;
        previews.remove(previous.key);
        settings = null;
        settingsKey = "";
        selectionGeneration++;
        return replacement;
    }

    private void loadSettings(Entry entry) {
        if (entry.metadata == null || entry.key.equals(settingsKey)) return;
        try {
            settings = settingsStore.load(entry.map.file, entry.metadata);
            if (settings == null) settings = MapGameSettings.defaults(entry.metadata);
            saveError = "";
        }
        catch (RuntimeException error) {
            settings = MapGameSettings.defaults(entry.metadata);
            saveError = "无法读取已存草稿；当前显示地图默认值";
        }
        settingsKey = entry.key;
    }

    private void updateSetupHeader() {
        if (selected == null) return;
        setupTitle.setText(title(selected));
        setupTitle.setContentDescription(title(selected));
        MapMetadata metadata = selected.metadata;
        setupMeta.setText(metadata == null ? (selected.complete ? "资料未能读取 · 可查看文件信息" : "正在读取地图资料…")
            : playableCount(metadata) + " 个玩家位置 · " + (metadata.isMelee() ? "对战地图" : "自定义地图")
                + (metadata.hasFixedForces() ? " · 固定队伍" : ""));
        setupThumbnail.bind(selected);
        updateSavedStatus();
    }

    private void switchTab(int tab) {
        if (activeTab == tab) return;
        closeSheet();
        tabScroll[activeTab] = contentScroll.getScrollY();
        activeTab = tab;
        renderTab(false);
    }

    /** Called on explicit data/edit/tab events only, never from layout or scrolling callbacks. */
    private void renderTab(boolean preserveScroll) {
        if (closed || selected == null) return;
        if (preserveScroll) tabScroll[activeTab] = contentScroll.getScrollY();
        final int generation = ++contentGeneration;
        content.removeAllViews();
        for (int i = 0; i < tabs.length; i++) {
            tabs[i].setSelected(i == activeTab);
            tabs[i].setTextColor(i == activeTab ? ICE : DIM);
            tabs[i].setBackground(touchBackground(i == activeTab ? SELECTED : INSET, Color.TRANSPARENT, 0));
        }
        if (activeTab == 1) renderInfo();
        else if (selected.metadata == null || settings == null) renderUnavailable();
        else if (activeTab == 0) renderPlayers();
        else renderAdvanced();
        updateSavedStatus();
        final int scroll = tabScroll[activeTab];
        contentScroll.post(() -> {
            if (!closed && generation == contentGeneration) contentScroll.scrollTo(0, scroll);
        });
    }

    private void renderUnavailable() {
        boolean loaded = selected.complete;
        addNote(loaded ? "无法读取地图配置资料" : "正在读取地图资料…", loaded ? GOLD : ICE);
        addNote(loaded ? nonempty(selected.error, "地图未提供可解析的玩家资料。")
            : "玩家位置、队伍和种族均以地图内资料为准。", MUTED);
        addNote("资料可用前不生成玩家位置，也不开放对局设置。仍可使用原图启动方式。", DIM);
        if (loaded) content.addView(button("重新读取资料", "重试读取当前地图资料", this::retrySelected), lp(MATCH, dp(40)));
        if (loaded) content.addView(button("查看文件信息", "打开地图信息页", () -> switchTab(1)), lp(MATCH, dp(40)));
    }

    private void renderPlayers() {
        final MapMetadata metadata = selected.metadata;
        String validation = settings.validate(metadata);
        boolean editable = validation == null;
        content.addView(playersToolbar(metadata, editable), lp(MATCH, dp(34)));
        if (!editable) addNote(validation + " 保留地图原始位置供查看，草稿编辑暂不可用。", GOLD);
        if (!standardMelee(metadata)) addNote("自定义规则的 AI 支持情况未知；地图预设电脑与颜色保留。", DIM);
        TreeMap<Integer, List<MapGameSettings.Slot>> groups = new TreeMap<>();
        for (MapMetadata.Player player : metadata.players) {
            if (!playable(player)) continue;
            MapGameSettings.Slot slot = settings.findSlot(player.id);
            if (slot == null) continue;
            List<MapGameSettings.Slot> group = groups.get(slot.team);
            if (group == null) { group = new ArrayList<>(); groups.put(slot.team, group); }
            group.add(slot);
        }
        if (groups.isEmpty()) addNote("地图未提供可配置的玩家位置。", MUTED);
        for (Map.Entry<Integer, List<MapGameSettings.Slot>> group : groups.entrySet()) {
            String groupName = teamName(group.getKey());
            TextView heading = label(groupName + " · " + group.getValue().size() + " 个位置"
                + (metadata.hasFixedForces() ? " · 地图固定" : ""), 10, metadata.hasFixedForces() ? GOLD : ICE);
            heading.setBackground(box(0xff182536, Color.TRANSPARENT, 4));
            heading.setPadding(dp(7), 0, dp(7), 0);
            LinearLayout.LayoutParams headingParams = lp(MATCH, dp(24));
            headingParams.topMargin = dp(4);
            content.addView(heading, headingParams);
            for (MapGameSettings.Slot slot : group.getValue()) addPlayerRow(slot, editable);
        }
    }

    /**
     * Toolbar carrying the "plan only" warning and the batch action.
     *
     * <p>The pane is only about 290dp tall on a 2400x1080 device, so this deliberately shares one
     * row with the grouping hint instead of stacking a full-width notice above it.
     */
    private View playersToolbar(MapMetadata metadata, boolean editable) {
        LinearLayout line = row();
        boolean applies = !metadata.hasFixedForces();
        TextView plan = label(applies ? "启动时写入地图副本" : "地图固定队伍 · 仅作记录", 10,
            applies ? GREEN : PLAN_TEXT);
        plan.setContentDescription(applies
            ? "队伍、种族与玩家类型会在启动时写入地图副本并生效"
            : "该地图固定队伍，设置仅作记录");
        line.addView(plan, lp(WRAP, MATCH));
        TextView why = button("说明", "查看哪些设置会生效、哪些不会", this::showPlanExplanation);
        why.setTextSize(10);
        why.setMinHeight(dp(26));
        why.setMinWidth(WRAP);
        why.setPadding(dp(6), 0, dp(6), 0);
        why.setBackground(touchBackground(applies ? CONTROL : PLAN_FILL,
            applies ? LINE : PLAN_LINE, 5));
        why.setTextColor(applies ? MUTED : PLAN_TEXT);
        line.addView(why, lp(WRAP, dp(26)));
        TextView rules = label(metadata.hasFixedForces() ? "地图固定队伍" : "按队伍分组", 10, MUTED);
        rules.setPadding(dp(8), 0, 0, 0);
        line.addView(rules, weight(1, MATCH));
        if (standardMelee(metadata)) {
            TextView batch = button("批量设电脑", "批量设置电脑草稿，保留本地玩家", this::showBatch);
            batch.setTextSize(10);
            batch.setMinHeight(dp(30));
            batch.setPadding(dp(7), 0, dp(7), 0);
            enable(batch, editable);
            line.addView(batch, lp(WRAP, dp(30)));
        }
        return line;
    }

    private void showPlanExplanation() {
        LinearLayout body = column();
        body.addView(paragraph("普通对战地图会在启动时生成方案副本，将玩家类型、关闭位置、队伍、种族、颜色、生命值让分与可见度写入开局设置。"
            + "原地图文件不会被修改。空位在单机直进中不参加对局。", 11, GREEN), lp(MATCH, WRAP));
        body.addView(paragraph("始终可见：关闭战争迷雾和地形遮罩；地图已探索：显示地形但保留战争迷雾。"
            + "更改设置后需要重新开局。", 11, MUTED), lp(MATCH, WRAP));
        body.addView(paragraph("电脑难度与观察者规则目前仅保存为计划，尚未应用到游戏。其他规则取决于地图是否遵循标准对战初始化。", 11, MUTED), lp(MATCH, WRAP));
        body.addView(paragraph("自定义脚本或固定队伍地图不支持应用方案，请使用原图启动。", 11, MUTED), lp(MATCH, WRAP));
        showSheet("哪些设置会生效", body, true);
    }

    private void addPlayerRow(MapGameSettings.Slot slot, boolean editable) {
        LinearLayout line = row();
        line.setPadding(dp(2), 0, dp(2), 0);
        final int id = slot.id;
        boolean inactive = "closed".equals(slot.controller) || "open".equals(slot.controller);

        View swatch = new View(activity);
        swatch.setBackground(box(PLAYER_COLORS[Math.max(0, Math.min(11, slot.color))], Color.TRANSPARENT, 3));
        swatch.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams swatchParams = lp(dp(10), dp(18));
        swatchParams.rightMargin = dp(7);
        line.addView(swatch, swatchParams);

        LinearLayout who = column();
        TextView name = label((id + 1) + "  " + slot.name, 12, TEXT);
        name.setTypeface(null, Typeface.BOLD);
        who.addView(name, lp(MATCH, dp(19)));
        who.addView(label(slotSubtitle(slot), 9, DIM), lp(MATCH, dp(14)));
        line.addView(who, weight(1, MATCH));

        // Controller and race are written into the map copy, so they are no longer plan-only.
        line.addView(dropdown(controllerLabel(slot), dp(104), false,
            editable && !"human".equals(slot.controller),
            "位置 " + (id + 1) + " 控制者：" + controllerLabel(slot) + "，点击更改玩家类型或电脑难度",
            () -> showController(id)));

        boolean raceLocked = selected.metadata.hasFixedRace() || settings.randomRaces;
        line.addView(dropdown(raceShortName(slot), dp(72), false, editable && !inactive && !raceLocked,
            "位置 " + (id + 1) + " 种族：" + raceName(slot) + (raceLocked ? "，已锁定" : ""),
            () -> showRace(id)));

        boolean teamLocked = selected.metadata.hasFixedForces();
        line.addView(dropdown("队伍 " + (slot.team + 1), dp(68), false, editable && !inactive && !teamLocked,
            "位置 " + (id + 1) + " 队伍：" + teamName(slot.team) + (teamLocked ? "，地图固定" : ""),
            () -> showTeam(id)));

        TextView more = button("⋯", "位置 " + (id + 1) + " 的颜色与生命值让分", () -> showSlotDetails(id));
        more.setTextSize(13);
        more.setMinWidth(dp(30));
        more.setMinHeight(dp(30));
        more.setPadding(0, 0, 0, 0);
        more.setBackground(touchBackground(Color.TRANSPARENT, Color.TRANSPARENT, 6));
        LinearLayout.LayoutParams moreParams = lp(dp(30), dp(30));
        moreParams.leftMargin = dp(2);
        line.addView(more, moreParams);

        if (inactive) line.setAlpha(.5f);
        content.addView(line, lp(MATCH, dp(38)));
    }

    private void renderInfo() {
        MapMetadata metadata = selected.metadata;
        LinearLayout top = row();
        top.setGravity(Gravity.TOP);
        Thumbnail preview = new Thumbnail(88);
        preview.bind(selected);
        preview.setFocusable(true);
        preview.setContentDescription("放大地图预览");
        preview.setOnClickListener(v -> showPreview(selected));
        top.addView(preview, lp(dp(88), dp(88)));
        LinearLayout facts = column();
        facts.setPadding(dp(10), 0, 0, 0);
        fact(facts, "作者", metadata == null ? "尚未读取" : nonempty(metadata.author, "地图未提供"));
        fact(facts, "建议玩家", metadata == null ? "尚未读取" : nonempty(metadata.suggestedPlayers, "地图未提供"));
        fact(facts, "尺寸", metadata == null ? "未知" : metadata.width + " × " + metadata.height);
        fact(facts, "电脑 AI", metadata == null ? "未知，不能由扩展名判断" : standardMelee(metadata)
            ? "标准对战 AI；草稿需游戏内确认" : "自定义 AI 支持情况未知");
        top.addView(facts, weight(1, WRAP));
        content.addView(top, lp(MATCH, WRAP));
        if (metadata != null) {
            fact(content, "地形", tilesetName(metadata.tileset));
            fact(content, "资料格式", "W3I " + metadata.formatVersion + " · 标志 0x" + Integer.toHexString(metadata.flags));
            fact(content, "玩家位置", playableCount(metadata) + " 个可配置 / " + metadata.players.size() + " 个地图记录");
            addNote("地图介绍", ICE);
            addNote(nonempty(metadata.description, "地图没有提供介绍。"), MUTED);
            if (!selected.error.isEmpty()) addNote(selected.error, GOLD);
        }
        else {
            addNote(selected.complete ? nonempty(selected.error, "地图资料不可用。") : "正在读取地图内置资料与预览…", GOLD);
            if (selected.complete) content.addView(button("重试读取", "重试地图资料与缩略图", this::retrySelected), lp(MATCH, dp(40)));
        }
        addNote("文件信息", ICE);
        fact(content, "文件名", selected.map.file.getName());
        fact(content, "大小", fileSize(selected.size));
        fact(content, "目录", folder(selected.map));
        fact(content, "分类", nonempty(selected.category, "未分类"));
        fact(content, "修改时间", selected.modified > 0
            ? android.text.format.DateFormat.format("yyyy-MM-dd HH:mm", selected.modified).toString() : "未知");
        TextView path = paragraph(selected.map.file.getAbsolutePath(), 10, DIM);
        path.setTextIsSelectable(true);
        content.addView(path, lp(MATCH, WRAP));
        content.addView(button("修改分类", "修改当前地图分类", () -> showClassification(selected)), lp(MATCH, dp(40)));
    }

    private void renderAdvanced() {
        MapMetadata metadata = selected.metadata;
        String validation = settings.validate(metadata);
        boolean editable = validation == null;
        if (!editable) addNote(validation + " 草稿编辑暂不可用。", GOLD);
        addNote("对局规则 · 普通对战地图开局应用", ICE);
        addSwitch("锁定队伍", settings.lockTeams, editable && !metadata.hasFixedForces(),
            metadata.hasFixedForces() ? "地图固定队伍，不能解除" : "开局锁定队伍关系", value -> settings.lockTeams = value);
        addSwitch("队友相邻出生", settings.teamsTogether, editable && !metadata.hasFixedForces(),
            metadata.hasFixedForces() ? "出生与队伍由地图规则决定" : "共同队伍 / Teams Together", value -> settings.teamsTogether = value);
        addSwitch("共享单位控制", settings.sharedControl, editable, "允许队友共享单位控制", value -> settings.sharedControl = value);
        addSwitch("随机种族", settings.randomRaces, editable && !metadata.hasFixedRace(),
            metadata.hasFixedRace() ? "地图已锁定种族" : "开启后玩家页显示随机种族，保留各位置的原种族方案", value -> settings.randomRaces = value);
        addSwitch("随机英雄", settings.randomHeroes, editable, "地图脚本可能另有英雄选择规则", value -> settings.randomHeroes = value);
        TextView visibility = button("可见度：" + visibilityName(settings.visibility), "设置开局地图可见度", () -> {
            String[] values = {"default", "explored", "visible", "hidden"};
            showChoices("地图可见度", new String[]{"默认（战争迷雾）", "地图已探索", "始终可见", "隐藏地形"},
                Arrays.asList(values).indexOf(settings.visibility), choice -> change(() -> settings.visibility = values[choice], true));
        });
        enable(visibility, editable);
        content.addView(visibility, lp(MATCH, dp(44)));
        TextView observers = button("观察者（仅计划）：" + observersName(settings.observers), "设置观察者规则草稿", () -> {
            String[] values = {"none", "defeat", "allowed", "referees"};
            showChoices("观察者规则", new String[]{"无观察者", "败北后观察", "允许观察者", "裁判"},
                Arrays.asList(values).indexOf(settings.observers), choice -> change(() -> settings.observers = values[choice], true));
        });
        enable(observers, editable);
        content.addView(observers, lp(MATCH, dp(44)));
        addNote("应用方案后从地图副本开局；始终可见会关闭迷雾与地形遮罩。观察者规则尚未接入，仅保存计划。原图启动不应用这些设置。", DIM);
    }

    private interface BooleanEdit { void set(boolean value); }

    private void addSwitch(String name, boolean checked, boolean editable, String explanation, BooleanEdit edit) {
        LinearLayout line = row();
        line.setPadding(dp(8), dp(4), dp(8), dp(4));
        line.setBackground(box(CONTROL, LINE, 6));
        LinearLayout words = column();
        words.setGravity(Gravity.CENTER_VERTICAL);
        words.addView(label(name + (editable ? "" : " · 已锁定"), 11, TEXT), lp(MATCH, dp(20)));
        words.addView(label(explanation, 9, MUTED), lp(MATCH, dp(17)));
        line.addView(words, weight(1, MATCH));
        Switch control = new Switch(activity);
        control.setChecked(checked);
        control.setEnabled(editable);
        control.setMinWidth(dp(44));
        control.setMinHeight(dp(40));
        control.setContentDescription(name + "。" + explanation);
        control.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ICE, MUTED}));
        control.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xff27638d, 0xff394454}));
        control.setOnCheckedChangeListener((view, value) -> {
            if (!change(() -> edit.set(value), false)) renderTab(true);
        });
        line.addView(control, lp(dp(48), MATCH));
        LinearLayout.LayoutParams params = lp(MATCH, dp(52));
        params.bottomMargin = dp(6);
        content.addView(line, params);
    }

    private void showController(int id) {
        MapGameSettings.Slot slot = currentSlot(id);
        if (slot == null || "human".equals(slot.controller)) return;
        MapMetadata.Player player = originalPlayer(id);
        boolean standard = standardMelee(selected.metadata);
        if (!standard && player != null && player.controller == 2) {
            showChoices("位置 " + (id + 1) + " · 电脑难度计划", DIFFICULTY_NAMES,
                Arrays.asList(DIFFICULTIES).indexOf(slot.difficulty), choice -> change(() -> settings.findSlot(id).difficulty = DIFFICULTIES[choice], true));
            return;
        }
        // Player type takes effect; the difficulty bundled with it does not, so the label says so.
        String[] labels = standard ? new String[]{"电脑 · 简单（难度为计划）", "电脑 · 中等（难度为计划）",
                "电脑 · 困难（难度为计划）", "空位", "关闭位置"}
            : new String[]{"空位", "关闭位置"};
        int chosen = "computer".equals(slot.controller) ? Arrays.asList(DIFFICULTIES).indexOf(slot.difficulty)
            : ("open".equals(slot.controller) ? labels.length - 2 : labels.length - 1);
        showChoices("位置 " + (id + 1) + " · " + (standard ? "玩家类型" : "自定义 AI 未确认"), labels, chosen, choice -> change(() -> {
            MapGameSettings.Slot target = settings.findSlot(id);
            target.controller = choice < labels.length - 2 ? "computer" : choice == labels.length - 2 ? "open" : "closed";
            if ("computer".equals(target.controller)) target.difficulty = DIFFICULTIES[choice];
            if (!"closed".equals(target.controller) && standard && colorUsed(target.color, id)) {
                for (int color = 0; color < 12; color++) if (!colorUsed(color, id)) { target.color = color; break; }
            }
        }, true));
    }

    private void showRace(int id) {
        MapGameSettings.Slot slot = currentSlot(id);
        if (slot == null || selected.metadata.hasFixedRace() || settings.randomRaces) return;
        showChoices("位置 " + (id + 1) + " · 种族", RACES, slot.race,
            choice -> change(() -> settings.findSlot(id).race = choice, true));
    }

    private void showTeam(int id) {
        MapGameSettings.Slot slot = currentSlot(id);
        if (slot == null || selected.metadata.hasFixedForces()) return;
        String[] names = new String[12];
        for (int i = 0; i < names.length; i++) names[i] = "队伍 " + (i + 1);
        showChoices("位置 " + (id + 1) + " · 队伍", names, slot.team,
            choice -> change(() -> settings.findSlot(id).team = choice, true));
    }

    private void showSlotDetails(int id) {
        MapGameSettings.Slot slot = currentSlot(id);
        if (slot == null) return;
        boolean editable = settings.validate(selected.metadata) == null;
        boolean colorLocked = !standardMelee(selected.metadata);
        boolean inactive = "closed".equals(slot.controller) || "open".equals(slot.controller);
        LinearLayout body = column();
        body.addView(paragraph("玩家颜色" + (colorLocked ? " · 地图规则锁定原始颜色" : " · 空位也保留颜色，已占用颜色不可重复"), 10, MUTED), lp(MATCH, WRAP));
        for (int row = 0; row < 2; row++) {
            LinearLayout colors = row();
            for (int col = 0; col < 6; col++) {
                final int color = row * 6 + col;
                boolean used = colorUsed(color, id);
                TextView swatch = button(slot.color == color ? "✓" : "", COLOR_NAMES[color]
                    + (slot.color == color ? "，当前颜色" : used ? "，已占用" : ""), () -> {
                    if (change(() -> settings.findSlot(id).color = color, true)) showSlotDetails(id);
                });
                swatch.setTextColor(TEXT);
                swatch.setBackground(touchBackground(PLAYER_COLORS[color], slot.color == color ? TEXT : PANEL, 6));
                enable(swatch, editable && !inactive && !colorLocked && (!used || "closed".equals(slot.controller)));
                LinearLayout.LayoutParams params = weight(1, dp(40));
                params.setMargins(dp(2), dp(4), dp(2), dp(3));
                colors.addView(swatch, params);
            }
            body.addView(colors, lp(MATCH, dp(47)));
        }
        TextView handicap = button("生命值让分：" + slot.handicap + "%", "位置 " + (id + 1) + " 开局生命值让分", () -> {
            String[] values = {"100%", "90%", "80%", "70%", "60%", "50%"};
            showChoices("位置 " + (id + 1) + " · 生命值让分", values, (100 - slot.handicap) / 10, choice -> {
                if (change(() -> settings.findSlot(id).handicap = 100 - choice * 10, true)) showSlotDetails(id);
            });
        });
        enable(handicap, editable && !inactive);
        body.addView(handicap, lp(MATCH, dp(44)));
        MapMetadata.Player original = originalPlayer(id);
        body.addView(paragraph("原始位置编号：" + id + (original != null && original.fixedStartPosition ? " · 出生位置固定" : "")
            + "\n让分表示单位生命值比例，不等于电脑难度；普通对战地图开局时应用。", 10, DIM), lp(MATCH, WRAP));
        if (original != null && !standardMelee(selected.metadata) && original.controller == 2) {
            body.addView(paragraph("地图预设电脑：保留玩家类型，实际 AI 行为由地图脚本决定。", 10, GOLD), lp(MATCH, WRAP));
        }
        showSheet("位置 " + (id + 1) + " · " + slot.name, body, true);
    }

    private void showBatch() {
        if (selected == null || !standardMelee(selected.metadata) || settings == null) return;
        showChoices("电脑难度计划 · 保留本地玩家与关闭位置", DIFFICULTY_NAMES, -1, choice -> change(() -> {
            for (MapGameSettings.Slot slot : settings.slots) {
                if ("human".equals(slot.controller) || "closed".equals(slot.controller)) continue;
                slot.controller = "computer";
                slot.difficulty = DIFFICULTIES[choice];
            }
        }, true));
    }

    private boolean change(Runnable edit, boolean redraw) {
        if (closed || selected == null || selected.metadata == null || settings == null) return false;
        if (!fileUnchanged(selected)) { toast("地图文件已改变，请刷新后重新配置。"); return false; }
        MapGameSettings previous = copySettings(settings);
        try {
            edit.run();
            settings.enabled = true;
            String problem = settings.validate(selected.metadata);
            if (problem != null) {
                settings = previous;
                toast(problem);
                return false;
            }
            settingsStore.save(selected.map.file, settings);
            saveError = "";
        }
        catch (RuntimeException error) {
            settings = previous;
            saveError = "草稿保存失败，请重试";
            updateSavedStatus();
            toast(saveError);
            return false;
        }
        updateSavedStatus();
        if (redraw) renderTab(true);
        listener.onConfigurationChanged();
        return true;
    }

    private void updateSavedStatus() {
        if (savedStatus == null) return;
        String text;
        int color = MUTED;
        if (!saveError.isEmpty()) { text = saveError; color = GOLD; }
        else if (settings == null) text = selected != null && selected.complete ? "资料不可用 · 未启用草稿" : "正在读取地图默认设置…";
        else if (settings.enabled) {
            boolean applies = !selected.metadata.hasFixedForces();
            text = (applies ? "启动时写入地图副本 · " : "地图固定队伍 · 仅作记录 · ")
                + settings.humanCount() + " 玩家 · " + settings.computerCount() + " 电脑 · "
                + settings.openCount() + " 空位";
            color = applies ? GREEN : GOLD;
        }
        else text = "地图默认 · 更改后自动保存为对局方案";
        savedStatus.setText(text);
        savedStatus.setTextColor(color);
        enable(resetButton, selected != null);
    }

    private void confirmReset() {
        if (selected == null) return;
        final Entry entry = selected;
        LinearLayout body = column();
        body.addView(paragraph("清除「" + title(entry) + "」的对局方案，恢复地图默认设置。地图文件、分类和收藏保持原样。", 12, MUTED), lp(MATCH, WRAP));
        body.addView(button("清除草稿并恢复默认", "确认清除当前地图草稿", () -> {
            if (selected != entry) return;
            try {
                settingsStore.clear(entry.map.file);
                settings = entry.metadata == null ? null : MapGameSettings.defaults(entry.metadata);
                settingsKey = entry.metadata == null ? "" : entry.key;
                saveError = "";
                closeSheet();
                renderTab(true);
                listener.onConfigurationChanged();
            }
            catch (RuntimeException error) { toast("未能清除草稿，请重试。"); }
        }), lp(MATCH, dp(44)));
        showSheet("恢复地图默认", body, true);
    }

    private void retrySelected() {
        if (selected == null) return;
        Entry previous = selected;
        if (!fileUnchanged(previous)) {
            refreshedEntry(previous);
            applyFilters(false);
        }
        selected.complete = false;
        selected.error = "";
        selected.metadata = null;
        selected.hadPreview = false;
        previews.remove(selected.key);
        settings = null;
        settingsKey = "";
        prepareSetup();
    }

    private void showLibraryActions() {
        // 导入地图已提到面板头，这里只留低频操作。
        showChoices("地图库操作", new String[]{"管理全部地图", "刷新地图", "导入 / 更换游戏", "新建分类"}, -1, choice -> {
            if (choice == 0) listener.onManageMaps();
            else if (choice == 1) refreshMaps();
            else if (choice == 2) listener.onImportGame();
            else newCategory(null);
        });
    }

    private void refreshMaps() {
        for (Entry entry : entries.values()) if (entry.complete && entry.metadata == null) entry.complete = false;
        if (showingSetup && selected != null && selected.metadata == null) prepareSetup();
        adapter.notifyDataSetChanged();
        listener.onRefresh();
    }

    private void showDirectories() {
        ArrayList<String> folders = new ArrayList<>();
        folders.add("");
        for (Entry entry : maps) if (!folders.contains(folder(entry.map))) folders.add(folder(entry.map));
        String[] names = new String[folders.size()];
        for (int i = 0; i < names.length; i++) names[i] = i == 0 ? "全部目录" : folders.get(i);
        showChoices("地图目录", names, folders.indexOf(directory), choice -> {
            directory = folders.get(choice);
            applyFilters(true);
        });
    }

    private void showSearch() {
        showTextDialog("搜索地图", "名称、作者或文件名", query, 120, "搜索", value -> {
            query = value.trim();
            applyFilters(true);
            startSearchIndex();
            return null;
        }, () -> {
            query = "";
            startSearchIndex();
            applyFilters(true);
        });
    }

    private void showCategoryManager() {
        LinearLayout body = column();
        body.addView(paragraph("分类独立于地图目录。长按地图或点行末更多，即可为单张地图归类。", 11, MUTED), lp(MATCH, WRAP));
        body.addView(button("新建分类", "创建自定义地图分类", () -> { closeSheet(); newCategory(null); }), lp(MATCH, dp(44)));
        for (String value : libraryStore.getCategories()) {
            body.addView(button(value, "筛选分类：" + value, () -> {
                category = value; closeSheet(); refreshCategories(); applyFilters(true);
            }), lp(MATCH, dp(40)));
        }
        showSheet("地图分类", body, true);
    }

    private void showClassification(Entry entry) {
        if (entry == null) return;
        ArrayList<String> names = new ArrayList<>();
        names.add("未分类");
        names.addAll(libraryStore.getCategories());
        names.add("新建分类…");
        showChoices("归类：" + title(entry), names.toArray(new String[0]), entry.category.isEmpty() ? 0 : names.indexOf(entry.category), choice -> {
            if (choice == names.size() - 1) newCategory(entry);
            else assignCategory(entry, choice == 0 ? "" : names.get(choice));
        });
    }

    private void assignCategory(Entry entry, String category) {
        libraryStore.setCategory(entry.map.file, category);
        entry.category = category;
        refreshCategories();
        applyFilters(false);
        adapter.notifyDataSetChanged();
        if (selected == entry && showingSetup && activeTab == 1) renderTab(true);
    }

    private void newCategory(Entry target) {
        showTextDialog("新建分类", "例如：塔防、常玩 RPG（最多 20 字）", "", 20, target == null ? "创建" : "创建并归类", value -> {
            String name = value.trim();
            if (!libraryStore.addCategory(name)) return "分类名为空、已存在、为保留名称或数量已达上限。";
            if (target != null) assignCategory(target, name);
            else refreshCategories();
            return null;
        }, null);
    }

    private void toggleFavorite(Entry entry) {
        entry.favorite = !entry.favorite;
        libraryStore.setFavorite(entry.map.file, entry.favorite);
        refreshCategories();
        applyFilters(false);
        int position = adapter.visible.indexOf(entry);
        if (position >= 0) adapter.notifyItemChanged(position);
    }

    private void showMapActions(Entry entry) {
        showChoices(title(entry), new String[]{"打开对局方案", entry.favorite ? "取消收藏" : "收藏地图", "修改分类", "放大预览", "查看文件信息"}, -1, choice -> {
            if (choice == 0) openMap(entry, true);
            else if (choice == 1) toggleFavorite(entry);
            else if (choice == 2) showClassification(entry);
            else if (choice == 3) showPreview(entry);
            else {
                if (entry.map.launchable) { openMap(entry, true); switchTab(1); }
                else {
                    LinearLayout body = column();
                    body.addView(paragraph(entry.map.file.getAbsolutePath() + "\n" + fileSize(entry.size)
                        + "\n战役包需要从游戏内菜单选择。", 11, MUTED), lp(MATCH, WRAP));
                    showSheet("文件信息", body, true);
                }
            }
        });
    }

    private interface Choice { void select(int index); }

    private void showChoices(String title, String[] values, int chosen, Choice callback) {
        LinearLayout body = column();
        for (int i = 0; i < values.length; i++) {
            final int index = i;
            TextView option = button((i == chosen ? "✓  " : "") + values[i], values[i]
                + (i == chosen ? "，已选择" : ""), () -> { closeSheet(); callback.select(index); });
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setTextColor(i == chosen ? ICE : TEXT);
            option.setSelected(i == chosen);
            LinearLayout.LayoutParams params = lp(MATCH, dp(44));
            params.bottomMargin = dp(4);
            body.addView(option, params);
        }
        showSheet(title, body, true);
    }

    /** The modal sheet is confined to this half-pane, leaving the launch area visible. */
    private void showSheet(String title, View body, boolean scrollable) {
        closeSheet();
        if (closed) return;
        sheetFocus = activity.getCurrentFocus();
        shade = new FrameLayout(activity);
        shade.setBackgroundColor(0xc0090d17);
        shade.setClickable(true);
        shade.setOnClickListener(v -> closeSheet());
        LinearLayout card = column();
        card.setClickable(true);
        card.setBackground(box(0xff182230, 0xff455775, 9));
        card.setElevation(dp(6));
        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(MATCH, MATCH, Gravity.BOTTOM);
        cardParams.setMargins(dp(7), dp(7), dp(7), dp(7));
        shade.addView(card, cardParams);
        LinearLayout header = row();
        header.setPadding(dp(10), 0, dp(2), 0);
        TextView heading = label(title, 12, TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setContentDescription(title);
        header.addView(heading, weight(1, MATCH));
        TextView close = button("×", "关闭面板", this::closeSheet);
        header.addView(close, lp(dp(40), MATCH));
        card.addView(header, lp(MATCH, dp(44)));
        if (scrollable) {
            ScrollView scroll = new ScrollView(activity);
            scroll.setFillViewport(false);
            scroll.setPadding(dp(10), dp(5), dp(10), dp(5));
            scroll.setClipToPadding(false);
            scroll.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
            card.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
        }
        else card.addView(body, new LinearLayout.LayoutParams(MATCH, 0, 1));
        TextView done = button("完成", "关闭面板，保留已保存的草稿", this::closeSheet);
        done.setBackground(touchBackground(0xff1d5a8c, 0xff427da8, 0));
        card.addView(done, lp(MATCH, dp(40)));
        library.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setup.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(shade, new FrameLayout.LayoutParams(MATCH, MATCH));
        close.requestFocus();
        shade.announceForAccessibility(title);
    }

    private void closeSheet() {
        if (shade == null) return;
        removeView(shade);
        shade = null;
        library.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        setup.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        if (sheetFocus != null && sheetFocus.isAttachedToWindow()) sheetFocus.requestFocus();
        sheetFocus = null;
    }

    private interface TextCommit { String commit(String value); }

    private void showTextDialog(String title, String hint, String initial, int limit, String accept, TextCommit commit, Runnable clear) {
        closeSheet();
        dismissDialog();
        Context themed = new ContextThemeWrapper(activity, android.R.style.Theme_Material_Dialog_Alert);
        EditText input = new EditText(themed);
        input.setTextColor(TEXT);
        input.setHintTextColor(DIM);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_SEARCH);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        input.setHint(hint);
        input.setText(initial);
        input.setSelectAllOnFocus(true);
        input.setMinHeight(dp(48));
        input.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout wrap = new LinearLayout(themed);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(8), dp(16), dp(8));
        wrap.addView(input, lp(MATCH, WRAP));
        AlertDialog.Builder builder = new AlertDialog.Builder(themed).setTitle(title).setView(wrap)
            .setNegativeButton("取消", null).setPositiveButton(accept, null);
        if (clear != null) builder.setNeutralButton("清空搜索", (d, w) -> clear.run());
        final AlertDialog current = builder.create();
        dialog = current;
        Runnable submit = () -> {
            String problem = commit.commit(input.getText().toString());
            if (problem == null) current.dismiss();
            else input.setError(problem);
        };
        current.setOnShowListener(d -> {
            current.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> submit.run());
            input.requestFocus();
        });
        current.setOnDismissListener(d -> { if (dialog == current) dialog = null; });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) { submit.run(); return true; }
            return false;
        });
        Window window = current.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.setBackgroundDrawable(box(PANEL, LINE, 10));
        }
        current.show();
        if (window != null) {
            // Keep the input dialog inside this half-screen pane instead of centering over the launcher.
            int panelWidth = getWidth() > 0 ? getWidth() : activity.getResources().getDisplayMetrics().widthPixels / 2;
            WindowManager.LayoutParams attributes = window.getAttributes();
            attributes.gravity = Gravity.TOP | Gravity.END;
            attributes.x = dp(8);
            attributes.y = dp(8);
            window.setAttributes(attributes);
            window.setLayout(Math.max(dp(240), panelWidth - dp(16)), WRAP);
        }
    }

    private void dismissDialog() {
        if (dialog == null) return;
        AlertDialog current = dialog;
        dialog = null;
        current.dismiss();
    }

    private void showPreview(Entry entry) {
        if (entry == null) return;
        Bitmap bitmap = fileUnchanged(entry) ? previews.get(entry.key) : null;
        if (bitmap != null) { showPreviewBitmap(entry, bitmap); return; }
        LinearLayout body = column();
        TextView status = paragraph(entry.complete && !entry.hadPreview ? "地图未提供可读取的预览图。" : "正在读取内置预览图…", 12, MUTED);
        body.addView(status, lp(MATCH, WRAP));
        showSheet(title(entry) + " · 预览", body, true);
        final FrameLayout originalSheet = shade;
        request(entry, true, () -> {
            if (closed || shade != originalSheet) return;
            Bitmap preview = previews.get(entry.key);
            if (preview != null) showPreviewBitmap(entry, preview);
            else status.setText("地图未提供可读取的预览图。" + (entry.error.isEmpty() ? "" : "\n" + entry.error));
        });
    }

    private void showPreviewBitmap(Entry entry, Bitmap bitmap) {
        LinearLayout body = column();
        ZoomPreview image = new ZoomPreview(bitmap);
        image.setContentDescription(title(entry) + " 内置预览。可双指缩放或双击，放大后可拖动。");
        body.addView(image, new LinearLayout.LayoutParams(MATCH, 0, 1));
        TextView hint = label("双指缩放 / 双击 · 放大后拖动查看", 10, MUTED);
        hint.setGravity(Gravity.CENTER);
        body.addView(hint, lp(MATCH, dp(24)));
        showSheet(title(entry) + " · 内置预览", body, false);
    }

    private Entry existingOrNew(MapScanner.GameMap map) {
        Entry existing = entries.get(path(map.file));
        if (existing != null && fileUnchanged(existing)) {
            existing.map = map;
            existing.category = nonempty(libraryStore.getCategory(map.file), "");
            existing.favorite = libraryStore.isFavorite(map.file);
            return existing;
        }
        return new Entry(map);
    }

    private final class Entry {
        MapScanner.GameMap map;
        final long size, modified;
        final String key;
        String category, error = "";
        boolean favorite, loading, complete, hadPreview;
        int requestToken;
        MapMetadata metadata;
        final ArrayList<Runnable> waiters = new ArrayList<>();
        Entry(MapScanner.GameMap map) {
            this.map = map;
            size = map.file.length();
            modified = map.file.lastModified();
            key = path(map.file) + '\u0000' + size + ':' + modified;
            category = nonempty(libraryStore.getCategory(map.file), "");
            favorite = libraryStore.isFavorite(map.file);
        }
    }

    private void request(Entry entry, boolean wantPreview, Runnable done) {
        if (closed) return;
        if (entry.complete && !fileUnchanged(entry)) {
            entry.complete = false;
            entry.metadata = null;
            entry.hadPreview = false;
            entry.error = "";
            previews.remove(entry.key);
        }
        if (entry.complete && (!wantPreview || !entry.hadPreview || previews.get(entry.key) != null)) { done.run(); return; }
        entry.waiters.add(done);
        if (entry.loading) return;
        entry.loading = true;
        final int token = ++entry.requestToken;
        repository.load(entry.map.file, result -> ui.post(() -> {
            if (closed || token != entry.requestToken || entries.get(path(entry.map.file)) != entry) return;
            entry.loading = false;
            entry.complete = true;
            if (!fileUnchanged(entry)) {
                entry.metadata = null;
                entry.hadPreview = false;
                entry.error = "地图文件已改变，请刷新或重试读取资料。";
            }
            else {
                entry.metadata = result == null ? null : result.metadata;
                entry.error = result == null ? "地图资料读取失败。" : nonempty(result.error, "");
                entry.hadPreview = result != null && result.preview != null;
                if (entry.hadPreview) previews.put(entry.key, result.preview);
            }
            ArrayList<Runnable> waiting = new ArrayList<>(entry.waiters);
            entry.waiters.clear();
            for (Runnable callback : waiting) {
                if (closed) break;
                callback.run();
            }
            if (!query.isEmpty()) {
                ui.removeCallbacks(filterAfterMetadata);
                ui.postDelayed(filterAfterMetadata, 100);
            }
        }));
    }

    private final class MapAdapter extends RecyclerView.Adapter<MapHolder> {
        private final ArrayList<Entry> visible = new ArrayList<>();
        void replace(List<Entry> next) {
            ArrayList<Entry> before = new ArrayList<>(visible);
            DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
                @Override public int getOldListSize() { return before.size(); }
                @Override public int getNewListSize() { return next.size(); }
                @Override public boolean areItemsTheSame(int oldPosition, int newPosition) {
                    return path(before.get(oldPosition).map.file).equals(path(next.get(newPosition).map.file));
                }
                @Override public boolean areContentsTheSame(int oldPosition, int newPosition) {
                    return before.get(oldPosition) == next.get(newPosition);
                }
            });
            visible.clear();
            visible.addAll(next);
            diff.dispatchUpdatesTo(this);
        }
        @NonNull @Override public MapHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) { return new MapHolder(); }
        @Override public void onBindViewHolder(@NonNull MapHolder holder, int position) { holder.bind(visible.get(position)); }
        @Override public int getItemCount() { return visible.size(); }
        @Override public void onViewRecycled(@NonNull MapHolder holder) {
            holder.token++;
            holder.entry = null;
            holder.thumbnail.image.setImageDrawable(null);
            super.onViewRecycled(holder);
        }
    }

    private final class MapHolder extends RecyclerView.ViewHolder {
        final LinearLayout root, open;
        final Thumbnail thumbnail;
        final TextView title, metadata, favorite;
        Entry entry;
        int token;
        MapHolder() {
            super(new LinearLayout(activity));
            root = (LinearLayout) itemView;
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(MATCH, dp(64));
            params.bottomMargin = dp(3);
            root.setLayoutParams(params);
            open = row();
            open.setPadding(dp(5), dp(3), dp(3), dp(3));
            open.setBackground(touchBackground(Color.TRANSPARENT, Color.TRANSPARENT, 6));
            open.setFocusable(true);
            open.setClickable(true);
            open.setOnClickListener(v -> { if (entry != null) openMap(entry, true); });
            open.setOnLongClickListener(v -> { if (entry != null) showMapActions(entry); return true; });
            thumbnail = new Thumbnail(42);
            thumbnail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            open.addView(thumbnail, lp(dp(42), dp(42)));
            LinearLayout copy = column();
            copy.setGravity(Gravity.CENTER_VERTICAL);
            copy.setPadding(dp(7), 0, 0, 0);
            title = label("", 12, TEXT);
            metadata = label("", 9, DIM);
            metadata.setMaxLines(2);
            copy.addView(title, lp(MATCH, dp(21)));
            copy.addView(metadata, lp(MATCH, dp(30)));
            open.addView(copy, weight(1, MATCH));
            root.addView(open, weight(1, MATCH));
            favorite = button("☆", "收藏地图", () -> { if (entry != null) toggleFavorite(entry); });
            favorite.setTextSize(20);
            favorite.setBackground(touchBackground(Color.TRANSPARENT, Color.TRANSPARENT, 6));
            root.addView(favorite, lp(dp(40), dp(44)));
            TextView more = button("⋯", "地图分类与更多操作", () -> { if (entry != null) showMapActions(entry); });
            more.setBackground(touchBackground(Color.TRANSPARENT, Color.TRANSPARENT, 6));
            root.addView(more, lp(dp(40), dp(44)));
        }
        void bind(Entry value) {
            entry = value;
            final int binding = ++token;
            update(); // Clear/set the thumbnail immediately before any asynchronous work.
            request(value, true, () -> {
                if (!closed && entry == value && binding == token) update();
            });
        }
        void update() {
            if (entry == null) return;
            title.setText(Wc3MapPanel.this.title(entry));
            String facts = entry.metadata == null ? (entry.complete ? "资料不可用" : "读取资料中…")
                : playableCount(entry.metadata) + " 个位置 · " + nonempty(entry.metadata.author, "作者未提供");
            metadata.setText(facts + "\n" + nonempty(entry.category, "未分类") + " · " + fileSize(entry.size) + " · " + entry.map.file.getName());
            open.setContentDescription("选择地图 " + title.getText() + "。" + metadata.getText());
            boolean chosen = sameEntry(selected, entry);
            root.setSelected(chosen);
            root.setBackground(box(chosen ? SELECTED : PANEL, chosen ? 0xff345f83 : Color.TRANSPARENT, 7));
            favorite.setText(entry.favorite ? "★" : "☆");
            favorite.setTextColor(entry.favorite ? GOLD : DIM);
            favorite.setSelected(entry.favorite);
            favorite.setContentDescription((entry.favorite ? "取消收藏 " : "收藏 ") + title.getText());
            thumbnail.bind(entry);
        }
    }

    private final class Thumbnail extends FrameLayout {
        final ImageView image;
        final TextView placeholder;
        String boundKey = "";
        Thumbnail(int size) {
            super(activity);
            setBackground(box(0xff1a2636, 0xff405267, 6));
            setClipToOutline(true);
            image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(image, new FrameLayout.LayoutParams(MATCH, MATCH));
            placeholder = label("无预览", size < 50 ? 8 : 10, MUTED);
            placeholder.setGravity(Gravity.CENTER);
            placeholder.setMaxLines(2);
            placeholder.setPadding(dp(2), 0, dp(2), 0);
            addView(placeholder, new FrameLayout.LayoutParams(MATCH, MATCH));
        }
        void bind(Entry entry) {
            Bitmap bitmap = previews.get(entry.key);
            // A visible view can retain a shared bitmap even after its cache entry is evicted.
            if (bitmap == null && entry.hadPreview && entry.key.equals(boundKey) && image.getDrawable() != null) return;
            boundKey = entry.key;
            image.setImageBitmap(bitmap);
            placeholder.setVisibility(bitmap == null ? VISIBLE : GONE);
            placeholder.setText(entry.complete ? "无预览" : "读取中");
        }
    }

    private final class ZoomPreview extends androidx.appcompat.widget.AppCompatImageView {
        private final Matrix transform = new Matrix();
        private final Bitmap bitmap;
        private final ScaleGestureDetector scaling;
        private final GestureDetector gestures;
        private float baseScale = 1, zoom = 1, lastX, lastY;
        ZoomPreview(Bitmap bitmap) {
            super(activity);
            this.bitmap = bitmap;
            setScaleType(ImageView.ScaleType.MATRIX);
            setImageBitmap(bitmap);
            setBackgroundColor(INSET);
            setFocusable(true);
            setClickable(true);
            scaling = new ScaleGestureDetector(activity, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    float next = Math.max(1, Math.min(6, zoom * detector.getScaleFactor()));
                    transform.postScale(next / zoom, next / zoom, detector.getFocusX(), detector.getFocusY());
                    zoom = next;
                    constrain();
                    return true;
                }
            });
            gestures = new GestureDetector(activity, new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent event) { return true; }
                @Override public boolean onSingleTapConfirmed(MotionEvent event) { performClick(); return true; }
                @Override public boolean onDoubleTap(MotionEvent event) {
                    if (zoom > 1.1f) fit();
                    else { zoom = 2.5f; transform.postScale(zoom, zoom, event.getX(), event.getY()); constrain(); }
                    return true;
                }
            });
        }
        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            fit();
        }
        private void fit() {
            if (getWidth() <= 0 || getHeight() <= 0) return;
            baseScale = Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
            zoom = 1;
            transform.reset();
            transform.postScale(baseScale, baseScale);
            transform.postTranslate((getWidth() - bitmap.getWidth() * baseScale) / 2, (getHeight() - bitmap.getHeight() * baseScale) / 2);
            setImageMatrix(transform);
        }
        private void constrain() {
            float[] values = new float[9];
            transform.getValues(values);
            float width = bitmap.getWidth() * baseScale * zoom, height = bitmap.getHeight() * baseScale * zoom;
            float x = values[Matrix.MTRANS_X], y = values[Matrix.MTRANS_Y];
            float targetX = width <= getWidth() ? (getWidth() - width) / 2 : Math.max(getWidth() - width, Math.min(0, x));
            float targetY = height <= getHeight() ? (getHeight() - height) / 2 : Math.max(getHeight() - height, Math.min(0, y));
            transform.postTranslate(targetX - x, targetY - y);
            setImageMatrix(transform);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            getParent().requestDisallowInterceptTouchEvent(true);
            scaling.onTouchEvent(event);
            gestures.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !scaling.isInProgress() && event.getPointerCount() == 1 && zoom > 1) {
                transform.postTranslate(event.getX() - lastX, event.getY() - lastY);
                constrain();
            }
            lastX = event.getX();
            lastY = event.getY();
            return true;
        }
        @Override public boolean performClick() { super.performClick(); return true; }
    }

    private MapGameSettings.Slot currentSlot(int id) { return settings == null ? null : settings.findSlot(id); }
    private MapMetadata.Player originalPlayer(int id) {
        if (selected != null && selected.metadata != null) for (MapMetadata.Player player : selected.metadata.players) if (player.id == id) return player;
        return null;
    }
    private boolean colorUsed(int color, int except) {
        for (MapGameSettings.Slot slot : settings.slots) if (slot.id != except && !"closed".equals(slot.controller) && slot.color == color) return true;
        return false;
    }
    private String teamName(int team) {
        if (selected != null && selected.metadata != null && selected.metadata.hasFixedForces()
                && team >= 0 && team < selected.metadata.forces.size()) {
            return nonempty(selected.metadata.forces.get(team).name, "队伍 " + (team + 1));
        }
        return "队伍 " + (team + 1);
    }
    private String raceName(MapGameSettings.Slot slot) {
        if (settings.randomRaces) return "随机";
        MapMetadata.Player player = originalPlayer(slot.id);
        if (selected.metadata.hasFixedRace() && player != null && player.race >= 1 && player.race <= 4) return RACES[player.race] + " · 固定";
        return RACES[Math.max(0, Math.min(RACES.length - 1, slot.race))];
    }

    /** Same value as {@link #raceName} but short enough for the row dropdown. */
    private String raceShortName(MapGameSettings.Slot slot) {
        String full = raceName(slot);
        int index = Arrays.asList(RACES).indexOf(full);
        if (index >= 0) return RACE_SHORT[index];
        return full.endsWith(" · 固定") ? full.replace(" · 固定", "") : full;
    }
    private static String difficultyName(String value) {
        int index = Arrays.asList(DIFFICULTIES).indexOf(value);
        return index < 0 ? "中等" : DIFFICULTY_NAMES[index];
    }
    private static String visibilityName(String value) {
        if ("explored".equals(value)) return "地图已探索";
        if ("visible".equals(value)) return "始终可见";
        if ("hidden".equals(value)) return "隐藏地形";
        return "默认（战争迷雾）";
    }
    private static String observersName(String value) {
        if ("defeat".equals(value)) return "败北后观察";
        if ("allowed".equals(value)) return "允许观察者";
        if ("referees".equals(value)) return "裁判";
        return "无观察者";
    }
    private static boolean standardMelee(MapMetadata metadata) {
        return metadata != null && metadata.isMelee() && !metadata.hasFixedForces() && !metadata.hasFixedRace();
    }
    private static boolean playable(MapMetadata.Player player) { return player != null && player.id >= 0 && player.id < 12 && (player.controller == 1 || player.controller == 2); }
    private static int playableCount(MapMetadata metadata) {
        int count = 0;
        for (MapMetadata.Player player : metadata.players) if (playable(player)) count++;
        return count;
    }
    private static MapGameSettings copySettings(MapGameSettings original) {
        MapGameSettings result = new MapGameSettings();
        result.enabled = original.enabled;
        result.lockTeams = original.lockTeams;
        result.teamsTogether = original.teamsTogether;
        result.sharedControl = original.sharedControl;
        result.randomRaces = original.randomRaces;
        result.randomHeroes = original.randomHeroes;
        result.visibility = original.visibility;
        result.observers = original.observers;
        for (MapGameSettings.Slot value : original.slots) {
            MapGameSettings.Slot slot = new MapGameSettings.Slot();
            slot.id = value.id; slot.name = value.name; slot.controller = value.controller;
            slot.difficulty = value.difficulty; slot.race = value.race; slot.team = value.team;
            slot.color = value.color; slot.handicap = value.handicap;
            result.slots.add(slot);
        }
        return result;
    }
    private static String tilesetName(char value) {
        switch (value) {
            case 'A': return "白杨谷";
            case 'B': return "荒芜之地";
            case 'C': return "费尔伍德";
            case 'D': return "地下城";
            case 'F': return "洛丹伦的秋天";
            case 'G': return "地下城（冰）";
            case 'I': return "冰封王座";
            case 'J': return "达拉然的废墟";
            case 'K': return "黑色城堡";
            case 'L': return "洛丹伦的夏天";
            case 'N': return "诺森德";
            case 'O': return "外域";
            case 'Q': return "村庄（秋）";
            case 'V': return "村庄";
            case 'W': return "洛丹伦的冬天";
            case 'X': return "达拉然";
            case 'Y': return "城市";
            case 'Z': return "沉沦的废墟";
            default: return "未知地形（" + value + "）";
        }
    }
    private static String nonempty(String value, String fallback) { return value == null || value.trim().isEmpty() ? fallback : value.trim(); }
    private String title(Entry entry) { return entry.metadata == null ? nonempty(entry.map.name, entry.map.file.getName()) : nonempty(entry.metadata.name, nonempty(entry.map.name, entry.map.file.getName())); }
    private static String path(File file) { return file.getAbsolutePath(); }
    private static boolean sameEntry(Entry a, Entry b) { return a == b || a != null && b != null && a.key.equals(b.key); }
    private static boolean fileUnchanged(Entry entry) { return entry.size == entry.map.file.length() && entry.modified == entry.map.file.lastModified(); }
    private static String folder(MapScanner.GameMap map) { return (map.source == MapScanner.Source.CAMPAIGNS ? "Campaigns" : "Maps") + (map.folder == null || map.folder.isEmpty() ? "" : "/" + map.folder.replace('\\', '/')); }
    private static String fileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024));
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { LinearLayout view = new LinearLayout(activity); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout row() { LinearLayout view = new LinearLayout(activity); view.setOrientation(LinearLayout.HORIZONTAL); view.setGravity(Gravity.CENTER_VERTICAL); return view; }
    private LinearLayout.LayoutParams lp(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    private LinearLayout.LayoutParams weight(float amount, int height) { return new LinearLayout.LayoutParams(0, height, amount); }
    private TextView label(String text, float size, int color) {
        TextView view = new TextView(activity);
        view.setText(text); view.setTextSize(size); view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL); view.setMaxLines(1);
        view.setEllipsize(TextUtils.TruncateAt.END); view.setIncludeFontPadding(false);
        return view;
    }
    private TextView paragraph(String text, float size, int color) {
        TextView view = label(text, size, color);
        view.setMaxLines(Integer.MAX_VALUE); view.setEllipsize(null);
        view.setPadding(0, dp(4), 0, dp(6));
        view.setLineSpacing(dp(2), 1);
        return view;
    }
    private TextView button(String text, String accessibility, Runnable action) {
        TextView view = label(text, 11, ICE);
        view.setGravity(Gravity.CENTER); view.setMinHeight(dp(40)); view.setMinWidth(dp(40));
        view.setPadding(dp(8), 0, dp(8), 0);
        view.setBackground(touchBackground(CONTROL, LINE, 6));
        view.setContentDescription(accessibility); view.setTooltipText(accessibility);
        view.setClickable(true); view.setFocusable(true);
        view.setOnClickListener(v -> { if (!closed) action.run(); });
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return view;
    }
    private void enable(View view, boolean enabled) { view.setEnabled(enabled); view.setAlpha(enabled ? 1 : .48f); }

    /** Dashed outline marks a control that only records intent and never reaches the game. */
    private GradientDrawable dashedBox(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke, dp(3), dp(2));
        return drawable;
    }

    private RippleDrawable dashedBackground() {
        return new RippleDrawable(ColorStateList.valueOf(0x338fd0ff),
            dashedBox(PLAN_FILL, PLAN_LINE, 6), dashedBox(Color.WHITE, Color.TRANSPARENT, 6));
    }

    /**
     * Compact dropdown used by the player rows. Three of these plus a trailing overflow
     * button keep a 12-slot map readable inside the half-screen pane.
     *
     * @param plan true when the choice is only saved as a draft (AI difficulty, handicap)
     */
    private TextView dropdown(String text, int width, boolean plan, boolean enabled,
                              String accessibility, Runnable action) {
        TextView view = button(text, accessibility, action);
        view.setTextSize(11);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(7), 0, dp(5), 0);
        view.setTextColor(plan ? PLAN_TEXT : TEXT);
        view.setBackground(plan ? dashedBackground() : touchBackground(CONTROL, LINE, 6));
        Drawable chevron = activity.getResources().getDrawable(R.drawable.wc3_ic_chevron_down, activity.getTheme());
        if (chevron != null) {
            chevron.setBounds(0, 0, dp(11), dp(11));
            chevron.setTint(plan ? PLAN_LINE : DIM);
            view.setCompoundDrawables(null, null, chevron, null);
            view.setCompoundDrawablePadding(dp(3));
        }
        enable(view, enabled);
        LinearLayout.LayoutParams params = lp(width, dp(30));
        params.leftMargin = dp(5);
        view.setLayoutParams(params);
        return view;
    }

    /** Secondary line under a slot name; never repeats the slot name itself. */
    private String slotSubtitle(MapGameSettings.Slot slot) {
        if ("human".equals(slot.controller)) return "本地玩家 · 受保护";
        if ("closed".equals(slot.controller)) return "不参与对局";
        if ("open".equals(slot.controller)) return "空位";
        MapMetadata.Player original = originalPlayer(slot.id);
        if (!standardMelee(selected.metadata) && original != null && original.controller == 2) return "地图预设电脑";
        return "电脑";
    }

    private String controllerLabel(MapGameSettings.Slot slot) {
        if ("human".equals(slot.controller)) return "玩家";
        if ("closed".equals(slot.controller)) return "关闭";
        if ("open".equals(slot.controller)) return "空位";
        return "电脑 · " + difficultyName(slot.difficulty);
    }
    private GradientDrawable box(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) drawable.setStroke(dp(1), stroke);
        return drawable;
    }
    private RippleDrawable touchBackground(int color, int stroke, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x338fd0ff), box(color, stroke, radius), box(Color.WHITE, Color.TRANSPARENT, radius));
    }
    private void addNote(String text, int color) { content.addView(paragraph(text, 10, color), lp(MATCH, WRAP)); }
    private void fact(LinearLayout target, String name, String value) {
        LinearLayout line = row();
        line.setGravity(Gravity.TOP);
        line.addView(paragraph(name, 10, DIM), lp(dp(62), WRAP));
        line.addView(paragraph(value, 10, MUTED), weight(1, WRAP));
        target.addView(line, lp(MATCH, WRAP));
    }
    private void toast(String message) { if (!closed) Toast.makeText(activity, message, Toast.LENGTH_LONG).show(); }
}
