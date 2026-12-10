package com.zoeykl.SimpleFiles;

// Developed by ZoeyKL

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class PickerActivity extends Activity {
  private static final int SYSTEM_PICK = 31, STORAGE_ACCESS = 32, RECENT_LIMIT = 180;
  private final ExecutorService listings = Executors.newSingleThreadExecutor();
  private final ExecutorService thumbnails = Executors.newFixedThreadPool(2);
  private final LinkedHashSet<File> selected = new LinkedHashSet<>();
  private final ArrayList<Entry> files = new ArrayList<>();
  private Appearance palette;
  private PickerRequest request;
  private File storage, folder;
  private boolean recent = true, stopped, shown, finishingSelection;
  private int listingVersion;
  private Future<?> listing;
  private LinearLayout root;
  private TextView recentTab, browseTab, address, up, status, add, storageAccess, empty;
  private Rows adapter;

  @Override public void onCreate(Bundle state) {
    palette = new Appearance(this);
    setTheme(palette.themeResource());
    super.onCreate(state);
    setResult(RESULT_CANCELED);
    Intent incoming = getIntent();
    if (!PickerRequest.supports(incoming.getAction())) {
      finish();
      return;
    }
    String type = incoming.getType();
    if (type == null) {
      try { type = incoming.resolveType(this); }
      catch (RuntimeException ignored) { }
    }
    request = new PickerRequest(incoming, type);
    try { storage = Environment.getExternalStorageDirectory().getCanonicalFile(); }
    catch (IOException | RuntimeException ex) { storage = Environment.getExternalStorageDirectory(); }
    folder = storage;
    if (state != null) {
      recent = state.getBoolean("recent", true);
      String restoredPath = state.getString("folder");
      if (restoredPath != null) {
        File restored = localFile(new File(restoredPath));
        if (restored != null) folder = restored;
      }
      ArrayList<String> saved = state.getStringArrayList("selected");
      if (request.multiple && saved != null) for (String path : saved) selected.add(new File(path));
    }
    build();
    load();
  }

  @Override protected void onResume() {
    super.onResume();
    if (shown && root != null && !finishingSelection) load();
    shown = true;
  }

  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putBoolean("recent", recent);
    if (folder != null) out.putString("folder", folder.getPath());
    ArrayList<String> paths = new ArrayList<>();
    for (File file : selected) paths.add(file.getPath());
    out.putStringArrayList("selected", paths);
  }

  @Override protected void onDestroy() {
    stopped = true;
    if (listing != null) listing.cancel(true);
    listings.shutdownNow();
    thumbnails.shutdownNow();
    super.onDestroy();
  }

  private void build() {
    int surface = palette.color("surface");
    getWindow().setStatusBarColor(surface);
    getWindow().setNavigationBarColor(Appearance.blend(surface, Color.BLACK, .75f));
    getWindow().getDecorView().setSystemUiVisibility(
        Color.luminance(surface) > .5f ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0);
    root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(palette.color("background"));
    setContentView(root);

    LinearLayout header = row(surface);
    header.setPadding(dp(16), 0, dp(4), 0);
    TextView title = text(request.multiple ? "Choose files" : "Choose a file", 21, palette.color("text"));
    title.setTypeface(null, Typeface.BOLD);
    header.addView(title, new LinearLayout.LayoutParams(0, dp(56), 1));
    TextView refresh = action("↻", this::load);
    refresh.setContentDescription("Refresh files");
    header.addView(refresh, new LinearLayout.LayoutParams(dp(48), dp(48)));
    TextView close = action("×", this::finish);
    close.setContentDescription("Cancel file selection");
    header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
    root.addView(header);

    LinearLayout tabs = row(surface);
    tabs.setPadding(dp(8), dp(4), dp(8), dp(4));
    recentTab = action("Recent", () -> showRecent(true));
    browseTab = action("Browse", () -> showRecent(false));
    tabs.addView(recentTab, new LinearLayout.LayoutParams(dp(90), dp(40)));
    LinearLayout.LayoutParams browseParams = new LinearLayout.LayoutParams(dp(90), dp(40));
    browseParams.leftMargin = dp(4);
    tabs.addView(browseTab, browseParams);
    root.addView(tabs);

    LinearLayout navigation = row(surface);
    up = action("↑", this::parent);
    up.setContentDescription("Parent folder");
    navigation.addView(up, new LinearLayout.LayoutParams(dp(48), dp(44)));
    address = text("", 13, palette.muted());
    address.setSingleLine(true);
    address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    navigation.addView(address, new LinearLayout.LayoutParams(0, dp(44), 1));
    storageAccess = action("Storage access", this::askStorage);
    navigation.addView(storageAccess, new LinearLayout.LayoutParams(-2, dp(44)));
    root.addView(navigation);

    FrameLayout frame = new FrameLayout(this);
    ListView list = new ListView(this);
    list.setDivider(null);
    list.setPadding(dp(8), dp(8), dp(8), dp(8));
    list.setClipToPadding(false);
    adapter = new Rows();
    list.setAdapter(adapter);
    list.setOnItemClickListener((parent, view, position, id) -> select(files.get(position)));
    frame.addView(list, new FrameLayout.LayoutParams(-1, -1));
    empty = text("Loading files…", 15, palette.muted());
    empty.setGravity(Gravity.CENTER);
    empty.setPadding(dp(22), 0, dp(22), 0);
    frame.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
    list.setEmptyView(empty);
    root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));

    LinearLayout foot = row(surface);
    foot.setPadding(dp(8), 0, dp(8), 0);
    TextView system = action("Android picker", this::openSystemPicker);
    foot.addView(system, new LinearLayout.LayoutParams(-2, dp(48)));
    status = text("", 13, palette.muted());
    status.setGravity(Gravity.CENTER);
    foot.addView(status, new LinearLayout.LayoutParams(0, dp(48), 1));
    add = action("Add", () -> returnLocal(new ArrayList<>(selected)));
    foot.addView(add, new LinearLayout.LayoutParams(dp(92), dp(48)));
    add.setVisibility(request.multiple ? View.VISIBLE : View.GONE);
    root.addView(foot);
    updateSelection();
  }

  private void showRecent(boolean useRecent) {
    if (recent == useRecent) return;
    recent = useRecent;
    load();
  }

  private void load() {
    final int version = ++listingVersion;
    final boolean readRecent = recent;
    final File requestedFolder = folder;
    recentTab.setBackground(tabBackground(recent));
    browseTab.setBackground(tabBackground(!recent));
    recentTab.setSelected(recent);
    browseTab.setSelected(!recent);
    address.setText(recent ? "Recent files" : folderLabel());
    boolean canGoUp = !recent && folder != null && !folder.equals(storage);
    up.setEnabled(canGoUp);
    up.setAlpha(canGoUp ? 1f : .3f);
    storageAccess.setVisibility(hasStoragePermission() ? View.GONE : View.VISIBLE);
    files.clear();
    adapter.notifyDataSetChanged();
    empty.setText("Loading files…");
    if (listing != null) listing.cancel(true);
    listing = listings.submit(() -> {
      ArrayList<Entry> found = readRecent ? recentFiles() : children(requestedFolder);
      if (Thread.currentThread().isInterrupted()) return;
      runOnUiThread(() -> {
        if (stopped || version != listingVersion) return;
        files.addAll(found);
        adapter.notifyDataSetChanged();
        empty.setText(readRecent
            ? "No matching recent files. Browse a folder or use Android picker."
            : "No matching files here. Choose another folder or use Android picker.");
      });
    });
  }

  private String folderLabel() {
    if (folder == null || folder.equals(storage)) return "Internal storage";
    return "Internal storage" + folder.getPath().substring(storage.getPath().length());
  }

  private ArrayList<Entry> recentFiles() {
    ArrayList<Entry> found = new ArrayList<>();
    LinkedHashSet<File> paths = new LinkedHashSet<>();
    Uri collection = MediaStore.Files.getContentUri("external");
    try (Cursor cursor = getContentResolver().query(collection, new String[]{"_data"},
        null, null, "date_modified DESC")) {
      while (cursor != null && found.size() < RECENT_LIMIT && cursor.moveToNext()
          && !Thread.currentThread().isInterrupted()) {
        String path = cursor.getString(0);
        if (path == null) continue;
        File file = localFile(new File(path));
        if (file == null || !file.isFile() || !file.canRead()) continue;
        String type = FileOpening.mimeType(file.getName(), null);
        if (request.matches(type) && paths.add(file)) found.add(new Entry(file, type, false));
      }
    } catch (RuntimeException ignored) { }
    return found;
  }

  private ArrayList<Entry> children(File parent) {
    ArrayList<Entry> found = new ArrayList<>();
    if (parent == null) return found;
    File[] children = parent.listFiles();
    if (children == null) return found;
    for (File child : children) {
      if (Thread.currentThread().isInterrupted()) break;
      if (child.isHidden()) continue;
      File local = localFile(child);
      if (local == null || !local.canRead()) continue;
      boolean directory = local.isDirectory();
      String type = directory ? null : FileOpening.mimeType(local.getName(), null);
      if (directory || (local.isFile() && request.matches(type)))
        found.add(new Entry(local, type, directory));
    }
    found.sort((a, b) -> {
      if (a.directory != b.directory) return a.directory ? -1 : 1;
      return String.CASE_INSENSITIVE_ORDER.compare(a.file.getName(), b.file.getName());
    });
    return found;
  }

  private File localFile(File file) {
    try {
      File canonical = file.getCanonicalFile();
      return insideStorage(canonical) ? canonical : null;
    } catch (IOException | RuntimeException ex) {
      return null;
    }
  }

  private boolean insideStorage(File path) {
    if (storage == null) return false;
    if (storage.equals(path)) return true;
    String rootPath = storage.getPath() + File.separator;
    if (!path.getPath().startsWith(rootPath)) return false;
    String relative = path.getPath().substring(rootPath.length());
    return !relative.equals("Android/data") && !relative.startsWith("Android/data/")
        && !relative.equals("Android/obb") && !relative.startsWith("Android/obb/");
  }

  private void select(Entry entry) {
    if (finishingSelection) return;
    if (entry.directory) {
      folder = entry.file;
      recent = false;
      load();
    } else if (request.multiple) {
      if (!selected.remove(entry.file)) selected.add(entry.file);
      adapter.notifyDataSetChanged();
      updateSelection();
    } else {
      ArrayList<File> choice = new ArrayList<>();
      choice.add(entry.file);
      returnLocal(choice);
    }
  }

  private void parent() {
    if (!recent && folder != null && !folder.equals(storage)) {
      folder = folder.getParentFile();
      load();
    }
  }

  @Override public void onBackPressed() {
    if (!recent && folder != null && !folder.equals(storage)) parent();
    else if (!recent) showRecent(true);
    else finish();
  }

  private void updateSelection() {
    status.setText(request.multiple ? selected.size() + " selected" : "Tap a file");
    boolean enabled = !finishingSelection && !selected.isEmpty();
    add.setEnabled(enabled);
    add.setAlpha(enabled ? 1f : .4f);
  }

  private void returnLocal(ArrayList<File> paths) {
    if (finishingSelection || paths.isEmpty()) return;
    finishingSelection = true;
    updateSelection();
    listings.submit(() -> {
      ArrayList<PickerRequest.Choice> result = new ArrayList<>();
      File unavailable = null;
      try {
        for (File file : paths) {
          unavailable = file;
          File local = localFile(file);
          if (local == null || !local.isFile() || !local.canRead()) throw new IOException();
          String type = FileOpening.mimeType(local.getName(), null);
          if (!request.matches(type)) throw new IOException();
          Uri uri = SimpleDocumentsProvider.uriForFile(this, local);
          result.add(new PickerRequest.Choice(uri, local.getName(), type));
        }
        runOnUiThread(() -> finishWith(result, true));
      } catch (IOException | RuntimeException ex) {
        File missing = unavailable;
        runOnUiThread(() -> {
          if (stopped) return;
          finishingSelection = false;
          selected.remove(missing);
          adapter.notifyDataSetChanged();
          updateSelection();
          tell("Couldn't read a selected file or its type no longer matches.");
        });
      }
    });
  }

  private void finishWith(ArrayList<PickerRequest.Choice> choices, boolean persistable) {
    if (stopped || isFinishing() || choices.isEmpty()) return;
    setResult(RESULT_OK, request.result(choices, persistable));
    finish();
  }

  private boolean hasStoragePermission() {
    if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
    return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
  }

  private void askStorage() {
    try {
      if (Build.VERSION.SDK_INT >= 30) {
        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:" + getPackageName()));
        startActivity(intent);
      } else {
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, STORAGE_ACCESS);
      }
    } catch (RuntimeException ex) {
      tell("Storage settings could not be opened. Android picker is still available.");
    }
  }

  @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
    super.onRequestPermissionsResult(code, permissions, grants);
    if (code == STORAGE_ACCESS) load();
  }

  private void openSystemPicker() {
    Intent intent = request.systemIntent();
    ResolveInfo system = null;
    for (ResolveInfo candidate : getPackageManager().queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)) {
      if (candidate.activityInfo == null || candidate.activityInfo.packageName.equals(getPackageName())) continue;
      if ((candidate.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) continue;
      if (system == null || candidate.activityInfo.packageName.endsWith(".documentsui")) system = candidate;
      if (candidate.activityInfo.packageName.endsWith(".documentsui")) break;
    }
    if (system == null) { tell("Android picker is unavailable on this device."); return; }
    intent.setComponent(new ComponentName(system.activityInfo.packageName, system.activityInfo.name));
    try { startActivityForResult(intent, SYSTEM_PICK); }
    catch (RuntimeException ex) { tell("Android picker could not be opened."); }
  }

  @Override protected void onActivityResult(int code, int result, Intent data) {
    super.onActivityResult(code, result, data);
    if (code != SYSTEM_PICK || result != RESULT_OK || data == null) return;
    LinkedHashSet<Uri> uris = new LinkedHashSet<>();
    ClipData clip = data.getClipData();
    if (clip != null) for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
    if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
    boolean retainGrant = (data.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0;
    finishingSelection = true;
    updateSelection();
    listings.submit(() -> {
      ArrayList<PickerRequest.Choice> resultFiles = new ArrayList<>();
      try {
        for (Uri uri : uris) {
          if (uri == null || !"content".equals(uri.getScheme())) throw new IOException();
          String name = documentName(uri);
          String type = FileOpening.mimeType(name, getContentResolver().getType(uri));
          if (!request.matches(type)) throw new IOException();
          resultFiles.add(new PickerRequest.Choice(uri, name, type));
          if (!request.multiple) break;
        }
        if (resultFiles.isEmpty()) throw new IOException();
        runOnUiThread(() -> finishWith(resultFiles, retainGrant));
      } catch (IOException | RuntimeException ex) {
        runOnUiThread(() -> {
          if (stopped) return;
          finishingSelection = false;
          updateSelection();
          tell("Android picker did not return a matching file.");
        });
      }
    });
  }

  private String documentName(Uri uri) {
    try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
        null, null, null)) {
      if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
    }
    return "File";
  }

  private LinearLayout row(int color) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBackgroundColor(color);
    return row;
  }

  private TextView text(String value, int size, int color) {
    TextView view = new TextView(this);
    view.setText(value);
    view.setTextSize(size);
    view.setTextColor(color);
    view.setGravity(Gravity.CENTER_VERTICAL);
    return view;
  }

  private TextView action(String value, Runnable click) {
    TextView view = text(value, value.length() == 1 ? 24 : 13, palette.color("toolbarColor"));
    view.setTypeface(null, Typeface.BOLD);
    view.setGravity(Gravity.CENTER);
    view.setPadding(dp(8), 0, dp(8), 0);
    view.setOnClickListener(v -> click.run());
    return view;
  }

  private GradientDrawable tabBackground(boolean selected) {
    GradientDrawable drawable = new GradientDrawable();
    drawable.setCornerRadius(dp(5));
    drawable.setColor(palette.color(selected ? "background" : "surface"));
    if (selected) drawable.setStroke(dp(1), palette.color("accent"));
    return drawable;
  }

  private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
  private void tell(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

  private final class Rows extends BaseAdapter {
    @Override public int getCount() { return files.size(); }
    @Override public Entry getItem(int position) { return files.get(position); }
    @Override public long getItemId(int position) { return position; }
    @Override public View getView(int position, View recycled, ViewGroup parent) {
      FileRow row = recycled instanceof FileRow ? (FileRow) recycled : new FileRow();
      row.bind(getItem(position));
      return row;
    }
  }

  private final class FileRow extends LinearLayout {
    final ImageView icon;
    final TextView filename, metadata, indicator;
    File file;
    Future<?> pending;

    FileRow() {
      super(PickerActivity.this);
      setGravity(Gravity.CENTER_VERTICAL);
      setPadding(dp(7), dp(4), dp(8), dp(4));
      setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(68)));
      icon = new ImageView(PickerActivity.this);
      icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
      addView(icon, new LinearLayout.LayoutParams(dp(54), dp(54)));
      LinearLayout labels = new LinearLayout(PickerActivity.this);
      labels.setOrientation(VERTICAL);
      labels.setPadding(dp(10), 0, dp(8), 0);
      filename = text("", 15, palette.color("text"));
      filename.setSingleLine(true);
      filename.setEllipsize(TextUtils.TruncateAt.MIDDLE);
      labels.addView(filename);
      metadata = text("", 12, palette.muted());
      metadata.setSingleLine(true);
      labels.addView(metadata);
      addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
      indicator = text("", 21, palette.color("accent"));
      indicator.setGravity(Gravity.CENTER);
      addView(indicator, new LinearLayout.LayoutParams(dp(34), dp(54)));
    }

    void bind(Entry entry) {
      if (pending != null) pending.cancel(true);
      file = entry.file;
      String name = entry.file.getName();
      filename.setText(name);
      metadata.setText(entry.directory ? "Folder" : entry.type);
      boolean checked = selected.contains(entry.file);
      setBackgroundColor(checked
          ? Appearance.blend(palette.color("accent"), palette.color("surface"), .84f) : palette.color("surface"));
      indicator.setText(entry.directory ? "›" : request.multiple ? checked ? "✓" : "□" : "");
      setContentDescription(name + (entry.directory ? ", folder" : checked ? ", selected" : ""));
      int dot = name.lastIndexOf('.');
      String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
      icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
      icon.setImageDrawable(new FileIcon(entry.directory, extension,
          palette.color(entry.directory ? "folderColor" : "fileColor")));
      if (entry.directory || !entry.type.startsWith("image/")) return;
      pending = thumbnails.submit(() -> {
        Bitmap image = preview(entry.file);
        if (image == null || Thread.currentThread().isInterrupted()) return;
        runOnUiThread(() -> {
          if (stopped || !entry.file.equals(file)) return;
          icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
          icon.setImageBitmap(image);
        });
      });
    }
  }

  private static Bitmap preview(File file) {
    try {
      BitmapFactory.Options spec = new BitmapFactory.Options();
      spec.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getPath(), spec);
      spec.inSampleSize = 1;
      while (Math.max(spec.outWidth, spec.outHeight) / spec.inSampleSize > 220) spec.inSampleSize *= 2;
      spec.inJustDecodeBounds = false;
      return BitmapFactory.decodeFile(file.getPath(), spec);
    } catch (RuntimeException | OutOfMemoryError ex) {
      return null;
    }
  }

  private static final class Entry {
    final File file;
    final String type;
    final boolean directory;

    Entry(File file, String type, boolean directory) {
      this.file = file;
      this.type = type;
      this.directory = directory;
    }
  }
}
