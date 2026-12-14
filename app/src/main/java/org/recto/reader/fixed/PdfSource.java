package org.recto.reader.fixed;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.pdf.LoadParams;
import android.graphics.pdf.PdfRenderer;
import android.graphics.pdf.content.PdfPageGotoLinkContent;
import android.graphics.pdf.content.PdfPageLinkContent;
import android.graphics.pdf.content.PdfPageTextContent;
import android.graphics.pdf.models.PageMatchBounds;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** PDF pages through the platform renderer (PDFium) - no bundled native code. */
public final class PdfSource implements PageSource {
    private final PdfRenderer pdf;
    private final int count;
    private PdfRenderer.Page page;
    private final Matrix matrix = new Matrix();
    private volatile boolean crop;
    private float[][] crops;

    public PdfSource(ParcelFileDescriptor fd, String password) throws IOException {
        if (password != null && Build.VERSION.SDK_INT >= 35) pdf = V35.open(fd, password);
        else pdf = new PdfRenderer(fd);
        count = pdf.getPageCount();
    }

    /** Password-protected documents can only be opened on Android 15+. */
    public static boolean canOpenEncrypted() { return Build.VERSION.SDK_INT >= 35; }

    private PdfRenderer.Page open(int i) {
        if (page != null) {
            if (page.getIndex() == i) return page;
            page.close();
            page = null;
        }
        page = pdf.openPage(i);
        return page;
    }

    @Override public int count() { return count; }

    @Override public void setCrop(boolean crop) { this.crop = crop; }

    /** Finds tight content bounds {left, top, width, height} in PDF points from a white-backed thumbnail. */
    static float[] findContentBounds(int[] pixels, int w, int h, float pageW, float pageH) {
        if (w <= 0 || h <= 0 || pixels.length < w * h) return new float[]{0, 0, pageW, pageH};
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int px = pixels[row + x];
                if (((px >> 16) & 0xff) < 240 || ((px >> 8) & 0xff) < 240 || (px & 0xff) < 240) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX) return new float[]{0, 0, pageW, pageH};
        float padX = pageW * 0.02f, padY = pageH * 0.02f;
        float left = Math.max(0f, minX / (float) w * pageW - padX);
        float top = Math.max(0f, minY / (float) h * pageH - padY);
        float right = Math.min(pageW, (maxX + 1) / (float) w * pageW + padX);
        float bottom = Math.min(pageH, (maxY + 1) / (float) h * pageH + padY);
        float cw = right - left, ch = bottom - top;
        if (cw < pageW * 0.15f && ch < pageH * 0.15f) return new float[]{0, 0, pageW, pageH};
        return new float[]{left, top, Math.max(1f, cw), Math.max(1f, ch)};
    }

    private float[] cropBox(int i) {
        if (crops == null) crops = new float[count][];
        if (crops[i] != null) return crops[i];
        PdfRenderer.Page p = open(i);
        float pw = Math.max(1, p.getWidth()), ph = Math.max(1, p.getHeight());
        float s = Math.min(1f, 160f / Math.max(pw, ph));
        int tw = Math.max(1, Math.round(pw * s)), th = Math.max(1, Math.round(ph * s));
        Bitmap tmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        int[] px = new int[tw * th];
        try {
            tmp.eraseColor(Color.WHITE);
            matrix.setScale(tw / pw, th / ph);
            p.render(tmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            tmp.getPixels(px, 0, tw, 0, 0, tw, th);
        } finally {
            tmp.recycle();
        }
        crops[i] = findContentBounds(px, tw, th, pw, ph);
        return crops[i];
    }

    @Override public synchronized void size(int i, float[] out) {
        if (crop) {
            float[] b = cropBox(i);
            out[0] = b[2];
            out[1] = b[3];
            return;
        }
        PdfRenderer.Page p = open(i);
        out[0] = Math.max(1, p.getWidth());
        out[1] = Math.max(1, p.getHeight());
    }

    @Override public synchronized Bitmap render(int i, float scale, Rect r, boolean lowMemory) {
        boolean c = crop;
        float[] box = c ? cropBox(i) : null;
        PdfRenderer.Page p = open(i);
        Bitmap b = Bitmap.createBitmap(Math.max(1, r.width()), Math.max(1, r.height()), Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.WHITE);
        matrix.setScale(scale, scale);
        if (box != null) matrix.postTranslate(-box[0] * scale - r.left, -box[1] * scale - r.top);
        else matrix.postTranslate(-r.left, -r.top);
        p.render(b, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        return b;
    }

    @Override public boolean isImages() { return false; }

    public static boolean canSearch() { return Build.VERSION.SDK_INT >= 35; }

    /** Match rectangles (in PDF points) of {@code query} on a page. Android 15+. */
    public synchronized List<RectF> search(int i, String query) {
        boolean c = crop;
        float[] box = c ? cropBox(i) : null;
        List<RectF> out = V35.search(open(i), query);
        if (box != null) for (RectF r : out) r.offset(-box[0], -box[1]);
        return out;
    }

    /** Plain text of a page (for search snippets). Android 15+. */
    public synchronized String text(int i) { return V35.text(open(i)); }

    /** Links of a page as {RectF in PDF points, Integer target page | String URI}. Android 15+. */
    public synchronized List<Object[]> links(int i) {
        boolean c = crop;
        float[] box = c ? cropBox(i) : null;
        List<Object[]> out = V35.links(open(i));
        if (box != null) for (Object[] l : out) ((RectF) l[0]).offset(-box[0], -box[1]);
        return out;
    }

    /** Android 15 PdfRenderer features, isolated so older devices never load these classes. */
    @TargetApi(35)
    private static final class V35 {
        static PdfRenderer open(ParcelFileDescriptor fd, String password) throws IOException {
            return new PdfRenderer(fd, new LoadParams.Builder().setPassword(password).build());
        }

        static List<RectF> search(PdfRenderer.Page p, String query) {
            List<RectF> out = new ArrayList<>();
            for (PageMatchBounds m : p.searchText(query)) out.addAll(m.getBounds());
            return out;
        }

        static String text(PdfRenderer.Page p) {
            StringBuilder sb = new StringBuilder();
            for (PdfPageTextContent t : p.getTextContents()) sb.append(t.getText()).append(' ');
            return sb.toString();
        }

        static List<Object[]> links(PdfRenderer.Page p) {
            List<Object[]> out = new ArrayList<>();
            for (PdfPageGotoLinkContent l : p.getGotoLinks())
                for (RectF r : l.getBounds()) out.add(new Object[]{r, l.getDestination().getPageNumber()});
            for (PdfPageLinkContent l : p.getLinkContents())
                for (RectF r : l.getBounds()) out.add(new Object[]{r, l.getUri().toString()});
            return out;
        }
    }

    @Override public synchronized void close() {
        if (page != null) page.close();
        page = null;
        pdf.close();
    }
}
