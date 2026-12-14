package org.recto.reader.fixed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.recto.reader.io.BytesSeekable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;

public class PdfFeaturesTest {
    @Test public void findContentBoundsTrimsMarginsAndIgnoresBlankOrTinyDots() {
        int w = 100, h = 100;
        int[] blank = new int[w * h];
        Arrays.fill(blank, 0xffffffff);
        float[] full = PdfSource.findContentBounds(blank, w, h, 600f, 800f);
        assertEquals(0f, full[0], 0.01f);
        assertEquals(0f, full[1], 0.01f);
        assertEquals(600f, full[2], 0.01f);
        assertEquals(800f, full[3], 0.01f);

        int[] page = new int[w * h];
        Arrays.fill(page, 0xffffffff);
        for (int y = 20; y < 80; y++) {
            for (int x = 25; x < 75; x++) page[y * w + x] = 0xff111111;
        }
        float[] cropped = PdfSource.findContentBounds(page, w, h, 600f, 800f);
        // 25..75 of 600 = 150..450 (+/- 12pt padding -> 138..462, width 324)
        assertEquals(138f, cropped[0], 1f);
        assertEquals(144f, cropped[1], 1f);
        assertEquals(324f, cropped[2], 1f);
        assertEquals(512f, cropped[3], 1f);

        int[] stray = new int[w * h];
        Arrays.fill(stray, 0xffffffff);
        stray[95 * w + 50] = 0xff000000;
        float[] keepFull = PdfSource.findContentBounds(stray, w, h, 600f, 800f);
        assertEquals(600f, keepFull[2], 0.01f);
        assertEquals(800f, keepFull[3], 0.01f);
    }

    @Test public void readsClassicPdfOutlinesWithUtf16AndNamedDests() throws IOException {
        Map<Integer, String> objs = new LinkedHashMap<>();
        objs.put(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 6 0 R /Dests << /end [5 0 R /Fit] >> >>");
        objs.put(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>");
        objs.put(3, "<< /Type /Page /Parent 2 0 R >>");
        objs.put(4, "<< /Type /Page /Parent 2 0 R >>");
        objs.put(5, "<< /Type /Page /Parent 2 0 R >>");
        objs.put(6, "<< /Type /Outlines /First 7 0 R /Last 9 0 R >>");
        String utf16Hex = toUtf16BeHex("Rozdział 1 — Żółć");
        objs.put(7, "<< /Title <" + utf16Hex + "> /Parent 6 0 R /First 8 0 R /Last 8 0 R /Next 9 0 R /Dest [3 0 R /Fit] >>");
        objs.put(8, "<< /Title (Section 1.1) /Parent 7 0 R /A << /S /GoTo /D [4 0 R /XYZ 0 700 0] >> >>");
        objs.put(9, "<< /Title (Appendix) /Parent 6 0 R /Dest (end) >>");

        byte[] pdf = buildClassicPdf(objs, 1);
        List<PdfToc.Entry> toc = PdfToc.read(new BytesSeekable(pdf));
        assertEquals(3, toc.size());
        assertEquals("Rozdział 1 — Żółć", toc.get(0).title);
        assertEquals(0, toc.get(0).depth);
        assertEquals(0, toc.get(0).page);

        assertEquals("Section 1.1", toc.get(1).title);
        assertEquals(1, toc.get(1).depth);
        assertEquals(1, toc.get(1).page);

        assertEquals("Appendix", toc.get(2).title);
        assertEquals(0, toc.get(2).depth);
        assertEquals(2, toc.get(2).page);
    }

    @Test public void readsPdf15XrefAndObjectStreamOutlines() throws IOException {
        // Objects 3, 4, 5, 6, 7 live inside ObjStm (object 8).
        StringBuilder stmBody = new StringBuilder();
        StringBuilder stmHeader = new StringBuilder();
        String[] inStm = {
                "<< /Type /Page /Parent 2 0 R >>",
                "<< /Type /Page /Parent 2 0 R >>",
                "<< /Type /Outlines /First 6 0 R >>",
                "<< /Title (Intro) /Parent 5 0 R /Next 7 0 R /Dest [3 0 R /Fit] >>",
                "<< /Title (Chapter Two) /Parent 5 0 R /Dest [4 0 R /Fit] >>"
        };
        for (int i = 0; i < inStm.length; i++) {
            stmHeader.append(3 + i).append(' ').append(stmBody.length()).append(' ');
            stmBody.append(inStm[i]).append(' ');
        }
        byte[] hdrBytes = stmHeader.toString().getBytes(StandardCharsets.US_ASCII);
        byte[] bodyBytes = stmBody.toString().getBytes(StandardCharsets.US_ASCII);
        byte[] objStmRaw = new byte[hdrBytes.length + bodyBytes.length];
        System.arraycopy(hdrBytes, 0, objStmRaw, 0, hdrBytes.length);
        System.arraycopy(bodyBytes, 0, objStmRaw, hdrBytes.length, bodyBytes.length);
        byte[] objStmCompressed = deflate(objStmRaw);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "%PDF-1.5\n");
        int off1 = out.size();
        writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R >>\nendobj\n");
        int off2 = out.size();
        writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>\nendobj\n");
        int off8 = out.size();
        writeAscii(out, "8 0 obj\n<< /Type /ObjStm /N 5 /First " + hdrBytes.length
                + " /Length " + objStmCompressed.length + " /Filter /FlateDecode >>\nstream\n");
        out.write(objStmCompressed);
        writeAscii(out, "\nendstream\nendobj\n");

        // Build XRef stream (object 9) for objects 0..9 with /W [1 4 2]
        ByteArrayOutputStream xrefRaw = new ByteArrayOutputStream();
        xrefEntry(xrefRaw, 0, 0, 65535);
        xrefEntry(xrefRaw, 1, off1, 0);
        xrefEntry(xrefRaw, 1, off2, 0);
        xrefEntry(xrefRaw, 2, 8, 0);
        xrefEntry(xrefRaw, 2, 8, 1);
        xrefEntry(xrefRaw, 2, 8, 2);
        xrefEntry(xrefRaw, 2, 8, 3);
        xrefEntry(xrefRaw, 2, 8, 4);
        xrefEntry(xrefRaw, 1, off8, 0);
        int off9 = out.size();
        xrefEntry(xrefRaw, 1, off9, 0);
        byte[] xrefCompressed = deflate(xrefRaw.toByteArray());
        writeAscii(out, "9 0 obj\n<< /Type /XRef /Size 10 /W [1 4 2] /Root 1 0 R /Length "
                + xrefCompressed.length + " /Filter /FlateDecode >>\nstream\n");
        out.write(xrefCompressed);
        writeAscii(out, "\nendstream\nendobj\nstartxref\n" + off9 + "\n%%EOF\n");

        List<PdfToc.Entry> toc = PdfToc.read(new BytesSeekable(out.toByteArray()));
        assertEquals(2, toc.size());
        assertEquals("Intro", toc.get(0).title);
        assertEquals(0, toc.get(0).page);
        assertEquals("Chapter Two", toc.get(1).title);
        assertEquals(1, toc.get(1).page);
    }

    @Test public void cyclicOutlinesTerminateSafely() throws IOException {
        Map<Integer, String> objs = new LinkedHashMap<>();
        objs.put(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>");
        objs.put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objs.put(3, "<< /Type /Page /Parent 2 0 R >>");
        objs.put(4, "<< /Type /Outlines /First 5 0 R >>");
        objs.put(5, "<< /Title (Loop) /Next 5 0 R /First 5 0 R /Dest [3 0 R /Fit] >>");

        List<PdfToc.Entry> toc = PdfToc.read(new BytesSeekable(buildClassicPdf(objs, 1)));
        assertEquals(1, toc.size());
        assertEquals("Loop", toc.get(0).title);
    }

    @Test public void readsIncrementalUpdateWhereRootLivesInPrevXref() throws IOException {
        Map<Integer, String> base = new LinkedHashMap<>();
        base.put(1, "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>");
        base.put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        base.put(3, "<< /Type /Page /Parent 2 0 R >>");
        base.put(4, "<< /Type /Outlines /First 5 0 R /Last 5 0 R >>");
        base.put(5, "<< /Title (Old Title) /Parent 4 0 R /Dest [3 0 R /Fit] >>");
        byte[] first = buildClassicPdf(base, 1);
        String firstStr = new String(first, StandardCharsets.US_ASCII);
        int sxf = firstStr.lastIndexOf("startxref");
        int nl = firstStr.indexOf('\n', sxf);
        int endNl = firstStr.indexOf('\n', nl + 1);
        int oldXrefPos = Integer.parseInt(firstStr.substring(nl + 1, endNl).trim());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(first);
        int newObj5Off = out.size();
        writeAscii(out, "5 0 obj\n<< /Title (Updated Title) /Parent 4 0 R /Dest [3 0 R /Fit] >>\nendobj\n");
        int newXrefPos = out.size();
        writeAscii(out, "xref\n5 1\n" + String.format("%010d 00000 n \n", newObj5Off)
                + "trailer\n<< /Size 6 /Root 1 0 R /Prev " + oldXrefPos + " >>\nstartxref\n" + newXrefPos + "\n%%EOF\n");

        List<PdfToc.Entry> toc = PdfToc.read(new BytesSeekable(out.toByteArray()));
        assertEquals(1, toc.size());
        assertEquals("Updated Title", toc.get(0).title);
        assertEquals(0, toc.get(0).page);
    }

    private static byte[] buildClassicPdf(Map<Integer, String> objs, int rootObj) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "%PDF-1.4\n");
        Map<Integer, Integer> offsets = new LinkedHashMap<>();
        int maxObj = 0;
        for (Map.Entry<Integer, String> e : objs.entrySet()) {
            offsets.put(e.getKey(), out.size());
            if (e.getKey() > maxObj) maxObj = e.getKey();
            writeAscii(out, e.getKey() + " 0 obj\n" + e.getValue() + "\nendobj\n");
        }
        int xrefPos = out.size();
        writeAscii(out, "xref\n0 " + (maxObj + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= maxObj; i++) {
            Integer off = offsets.get(i);
            writeAscii(out, String.format("%010d 00000 n \n", off == null ? 0 : off));
        }
        writeAscii(out, "trailer\n<< /Size " + (maxObj + 1) + " /Root " + rootObj + " 0 R >>\nstartxref\n" + xrefPos + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static void xrefEntry(ByteArrayOutputStream out, int type, int f1, int f2) {
        out.write(type);
        out.write((f1 >>> 24) & 0xff);
        out.write((f1 >>> 16) & 0xff);
        out.write((f1 >>> 8) & 0xff);
        out.write(f1 & 0xff);
        out.write((f2 >>> 8) & 0xff);
        out.write(f2 & 0xff);
    }

    private static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater();
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.US_ASCII));
    }

    private static String toUtf16BeHex(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_16BE);
        StringBuilder sb = new StringBuilder("FEFF");
        for (byte value : b) sb.append(String.format("%02X", value & 0xff));
        return sb.toString();
    }
}
