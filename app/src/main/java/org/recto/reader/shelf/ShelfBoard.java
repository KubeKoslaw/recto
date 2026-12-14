package org.recto.reader.shelf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.Button;

import org.recto.reader.ui.Palette;
import org.recto.reader.ui.Typefaces;

import java.util.ArrayList;
import java.util.List;

/** A responsive cover gallery with horizontal titles and a compact list mode. */
public final class ShelfBoard extends View {
    public static final class Slot {
        public final String id, title, author;
        public final float progress;
        public final boolean folder;
        Bitmap cover;
        String firstLine, secondLine, byline, percent;
        float percentWidth;
        int measuredAt;
        boolean coverRequested, selected;
        final Rect box = new Rect(), coverBox = new Rect();

        public Slot(String id, String title, String author, float progress) {
            this(id, title, author, progress, false);
        }

        public Slot(String id, String title, String author, float progress, boolean folder) {
            this.id = id;
            this.title = title;
            this.author = author;
            this.progress = progress;
            this.folder = folder;
        }
    }

    public interface Pick {
        void open(int index);
        void menu(int index);
        void cover(int index, String id);
        void select(int index);
        void restoreTop(int y);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coverPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint authorPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final List<Slot> slots = new ArrayList<>();
    private final RectF body = new RectF(), coverFrame = new RectF();
    private final Rect visible = new Rect();
    private final ViewTreeObserver.OnScrollChangedListener scroll = this::updateVisible;
    private int columns, stride, first, end, layoutVersion, sizeStep;
    private int topBook;
    private Palette palette = new Palette(false);
    private Pick pick;
    private boolean motion, compact, selectionMode;
    private int gapX, gapY, padX, padY, contentH;
    private float titleLine, authorLine;
    private int pressed = -1;
    private float downX, downY;
    private int downIndex = -1;
    private boolean longFired;
    private final Runnable longPress = () -> {
        if (downIndex < 0) return;
        longFired = true;
        if (pick == null) return;
        if (selectionMode) pick.select(downIndex); else pick.menu(downIndex);
    };

    public ShelfBoard(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        gapX = Math.round(14 * d);
        gapY = Math.round(16 * d);
        padX = Math.round(16 * d);
        padY = Math.round(6 * d);
        titlePaint.setTypeface(Typefaces.medium(c));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        authorPaint.setTypeface(Typefaces.body(c));
        authorPaint.setTextAlign(Paint.Align.CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void setPick(Pick pick) { this.pick = pick; }

    public void setNight(boolean night) {
        palette = new Palette(night);
        titlePaint.setColor(palette.text);
        authorPaint.setColor(palette.muted);
        invalidate();
    }

    /** A pressed cover lifts a little. Off when motion is disabled. */
    public void setMotion(boolean motion) { this.motion = motion; }

    public void setSizeStep(int step) {
        if (sizeStep == step) return;
        sizeStep = step;
        requestLayout();
    }

    public void setCompact(boolean compact) {
        if (this.compact == compact) return;
        this.compact = compact;
        requestLayout();
    }

    public void setSelection(java.util.Set<String> ids, boolean active) {
        selectionMode = active;
        for (Slot s : slots) s.selected = active && ids.contains(s.id);
        invalidate();
    }

    public void setSlots(List<Slot> next) {
        removeCallbacks(longPress);
        downIndex = -1;
        first = end = 0;
        topBook = 0;
        slots.clear();
        if (next != null) slots.addAll(next);
        pressed = -1;
        requestLayout();
        invalidate();
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    }

    public void setCover(String id, Bitmap cover) {
        if (id == null || cover == null) return;
        for (int i = first; i < end; i++) {
            Slot s = slots.get(i);
            if (id.equals(s.id)) {
                s.cover = cover;
                invalidate();
                return;
            }
        }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        place(w);
        setMeasuredDimension(w, Math.max(1, contentH));
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (oldW == 0 || w == oldW || topBook <= 0 || topBook >= slots.size()) return;
        // Keep the top row anchored when folding changes the number of columns.
        if (pick != null) pick.restoreTop(slots.get(topBook).box.top);
    }

    private void place(int width) {
        layoutVersion++;
        if (slots.isEmpty()) {
            contentH = 1;
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        float fontScale = getResources().getConfiguration().fontScale;
        titlePaint.setTextSize((compact ? 15 : 14) * sd);
        authorPaint.setTextSize(12 * sd);
        Paint.FontMetrics titleMetrics = titlePaint.getFontMetrics();
        Paint.FontMetrics authorMetrics = authorPaint.getFontMetrics();
        titleLine = titleMetrics.descent - titleMetrics.ascent;
        authorLine = authorMetrics.descent - authorMetrics.ascent;
        if (compact) {
            placeCompact(width);
            return;
        }
        int labelH = Math.round(24 * d + 2 * titleLine + authorLine);
        int available = Math.max(1, width - 2 * padX);
        int minColumn = Math.round((104 + 24 * sizeStep) * d * Math.max(1f, fontScale * .9f));
        columns = Math.max(1, Math.min(6 - sizeStep, (available + gapX) / Math.max(1, minColumn)));
        columns = Math.min(columns, slots.size());
        int cellW = (available - gapX * (columns - 1)) / columns;
        int coverW = Math.min(cellW, Math.round((124 + 24 * sizeStep) * d));
        int coverH = Math.round(coverW * 1.5f);
        int cellH = coverH + labelH;
        stride = cellH + gapY;
        int rows = (slots.size() + columns - 1) / columns;
        for (int i = 0; i < slots.size(); i++) {
            int row = i / columns, col = i % columns;
            int x = padX + col * (cellW + gapX);
            int y = padY + row * (cellH + gapY);
            int coverX = x + (cellW - coverW) / 2;
            Slot s = slots.get(i);
            s.coverBox.set(coverX, y, coverX + coverW, y + coverH);
            s.box.set(x, y, x + cellW, y + cellH);
        }
        contentH = padY * 2 + rows * cellH + (rows - 1) * gapY;
    }

    private void placeCompact(int width) {
        float d = getResources().getDisplayMetrics().density;
        columns = Shelf.listColumns(width / d, getResources().getConfiguration().fontScale);
        int cellW = Math.max(1, (width - 2 * padX - (columns - 1) * gapX) / columns);
        int coverW = Math.round((40 + sizeStep * 10) * d), coverH = Math.round((56 + sizeStep * 14) * d);
        stride = Math.max(coverH + Math.round(16 * d), Math.round(2 * titleLine + authorLine + 18 * d));
        for (int i = 0; i < slots.size(); i++) {
            int y = padY + i / columns * stride;
            int x = padX + i % columns * (cellW + gapX);
            Slot s = slots.get(i);
            int coverY = y + (stride - coverH) / 2;
            s.coverBox.set(x, coverY, x + coverW, coverY + coverH);
            s.box.set(x, y, x + cellW, y + stride);
        }
        contentH = padY * 2 + (slots.size() + columns - 1) / columns * stride;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnScrollChangedListener(scroll);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnScrollChangedListener(scroll);
        removeCallbacks(longPress);
        super.onDetachedFromWindow();
    }

    private void updateVisible() {
        if (stride <= 0 || slots.isEmpty() || !getLocalVisibleRect(visible)) return;
        topBook = Math.max(0, (visible.top - padY) / stride) * columns;
        int from = Shelf.firstVisible(visible.top - padY, stride, columns);
        int to = Math.min(slots.size(), ((visible.bottom - padY) / stride + 2) * columns);
        if (from == first && to == end) return;
        // Off-screen bitmaps belong to the bounded cover cache, not the shelf.
        for (int i = first; i < end; i++) {
            if (i >= from && i < to) continue;
            Slot s = slots.get(i);
            s.cover = null;
            s.coverRequested = false;
        }
        first = from;
        end = to;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        updateVisible();
        for (int i = first; i < end; i++) {
            Slot s = slots.get(i);
            if (pick != null && !s.coverRequested) {
                s.coverRequested = true;
                pick.cover(i, s.id);
            }
            drawSlot(c, i);
        }
    }

    private void drawSlot(Canvas c, int i) {
        if (compact) {
            drawCompactSlot(c, i);
            return;
        }
        Slot s = slots.get(i);
        float d = getResources().getDisplayMetrics().density;
        body.set(s.coverBox);
        if (motion && i == pressed) body.offset(0, -5 * d);
        if (s.folder) drawStack(c, body, 3 * d, 4 * d);
        drawCover(c, body, s.cover);
        float textTop = s.coverBox.bottom + 9 * d;
        measureLabel(s, d);
        drawLabel(c, s, s.box.centerX(), textTop, 2, 3 * d);
        float progressY = s.box.bottom - 4 * d;
        float left = s.coverBox.left, right = s.coverBox.right;
        drawProgress(c, s, left, right, progressY);
        drawSelection(c, s);
    }

    private void drawCompactSlot(Canvas c, int i) {
        Slot s = slots.get(i);
        float d = getResources().getDisplayMetrics().density;
        body.set(s.coverBox);
        if (s.folder) drawStack(c, body, 2 * d, 2 * d);
        drawCover(c, body, s.cover);
        float left = s.coverBox.right + 12 * d;
        measureLabel(s, d);
        if (s.percent != null)
            c.drawText(s.percent, s.box.right - s.percentWidth / 2, s.box.centerY() - authorPaint.ascent() / 2, authorPaint);
        titlePaint.setTextAlign(Paint.Align.LEFT);
        authorPaint.setTextAlign(Paint.Align.LEFT);
        int lines = s.secondLine == null ? 1 : 2;
        float textTop = s.box.centerY() - (lines * titleLine + authorLine) / 2f - 4 * d;
        drawLabel(c, s, left, textTop, lines, 2 * d);
        drawProgress(c, s, left, s.box.right, s.box.bottom - 6 * d);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        authorPaint.setTextAlign(Paint.Align.CENTER);
        drawSelection(c, s);
    }

    private void drawStack(Canvas c, RectF bounds, float dx, float r) {
        for (int k = 2; k >= 1; k--) {
            coverFrame.set(bounds);
            coverFrame.offset(k * dx, -k * dx);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.surfaceAlt);
            c.drawRoundRect(coverFrame, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, dx * 0.4f));
            paint.setColor(palette.outline);
            c.drawRoundRect(coverFrame, r, r, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawCover(Canvas c, RectF bounds, Bitmap cover) {
        if (cover == null || cover.isRecycled()) return;
        float scale = Math.min(bounds.width() / cover.getWidth(), bounds.height() / cover.getHeight());
        float w = cover.getWidth() * scale / 2, h = cover.getHeight() * scale / 2;
        coverFrame.set(bounds.centerX() - w, bounds.centerY() - h, bounds.centerX() + w, bounds.centerY() + h);
        c.drawBitmap(cover, null, coverFrame, coverPaint);
    }

    private void drawProgress(Canvas c, Slot s, float left, float right, float y) {
        if (s.progress <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(palette.outline);
        c.drawRect(left, y - 3 * d, right, y, paint);
        paint.setColor(palette.accent);
        c.drawRect(left, y - 3 * d, left + (right - left) * Math.min(1f, s.progress), y, paint);
    }

    private void drawSelection(Canvas c, Slot s) {
        if (!selectionMode) return;
        float d = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth((s.selected ? 3 : 1) * d);
        paint.setColor(s.selected ? palette.accent : palette.outline);
        c.drawRoundRect(s.coverBox.left, s.coverBox.top, s.coverBox.right, s.coverBox.bottom, 4 * d, 4 * d, paint);
        if (s.selected) {
            float x = s.coverBox.right - 12 * d, y = s.coverBox.top + 12 * d;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette.accent);
            c.drawCircle(x, y, 9 * d, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * d);
            paint.setColor(palette.onAccent);
            c.drawLine(x - 4 * d, y, x - d, y + 3 * d, paint);
            c.drawLine(x - d, y + 3 * d, x + 5 * d, y - 4 * d, paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawLabel(Canvas c, Slot s, float x, float top, int lines, float gap) {
        float baseline = top - titlePaint.ascent();
        if (s.firstLine != null) c.drawText(s.firstLine, x, baseline, titlePaint);
        if (s.secondLine != null) c.drawText(s.secondLine, x, baseline + titleLine, titlePaint);
        if (s.byline != null) c.drawText(s.byline, x, top + lines * titleLine + gap - authorPaint.ascent(), authorPaint);
    }

    private void measureLabel(Slot s, float d) {
        if (s.measuredAt == layoutVersion) return;
        s.measuredAt = layoutVersion;
        s.firstLine = s.secondLine = null;
        float width = compact ? s.box.right - s.coverBox.right - 12 * d : s.box.width() - 8 * d;
        if (compact && s.progress > 0) {
            s.percent = Math.round(s.progress * 100) + "%";
            s.percentWidth = authorPaint.measureText(s.percent);
            width -= s.percentWidth + 10 * d;
        }
        width = Math.max(1, width);
        s.byline = s.author == null ? null : fit(s.author, authorPaint, width);
        String value = s.title == null || s.title.isEmpty() ? "?" : s.title;
        Paint p = titlePaint;
        int at = 0, length = value.length(), maxLines = 2;
        for (int line = 0; line < maxLines && at < length; line++) {
            while (at < length && Character.isWhitespace(value.charAt(at))) at++;
            int n = p.breakText(value, at, length, true, width, null);
            if (n <= 0) return;
            boolean more = at + n < length;
            if (more && line < maxLines - 1) {
                int end = at + n;
                for (int k = end - 1; k > at; k--) {
                    char ch = value.charAt(k);
                    if (Character.isWhitespace(ch) || ch == '-' || ch == '–' || ch == '—') {
                        n = k - at + 1;
                        break;
                    }
                }
            }
            String row = value.substring(at, Math.min(length, at + n)).trim();
            if (line == maxLines - 1 && more) row = fit(value.substring(at).trim(), p, width);
            if (line == 0) s.firstLine = row;
            else s.secondLine = row;
            at += n;
            if (line == maxLines - 1 && more) return;
        }
    }

    private static String fit(String value, Paint p, float max) {
        if (p.measureText(value) <= max) return value;
        int n = p.breakText(value, true, Math.max(0, max - p.measureText("…")), null);
        return n <= 0 ? "…" : value.substring(0, n).trim() + "…";
    }

    private int hit(float x, float y) {
        for (int i = first; i < end; i++) if (slots.get(i).box.contains((int) x, (int) y)) return i;
        return -1;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downIndex = hit(e.getX(), e.getY());
                downX = e.getX();
                downY = e.getY();
                longFired = false;
                if (downIndex < 0) return false;
                pressed = downIndex;
                invalidate();
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (downIndex >= 0 && Math.hypot(e.getX() - downX, e.getY() - downY) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    removeCallbacks(longPress);
                    downIndex = -1;
                    pressed = -1;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                int up = downIndex;
                downIndex = -1;
                pressed = -1;
                invalidate();
                if (!longFired && up >= 0 && hit(e.getX(), e.getY()) == up && pick != null) {
                    if (selectionMode) pick.select(up); else pick.open(up);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                downIndex = -1;
                pressed = -1;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() { return nodes; }

    private final AccessibilityNodeProvider nodes = new AccessibilityNodeProvider() {
        @Override @SuppressWarnings("deprecation")
        public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
            if (id == HOST_VIEW_ID) {
                AccessibilityNodeInfo host = AccessibilityNodeInfo.obtain(ShelfBoard.this);
                onInitializeAccessibilityNodeInfo(host);
                for (int i = 0; i < slots.size(); i++) host.addChild(ShelfBoard.this, i);
                return host;
            }
            if (id < 0 || id >= slots.size()) return null;
            Slot s = slots.get(id);
            AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain(ShelfBoard.this, id);
            n.setClassName(Button.class.getName());
            n.setPackageName(getContext().getPackageName());
            n.setSource(ShelfBoard.this, id);
            n.setParent(ShelfBoard.this);
            String label = s.title == null || s.title.isEmpty() ? "?" : s.title;
            if (s.author != null && !s.author.isEmpty()) label = label + ", " + s.author;
            if (s.progress > 0) label = label + ", " + Math.round(s.progress * 100) + "%";
            n.setContentDescription(label);
            n.setSelected(s.selected);
            n.setClickable(true);
            n.setLongClickable(true);
            n.setFocusable(true);
            n.setVisibleToUser(true);
            n.addAction(AccessibilityNodeInfo.ACTION_CLICK);
            n.addAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
            Rect parent = new Rect(s.box);
            n.setBoundsInParent(parent);
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            Rect screen = new Rect(parent);
            screen.offset(loc[0], loc[1]);
            n.setBoundsInScreen(screen);
            return n;
        }

        @Override public boolean performAction(int id, int action, Bundle args) {
            if (id == HOST_VIEW_ID) return ShelfBoard.this.performAccessibilityAction(action, args);
            if (id < 0 || id >= slots.size() || pick == null) return false;
            if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                if (selectionMode) pick.select(id); else pick.open(id);
                return true;
            }
            if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK) {
                if (selectionMode) pick.select(id); else pick.menu(id);
                return true;
            }
            return false;
        }
    };
}
