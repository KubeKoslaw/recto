package org.recto.reader.shelf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

/** A front cover, with a generated editorial design when the document has no artwork. */
public final class BookDraw {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF face = new RectF();
    private final RectF ornament = new RectF();
    private float density = 1f;

    public BookDraw() {
        text.setTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));
        text.setTextAlign(Paint.Align.LEFT);
    }

    public void setDensity(float density) { this.density = density <= 0 ? 1f : density; }

    public void draw(Canvas c, RectF r, boolean showFace, String title, int color, Bitmap cover, float progress) {
        String name = title == null || title.isEmpty() ? "?" : title;
        float d = density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x33000000);
        c.drawRoundRect(r.left + 2 * d, r.top + 3 * d, r.right + d, r.bottom + 2 * d, 2 * d, 2 * d, paint);
        if (showFace) drawCover(c, r, name, color, cover, d);
        else drawSpine(c, r, name, color, d);
        if (progress > 0.004f) drawRibbon(c, r, progress, d);
    }

    private void drawSpine(Canvas c, RectF r, String title, int color, float d) {
        paint.setColor(color);
        c.drawRoundRect(r, 2 * d, 2 * d, paint);
        paint.setColor(0x40000000);
        c.drawRect(r.right - 3 * d, r.top + d, r.right, r.bottom - d, paint);
        text.setTextAlign(Paint.Align.LEFT);
        text.setColor(ink(color));
        text.setTextSize(11 * d);
        String shown = fit(title, r.height() - 16 * d);
        c.save();
        c.clipRect(r);
        c.rotate(-90, r.centerX(), r.centerY());
        float tw = text.measureText(shown);
        c.drawText(shown, r.centerX() - tw / 2f, r.centerY() + text.getTextSize() * .32f, text);
        c.restore();
    }

    private void drawCover(Canvas c, RectF r, String title, int color, Bitmap cover, float d) {
        float edge = 4 * d;
        face.set(r.left, r.top, r.right - edge, r.bottom);
        paint.setColor(0xfff6f0e6);
        c.drawRoundRect(r, 3 * d, 3 * d, paint);
        paint.setColor(0xffe4d5c0);
        c.drawRect(r.right - edge, r.top + 2 * d, r.right - d, r.bottom - 2 * d, paint);
        paint.setColor(0xffcbb89a);
        c.drawRect(r.right - edge, r.top + 2 * d, r.right - edge + d, r.bottom - 2 * d, paint);
        c.save();
        c.clipRect(face);
        if (cover != null && !cover.isRecycled()) {
            int bw = cover.getWidth(), bh = cover.getHeight();
            float scale = Math.max(face.width() / bw, face.height() / bh);
            int sw = Math.max(1, Math.round(face.width() / scale));
            int sh = Math.max(1, Math.round(face.height() / scale));
            int sx = Math.max(0, (bw - sw) / 2);
            int sy = Math.max(0, (bh - sh) / 2);
            src.set(sx, sy, Math.min(bw, sx + sw), Math.min(bh, sy + sh));
            c.drawBitmap(cover, src, face, paint);
        } else drawGenerated(c, face, title, color, d);
        c.restore();
    }

    private void drawGenerated(Canvas c, RectF r, String title, int color, float d) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRect(r, paint);
        int ink = ink(color);
        int lineColor = (ink & 0x00ffffff) | 0x99000000;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, d * .7f));
        paint.setColor(lineColor);
        ornament.set(r.left + 7 * d, r.top + 7 * d, r.right - 7 * d, r.bottom - 7 * d);
        c.drawRoundRect(ornament, 2 * d, 2 * d, paint);
        ornament.set(r.left + r.width() * .19f, r.top + r.height() * .16f,
                r.right - r.width() * .19f, r.top + r.height() * .52f);
        c.drawOval(ornament, paint);
        c.drawLine(r.centerX(), ornament.top + 3 * d, r.centerX(), ornament.bottom - 3 * d, paint);
        c.drawLine(ornament.left + 3 * d, ornament.centerY(), ornament.right - 3 * d, ornament.centerY(), paint);
        paint.setStyle(Paint.Style.FILL);

        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(ink);
        text.setTextSize(14 * d);
        float max = r.width() - 18 * d;
        float y = r.top + r.height() * .62f;
        int at = 0;
        for (int line = 0; line < 4 && at < title.length(); line++) {
            int n = text.breakText(title, at, title.length(), true, max, null);
            if (n <= 0) break;
            boolean more = at + n < title.length();
            String row = line == 3 && more ? fit(title.substring(at), max) : title.substring(at, at + n).trim();
            c.drawText(row, r.centerX(), y, text);
            y += text.getTextSize() * 1.12f;
            at += n;
            if (line == 3 && more) break;
        }
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void drawRibbon(Canvas c, RectF r, float progress, float d) {
        float w = 6 * d;
        float x = r.centerX() - w / 2f;
        float top = r.top - 7 * d;
        float len = 12 * d + Math.max(0f, Math.min(1f, progress)) * r.height() * .45f;
        paint.setColor(0xff8c2f2f);
        c.drawRect(x, top, x + w, top + len, paint);
        paint.setColor(0xff5e1e1e);
        c.drawRect(x + w - d, top, x + w, top + len, paint);
    }

    private String fit(String title, float max) {
        if (text.measureText(title) <= max) return title;
        int n = text.breakText(title, true, Math.max(0, max - text.measureText("…")), null);
        if (n <= 0) return "";
        return title.substring(0, n).trim() + "…";
    }

    private static int ink(int color) {
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        return (r * 3 + g * 6 + b) / 10 > 170 ? 0xff1c1b1a : 0xfff7f4ee;
    }
}
