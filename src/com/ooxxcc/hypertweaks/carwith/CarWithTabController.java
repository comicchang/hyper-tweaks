package com.ooxxcc.hypertweaks.carwith;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.os.UserHandle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.ooxxcc.evaui.EvaUi;
import com.ooxxcc.hypertweaks.MainActivity;
import com.ooxxcc.hypertweaks.ScopeRestarter;
import com.ooxxcc.hypertweaks.search.SmartScoreEngine;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * CarWith 全应用投屏解锁标签页控制器。
 */
public final class CarWithTabController implements MainActivity.TabController {

    private static final String PREFS_NAME = "carwith_config";
    private static final String KEY_MASTER_ENABLED = "master_enabled";
    private static final String KEY_ENABLED_APPS = "enabled_apps";
    private static final String KEY_FILTER_MODE = AppFilterPolicy.KEY_FILTER_MODE;
    private static final String KEY_BLOCKED_APPS = AppFilterPolicy.KEY_BLOCKED_APPS;
    private static final String NONE_SENTINEL = AppFilterPolicy.NONE_SENTINEL;

    private static final int FILTER_ALL = 0;
    private static final int FILTER_CHECKED = 1;
    private static final int FILTER_UNCHECKED = 2;

    private Activity act;
    private EvaUi ui;
    private Switch masterSwitch;
    private TextView statusBadge;
    private TextView modeWhiteTab;
    private TextView modeBlackTab;
    private TextView modeDescView;
    private TextView btnAll;
    private TextView btnNone;
    private TextView countSummary;
    private EditText searchInput;
    private TextView tabAll;
    private TextView tabChecked;
    private TextView tabUnchecked;
    private LinearLayout listContainer;
    private TextView emptyHint;

    private final List<AppRow> rows = new ArrayList<>();
    private final Set<String> whitelistSet = new HashSet<>();
    private final Set<String> blacklistSet = new HashSet<>();
    private String filterMode = AppFilterPolicy.MODE_WHITELIST;
    private int currentFilter = FILTER_ALL;
    private String currentQuery = "";
    private int defaultAllowCount = 0;
    private boolean batchUpdate;

    private static final class AppRow {
        final String label;
        final String pkg;
        final SmartScoreEngine.AppCandidate candidate;
        final View rowView;
        final CheckBox checkBox;
        double lastMatchScore;

        AppRow(String label, String pkg, View rowView, CheckBox checkBox) {
            this.label = label;
            this.pkg = pkg;
            this.candidate = new SmartScoreEngine.AppCandidate(
                    pkg, label, null, "", "", "", null, null, 0.0, 0.0);
            this.rowView = rowView;
            this.checkBox = checkBox;
        }
    }

    private static final class AppEntry {
        final String label;
        final String pkg;
        final Drawable icon;

        AppEntry(String label, String pkg, Drawable icon) {
            this.label = label;
            this.pkg = pkg;
            this.icon = icon;
        }
    }

    @Override
    public String getTitle() {
        return "CarWith";
    }

    @Override
    public String getEvaTitle() {
        return "01 CARWITH";
    }

    @Override
    public String[] getTargetPackages() {
        return new String[]{CarWithHook.TARGET_PKG};
    }

    @Override
    public View buildView(Activity activity, EvaUi evaUi) {
        this.act = activity;
        this.ui = evaUi;
        this.rows.clear();

        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        // 说明卡
        LinearLayout guideCard = ui.card(ui.accent);
        guideCard.setPadding(ui.dp(14), ui.dp(10), ui.dp(12), ui.dp(10));
        LinearLayout guideHead = new LinearLayout(act);
        guideHead.setOrientation(LinearLayout.HORIZONTAL);
        guideHead.setGravity(Gravity.CENTER_VERTICAL);
        guideHead.addView(ui.mono(ui.pick("CARLINK // QUICK START", "CarWith 全应用解锁"),
                ui.isEva() ? 9.5f : 12.5f, ui.accent, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusBadge = ui.chip(ui.pick("● ARMED", "已启用"), ui.greenSoft, ui.green, ui.green);
        guideHead.addView(statusBadge);
        guideCard.addView(guideHead);
        TextView gBody = ui.text(
                "作用域：智能出行（com.miui.carlink）。勾选要投屏的应用后自动保存，点击重启 CarWith 生效；原生支持与银行/支付类 App 已自动隐藏。",
                12f, ui.muted, false);
        gBody.setPadding(0, ui.dp(6), 0, 0);
        guideCard.addView(gBody);
        page.addView(guideCard, ui.lpMatchWrap(0, 4));

        // 投屏总控
        page.addView(ui.sectionHeader("投屏总控", "MASTER"));
        LinearLayout ctrlCard = ui.card();
        ctrlCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        masterSwitch = new Switch(act);
        ctrlCard.addView(ui.switchRow("CAR", ui.accent,
                "启用全应用投屏解锁",
                "关闭后恢复 CarWith 原厂白名单（重启 CarWith 使内部缓存彻底还原）", masterSwitch),
                ui.lpMatchWrap(0, 10));

        LinearLayout modeRow = new LinearLayout(act);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeWhiteTab = makeModeTab("白名单（勾选允许）", AppFilterPolicy.MODE_WHITELIST);
        modeBlackTab = makeModeTab("黑名单（勾选排除）", AppFilterPolicy.MODE_BLACKLIST);
        LinearLayout.LayoutParams mlp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp1.rightMargin = ui.dp(6);
        modeRow.addView(modeWhiteTab, mlp1);
        modeRow.addView(modeBlackTab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ctrlCard.addView(modeRow, ui.lpMatchWrap(0, 6));

        modeDescView = ui.text("", 11f, ui.muted, false);
        ctrlCard.addView(modeDescView, ui.lpMatchWrap(0, 10));

        LinearLayout batchRow = new LinearLayout(act);
        batchRow.setOrientation(LinearLayout.HORIZONTAL);
        btnAll = ui.primaryButton(ui.pick("SELECT ALL // 全选", "全选"));
        btnAll.setOnClickListener(v -> {
            setAllChecked(true);
            Toast.makeText(act, AppFilterPolicy.isBlacklistMode(filterMode)
                    ? "已将全部应用加入排除黑名单" : "已勾选全部可投屏应用", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = ui.dp(6);
        batchRow.addView(btnAll, lp1);

        btnNone = ui.secondaryButton(ui.pick("CLEAR ALL // 全清", "全清"));
        btnNone.setOnClickListener(v -> {
            setAllChecked(false);
            Toast.makeText(act, AppFilterPolicy.isBlacklistMode(filterMode)
                    ? "已清空黑名单（全部非金融应用自动放行）" : "已取消全部额外应用", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = ui.dp(6);
        batchRow.addView(btnNone, lp2);
        ctrlCard.addView(batchRow, ui.lpMatchWrap(0, 8));

        TextView btnRestart = ui.secondaryButton(ui.pick("REBOOT // 重启 CarWith", "重启 CarWith 使设置生效"));
        btnRestart.setOnClickListener(v -> ScopeRestarter.restartPackages(
                act, btnRestart, getTargetPackages(), this::persist, null));
        ctrlCard.addView(btnRestart);
        page.addView(ctrlCard, ui.lpMatchWrap(0, 4));

        // 应用列表
        LinearLayout listSecRow = new LinearLayout(act);
        listSecRow.setOrientation(LinearLayout.HORIZONTAL);
        listSecRow.setGravity(Gravity.CENTER_VERTICAL);
        listSecRow.addView(ui.sectionHeader("应用选择", "ALLOWLIST"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        countSummary = ui.mono("", ui.isEva() ? 10f : 11.5f, ui.muted, false);
        countSummary.setPadding(ui.dp(6), ui.dp(10), ui.dp(2), ui.dp(2));
        listSecRow.addView(countSummary);
        page.addView(listSecRow);

        LinearLayout listCard = ui.card();
        listCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        searchInput = new EditText(act);
        searchInput.setHint(ui.pick("> SEARCH // 搜索中文名 / 拼音首字母 / 包名…", "搜索中文名 / 拼音首字母 / 包名…"));
        searchInput.setHintTextColor(ui.muted);
        searchInput.setTextColor(ui.text);
        searchInput.setTextSize(ui.isEva() ? 12.5f : 14f);
        searchInput.setTypeface(ui.isEva() ? Typeface.MONOSPACE : Typeface.DEFAULT);
        searchInput.setSingleLine(true);
        searchInput.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        searchInput.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        listCard.addView(searchInput, ui.lpMatchWrap(0, 10));

        LinearLayout filterRow = new LinearLayout(act);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        tabAll = makeFilterChip(ui.pick("01 全部", "全部"), FILTER_ALL);
        tabChecked = makeFilterChip(ui.pick("02 已允许", "已允许"), FILTER_CHECKED);
        tabUnchecked = makeFilterChip(ui.pick("03 已排除", "已排除"), FILTER_UNCHECKED);
        addChip(filterRow, tabAll, true);
        addChip(filterRow, tabChecked, true);
        addChip(filterRow, tabUnchecked, false);
        listCard.addView(filterRow, ui.lpMatchWrap(0, 10));

        listContainer = new LinearLayout(act);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        for (AppEntry entry : launcherApps()) {
            AppRow appRow = buildAppRow(entry);
            rows.add(appRow);
            listContainer.addView(appRow.rowView);
        }
        listCard.addView(listContainer);

        emptyHint = ui.mono(ui.pick("NO MATCH // 没有匹配的应用", "没有匹配的应用"), 12f, ui.muted, false);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(0, ui.dp(16), 0, ui.dp(8));
        emptyHint.setVisibility(View.GONE);
        listCard.addView(emptyHint);

        page.addView(listCard);

        loadConfig();
        attachListeners();
        refreshHeaderAndFilter();
        return page;
    }

    @Override
    public void onResume() {
    }

    @Override
    public void onPause() {
    }

    @Override
    public void beforeRestart() {
        persist();
    }

    @Override
    public void afterRestart() {
    }

    private AppRow buildAppRow(AppEntry entry) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        row.setBackground(ui.rounded(ui.surface, 0, 12));
        row.setLayoutParams(ui.lpMatchWrap(0, 8));

        ImageView iconView = new ImageView(act);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (entry.icon != null) iconView.setImageDrawable(entry.icon);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(36), ui.dp(36));
        ilp.rightMargin = ui.dp(12);
        row.addView(iconView, ilp);

        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(ui.text(entry.label, 15, ui.text, true));
        TextView pkgView = ui.text(entry.pkg, 11, ui.muted, false);
        pkgView.setPadding(0, ui.dp(2), 0, 0);
        texts.addView(pkgView);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final CheckBox box = new CheckBox(act);
        row.addView(box);
        row.setOnClickListener(v -> box.setChecked(!box.isChecked()));
        return new AppRow(entry.label, entry.pkg, row, box);
    }

    private TextView makeModeTab(String label, final String targetMode) {
        TextView tv = ui.mono(label, 11.5f, ui.muted, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        tv.setOnClickListener(v -> switchFilterMode(targetMode));
        return tv;
    }

    private void switchFilterMode(String targetMode) {
        String norm = AppFilterPolicy.normalizeFilterMode(targetMode);
        if (norm.equals(filterMode)) return;
        syncActiveSetFromRows();
        filterMode = norm;
        applyActiveSetToRows();
        persist();
        refreshHeaderAndFilter();
    }

    private void syncActiveSetFromRows() {
        Set<String> active = AppFilterPolicy.isBlacklistMode(filterMode) ? blacklistSet : whitelistSet;
        active.clear();
        for (AppRow row : rows) {
            if (row.checkBox.isChecked()) {
                active.add(row.pkg);
            }
        }
    }

    private void applyActiveSetToRows() {
        Set<String> active = AppFilterPolicy.isBlacklistMode(filterMode) ? blacklistSet : whitelistSet;
        batchUpdate = true;
        try {
            for (AppRow row : rows) {
                row.checkBox.setChecked(active.contains(row.pkg));
            }
        } finally {
            batchUpdate = false;
        }
    }

    private TextView makeFilterChip(String label, final int filterMode) {
        TextView tv = ui.text(label, 12, ui.text, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
        tv.setOnClickListener(v -> {
            currentFilter = filterMode;
            refreshHeaderAndFilter();
        });
        return tv;
    }

    private void addChip(LinearLayout parent, TextView chip, boolean rightGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (rightGap) lp.rightMargin = ui.dp(8);
        parent.addView(chip, lp);
    }

    private void attachListeners() {
        CompoundButton.OnCheckedChangeListener persistOnChange = (buttonView, isChecked) -> {
            if (!batchUpdate) {
                syncActiveSetFromRows();
                persist();
                refreshHeaderAndFilter();
            }
        };
        masterSwitch.setOnCheckedChangeListener(persistOnChange);
        for (AppRow row : rows) {
            row.checkBox.setOnCheckedChangeListener(persistOnChange);
        }
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                refreshHeaderAndFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void refreshHeaderAndFilter() {
        boolean masterOn = masterSwitch.isChecked();
        boolean isBlack = AppFilterPolicy.isBlacklistMode(filterMode);
        statusBadge.setText(masterOn ? ui.pick("● ARMED", "已启用") : ui.pick("○ PAUSED", "已暂停"));
        statusBadge.setTextColor(masterOn ? ui.green : ui.muted);
        statusBadge.setBackground(ui.rounded(masterOn ? ui.greenSoft : ui.surface, masterOn ? ui.green : ui.border, 999));

        modeWhiteTab.setTextColor(!isBlack ? ui.green : ui.muted);
        modeWhiteTab.setBackground(ui.chamfer(!isBlack ? ui.greenSoft : ui.surface, !isBlack ? ui.green : ui.border, 4));
        modeBlackTab.setTextColor(isBlack ? ui.accent : ui.muted);
        modeBlackTab.setBackground(ui.chamfer(isBlack ? ui.accentSoft : ui.surface, isBlack ? ui.accent : ui.border, 4));
        modeDescView.setText(isBlack
                ? "黑名单模式：默认放行全部非金融应用（新装应用自动允许投屏），勾选下方应用将其排除"
                : "白名单模式：仅放行下方已勾选的应用投屏到车机（新装应用默认不放行）");

        btnAll.setText(isBlack ? ui.pick("BLOCK ALL // 全屏蔽", "全部屏蔽") : ui.pick("SELECT ALL // 全选", "全选允许"));
        btnNone.setText(isBlack ? ui.pick("CLEAR // 清空黑名单", "清空黑名单") : ui.pick("CLEAR ALL // 全清", "全清"));
        tabChecked.setText(isBlack ? ui.pick("02 已排除", "已排除") : ui.pick("02 已允许", "已允许"));
        tabUnchecked.setText(isBlack ? ui.pick("03 已放行", "已放行") : ui.pick("03 未允许", "未允许"));

        updateChipStyle(tabAll, currentFilter == FILTER_ALL);
        updateChipStyle(tabChecked, currentFilter == FILTER_CHECKED);
        updateChipStyle(tabUnchecked, currentFilter == FILTER_UNCHECKED);

        int checkedCount = 0;
        List<AppRow> visibleRows = new ArrayList<>();
        for (AppRow row : rows) {
            boolean checked = row.checkBox.isChecked();
            if (checked) checkedCount++;
            boolean matchFilter = (currentFilter == FILTER_ALL)
                    || (currentFilter == FILTER_CHECKED && checked)
                    || (currentFilter == FILTER_UNCHECKED && !checked);
            boolean matchQuery;
            if (currentQuery.isEmpty()) {
                matchQuery = true;
                row.lastMatchScore = 0.0;
            } else {
                // 使用与全局搜索同源的多重匹配引擎（中文 + 拼音首字母 + 包名）
                SmartScoreEngine.RankResult rr = SmartScoreEngine.computeSearchRank(
                        currentQuery, row.candidate, checked ? 0.35 : 0.0, checked ? 0.35 : 0.0);
                matchQuery = rr.tier > 0;
                row.lastMatchScore = rr.finalScore;
            }
            boolean show = matchFilter && matchQuery;
            row.rowView.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                visibleRows.add(row);
            }
        }

        // 有搜索词时按多重匹配分降序重排，清空搜索时恢复原字母序
        if (listContainer != null) {
            List<AppRow> order = new ArrayList<>(rows);
            if (!currentQuery.isEmpty()) {
                Collections.sort(order, new Comparator<AppRow>() {
                    @Override
                    public int compare(AppRow a, AppRow b) {
                        return Double.compare(b.lastMatchScore, a.lastMatchScore);
                    }
                });
            }
            listContainer.removeAllViews();
            for (AppRow r : order) {
                listContainer.addView(r.rowView);
            }
        }

        String snapNote = defaultAllowCount > 0 ? (" · 已隐藏原厂 " + defaultAllowCount + " 个") : "";
        countSummary.setText((isBlack ? "已排除 " : "已允许 ") + checkedCount + " / " + rows.size() + snapNote);
        emptyHint.setVisibility(visibleRows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void updateChipStyle(TextView chip, boolean active) {
        chip.setBackground(ui.chamfer(active ? ui.accent : ui.surface, active ? ui.accent : ui.border, 4));
        chip.setTextColor(active ? ui.textOnAccent : ui.muted);
    }

    private void loadConfig() {
        SharedPreferences prefs = act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        masterSwitch.setChecked(prefs.getBoolean(KEY_MASTER_ENABLED, true));
        filterMode = AppFilterPolicy.normalizeFilterMode(
                prefs.getString(KEY_FILTER_MODE, AppFilterPolicy.MODE_WHITELIST));

        whitelistSet.clear();
        Set<String> enabled = prefs.getStringSet(KEY_ENABLED_APPS, null);
        if (enabled == null || enabled.isEmpty()) {
            for (AppRow row : rows) whitelistSet.add(row.pkg);
        } else if (!(enabled.size() == 1 && enabled.contains(NONE_SENTINEL))) {
            for (AppRow row : rows) {
                if (enabled.contains(row.pkg)) whitelistSet.add(row.pkg);
            }
        }

        blacklistSet.clear();
        Set<String> blocked = AppFilterPolicy.decodeBlockedApps(prefs.getStringSet(KEY_BLOCKED_APPS, null));
        for (AppRow row : rows) {
            if (blocked.contains(row.pkg)) blacklistSet.add(row.pkg);
        }

        applyActiveSetToRows();
    }

    private List<AppEntry> launcherApps() {
        PackageManager pm = act.getPackageManager();
        Map<String, AppEntry> byPkg = new LinkedHashMap<>();

        boolean launcherOk = false;
        Set<String> launcherVisible = new HashSet<>();
        try {
            LauncherApps la = (LauncherApps) act.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            List<LauncherActivityInfo> infos = la.getActivityList(null,
                    UserHandle.getUserHandleForUid(Process.myUid()));
            if (infos != null && !infos.isEmpty()) {
                for (LauncherActivityInfo info : infos) {
                    if (info == null || info.getComponentName() == null) continue;
                    String pkg = info.getComponentName().getPackageName();
                    if (pkg == null || !launcherVisible.add(pkg)) continue;
                    CharSequence label = info.getLabel();
                    Drawable icon = null;
                    try {
                        icon = info.getIcon(0);
                    } catch (Throwable ignored) {
                    }
                    byPkg.put(pkg, new AppEntry(label != null ? label.toString() : pkg, pkg, icon));
                }
                launcherOk = true;
            }
        } catch (Throwable t) {
            byPkg.clear();
            launcherVisible.clear();
        }

        for (String category : new String[]{Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER}) {
            try {
                Intent intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(category);
                List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
                if (resolved != null) {
                    for (ResolveInfo ri : resolved) {
                        if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (byPkg.containsKey(pkg)) continue;
                        if (launcherOk && Intent.CATEGORY_LAUNCHER.equals(category) && !launcherVisible.contains(pkg)) continue;
                        CharSequence label = ri.loadLabel(pm);
                        Drawable icon = null;
                        try {
                            icon = ri.loadIcon(pm);
                        } catch (Throwable ignored) {
                        }
                        byPkg.put(pkg, new AppEntry(label != null ? label.toString() : pkg, pkg, icon));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        Set<String> defaultAllowed = readDefaultAllowSnapshot();
        defaultAllowCount = defaultAllowed.size();
        List<AppEntry> entries = new ArrayList<>(byPkg.size());
        for (AppEntry e : byPkg.values()) {
            if (defaultAllowed.contains(e.pkg)) continue;
            if (AppFilterPolicy.isFinanceApp(e.pkg, e.label)) continue;
            entries.add(e);
        }
        final Collator collator = Collator.getInstance();
        Collections.sort(entries, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                int byLabel = collator.compare(a.label, b.label);
                return byLabel != 0 ? byLabel : a.pkg.compareTo(b.pkg);
            }
        });
        return entries;
    }

    private Set<String> readDefaultAllowSnapshot() {
        try {
            SharedPreferences prefs = act.getSharedPreferences(
                    DefaultAllowProvider.SNAPSHOT_PREFS, Context.MODE_PRIVATE);
            Set<String> snapshot = prefs.getStringSet(DefaultAllowProvider.SNAPSHOT_KEY, null);
            if (snapshot == null || snapshot.isEmpty()) return Collections.emptySet();
            return new HashSet<>(snapshot);
        } catch (Throwable t) {
            return Collections.emptySet();
        }
    }

    private void setAllChecked(boolean checked) {
        batchUpdate = true;
        try {
            for (AppRow row : rows) row.checkBox.setChecked(checked);
        } finally {
            batchUpdate = false;
        }
        syncActiveSetFromRows();
        persist();
        refreshHeaderAndFilter();
    }

    private void persist() {
        syncActiveSetFromRows();
        boolean anyWhiteUnchecked = false;
        for (AppRow row : rows) {
            if (!whitelistSet.contains(row.pkg)) {
                anyWhiteUnchecked = true;
                break;
            }
        }
        Set<String> encodedWhite = AppFilterPolicy.encodeEnabledApps(whitelistSet, anyWhiteUnchecked);
        Set<String> encodedBlack = new HashSet<>(blacklistSet);
        boolean ok = act.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_MASTER_ENABLED, masterSwitch.isChecked())
                .putString(KEY_FILTER_MODE, filterMode)
                .putStringSet(KEY_ENABLED_APPS, encodedWhite)
                .putStringSet(KEY_BLOCKED_APPS, encodedBlack)
                .commit();
        if (!ok) {
            Toast.makeText(act, "保存配置失败，请重试", Toast.LENGTH_SHORT).show();
        }
    }
}
