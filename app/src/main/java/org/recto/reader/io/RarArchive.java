package org.recto.reader.io;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * RAR 4.x / 5.x comic archive reader. Headers are listed in Java; stored entries stream directly
 * and compressed entries decode through the bundled native libarchive library. Split-volume and
 * encrypted archives are reported by {@link #hasSplitImage()} and {@link #hasEncrypted()}.
 */
public final class RarArchive extends Archive {
    static final class RarEntry extends Entry {
        final long offset;
        final boolean stored;
        final boolean encrypted;
        int id;

        RarEntry(String name, long size, long offset, boolean stored, boolean encrypted) {
            super(name, size);
            this.offset = offset;
            this.stored = stored;
            this.encrypted = encrypted;
        }
    }

    public static final class CompressedException extends IOException {
        CompressedException() { super("compressed RAR"); }
    }

    private final Seekable src;
    private final List<RarEntry> entries = new ArrayList<>();
    private boolean hasEncrypted, hasSolidRar4, closed;
    private Session session;

    public static boolean isRar(byte[] h, int n) {
        return n >= 7 && h[0] == 'R' && h[1] == 'a' && h[2] == 'r' && h[3] == '!' && h[4] == 0x1a && h[5] == 7
                && (h[6] == 0 || (h[6] == 1 && n >= 8 && h[7] == 0));
    }

    public RarArchive(Seekable src) throws IOException {
        this.src = src;
        byte[] sig = new byte[8];
        src.readFully(0, sig, 0, 8);
        if (!isRar(sig, 8)) throw new IOException("Not a RAR archive");
        if (sig[6] == 1) readV5(); else readV4();
    }

    /** True if at least one picture needs RAR decompression. */
    public boolean hasCompressed() {
        for (RarEntry e : entries) if (!e.stored && org.recto.reader.util.Text.isImageName(e.name)) return true;
        return false;
    }

    /** True if any listed file entry is encrypted. */
    public boolean hasEncrypted() { return hasEncrypted; }

    /** True if a RAR 4 file uses solid compression, which libarchive's RAR 4 reader cannot decode. */
    public boolean hasSolidRar4() { return hasSolidRar4; }

    private void addEntry(String name, long unp, long offset, boolean stored, boolean enc, boolean dir) {
        if (dir) return;
        if (enc) hasEncrypted = true;
        RarEntry e = new RarEntry(name, unp, offset, stored, enc);
        e.id = entries.size();
        entries.add(e);
    }

    private boolean splitImage;

    /** True if a picture is split across volumes. Those parts are omitted from {@link #entries()}. */
    public boolean hasSplitImage() { return splitImage; }

    private void readV4() throws IOException {
        long pos = 7, size = src.size();
        byte[] h = new byte[32];
        while (pos + 7 <= size) {
            src.readFully(pos, h, 0, 7);
            int type = h[2] & 0xff, flags = u16(h, 3), hsize = u16(h, 5);
            if (hsize < 7) throw new IOException("Corrupt RAR archive");
            long add = 0;
            if (type == 0x73 && (flags & 0x80) != 0) throw new IOException("Encrypted archives are not supported");
            if (type == 0x74) {
                if (hsize < ((flags & 0x100) != 0 ? 40 : 32)) throw new IOException("Corrupt RAR archive");
                byte[] fh = new byte[hsize];
                src.readFully(pos, fh, 0, hsize);
                long pack = u32(fh, 7), unp = u32(fh, 11);
                int method = fh[25] & 0xff, nameSize = u16(fh, 26), p = 32;
                if ((flags & 0x100) != 0) {
                    pack |= u32(fh, 32) << 32;
                    unp |= u32(fh, 36) << 32;
                    p = 40;
                }
                if (pack < 0 || unp < 0 || p + nameSize > hsize) throw new IOException("Corrupt RAR archive");
                String name = decodeV4Name(fh, p, nameSize, (flags & 0x200) != 0).replace('\\', '/');
                boolean dir = (flags & 0xe0) == 0xe0, enc = (flags & 0x04) != 0, split = (flags & 0x03) != 0;
                if (!dir && (flags & 0x0010) != 0) hasSolidRar4 = true; // FHD_SOLID
                if (split && !dir && org.recto.reader.util.Text.isImageName(name)) splitImage = true;
                if (!split) addEntry(name, unp, pos + hsize, method == 0x30 && !enc, enc, dir);
                add = pack;
            } else if (type == 0x7b) {
                break;
            } else if ((flags & 0x8000) != 0) {
                src.readFully(pos + 7, h, 7, 4);
                add = u32(h, 7);
            }
            if (add < 0 || pos + hsize + add <= pos) throw new IOException("Corrupt RAR archive");
            pos += hsize + add;
        }
    }

    private static String decodeV4Name(byte[] b, int off, int len, boolean unicode) {
        if (!unicode) return new String(b, off, len, StandardCharsets.ISO_8859_1);
        int zero = 0;
        while (zero < len && b[off + zero] != 0) zero++;
        if (zero == len) return new String(b, off, len, StandardCharsets.UTF_8);
        // RAR's compact Unicode encoding following the ASCII name.
        StringBuilder sb = new StringBuilder();
        int enc = off + zero + 1, end = off + len, highByte = b[enc++] & 0xff, flagBits = 0, flags = 0, dst = 0;
        while (enc < end) {
            if (flagBits == 0) {
                flags = b[enc++] & 0xff;
                flagBits = 8;
                if (enc >= end) break;
            }
            switch (flags >> 6) {
                case 0: sb.append((char) (b[enc++] & 0xff)); dst++; break;
                case 1: sb.append((char) ((b[enc++] & 0xff) + (highByte << 8))); dst++; break;
                case 2:
                    if (enc + 1 >= end) return sb.toString();
                    sb.append((char) ((b[enc] & 0xff) + ((b[enc + 1] & 0xff) << 8)));
                    enc += 2;
                    dst++;
                    break;
                default: {
                    int l = b[enc++] & 0xff;
                    if ((l & 0x80) != 0) {
                        if (enc >= end) return sb.toString();
                        int correction = b[enc++] & 0xff;
                        for (l = (l & 0x7f) + 2; l > 0 && dst < zero; l--, dst++)
                            sb.append((char) ((((b[off + dst] & 0xff) + correction) & 0xff) + (highByte << 8)));
                    } else {
                        for (l += 2; l > 0 && dst < zero; l--, dst++) sb.append((char) (b[off + dst] & 0xff));
                    }
                }
            }
            flags = (flags << 2) & 0xff;
            flagBits -= 2;
        }
        return sb.toString();
    }

    private long vpos;
    private byte[] vbuf;

    private long vint() throws IOException {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (vpos >= vbuf.length) throw new IOException("Corrupt RAR archive");
            int c = vbuf[(int) vpos++] & 0xff;
            v |= (long) (c & 0x7f) << shift;
            if ((c & 0x80) == 0) return v;
        }
        throw new IOException("Corrupt RAR archive");
    }

    private void readV5() throws IOException {
        long pos = 8, size = src.size();
        byte[] pre = new byte[16];
        while (pos + 7 <= size) {
            int n = (int) Math.min(16, size - pos);
            src.readFully(pos, pre, 0, n);
            vbuf = pre;
            vpos = 4;
            long hsize = vint();
            long hstart = pos + vpos;
            if (hsize <= 0 || hsize > (2 << 20) || hstart + hsize > size) throw new IOException("Corrupt RAR archive");
            vbuf = new byte[(int) hsize];
            src.readFully(hstart, vbuf, 0, vbuf.length);
            vpos = 0;
            long type = vint(), flags = vint(), extra = 0, data = 0;
            if ((flags & 1) != 0) extra = vint();
            if ((flags & 2) != 0) data = vint();
            if (extra < 0 || data < 0) throw new IOException("Corrupt RAR archive");
            if (type == 4) throw new IOException("Encrypted archives are not supported");
            if (type == 5) break;
            if (type == 2) {
                long fflags = vint(), unp = vint();
                vint(); // attributes
                if ((fflags & 2) != 0) vpos += 4;
                if ((fflags & 4) != 0) vpos += 4;
                long comp = vint();
                vint(); // host OS
                long nlenL = vint();
                if (nlenL < 0 || nlenL > vbuf.length - vpos) throw new IOException("Corrupt RAR archive");
                int nlen = (int) nlenL;
                String name = new String(vbuf, (int) vpos, nlen, StandardCharsets.UTF_8).replace('\\', '/');
                vpos += nlen;
                if (extra > vbuf.length) throw new IOException("Corrupt RAR archive");
                boolean enc = extra > 0 && hasEncryptionRecord((int) (vbuf.length - extra), vbuf.length);
                boolean split = (flags & (0x08 | 0x10)) != 0, dir = (fflags & 1) != 0;
                boolean stored = ((comp >> 7) & 7) == 0 && !enc;
                if (split && !dir && org.recto.reader.util.Text.isImageName(name)) splitImage = true;
                if (!split) addEntry(name, unp, hstart + hsize, stored, enc, dir);
            }
            long nextPos = hstart + hsize + data;
            if (nextPos <= pos) throw new IOException("Corrupt RAR archive");
            pos = nextPos;
        }
    }

    private boolean hasEncryptionRecord(int from, int to) throws IOException {
        if (from < 0 || from > to) throw new IOException("Corrupt RAR archive");
        vpos = from;
        while (vpos < to) {
            long recSize = vint();
            if (recSize <= 0 || recSize > to - vpos) throw new IOException("Corrupt RAR archive");
            long next = vpos + recSize;
            if (vint() == 1) return true;
            vpos = next;
        }
        return false;
    }

    @Override public List<? extends Entry> entries() { return entries; }

    @Override public synchronized InputStream open(Entry e) throws IOException {
        RarEntry r = (RarEntry) e;
        if (closed) throw new IOException("Archive closed");
        if (r.encrypted) throw new IOException("Encrypted RAR entry");
        if (r.stored) return new SliceStream(src, r.offset, r.size);
        if (!NativeArchives.available()) throw new CompressedException();
        if (session == null) session = new Session();
        return session.stream(r);
    }

    @Override public void close() throws IOException {
        Session s;
        synchronized (this) {
            if (closed) return;
            closed = true;
            s = session;
            session = null;
        }
        if (s != null) s.close();
        src.close();
    }

    /** Shared native cursor for compressed entries; sequential page turns advance without reopening. */
    private final class Session {
        private long handle;
        private int curJavaId = -1;
        private long cursorPos;
        private boolean closed;

        Session() throws IOException { handle = NativeArchives.rarOpen(src); }

        InputStream stream(RarEntry target) {
            return new InputStream() {
                private long pos;
                private boolean streamClosed;

                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override public int read(byte[] b, int off, int len) throws IOException {
                    if (b == null) throw new NullPointerException("b");
                    if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
                    if (len == 0) return 0;
                    synchronized (Session.this) {
                        if (streamClosed || closed) throw new IOException("Stream closed");
                        if (pos >= target.size) return -1;
                        if (curJavaId != target.id || cursorPos != pos) {
                            NativeArchives.rarSeek(handle, target.name.getBytes(StandardCharsets.UTF_8), target.size,
                                    curJavaId >= 0 && target.id < curJavaId, pos);
                            curJavaId = target.id;
                            cursorPos = pos;
                        }
                        int n = NativeArchives.rarRead(handle, b, off, Math.min(len, (int) Math.min(Integer.MAX_VALUE, target.size - pos)));
                        if (n < 0) return -1;
                        pos += n;
                        cursorPos += n;
                        return n;
                    }
                }

                @Override public int available() {
                    return (int) Math.max(0, Math.min(Integer.MAX_VALUE, target.size - pos));
                }

                @Override public void close() {
                    synchronized (Session.this) { streamClosed = true; }
                }
            };
        }

        synchronized void close() {
            if (closed) return;
            closed = true;
            if (handle != 0) {
                NativeArchives.rarClose(handle);
                handle = 0;
            }
        }
    }
}
