package org.recto.reader;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.recto.reader.util.Text;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Books known to the app with their reading state, stored as one small JSON file. */
final class Library {
    static final class Book {
        String id, uri, parent, title, author, format, pos;
        long size, modified, added, opened;
        JSONObject style;
        float progress;
        int pages;
        /** Fixed-layout view settings, -1 = default. */
        int mode = -1, dir = -1, fit = -1, invert = -1;
        /** Found by a folder scan (as opposed to opened directly). */
        boolean folder, hidden;
        /** Bookmarks, newest first. Null when the book has none. */
        JSONArray marks;
        /** Optional user organisation; absent in libraries written by older versions. */
        JSONArray collections;
        boolean favorite, metadataEdited;

        private boolean revised;

        String coverKey() { return revised ? id + "_" + size + "_" + modified : id; }

        boolean hasState() {
            return hidden || opened > 0 || progress > 0 || pos != null || favorite || metadataEdited || marks != null
                    || collections != null || style != null || mode >= 0 || dir >= 0 || fit >= 0 || invert >= 0;
        }

        void updateSource(long length, long time) {
            if ((size > 0 && length > 0 && length != size) || (modified > 0 && time > 0 && time != modified))
                revised = true;
            if (length > 0) size = length;
            if (time > 0) modified = time;
        }

        JSONObject json() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id).put("uri", uri).put("title", title).put("author", author).put("format", format).put("pos", pos)
                    .put("size", size).put("added", added).put("opened", opened).put("progress", (double) progress)
                    .put("pages", pages).put("mode", mode).put("dir", dir).put("fit", fit).put("invert", invert).put("folder", folder);
            o.put("modified", modified).put("style", style).put("parent", parent);
            if (hidden) o.put("hidden", true);
            if (revised) o.put("revised", true);
            if (favorite) o.put("favorite", true);
            if (metadataEdited) o.put("metadataEdited", true);
            if (collections != null && collections.length() > 0) o.put("collections", collections);
            if (marks != null && marks.length() > 0) o.put("marks", marks);
            return o;
        }

        boolean inCollection(String name) {
            if (collections == null || name == null) return false;
            for (int i = 0; i < collections.length(); i++) if (name.equals(collections.optString(i))) return true;
            return false;
        }

        void setCollection(String name, boolean include) {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            if (collections != null) for (int i = 0; i < collections.length(); i++) {
                String value = collections.optString(i);
                if (!value.isEmpty()) names.add(value);
            }
            if (include) names.add(name); else names.remove(name);
            collections = new JSONArray(names);
        }

        Book copy() {
            Book b = new Book();
            b.id = id; b.uri = uri; b.title = title; b.author = author; b.format = format; b.pos = pos;
            b.size = size; b.added = added; b.opened = opened; b.progress = progress; b.pages = pages;
            b.mode = mode; b.dir = dir; b.fit = fit; b.invert = invert; b.folder = folder; b.modified = modified; b.style = style;
            b.favorite = favorite;
            b.parent = parent;
            b.hidden = hidden;
            b.revised = revised;
            b.metadataEdited = metadataEdited;
            if (collections != null) {
                try { b.collections = new JSONArray(collections.toString()); }
                catch (Exception e) { b.collections = collections; }
            }
            if (marks != null) {
                try {
                    b.marks = new JSONArray(marks.toString());
                } catch (Exception e) {
                    b.marks = marks;
                }
            }
            return b;
        }

        static Book of(JSONObject o) {
            Book b = new Book();
            b.id = o.optString("id");
            b.uri = o.optString("uri", null);
            b.title = o.optString("title", null);
            b.author = o.optString("author", null);
            b.format = o.optString("format", "");
            b.pos = o.optString("pos", null);
            b.size = o.optLong("size");
            b.added = o.optLong("added");
            b.opened = o.optLong("opened");
            b.progress = (float) o.optDouble("progress", 0);
            b.pages = o.optInt("pages");
            b.mode = o.optInt("mode", -1);
            b.dir = o.optInt("dir", -1);
            b.fit = o.optInt("fit", -1);
            b.invert = o.optInt("invert", -1);
            b.folder = o.optBoolean("folder");
            b.parent = o.optString("parent", null);
            b.hidden = o.optBoolean("hidden");
            b.modified = o.optLong("modified");
            b.revised = o.optBoolean("revised");
            b.style = o.optJSONObject("style");
            b.favorite = o.optBoolean("favorite");
            b.metadataEdited = o.optBoolean("metadataEdited");
            b.collections = o.optJSONArray("collections");
            b.marks = o.optJSONArray("marks");
            return b;
        }
    }

    static final int LIMIT = 32 << 20;
    private static Library instance;
    private final Application app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File file, backup;
    private boolean validPrimary;
    private final LinkedHashMap<String, Book> books = new LinkedHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    static synchronized Library get(Activity c) {
        if (instance == null) instance = new Library(c.getApplication());
        return instance;
    }

    private Library(Application c) {
        app = c;
        file = new File(c.getFilesDir(), "library.json");
        backup = new File(c.getFilesDir(), "library.json.bak");
        validPrimary = read(file);
        if (!validPrimary && (file.exists() || backup.exists())) {
            boolean recovered = read(backup);
            Toast.makeText(c, recovered ? R.string.library_recovered : R.string.library_damaged, Toast.LENGTH_LONG).show();
        }
    }

    private boolean read(File source) {
        try (FileInputStream in = new FileInputStream(source)) {
            JSONArray a = new JSONArray(new String(Text.readAll(in, LIMIT), StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                Book b = Book.of(a.getJSONObject(i));
                if (b.id.isEmpty() || books.put(b.id, b) != null) throw new IllegalArgumentException();
            }
            return true;
        } catch (Exception e) {
            books.clear();
            return false;
        }
    }

    static String idFor(String name, long size) { return Text.sha1(name + ":" + size); }

    // The file picker and a tree grant can address the same provider document.
    static String document(String uri) {
        if (uri == null || !uri.startsWith("content://")) return uri;
        int path = uri.indexOf('/', "content://".length());
        if (path < 0 || !uri.startsWith("/tree/", path)) return uri;
        int doc = uri.indexOf('/', path + 6);
        return doc >= 0 && uri.startsWith("/document/", doc) ? uri.substring(0, path) + uri.substring(doc) : uri;
    }

    synchronized Book findByUri(String uri) {
        if (uri == null) return null;
        String key = document(uri);
        for (Book b : books.values()) if (key.equals(document(b.uri))) return b;
        return null;
    }

    private static String volumePath(String uri) {
        String path = document(uri);
        return path.indexOf('%') < 0 ? path : Uri.decode(path);
    }

    static Book nextVolume(Book current, List<Book> books) {
        if (current.uri == null) return null;
        String path = volumePath(current.uri);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)^(.*?)([0-9]{1,8})(\\.(?:cbz|cbr|cbt|cb7|7z|zip|rar|tar|epub))$").matcher(path);
        if (!m.matches() || (m.group(1).endsWith("/") && !current.folder)) return null;
        String prefix = m.group(1), ext = m.group(3);
        int next = Integer.parseInt(m.group(2)) + 1;
        Book match = null;
        for (Book b : books) {
            if (b.uri == null || !m.reset(volumePath(b.uri)).matches()) continue;
            if (prefix.equals(m.group(1)) && ext.equalsIgnoreCase(m.group(3)) && Integer.parseInt(m.group(2)) == next) {
                if (match != null) return null;
                match = b;
            }
        }
        return match;
    }

    private static String freeId(Map<String, Book> books, String id) {
        return books.containsKey(id) ? id + "-" + java.util.UUID.randomUUID() : id;
    }

    synchronized String availableId(String id) { return freeId(books, id); }

    static final class ScanResult {
        int found, added, moved;
        boolean changed;
        final List<String> staleCovers = new ArrayList<>();

        void update(Book old, Book found) {
            if (found.parent != null && !found.parent.equals(old.parent)) {
                old.parent = found.parent;
                changed = true;
            }
            if (old.folder && !old.uri.equals(found.uri)) {
                old.uri = found.uri;
                changed = true;
            }
            if ((found.size <= 0 || old.size == found.size)
                    && (found.modified <= 0 || old.modified == found.modified)) return;
            String key = old.coverKey();
            old.updateSource(found.size, found.modified);
            if (!key.equals(old.coverKey())) staleCovers.add(key);
            changed = true;
        }
    }

    static String treeRoot(Book b) {
        if (!b.folder || b.uri == null) return null;
        int split = b.uri.lastIndexOf("/document/");
        return split >= 0 ? b.uri.substring(0, split) : null;
    }

    /** A completed parent listing is enough even if another branch failed or was too deep. */
    static boolean confirmedMissing(Book b, Set<String> complete) {
        if (b.folder && b.parent != null && complete.contains(b.parent)) return true;
        String root = treeRoot(b);
        return root != null && complete.contains(root);
    }

    /** Match locations first. A name and size can only identify a move when both sides are unique. */
    static ScanResult mergeScan(Map<String, Book> books, List<Book> found, Set<String> complete) {
        ScanResult result = new ScanResult();
        Map<String, Book> fresh = new LinkedHashMap<>();
        for (Book b : found) fresh.put(document(b.uri), b);
        result.found = fresh.size();
        Map<String, Book> missing = new HashMap<>(), placeholders = new HashMap<>();
        Set<String> ambiguous = new HashSet<>(), seen = new HashSet<>();
        for (Book b : fresh.values()) if (!seen.add(b.id)) ambiguous.add(b.id);
        List<Book> absent = new ArrayList<>();
        for (Book old : books.values()) {
            Book same = fresh.remove(document(old.uri));
            if (same != null) {
                if (old.folder && !old.hasState() && old.id.indexOf('-') >= 0 && old.id.startsWith(same.id + "-")
                        && old.modified > 0 && old.modified == same.modified && old.size == same.size)
                    placeholders.put(same.id, old);
                result.update(old, same);
                continue;
            }
            if (!confirmedMissing(old, complete)) continue;
            absent.add(old);
            // Older IDs are the name/size hash. Collisions have a unique suffix.
            String key = old.id.split("-", 2)[0];
            if (missing.put(key, old) != null) ambiguous.add(key);
        }
        // A previous partial scan may have added the destination before confirming the move.
        for (Map.Entry<String, Book> entry : placeholders.entrySet()) {
            Book original = missing.get(entry.getKey()), copy = entry.getValue();
            String root = treeRoot(copy);
            if (original == null || ambiguous.contains(entry.getKey()) || !original.hasState()
                    || !original.id.equals(entry.getKey()) || original.added >= copy.added
                    || original.size <= 0 || original.size != copy.size || original.modified != copy.modified
                    || root == null || !root.equals(treeRoot(original))) continue;
            result.update(original, copy);
            books.remove(copy.id);
            result.staleCovers.add(copy.coverKey());
            result.moved++;
        }
        for (Book b : fresh.values()) {
            Book old = b.size > 0 && !ambiguous.contains(b.id) ? missing.get(b.id) : null;
            if (old != null && old.size == b.size) {
                result.update(old, b);
                result.moved++;
            } else {
                b.id = freeId(books, b.id);
                books.put(b.id, b);
                result.added++;
                result.changed = true;
            }
        }
        for (Book b : absent) if (!b.hasState() && !fresh.containsKey(document(b.uri))) {
            books.remove(b.id);
            result.staleCovers.add(b.coverKey());
            result.changed = true;
        }
        return result;
    }

    synchronized List<Book> all() { return list(false); }

    synchronized List<Book> records() { return new ArrayList<>(books.values()); }

    synchronized List<Book> snapshots() {
        List<Book> out = new ArrayList<>(books.size());
        for (Book b : books.values()) out.add(b.copy());
        return out;
    }

    synchronized void edit(Runnable action) { edit(action, null); }

    synchronized void edit(Runnable action, String message) {
        action.run();
        save(message);
    }

    synchronized int restore(ReadingBackup backup, Prefs prefs) throws JSONException {
        return backup.restore(books.values(), prefs);
    }

    synchronized List<Book> list(boolean hidden) {
        List<Book> l = new ArrayList<>();
        for (Book b : books.values()) if (b.hidden == hidden) l.add(b);
        Collections.sort(l, (a, b) -> {
            long recentA = Math.max(a.opened, a.added), recentB = Math.max(b.opened, b.added);
            if (recentA != recentB) return Long.compare(recentB, recentA);
            return org.recto.reader.util.Natural.cmp(a.title == null ? "" : a.title, b.title == null ? "" : b.title);
        });
        return l;
    }

    synchronized void put(Book b) {
        books.put(b.id, b);
        save();
    }

    synchronized void remove(Book b) {
        if (b.folder || b.parent != null) b.hidden = true;
        else books.remove(b.id);
        save();
    }

    synchronized ScanResult applyScan(Context context, List<Book> found, Set<String> complete) {
        ScanResult result = mergeScan(books, found, complete);
        for (String key : result.staleCovers) io.execute(() -> Covers.forget(context, key));
        if (result.changed) save();
        return result;
    }

    private boolean saveQueued;
    private String saveMessage;

    /**
     * Writes asynchronously and atomically (temp file + rename). The JSON is built on the I/O
     * thread from a snapshot, and saves requested while one is queued are merged into it, so the
     * caller (usually the UI thread) never pays for serializing a large library.
     */
    void save() { save(null); }

    synchronized void save(String message) {
        if (message != null) saveMessage = message;
        if (saveQueued) return;
        saveQueued = true;
        io.execute(this::write);
    }

    static final class TooLarge extends IOException {}

    static int checkedSize(int written, int additional) throws TooLarge {
        if (additional > LIMIT - written) throw new TooLarge();
        return written + additional;
    }

    private void write() {
        File tmp = new File(file.getPath() + ".tmp");
        try {
            List<Book> snapshot;
            String message;
            synchronized (this) {
                saveQueued = false;
                message = saveMessage;
                saveMessage = null;
                snapshot = new ArrayList<>(books.size());
                for (Book b : books.values()) snapshot.add(b.copy());
            }
            try (FileOutputStream fileOut = new FileOutputStream(tmp);
                 BufferedOutputStream out = new BufferedOutputStream(fileOut)) {
                int size = 2; // Include both brackets before accepting the last entry.
                out.write('[');
                for (Book b : snapshot) {
                    if (size > 2) {
                        size = checkedSize(size, 1);
                        out.write(',');
                    }
                    byte[] data = b.json().toString().getBytes(StandardCharsets.UTF_8);
                    size = checkedSize(size, data.length);
                    out.write(data);
                }
                out.write(']');
                out.flush();
                fileOut.getFD().sync();
            }
            if (file.exists()) {
                File previous = validPrimary ? backup : new File(file.getPath() + ".damaged-" + System.currentTimeMillis());
                if (!file.renameTo(previous)) throw new IOException();
            }
            validPrimary = tmp.renameTo(file);
            if (!validPrimary) throw new IOException();
            if (message != null) main.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
        } catch (Exception e) {
            tmp.delete();
            int error = e instanceof TooLarge ? R.string.library_too_large : R.string.library_save_failed;
            main.post(() -> Toast.makeText(app, error, Toast.LENGTH_LONG).show());
        }
    }
}
