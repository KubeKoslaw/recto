package org.recto.reader.io;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 7z comic archive reader backed by the bundled native LZMA SDK decoder (solid-block cache included). */
public final class SevenZipArchive extends Archive {
    private static final long MAX_ENTRY_BYTES = 256L << 20;

    private static final class SevenZEntry extends Entry {
        final int index;

        SevenZEntry(String name, long size, int index) {
            super(name, size);
            this.index = index;
        }
    }

    private final Seekable src;
    private final List<SevenZEntry> entries;
    private long handle;
    private boolean closed;

    public SevenZipArchive(Seekable src) throws IOException {
        this.src = src;
        if (!NativeArchives.available()) throw new IOException("Native 7z decoder unavailable");
        handle = NativeArchives.sevenZOpen(src);
        try {
            int n = NativeArchives.sevenZCount(handle);
            entries = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String name = NativeArchives.sevenZName(handle, i).replace('\\', '/');
                boolean dir = NativeArchives.sevenZIsDir(handle, i);
                if (dir && !name.endsWith("/")) name += "/";
                entries.add(new SevenZEntry(name, NativeArchives.sevenZSize(handle, i), i));
            }
        } catch (RuntimeException | Error e) {
            NativeArchives.sevenZClose(handle);
            handle = 0;
            throw e;
        }
    }

    public static boolean is7z(byte[] h, int n) {
        return n >= 6 && h[0] == '7' && h[1] == 'z' && (h[2] & 0xff) == 0xbc && (h[3] & 0xff) == 0xaf
                && (h[4] & 0xff) == 0x27 && (h[5] & 0xff) == 0x1c;
    }

    @Override public List<? extends Entry> entries() { return entries; }

    @Override public InputStream open(Entry e) throws IOException {
        return new ByteArrayInputStream(read(e, MAX_ENTRY_BYTES));
    }

    /** Returns the extracted bytes directly, avoiding a second full-size copy per page. */
    @Override public byte[] read(Entry e, long limit) throws IOException {
        SevenZEntry z = (SevenZEntry) e;
        if (z.size < 0 || z.size > limit) throw new IOException("Entry too large: " + e.name);
        synchronized (this) {
            if (closed || handle == 0) throw new IOException("Archive closed");
            if (e.isDirectory()) return new byte[0];
            return NativeArchives.sevenZExtract(handle, z.index);
        }
    }

    @Override public void close() throws IOException {
        synchronized (this) {
            if (closed) return;
            closed = true;
            if (handle != 0) {
                NativeArchives.sevenZClose(handle);
                handle = 0;
            }
        }
        src.close();
    }
}
