package org.recto.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/** Global settings. */
final class Prefs {
    // Reader themes for reflowable books.
    static final int THEME_AUTO = 0, THEME_LIGHT = 1, THEME_SEPIA = 2, THEME_DARK = 3, THEME_BLACK = 4;

    private final SharedPreferences p;
    private Library.Book book;
    private static final List<String> STYLE = Arrays.asList("fontSize", "font", "lineHeight", "margin",
            "align", "readerTheme", "hyphens", "scroll");
    private static final List<String> FLAGS = Arrays.asList("keepOn", "volKeys", "tapZones", "anim", "fullscreen",
            "lowMem", "comicRtl", "comicFitWidth", "docFitWidth", "autoInvert", "compactLibrary", "edgeLight",
            "nextVolume", "clock", "eta", "status", "comicStatus", "hyphens", "scroll", "groupFolders");

    Prefs(Context c) { p = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    void bind(Library.Book b) { book = b; }

    private boolean local(String key) { return book != null && book.style != null && STYLE.contains(key); }

    int i(String k, int def) {
        return local(k) ? book.style.optInt(k, p.getInt(k, def)) : p.getInt(k, def);
    }

    boolean b(String k, boolean def) {
        return local(k) ? book.style.optBoolean(k, p.getBoolean(k, def)) : p.getBoolean(k, def);
    }

    private void update(String key, Object value) {
        try {
            JSONObject style = new JSONObject(book.style.toString());
            book.style = style.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    JSONObject currentStyle() {
        try {
            return new JSONObject().put("fontSize", fontSize()).put("font", font()).put("lineHeight", lineHeight())
                    .put("margin", margin()).put("align", textAlign()).put("readerTheme", readerTheme())
                    .put("hyphens", hyphens()).put("scroll", scrollMode());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    JSONObject exportSettings() throws JSONException {
        JSONObject out = currentStyle();
        for (java.util.Map.Entry<String, ?> item : p.getAll().entrySet()) {
            String key = item.getKey();
            if (FLAGS.contains(key) || maxValue(key) >= 0 || key.equals("brightness")) out.put(key, item.getValue());
        }
        return out;
    }

    private static int maxValue(String key) {
        switch (key) {
            case "fontSize": return 300;
            case "margin": return 64;
            case "lineHeight": return 20;
            case "readerTheme": case "font": case "shelfFilter": return 4;
            case "appTheme": case "shelfSort": return 3;
            case "coverSize": case "orientation": case "align": case "spread": case "docFit": return 2;
            case "docMode": case "comicMode": return 1;
            default: return -1;
        }
    }

    static boolean validEntry(String key, Object value, boolean style) {
        if (style && !STYLE.contains(key)) return false;
        if (FLAGS.contains(key) && value instanceof Boolean) return true;
        if (value instanceof Number) {
            double n = ((Number) value).doubleValue();
            if (key.equals("brightness") && (n == -1 || n >= .05 && n <= 1)) return true;
            if (n == (int) n && n >= (key.equals("fontSize") ? 50 : 0) && n <= maxValue(key)) return true;
        }
        return false;
    }

    static void validate(JSONObject values, boolean style) throws JSONException {
        java.util.Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!validEntry(key, values.get(key), style)) throw new JSONException(key);
        }
    }

    void restore(JSONObject values) throws JSONException {
        validate(values, false);
        SharedPreferences.Editor editor = p.edit();
        for (String key : p.getAll().keySet())
            if (FLAGS.contains(key) || maxValue(key) >= 0 || key.equals("brightness")) editor.remove(key);
        java.util.Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (FLAGS.contains(key)) editor.putBoolean(key, values.getBoolean(key));
            else if (key.equals("brightness")) editor.putFloat(key, (float) values.getDouble(key));
            else editor.putInt(key, values.getInt(key));
        }
        editor.apply();
    }

    String s(String k, String def) { return p.getString(k, def); }

    float f(String k, float def) { return p.getFloat(k, def); }

    void put(String k, int v) { if (local(k)) update(k, v); else p.edit().putInt(k, v).apply(); }

    void put(String k, boolean v) { if (local(k)) update(k, v); else p.edit().putBoolean(k, v).apply(); }

    void put(String k, String v) { p.edit().putString(k, v).apply(); }

    void put(String k, float v) { p.edit().putFloat(k, v).apply(); }

    // App-wide
    boolean keepScreenOn() { return b("keepOn", true); }

    boolean volumeKeys() { return b("volKeys", true); }

    boolean tapZones() { return b("tapZones", true); }

    boolean animations() { return b("anim", true); }

    boolean fullscreen() { return b("fullscreen", true); }

    boolean lowMemory() { return b("lowMem", false); }

    /** 0 follow system, 1 light, 2 dark, 3 black. */
    int appTheme() { return i("appTheme", 0); }

    int orientation() { return i("orientation", 0); }

    /** Two pages side by side: {@link org.recto.reader.screen.Spread#AUTO} (large screens), OFF or ON. */
    int spread() { return i("spread", org.recto.reader.screen.Spread.AUTO); }

    /** {@link org.recto.reader.shelf.Shelf} sort mode. */
    int shelfSort() { return i("shelfSort", org.recto.reader.shelf.Shelf.SORT_RECENT); }

    /** {@link org.recto.reader.shelf.Shelf} reading-state filter. */
    int shelfFilter() { return i("shelfFilter", org.recto.reader.shelf.Shelf.FILTER_ALL); }

    /** Window brightness, or {@link org.recto.reader.screen.Light#SYSTEM}. */
    float brightness() { return f("brightness", org.recto.reader.screen.Light.SYSTEM); }

    /** MIME type of the copied user font, when one has been chosen. */
    String userFontMime() { return s("userFontMime", "font/ttf"); }

    // Reflowable text
    int fontSize() { return i("fontSize", 100); }

    int font() { return i("font", 0); }

    int lineHeight() { return i("lineHeight", 0); }

    int margin() { return i("margin", 18); }

    int textAlign() { return i("align", 0); }

    boolean hyphens() { return b("hyphens", false); }

    boolean scrollMode() { return b("scroll", false); }

    int readerTheme() { return i("readerTheme", THEME_AUTO); }
}
