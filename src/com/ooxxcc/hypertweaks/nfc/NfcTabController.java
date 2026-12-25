package com.ooxxcc.hypertweaks.nfc;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * NFC 门禁多卡离场轮询标签页控制器。
 */
public final class NfcTabController implements MainActivity.TabController {

    private Activity act;
    private EvaUi ui;
    private TextView mConnBadge;
    private TextView mActiveCardView;
    private TextView mStatusSubView;
    private TextView mRingPreview;
    private Switch mEnableSwitch;
    private Switch mVibrateSwitch;
    private LinearLayout mCardListBox;
    private EditText mRemoveConfirmInput;
    private EditText mCooldownInput;
    private TextView mLogView;

    private final Map<String, String> mAllDoorCards = new LinkedHashMap<>();
    private final List<String> mSelectedRing = new ArrayList<>();
    private boolean mReceiverRegistered = false;
    private boolean mFormHydrated = false;
    private String mExpectedNonce = "";
    private String mPendingSaveNonce = "";

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String nonce = intent.getStringExtra(NfcCycleHook.EXTRA_QUERY_NONCE);
            if (mExpectedNonce.isEmpty() || !mExpectedNonce.equals(nonce)) return;
            String action = intent.getAction();
            if (NfcCycleHook.ACTION_CARDS_RESULT.equals(action)) {
                updateFromResult(intent, nonce);
            } else if (NfcCycleHook.ACTION_TOGGLE_RESULT.equals(action)) {
                String msg = intent.getStringExtra("message");
                Toast.makeText(act, msg != null ? msg : "切换完成", Toast.LENGTH_SHORT).show();
            }
        }
    };

    @Override
    public String getTitle() {
        return "NFC 门禁";
    }

    @Override
    public String getEvaTitle() {
        return "03 NFC";
    }

    @Override
    public String[] getTargetPackages() {
        return new String[]{NfcCycleHook.PKG_NFC, NfcCycleHook.PKG_TSM};
    }

    @Override
    public View buildView(Activity activity, EvaUi evaUi) {
        this.act = activity;
        this.ui = evaUi;

        LinearLayout page = new LinearLayout(act);
        page.setOrientation(LinearLayout.VERTICAL);

        // 当前状态 + 引导
        LinearLayout statusCard = ui.card(ui.accent);
        statusCard.setPadding(ui.dp(14), ui.dp(12), ui.dp(12), ui.dp(12));
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(ui.mono(ui.pick("ACTIVE CARD // CURRENT SLOT", "当前激活门禁卡"),
                ui.isEva() ? 9.5f : 12f, ui.accent, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mConnBadge = ui.chip(ui.pick("○ SYNCING", "同步中"), ui.surface, ui.muted, ui.border);
        head.addView(mConnBadge);
        statusCard.addView(head);

        mActiveCardView = ui.text("正在读取小米智能卡门禁列表…", 16, ui.text, true);
        mActiveCardView.setPadding(0, ui.dp(4), 0, ui.dp(4));
        statusCard.addView(mActiveCardView);
        mStatusSubView = ui.text("作用域：NFC 服务（com.android.nfc）+ 小米智能卡（com.miui.tsmclient）",
                11.5f, ui.muted, false);
        statusCard.addView(mStatusSubView, ui.lpMatchWrap(0, 8));
        TextView guide = ui.text(
                "仅限门禁卡：贴靠读卡器期间锁定当前卡，显式拿开约 0.5 秒并在 SE 切卡落盘后轻震提示，震后放回即可刷下一张；公交卡/银行卡/车钥匙自动排除。",
                11f, ui.muted, false);
        guide.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        guide.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        statusCard.addView(guide);
        page.addView(statusCard, ui.lpMatchWrap(0, 4));

        // 开关
        page.addView(ui.sectionHeader("基础开关", "SWITCH"));
        LinearLayout swCard = ui.card();
        mEnableSwitch = new Switch(act);
        mEnableSwitch.setChecked(true);
        swCard.addView(ui.switchRow("CYC", ui.accent,
                "启用显式离场自动切卡",
                "接触读卡器期间始终锁定当前卡，显式拿开确认离场后切到下一张门禁卡", mEnableSwitch));
        swCard.addView(ui.divider());

        mVibrateSwitch = new Switch(act);
        mVibrateSwitch.setChecked(true);
        swCard.addView(ui.switchRow("VIB", ui.green,
                "离场切卡轻震提示",
                "拿开确认切到下一张卡时轻震一下，提示已备好可再次放回刷卡", mVibrateSwitch));
        page.addView(swCard, ui.lpMatchWrap(0, 4));

        // 轮询队列
        page.addView(ui.sectionHeader("门禁轮询队列", "DOOR.RING"));
        LinearLayout cfgCard = ui.card();
        cfgCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        mRingPreview = ui.mono(ui.pick("RING // 请至少点选 2 张门禁卡", "请至少点选 2 张门禁卡加入轮询"),
                12f, ui.accent, true);
        mRingPreview.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        mRingPreview.setBackground(ui.chamfer(ui.accentSoft, ui.accent, 4));
        cfgCard.addView(mRingPreview, ui.lpMatchWrap(0, 10));

        mCardListBox = new LinearLayout(act);
        mCardListBox.setOrientation(LinearLayout.VERTICAL);
        cfgCard.addView(mCardListBox, ui.lpMatchWrap(0, 12));

        LinearLayout timeRow = new LinearLayout(act);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        mRemoveConfirmInput = addNumField(timeRow, "离场确认 (ms，默认 350)",
                String.valueOf(NfcCycleHook.DEFAULT_REMOVE_CONFIRM_MS), true);
        mCooldownInput = addNumField(timeRow, "切卡冷却 (ms，默认 900)",
                String.valueOf(NfcCycleHook.DEFAULT_COOLDOWN_MS), false);
        cfgCard.addView(timeRow, ui.lpMatchWrap(0, 14));

        TextView saveBtn = ui.primaryButton(ui.pick("COMMIT // 保存并立即生效", "保存并立即生效"));
        saveBtn.setOnClickListener(v -> saveConfig());
        cfgCard.addView(saveBtn, ui.lpMatchWrap(0, 8));

        LinearLayout opRow = new LinearLayout(act);
        opRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView testBtn = ui.secondaryButton(ui.pick("STEP NEXT // 测试", "测试切下一张"));
        testBtn.setOnClickListener(v -> sendTsmControl(NfcCycleHook.ACTION_MANUAL_TOGGLE, null));
        LinearLayout.LayoutParams op1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        op1.rightMargin = ui.dp(6);
        opRow.addView(testBtn, op1);

        TextView refreshBtn = ui.secondaryButton(ui.pick("SYNC // 刷新列表", "刷新门禁卡列表"));
        refreshBtn.setOnClickListener(v -> {
            mFormHydrated = false;
            queryCards();
        });
        LinearLayout.LayoutParams op2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        op2.leftMargin = ui.dp(6);
        opRow.addView(refreshBtn, op2);
        cfgCard.addView(opRow, ui.lpMatchWrap(0, 8));

        TextView restartBtn = ui.secondaryButton(ui.pick("REBOOT // 重启 NFC + 小米智能卡", "重启 NFC 与小米智能卡"));
        restartBtn.setOnClickListener(v -> ScopeRestarter.restartPackages(
                act, restartBtn, getTargetPackages(), null, this::afterRestart));
        cfgCard.addView(restartBtn);
        page.addView(cfgCard, ui.lpMatchWrap(0, 4));

        // 事件日志
        LinearLayout logSecRow = new LinearLayout(act);
        logSecRow.setOrientation(LinearLayout.HORIZONTAL);
        logSecRow.setGravity(Gravity.CENTER_VERTICAL);
        logSecRow.addView(ui.sectionHeader("刷卡与轮询日志", "TRACE.LOG"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView clearBtn = ui.chip(ui.pick("CLEAR", "清空"), ui.redSoft, ui.red, ui.red);
        clearBtn.setOnClickListener(v -> sendTsmControl(NfcCycleHook.ACTION_CLEAR_LOGS, null));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = ui.dp(8);
        clp.topMargin = ui.dp(8);
        logSecRow.addView(clearBtn, clp);
        page.addView(logSecRow);

        LinearLayout logCard = ui.card();
        logCard.setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14));
        mLogView = ui.mono(ui.pick("// 等待读取…", "等待读取日志…"), 11f, ui.muted, false);
        mLogView.setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10));
        mLogView.setBackground(ui.chamfer(ui.surface, ui.border, 4));
        logCard.addView(mLogView);
        page.addView(logCard);

        return page;
    }

    @Override
    public void onResume() {
        if (!mReceiverRegistered) {
            IntentFilter f = new IntentFilter();
            f.addAction(NfcCycleHook.ACTION_CARDS_RESULT);
            f.addAction(NfcCycleHook.ACTION_TOGGLE_RESULT);
            if (Build.VERSION.SDK_INT >= 33) {
                act.registerReceiver(mReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                act.registerReceiver(mReceiver, f);
            }
            mReceiverRegistered = true;
        }
        queryCards();
    }

    @Override
    public void onPause() {
        if (mReceiverRegistered) {
            act.unregisterReceiver(mReceiver);
            mReceiverRegistered = false;
        }
    }

    @Override
    public void beforeRestart() {
    }

    @Override
    public void afterRestart() {
        if (mConnBadge != null) {
            mConnBadge.postDelayed(this::queryCards, 2200L);
        }
    }

    private String sendTsmControl(String action, Bundle extras) {
        String nonce = UUID.randomUUID().toString();
        mExpectedNonce = nonce;
        Intent i = new Intent(action);
        i.setPackage(NfcCycleHook.PKG_TSM);
        i.putExtra(NfcCycleHook.EXTRA_QUERY_NONCE, nonce);
        if (extras != null) i.putExtras(extras);
        act.sendBroadcast(i);
        return nonce;
    }

    private void queryCards() {
        sendTsmControl(NfcCycleHook.ACTION_QUERY_CARDS, null);
    }

    private void updateFromResult(Intent intent, String nonce) {
        ArrayList<String> aids = intent.getStringArrayListExtra("aids");
        ArrayList<String> names = intent.getStringArrayListExtra("names");
        ArrayList<String> savedRing = intent.getStringArrayListExtra(NfcCycleHook.KEY_RING_AIDS);
        boolean ringConfigured = intent.getBooleanExtra(NfcCycleHook.KEY_RING_CONFIGURED, false);
        String activeAid = intent.getStringExtra("active_aid");
        String defaultAid = intent.getStringExtra("default_aid");
        boolean enabled = intent.getBooleanExtra(NfcCycleHook.KEY_ENABLED, true);
        int removeConfirmMs = intent.getIntExtra(NfcCycleHook.KEY_REMOVE_CONFIRM_MS, NfcCycleHook.DEFAULT_REMOVE_CONFIRM_MS);
        int cooldownMs = intent.getIntExtra(NfcCycleHook.KEY_COOLDOWN_MS, NfcCycleHook.DEFAULT_COOLDOWN_MS);
        boolean vibrate = intent.getBooleanExtra(NfcCycleHook.KEY_VIBRATE, true);
        String recentLogs = intent.getStringExtra("recent_logs");

        mAllDoorCards.clear();
        if (aids != null && names != null) {
            for (int i = 0; i < aids.size() && i < names.size(); i++) {
                mAllDoorCards.put(aids.get(i), names.get(i));
            }
        }

        boolean isSaveAck = intent.getBooleanExtra(NfcCycleHook.EXTRA_SAVE_ACK, false)
                && !mPendingSaveNonce.isEmpty() && mPendingSaveNonce.equals(nonce);
        if (isSaveAck) {
            mPendingSaveNonce = "";
            Toast.makeText(act, "小米智能卡已确认保存生效", Toast.LENGTH_SHORT).show();
        }

        if (!mFormHydrated || isSaveAck) {
            mSelectedRing.clear();
            if (savedRing != null) {
                for (String aid : savedRing) {
                    if (mAllDoorCards.containsKey(aid) && !mSelectedRing.contains(aid)) {
                        mSelectedRing.add(aid);
                    }
                }
            }
            if (!ringConfigured && mSelectedRing.isEmpty() && mAllDoorCards.size() >= 2) {
                int added = 0;
                for (String aid : mAllDoorCards.keySet()) {
                    mSelectedRing.add(aid);
                    if (++added >= 2) break;
                }
            }
            mEnableSwitch.setChecked(enabled);
            mVibrateSwitch.setChecked(vibrate);
            mRemoveConfirmInput.setText(String.valueOf(removeConfirmMs));
            mCooldownInput.setText(String.valueOf(cooldownMs));
            mFormHydrated = true;
        }
        if (recentLogs != null) mLogView.setText(recentLogs);

        renderDoorCardList();

        String curAid = !TextUtils.isEmpty(activeAid) ? activeAid : defaultAid;
        String curName = formatCardTitle(curAid);
        mConnBadge.setText(enabled ? ui.pick("● ONLINE", "已连接") : ui.pick("○ PAUSED", "已暂停"));
        mConnBadge.setTextColor(enabled ? ui.green : ui.muted);
        mConnBadge.setBackground(ui.rounded(enabled ? ui.greenSoft : ui.surface, enabled ? ui.green : ui.border, 999));
        mActiveCardView.setText(TextUtils.isEmpty(curName) ? "当前非门禁卡（不触发轮询）" : curName);
        mStatusSubView.setText("已读取 " + mAllDoorCards.size() + " 张门禁卡 · 已加入队列 "
                + mSelectedRing.size() + " 张 · " + (enabled ? ("离场 " + (removeConfirmMs + 150) + "ms 后切卡") : "自动切卡已暂停"));
    }

    private void renderDoorCardList() {
        mCardListBox.removeAllViews();
        if (mSelectedRing.size() >= 2) {
            StringBuilder sb = new StringBuilder("循环顺序：");
            for (int i = 0; i < mSelectedRing.size(); i++) {
                if (i > 0) sb.append(" → ");
                sb.append("#").append(i + 1).append(" ").append(mAllDoorCards.get(mSelectedRing.get(i)));
            }
            sb.append(" → #1");
            mRingPreview.setText(sb.toString());
            mRingPreview.setTextColor(ui.accent);
        } else {
            mRingPreview.setText("轮询队列至少需要 2 张门禁卡（当前已选 " + mSelectedRing.size() + " 张）");
            mRingPreview.setTextColor(ui.amber);
        }

        if (mAllDoorCards.isEmpty()) {
            mCardListBox.addView(ui.text("暂未读取到门禁卡，请先打开一次小米钱包或点下方刷新", 12, ui.muted, false));
            return;
        }

        List<String> displayOrder = new ArrayList<>(mSelectedRing);
        for (String aid : mAllDoorCards.keySet()) {
            if (!displayOrder.contains(aid)) displayOrder.add(aid);
        }

        for (final String aid : displayOrder) {
            final int selIdx = mSelectedRing.indexOf(aid);
            final boolean selected = selIdx >= 0;
            String name = mAllDoorCards.get(aid);
            String tail = aid.length() > 8 ? aid.substring(aid.length() - 8) : aid;

            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(ui.dp(12), ui.dp(10), ui.dp(10), ui.dp(10));
            row.setBackground(ui.rounded(selected ? ui.accentSoft : ui.surface, selected ? ui.accent : 0, 12));

            TextView badge = ui.mono(selected ? ("#" + (selIdx + 1)) : "+", 11.5f,
                    selected ? ui.textOnAccent : ui.muted, true);
            badge.setGravity(Gravity.CENTER);
            badge.setMinWidth(ui.dp(30));
            badge.setPadding(ui.dp(6), ui.dp(4), ui.dp(6), ui.dp(4));
            badge.setBackground(ui.chamfer(selected ? ui.accent : ui.card, selected ? ui.accent : ui.border, 3));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = ui.dp(10);
            row.addView(badge, blp);

            LinearLayout info = new LinearLayout(act);
            info.setOrientation(LinearLayout.VERTICAL);
            info.addView(ui.text(name, 14, ui.text, true));
            info.addView(ui.text("门禁卡 · .." + tail + (selected ? " · 已加入轮询" : " · 点击加入轮询"),
                    11, ui.muted, false));
            row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                if (mSelectedRing.contains(aid)) mSelectedRing.remove(aid);
                else mSelectedRing.add(aid);
                renderDoorCardList();
            });

            if (selected) {
                if (selIdx > 0) {
                    row.addView(makeOrderBtn("↑", v -> {
                        mSelectedRing.remove(selIdx);
                        mSelectedRing.add(selIdx - 1, aid);
                        renderDoorCardList();
                    }));
                }
                if (selIdx < mSelectedRing.size() - 1) {
                    row.addView(makeOrderBtn("↓", v -> {
                        mSelectedRing.remove(selIdx);
                        mSelectedRing.add(selIdx + 1, aid);
                        renderDoorCardList();
                    }));
                }
            }
            mCardListBox.addView(row, ui.lpMatchWrap(0, 8));
        }
    }

    private TextView makeOrderBtn(String label, View.OnClickListener l) {
        TextView btn = ui.text(label, 13, ui.text, true);
        btn.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        btn.setBackground(ui.rounded(ui.card, 0, 8));
        btn.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = ui.dp(6);
        btn.setLayoutParams(lp);
        return btn;
    }

    private String formatCardTitle(String aid) {
        if (TextUtils.isEmpty(aid)) return "";
        String name = mAllDoorCards.get(aid);
        if (name == null) return "";
        String tail = aid.length() > 8 ? aid.substring(aid.length() - 8) : aid;
        return name + " (.." + tail + ")";
    }

    private void saveConfig() {
        if (mSelectedRing.size() < 2) {
            Toast.makeText(act, "请至少选择 2 张门禁卡加入轮询队列", Toast.LENGTH_LONG).show();
            return;
        }
        int removeConfirmMs = CardRingRouter.clampRemoveConfirmMs(
                parseInt(mRemoveConfirmInput.getText().toString(), NfcCycleHook.DEFAULT_REMOVE_CONFIRM_MS));
        int cooldownMs = CardRingRouter.clampCooldownMs(
                parseInt(mCooldownInput.getText().toString(), NfcCycleHook.DEFAULT_COOLDOWN_MS));

        Bundle extras = new Bundle();
        extras.putBoolean(NfcCycleHook.KEY_ENABLED, mEnableSwitch.isChecked());
        extras.putStringArrayList(NfcCycleHook.KEY_RING_AIDS, new ArrayList<>(mSelectedRing));
        extras.putInt(NfcCycleHook.KEY_REMOVE_CONFIRM_MS, removeConfirmMs);
        extras.putInt(NfcCycleHook.KEY_COOLDOWN_MS, cooldownMs);
        extras.putBoolean(NfcCycleHook.KEY_VIBRATE, mVibrateSwitch.isChecked());
        final String nonce = sendTsmControl(NfcCycleHook.ACTION_UPDATE_CONFIG, extras);
        mPendingSaveNonce = nonce;
        Toast.makeText(act, "已发送配置，等待小米智能卡确认…", Toast.LENGTH_SHORT).show();
        if (mConnBadge != null) {
            mConnBadge.postDelayed(() -> {
                if (nonce.equals(mPendingSaveNonce)) {
                    mPendingSaveNonce = "";
                    Toast.makeText(act, "小米智能卡暂未响应（请确认已在 Vector 勾选作用域并点重启宿主）",
                            Toast.LENGTH_LONG).show();
                }
            }, 2500L);
        }
    }

    private EditText addNumField(LinearLayout parent, String label, String def, boolean rightGap) {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(ui.text(label, 11, ui.muted, false), ui.lpMatchWrap(0, 4));
        EditText et = new EditText(act);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(def);
        et.setTextColor(ui.text);
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        et.setBackground(ui.rounded(ui.surface, 0, 10));
        col.addView(et);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (rightGap) lp.rightMargin = ui.dp(8);
        parent.addView(col, lp);
        return et;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
