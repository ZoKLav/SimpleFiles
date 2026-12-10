package com.zoeykl.SimpleFiles;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZFileOptions;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ArchiveFiles {
  private static final int BUFFER = 64 * 1024;
  private static final Object COMMIT = new Object();

  enum Format { ZIP, SEVEN_Z, TAR_GZ, TAR }

  static Format format(String name) {
    String lower = name.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".zip")) return Format.ZIP;
    if (lower.endsWith(".7z")) return Format.SEVEN_Z;
    if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) return Format.TAR_GZ;
    if (lower.endsWith(".tar")) return Format.TAR;
    return null;
  }

  static String baseName(String name) {
    int suffix = name.toLowerCase(Locale.ROOT).endsWith(".tar.gz") ? 7 : name.length() - name.lastIndexOf('.');
    return name.length() > suffix ? name.substring(0, name.length() - suffix) : "Extracted files";
  }

  static Catalog list(File file, char[] password, boolean modern) throws IOException {
    Catalog result = new Catalog();
    visit(file, password, modern, false, (item, data) -> {
      if (item.path == null || !item.supported) result.skipped++;
      else result.entries.add(item);
    });
    return result;
  }

  static File extract(File archive, File parent, String selected, char[] password, boolean modern) throws IOException {
    parent = parent.getCanonicalFile();
    File staging = temporaryDirectory(parent);
    boolean complete = false;
    try {
      byte[] buffer = new byte[BUFFER];
      int[] extracted = {0};
      String rootPath = staging.getCanonicalPath() + File.separator;
      visit(archive, password, modern, true, (item, data) -> {
        if (!item.supported || item.path == null || (selected != null && !item.path.equals(selected)
            && !item.path.startsWith(selected + "/"))) return;
        File output = new File(staging, item.path).getCanonicalFile();
        if (!output.getPath().startsWith(rootPath)) throw new IOException("Entry escapes the extraction folder");
        if (item.directory) mkdir(output);
        else {
          mkdir(output.getParentFile());
          if (!output.createNewFile()) throw new IOException("More than one entry uses " + item.path);
          CRC32 checksum = item.crc < 0 ? null : new CRC32();
          long copied;
          try (InputStream source = data.open();
               OutputStream target = new BufferedOutputStream(new FileOutputStream(output))) {
            copied = transfer(source, target, buffer, checksum, item.size);
          }
          if (item.size >= 0 && copied != item.size) throw new IOException("Incomplete entry: " + item.path);
          if (checksum != null && checksum.getValue() != item.crc)
            throw new IOException("Checksum failed: " + item.path);
        }
        extracted[0]++;
      });
      if (selected != null && extracted[0] == 0) throw new IOException("The selected entry is unavailable");
      File saved;
      synchronized (COMMIT) {
        String name = baseName(archive.getName());
        saved = new File(parent, name);
        for (int i = 2; saved.exists(); i++) saved = new File(parent, name + " (" + i + ")");
        commit(staging, saved);
      }
      complete = true;
      return saved;
    } finally {
      if (!complete) removeStaging(staging);
    }
  }

  static File createZip(ArrayList<File> selected, File parent, String requestedName) throws IOException {
    if (selected.isEmpty()) throw new IOException("Select files or folders first");
    String name = requestedName.trim();
    if (name.isEmpty() || !name.equals(safePath(name)) || name.contains("/"))
      throw new IOException("Enter a ZIP filename");
    if (!name.toLowerCase(Locale.ROOT).endsWith(".zip")) name += ".zip";
    parent = parent.getCanonicalFile();
    File destination = new File(parent, name);
    if (destination.exists()) throw new IOException("An archive with that name already exists");
    File staging = File.createTempFile(".simplefiles-", ".part", parent);
    boolean complete = false;
    try {
      try (ZipOutputStream output = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(staging)))) {
        byte[] buffer = new byte[BUFFER];
        for (File file : selected) {
          File absolute = file.getAbsoluteFile();
          File direct = new File(absolute.getParentFile().getCanonicalFile(), absolute.getName());
          File canonical = direct.getCanonicalFile();
          if (!canonical.equals(direct)) throw new IOException("A selected item is a link");
          if (destination.getCanonicalPath().startsWith(canonical.getPath() + File.separator))
            throw new IOException("Choose a destination outside the selected folders");
          writeZipEntry(canonical, file.getName(), output, buffer);
        }
      }
      synchronized (COMMIT) { commit(staging, destination); }
      complete = true;
      return destination;
    } finally {
      if (!complete) staging.delete();
    }
  }

  private static void writeZipEntry(File file, String path, ZipOutputStream output, byte[] buffer) throws IOException {
    checkCancelled();
    if (!path.equals(safePath(path)) || !file.getCanonicalFile().equals(file.getAbsoluteFile()))
      throw new IOException("Cannot archive " + path);
    boolean directory = file.isDirectory();
    if (!directory && !file.isFile()) throw new IOException("Cannot read " + path);
    ZipEntry entry = new ZipEntry(directory ? path + "/" : path);
    long modified = file.lastModified();
    if (modified > 0) entry.setTime(modified);
    output.putNextEntry(entry);
    if (!directory) {
      try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
        transfer(input, output, buffer, null, -1);
      }
    }
    output.closeEntry();
    if (directory) {
      File[] children = file.listFiles();
      if (children == null) throw new IOException("Cannot read folder " + path);
      Arrays.sort(children, (a, b) -> a.getName().compareTo(b.getName()));
      for (File child : children) writeZipEntry(child, path + "/" + child.getName(), output, buffer);
    }
  }

  private static void visit(File file, char[] password, boolean modern, boolean extract, Visitor visitor) throws IOException {
    Format type = format(file.getName());
    if (!modern) {
      if (type != Format.ZIP) throw new IOException("This archive format requires Android 8.0 or later");
      visitLegacyZip(file, visitor);
    } else if (type == Format.ZIP) {
      try (FileInputStream input = new FileInputStream(file);
           org.apache.commons.compress.archivers.zip.ZipFile archive =
               new org.apache.commons.compress.archivers.zip.ZipFile(input.getChannel(), file.getName(), Charset.isSupported("CP437") ? "CP437" : "UTF-8", true)) {
        Enumeration<ZipArchiveEntry> entries = archive.getEntries();
        while (entries.hasMoreElements()) {
          checkCancelled();
          ZipArchiveEntry entry = entries.nextElement();
          int method = entry.getMethod();
          boolean bundled = method == 0 || method == 1 || method == 6 || method == 8
              || method == 9 || method == 12 || method == 95;
          boolean supported = !entry.isUnixSymlink()
              && (entry.isDirectory() || (bundled && archive.canReadEntryData(entry)));
          Item item = new Item(entry.getName(), entry.isDirectory(), entry.getSize(), entry.getCrc(), supported);
          visitor.visit(item, () -> archive.getInputStream(entry));
        }
      }
    } else if (type == Format.SEVEN_Z) {
      SevenZFileOptions options = SevenZFileOptions.builder().withMaxMemoryLimitInKb(128 * 1024).build();
      try (FileInputStream input = new FileInputStream(file);
           SevenZFile archive = new SevenZFile(input.getChannel(), file.getName(), password, options)) {
        if (!extract) {
          for (SevenZArchiveEntry entry : archive.getEntries()) {
            checkCancelled();
            visitor.visit(sevenItem(entry), null);
          }
        } else {
          SevenZArchiveEntry entry;
          while ((entry = archive.getNextEntry()) != null) {
            checkCancelled();
            visitor.visit(sevenItem(entry), () -> new InputStream() {
              @Override public int read() throws IOException { return archive.read(); }
              @Override public int read(byte[] b, int off, int len) throws IOException { return archive.read(b, off, len); }
            });
          }
        }
      }
    } else if (type == Format.TAR || type == Format.TAR_GZ) {
      try (InputStream input = new BufferedInputStream(new FileInputStream(file));
           InputStream contents = type == Format.TAR_GZ ? new GZIPInputStream(input, BUFFER) : input;
           TarArchiveInputStream archive = new TarArchiveInputStream(new CancellableInput(contents))) {
        TarArchiveEntry entry;
        while ((entry = archive.getNextEntry()) != null) {
          checkCancelled();
          if (!entry.isCheckSumOK()) throw new IOException("Invalid TAR header");
          boolean supported = entry.isDirectory()
              || (entry.isFile() && !entry.isLink() && !entry.isSymbolicLink() && !entry.isSparse()
                  && !entry.isBlockDevice() && !entry.isCharacterDevice() && !entry.isFIFO());
          Item item = new Item(entry.getName(), entry.isDirectory(), entry.getSize(), -1, supported);
          visitor.visit(item, () -> new FilterInputStream(archive) { @Override public void close() { } });
        }
        if (type == Format.TAR_GZ) {
          byte[] tail = new byte[BUFFER];
          while (contents.read(tail) != -1) checkCancelled();
        }
      }
    } else {
      throw new IOException("Unsupported archive type");
    }
  }

  private static void visitLegacyZip(File file, Visitor visitor) throws IOException {
    try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(file)) {
      Enumeration<? extends ZipEntry> entries = archive.entries();
      while (entries.hasMoreElements()) {
        checkCancelled();
        ZipEntry entry = entries.nextElement();
        boolean supported = entry.isDirectory() || entry.getMethod() == ZipEntry.STORED
            || entry.getMethod() == ZipEntry.DEFLATED;
        Item item = new Item(entry.getName(), entry.isDirectory(), entry.getSize(), entry.getCrc(), supported);
        visitor.visit(item, () -> archive.getInputStream(entry));
      }
    }
  }

  private static Item sevenItem(SevenZArchiveEntry entry) {
    boolean supported = !entry.isAntiItem()
        && (!entry.getHasWindowsAttributes() || (entry.getWindowsAttributes() & 0x400) == 0);
    return new Item(entry.getName(), entry.isDirectory(), entry.getSize(), -1, supported);
  }

  private static long transfer(InputStream input, OutputStream output, byte[] buffer,
                               CRC32 checksum, long limit) throws IOException {
    if (input == null) throw new IOException("Archive entry cannot be read");
    long total = 0;
    int count;
    while ((count = input.read(buffer)) != -1) {
      checkCancelled();
      if (limit >= 0 && count > limit - total) throw new IOException("Entry exceeds its reported size");
      if (checksum != null) checksum.update(buffer, 0, count);
      output.write(buffer, 0, count);
      total += count;
    }
    return total;
  }

  static String safePath(String input) {
    if (input == null) return null;
    String path = input.replace('\\', '/');
    if (path.startsWith("/") || path.indexOf('\0') >= 0 || path.indexOf(':') >= 0) return null;
    StringBuilder out = new StringBuilder();
    for (String piece : path.split("/")) {
      if (piece.equals("..")) return null;
      if (piece.isEmpty() || piece.equals(".")) continue;
      if (out.length() > 0) out.append('/');
      out.append(piece);
    }
    return out.length() == 0 ? null : out.toString();
  }

  private static void mkdir(File directory) throws IOException {
    if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
      throw new IOException("Cannot create folder " + directory.getName());
  }

  private static File temporaryDirectory(File parent) throws IOException {
    File staging = new File(parent, ".simplefiles-" + UUID.randomUUID());
    if (!staging.mkdir()) throw new IOException("Cannot create an extraction folder here");
    return staging;
  }

  private static void commit(File staging, File destination) throws IOException {
    checkCancelled();
    if (destination.exists() || !staging.renameTo(destination))
      throw new IOException("Cannot save " + destination.getName());
  }

  private static void removeStaging(File file) {
    try {
      if (file.equals(file.getCanonicalFile())) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) removeStaging(child);
      }
    } catch (IOException ignored) { }
    file.delete();
  }

  private static void checkCancelled() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Archive operation cancelled");
  }

  private interface Visitor { void visit(Item item, Data data) throws IOException; }
  private interface Data { InputStream open() throws IOException; }

  private static final class CancellableInput extends FilterInputStream {
    CancellableInput(InputStream stream) { super(stream); }
    @Override public int read() throws IOException { checkCancelled(); return super.read(); }
    @Override public int read(byte[] b, int off, int size) throws IOException {
      checkCancelled();
      return super.read(b, off, size);
    }
    @Override public long skip(long size) throws IOException {
      checkCancelled();
      return super.skip(Math.min(size, BUFFER));
    }
  }

  static final class Catalog {
    final ArrayList<Item> entries = new ArrayList<>();
    int skipped;
  }

  static final class Item {
    final String path;
    final boolean directory, supported;
    final long size, crc;

    Item(String name, boolean directory, long size, long crc, boolean supported) {
      this.path = safePath(name);
      this.directory = directory;
      this.size = size;
      this.crc = crc;
      this.supported = supported;
    }
  }
}
