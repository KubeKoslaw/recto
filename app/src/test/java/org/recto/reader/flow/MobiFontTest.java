package org.recto.reader.flow;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.recto.reader.io.BytesSeekable;

import java.io.IOException;

/** FONT records are decoded without allocating the size the header claims. */
public class MobiFontTest {
    private static void be32(byte[] b, int off, long v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    /** flags = zlib, dstart = 24, usize far above the font cap. */
    @Test public void hugeUncompressedSizeIsRejected() {
        byte[] r = new byte[32];
        r[0] = 'F'; r[1] = 'O'; r[2] = 'N'; r[3] = 'T';
        be32(r, 4, 1L << 30);
        be32(r, 8, 1);
        be32(r, 12, 24);
        assertNull(MobiBook.font(r));
    }

    @Test public void dataStartPastTheRecordIsRejected() {
        byte[] r = new byte[32];
        be32(r, 12, 100);
        assertNull(MobiBook.font(r));
    }

    @Test public void obfuscationRangePastTheRecordIsRejected() {
        byte[] r = new byte[32];
        be32(r, 8, 2);
        be32(r, 12, 24);
        be32(r, 16, 100);
        be32(r, 20, 0);
        assertNull(MobiBook.font(r));
    }

    @Test public void plainPayloadIsReturned() {
        byte[] r = new byte[28];
        be32(r, 12, 24);
        r[24] = 1; r[25] = 2; r[26] = 3; r[27] = 4;
        assertArrayEquals(new byte[]{1, 2, 3, 4}, MobiBook.font(r));
    }

    @Test(expected = IOException.class)
    public void corruptCdicBitsRejected() throws IOException {
        int rec0 = 110, rec1 = rec0 + 256, rec2 = rec1 + 1296, rec3 = rec2 + 32;
        byte[] d = new byte[rec3 + 4];
        System.arraycopy("BOOKMOBI".getBytes(), 0, d, 60, 8);
        d[77] = 4; // 4 records
        be32(d, 78, rec0);
        be32(d, 86, rec1);
        be32(d, 94, rec2);
        be32(d, 102, rec3);

        d[rec0] = 0x44; d[rec0 + 1] = 0x48; // compression = 17480 (HUFF/CDIC)
        d[rec0 + 9] = 1; // textRecords = 1
        System.arraycopy("MOBI".getBytes(), 0, d, rec0 + 16, 4);
        be32(d, rec0 + 20, 232);
        be32(d, rec0 + 112, 1); // huffOffset
        be32(d, rec0 + 116, 2); // huffCount

        System.arraycopy("HUFF".getBytes(), 0, d, rec1, 4);
        be32(d, rec1 + 8, 16);
        be32(d, rec1 + 12, 1040);
        for (int i = 0; i < 256; i++) be32(d, rec1 + 16 + i * 4, 0x81);

        System.arraycopy("CDIC".getBytes(), 0, d, rec2, 4);
        be32(d, rec2 + 8, 1);
        be32(d, rec2 + 12, 30); // bits = 30 -> exceeds cap

        MobiBook.parse(new BytesSeekable(d), "bad.mobi");
    }
}
