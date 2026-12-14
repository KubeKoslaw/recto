package org.recto.reader.fixed;

import org.recto.reader.io.Seekable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Pure-Java reader for PDF outlines (table of contents). Supports classic xref tables and
 * PDF 1.5+ cross-reference/object streams (FlateDecode, PNG predictors). Returns an empty list
 * for encrypted, unsupported or outline-free PDFs without throwing.
 */
public final class PdfToc {
    public static final class Entry {
        public final String title;
        public final int depth, page;

        public Entry(String title, int depth, int page) {
            this.title = title;
            this.depth = depth;
            this.page = page;
        }
    }

    private static final int STREAM_CAP = 8 << 20;
    private static final int MAX_ENTRIES = 2000;
    private static final int MAX_DEPTH = 12;
    private static final int MAX_PAGES = 200_000;

    private static final class Ref {
        final int num;

        Ref(int num) { this.num = num; }
    }

    private static final class Str {
        final byte[] bytes;

        Str(byte[] bytes) { this.bytes = bytes; }
    }

    private static final class Name {
        final String value;

        Name(String value) { this.value = value; }
    }

    private static final class StreamObj {
        final Map<String, Object> dict;
        final byte[] raw;
        final int streamStart;

        StreamObj(Map<String, Object> dict, byte[] raw, int streamStart) {
            this.dict = dict;
            this.raw = raw;
            this.streamStart = streamStart;
        }
    }

    private final Seekable src;
    private final long fileSize;
    private final Map<Integer, Long> objOffset = new HashMap<>();
    private final Map<Integer, int[]> objStm = new HashMap<>();
    private final Map<Integer, Object> objCache = new HashMap<>();
    private final Map<Integer, Map<Integer, Object>> stmCache = new HashMap<>();
    private final Map<Integer, Integer> pageByObj = new HashMap<>();
    private int pageCount;
    private Map<String, Object> root;
    private boolean encrypted;

    private PdfToc(Seekable src) throws IOException {
        this.src = src;
        this.fileSize = src.size();
    }

    public static List<Entry> read(Seekable src) {
        if (src == null) return Collections.emptyList();
        try {
            return new PdfToc(src).parse();
        } catch (IOException | RuntimeException e) {
            return Collections.emptyList();
        }
    }

    private List<Entry> parse() throws IOException {
        long xrefPos = findStartXref();
        if (xrefPos < 0 || xrefPos >= fileSize) return Collections.emptyList();
        readXrefChain(xrefPos);
        if (encrypted || root == null) return Collections.emptyList();
        Object outlinesRef = root.get("Outlines");
        if (outlinesRef == null) return Collections.emptyList();
        Object outlines = resolve(outlinesRef);
        if (!(outlines instanceof Map)) return Collections.emptyList();
        Object first = ((Map<?, ?>) outlines).get("First");
        if (!(first instanceof Ref)) return Collections.emptyList();
        Object pagesRef = root.get("Pages");
        if (pagesRef != null) collectPages(pagesRef, 0, new HashSet<>());
        List<Entry> entries = new ArrayList<>();
        walkOutline(((Ref) first).num, 0, entries, new HashSet<>());
        return entries;
    }

    private long findStartXref() throws IOException {
        int tail = (int) Math.min(fileSize, 4096L);
        if (tail < 16) return -1;
        byte[] buf = new byte[tail];
        readExact(fileSize - tail, buf, tail);
        int idx = lastIndexOf(buf, "startxref");
        if (idx < 0) return -1;
        Parser p = new Parser(buf, idx + 9, tail);
        Object num = p.nextValue();
        return num instanceof Long ? (Long) num : -1;
    }

    private void readXrefChain(long offset) throws IOException {
        Set<Long> seen = new HashSet<>();
        long cur = offset;
        Object rootRef = null;
        for (int step = 0; step < 16 && cur >= 0 && cur < fileSize && seen.add(cur); step++) {
            Map<String, Object> trailer = readXrefAt(cur);
            if (encrypted || trailer == null) break;
            if (trailer.containsKey("Encrypt")) {
                encrypted = true;
                return;
            }
            if (rootRef == null && trailer.get("Root") != null) rootRef = trailer.get("Root");
            Object stm = trailer.get("XRefStm");
            if (stm instanceof Long) {
                long sp = (Long) stm;
                if (sp >= 0 && sp < fileSize && seen.add(sp)) readXrefAt(sp);
                if (encrypted) return;
            }
            Object prev = trailer.get("Prev");
            cur = prev instanceof Long ? (Long) prev : -1;
        }
        if (!encrypted && rootRef != null) {
            Object r = resolve(rootRef);
            if (r instanceof Map) {
                @SuppressWarnings("unchecked") Map<String, Object> rm = (Map<String, Object>) r;
                root = rm;
            }
        }
    }

    private Map<String, Object> readXrefAt(long offset) throws IOException {
        byte[] buf = readSlice(offset, 128 << 10);
        Parser p = new Parser(buf, 0, buf.length);
        p.skipWs();
        if (p.startsWith("xref")) {
            p.pos += 4;
            while (true) {
                p.skipWs();
                if (p.pos + 4096 > p.end && offset + p.end < fileSize) {
                    long nextOff = offset + p.pos;
                    buf = readSlice(nextOff, 128 << 10);
                    offset = nextOff;
                    p = new Parser(buf, 0, buf.length);
                    p.skipWs();
                }
                if (p.startsWith("trailer")) {
                    p.pos += 7;
                    Object tr = p.nextValue();
                    if (tr instanceof Map) {
                        @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) tr;
                        return m;
                    }
                    return null;
                }
                Object startObj = p.nextToken();
                Object countObj = p.nextToken();
                if (!(startObj instanceof Long) || !(countObj instanceof Long)) break;
                int start = ((Long) startObj).intValue(), count = ((Long) countObj).intValue();
                if (count < 0 || count > 500_000) break;
                for (int i = 0; i < count; i++) {
                    if (p.pos + 32 > p.end && offset + p.end < fileSize) {
                        long nextOff = offset + p.pos;
                        buf = readSlice(nextOff, 128 << 10);
                        offset = nextOff;
                        p = new Parser(buf, 0, buf.length);
                    }
                    Object offTok = p.nextToken(), genTok = p.nextToken(), kindTok = p.nextToken();
                    if (!(offTok instanceof Long) || !(genTok instanceof Long) || !(kindTok instanceof String))
                        return null;
                    int id = start + i;
                    if ("n".equals(kindTok) && !objOffset.containsKey(id) && !objStm.containsKey(id)) {
                        objOffset.put(id, (Long) offTok);
                    }
                }
            }
            return null;
        }
        // PDF 1.5+ cross-reference stream.
        Object obj = parseIndirectAt(offset);
        if (!(obj instanceof StreamObj)) return null;
        StreamObj stm = (StreamObj) obj;
        if (stm.dict.containsKey("Encrypt")) {
            encrypted = true;
            return stm.dict;
        }
        if (!"XRef".equals(nameStr(stm.dict.get("Type")))) return stm.dict;
        byte[] data = decodeStream(stm);
        if (data == null) return stm.dict;
        int[] w = intArray(stm.dict.get("W"));
        if (w == null || w.length != 3) return stm.dict;
        int stride = w[0] + w[1] + w[2];
        if (stride <= 0 || stride > 64) return stm.dict;
        int size = asInt(stm.dict.get("Size"), 0);
        int[] index = intArray(stm.dict.get("Index"));
        if (index == null || index.length < 2) index = new int[]{0, size};
        int pos = 0;
        for (int k = 0; k + 1 < index.length; k += 2) {
            int start = index[k], count = index[k + 1];
            for (int i = 0; i < count && pos + stride <= data.length; i++) {
                long f0 = w[0] == 0 ? 1 : readUInt(data, pos, w[0]);
                long f1 = readUInt(data, pos + w[0], w[1]);
                long f2 = readUInt(data, pos + w[0] + w[1], w[2]);
                pos += stride;
                int id = start + i;
                if (!objOffset.containsKey(id) && !objStm.containsKey(id)) {
                    if (f0 == 1) objOffset.put(id, f1);
                    else if (f0 == 2) objStm.put(id, new int[]{(int) f1, (int) f2});
                }
            }
        }
        return stm.dict;
    }

    private Object resolve(Object v) throws IOException {
        for (int hop = 0; v instanceof Ref && hop < 8; hop++) {
            v = loadObject(((Ref) v).num);
        }
        return v;
    }

    private Object loadObject(int num) throws IOException {
        if (objCache.containsKey(num)) return objCache.get(num);
        objCache.put(num, null); // cycle guard
        Object val = null;
        Long off = objOffset.get(num);
        if (off != null) {
            val = parseIndirectAt(off);
        } else {
            int[] loc = objStm.get(num);
            if (loc != null) val = loadFromObjStm(loc[0], num);
        }
        objCache.put(num, val);
        return val;
    }

    private Object parseIndirectAt(long offset) throws IOException {
        if (offset < 0 || offset >= fileSize) return null;
        byte[] buf = readSlice(offset, 64 << 10);
        Parser p = new Parser(buf, 0, buf.length);
        Object n = p.nextToken(), g = p.nextToken(), kw = p.nextToken();
        if (!(n instanceof Long) || !(g instanceof Long) || !"obj".equals(kw)) return null;
        Object val = p.nextValue();
        p.skipWs();
        if (val instanceof Map && p.startsWith("stream")) {
            @SuppressWarnings("unchecked") Map<String, Object> dict = (Map<String, Object>) val;
            int streamAt = p.pos + 6;
            if (streamAt < buf.length && buf[streamAt] == '\r') streamAt++;
            if (streamAt < buf.length && buf[streamAt] == '\n') streamAt++;
            int declaredLen = -1;
            Object lenVal = dict.get("Length");
            if (lenVal instanceof Long) declaredLen = ((Long) lenVal).intValue();
            else if (lenVal instanceof Ref) {
                Object res = resolve(lenVal);
                if (res instanceof Long) declaredLen = ((Long) res).intValue();
            }
            if (declaredLen > STREAM_CAP) return null;
            if (declaredLen >= 0 && streamAt + declaredLen > buf.length) {
                long need = (long) streamAt + declaredLen;
                if (need > STREAM_CAP || offset + need > fileSize) return null;
                buf = readSlice(offset, (int) need);
            }
            return new StreamObj(dict, buf, streamAt);
        }
        return val;
    }

    private Object loadFromObjStm(int stmNum, int targetObj) throws IOException {
        Map<Integer, Object> parsed = stmCache.get(stmNum);
        if (parsed == null) {
            parsed = new HashMap<>();
            stmCache.put(stmNum, parsed);
            Object o = loadObject(stmNum);
            if (!(o instanceof StreamObj)) return null;
            StreamObj stm = (StreamObj) o;
            byte[] data = decodeStream(stm);
            if (data == null) return null;
            int n = asInt(stm.dict.get("N"), 0), first = asInt(stm.dict.get("First"), 0);
            if (n <= 0 || first <= 0 || first > data.length || n > 100_000) return null;
            Parser hdr = new Parser(data, 0, first);
            int[] nums = new int[n], offs = new int[n];
            for (int i = 0; i < n; i++) {
                Object on = hdr.nextToken(), oo = hdr.nextToken();
                if (!(on instanceof Long) || !(oo instanceof Long)) {
                    n = i;
                    break;
                }
                nums[i] = ((Long) on).intValue();
                offs[i] = first + ((Long) oo).intValue();
            }
            for (int i = 0; i < n; i++) {
                if (offs[i] < first || offs[i] >= data.length) continue;
                int end = i + 1 < n && offs[i + 1] > offs[i] ? Math.min(data.length, offs[i + 1]) : data.length;
                Parser op = new Parser(data, offs[i], end);
                parsed.put(nums[i], op.nextValue());
            }
        }
        return parsed.get(targetObj);
    }

    private byte[] decodeStream(StreamObj stm) throws IOException {
        Object lenObj = resolve(stm.dict.get("Length"));
        int len = lenObj instanceof Long ? ((Long) lenObj).intValue() : stm.raw.length - stm.streamStart;
        if (len < 0 || stm.streamStart + len > stm.raw.length) len = stm.raw.length - stm.streamStart;
        if (len < 0 || len > STREAM_CAP) return null;
        byte[] raw = Arrays.copyOfRange(stm.raw, stm.streamStart, stm.streamStart + len);
        Object filter = stm.dict.get("Filter");
        String fname = null;
        if (filter instanceof Name) fname = ((Name) filter).value;
        else if (filter instanceof List && ((List<?>) filter).size() == 1) fname = nameStr(((List<?>) filter).get(0));
        else if (filter != null) return null;
        byte[] out;
        if (fname == null) {
            out = raw;
        } else if ("FlateDecode".equals(fname)) {
            out = inflate(raw);
            if (out == null) return null;
        } else {
            return null;
        }
        Object dp = resolve(stm.dict.get("DecodeParms"));
        if (dp instanceof List && !((List<?>) dp).isEmpty()) dp = resolve(((List<?>) dp).get(0));
        if (dp instanceof Map) {
            Map<?, ?> pm = (Map<?, ?>) dp;
            int pred = asInt(pm.get("Predictor"), 1);
            if (pred >= 10) {
                int cols = asInt(pm.get("Columns"), 1);
                if (cols <= 0 || cols > 4096) return null;
                out = unfilterPng(out, cols);
            }
        }
        return out;
    }

    private static byte[] inflate(byte[] in) {
        Inflater inf = new Inflater();
        try {
            inf.setInput(in);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(in.length * 2, 65536));
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break;
                } else {
                    if (out.size() + n > STREAM_CAP) return null;
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            return null;
        } finally {
            inf.end();
        }
    }

    private static byte[] unfilterPng(byte[] data, int cols) {
        int rowIn = cols + 1;
        int rows = data.length / rowIn;
        byte[] out = new byte[rows * cols];
        for (int r = 0; r < rows; r++) {
            int inOff = r * rowIn, outOff = r * cols, prevOff = (r - 1) * cols;
            int f = data[inOff] & 0xff;
            for (int c = 0; c < cols; c++) {
                int x = data[inOff + 1 + c] & 0xff;
                int a = c > 0 ? out[outOff + c - 1] & 0xff : 0;
                int b = r > 0 ? out[prevOff + c] & 0xff : 0;
                int d = r > 0 && c > 0 ? out[prevOff + c - 1] & 0xff : 0;
                int v;
                switch (f) {
                    case 1: v = x + a; break;
                    case 2: v = x + b; break;
                    case 3: v = x + ((a + b) >> 1); break;
                    case 4: v = x + paeth(a, b, d); break;
                    default: v = x; break;
                }
                out[outOff + c] = (byte) v;
            }
        }
        return out;
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    private void collectPages(Object ref, int depth, Set<Integer> seen) throws IOException {
        if (depth > 32 || pageCount >= MAX_PAGES || !(ref instanceof Ref)) return;
        int num = ((Ref) ref).num;
        if (!seen.add(num)) return;
        Object o = resolve(ref);
        if (!(o instanceof Map)) return;
        Map<?, ?> dict = (Map<?, ?>) o;
        Object kids = resolve(dict.get("Kids"));
        if (kids instanceof List) {
            for (Object kid : (List<?>) kids) collectPages(kid, depth + 1, seen);
        } else {
            pageByObj.put(num, pageCount++);
        }
    }

    private void walkOutline(int objNum, int depth, List<Entry> out, Set<Integer> seen) throws IOException {
        while (objNum >= 0 && out.size() < MAX_ENTRIES && seen.add(objNum)) {
            Object o = loadObject(objNum);
            if (!(o instanceof Map)) break;
            Map<?, ?> item = (Map<?, ?>) o;
            String title = decodeTitle(resolve(item.get("Title")));
            int page = resolveDest(item.get("Dest"), item.get("A"));
            Object first = item.get("First");
            boolean hasChildren = first instanceof Ref && depth + 1 < MAX_DEPTH;
            if (!title.isEmpty() && (page >= 0 || hasChildren)) {
                int insertAt = out.size();
                out.add(new Entry(title, depth, page));
                if (hasChildren) walkOutline(((Ref) first).num, depth + 1, out, seen);
                if (page < 0 && out.size() == insertAt + 1) out.remove(insertAt);
            } else if (hasChildren) {
                walkOutline(((Ref) first).num, depth, out, seen);
            }
            Object next = item.get("Next");
            objNum = next instanceof Ref ? ((Ref) next).num : -1;
        }
    }

    private int resolveDest(Object dest, Object action) throws IOException {
        Object d = dest;
        if (d == null && action != null) {
            Object a = resolve(action);
            if (a instanceof Map) {
                Map<?, ?> am = (Map<?, ?>) a;
                if ("GoTo".equals(nameStr(am.get("S")))) d = am.get("D");
            }
        }
        d = resolve(d);
        if (d instanceof Map) d = resolve(((Map<?, ?>) d).get("D"));
        if (d instanceof Str || d instanceof Name) {
            String key = d instanceof Name ? ((Name) d).value : latin1(((Str) d).bytes);
            d = resolveNamedDest(key);
            d = resolve(d);
            if (d instanceof Map) d = resolve(((Map<?, ?>) d).get("D"));
        }
        if (d instanceof List && !((List<?>) d).isEmpty()) {
            Object p0 = ((List<?>) d).get(0);
            if (p0 instanceof Ref) {
                Integer idx = pageByObj.get(((Ref) p0).num);
                return idx == null ? -1 : idx;
            }
            if (p0 instanceof Long) {
                int p = ((Long) p0).intValue();
                return p >= 0 && p < pageCount ? p : -1;
            }
        }
        return -1;
    }

    private Object resolveNamedDest(String key) throws IOException {
        Object destsObj = resolve(root.get("Dests"));
        if (destsObj instanceof Map) {
            Object hit = ((Map<?, ?>) destsObj).get(key);
            if (hit != null) return hit;
        }
        Object namesObj = resolve(root.get("Names"));
        if (namesObj instanceof Map) {
            Object dTree = resolve(((Map<?, ?>) namesObj).get("Dests"));
            if (dTree instanceof Map) return searchNameTree((Map<?, ?>) dTree, key, 0);
        }
        return null;
    }

    private Object searchNameTree(Map<?, ?> node, String key, int depth) throws IOException {
        if (depth > 24) return null;
        Object limits = resolve(node.get("Limits"));
        if (limits instanceof List && ((List<?>) limits).size() == 2) {
            String lo = strVal(((List<?>) limits).get(0)), hi = strVal(((List<?>) limits).get(1));
            if (lo != null && key.compareTo(lo) < 0) return null;
            if (hi != null && key.compareTo(hi) > 0) return null;
        }
        Object names = resolve(node.get("Names"));
        if (names instanceof List) {
            List<?> list = (List<?>) names;
            for (int i = 0; i + 1 < list.size(); i += 2) {
                if (key.equals(strVal(list.get(i)))) return list.get(i + 1);
            }
        }
        Object kids = resolve(node.get("Kids"));
        if (kids instanceof List) {
            for (Object kid : (List<?>) kids) {
                Object resolved = resolve(kid);
                if (resolved instanceof Map) {
                    Object hit = searchNameTree((Map<?, ?>) resolved, key, depth + 1);
                    if (hit != null) return hit;
                }
            }
        }
        return null;
    }

    private static String strVal(Object o) {
        if (o instanceof Str) return latin1(((Str) o).bytes);
        if (o instanceof Name) return ((Name) o).value;
        return null;
    }

    private static String decodeTitle(Object o) {
        if (!(o instanceof Str)) return "";
        byte[] b = ((Str) o).bytes;
        String s;
        if (b.length >= 2 && (b[0] & 0xff) == 0xfe && (b[1] & 0xff) == 0xff) {
            s = new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        } else if (b.length >= 3 && (b[0] & 0xff) == 0xef && (b[1] & 0xff) == 0xbb && (b[2] & 0xff) == 0xbf) {
            s = new String(b, 3, b.length - 3, StandardCharsets.UTF_8);
        } else {
            s = pdfDocEncoding(b);
        }
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String latin1(byte[] b) { return new String(b, StandardCharsets.ISO_8859_1); }

    private static String pdfDocEncoding(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length);
        for (byte value : b) {
            int c = value & 0xff;
            if (c >= 0x80 && c <= 0x9f) sb.append(pdfDocChar(c));
            else sb.append((char) c);
        }
        return sb.toString();
    }

    private static char pdfDocChar(int c) {
        switch (c) {
            case 0x80: return '\u2022'; case 0x81: return '\u2020'; case 0x82: return '\u2021';
            case 0x83: return '\u2026'; case 0x84: return '\u2014'; case 0x85: return '\u2013';
            case 0x86: return '\u0192'; case 0x87: return '\u2044'; case 0x88: return '\u2039';
            case 0x89: return '\u203a'; case 0x8a: return '\u2212'; case 0x8b: return '\u2030';
            case 0x8c: return '\u201e'; case 0x8d: return '\u201c'; case 0x8e: return '\u201d';
            case 0x8f: return '\u2018'; case 0x90: return '\u2019'; case 0x91: return '\u201a';
            case 0x92: return '\u2122'; case 0x93: return '\ufb01'; case 0x94: return '\ufb02';
            case 0x95: return '\u0141'; case 0x96: return '\u0152'; case 0x97: return '\u0160';
            case 0x98: return '\u0178'; case 0x99: return '\u017d'; case 0x9a: return '\u0131';
            case 0x9b: return '\u0142'; case 0x9c: return '\u0153'; case 0x9d: return '\u0161';
            case 0x9e: return '\u017e'; default: return ' ';
        }
    }

    private static String nameStr(Object o) { return o instanceof Name ? ((Name) o).value : null; }

    private static int asInt(Object o, int def) { return o instanceof Long ? ((Long) o).intValue() : def; }

    private static int[] intArray(Object o) {
        if (!(o instanceof List)) return null;
        List<?> l = (List<?>) o;
        int[] a = new int[l.size()];
        for (int i = 0; i < a.length; i++) {
            if (!(l.get(i) instanceof Long)) return null;
            a[i] = ((Long) l.get(i)).intValue();
        }
        return a;
    }

    private static long readUInt(byte[] b, int off, int len) {
        long v = 0;
        for (int i = 0; i < len && off + i < b.length; i++) v = (v << 8) | (b[off + i] & 0xff);
        return v;
    }

    private byte[] readSlice(long pos, int max) throws IOException {
        int len = (int) Math.min(max, Math.max(0, fileSize - pos));
        byte[] buf = new byte[len];
        readExact(pos, buf, len);
        return buf;
    }

    private void readExact(long pos, byte[] buf, int len) throws IOException {
        int got = 0;
        while (got < len) {
            int n = src.read(pos + got, buf, got, len - got);
            if (n <= 0) break;
            got += n;
        }
    }

    private static int lastIndexOf(byte[] hay, String needle) {
        byte[] nb = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = hay.length - nb.length; i >= 0; i--) {
            for (int j = 0; j < nb.length; j++) if (hay[i + j] != nb[j]) continue outer;
            return i;
        }
        return -1;
    }

    /** Minimal PDF object/token parser over an in-memory buffer. */
    private static final class Parser {
        final byte[] b;
        final int end;
        int pos;

        Parser(byte[] b, int pos, int end) {
            this.b = b;
            this.pos = pos;
            this.end = Math.min(end, b.length);
        }

        void skipWs() {
            while (pos < end) {
                int c = b[pos] & 0xff;
                if (c == '%') {
                    while (pos < end && b[pos] != '\n' && b[pos] != '\r') pos++;
                } else if (c == 0 || c == '\t' || c == '\n' || c == '\f' || c == '\r' || c == ' ') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        boolean startsWith(String s) {
            if (pos + s.length() > end) return false;
            for (int i = 0; i < s.length(); i++) if ((b[pos + i] & 0xff) != s.charAt(i)) return false;
            return true;
        }

        Object nextToken() {
            skipWs();
            if (pos >= end) return null;
            int c = b[pos] & 0xff;
            if (c == '-' || c == '+' || (c >= '0' && c <= '9') || c == '.') {
                int start = pos;
                boolean dot = c == '.';
                pos++;
                while (pos < end) {
                    int d = b[pos] & 0xff;
                    if (d == '.' && !dot) {
                        dot = true;
                        pos++;
                    } else if (d >= '0' && d <= '9') {
                        pos++;
                    } else {
                        break;
                    }
                }
                String num = new String(b, start, pos - start, StandardCharsets.US_ASCII);
                try {
                    if (dot) return Double.valueOf(num);
                    return Long.valueOf(num);
                } catch (NumberFormatException e) {
                    return num;
                }
            }
            int start = pos;
            while (pos < end && !isDelim(b[pos] & 0xff)) pos++;
            if (pos == start) pos++;
            return new String(b, start, pos - start, StandardCharsets.US_ASCII);
        }

        Object nextValue() {
            return nextValue(0);
        }

        private Object nextValue(int depth) {
            if (depth > 32) return null;
            skipWs();
            if (pos >= end) return null;
            int c = b[pos] & 0xff;
            if (c == '<' && pos + 1 < end && b[pos + 1] == '<') return parseDict(depth + 1);
            if (c == '<') return parseHexString();
            if (c == '(') return parseLiteralString();
            if (c == '[') return parseArray(depth + 1);
            if (c == '/') return parseName();
            Object tok = nextToken();
            if (tok instanceof Long) {
                int save = pos;
                Object gen = nextToken();
                Object kw = gen instanceof Long ? nextToken() : null;
                if ("R".equals(kw)) return new Ref(((Long) tok).intValue());
                pos = save;
                return tok;
            }
            if ("true".equals(tok)) return Boolean.TRUE;
            if ("false".equals(tok)) return Boolean.FALSE;
            if ("null".equals(tok)) return null;
            return tok;
        }

        private Map<String, Object> parseDict(int depth) {
            pos += 2;
            Map<String, Object> m = new HashMap<>();
            while (pos < end) {
                skipWs();
                if (pos + 1 < end && b[pos] == '>' && b[pos + 1] == '>') {
                    pos += 2;
                    return m;
                }
                if (pos >= end || b[pos] != '/') {
                    pos++;
                    continue;
                }
                String key = parseName().value;
                Object val = nextValue(depth);
                m.put(key, val);
            }
            return m;
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            while (pos < end) {
                skipWs();
                if (pos < end && b[pos] == ']') {
                    pos++;
                    return list;
                }
                int before = pos;
                list.add(nextValue(depth));
                if (pos == before) pos++;
            }
            return list;
        }

        private Name parseName() {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (pos < end && !isDelim(b[pos] & 0xff)) {
                int c = b[pos++] & 0xff;
                if (c == '#' && pos + 1 < end) {
                    int h1 = hex(b[pos] & 0xff), h2 = hex(b[pos + 1] & 0xff);
                    if (h1 >= 0 && h2 >= 0) {
                        out.write((h1 << 4) | h2);
                        pos += 2;
                        continue;
                    }
                }
                out.write(c);
            }
            return new Name(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }

        private Str parseHexString() {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int hi = -1;
            while (pos < end) {
                int c = b[pos++] & 0xff;
                if (c == '>') break;
                int v = hex(c);
                if (v < 0) continue;
                if (hi < 0) hi = v;
                else {
                    out.write((hi << 4) | v);
                    hi = -1;
                }
            }
            if (hi >= 0) out.write(hi << 4);
            return new Str(out.toByteArray());
        }

        private Str parseLiteralString() {
            pos++;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int parens = 1;
            while (pos < end && parens > 0) {
                int c = b[pos++] & 0xff;
                if (c == '(') {
                    parens++;
                    out.write(c);
                } else if (c == ')') {
                    parens--;
                    if (parens > 0) out.write(c);
                } else if (c == '\\' && pos < end) {
                    int esc = b[pos++] & 0xff;
                    switch (esc) {
                        case 'n': out.write('\n'); break;
                        case 'r': out.write('\r'); break;
                        case 't': out.write('\t'); break;
                        case 'b': out.write('\b'); break;
                        case 'f': out.write('\f'); break;
                        case '\r': if (pos < end && b[pos] == '\n') pos++; break;
                        case '\n': break;
                        default:
                            if (esc >= '0' && esc <= '7') {
                                int oct = esc - '0';
                                for (int k = 0; k < 2 && pos < end && b[pos] >= '0' && b[pos] <= '7'; k++)
                                    oct = oct * 8 + (b[pos++] - '0');
                                out.write(oct);
                            } else {
                                out.write(esc);
                            }
                    }
                } else {
                    out.write(c);
                }
            }
            return new Str(out.toByteArray());
        }

        private static int hex(int c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        private static boolean isDelim(int c) {
            return c == 0 || c == '\t' || c == '\n' || c == '\f' || c == '\r' || c == ' '
                    || c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']'
                    || c == '{' || c == '}' || c == '/' || c == '%';
        }
    }
}
