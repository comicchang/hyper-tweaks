package com.ooxxcc.hypertweaks;

import android.app.Activity;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 通过 Root（su）定向重启指定子模块的宿主进程，避免切单个模块配置时误杀其他宿主。
 */
public final class ScopeRestarter {

    private ScopeRestarter() {
    }

    public static void restartPackages(
            final Activity act,
            final TextView triggerBtn,
            final String[] rawPkgs,
            final Runnable beforeRestart,
            final Runnable afterSuccess) {
        if (act == null || act.isFinishing()) return;
        final List<String> targets = new ArrayList<>();
        final List<String> skipped = new ArrayList<>();
        if (rawPkgs != null) {
            for (String pkg : rawPkgs) {
                if (pkg == null) continue;
                String p = pkg.trim();
                if (p.isEmpty()) continue;
                if ("android".equals(p) || "system".equals(p)) {
                    skipped.add(p);
                    continue;
                }
                if (p.matches("^[a-zA-Z0-9._]+$")) {
                    targets.add(p);
                }
            }
        }
        if (targets.isEmpty()) {
            String msg = skipped.isEmpty()
                    ? "未指定可重启的目标宿主应用"
                    : "目标仅包含系统进程（" + String.join(", ", skipped) + "），需重启设备生效";
            Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
            return;
        }

        if (beforeRestart != null) {
            try {
                beforeRestart.run();
            } catch (Throwable ignored) {
            }
        }

        final CharSequence origText = (triggerBtn != null) ? triggerBtn.getText() : null;
        if (triggerBtn != null) {
            triggerBtn.setEnabled(false);
            triggerBtn.setAlpha(0.6f);
            triggerBtn.setText("重启中…");
        }

        new Thread(() -> {
            if (beforeRestart != null) {
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException ignored) {
                }
            }
            StringBuilder cmd = new StringBuilder();
            for (int i = 0; i < targets.size(); i++) {
                String p = targets.get(i);
                if (i > 0) cmd.append("; ");
                cmd.append("am force-stop ").append(p);
                if ("com.android.nfc".equals(p)) {
                    cmd.append("; P=$(pidof ").append(p).append("); [ -n \"$P\" ] && kill -9 $P; true");
                }
            }

            boolean ok = false;
            String detail = "";
            try {
                final Process proc = new ProcessBuilder("su", "-c", cmd.toString())
                        .redirectErrorStream(true)
                        .start();
                final StringBuilder out = new StringBuilder();
                Thread drainer = new Thread(() -> {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (out.length() < 4096) {
                                if (out.length() > 0) out.append('\n');
                                out.append(line);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }, "su-output-drainer");
                drainer.setDaemon(true);
                drainer.start();

                boolean finished = proc.waitFor(10, TimeUnit.SECONDS);
                if (!finished) {
                    proc.destroyForcibly();
                    drainer.join(500L);
                    detail = "执行超时";
                } else {
                    drainer.join(1000L);
                    int code = proc.exitValue();
                    ok = (code == 0);
                    detail = out.toString().trim();
                    if (!ok && detail.isEmpty()) {
                        detail = "exit=" + code;
                    }
                }
            } catch (Throwable t) {
                detail = (t.getMessage() != null && !t.getMessage().isEmpty())
                        ? t.getMessage()
                        : t.getClass().getSimpleName();
            }

            final boolean success = ok;
            final String errDetail = detail;
            act.runOnUiThread(() -> {
                if (triggerBtn != null) {
                    triggerBtn.setEnabled(true);
                    triggerBtn.setAlpha(1.0f);
                    if (origText != null) triggerBtn.setText(origText);
                }
                if (act.isFinishing()) return;
                if (success) {
                    StringBuilder sb = new StringBuilder("已重启宿主：");
                    for (int i = 0; i < targets.size(); i++) {
                        if (i > 0) sb.append("、");
                        sb.append(targets.get(i));
                    }
                    if (!skipped.isEmpty()) {
                        sb.append("（已跳过系统进程 ").append(String.join(",", skipped)).append("）");
                    }
                    Toast.makeText(act, sb.toString(), Toast.LENGTH_SHORT).show();
                    if (afterSuccess != null) {
                        afterSuccess.run();
                    }
                } else {
                    Toast.makeText(
                            act,
                            "重启失败（请确认已授予 Root 权限）：" + errDetail,
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "ScopeRestarter").start();
    }
}
