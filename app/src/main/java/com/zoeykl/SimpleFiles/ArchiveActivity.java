package com.zoeykl.SimpleFiles;

// Developed by ZoeyKL

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.apache.commons.compress.PasswordRequiredException;

import java.io.File;
import java.io.InterruptedIOException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class ArchiveActivity extends Activity {
  static final String PATH = "archive_path";
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final ArrayList<Row> visible = new ArrayList<>();
  private Appearance palette;
  private ArchiveFiles.Catalog catalog;
  private File archive;
  private char[] password;
  private Future<?> task;
  private int revision;
  private String prefix = "";
  private TextView address, summary, empty, extract;
  private Rows rows;

  @Override public void onCreate(Bundle state) {
    palette = new Appearance(this);
    setTheme(palette.themeResource());
    super.onCreate(state);
    String path = getIntent().getStringExtra(PATH);
    if (path == null) { finish(); return; }
    archive = new File(path);
    if (state != null) prefix = state.getString("prefix", "");
    build();
    load();
  }

  @Override protected void onSaveInstanceState(Bundle out) {
    super.onSaveInstanceState(out);
    out.putString("prefix", prefix);
  }

  @Override protected void onDestroy() {
    cancelTask();
    worker.shutdownNow();
    if (password != null) Arrays.fill(password, '\0');
    super.onDestroy();
  }

  private void build() {
    int surface = palette.color("surface");
    getWindow().setStatusBarColor(surface);
    LinearLayout root = header(surface);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(palette.color("background"));
    setContentView(root);

    LinearLayout title = header(surface);
    title.addView(action("←", "Back", this::onBackPressed), new LinearLayout.LayoutParams(dp(48), dp(52)));
    TextView filename = text(archive.getName(), palette.color("text"), 20);
    filename.setSingleLine(true);
    filename.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    title.addView(filename, new LinearLayout.LayoutParams(0, dp(52), 1));
    if (ArchiveFiles.format(archive.getName()) == ArchiveFiles.Format.SEVEN_Z) {
      title.addView(action("Password", "Enter 7z password", () -> askPassword(this::load)),
          new LinearLayout.LayoutParams(-2, dp(48)));
    }
    root.addView(title);

    LinearLayout location = header(surface);
    location.addView(action("↑", "Parent folder", this::up), new LinearLayout.LayoutParams(dp(48), dp(44)));
    address = text("", palette.muted(), 13);
    address.setSingleLine(true);
    address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    location.addView(address, new LinearLayout.LayoutParams(0, dp(44), 1));
    root.addView(location);

    FrameLayout view = new FrameLayout(this);
    ListView list = new ListView(this);
    rows = new Rows();
    list.setAdapter(rows);
    list.setOnItemClickListener((parent, itemView, position, id) -> open(visible.get(position)));
    view.addView(list, new FrameLayout.LayoutParams(-1, -1));
    empty = text("Reading archive…", palette.muted(), 15);
    empty.setGravity(Gravity.CENTER);
    empty.setPadding(dp(20), 0, dp(20), 0);
    view.addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
    list.setEmptyView(empty);
    root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));

    LinearLayout commands = header(surface);
    summary = text("", palette.muted(), 12);
    summary.setPadding(dp(12), 0, 0, 0);
    commands.addView(summary, new LinearLayout.LayoutParams(0, dp(52), 1));
    extract = action("Extract all", null, () -> extract(prefix.isEmpty() ? null : prefix));
    extract.setEnabled(false);
    commands.addView(extract, new LinearLayout.LayoutParams(-2, dp(52)));
    root.addView(commands);
  }

  private void load() {
    empty.setText("Reading archive…");
    submit(null, this::load, secret -> ArchiveFiles.list(archive, secret, Build.VERSION.SDK_INT >= 26), opened -> {
      catalog = opened;
      showDirectory();
    });
  }

  private void showDirectory() {
    if (catalog == null) return;
    visible.clear();
    String parent = prefix.isEmpty() ? "" : prefix + "/";
    LinkedHashMap<String, Row> children = new LinkedHashMap<>();
    for (ArchiveFiles.Item item : catalog.entries) {
      if (!item.path.startsWith(parent)) continue;
      String remainder = item.path.substring(parent.length());
      if (remainder.isEmpty()) continue;
      int next = remainder.indexOf('/');
      String name = next < 0 ? remainder : remainder.substring(0, next);
      boolean directory = next >= 0 || item.directory;
      if (directory || !children.containsKey(name))
        children.put(name, new Row(parent + name, name, directory, item.size));
    }
    visible.addAll(children.values());
    visible.sort((a, b) -> {
      if (a.directory != b.directory) return a.directory ? -1 : 1;
      return String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name);
    });
    rows.notifyDataSetChanged();
    address.setText(prefix.isEmpty() ? "/" : "/" + prefix);
    summary.setText(catalog.skipped == 0 ? visible.size() + " entries"
        : visible.size() + " entries · " + catalog.skipped + " skipped");
    empty.setText("This folder is empty.");
    extract.setText(prefix.isEmpty() ? "Extract all" : "Extract folder");
    extract.setEnabled(!catalog.entries.isEmpty());
  }

  private void open(Row row) {
    if (row.directory) {
      prefix = row.path;
      showDirectory();
    } else {
      new DialogTheme.Builder(this).setTitle(row.name).setMessage(row.path + sizeText(row.size))
          .setNegativeButton("Close", null)
          .setPositiveButton("Extract file", (dialog, which) -> extract(row.path)).show();
    }
  }

  private void extract(String name) {
    if (catalog == null) return;
    new DialogTheme.Builder(this).setTitle(name == null ? "Extract archive?" : "Extract selection?")
        .setMessage("Files will go into a new folder next to the archive.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Extract", (dialog, button) -> startExtraction(name)).show();
  }

  private void startExtraction(String name) {
    submit("Extracting…", () -> startExtraction(name),
        secret -> ArchiveFiles.extract(archive, archive.getParentFile(), name, secret, Build.VERSION.SDK_INT >= 26), destination -> {
          Toast.makeText(this, "Extracted to " + destination.getName(), Toast.LENGTH_LONG).show();
        });
  }

  private void askPassword(Runnable retry) {
    EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    new DialogTheme.Builder(this).setTitle("7z password").setView(input)
        .setNegativeButton("Cancel", null).setPositiveButton("Try password", (dialog, which) -> {
          if (password != null) Arrays.fill(password, '\0');
          password = new char[input.length()];
          input.getText().getChars(0, input.length(), password, 0);
          input.getText().clear();
          retry.run();
        }).show();
  }

  private <T> void submit(String message, Runnable retry, Work<T> work, Result<T> result) {
    cancelTask();
    int token = revision;
    char[] secret = password == null ? null : password.clone();
    AlertDialog progress = message == null ? null : new DialogTheme.Builder(this).setMessage(message)
        .setNegativeButton("Cancel", (dialog, which) -> cancelTask()).create();
    if (progress != null) {
      progress.setOnCancelListener(dialog -> cancelTask());
      progress.show();
    }
    task = worker.submit(() -> {
      try {
        T value = work.run(secret);
        runOnUiThread(() -> {
          if (token != revision || isFinishing()) return;
          if (progress != null) progress.dismiss();
          result.accept(value);
        });
      } catch (Exception | OutOfMemoryError ex) {
        runOnUiThread(() -> {
          if (token != revision || isFinishing()) return;
          if (progress != null) progress.dismiss();
          if (ex instanceof InterruptedIOException) return;
          if (catalog == null) empty.setText("The archive could not be read.");
          if (ex instanceof PasswordRequiredException) askPassword(retry);
          else {
            String details = ex.getMessage();
            DialogTheme.Builder error = new DialogTheme.Builder(this);
            error.setTitle("Archive operation failed").setMessage(details == null ? "The archive could not be processed." : details)
                .setPositiveButton("Close", null);
            if (ArchiveFiles.format(archive.getName()) == ArchiveFiles.Format.SEVEN_Z)
              error.setNeutralButton("Try password", (dialog, which) -> askPassword(retry));
            error.show();
          }
        });
      } finally {
        if (secret != null) Arrays.fill(secret, '\0');
      }
    });
  }

  private void cancelTask() {
    revision++;
    if (task != null) { task.cancel(true); task = null; }
  }

  private void up() {
    if (prefix.isEmpty()) return;
    int slash = prefix.lastIndexOf('/');
    prefix = slash < 0 ? "" : prefix.substring(0, slash);
    showDirectory();
  }

  @Override public void onBackPressed() {
    if (prefix.isEmpty()) super.onBackPressed();
    else up();
  }

  private LinearLayout header(int background) {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBackgroundColor(background);
    return row;
  }

  private TextView action(String title, String description, Runnable click) {
    TextView view = text(title, palette.color("toolbarColor"), title.length() == 1 ? 22 : 14);
    view.setPadding(dp(10), 0, dp(10), 0);
    view.setGravity(Gravity.CENTER);
    if (description != null) view.setContentDescription(description);
    view.setOnClickListener(v -> click.run());
    return view;
  }

  private TextView text(String title, int color, int size) {
    TextView view = new TextView(this);
    view.setText(title);
    view.setTextColor(color);
    view.setTextSize(size);
    view.setGravity(Gravity.CENTER_VERTICAL);
    return view;
  }

  private String sizeText(long size) {
    return size < 0 ? "" : "  ·  " + NumberFormat.getIntegerInstance().format(size) + " bytes";
  }

  private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

  private interface Work<T> { T run(char[] password) throws Exception; }
  private interface Result<T> { void accept(T value); }

  private static final class Row {
    final String path, name;
    final boolean directory;
    final long size;
    Row(String path, String name, boolean directory, long size) {
      this.path = path;
      this.name = name;
      this.directory = directory;
      this.size = size;
    }
  }

  private final class Rows extends BaseAdapter {
    @Override public int getCount() { return visible.size(); }
    @Override public Row getItem(int position) { return visible.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
      TextView view = recycled instanceof TextView ? (TextView) recycled : text("", palette.color("text"), 14);
      Row row = getItem(position);
      view.setSingleLine(true);
      view.setEllipsize(TextUtils.TruncateAt.MIDDLE);
      view.setPadding(dp(12), 0, dp(12), 0);
      view.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(52)));
      FileIcon icon = new FileIcon(row.directory, "", palette.color(row.directory ? "folderColor" : "fileColor"));
      icon.setBounds(0, 0, dp(30), dp(30));
      view.setCompoundDrawables(icon, null, null, null);
      view.setCompoundDrawablePadding(dp(11));
      view.setText(row.name + (row.directory ? "  ›" : sizeText(row.size)));
      return view;
    }
  }
}
