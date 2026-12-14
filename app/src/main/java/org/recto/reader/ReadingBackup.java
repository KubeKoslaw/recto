package org.recto.reader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.recto.reader.marks.Marks;
import org.recto.reader.util.Text;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reading state only. The backup never supplies a URI or a file permission. */
final class ReadingBackup {
    private final Map<String, Library.Book> locations = new HashMap<>();
    private final Map<String, Library.Book> unique = new HashMap<>();
    private final JSONObject settings;

    private static String location(Library.Book b) {
        return Text.sha1(Library.document(b.uri) + "|" + b.size);
    }

    static Map<String, Library.Book> dedupe(List<Library.Book> books) {
        Map<String, Library.Book> byLocation = new LinkedHashMap<>();
        for (Library.Book b : books) {
            if (b.uri == null) continue;
            String loc = location(b);
            Library.Book prev = byLocation.get(loc);
            if (prev == null || b.opened > prev.opened || (b.opened == prev.opened && b.hasState() && !prev.hasState()))
                byLocation.put(loc, b);
        }
        return byLocation;
    }

    static void write(OutputStream out, List<Library.Book> books, Prefs prefs) throws Exception {
        JSONArray states = new JSONArray();
        for (Map.Entry<String, Library.Book> entry : dedupe(books).entrySet()) {
            Library.Book b = entry.getValue();
            states.put(new JSONObject().put("location", entry.getKey()).put("id", b.id.split("-", 2)[0]).put("size", b.size)
                    .put("opened", b.opened).put("pos", b.pos).put("progress", (double) b.progress)
                    .put("marks", b.marks).put("style", b.style).put("mode", b.mode).put("dir", b.dir)
                    .put("fit", b.fit).put("invert", b.invert));
        }
        byte[] bytes = new JSONObject().put("recto", 1).put("books", states).put("settings", prefs.exportSettings())
                .toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > Library.LIMIT) throw new java.io.IOException();
        out.write(bytes);
    }

    ReadingBackup(InputStream in) throws Exception {
        JSONObject data = new JSONObject(new String(Text.readAll(in, Library.LIMIT), StandardCharsets.UTF_8));
        if (data.getInt("recto") != 1) throw new JSONException("Version");
        settings = data.getJSONObject("settings");
        Prefs.validate(settings, false);
        JSONArray states = data.getJSONArray("books");
        for (int i = 0; i < states.length(); i++) {
            JSONObject o = states.getJSONObject(i);
            Library.Book b = Library.Book.of(o);
            if (b.id.isEmpty() || o.getLong("opened") < 0 || !(o.getDouble("progress") >= 0 && b.progress <= 1))
                throw new JSONException("Progress");
            if (b.fit < -1 || b.fit > 2) throw new JSONException("Layout");
            for (int option : new int[]{b.mode, b.dir, b.invert})
                if (option < -1 || option > 1) throw new JSONException("Layout");
            if (o.has("style")) Prefs.validate(o.getJSONObject("style"), true);
            if (o.has("pos")) checkPosition(o.getString("pos"));
            if (o.has("marks")) {
                JSONArray marks = o.getJSONArray("marks");
                if (marks.length() > Marks.MAX) throw new JSONException("Bookmarks");
                for (int j = 0; j < marks.length(); j++) {
                    JSONObject mark = marks.getJSONObject(j);
                    checkPosition(mark.getString("pos"));
                    if (mark.getString("label").length() > Marks.MAX_LABEL
                            || mark.optString("note", "").length() > Marks.MAX_NOTE) throw new JSONException("Label");
                }
                b.marks = Marks.write(Marks.read(marks));
            }
            if (locations.put(o.getString("location"), b) != null) throw new JSONException("Duplicate");
            unique.put(b.id, unique.containsKey(b.id) ? null : b);
        }
    }

    static boolean validPosition(String pos) {
        return pos != null && pos.matches("(p:[0-9]{1,9}|c:[0-9]{1,9}:-?[0-9]{1,9}):[01](\\.[0-9]{1,6})?(:[0-9]{1,9})?");
    }

    private static void checkPosition(String pos) throws JSONException {
        if (!validPosition(pos)) throw new JSONException("Position");
    }

    int total() { return locations.size(); }

    static Map<Library.Book, Library.Book> match(Collection<Library.Book> current,
                                                 Map<String, Library.Book> locations,
                                                 Map<String, Library.Book> unique) {
        Map<String, Library.Book> localUnique = new HashMap<>(unique);
        Set<String> seen = new HashSet<>();
        Map<Library.Book, Library.Book> matches = new HashMap<>();
        for (Library.Book b : current) {
            String key = b.id.split("-", 2)[0];
            if (!seen.add(key)) localUnique.remove(key);
        }
        for (Library.Book b : current) {
            if (b.uri == null) continue;
            Library.Book saved = locations.get(location(b));
            if (saved != null) {
                localUnique.remove(saved.id);
                if (saved.size == b.size) matches.put(b, saved);
            }
        }
        for (Library.Book b : current) {
            if (b.uri == null || matches.containsKey(b) || b.size <= 0) continue;
            Library.Book saved = localUnique.get(b.id.split("-", 2)[0]);
            if (saved != null && saved.size == b.size) matches.put(b, saved);
        }
        return matches;
    }

    int restore(Collection<Library.Book> current, Prefs prefs) throws JSONException {
        Map<Library.Book, Library.Book> matches = match(current, locations, unique);
        prefs.restore(settings);
        Set<Library.Book> used = new HashSet<>();
        int restored = 0;
        for (Map.Entry<Library.Book, Library.Book> entry : matches.entrySet()) {
            Library.Book b = entry.getKey(), saved = entry.getValue();
            b.opened = saved.opened;
            b.progress = saved.progress;
            b.pos = saved.pos;
            b.marks = saved.marks;
            b.style = saved.style;
            b.mode = saved.mode;
            b.dir = saved.dir;
            b.fit = saved.fit;
            b.invert = saved.invert;
            if (used.add(saved)) restored++;
        }
        return restored;
    }
}
