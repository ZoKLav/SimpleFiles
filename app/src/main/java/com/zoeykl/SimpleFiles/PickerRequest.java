package com.zoeykl.SimpleFiles;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.net.Uri;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

final class PickerRequest {
  private final String[] types;
  final boolean documents, multiple, localOnly;

  PickerRequest(Intent intent, String resolvedType) {
    documents = Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction());
    multiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
    localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false);
    LinkedHashSet<String> accepted = new LinkedHashSet<>();
    String[] extras = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
    if (extras != null) for (String type : extras) addType(accepted, type);
    if (accepted.isEmpty()) addType(accepted, resolvedType);
    if (accepted.isEmpty()) accepted.add("*/*");
    types = accepted.toArray(new String[0]);
  }

  static boolean supports(String action) {
    return Intent.ACTION_GET_CONTENT.equals(action)
        || Intent.ACTION_OPEN_DOCUMENT.equals(action)
        || Intent.ACTION_PICK.equals(action);
  }

  private static void addType(LinkedHashSet<String> accepted, String input) {
    if (input == null) return;
    String type = input.trim().toLowerCase(Locale.ROOT);
    if (type.equals("vnd.android.cursor.dir/image") || type.equals("vnd.android.cursor.item/image"))
      type = "image/*";
    else if (type.equals("vnd.android.cursor.dir/video") || type.equals("vnd.android.cursor.item/video"))
      type = "video/*";
    else if (type.equals("vnd.android.cursor.dir/audio") || type.equals("vnd.android.cursor.item/audio"))
      type = "audio/*";
    if (type.matches("([a-z0-9!#$&^_.+-]+|\\*)/([a-z0-9!#$&^_.+-]+|\\*)")
        && (!type.startsWith("*/") || type.equals("*/*"))) accepted.add(type);
  }

  boolean matches(String type) {
    for (String expected : types) {
      if (ClipDescription.compareMimeTypes(type, expected)) return true;
    }
    return false;
  }

  Intent systemIntent() {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType(types.length == 1 ? types[0] : "*/*");
    if (types.length > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types);
    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
    intent.putExtra(Intent.EXTRA_LOCAL_ONLY, localOnly);
    return intent;
  }

  Intent result(List<Choice> choices, boolean persistable) {
    Choice first = choices.get(0);
    LinkedHashSet<String> deliveredTypes = new LinkedHashSet<>();
    for (Choice choice : choices) deliveredTypes.add(choice.type);
    ClipData clip = new ClipData(first.name, deliveredTypes.toArray(new String[0]),
        new ClipData.Item(first.uri));
    for (int i = 1; i < choices.size(); i++) clip.addItem(new ClipData.Item(choices.get(i).uri));
    Intent result = new Intent();
    result.setDataAndType(first.uri, first.type);
    result.setClipData(clip);
    result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    if (documents && persistable) result.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    return result;
  }

  static final class Choice {
    final Uri uri;
    final String name, type;

    Choice(Uri uri, String name, String type) {
      this.uri = uri;
      this.name = name;
      this.type = type;
    }
  }
}
