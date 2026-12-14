package org.recto.reader;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import org.recto.reader.io.FileSeekable;
import org.recto.reader.io.Seekable;
import org.recto.reader.util.Text;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Access to documents behind content:// and file:// URIs, always as seekable file descriptors. */
final class Source {
    private Source() {}

    static final class Info {
        String name = "document";
        long size = -1;
        long modified;
    }

    static Info info(Context c, Uri uri) {
        Info i = new Info();
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            File f = new File(uri.getPath());
            i.name = f.getName();
            i.size = f.length();
            i.modified = f.lastModified();
            return i;
        }
        try (Cursor cur = c.getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int name = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int size = cur.getColumnIndex(OpenableColumns.SIZE);
                int time = cur.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                if (name >= 0 && !cur.isNull(name)) i.name = cur.getString(name);
                if (size >= 0 && !cur.isNull(size)) i.size = cur.getLong(size);
                if (time >= 0 && !cur.isNull(time)) i.modified = cur.getLong(time);
            }
        } catch (Exception ignored) {}
        if ("document".equals(i.name) && uri.getLastPathSegment() != null) {
            String seg = uri.getLastPathSegment();
            i.name = seg.substring(seg.lastIndexOf('/') + 1);
        }
        return i;
    }

    private static ParcelFileDescriptor raw(Context c, Uri uri) throws IOException {
        ParcelFileDescriptor fd;
        if ("file".equals(uri.getScheme())) {
            if (uri.getPath() == null) throw new FileNotFoundException();
            fd = ParcelFileDescriptor.open(new File(uri.getPath()), ParcelFileDescriptor.MODE_READ_ONLY);
        } else {
            fd = c.getContentResolver().openFileDescriptor(uri, "r");
        }
        if (fd == null) throw new FileNotFoundException(uri.toString());
        return fd;
    }

    /** The document is only available as a stream and copying it was not allowed. */
    static final class NotSeekable extends IOException {
        NotSeekable() { super("not seekable"); }
    }

    /** Cached copies of streamed documents kept besides the one being opened. */
    private static final int KEEP_COPIES = 2;
    /** A non-seekable stream is copied once. Anything larger is refused before it fills the cache. */
    private static final long COPY_CAP = 2L << 30;
    private static final Object CACHE_LOCK = new Object();

    /**
     * A seekable descriptor. Streams (pipes from cloud providers) are copied to the cache first if
     * metadata is supplied. Otherwise throw {@link NotSeekable} so background work never downloads.
     */
    static ParcelFileDescriptor openFd(Context c, Uri uri, Info copyInfo) throws IOException {
        ParcelFileDescriptor fd = raw(c, uri);
        if (fd.getStatSize() >= 0) return fd;
        if (copyInfo == null) {
            Text.close(fd);
            throw new NotSeekable();
        }
        File copy = cacheCopy(c, uri, fd, copyInfo);
        return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    static Seekable seekable(ParcelFileDescriptor fd) throws IOException {
        return new FileSeekable(new FileInputStream(fd.getFileDescriptor()), fd);
    }

    private static File cacheCopy(Context c, Uri uri, ParcelFileDescriptor fd, Info info) throws IOException {
        // One copy at a time: concurrent copies must not delete each other's files.
        synchronized (CACHE_LOCK) {
            File dir = new File(c.getCacheDir(), "open");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                Text.close(fd);
                throw new IOException("No cache directory");
            }
            File dst = new File(dir, Text.sha1(uri + "|" + info.size + "|" + info.modified));
            if (info.modified > 0 && info.size > 0 && dst.isFile() && dst.length() == info.size) {
                Text.close(fd);
                dst.setLastModified(System.currentTimeMillis()); // most recently used
                return dst;
            }
            File tmp = new File(dir, dst.getName() + ".part");
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                long total = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    if (total + n > COPY_CAP) throw new Opener.Failure(R.string.err_too_large);
                    total += n;
                    out.write(buf, 0, n);
                }
            } catch (IOException e) {
                tmp.delete();
                throw e;
            }
            if (!tmp.renameTo(dst)) {
                tmp.delete();
                throw new IOException("Cannot cache document");
            }
            trim(dir, dst);
            return dst;
        }
    }

    /** Keeps the newest few copies (open descriptors stay valid even if their file is deleted). */
    private static void trim(File dir, File keep) {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        int kept = 0;
        for (File f : files) {
            if (f.equals(keep)) continue;
            if (f.getName().endsWith(".part") || ++kept > KEEP_COPIES) f.delete();
        }
    }
}
