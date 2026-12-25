package com.ooxxcc.hypertweaks.search;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.ooxxcc.evaui.EvaUi;
import com.ooxxcc.hypertweaks.MainActivity;
import com.ooxxcc.hypertweaks.ScopeRestarter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 全局搜索增强（Google 搜索直达 + 本地 Spotlight 智能排序）标签页控制器。
 */
public final class SearchTabController implements MainActivity.TabController {

    private Activity act;
    private EvaUi ui;
    private TextView mStatusBadge;
    private TextView mStatusBody;
    private TextView mGrantBtn;
    private Switch mSwGoogleEngine;
    private Switch mSwGoogleBrowser;
    private Switch mSwBlockH5Suggest;
    private Switch mSwRec;
    private Switch mSwAds;
    private Switch mSwRank;
    private Switch mSwNotify;
    private EditText mEtRecency;
    private EditText mEtFreq;
    private EditText mEtSlot;
    private EditText mEtLoc;
    private EditText mEtBlacklist;
    private TextView mRecPreview;
    private TextView mTraceView;
    private AlertDialog mAlgoDialog;
    private TextView mDlgParamsView;
    private TextView mDlgZkwView;
    private TextView mDlgClicksView;
    private TextView mDlgSearchView;
    private String mAlgoParams = "(等待从全局搜索后台读取实时参数…)";
    private String mAlgoZkwDetail = "(暂无零词推荐拆解)";
    private String mAlgoClickTable = "(暂无点击学习表)";
    private String mAlgoSearchDetail = "(暂无搜索打分拆解)";
    private List<SmartScoreEngine.AppCandidate> mInstalledCandidates;
    private boolean mRegistered = false;
    private boolean mFormHydrated = false;
    private String mExpectedNonce = "";
    private String mPendingSaveNonce = "";

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !SearchPlusHook.ACTION_STATE_RESULT.equals(intent.getAction())) {
                return;
            }
            String nonce = intent.getStringExtra(SearchPlusHook.EXTRA_QUERY_NONCE);
            if (mExpectedNonce.isEmpty() || !mExpectedNonce.equals(nonce)) {
                return;
            }
            renderState(intent, nonce);
        }
    };

    @Override
    public String getTitle() {
        return "全局搜索";
    }

    @Override
    public String getEvaTitle() {
        return "02 SEARCH";
    }

    @Override
    public String[] getTargetPackages() {
        return new String[]{SearchPlusHook.PKG_QSB};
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
        head.addView(ui.mono(ui.pick("STATUS // QSB HOST LINK", "全局搜索运行状态"),
                ui.isEva() ? 9.5f : 12.5f, ui.accent, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mStatusBadge = ui.chip(ui.pick("○ SYNCING", "同步中"), ui.surface, ui.muted, ui.border);
        mStatusBadge.setOnClickListener(v -> openUsageAccessSettings());
        head.addView(mStatusBadge);
        statusCard.addView(head);

        mStatusBody = ui.text("正在连接全局搜索进程（com.android.quicksearchbox）…", 12.5f, ui.text, false);
        mStatusBody.setLineSpacing(ui.dp(2), 1f);
        mStatusBody.setPadding(0, ui.dp(6), 0, 0);
        statusCard.addView(mStatusBody, ui.lpMatchWrap(0, 8));

        mGrantBtn = ui.primaryButton(ui.pick("GRANT USAGE ACCESS // 授予使用情况权限", "授予使用情况访问权限"));
        mGrantBtn.setOnClickListener(v -> openUsageAccessSettings());
        mGrantBtn.setVisibility(UsageStatsProvider.hasUsageStatsPermission(act) ? View.GONE : View.VISIBLE);
        statusCard.addView(mGrantBtn, ui.lpMatchWrap(0, 8));

        TextView guide = ui.text(
                "作用域：搜索（com.android.quicksearchbox）。授予使用情况访问权限后重启全局搜索即可生效。",
                11.5f, ui.muted, false);
        guide.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        guide.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        statusCard.addView(guide, ui.lpMatchWrap(0, 8));

        TextView restartBtn = ui.secondaryButton(ui.pick("REBOOT // 重启全局搜索", "重启全局搜索"));
        restartBtn.setOnClickListener(v -> ScopeRestarter.restartPackages(
                act, restartBtn, getTargetPackages(), this::persistLocalConfig, this::afterRestart));
        statusCard.addView(restartBtn);
        page.addView(statusCard);

        page.addView(ui.sectionHeader("Google 网页搜索与联想拦截", "WEB.SEARCH"));
        LinearLayout googleCard = ui.card();
        mSwGoogleEngine = new Switch(act);
        mSwGoogleEngine.setChecked(true);
        googleCard.addView(ui.switchRow("G", ui.accent,
                "默认切换为 Google 搜索引擎",
                "自动注入并锁定 Google；关闭后重启全局搜索彻底还原", mSwGoogleEngine));
        googleCard.addView(ui.divider());

        mSwGoogleBrowser = new Switch(act);
        mSwGoogleBrowser.setChecked(true);
        googleCard.addView(ui.switchRow("BRW", 0xFF34C759,
                "用系统默认浏览器打开搜索结果",
                "兼容新版全局搜索，拒绝强制跳内置浏览器", mSwGoogleBrowser));
        googleCard.addView(ui.divider());

        mSwBlockH5Suggest = new Switch(act);
        mSwBlockH5Suggest.setChecked(true);
        googleCard.addView(ui.switchRow("BLK", 0xFFFF9500,
                "本地屏蔽 H5 云端热词联想",
                "拦截 /searchapi/gsSugword，不上传搜索词", mSwBlockH5Suggest));
        page.addView(googleCard);

        page.addView(ui.sectionHeader("本地 Spotlight 推荐与搜索排序", "RANKING"));
        LinearLayout smartCard = ui.card();
        mSwRec = new Switch(act);
        mSwRec.setChecked(true);
        smartCard.addView(ui.switchRow("REC", 0xFF5856D6,
                "下拉零词多维智能推荐",
                "频次、时段熵、位置、连续应用转移、每日缺口与硬件场景融合，免疫云端覆盖", mSwRec));
        smartCard.addView(ui.divider());

        mSwAds = new Switch(act);
        mSwAds.setChecked(true);
        smartCard.addView(ui.switchRow("AD", ui.red,
                "干掉推荐栏广告与小游戏",
                "拦截云端下载推广位和内置小游戏插槽", mSwAds));
        smartCard.addView(ui.divider());

        mSwRank = new Switch(act);
        mSwRank.setChecked(true);
        smartCard.addView(ui.switchRow("TOP", 0xFF06B6D4,
                "全量召回补齐 + Spotlight 多重匹配重排",
                "支持包名/简全混拼/首字母/错字补召回，3 天点击 Top Hit 学习，清零云端热度", mSwRank));
        smartCard.addView(ui.divider());

        mSwNotify = new Switch(act);
        mSwNotify.setChecked(true);
        smartCard.addView(ui.switchRow("NTF", 0xFF8E8E93,
                "关闭未读通知强行置顶",
                "防止偶发通知把高频常用 App 顶出前排", mSwNotify));
        page.addView(smartCard);

        page.addView(ui.sectionHeader("推荐权重与黑名单", "WEIGHTS"));
        LinearLayout tuneCard = ui.card();
        tuneCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        LinearLayout wRow = new LinearLayout(act);
        wRow.setOrientation(LinearLayout.HORIZONTAL);
        mEtRecency = addWeightCol(wRow, "最近", "25", true);
        mEtFreq = addWeightCol(wRow, "频次", "35", true);
        mEtSlot = addWeightCol(wRow, "时段", "20", true);
        mEtLoc = addWeightCol(wRow, "位置", "20", false);
        tuneCard.addView(wRow, ui.lpMatchWrap(0, 12));

        tuneCard.addView(ui.mono(ui.pick("BLACKLIST // 推荐栏黑名单包名（逗号或换行分隔）", "推荐栏黑名单包名（逗号或换行分隔）"),
                ui.isEva() ? 10.5f : 12f, ui.muted, false), ui.lpMatchWrap(0, 6));
        mEtBlacklist = new EditText(act);
        mEtBlacklist.setHint(ui.pick("> com.example.rareapp", "com.example.rareapp"));
        mEtBlacklist.setHintTextColor(ui.muted);
        mEtBlacklist.setTextColor(ui.text);
        mEtBlacklist.setTextSize(ui.isEva() ? 12.5f : 13.5f);
        mEtBlacklist.setTypeface(ui.isEva() ? Typeface.MONOSPACE : Typeface.DEFAULT);
        mEtBlacklist.setMinLines(2);
        mEtBlacklist.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        mEtBlacklist.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        tuneCard.addView(mEtBlacklist, ui.lpMatchWrap(0, 14));

        TextView saveBtn = ui.primaryButton(ui.pick("COMMIT // 保存并同步到全局搜索", "保存并同步到全局搜索"));
        saveBtn.setOnClickListener(v -> saveConfig());
        tuneCard.addView(saveBtn, ui.lpMatchWrap(0, 8));

        LinearLayout opRow = new LinearLayout(act);
        opRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView syncBtn = ui.secondaryButton(ui.pick("RECALC // 重算推荐", "重算推荐"));
        syncBtn.setOnClickListener(v -> {
            sendQsbAction(SearchPlusHook.ACTION_FORCE_SYNC);
            Toast.makeText(act, "已触发重新同步与打分", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams op1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        op1.rightMargin = ui.dp(6);
        opRow.addView(syncBtn, op1);

        TextView clearBtn = ui.secondaryButton(ui.pick("PURGE // 清空样本", "清空历史样本"));
        clearBtn.setOnClickListener(v -> {
            sendQsbAction(SearchPlusHook.ACTION_CLEAR_DATA);
            Toast.makeText(act, "已清空历史样本，将从当前时刻起重新学习", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams op2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        op2.leftMargin = ui.dp(6);
        opRow.addView(clearBtn, op2);
        tuneCard.addView(opRow);
        page.addView(tuneCard);

        page.addView(ui.sectionHeader("实时诊断", "TELEMETRY"));
        LinearLayout diagCard = ui.card();
        diagCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        diagCard.addView(ui.mono(ui.pick("TOP-12 // 推荐打分", "推荐打分 TOP-12"),
                ui.isEva() ? 10.5f : 12.5f, ui.accent, true), ui.lpMatchWrap(0, 6));
        mRecPreview = ui.mono(ui.pick("// 等待读取…", "等待读取…"), 11f, ui.text, false);
        mRecPreview.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        mRecPreview.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        diagCard.addView(mRecPreview, ui.lpMatchWrap(0, 12));

        diagCard.addView(ui.mono(ui.pick("TRACE // 最近本地搜索重排记录", "最近本地搜索重排记录"),
                ui.isEva() ? 10.5f : 12.5f, ui.accent, true), ui.lpMatchWrap(0, 6));
        mTraceView = ui.mono(ui.pick("// 暂无搜索记录", "暂无搜索记录"), 11f, ui.muted, false);
        mTraceView.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        mTraceView.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        diagCard.addView(mTraceView, ui.lpMatchWrap(0, 12));

        TextView algoBtn = ui.secondaryButton(ui.pick("INSPECT // 查看内部算法细节与模拟试算", "查看内部算法细节与模拟试算"));
        algoBtn.setOnClickListener(v -> showAlgorithmInspectorDialog());
        diagCard.addView(algoBtn);
        page.addView(diagCard);

        loadLocalUiConfig();
        return page;
    }

    @Override
    public void onResume() {
        if (!mRegistered) {
            IntentFilter f = new IntentFilter(SearchPlusHook.ACTION_STATE_RESULT);
            if (Build.VERSION.SDK_INT >= 33) {
                act.registerReceiver(mReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                act.registerReceiver(mReceiver, f);
            }
            mRegistered = true;
        }
        if (UsageStatsProvider.hasUsageStatsPermission(act)) {
            sendQsbAction(SearchPlusHook.ACTION_FORCE_SYNC);
        } else {
            sendQsbAction(SearchPlusHook.ACTION_QUERY_STATE);
        }
    }

    @Override
    public void onPause() {
        if (mAlgoDialog != null && mAlgoDialog.isShowing()) {
            mAlgoDialog.dismiss();
        }
        mAlgoDialog = null;
        if (mRegistered) {
            act.unregisterReceiver(mReceiver);
            mRegistered = false;
        }
    }

    @Override
    public void beforeRestart() {
        persistLocalConfig();
    }

    @Override
    public void afterRestart() {
        if (mStatusBadge != null) {
            mStatusBadge.postDelayed(() -> sendQsbAction(SearchPlusHook.ACTION_QUERY_STATE), 900L);
        }
    }

    private EditText addWeightCol(LinearLayout row, String label, String def, boolean gap) {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView lb = ui.text(label, 12, ui.muted, false);
        lb.setGravity(Gravity.CENTER);
        col.addView(lb, ui.lpMatchWrap(0, 4));
        EditText et = new EditText(act);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setGravity(Gravity.CENTER);
        et.setText(def);
        et.setTextColor(ui.text);
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8));
        et.setBackground(ui.rounded(ui.surface, 0, 10));
        col.addView(et);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (gap) lp.rightMargin = ui.dp(8);
        row.addView(col, lp);
        return et;
    }

    private void loadLocalUiConfig() {
        SharedPreferences p = act.getSharedPreferences(UsageStatsProvider.UI_CONFIG_PREF, Context.MODE_PRIVATE);
        if (!p.getBoolean(UsageStatsProvider.KEY_HAS_SAVED, false)) return;
        mSwGoogleEngine.setChecked(p.getBoolean(SearchPlusHook.KEY_ENABLE_GOOGLE_ENGINE, true));
        mSwGoogleBrowser.setChecked(p.getBoolean(SearchPlusHook.KEY_ENABLE_GOOGLE_BROWSER, true));
        mSwBlockH5Suggest.setChecked(p.getBoolean(SearchPlusHook.KEY_BLOCK_H5_SUGGEST, true));
        mSwRec.setChecked(p.getBoolean(SearchPlusHook.KEY_ENABLE_REC, true));
        mSwAds.setChecked(p.getBoolean(SearchPlusHook.KEY_BLOCK_ADS, true));
        mSwRank.setChecked(p.getBoolean(SearchPlusHook.KEY_ENABLE_RANK, true));
        mSwNotify.setChecked(p.getBoolean(SearchPlusHook.KEY_BLOCK_NOTIFY_PIN, true));
        mEtRecency.setText(String.valueOf(p.getInt(SearchPlusHook.KEY_W_RECENCY, 25)));
        mEtFreq.setText(String.valueOf(p.getInt(SearchPlusHook.KEY_W_FREQ, 35)));
        mEtSlot.setText(String.valueOf(p.getInt(SearchPlusHook.KEY_W_SLOT, 20)));
        mEtLoc.setText(String.valueOf(p.getInt(SearchPlusHook.KEY_W_LOC, 20)));
        mEtBlacklist.setText(p.getString(SearchPlusHook.KEY_BLACKLIST, ""));
        mFormHydrated = true;
    }

    private void persistLocalConfig() {
        SharedPreferences.Editor ed = act.getSharedPreferences(
                UsageStatsProvider.UI_CONFIG_PREF, Context.MODE_PRIVATE).edit();
        ed.putBoolean(UsageStatsProvider.KEY_HAS_SAVED, true);
        ed.putBoolean(SearchPlusHook.KEY_ENABLE_GOOGLE_ENGINE, mSwGoogleEngine.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_ENABLE_GOOGLE_BROWSER, mSwGoogleBrowser.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_BLOCK_H5_SUGGEST, mSwBlockH5Suggest.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_ENABLE_REC, mSwRec.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_BLOCK_ADS, mSwAds.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_ENABLE_RANK, mSwRank.isChecked());
        ed.putBoolean(SearchPlusHook.KEY_BLOCK_NOTIFY_PIN, mSwNotify.isChecked());
        ed.putInt(SearchPlusHook.KEY_W_RECENCY, clampWeight(parseInt(mEtRecency.getText().toString(), 25)));
        ed.putInt(SearchPlusHook.KEY_W_FREQ, clampWeight(parseInt(mEtFreq.getText().toString(), 35)));
        ed.putInt(SearchPlusHook.KEY_W_SLOT, clampWeight(parseInt(mEtSlot.getText().toString(), 20)));
        ed.putInt(SearchPlusHook.KEY_W_LOC, clampWeight(parseInt(mEtLoc.getText().toString(), 20)));
        ed.putString(SearchPlusHook.KEY_BLACKLIST, mEtBlacklist.getText().toString().trim());
        ed.commit();
    }

    private void renderState(Intent i, String nonce) {
        boolean usageOk = i.getBooleanExtra("usage_ok", false);
        boolean selfGranted = UsageStatsProvider.hasUsageStatsPermission(act);
        int totalEvents = i.getIntExtra("total_events", 0);
        int locEvents = i.getIntExtra("loc_events", 0);
        int blockedH5 = i.getIntExtra("google_blocked_count", 0);
        int extraRecalls = i.getIntExtra("extra_recall_count", 0);
        int queryClicks = i.getIntExtra("query_click_count", 0);
        String curLoc = i.getStringExtra("cur_loc");
        String curSlot = i.getStringExtra("cur_time_slot");

        boolean ready = usageOk || (selfGranted && totalEvents > 0);
        mStatusBadge.setText(ready ? ui.pick("● ONLINE", "运行中") : ui.pick("! PERM", "待授权"));
        mStatusBadge.setTextColor(ready ? ui.green : ui.red);
        mStatusBadge.setBackground(ui.rounded(ready ? ui.greenSoft : ui.redSoft, ready ? ui.green : ui.red, 999));
        mGrantBtn.setVisibility(selfGranted ? View.GONE : View.VISIBLE);

        mStatusBody.setText("使用统计权限：" + (ready ? "已就绪"
                : (selfGranted ? "本应用已授权，点击「重算推荐」或重开搜索生效" : "未授权（请为 HyperTweaks 打开使用情况访问权限）"))
                + "\n本地样本：" + totalEvents + " 条（场景 " + locEvents + " 条） · 点击记忆 " + queryClicks + " 项"
                + "\n拦截云联想 " + blockedH5 + " 次 · 补召回 " + extraRecalls + " 条"
                + "\n当前场景：" + (curSlot != null ? curSlot : "-") + " · " + (curLoc != null ? curLoc : "-"));

        boolean isSaveAck = i.getBooleanExtra(SearchPlusHook.EXTRA_SAVE_ACK, false)
                && !mPendingSaveNonce.isEmpty() && mPendingSaveNonce.equals(nonce);
        if (isSaveAck) {
            mPendingSaveNonce = "";
            Toast.makeText(act, "全局搜索已确认配置生效", Toast.LENGTH_SHORT).show();
        }

        if (!mFormHydrated) {
            mSwGoogleEngine.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_ENABLE_GOOGLE_ENGINE, true));
            mSwGoogleBrowser.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_ENABLE_GOOGLE_BROWSER, true));
            mSwBlockH5Suggest.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_BLOCK_H5_SUGGEST, true));
            mSwRec.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_ENABLE_REC, true));
            mSwAds.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_BLOCK_ADS, true));
            mSwRank.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_ENABLE_RANK, true));
            mSwNotify.setChecked(i.getBooleanExtra(SearchPlusHook.KEY_BLOCK_NOTIFY_PIN, true));
            mEtRecency.setText(String.valueOf(i.getIntExtra(SearchPlusHook.KEY_W_RECENCY, 25)));
            mEtFreq.setText(String.valueOf(i.getIntExtra(SearchPlusHook.KEY_W_FREQ, 35)));
            mEtSlot.setText(String.valueOf(i.getIntExtra(SearchPlusHook.KEY_W_SLOT, 20)));
            mEtLoc.setText(String.valueOf(i.getIntExtra(SearchPlusHook.KEY_W_LOC, 20)));
            String bl = i.getStringExtra(SearchPlusHook.KEY_BLACKLIST);
            mEtBlacklist.setText(bl != null ? bl : "");
            mFormHydrated = true;
        }
        String rec = i.getStringExtra("rec_preview");
        if (rec != null) mRecPreview.setText(rec);
        String tr = i.getStringExtra("search_traces");
        if (tr != null) mTraceView.setText(tr);

        String ap = i.getStringExtra("algo_params");
        if (ap != null) mAlgoParams = ap;
        String az = i.getStringExtra("algo_zkw_detail");
        if (az != null) mAlgoZkwDetail = az;
        String ac = i.getStringExtra("algo_click_table");
        if (ac != null) mAlgoClickTable = ac;
        String as = i.getStringExtra("algo_search_detail");
        if (as != null) mAlgoSearchDetail = as;
        syncInspectorViews();
    }

    private void syncInspectorViews() {
        if (mAlgoDialog == null || !mAlgoDialog.isShowing()) return;
        if (mDlgParamsView != null) mDlgParamsView.setText(mAlgoParams);
        if (mDlgZkwView != null) mDlgZkwView.setText(mAlgoZkwDetail);
        if (mDlgClicksView != null) mDlgClicksView.setText(mAlgoClickTable);
        if (mDlgSearchView != null) mDlgSearchView.setText(mAlgoSearchDetail);
    }

    private void showAlgorithmInspectorDialog() {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        if (mAlgoDialog != null && mAlgoDialog.isShowing()) return;

        sendQsbAction(SearchPlusHook.ACTION_QUERY_STATE);

        ScrollView scroll = new ScrollView(act);
        scroll.setBackgroundColor(ui.bg);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(14));

        LinearLayout actionRow = new LinearLayout(act);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView refreshBtn = ui.primaryButton(ui.pick("SYNC // 刷新实时数据", "刷新实时数据"));
        refreshBtn.setOnClickListener(v -> {
            sendQsbAction(SearchPlusHook.ACTION_FORCE_SYNC);
            Toast.makeText(act, "已请求全局搜索刷新后台数据", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.rightMargin = ui.dp(6);
        actionRow.addView(refreshBtn, rlp);

        TextView copyBtn = ui.secondaryButton(ui.pick("COPY // 复制报告", "复制诊断文本"));
        copyBtn.setOnClickListener(v -> {
            String full = "=== 运行参数与常量 ===\n" + mAlgoParams
                    + "\n\n=== 下拉零词 ATX 7 维拆解 ===\n" + mAlgoZkwDetail
                    + "\n\n=== 端侧点击学习表 (3d/7d) ===\n" + mAlgoClickTable
                    + "\n\n=== 最近搜索逐候选拆解 ===\n" + mAlgoSearchDetail;
            try {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("HyperTweaksAlgo", full));
                    Toast.makeText(act, "已复制内部算法诊断报告", Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable ignored) {
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = ui.dp(6);
        actionRow.addView(copyBtn, clp);
        body.addView(actionRow, ui.lpMatchWrap(0, 10));

        // 实时本地算法模拟试算（使用已安装桌面应用，覆盖中文/拼音首字母/包名/错字容错）
        body.addView(ui.mono(ui.pick("SIMULATOR // 本地实时试算（拼音首字母 / 简全混拼 / 包名）", "本地实时试算（拼音首字母 / 简全混拼 / 包名）"),
                11f, ui.accent, true), ui.lpMatchWrap(0, 4));
        EditText simInput = new EditText(act);
        simInput.setHint(ui.pick("> 输入测试词，如 zfb / zhifb / tencent", "输入测试词，如 zfb / zhifb / tencent"));
        simInput.setHintTextColor(ui.muted);
        simInput.setTextColor(ui.text);
        simInput.setTextSize(13f);
        simInput.setSingleLine(true);
        simInput.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        simInput.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        body.addView(simInput, ui.lpMatchWrap(0, 6));

        final TextView simOutput = makeInspectorBlock("输入任意查询词（如 zfb / wx / tencent），即刻查看宏层级、匹配维度与得分拆解");
        body.addView(simOutput, ui.lpMatchWrap(0, 10));

        simInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                simOutput.setText(runLocalSimulation(s == null ? "" : s.toString()));
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        body.addView(ui.mono(ui.pick("01 PARAMS // 运行参数、上下文与算法常量", "1. 运行参数、当前上下文与算法常量"),
                11f, ui.accent, true), ui.lpMatchWrap(0, 4));
        mDlgParamsView = makeInspectorBlock(mAlgoParams);
        body.addView(mDlgParamsView, ui.lpMatchWrap(0, 10));

        body.addView(ui.mono(ui.pick("02 ZKW // 下拉零词 7 维完整拆解", "2. 下拉零词 7 维完整拆解（TOP-12）"),
                11f, ui.accent, true), ui.lpMatchWrap(0, 4));
        mDlgZkwView = makeInspectorBlock(mAlgoZkwDetail);
        body.addView(mDlgZkwView, ui.lpMatchWrap(0, 10));

        body.addView(ui.mono(ui.pick("03 CLICKS // 端侧点击学习表 (3d/7d)", "3. 端侧点击学习表（3 天精确 Top Hit / 7 天衰减）"),
                11f, ui.accent, true), ui.lpMatchWrap(0, 4));
        mDlgClicksView = makeInspectorBlock(mAlgoClickTable);
        body.addView(mDlgClicksView, ui.lpMatchWrap(0, 10));

        body.addView(ui.mono(ui.pick("04 SEARCH // 最近搜索逐候选拆解", "4. 最近搜索逐候选打分拆解"),
                11f, ui.accent, true), ui.lpMatchWrap(0, 4));
        mDlgSearchView = makeInspectorBlock(mAlgoSearchDetail);
        body.addView(mDlgSearchView, ui.lpMatchWrap(0, 4));

        scroll.addView(body);

        AlertDialog dialog = new AlertDialog.Builder(act)
                .setTitle(ui.pick("ALGO TELEMETRY // 内部算法细节", "内部算法细节"))
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .create();
        dialog.setOnDismissListener(d -> {
            mAlgoDialog = null;
            mDlgParamsView = null;
            mDlgZkwView = null;
            mDlgClicksView = null;
            mDlgSearchView = null;
        });
        mAlgoDialog = dialog;
        dialog.show();
    }

    private TextView makeInspectorBlock(String text) {
        TextView tv = ui.mono(text, 10.5f, ui.text, false);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(ui.dp(2), 1f);
        tv.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        tv.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        return tv;
    }

    private String runLocalSimulation(String rawQuery) {
        String q = rawQuery == null ? "" : rawQuery.trim();
        if (q.isEmpty()) {
            return "输入任意查询词（如 zfb / wx / tencent），即刻查看宏层级、匹配维度与得分拆解";
        }
        List<SmartScoreEngine.AppCandidate> cands = loadInstalledCandidates();
        List<SimHit> hits = new ArrayList<>();
        for (SmartScoreEngine.AppCandidate c : cands) {
            SmartScoreEngine.RankResult rr = SmartScoreEngine.computeSearchRank(
                    q, c, 0.5, 0.5, SmartScoreEngine.QueryClickSignal.NONE);
            if (rr.tier > 0) {
                hits.add(new SimHit(c, rr));
            }
        }
        if (hits.isEmpty()) {
            return "未命中已安装桌面应用（提示：支持中文、拼音首字母简写如 zfb/wx、包名段与长词 >=4 错字容错）";
        }
        Collections.sort(hits, (a, b) -> Double.compare(b.rr.finalScore, a.rr.finalScore));
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "命中 %d 个应用（演示假定个人频次/近期均为 0.50）：\n", hits.size()));
        int cap = Math.min(6, hits.size());
        for (int i = 0; i < cap; i++) {
            SimHit h = hits.get(i);
            sb.append(String.format(Locale.US,
                    "#%d %s (%s)\n   总%.0f = 宏%.0f + 词%.0f(×%.2f) + 个%.0f(×%.2f) | 命中:%s (维%d)\n",
                    i + 1, h.cand.title, h.cand.pkg,
                    h.rr.finalScore, h.rr.baseTierScore,
                    h.rr.matchBonus, h.rr.lengthMatchScale,
                    h.rr.personalPart, h.rr.lengthPersonalScale,
                    h.rr.hitTagsSummary, h.rr.matchedDims));
        }
        return sb.toString().trim();
    }

    private List<SmartScoreEngine.AppCandidate> loadInstalledCandidates() {
        if (mInstalledCandidates != null) return mInstalledCandidates;
        List<SmartScoreEngine.AppCandidate> list = new ArrayList<>();
        try {
            LauncherApps la = (LauncherApps) act.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            List<LauncherActivityInfo> infos = la != null
                    ? la.getActivityList(null, UserHandle.getUserHandleForUid(Process.myUid()))
                    : null;
            if (infos != null) {
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (LauncherActivityInfo info : infos) {
                    if (info == null || info.getComponentName() == null) continue;
                    String pkg = info.getComponentName().getPackageName();
                    if (pkg == null || !seen.add(pkg)) continue;
                    CharSequence lb = info.getLabel();
                    String title = lb != null ? lb.toString() : pkg;
                    list.add(new SmartScoreEngine.AppCandidate(pkg, title, null, "", "", "", null, null, 0.0, 0.0));
                }
            }
        } catch (Throwable ignored) {
        }
        mInstalledCandidates = list;
        return list;
    }

    private static final class SimHit {
        final SmartScoreEngine.AppCandidate cand;
        final SmartScoreEngine.RankResult rr;

        SimHit(SmartScoreEngine.AppCandidate cand, SmartScoreEngine.RankResult rr) {
            this.cand = cand;
            this.rr = rr;
        }
    }

    private void saveConfig() {
        persistLocalConfig();
        mFormHydrated = true;
        final String nonce = sendQsbAction(SearchPlusHook.ACTION_UPDATE_CONFIG);
        mPendingSaveNonce = nonce;
        Toast.makeText(act, "已保存本地配置，等待全局搜索确认…", Toast.LENGTH_SHORT).show();
        if (mStatusBadge != null) {
            mStatusBadge.postDelayed(() -> {
                if (nonce.equals(mPendingSaveNonce)) {
                    mPendingSaveNonce = "";
                    Toast.makeText(act, "已保存到本地（全局搜索当前未响应，请下拉或重启全局搜索加载）",
                            Toast.LENGTH_LONG).show();
                }
            }, 2500L);
        }
    }

    private void openUsageAccessSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            intent.setData(Uri.parse("package:" + act.getPackageName()));
            act.startActivity(intent);
        } catch (Throwable t) {
            try {
                act.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Throwable t2) {
                Toast.makeText(act, "请在系统设置中搜索「使用情况访问权限」并允许「HyperTweaks」",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private String sendQsbAction(String action) {
        String nonce = UUID.randomUUID().toString();
        mExpectedNonce = nonce;
        Intent i = new Intent(action);
        i.setPackage(SearchPlusHook.PKG_QSB);
        i.putExtra(SearchPlusHook.EXTRA_QUERY_NONCE, nonce);
        act.sendBroadcast(i);
        return nonce;
    }

    private static int clampWeight(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
