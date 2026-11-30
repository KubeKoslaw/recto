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
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.Button;

import org.recto.reader.ui.Palette;
import org.recto.reader.ui.Typefaces;

import java.util.ArrayList;
import java.util.List;

/** A responsive cover gallery with horizontal titles and an optional Paper shelf plank. */
public final class ShelfBoard extends View {
    public static final class Slot {
        public final String id, title, author;
        public final boolean face;
        public final float progress;
        public final int color;
        public Bitmap cover;
        boolean coverRequested, selected;
        final Rect box = new Rect(), coverBox = new Rect();

        public Slot(String id, String title, String author, boolean face, float progress, int color) {
            this.id = id;
            this.title = title;
            this.author = author;
            this.face = face;
            this.progress = progress;
            this.color = color;
        }

        public Slot(String id, String title, boolean face, float progress, int color) {
            this(id, title, null, face, progress, color);
        }
    }

    public interface Pick {
        void open(int index, Rect screen);
        void menu(int index, Rect screen);
        void cover(int index, String id);
        void select(int index);
    }

    private final BookDraw books = new BookDraw();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint authorPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final List<Slot> slots = new ArrayList<>();
    private final RectF body = new RectF();
    private final List<Integer> rowEnd = new ArrayList<>();
    private Palette palette = new Palette(false);
    private Pick pick;
    private boolean night, motion, compact, selectionMode;
    private int gapX, gapY, padX, padY, plankH, contentH;
    private float titleLine, authorLine;
    private int pressed = -1;
    private float downX, downY;
    private int downIndex = -1;
    private boolean longFired;
    private final Runnable longPress = () -> {
        if (downIndex < 0) return;
        longFired = true;
        if (pick == null) return;
        if (selectionMode) pick.select(downIndex); else pick.menu(downIndex, screen(downIndex));
    };

    public ShelfBoard(Context c, AttributeSet a) {
        super(c, a);
        float d = getResources().getDisplayMetrics().density;
        books.setDensity(d);
        gapX = Math.round(14 * d);
        gapY = Math.round(22 * d);
        padX = Math.round(20 * d);
        padY = Math.round(12 * d);
        plankH = Math.round(6 * d);
        titlePaint.setTypeface(Typefaces.display(c));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        authorPaint.setTypeface(Typefaces.body(c));
        authorPaint.setTextAlign(Paint.Align.CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void setPick(Pick pick) { this.pick = pick; }

    public void setNight(boolean night) {
        this.night = night;
        palette = new Palette(night);
        titlePaint.setColor(palette.text);
        authorPaint.setColor(palette.muted);
        invalidate();
    }

    /** A pressed cover lifts a little. Off when motion is disabled. */
    public void setMotion(boolean motion) { this.motion = motion; }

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

    public int wallColor() { return palette.background; }

    public void setSlots(List<Slot> next) {
        slots.clear();
        if (next != null) slots.addAll(next);
        pressed = -1;
        requestLayout();
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
    }

    public void setCover(String id, Bitmap cover) {
        if (id == null || cover == null) return;
        for (Slot s : slots) {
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

    private void place(int width) {
        rowEnd.clear();
        if (slots.isEmpty()) {
            contentH = 1;
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        float fontScale = getResources().getConfiguration().fontScale;
        titlePaint.setTextSize(15 * sd);
        authorPaint.setTextSize(11.5f * sd);
        Paint.FontMetrics titleMetrics = titlePaint.getFontMetrics();
        Paint.FontMetrics authorMetrics = authorPaint.getFontMetrics();
        titleLine = titleMetrics.descent - titleMetrics.ascent;
        authorLine = authorMetrics.descent - authorMetrics.ascent;
        if (compact) {
            placeCompact(width);
            return;
        }
        int labelH = Math.round(29 * d + 2 * titleLine + authorLine);
        int available = Math.max(1, width - 2 * padX);
        int minColumn = Math.round(104 * d * Math.max(1f, fontScale * .9f));
        int columns = Math.max(1, Math.min(6, (available + gapX) / Math.max(1, minColumn)));
        columns = Math.min(columns, slots.size());
        int cellW = (available - gapX * (columns - 1)) / columns;
        int coverW = Math.min(cellW, Math.round(124 * d));
        int coverH = Math.round(coverW * 1.5f);
        int cellH = coverH + (night ? 0 : plankH) + labelH;
        int rows = (slots.size() + columns - 1) / columns;
        for (int i = 0; i < slots.size(); i++) {
            int row = i / columns, col = i % columns;
            int x = padX + col * (cellW + gapX);
            int y = padY + row * (cellH + gapY);
            int coverX = x + (cellW - coverW) / 2;
            Slot s = slots.get(i);
            s.coverBox.set(coverX, y, coverX + coverW, y + coverH);
            s.box.set(x, y, x + cellW, y + cellH);
            if (col == columns - 1 || i == slots.size() - 1) rowEnd.add(i + 1);
        }
        contentH = padY * 2 + rows * cellH + (rows - 1) * gapY;
    }

    private void placeCompact(int width) {
        float d = getResources().getDisplayMetrics().density;
        int rowGap = Math.round(5 * d);
        int cellW = Math.max(1, width - 2 * padX);
        int coverW = Math.round(48 * d), coverH = Math.round(72 * d);
        int cellH = Math.max(Math.round(88 * d), Math.round(2 * titleLine + authorLine + 35 * d));
        for (int i = 0; i < slots.size(); i++) {
            int y = padY + i * (cellH + rowGap);
            Slot s = slots.get(i);
            int coverY = y + (cellH - coverH) / 2;
            s.coverBox.set(padX, coverY, padX + coverW, coverY + coverH);
            s.box.set(padX, y, padX + cellW, y + cellH);
            rowEnd.add(i + 1);
        }
        contentH = padY * 2 + slots.size() * cellH + (slots.size() - 1) * rowGap;
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(palette.background);
        int start = 0;
        for (int end : rowEnd) {
            if (start >= slots.size()) break;
            if (!night && !compact) drawPlank(c, padX, slots.get(start).coverBox.bottom, getWidth() - padX);
            for (int i = start; i < end; i++) drawSlot(c, i);
            start = end;
        }
        requestVisibleCovers();
    }

    private void requestVisibleCovers() {
        if (pick == null || slots.isEmpty()) return;
        Rect visible = new Rect();
        if (!getGlobalVisibleRect(visible)) return;
        int[] location = new int[2];
        getLocationOnScreen(location);
        visible.offset(-location[0], -location[1]);
        visible.inset(0, -gapY); // prepare the next row just before it enters the screen
        for (int i = 0; i < slots.size(); i++) {
            Slot s = slots.get(i);
            if (s.coverRequested || s.cover != null || !Rect.intersects(visible, s.coverBox)) continue;
            s.coverRequested = true;
            pick.cover(i, s.id);
        }
    }

    private void drawPlank(Canvas c, int left, int top, int right) {
        float d = getResources().getDisplayMetrics().density;
        paint.setColor(palette.surfaceAlt);
        c.drawRoundRect(left, top - 2 * d, right, top + plankH, 3 * d, 3 * d, paint);
        paint.setColor(palette.outline);
        c.drawRect(left + 2 * d, top + plankH - d, right - 2 * d, top + plankH, paint);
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
        books.draw(c, body, true, s.title, s.color, s.cover, 0f);
        float textTop = s.coverBox.bottom + (night ? 10 * d : plankH + 8 * d);
        float width = s.box.width() - 8 * d;
        String title = s.title == null || s.title.isEmpty() ? "?" : s.title;
        drawWrapped(c, title, titlePaint, titleLine, s.box.centerX(), textTop, width, 2);
        String author = s.author == null ? "" : s.author;
        if (!author.isEmpty()) {
            Paint.FontMetrics fm = authorPaint.getFontMetrics();
            float baseline = textTop + 2 * titleLine + 3 * d - fm.ascent;
            c.drawText(fit(author, authorPaint, width), s.box.centerX(), baseline, authorPaint);
        }
        float progressY = s.box.bottom - 4 * d;
        float left = s.coverBox.left, right = s.coverBox.right;
        drawProgress(c, s, left, right, progressY);
        drawSelection(c, s);
    }

    private void drawCompactSlot(Canvas c, int i) {
        Slot s = slots.get(i);
        float d = getResources().getDisplayMetrics().density;
        body.set(s.coverBox);
        books.draw(c, body, true, s.title, s.color, s.cover, 0f);
        float left = s.coverBox.right + 16 * d;
        float width = Math.max(1, s.box.right - left - 4 * d);
        float textTop = s.box.top + 10 * d;
        titlePaint.setTextAlign(Paint.Align.LEFT);
        authorPaint.setTextAlign(Paint.Align.LEFT);
        String title = s.title == null || s.title.isEmpty() ? "?" : s.title;
        drawWrapped(c, title, titlePaint, titleLine, left, textTop, width, 2);
        String author = s.author == null ? "" : s.author;
        if (!author.isEmpty()) {
            Paint.FontMetrics fm = authorPaint.getFontMetrics();
            float baseline = textTop + 2 * titleLine + 3 * d - fm.ascent;
            c.drawText(fit(author, authorPaint, width), left, baseline, authorPaint);
        }
        drawProgress(c, s, left, s.box.right - 4 * d, s.box.bottom - 5 * d);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        authorPaint.setTextAlign(Paint.Align.CENTER);
        drawSelection(c, s);
    }

    private void drawProgress(Canvas c, Slot s, float left, float right, float y) {
        float d = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(palette.outline);
        c.drawRect(left, y - 3 * d, right, y, paint);
        float progress = Math.max(0f, Math.min(1f, s.progress));
        if (progress > 0) {
            paint.setColor(palette.accent);
            c.drawRect(left, y - 3 * d, left + (right - left) * progress, y, paint);
        }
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

    private static void drawWrapped(Canvas c, String value, Paint p, float lineHeight,
                                    float centerX, float top, float width, int maxLines) {
        int at = 0, length = value.length();
        Paint.FontMetrics fm = p.getFontMetrics();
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
            float baseline = top + line * lineHeight - fm.ascent;
            c.drawText(row, centerX, baseline, p);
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
        for (int i = slots.size() - 1; i >= 0; i--) if (slots.get(i).box.contains((int) x, (int) y)) return i;
        return -1;
    }

    private Rect screen(int index) {
        Rect b = new Rect(slots.get(index).coverBox);
        int[] loc = new int[2];
        getLocationOnScreen(loc);
        b.offset(loc[0], loc[1]);
        return b;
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
                    if (selectionMode) pick.select(up); else pick.open(up, screen(up));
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
                if (selectionMode) pick.select(id); else pick.open(id, screen(id));
                return true;
            }
            if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK) {
                if (selectionMode) pick.select(id); else pick.menu(id, screen(id));
                return true;
            }
            return false;
        }
    };
}
