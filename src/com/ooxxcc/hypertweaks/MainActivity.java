package com.ooxxcc.hypertweaks;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ooxxcc.evaui.EvaUi;
import com.ooxxcc.hypertweaks.ancs.AncsTabController;
import com.ooxxcc.hypertweaks.carwith.CarWithTabController;
import com.ooxxcc.hypertweaks.nfc.NfcTabController;
import com.ooxxcc.hypertweaks.search.SearchTabController;

/**
 * HyperTweaks 统一配置主界面（与 XDoubaoIME 等全系列模块保持一致的 EvaUi 固定顶栏分页布局）：
 * - 固定页眉 + 4 标签切换条（CarWith / 全局搜索 / NFC 门禁 / iOS 通知）+ 分隔轨 + 独立滚动内容区；
 * - 顶部重启按钮按当前标签定向重启对应宿主，互不干扰；
 * - 底部统一提供标准界面 ↔ EVA 三态主题切换。
 */
public class MainActivity extends Activity {

    public interface TabController {
        String getTitle();
        String getEvaTitle();
        String[] getTargetPackages();
        View buildView(Activity act, EvaUi ui);
        void onResume();
        void onPause();
        void beforeRestart();
        void afterRestart();
    }

    private static final String PREF_UI = "hypertweaks_ui";
    private static final String KEY_ACTIVE_TAB = "active_tab";

    private EvaUi ui;
    private TabController[] tabs;
    private View[] tabViews;
    private LinearLayout tabContainer;
    private ScrollView scrollView;
    private int activeIndex = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = EvaUi.of(this);
        ui.applyWindow(this);

        tabs = new TabController[]{
                new CarWithTabController(),
                new SearchTabController(),
                new NfcTabController(),
                new AncsTabController()
        };
        SharedPreferences p = getSharedPreferences(PREF_UI, Context.MODE_PRIVATE);
        activeIndex = Math.max(0, Math.min(tabs.length - 1, p.getInt(KEY_ACTIVE_TAB, 0)));
        tabViews = new View[tabs.length];

        setContentView(buildRoot());
        selectTab(activeIndex, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        for (TabController tab : tabs) {
            tab.onResume();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        for (TabController tab : tabs) {
            tab.onPause();
        }
    }

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        root.addView(ui.hazardBar(5));

        // 顶部固定页眉 + 分页条（与 XDoubaoIME 完全同构）
        LinearLayout topArea = new LinearLayout(this);
        topArea.setOrientation(LinearLayout.VERTICAL);
        topArea.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));

        if (ui.isEva()) {
            LinearLayout telemetryRow = new LinearLayout(this);
            telemetryRow.setOrientation(LinearLayout.HORIZONTAL);
            telemetryRow.setGravity(Gravity.CENTER_VERTICAL);
            telemetryRow.addView(ui.mono("MAGI-00 // HYPER.TWEAKS", 10f, ui.accent, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView themeBtn = ui.chip(EvaUi.themeModeLabel(this), ui.surface, ui.text, ui.borderBright);
            themeBtn.setOnClickListener(v -> {
                EvaUi.cycleThemeMode(this);
                recreate();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.rightMargin = ui.dp(6);
            telemetryRow.addView(themeBtn, tlp);

            TextView restartPill = ui.chip("REBOOT", ui.accentSoft, ui.accent, ui.accent);
            restartPill.setOnClickListener(v -> restartActiveTabHost(restartPill));
            telemetryRow.addView(restartPill);
            topArea.addView(telemetryRow);

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0, ui.dp(10), 0, ui.dp(2));

            View rail = new View(this);
            rail.setBackgroundColor(ui.accent);
            LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(ui.dp(3), ui.dp(36));
            railLp.rightMargin = ui.dp(10);
            header.addView(rail, railLp);

            LinearLayout titleBox = new LinearLayout(this);
            titleBox.setOrientation(LinearLayout.VERTICAL);
            TextView title = ui.text("HYPER.TWEAKS", 23, ui.text, true);
            if (Build.VERSION.SDK_INT >= 21) title.setLetterSpacing(0.08f);
            TextView sub = ui.mono("NERV HYPEROS SUITE // CarWith · 搜索 · NFC · iOS 通知", 10f, ui.muted, false);
            sub.setPadding(0, ui.dp(2), 0, 0);
            titleBox.addView(title);
            titleBox.addView(sub);
            header.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            topArea.addView(header);
        } else {
            LinearLayout topBar = new LinearLayout(this);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(0, ui.dp(4), 0, ui.dp(2));
            topBar.addView(ui.text("HyperTweaks", 22, ui.text, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView restartPill = ui.chip("重启生效", ui.accentSoft, ui.accent, ui.accent);
            restartPill.setOnClickListener(v -> restartActiveTabHost(restartPill));
            topBar.addView(restartPill);
            topArea.addView(topBar);

            TextView sub = ui.text("HyperOS 轻量增强合集 · CarWith / 全局搜索 / NFC / iOS 通知",
                    12.5f, ui.muted, false);
            sub.setPadding(0, ui.dp(2), 0, ui.dp(2));
            topArea.addView(sub);
        }

        // 4 标签分页栏（与 XDoubaoIME 同款 ui.chip 风格）
        tabContainer = new LinearLayout(this);
        tabContainer.setOrientation(LinearLayout.HORIZONTAL);
        tabContainer.setPadding(0, ui.dp(10), 0, ui.dp(2));
        topArea.addView(tabContainer);

        root.addView(topArea);

        // 分隔轨（EVA 模式双色细线，标准模式 1dp 淡分隔线）
        if (ui.isEva()) {
            root.addView(ui.headerRule(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            View sep = new View(this);
            sep.setBackgroundColor(ui.divider);
            root.addView(sep, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
        }

        // 独立滚动主内容区
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(28));

        FrameLayout contentHost = new FrameLayout(this);
        for (int i = 0; i < tabs.length; i++) {
            ui.resetSectionCounter();
            View v = tabs[i].buildView(this, ui);
            v.setVisibility(i == activeIndex ? View.VISIBLE : View.GONE);
            tabViews[i] = v;
            contentHost.addView(v, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        page.addView(contentHost, ui.lpMatchWrap(0, 8));

        // 统一界面风格卡片（标准界面 ↔ EVA 主题）
        ui.addAppearanceSection(this, page);

        scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(ui.bg);
        scrollView.addView(page);
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        ui.applyEdgeToEdge(root, scrollView, true);
        return root;
    }

    private void renderTabs() {
        tabContainer.removeAllViews();
        for (int i = 0; i < tabs.length; i++) {
            final int idx = i;
            boolean selected = (i == activeIndex);
            String label = ui.isEva() ? tabs[i].getEvaTitle() : tabs[i].getTitle();
            int bg = selected ? ui.accent : ui.card;
            int fg = selected ? ui.textOnAccent : ui.muted;
            int stroke = selected ? ui.accent : ui.border;
            TextView tab = ui.chip(label, bg, fg, stroke);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setTextSize(ui.isEva() ? 10.5f : 11.5f);
            tab.setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8));
            tab.setOnClickListener(v -> selectTab(idx, true));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < tabs.length - 1) {
                lp.rightMargin = ui.dp(6);
            }
            tabContainer.addView(tab, lp);
        }
    }

    private void selectTab(int index, boolean save) {
        activeIndex = index;
        for (int i = 0; i < tabs.length; i++) {
            tabViews[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        renderTabs();
        if (save) {
            getSharedPreferences(PREF_UI, Context.MODE_PRIVATE).edit().putInt(KEY_ACTIVE_TAB, index).apply();
            if (scrollView != null) {
                scrollView.smoothScrollTo(0, 0);
            }
        }
    }

    private void restartActiveTabHost(TextView triggerBtn) {
        TabController tab = tabs[activeIndex];
        ScopeRestarter.restartPackages(
                this,
                triggerBtn,
                tab.getTargetPackages(),
                tab::beforeRestart,
                tab::afterRestart);
    }
}
