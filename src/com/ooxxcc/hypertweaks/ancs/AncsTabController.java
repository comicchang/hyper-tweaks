package com.ooxxcc.hypertweaks.ancs;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.ooxxcc.evaui.EvaUi;
import com.ooxxcc.hypertweaks.MainActivity;
import com.ooxxcc.hypertweaks.ScopeRestarter;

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
    private EditText etBlockedBundles;
    private boolean worldReadableOk = false;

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
                "作用域：小米互联通信服务（com.milink.service）。解锁 HyperOS 4 仅放行 4 应用的 ANCS 通知白名单，支持重连旧消息拦截、内存 SHA-256 去重与 "
                        + AncsPolicy.mappedAppCount() + " 款本地 App 离线图标匹配，零额外权限、零外联。",
                11.5f, ui.muted, false);
        desc.setPadding(0, ui.dp(6), 0, 0);
        statusCard.addView(desc);
        page.addView(statusCard, ui.lpMatchWrap(0, 4));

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

        page.addView(ui.sectionHeader("小米 → iPhone 出站转发", "OUTBOUND"));
        LinearLayout outCard = ui.card();
        swUnlockOut = new Switch(act);
        outCard.addView(ui.switchRow("OUT", ui.accent,
                "解锁全应用转发至 iPhone",
                "对已开启同步的 iPhone 放开应用白名单，内置 com.milink.service 回环免疫", swUnlockOut));
        outCard.addView(ui.divider());

        swOutOnlyLocked = new Switch(act);
        outCard.addView(ui.switchRow("LCK", ui.green,
                "仅锁屏或息屏时转发至 iPhone",
                "亮屏使用小米手机时不重复推送至 iPhone，避免双机同响", swOutOnlyLocked));
        page.addView(outCard, ui.lpMatchWrap(0, 4));

        page.addView(ui.sectionHeader("过滤规则与生效", "FILTER"));
        LinearLayout cfgCard = ui.card();
        cfgCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));

        cfgCard.addView(ui.text("陈旧重推阈值（秒，范围 15~3600，默认 90）", 12f, ui.text, true),
                ui.lpMatchWrap(0, 4));
        etStaleSeconds = new EditText(act);
        etStaleSeconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        etStaleSeconds.setTextColor(ui.text);
        etStaleSeconds.setHintTextColor(ui.muted);
        etStaleSeconds.setTextSize(13f);
        etStaleSeconds.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        etStaleSeconds.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        cfgCard.addView(etStaleSeconds, ui.lpMatchWrap(0, 12));

        cfgCard.addView(ui.text("额外屏蔽的 iOS Bundle ID（逗号或换行分隔，已内置防回环屏蔽小米互联服务）", 12f, ui.text, true),
                ui.lpMatchWrap(0, 4));
        etBlockedBundles = new EditText(act);
        etBlockedBundles.setHint("例如：com.apple.mobilecal, com.apple.reminders");
        etBlockedBundles.setMinLines(3);
        etBlockedBundles.setGravity(Gravity.TOP | Gravity.START);
        etBlockedBundles.setTextColor(ui.text);
        etBlockedBundles.setHintTextColor(ui.muted);
        etBlockedBundles.setTextSize(12.5f);
        etBlockedBundles.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        etBlockedBundles.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        cfgCard.addView(etBlockedBundles, ui.lpMatchWrap(0, 14));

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
        etBlockedBundles.setText(sp.getString(AncsPolicy.KEY_BLOCKED_BUNDLES, ""));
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
                .putString(AncsPolicy.KEY_BLOCKED_BUNDLES, etBlockedBundles.getText().toString().trim())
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
}
