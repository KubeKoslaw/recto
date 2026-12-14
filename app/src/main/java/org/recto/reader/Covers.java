package org.recto.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.LruCache;

import org.recto.reader.fixed.PageSource;
import org.recto.reader.flow.FlowBook;
import org.recto.reader.io.Seekable;
import org.recto.reader.util.Text;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Small cover thumbnails stored as JPEG files. Decoding and generation happen on background
 * threads; the UI thread only ever touches the in-memory cache.
 */
final class Covers {
    private Covers() {}

    static final int HEIGHT = 240;
    private static final LruCache<String, Bitmap> memory = new LruCache<String, Bitmap>(8 << 20) {
        @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
    };
    /** Decodes stored thumbnails (fast). */
    private static final ExecutorService decoder = Executors.newSingleThreadExecutor();
    /** Opens documents to make missing thumbnails (slow). */
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Set<String> pending = new HashSet<>();
    private static final Map<String, List<Loaded>> listeners = new HashMap<>();
    /** Thumbnails that could not be made now for a passing reason; retried on the next app start. */
    private static final Set<String> skipped = Collections.synchronizedSet(new HashSet<>());

    interface Loaded {
        /** Called on a background thread; {@code b} is null if there is no thumbnail. */
        void loaded(String id, Bitmap b);
    }

    static File file(Context c, String id) { return new File(new File(c.getFilesDir(), "covers"), id + ".jpg"); }

    private static File none(Context c, String id) { return new File(new File(c.getFilesDir(), "covers"), id + ".no-page"); }

    /** Thumbnail from the memory cache, or null. Never touches the disk (safe on the UI thread). */
    static Bitmap cached(String id) { return memory.get(id); }

    /**
     * Loads a thumbnail in the background: from its file, or by generating it (if {@code source}
     * has a URI and no thumbnail is known yet). The callback runs once the result is known.
     */
    static void load(Context ctx, Library.Book source, Loaded done) {
        final Context c = ctx.getApplicationContext();
        Library.Book book = new Library.Book();
        book.id = source.coverKey();
        book.uri = source.uri;
        book.format = source.format;
        book.size = source.size;
        String id = book.id;
        decoder.execute(() -> {
            Bitmap b = fromFile(c, id);
            if (b != null || book.uri == null || none(c, id).isFile() || skipped.contains(id)) {
                done.loaded(id, b);
                return;
            }
            new File(file(c, id).getParentFile(), id + ".none").delete();
            request(c, book, done);
        });
    }

    private static Bitmap fromFile(Context c, String id) {
        Bitmap b = memory.get(id);
        if (b != null) return b;
        File f = file(c, id);
        if (!f.isFile()) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b != null) memory.put(id, b);
        else f.delete(); // unreadable: make it again
        return b;
    }

    private static boolean known(Context c, String id) { return file(c, id).isFile() || none(c, id).isFile(); }

    private static void markNone(Context c, String id) {
        try {
            File n = none(c, id);
            File dir = n.getParentFile();
            if (dir != null) dir.mkdirs();
            n.createNewFile();
        } catch (Exception ignored) {}
    }

    /** Writes atomically (temp file + rename), so a crash never leaves a broken thumbnail. */
    static void save(Context c, String id, Bitmap src) {
        if (src == null) return;
        File f = file(c, id);
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        float s = HEIGHT / (float) src.getHeight();
        Bitmap b = s < 1 ? Bitmap.createScaledBitmap(src, Math.max(1, Math.round(src.getWidth() * s)), HEIGHT, true) : src;
        File tmp = new File(f.getPath() + ".tmp");
        boolean ok = false;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            ok = b.compress(Bitmap.CompressFormat.JPEG, 85, out);
        } catch (Exception ignored) {}
        if (!ok || !tmp.renameTo(f)) tmp.delete();
        memory.remove(id);
        if (b != src) b.recycle();
    }

    static Bitmap decode(byte[] data) {
        if (data == null || data.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (o.outHeight / (o.inSampleSize * 2) >= HEIGHT) o.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    /** Imports a user-selected image without keeping a URI permission or reading unbounded data. */
    static boolean importImage(Context c, String id, InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[16 << 10];
        int total = 0, n;
        while ((n = in.read(chunk)) != -1) {
            total += n;
            if (total > 24 << 20) return false;
            out.write(chunk, 0, n);
        }
        Bitmap b = decode(out.toByteArray());
        if (b == null) return false;
        save(c, id, b);
        b.recycle();
        none(c, id).delete();
        return file(c, id).isFile();
    }

    /**
     * Thumbnail of an opened document (call off the UI thread). "No cover" is only recorded when
     * the document really has none, not when reading it failed (e.g. it was closed meanwhile).
     */
    static void fromDoc(Context c, Opener.Doc d) {
        if (file(c, d.id).isFile()) return;
        Bitmap b;
        try {
            if (d.book != null) b = frontPage(d.book);
            else if (d.pages != null && d.pages.count() > 0) b = renderFirst(d.pages);
            else b = null;
        } catch (Throwable e) {
            return;
        }
        if (b != null) {
            save(c, d.id, b);
            b.recycle();
        } else {
            markNone(c, d.id);
        }
    }

    private static Bitmap frontPage(FlowBook book) throws IOException {
        Bitmap cover = decode(book.cover());
        if (cover != null || book.chapters.isEmpty()) return cover;
        String html = book.chapterHtml(0);
        String head = html.length() > 32768 ? html.substring(0, 32768) : html;
        Bitmap first = decode(book.leadingImage(head));
        if (first != null) return first;
        int bodyAt = html.toLowerCase(Locale.ROOT).indexOf("<body");
        if (bodyAt > 0) html = html.substring(bodyAt);
        if (html.length() > 32768) html = html.substring(0, 32768);
        return renderTextPage(htmlToCoverText(html));
    }

    private static String htmlToCoverText(String html) {
        return FlowBook.htmlToText(html.replaceAll("(?i)</(?:p|h[1-6]|div)>|<br\\s*/?>", "\n")).trim();
    }

    @SuppressWarnings("deprecation") // StaticLayout.Builder requires API 23.
    private static Bitmap renderTextPage(String text) {
        if (text == null || text.isEmpty()) return null;
        Bitmap page = Bitmap.createBitmap(160, HEIGHT, Bitmap.Config.RGB_565);
        page.eraseColor(Color.WHITE);
        Canvas canvas = new Canvas(page);
        canvas.translate(10, 10);
        TextPaint ink = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        ink.setTextSize(7);
        new StaticLayout(text.substring(0, Math.min(1400, text.length())), ink, 140,
                Layout.Alignment.ALIGN_NORMAL, 1, 0, false).draw(canvas);
        return page;
    }

    private static Bitmap previewText(Context c, Uri uri, String format) throws IOException {
        byte[] raw;
        try (Seekable src = Source.seekable(Source.openFd(c, uri, null))) {
            int cap = (int) Math.min(src.size(), 32768L);
            raw = new byte[cap];
            int got = 0;
            while (got < cap) {
                int n = src.read(got, raw, got, cap - got);
                if (n <= 0) break;
                got += n;
            }
            if (got < cap) raw = Arrays.copyOf(raw, got);
        }
        if ("HTML".equals(format) || "HTM".equals(format) || "XHTML".equals(format)) {
            String html = FlowBook.decodeMarkup(raw);
            String lower = html.toLowerCase(Locale.ROOT);
            int bodyAt = lower.indexOf("<body");
            if (bodyAt > 0) html = html.substring(bodyAt);
            else if (lower.contains("<style") && !lower.contains("</style>")) return null;
            return renderTextPage(htmlToCoverText(html));
        }
        return renderTextPage(Text.decode(raw).trim());
    }

    private static Bitmap renderFirst(PageSource s) throws Exception {
        float[] sz = new float[2];
        s.size(0, sz);
        float scale = Math.min(1f, HEIGHT / sz[1]);
        return s.render(0, scale, new Rect(0, 0, Math.max(1, Math.round(sz[0] * scale)), Math.max(1, Math.round(sz[1] * scale))), true);
    }

    /** Generates a missing thumbnail; all callers waiting for the same id get the result. */
    private static void request(Context c, Library.Book book, Loaded done) {
        synchronized (pending) {
            List<Loaded> queue = listeners.get(book.id);
            if (queue == null) {
                queue = new ArrayList<>();
                listeners.put(book.id, queue);
            }
            queue.add(done);
            if (!pending.add(book.id)) return;
        }
        worker.execute(() -> {
            try {
                if (!known(c, book.id)) generate(c, book);
            } catch (Source.NotSeekable | FileNotFoundException | SecurityException | OutOfMemoryError e) {
                skipped.add(book.id); // cloud stream, missing permission, low memory: try again later
            } catch (Opener.Failure e) {
                if (e.message == R.string.err_memory) skipped.add(book.id); else markNone(c, book.id);
            } catch (Throwable e) {
                markNone(c, book.id); // unsupported or broken document
            }
            List<Loaded> queue;
            synchronized (pending) {
                pending.remove(book.id);
                queue = listeners.remove(book.id);
            }
            Bitmap b = fromFile(c, book.id);
            if (queue != null) for (Loaded listener : queue) listener.loaded(book.id, b);
        });
    }

    private static void generate(Context c, Library.Book book) throws Exception {
        Uri uri = Uri.parse(book.uri);
        if ("MOBI".equals(book.format) || "AZW".equals(book.format) || "AZW3".equals(book.format) || "PRC".equals(book.format)) {
            Bitmap b = decode(Opener.quickCover(c, uri));
            if (b != null) {
                save(c, book.id, b);
                b.recycle();
                return;
            }
        }
        if ("TXT".equals(book.format) || "MD".equals(book.format) || "MARKDOWN".equals(book.format)
                || "HTML".equals(book.format) || "HTM".equals(book.format) || "XHTML".equals(book.format)) {
            Bitmap b = previewText(c, uri, book.format);
            if (b != null) {
                save(c, book.id, b);
                b.recycle();
            } else {
                markNone(c, book.id);
            }
            return;
        }
        if (("DOCX".equals(book.format) || "ODT".equals(book.format) || "FB2".equals(book.format))
                && book.size > 4L << 20) {
            skipped.add(book.id);
            return;
        }
        // Never download a streamed (cloud) file just for a thumbnail: it is made when the book is opened.
        Opener.Doc d = Opener.open(c, uri, null, false);
        try {
            d.id = book.id;
            fromDoc(c, d);
            if (!known(c, book.id)) skipped.add(book.id); // reading failed: not again in this run
        } finally {
            d.close();
        }
    }

    static void forget(Context c, String id) {
        memory.remove(id);
        skipped.remove(id);
        file(c, id).delete();
        none(c, id).delete();
    }
}
