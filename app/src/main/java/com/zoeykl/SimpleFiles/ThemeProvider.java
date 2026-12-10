package com.zoeykl.SimpleFiles;

// Developed by ZoeyKL

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

public final class ThemeProvider extends ContentProvider {
  private static final Uri CURRENT = Uri.parse("content://com.zoeykl.SimpleFiles.theme/current");
  private static final String GALLERY = "com.zoeykl.simplegallery";
  private static final String[] ROLES = {
    "background", "surface", "text", "accent", "toolbarColor", "folderColor", "fileColor"
  };
  private static final String[] COLUMNS = {
    "dark", "background", "surface", "text", "accent", "toolbarColor", "folderColor", "fileColor"
  };

  private final SharedPreferences.OnSharedPreferenceChangeListener listener = (preferences, key) -> {
    if (getContext() != null && themeKey(key)) getContext().getContentResolver().notifyChange(CURRENT, null, 0);
  };

  @Override public boolean onCreate() {
    if (getContext() == null) return false;
    getContext().getSharedPreferences("prefs", 0).registerOnSharedPreferenceChangeListener(listener);
    return true;
  }

  private static boolean themeKey(String key) {
    if ("dark".equals(key) || "preset_dark".equals(key) || "preset_light".equals(key)
        || "custom_base_dark".equals(key) || "custom_base_light".equals(key)) return true;
    for (String role : ROLES) {
      if (role.equals(key) || (role + "_dark").equals(key) || (role + "_light").equals(key)) return true;
    }
    return false;
  }

  @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
    if (!GALLERY.equals(getCallingPackage())) throw new SecurityException("Theme access requires SimpleGallery");
    if (!CURRENT.equals(uri) || getContext() == null) throw new IllegalArgumentException("Unknown theme resource");
    Appearance appearance = new Appearance(getContext());
    MatrixCursor result = new MatrixCursor(COLUMNS, 1);
    MatrixCursor.RowBuilder row = result.newRow().add(appearance.dark ? 1 : 0);
    for (String role : ROLES) row.add(appearance.color(role));
    result.setNotificationUri(getContext().getContentResolver(), CURRENT);
    return result;
  }

  @Override public String getType(Uri uri) {
    return CURRENT.equals(uri) ? "vnd.android.cursor.item/vnd.zoeykl.theme" : null;
  }

  @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
}
