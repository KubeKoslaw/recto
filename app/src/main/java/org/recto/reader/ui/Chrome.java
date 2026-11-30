package org.recto.reader.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.ImageButton;
import android.widget.TextView;

/** Small framework-only styling helpers used by both activities. */
public final class Chrome {
    private Chrome() {}

    public static int dp(Context c, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable card(Context c, Palette p) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(p.surface);
        g.setCornerRadius(dp(c, 20));
        g.setStroke(dp(c, 1), p.outline);
        return g;
    }

    public static void chip(Context c, TextView view, Palette p, boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(selected ? p.accent : p.surface);
        g.setCornerRadius(dp(c, 14));
        g.setStroke(dp(c, 1), selected ? p.accent : p.outline);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(Palette.alpha(selected ? p.onAccent : p.text, 36)), g, null));
        view.setTextColor(selected ? p.onAccent : p.text);
        view.setTypeface(Typefaces.medium(c));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(c, 48));
        view.setMinWidth(dp(c, 48));
        view.setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8));
        view.setSelected(selected);
    }

    public static void icon(Context c, ImageButton button, Palette p) {
        button.setImageTintList(ColorStateList.valueOf(p.text));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(Palette.alpha(p.text, 32)), null, rounded(c, p.surfaceAlt, 24)));
        button.setMinimumWidth(dp(c, 48));
        button.setMinimumHeight(dp(c, 48));
    }

    public static Drawable rounded(Context c, int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radius));
        return g;
    }

    public static void body(Context c, TextView view, Palette p) {
        view.setTypeface(Typefaces.body(c));
        view.setTextColor(p.text);
    }

    public static void muted(Context c, TextView view, Palette p) {
        view.setTypeface(Typefaces.body(c));
        view.setTextColor(p.muted);
    }
}
