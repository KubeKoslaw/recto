package org.recto.reader.ui;

/** Semantic colours shared by every screen. No preference keys depend on this palette. */
public final class Palette {
    public final int background, surface, surfaceAlt, text, muted, accent, onAccent, outline, accentSoft, secondary;
    public final boolean night;

    public Palette(boolean night) {
        this.night = night;
        if (night) {
            background = 0xff121311;
            surface = 0xff1d1f1b;
            surfaceAlt = 0xff272923;
            text = 0xffe8e5dc;
            muted = 0xffaaa89f;
            accent = 0xffc3a875;
            onAccent = 0xff1b1a16;
            outline = 0xff48483f;
            accentSoft = 0xff332f25;
            secondary = 0xff8ab9a4;
        } else {
            background = 0xfff7f4ee;
            surface = 0xfffffdf8;
            surfaceAlt = 0xffefeae1;
            text = 0xff1d2522;
            muted = 0xff626760;
            accent = 0xff176b57;
            onAccent = 0xfffffdf8;
            outline = 0xffd5d0c6;
            accentSoft = 0xffdde9e2;
            secondary = 0xff9a5545;
        }
    }

    public static int alpha(int color, int alpha) {
        return (color & 0x00ffffff) | (alpha << 24);
    }
}
