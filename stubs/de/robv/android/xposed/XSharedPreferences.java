package de.robv.android.xposed;

import java.io.File;
import java.util.Set;

/** Compile-only stub. Vector's legacy framework provides the real implementation at runtime. */
public class XSharedPreferences {
    public XSharedPreferences(String packageName, String prefFileName) {
    }

    public void reload() {
    }

    public File getFile() {
        return null;
    }

    public boolean getBoolean(String key, boolean defValue) {
        return defValue;
    }

    public int getInt(String key, int defValue) {
        return defValue;
    }

    public long getLong(String key, long defValue) {
        return defValue;
    }

    public float getFloat(String key, float defValue) {
        return defValue;
    }

    public String getString(String key, String defValue) {
        return defValue;
    }

    public Set<String> getStringSet(String key, Set<String> defValues) {
        return defValues;
    }
}
