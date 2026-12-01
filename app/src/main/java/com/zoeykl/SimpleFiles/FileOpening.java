package com.zoeykl.SimpleFiles;

// Developed by ZoeyKL

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.webkit.MimeTypeMap;
import java.util.Locale;

/** Consistent file types and temporary read access for Android's installed file handlers. */
final class FileOpening {
  private FileOpening() {}

  static String mimeType(String name, String providerType) {
    String extension = "";
    if (name != null) {
      int dot = name.lastIndexOf('.');
      if (dot >= 0) extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
    // Some document providers describe APKs as ZIPs or generic binary data.
    if ("apk".equals(extension)) return "application/vnd.android.package-archive";

    String type = providerType == null ? "" : providerType.trim().toLowerCase(Locale.ROOT);
    if (!type.isEmpty()
        && !type.contains("*")
        && !"application/octet-stream".equals(type)
        && !"binary/octet-stream".equals(type)) return type;

    String inferred = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
    return inferred == null ? "application/octet-stream" : inferred;
  }

  static Intent viewIntent(Uri uri, String name, String providerType) {
    String type = mimeType(name, providerType);
    // With no known association, let Android offer installed applications to choose from.
    if ("application/octet-stream".equals(type)) type = "*/*";
    Intent intent = new Intent(Intent.ACTION_VIEW);
    intent.setDataAndType(uri, type);
    intent.setClipData(
        new ClipData(name == null ? "File" : name, new String[] {type}, new ClipData.Item(uri)));
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    return intent;
  }
}
