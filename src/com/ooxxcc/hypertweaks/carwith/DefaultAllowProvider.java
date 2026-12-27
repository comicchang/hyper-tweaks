package com.ooxxcc.hypertweaks.carwith;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * CarWith 原厂白名单快照与模块配置的跨进程桥接 Provider。
 *
 * 仅允许模块自身 UID 与 CarWith (com.miui.carlink) UID 调用，拒绝其他第三方应用读写。
 */
public class DefaultAllowProvider extends ContentProvider {

    public static final String AUTHORITY = "com.ooxxcc.hypertweaks.carwith.defaultallow";
    public static final String METHOD_SET = "set_default_allow";
    public static final String METHOD_GET_CONFIG = "get_config";

    public static final String SNAPSHOT_PREFS = "carwith_snapshot";
    public static final String SNAPSHOT_KEY = "default_allow";

    private static final String TARGET_PKG = "com.miui.carlink";
    private static final String CONFIG_PREFS = "carwith_config";
    private static final String KEY_MASTER_ENABLED = "master_enabled";
    private static final String KEY_ENABLED_APPS = "enabled_apps";
    private static final String KEY_FILTER_MODE = AppFilterPolicy.KEY_FILTER_MODE;
    private static final String KEY_BLOCKED_APPS = AppFilterPolicy.KEY_BLOCKED_APPS;
    private static final int MAX_SNAPSHOT_PACKAGES = 512;

    @Override
    public boolean onCreate() {
        return true;
    }

    /** 仅放行模块自身进程与宿主 com.miui.carlink 进程。 */
    private boolean isAuthorizedCaller(Context ctx) {
        int callingUid = Binder.getCallingUid();
        if (callingUid == Process.myUid()) {
            return true;
        }
        try {
            ApplicationInfo info = ctx.getPackageManager().getApplicationInfo(TARGET_PKG, 0);
            if (info != null && info.uid == callingUid) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        String callingPkg = getCallingPackage();
        return TARGET_PKG.equals(callingPkg) || ctx.getPackageName().equals(callingPkg);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        if (!isAuthorizedCaller(ctx)) {
            throw new SecurityException("Unauthorized caller uid=" + Binder.getCallingUid());
        }
        if (METHOD_GET_CONFIG.equals(method)) {
            return getConfig(ctx);
        }
        if (!METHOD_SET.equals(method)) {
            return null;
        }
        List<String> pkgs = packagesFrom(extras);
        try {
            if (pkgs.isEmpty()) {
                return null;
            }
            SharedPreferences prefs =
                    ctx.getSharedPreferences(SNAPSHOT_PREFS, Context.MODE_PRIVATE);
            prefs.edit().putStringSet(SNAPSHOT_KEY, new HashSet<>(pkgs)).apply();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Bundle getConfig(Context ctx) {
        Bundle out = new Bundle();
        try {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE);
            out.putBoolean("ok", true);
            out.putBoolean("master", prefs.getBoolean(KEY_MASTER_ENABLED, true));
            Set<String> enabled = prefs.getStringSet(KEY_ENABLED_APPS, null);
            ArrayList<String> apps = new ArrayList<>();
            if (enabled != null) {
                for (String pkg : enabled) {
                    if (pkg != null && !pkg.isEmpty()) {
                        apps.add(pkg);
                    }
                }
            }
            out.putStringArrayList("enabled", apps);
            out.putString("filter_mode", AppFilterPolicy.normalizeFilterMode(
                    prefs.getString(KEY_FILTER_MODE, AppFilterPolicy.MODE_WHITELIST)));
            Set<String> blocked = prefs.getStringSet(KEY_BLOCKED_APPS, null);
            ArrayList<String> blockedList = new ArrayList<>();
            if (blocked != null) {
                for (String pkg : blocked) {
                    if (pkg != null && !pkg.isEmpty()) {
                        blockedList.add(pkg);
                    }
                }
            }
            out.putStringArrayList("blocked", blockedList);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static List<String> packagesFrom(Bundle extras) {
        List<String> pkgs = new ArrayList<>();
        if (extras == null) {
            return pkgs;
        }
        try {
            ArrayList<String> list = extras.getStringArrayList("packages");
            if (list != null) {
                for (String pkg : list) {
                    if (pkgs.size() >= MAX_SNAPSHOT_PACKAGES) {
                        break;
                    }
                    if (AppFilterPolicy.isValidPackageName(pkg)) {
                        pkgs.add(pkg);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return pkgs;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
            String[] selectionArgs) {
        return 0;
    }
}
