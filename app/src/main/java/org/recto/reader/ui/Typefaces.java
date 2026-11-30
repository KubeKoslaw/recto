package org.recto.reader.ui;

import android.content.Context;
import android.graphics.Typeface;

/** Cached UI typefaces. Book typography is deliberately handled by FlowView instead. */
public final class Typefaces {
    private static Typeface display, displayItalic, body, medium;

    private Typefaces() {}

    public static synchronized Typeface display(Context c) {
        if (display == null) display = load(c, "instrument-serif.ttf", Typeface.SERIF);
        return display;
    }

    public static synchronized Typeface displayItalic(Context c) {
        if (displayItalic == null) displayItalic = load(c, "instrument-serif-italic.ttf", Typeface.SERIF);
        return displayItalic;
    }

    public static synchronized Typeface body(Context c) {
        if (body == null) body = load(c, "dm-sans-regular.ttf", Typeface.DEFAULT);
        return body;
    }

    public static synchronized Typeface medium(Context c) {
        if (medium == null) medium = load(c, "dm-sans-semibold.ttf", Typeface.DEFAULT_BOLD);
        return medium;
    }

    private static Typeface load(Context c, String name, Typeface fallback) {
        try {
            return Typeface.createFromAsset(c.getApplicationContext().getAssets(), "fonts/" + name);
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
