package org.recto.reader.ui;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class PaletteTest {
    @Test public void textAndControlsMeetContrastTarget() {
        for (boolean night : new boolean[]{false, true}) {
            Palette p = new Palette(night);
            assertTrue(contrast(p.text, p.background) >= 4.5);
            assertTrue(contrast(p.text, p.surface) >= 4.5);
            assertTrue(contrast(p.muted, p.background) >= 4.5);
            assertTrue(contrast(p.muted, p.surface) >= 4.5);
            assertTrue(contrast(p.onAccent, p.accent) >= 4.5);
        }
    }

    private static double contrast(int a, int b) {
        double x = luminance(a), y = luminance(b);
        return (Math.max(x, y) + .05) / (Math.min(x, y) + .05);
    }

    private static double luminance(int color) {
        double r = channel((color >> 16) & 255), g = channel((color >> 8) & 255), b = channel(color & 255);
        return .2126 * r + .7152 * g + .0722 * b;
    }

    private static double channel(int value) {
        double c = value / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }
}
