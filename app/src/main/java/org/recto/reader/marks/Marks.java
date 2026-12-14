package org.recto.reader.marks;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Bookmarks for one book: a short label and the same position string the reader already stores. */
public final class Marks {
    /** Enough for a book, small enough to stay in the library file. */
    public static final int MAX = 200;
    public static final int MAX_LABEL = 240, MAX_NOTE = 500;

    public static final class Mark {
        public final String pos;
        public final String label;
        public final String note;
        public final long at;

        public Mark(String pos, String label, long at) {
            this(pos, label, "", at);
        }

        public Mark(String pos, String label, String note, long at) {
            this.pos = pos;
            this.label = label;
            this.note = note == null ? "" : note;
            this.at = at;
        }
    }

    private Marks() {}

    public static List<Mark> read(JSONArray a) {
        List<Mark> out = new ArrayList<>();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String pos = o.optString("pos", "");
            if (pos.isEmpty()) continue;
            out.add(new Mark(pos, o.optString("label", ""), o.optString("note", ""), o.optLong("at")));
        }
        return out;
    }

    public static JSONArray write(List<Mark> marks) {
        JSONArray a = new JSONArray();
        if (marks == null) return a;
        try {
            for (Mark m : marks) {
                JSONObject o = new JSONObject();
                o.put("pos", m.pos);
                o.put("label", m.label);
                if (m.note != null && !m.note.isEmpty()) o.put("note", m.note);
                o.put("at", m.at);
                a.put(o);
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return a;
    }

    /**
     * Newest first. The same position updates the label and moves to the front instead of
     * duplicating. A blank label uses {@code fallback}, then the position itself.
     */
    public static List<Mark> add(List<Mark> marks, String pos, String label, String fallback, long at) {
        return add(marks, pos, label, "", fallback, at);
    }

    public static List<Mark> add(List<Mark> marks, String pos, String label, String note, String fallback, long at) {
        List<Mark> out = new ArrayList<>();
        if (pos == null || pos.isEmpty()) {
            if (marks != null) out.addAll(marks);
            return out;
        }
        String lab = clean(label, MAX_LABEL, false);
        if (lab.isEmpty()) lab = clean(fallback, MAX_LABEL, false);
        if (lab.isEmpty()) lab = pos;
        String n = clean(note, MAX_NOTE, true);
        out.add(new Mark(pos, lab, n, at));
        if (marks != null) {
            for (Mark m : marks) {
                if (pos.equals(m.pos)) continue;
                out.add(m);
                if (out.size() == MAX) break;
            }
        }
        return out;
    }

    public static String toMarkdown(String title, String author, List<Mark> marks) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title == null || title.trim().isEmpty() ? "Notes" : title.trim()).append('\n');
        if (author != null && !author.trim().isEmpty()) sb.append('*').append(author.trim()).append("*\n");
        if (marks == null || marks.isEmpty()) return sb.toString();
        for (int i = marks.size() - 1; i >= 0; i--) {
            Mark m = marks.get(i);
            boolean highlight = m.pos != null && m.pos.split(":").length == 5;
            String lab = m.label == null || m.label.isEmpty() ? m.pos : m.label;
            if (highlight) {
                sb.append("\n> ").append(lab).append('\n');
                if (m.note != null && !m.note.isEmpty()) sb.append('\n').append(m.note).append('\n');
            } else {
                sb.append("\n- ").append(lab).append('\n');
                if (m.note != null && !m.note.isEmpty()) sb.append("  ").append(m.note).append('\n');
            }
        }
        return sb.toString();
    }

    static String clean(String s, int max, boolean keepLines) {
        if (s == null) return "";
        String t = keepLines ? s.replace("\r\n", "\n").replace('\r', '\n').trim()
                : s.trim().replace('\n', ' ').replace('\r', ' ');
        return t.length() > max ? t.substring(0, max) : t;
    }
}
