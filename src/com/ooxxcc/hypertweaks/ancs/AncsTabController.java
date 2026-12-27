package com.ooxxcc.hypertweaks.ancs;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.os.UserHandle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.ooxxcc.evaui.EvaUi;
import com.ooxxcc.hypertweaks.MainActivity;
import com.ooxxcc.hypertweaks.MainHook;
import com.ooxxcc.hypertweaks.ScopeRestarter;
import com.ooxxcc.hypertweaks.search.SmartScoreEngine;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * iOS ANCS 双向通知增强标签页控制器（零额外权限、零导出 Provider，纯 XSharedPreferences）。
 */
public final class AncsTabController implements MainActivity.TabController {

    private Activity act;
    private EvaUi ui;
    private TextView statusBadge;
    private Switch swMaster;
    private Switch swUnlockIn;
    private Switch swSuppressStale;
    private Switch swDedup;
    private Switch swLocalIcons;
    private Switch swUnlockOut;
    private Switch swOutOnlyLocked;
    private EditText etStaleSeconds;

    // 入站（iPhone -> 小米）黑白名单控件与双草稿
    private TextView btnInBlack;
    private TextView btnInWhite;
    private TextView tvInListLabel;
    private EditText etInboundList;
    private String inboundMode = AncsPolicy.MODE_BLACKLIST;
    private String inboundBlockedDraft = "";
    private String inboundAllowedDraft = "";

    // 出站（小米 -> iPhone）黑白名单控件与双草稿
    private TextView btnOutBlack;
    private TextView btnOutWhite;
    private TextView tvOutListLabel;
    private EditText etOutboundList;
    private String outboundMode = AncsPolicy.MODE_BLACKLIST;
    private String outboundBlockedDraft = "";
    private String outboundAllowedDraft = "";

    private boolean worldReadableOk = false;
    private boolean pickerOpen = false;
    private boolean updatingFields = false;

    private static final class PickerItem {
        final String label;
        final String id;
        final String idLower;
        final Drawable icon;
        final SmartScoreEngine.AppCandidate candidate;

        PickerItem(String label, String id, Drawable icon) {
            this.label = label;
            this.id = id;
            this.idLower = id.toLowerCase(Locale.US);
            this.icon = icon;
            this.candidate = new SmartScoreEngine.AppCandidate(
                    id, label, null, "", "", "", null, null, 0.0, 0.0);
        }
    }

    @Override
    public String getTitle() {
        return "iOS 通知";
    }

    @Override
    public String getEvaTitle() {
        return "04 ANCS";
    }

    @Override
    public String[] getTargetPackages() {
        return new String[]{AncsBridgeHook.TARGET_PKG};
    }

    @Override
    public View buildView(Activity activity, EvaUi evaUi) {
        this.act = activity;
        this.ui = evaUi;

        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout statusCard = ui.card(ui.accent);
        statusCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(12), ui.dp(12));
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.mono(ui.pick("ANCS BRIDGE // MILINK HOOK", "iOS 双向通知增强"),
                        ui.isEva() ? 9.5f : 12f, ui.accent, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusBadge = ui.chip(ui.pick("○ CHECKING", "检查中"), ui.surface, ui.muted, ui.border);
        head.addView(statusBadge);
        statusCard.addView(head);

        TextView desc = ui.text(
                "作用域：小米互联通信服务（com.milink.service）。支持入站/出站独立黑白名单、内置小米互联回环拦截、重连旧消息过滤、内存 SHA-256 去重与 "
                        + AncsPolicy.mappedAppCount() + " 款本地 App 离线图标匹配。",
                11.5f, ui.muted, false);
        desc.setPadding(0, ui.dp(6), 0, 0);
        statusCard.addView(desc);
        page.addView(statusCard, ui.lpMatchWrap(0, 4));

        // 入站开关
        page.addView(ui.sectionHeader("iPhone → 小米 入站通知", "INBOUND"));
        LinearLayout inCard = ui.card();
        swMaster = new Switch(act);
        inCard.addView(ui.switchRow("PWR", ui.accent,
                "启用 ANCS 通知增强",
                "总开关；关闭后恢复小米原厂白名单与默认行为", swMaster));
        inCard.addView(ui.divider());

        swUnlockIn = new Switch(act);
        inCard.addView(ui.switchRow("ALL", ui.green,
                "解锁全部 iOS 应用通知",
                "放开仅限电话/短信/微信/QQ 的限制，自动屏蔽小米互联服务回环通知并尊重该 iPhone 的总同步开关", swUnlockIn));
        inCard.addView(ui.divider());

        swSuppressStale = new Switch(act);
        inCard.addView(ui.switchRow("AGE", ui.accent,
                "拦截蓝牙重连旧通知洪峰",
                "源头过滤 ANCS PreExisting 标记，并丢弃超出时效窗口的历史重推消息", swSuppressStale));
        inCard.addView(ui.divider());

        swDedup = new Switch(act);
        inCard.addView(ui.switchRow("LRU", ui.green,
                "内存 SHA-256 重复通知去重",
                "45 秒内同内容通知仅弹窗一次；纯内存计算，通知正文永不落盘", swDedup));
        inCard.addView(ui.divider());

        swLocalIcons = new Switch(act);
        inCard.addView(ui.switchRow("ICO", ui.accent,
                "离线匹配本地 App 图标与彩色徽标",
                "保留原厂 4 图标，优先取本机对应安卓 App 图标，未安装则离线绘制首字母彩色徽标（零联网）", swLocalIcons));
        page.addView(inCard, ui.lpMatchWrap(0, 4));

        // 出站开关
        page.addView(ui.sectionHeader("小米 → iPhone 出站转发", "OUTBOUND"));
        LinearLayout outCard = ui.card();
        swUnlockOut = new Switch(act);
        outCard.addView(ui.switchRow("OUT", ui.accent,
                "解锁全应用转发至 iPhone",
                "对已开启同步的 iPhone 放开应用白名单，内置 com.milink.service / 跨屏协同回环免疫", swUnlockOut));
        outCard.addView(ui.divider());

        swOutOnlyLocked = new Switch(act);
        outCard.addView(ui.switchRow("LCK", ui.green,
                "仅锁屏或息屏时转发至 iPhone",
                "亮屏使用小米手机时不重复推送至 iPhone，避免双机同响", swOutOnlyLocked));
        page.addView(outCard, ui.lpMatchWrap(0, 4));

        // 黑白名单与过滤规则
        page.addView(ui.sectionHeader("双向黑白名单与阈值", "FILTER.RULES"));
        LinearLayout cfgCard = ui.card();
        cfgCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));

        // 1. 入站黑白名单
        cfgCard.addView(ui.text("入站过滤（iPhone → 小米）", 12.5f, ui.text, true),
                ui.lpMatchWrap(0, 6));
        LinearLayout inModeRow = new LinearLayout(act);
        inModeRow.setOrientation(LinearLayout.HORIZONTAL);
        btnInBlack = makeModeTab("黑名单（拦截以下）", v -> switchInboundMode(AncsPolicy.MODE_BLACKLIST));
        btnInWhite = makeModeTab("白名单（仅放行以下）", v -> switchInboundMode(AncsPolicy.MODE_WHITELIST));
        addModePair(inModeRow, btnInBlack, btnInWhite);
        cfgCard.addView(inModeRow, ui.lpMatchWrap(0, 6));

        tvInListLabel = ui.text("", 11f, ui.muted, false);
        cfgCard.addView(tvInListLabel, ui.lpMatchWrap(0, 4));

        etInboundList = buildMultilineInput("输入 iOS Bundle ID，逗号或换行分隔，例如 com.apple.mobilecal");
        etInboundList.addTextChangedListener(new SimpleTextWatcher(() -> {
            if (updatingFields) return;
            syncCurrentDraftsFromInputs();
            refreshListLabels();
        }));
        cfgCard.addView(etInboundList, ui.lpMatchWrap(0, 8));

        TextView btnPickIos = ui.secondaryButton(ui.pick("PICK IOS // 选择常用 iOS 应用", "快捷勾选常用 iOS 应用"));
        btnPickIos.setOnClickListener(v -> openIosPicker());
        cfgCard.addView(btnPickIos, ui.lpMatchWrap(0, 14));

        cfgCard.addView(ui.divider(), ui.lpMatchWrap(0, 12));

        // 2. 出站黑白名单
        cfgCard.addView(ui.text("出站过滤（小米 → iPhone）", 12.5f, ui.text, true),
                ui.lpMatchWrap(0, 6));
        LinearLayout outModeRow = new LinearLayout(act);
        outModeRow.setOrientation(LinearLayout.HORIZONTAL);
        btnOutBlack = makeModeTab("黑名单（拦截以下）", v -> switchOutboundMode(AncsPolicy.MODE_BLACKLIST));
        btnOutWhite = makeModeTab("白名单（仅放行以下）", v -> switchOutboundMode(AncsPolicy.MODE_WHITELIST));
        addModePair(outModeRow, btnOutBlack, btnOutWhite);
        cfgCard.addView(outModeRow, ui.lpMatchWrap(0, 6));

        tvOutListLabel = ui.text("", 11f, ui.muted, false);
        cfgCard.addView(tvOutListLabel, ui.lpMatchWrap(0, 4));

        etOutboundList = buildMultilineInput("输入本机安卓包名，逗号或换行分隔，或点下方从本机应用勾选");
        etOutboundList.addTextChangedListener(new SimpleTextWatcher(() -> {
            if (updatingFields) return;
            syncCurrentDraftsFromInputs();
            refreshListLabels();
        }));
        cfgCard.addView(etOutboundList, ui.lpMatchWrap(0, 8));

        TextView btnPickAndroid = ui.secondaryButton(ui.pick("PICK APPS // 选择本机应用", "从本机应用勾选（支持拼音搜索）"));
        btnPickAndroid.setOnClickListener(v -> openAndroidAppPicker());
        cfgCard.addView(btnPickAndroid, ui.lpMatchWrap(0, 14));

        cfgCard.addView(ui.divider(), ui.lpMatchWrap(0, 12));

        // 3. 陈旧阈值与保存
        cfgCard.addView(ui.text("陈旧重推阈值（秒，范围 15~3600，默认 90）", 12f, ui.text, true),
                ui.lpMatchWrap(0, 4));
        etStaleSeconds = new EditText(act);
        etStaleSeconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        etStaleSeconds.setTextColor(ui.text);
        etStaleSeconds.setHintTextColor(ui.muted);
        etStaleSeconds.setTextSize(13f);
        etStaleSeconds.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        etStaleSeconds.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        cfgCard.addView(etStaleSeconds, ui.lpMatchWrap(0, 14));

        TextView saveBtn = ui.primaryButton(ui.pick("COMMIT // 保存配置（3 秒内热生效）", "保存配置（3 秒内热生效）"));
        saveBtn.setOnClickListener(v -> saveConfig(true));
        cfgCard.addView(saveBtn, ui.lpMatchWrap(0, 8));

        TextView restartBtn = ui.secondaryButton(ui.pick("REBOOT // 重启小米互联通信服务", "重启小米互联通信服务"));
        restartBtn.setOnClickListener(v -> ScopeRestarter.restartPackages(
                act, restartBtn, getTargetPackages(), this::beforeRestart, this::afterRestart));
        cfgCard.addView(restartBtn);
        page.addView(cfgCard, ui.lpMatchWrap(0, 4));

        loadConfig();
        return page;
    }

    private EditText buildMultilineInput(String hint) {
        EditText et = new EditText(act);
        et.setHint(hint);
        et.setMinLines(3);
        et.setMaxLines(6);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTextColor(ui.text);
        et.setHintTextColor(ui.muted);
        et.setTextSize(12.5f);
        et.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        et.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        return et;
    }

    private TextView makeModeTab(String label, View.OnClickListener listener) {
        TextView tv = ui.mono(label, 11.5f, ui.muted, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8));
        tv.setOnClickListener(listener);
        return tv;
    }

    private void addModePair(LinearLayout row, TextView left, TextView right) {
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = ui.dp(6);
        row.addView(left, lp1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(right, lp2);
    }

    private void styleModeTab(TextView tv, boolean active, boolean isWhitelist) {
        int activeColor = isWhitelist ? ui.green : ui.accent;
        int activeSoft = isWhitelist ? ui.greenSoft : ui.accentSoft;
        tv.setTextColor(active ? activeColor : ui.muted);
        tv.setBackground(ui.chamfer(active ? activeSoft : ui.surface, active ? activeColor : ui.border, 4));
    }

    private void switchInboundMode(String nextMode) {
        String norm = AncsPolicy.normalizeFilterMode(nextMode);
        if (norm.equals(inboundMode)) return;
        syncCurrentDraftsFromInputs();
        inboundMode = norm;
        bindFilterEditorsFromDrafts();
    }

    private void switchOutboundMode(String nextMode) {
        String norm = AncsPolicy.normalizeFilterMode(nextMode);
        if (norm.equals(outboundMode)) return;
        syncCurrentDraftsFromInputs();
        outboundMode = norm;
        bindFilterEditorsFromDrafts();
    }

    private void syncCurrentDraftsFromInputs() {
        if (etInboundList != null) {
            String curIn = etInboundList.getText().toString();
            if (AncsPolicy.isWhitelistMode(inboundMode)) {
                inboundAllowedDraft = curIn;
            } else {
                inboundBlockedDraft = curIn;
            }
        }
        if (etOutboundList != null) {
            String curOut = etOutboundList.getText().toString();
            if (AncsPolicy.isWhitelistMode(outboundMode)) {
                outboundAllowedDraft = curOut;
            } else {
                outboundBlockedDraft = curOut;
            }
        }
    }

    private void bindFilterEditorsFromDrafts() {
        updatingFields = true;
        try {
            boolean inWhite = AncsPolicy.isWhitelistMode(inboundMode);
            styleModeTab(btnInBlack, !inWhite, false);
            styleModeTab(btnInWhite, inWhite, true);
            etInboundList.setText(inWhite ? inboundAllowedDraft : inboundBlockedDraft);

            boolean outWhite = AncsPolicy.isWhitelistMode(outboundMode);
            styleModeTab(btnOutBlack, !outWhite, false);
            styleModeTab(btnOutWhite, outWhite, true);
            etOutboundList.setText(outWhite ? outboundAllowedDraft : outboundBlockedDraft);
        } finally {
            updatingFields = false;
        }
        refreshListLabels();
    }

    private void refreshListLabels() {
        boolean inWhite = AncsPolicy.isWhitelistMode(inboundMode);
        int inCount = AncsPolicy.parseBlockedBundles(inWhite ? inboundAllowedDraft : inboundBlockedDraft).size();
        tvInListLabel.setText(inWhite
                ? ("当前为入站白名单：仅放行以下 " + inCount + " 个 iOS 应用（留空将拦截全部入站，已内置防回环）")
                : ("当前为入站黑名单：屏蔽以下 " + inCount + " 个 iOS 应用（已内置屏蔽小米互联服务防回环）"));

        boolean outWhite = AncsPolicy.isWhitelistMode(outboundMode);
        int outCount = AncsPolicy.parseBlockedBundles(outWhite ? outboundAllowedDraft : outboundBlockedDraft).size();
        tvOutListLabel.setText(outWhite
                ? ("当前为出站白名单：仅允许以下 " + outCount + " 个本机应用发往 iPhone（留空将停止出站）")
                : ("当前为出站黑名单：禁止以下 " + outCount + " 个本机应用发往 iPhone（仅作用于 iPhone 目标）"));
    }

    private void openIosPicker() {
        if (pickerOpen || act == null || act.isFinishing()) return;
        pickerOpen = true;
        syncCurrentDraftsFromInputs();
        boolean isWhite = AncsPolicy.isWhitelistMode(inboundMode);
        String currentRaw = isWhite ? inboundAllowedDraft : inboundBlockedDraft;

        List<PickerItem> items = new ArrayList<>();
        for (AncsPolicy.IosAppPreset p : AncsPolicy.commonIosPresets()) {
            items.add(new PickerItem(p.label, p.bundleId, null));
        }
        String title = isWhite ? "入站白名单 · 选择常用 iOS 应用" : "入站黑名单 · 选择常用 iOS 应用";
        showMultiSelectPicker(title, items, currentRaw, selectedTokens -> {
            String formatted = AncsPolicy.formatTokenLines(selectedTokens);
            if (isWhite) {
                inboundAllowedDraft = formatted;
            } else {
                inboundBlockedDraft = formatted;
            }
            bindFilterEditorsFromDrafts();
            saveConfig(false);
            Toast.makeText(act, (isWhite ? "入站白名单" : "入站黑名单") + "已保存（约 3 秒内热生效）",
                    Toast.LENGTH_SHORT).show();
        });
    }

    private void openAndroidAppPicker() {
        if (pickerOpen || act == null || act.isFinishing()) return;
        pickerOpen = true;
        syncCurrentDraftsFromInputs();
        final boolean isWhite = AncsPolicy.isWhitelistMode(outboundMode);
        final String currentRaw = isWhite ? outboundAllowedDraft : outboundBlockedDraft;

        new Thread(() -> {
            final List<PickerItem> items = loadInstalledAndroidApps();
            if (act == null || act.isFinishing()) {
                pickerOpen = false;
                return;
            }
            act.runOnUiThread(() -> {
                if (act == null || act.isFinishing()) {
                    pickerOpen = false;
                    return;
                }
                String title = isWhite ? "出站白名单 · 选择本机应用" : "出站黑名单 · 选择本机应用";
                showMultiSelectPicker(title, items, currentRaw, selectedTokens -> {
                    String formatted = AncsPolicy.formatTokenLines(selectedTokens);
                    if (isWhite) {
                        outboundAllowedDraft = formatted;
                    } else {
                        outboundBlockedDraft = formatted;
                    }
                    bindFilterEditorsFromDrafts();
                    saveConfig(false);
                    Toast.makeText(act, (isWhite ? "出站白名单" : "出站黑名单") + "已保存（约 3 秒内热生效）",
                            Toast.LENGTH_SHORT).show();
                });
            });
        }, "ancs-app-loader").start();
    }

    private interface PickerCallback {
        void onConfirm(Set<String> mergedTokens);
    }

    private void showMultiSelectPicker(
            String title,
            final List<PickerItem> allItems,
            String existingRaw,
            final PickerCallback callback) {
        final Set<String> knownIdsLower = new HashSet<>();
        for (PickerItem item : allItems) {
            knownIdsLower.add(item.idLower);
        }
        final Set<String> existingTokens = AncsPolicy.parseBlockedBundles(existingRaw);
        // 保留用户手动填写的不在预设/桌面列表中的自定义条目，避免弹窗确定时丢失
        final Set<String> customPreserved = new LinkedHashSet<>();
        final Set<String> checkedLower = new HashSet<>();
        for (String tok : existingTokens) {
            if (knownIdsLower.contains(tok)) {
                checkedLower.add(tok);
            } else {
                customPreserved.add(tok);
            }
        }

        // 初始排序：已勾选置顶，其次保持原序
        final List<PickerItem> ordered = new ArrayList<>(allItems);
        Collections.sort(ordered, new Comparator<PickerItem>() {
            @Override
            public int compare(PickerItem a, PickerItem b) {
                boolean ca = checkedLower.contains(a.idLower);
                boolean cb = checkedLower.contains(b.idLower);
                if (ca != cb) return ca ? -1 : 1;
                return 0;
            }
        });

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(6));

        EditText search = new EditText(act);
        search.setHint("搜索应用名 / 拼音首字母 / 包名…");
        search.setSingleLine(true);
        search.setTextSize(13.5f);
        search.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        root.addView(search, ui.lpMatchWrap(0, 8));

        final TextView countHint = ui.mono("", 11f, ui.muted, false);
        root.addView(countHint, ui.lpMatchWrap(0, 6));

        ScrollView scroll = new ScrollView(act);
        final LinearLayout listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(340));
        root.addView(scroll, slp);

        final List<View> rowViews = new ArrayList<>(ordered.size());
        final List<CheckBox> rowBoxes = new ArrayList<>(ordered.size());
        final Runnable updateCount = () -> countHint.setText(
                "已勾选 " + checkedLower.size() + " 项"
                        + (customPreserved.isEmpty() ? "" : ("（另有手动项 " + customPreserved.size() + " 个自动保留）")));

        for (final PickerItem item : ordered) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(4), ui.dp(7), ui.dp(4), ui.dp(7));

            if (item.icon != null) {
                ImageView iv = new ImageView(act);
                iv.setImageDrawable(item.icon);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ui.dp(28), ui.dp(28));
                ilp.rightMargin = ui.dp(10);
                row.addView(iv, ilp);
            }

            LinearLayout textCol = new LinearLayout(act);
            textCol.setOrientation(LinearLayout.VERTICAL);
            textCol.addView(ui.text(item.label, 13.5f, ui.text, true));
            textCol.addView(ui.mono(item.id, 10.5f, ui.muted, false));
            row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            final CheckBox cb = new CheckBox(act);
            cb.setChecked(checkedLower.contains(item.idLower));
            cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (isChecked) checkedLower.add(item.idLower);
                else checkedLower.remove(item.idLower);
                updateCount.run();
            });
            row.addView(cb);
            row.setOnClickListener(v -> cb.setChecked(!cb.isChecked()));

            rowViews.add(row);
            rowBoxes.add(cb);
            listBox.addView(row);
        }
        updateCount.run();

        search.addTextChangedListener(new SimpleTextWatcher(() -> {
            String q = search.getText().toString().trim();
            for (int i = 0; i < ordered.size(); i++) {
                PickerItem item = ordered.get(i);
                boolean show;
                if (q.isEmpty()) {
                    show = true;
                } else {
                    SmartScoreEngine.RankResult rr = SmartScoreEngine.computeSearchRank(
                            q, item.candidate, checkedLower.contains(item.idLower) ? 0.3 : 0.0, 0.0);
                    show = rr.tier > 0 || item.idLower.contains(q.toLowerCase(Locale.US));
                }
                rowViews.get(i).setVisibility(show ? View.VISIBLE : View.GONE);
            }
        }));

        AlertDialog dialog = new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(root)
                .setNeutralButton("清空已选", (d, which) -> {
                    Set<String> merged = new LinkedHashSet<>(customPreserved);
                    callback.onConfirm(merged);
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("确定并保存", (d, which) -> {
                    Set<String> merged = new LinkedHashSet<>(customPreserved);
                    for (int i = 0; i < ordered.size(); i++) {
                        if (rowBoxes.get(i).isChecked()) {
                            merged.add(ordered.get(i).id);
                        }
                    }
                    callback.onConfirm(merged);
                })
                .create();
        dialog.setOnDismissListener(d -> pickerOpen = false);
        dialog.show();
    }

    private List<PickerItem> loadInstalledAndroidApps() {
        PackageManager pm = act.getPackageManager();
        Map<String, PickerItem> byPkg = new LinkedHashMap<>();
        try {
            LauncherApps la = (LauncherApps) act.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            if (la != null) {
                List<LauncherActivityInfo> infos = la.getActivityList(null,
                        UserHandle.getUserHandleForUid(Process.myUid()));
                if (infos != null) {
                    for (LauncherActivityInfo info : infos) {
                        if (info == null || info.getComponentName() == null) continue;
                        String pkg = info.getComponentName().getPackageName();
                        if (pkg == null || byPkg.containsKey(pkg)) continue;
                        if (AncsPolicy.isLoopbackPackage(pkg, MainHook.PKG_SELF)) continue;
                        CharSequence lbl = info.getLabel();
                        Drawable icon = null;
                        try {
                            icon = info.getIcon(0);
                        } catch (Throwable ignored) {
                        }
                        byPkg.put(pkg, new PickerItem(lbl != null ? lbl.toString() : pkg, pkg, icon));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        if (byPkg.isEmpty()) {
            try {
                Intent intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
                if (resolved != null) {
                    for (ResolveInfo ri : resolved) {
                        if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (byPkg.containsKey(pkg) || AncsPolicy.isLoopbackPackage(pkg, MainHook.PKG_SELF)) continue;
                        CharSequence lbl = ri.loadLabel(pm);
                        Drawable icon = null;
                        try {
                            icon = ri.loadIcon(pm);
                        } catch (Throwable ignored) {
                        }
                        byPkg.put(pkg, new PickerItem(lbl != null ? lbl.toString() : pkg, pkg, icon));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        List<PickerItem> out = new ArrayList<>(byPkg.values());
        final Collator collator = Collator.getInstance();
        Collections.sort(out, new Comparator<PickerItem>() {
            @Override
            public int compare(PickerItem a, PickerItem b) {
                int c = collator.compare(a.label, b.label);
                return c != 0 ? c : a.id.compareTo(b.id);
            }
        });
        return out;
    }

    @SuppressWarnings("deprecation")
    private SharedPreferences openPrefs() {
        try {
            SharedPreferences sp = act.getSharedPreferences(AncsPolicy.PREFS_NAME, Context.MODE_WORLD_READABLE);
            worldReadableOk = true;
            return sp;
        } catch (SecurityException e) {
            worldReadableOk = false;
            return act.getSharedPreferences(AncsPolicy.PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    private void loadConfig() {
        SharedPreferences sp = openPrefs();
        swMaster.setChecked(sp.getBoolean(AncsPolicy.KEY_MASTER, true));
        swUnlockIn.setChecked(sp.getBoolean(AncsPolicy.KEY_UNLOCK_INCOMING, true));
        swSuppressStale.setChecked(sp.getBoolean(AncsPolicy.KEY_SUPPRESS_STALE, true));
        swDedup.setChecked(sp.getBoolean(AncsPolicy.KEY_DEDUP_ENABLED, true));
        swLocalIcons.setChecked(sp.getBoolean(AncsPolicy.KEY_LOCAL_ICONS, true));
        swUnlockOut.setChecked(sp.getBoolean(AncsPolicy.KEY_UNLOCK_OUTGOING, true));
        swOutOnlyLocked.setChecked(sp.getBoolean(AncsPolicy.KEY_OUTGOING_ONLY_LOCKED, true));
        etStaleSeconds.setText(String.valueOf(
                sp.getLong(AncsPolicy.KEY_STALE_SECONDS, AncsPolicy.DEFAULT_STALE_SECONDS)));

        inboundMode = AncsPolicy.normalizeFilterMode(
                sp.getString(AncsPolicy.KEY_INBOUND_MODE, AncsPolicy.MODE_BLACKLIST));
        inboundBlockedDraft = sp.getString(AncsPolicy.KEY_BLOCKED_BUNDLES, "");
        inboundAllowedDraft = sp.getString(AncsPolicy.KEY_ALLOWED_BUNDLES, "");

        outboundMode = AncsPolicy.normalizeFilterMode(
                sp.getString(AncsPolicy.KEY_OUTBOUND_MODE, AncsPolicy.MODE_BLACKLIST));
        outboundBlockedDraft = sp.getString(AncsPolicy.KEY_OUTBOUND_BLOCKED_PKGS, "");
        outboundAllowedDraft = sp.getString(AncsPolicy.KEY_OUTBOUND_ALLOWED_PKGS, "");

        bindFilterEditorsFromDrafts();
        refreshStatusBadge();
    }

    private void refreshStatusBadge() {
        if (statusBadge == null) return;
        if (worldReadableOk) {
            statusBadge.setText(ui.pick("● XSHARED READY", "配置通道就绪"));
            statusBadge.setTextColor(ui.green);
        } else {
            statusBadge.setText(ui.pick("○ ENABLE IN VECTOR", "需在 Vector 启用"));
            statusBadge.setTextColor(ui.muted);
        }
    }

    private void saveConfig(boolean showToast) {
        syncCurrentDraftsFromInputs();
        long staleSec = AncsPolicy.DEFAULT_STALE_SECONDS;
        try {
            String raw = etStaleSeconds.getText().toString().trim();
            if (!raw.isEmpty()) {
                staleSec = AncsPolicy.clampStaleSeconds(Long.parseLong(raw));
            }
        } catch (NumberFormatException ignored) {
        }
        etStaleSeconds.setText(String.valueOf(staleSec));
        SharedPreferences sp = openPrefs();
        boolean ok = sp.edit()
                .putBoolean(AncsPolicy.KEY_MASTER, swMaster.isChecked())
                .putBoolean(AncsPolicy.KEY_UNLOCK_INCOMING, swUnlockIn.isChecked())
                .putBoolean(AncsPolicy.KEY_SUPPRESS_STALE, swSuppressStale.isChecked())
                .putBoolean(AncsPolicy.KEY_DEDUP_ENABLED, swDedup.isChecked())
                .putBoolean(AncsPolicy.KEY_LOCAL_ICONS, swLocalIcons.isChecked())
                .putBoolean(AncsPolicy.KEY_UNLOCK_OUTGOING, swUnlockOut.isChecked())
                .putBoolean(AncsPolicy.KEY_OUTGOING_ONLY_LOCKED, swOutOnlyLocked.isChecked())
                .putLong(AncsPolicy.KEY_STALE_SECONDS, staleSec)
                .putString(AncsPolicy.KEY_INBOUND_MODE, inboundMode)
                .putString(AncsPolicy.KEY_BLOCKED_BUNDLES, inboundBlockedDraft.trim())
                .putString(AncsPolicy.KEY_ALLOWED_BUNDLES, inboundAllowedDraft.trim())
                .putString(AncsPolicy.KEY_OUTBOUND_MODE, outboundMode)
                .putString(AncsPolicy.KEY_OUTBOUND_BLOCKED_PKGS, outboundBlockedDraft.trim())
                .putString(AncsPolicy.KEY_OUTBOUND_ALLOWED_PKGS, outboundAllowedDraft.trim())
                .commit();
        refreshStatusBadge();
        if (showToast) {
            Toast.makeText(act, ok ? "ANCS 配置已保存（约 3 秒内热生效）" : "保存失败", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onResume() {
        loadConfig();
    }

    @Override
    public void onPause() {
    }

    @Override
    public void beforeRestart() {
        saveConfig(false);
    }

    @Override
    public void afterRestart() {
        refreshStatusBadge();
    }

    private static final class SimpleTextWatcher implements TextWatcher {
        private final Runnable onChange;

        SimpleTextWatcher(Runnable onChange) {
            this.onChange = onChange;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }

        @Override
        public void afterTextChanged(Editable s) {
            onChange.run();
        }
    }
}
