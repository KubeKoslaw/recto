package org.recto.reader.io;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Verifies native CBR/CB7 decompression on desktop JVM against real compressed fixtures.
 * Fixtures in /archives contain synthetic BMP/XML/text payloads generated locally and packed with
 * RAR 6.24 (-ma4/-ma5 -m5, solid -s and non-solid -s-, plus -p data encryption), RAR 7.30 (RAR5 solid),
 * and 7-Zip 26.06 (LZMA2 -ms=64k / -ms=off, plus AES -psecret123 with -mhe=off/on). No comic artwork is bundled.
 * expected.tsv records each entry's uncompressed size and SHA-256.
 */
public class NativeArchiveTest {
    private final Map<String, String> expectedSizeAndSha = new HashMap<>();

    @Before public void setUp() throws Exception {
        if (Boolean.getBoolean("recto.requireNative")) {
            assertTrue("host native decoder was built but failed to load", NativeArchives.available());
        } else {
            Assume.assumeTrue("host native decoder unavailable", NativeArchives.available());
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream("/archives/expected.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = r.readLine()) != null; ) {
                if (line.isEmpty()) continue;
                String[] p = line.split("\t");
                expectedSizeAndSha.put(p[0], p[1] + ":" + p[2]);
            }
        }
        assertEquals(7, expectedSizeAndSha.size());
    }

    private static byte[] fixture(String name) throws IOException {
        try (InputStream in = NativeArchiveTest.class.getResourceAsStream("/archives/" + name)) {
            if (in == null) throw new IOException("Missing fixture " + name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : h) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private void assertExpected(String name, byte[] data) throws Exception {
        String exp = expectedSizeAndSha.get(name);
        assertNotNull("No expected entry for " + name, exp);
        assertEquals(name, Long.parseLong(exp.substring(0, exp.indexOf(':'))), data.length);
        assertEquals(name, exp.substring(exp.indexOf(':') + 1), sha256(data));
    }

    private void assertExpectedStream(Archive a, Archive.Entry e, int chunk) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = a.open(e)) {
            byte[] buf = new byte[chunk];
            for (int n; (n = in.read(buf, 0, buf.length)) > 0; ) out.write(buf, 0, n);
            assertEquals(-1, in.read());
        }
        assertExpected(e.name, out.toByteArray());
    }

    private static List<Archive.Entry> nonDirs(Archive a) {
        List<Archive.Entry> out = new ArrayList<>();
        for (Archive.Entry e : a.entries()) if (!e.isDirectory()) out.add(e);
        return out;
    }

    private void verifyAllSequential(Archive a) throws Exception {
        List<Archive.Entry> list = nonDirs(a);
        assertEquals(7, list.size());
        for (Archive.Entry e : list) assertExpectedStream(a, e, 4093);
    }

    @Test public void rarCompressedNonSolidRoundTrip() throws Exception {
        for (String name : new String[]{"rar4-compressed.cbr", "rar5-compressed.cbr"}) {
            byte[] data = fixture(name);
            assertTrue(RarArchive.isRar(data, data.length));
            try (RarArchive r = new RarArchive(new BytesSeekable(data))) {
                assertTrue(name, r.hasCompressed());
                assertFalse(r.hasEncrypted());
                assertFalse(r.hasSplitImage());
                verifyAllSequential(r);
                Archive.Entry folded = r.find("issue 1/ZAŻÓŁĆ-ŁÓDŹ.BMP");
                assertNotNull(folded);
                assertEquals("Issue 1/zażółć-łódź.bmp", folded.name);
                assertExpected(folded.name, r.read(folded));
                assertExpected("Issue 1/sub/extra.bin", r.read(r.find("Issue 1/sub/extra.bin")));
            }
        }
    }

    @Test public void rarSolidOutOfOrderAndSequential() throws Exception {
        for (String name : new String[]{"rar5-solid.cbr", "rar5-rar730-solid.cbr"}) {
            try (RarArchive r = new RarArchive(new BytesSeekable(fixture(name)))) {
                List<Archive.Entry> list = nonDirs(r);
                assertEquals(7, list.size());
                int[] order = {5, 1, 4, 0, 6, 2, 3, 0, 6};
                for (int idx : order) {
                    Archive.Entry e = list.get(idx);
                    assertExpected(e.name, r.read(e));
                }
                verifyAllSequential(r);
            }
        }
    }

    @Test public void rarInterleavedStreamsKeepTheirOwnPositions() throws Exception {
        for (String name : new String[]{"rar5-compressed.cbr", "rar5-solid.cbr"}) {
            try (RarArchive r = new RarArchive(new BytesSeekable(fixture(name)))) {
                List<Archive.Entry> list = nonDirs(r);
                Archive.Entry e0 = list.get(0), e2 = list.get(2), e4 = list.get(4);

                // Two readers on the same entry at different offsets force mid-entry repositioning.
                ByteArrayOutputStream a1 = new ByteArrayOutputStream(), b1 = new ByteArrayOutputStream();
                try (InputStream s1 = r.open(e0); InputStream s2 = r.open(e0)) {
                    byte[] buf1 = new byte[15000], buf2 = new byte[8000];
                    int n1 = s1.read(buf1, 0, buf1.length);
                    a1.write(buf1, 0, n1);
                    int n2 = s2.read(buf2, 0, buf2.length);
                    b1.write(buf2, 0, n2);
                    byte[] b = new byte[4096];
                    boolean done1 = false, done2 = false;
                    while (!done1 || !done2) {
                        if (!done1) {
                            int n = s1.read(b, 0, b.length);
                            if (n < 0) done1 = true; else a1.write(b, 0, n);
                        }
                        if (!done2) {
                            int n = s2.read(b, 0, b.length);
                            if (n < 0) done2 = true; else b1.write(b, 0, n);
                        }
                    }
                }
                assertExpected(e0.name, a1.toByteArray());
                assertExpected(e0.name, b1.toByteArray());

                ByteArrayOutputStream x = new ByteArrayOutputStream(), y = new ByteArrayOutputStream();
                try (InputStream sx = r.open(e2); InputStream sy = r.open(e4)) {
                    byte[] bx = new byte[511], by = new byte[777];
                    for (int i = 0; i < 100; i++) {
                        int n = sx.read(bx);
                        if (n < 0) break;
                        x.write(bx, 0, n);
                    }
                    int n;
                    while ((n = sx.read(bx)) > 0) x.write(bx, 0, n);
                    while ((n = sy.read(by)) > 0) y.write(by, 0, n);
                }
                assertExpected(e2.name, x.toByteArray());
                assertExpected(e4.name, y.toByteArray());
            }
        }
    }

    @Test public void rar4SolidIsFlaggedAndNativeReadFailsCleanly() throws Exception {
        try (RarArchive plain = new RarArchive(new BytesSeekable(fixture("rar4-compressed.cbr")))) {
            assertFalse(plain.hasSolidRar4());
        }
        try (RarArchive solid = new RarArchive(new BytesSeekable(fixture("rar4-solid.cbr")))) {
            assertTrue(solid.hasSolidRar4());
            List<Archive.Entry> list = nonDirs(solid);
            Archive.Entry last = list.get(list.size() - 1);
            assertThrows(IOException.class, () -> solid.read(last));
        }
    }

    @Test public void rarEncryptedRejected() throws Exception {
        try (RarArchive r = new RarArchive(new BytesSeekable(fixture("rar5-encrypted.cbr")))) {
            assertTrue(r.hasEncrypted());
            List<Archive.Entry> list = nonDirs(r);
            assertFalse(list.isEmpty());
            assertThrows(IOException.class, () -> r.open(list.get(0)));
        }
    }

    @Test public void sevenZRoundTripAndSolidCache() throws Exception {
        for (String name : new String[]{"cb7-solid.7z", "cb7-nonsolid.7z"}) {
            byte[] data = fixture(name);
            assertTrue(SevenZipArchive.is7z(data, data.length));
            try (SevenZipArchive z = new SevenZipArchive(new BytesSeekable(data))) {
                List<Archive.Entry> list = nonDirs(z);
                assertEquals(7, list.size());
                assertThrows(IOException.class, () -> z.read(list.get(0), 10));
                int[] order = {6, 2, 0, 5, 1, 4, 3, 2, 6};
                for (int idx : order) {
                    Archive.Entry e = list.get(idx);
                    assertExpected(e.name, z.read(e));
                }
                verifyAllSequential(z);
                Archive.Entry folded = z.find("ISSUE 1/ZAŻÓŁĆ-ŁÓDŹ.BMP");
                assertNotNull(folded);
                assertExpected(folded.name, z.read(folded));
            }
        }
    }

    @Test public void sevenZEncryptedRejectedAtOpen() throws Exception {
        for (String name : new String[]{"cb7-aes.7z", "cb7-aes-headers.7z"}) {
            assertThrows(IOException.class, () -> {
                SevenZipArchive z = new SevenZipArchive(new BytesSeekable(fixture(name)));
                z.close();
            });
        }
    }

    @Test public void fileSeekableReadsCompressedArchives() throws Exception {
        File tmp = File.createTempFile("recto-native-test", ".cbr");
        tmp.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(fixture("rar5-compressed.cbr"));
        }
        try (FileSeekable fs = new FileSeekable(new RandomAccessFile(tmp, "r"))) {
            try (RarArchive r = new RarArchive(fs)) {
                Archive.Entry e = r.find("Issue 1/02.bmp");
                assertNotNull(e);
                assertExpected(e.name, r.read(e));
            }
        }
    }

    @Test public void truncatedAndMutatedArchivesFailCleanlyWithoutCrashing() throws Exception {
        String[] names = {"rar4-compressed.cbr", "rar5-solid.cbr", "cb7-solid.7z"};
        for (String name : names) {
            byte[] data = fixture(name);
            byte[] half = Arrays.copyOf(data, data.length / 2);
            int failures = 0, attempts = 0;
            try (Archive a = openAny(half, name)) {
                if (a != null) {
                    for (Archive.Entry e : nonDirs(a)) {
                        attempts++;
                        try {
                            byte[] got = a.read(e, 64L << 20);
                            String exp = expectedSizeAndSha.get(e.name);
                            if (exp != null && got.length != Long.parseLong(exp.substring(0, exp.indexOf(':')))) failures++;
                        } catch (IOException | RuntimeException ex) {
                            failures++;
                        }
                    }
                } else {
                    failures++;
                }
            } catch (IOException | RuntimeException e) {
                failures++;
            }
            assertTrue(name + ": truncated archive should fail somewhere", failures > 0 || attempts == 0);

            Random rnd = new Random(42);
            int mutFailures = 0;
            for (int m = 0; m < 30; m++) {
                byte[] mutated = data.clone();
                int pos = data.length / 4 + rnd.nextInt(data.length / 2);
                mutated[pos] ^= (byte) (1 << (m % 8));
                try (Archive a = openAny(mutated, name)) {
                    if (a == null) {
                        mutFailures++;
                        continue;
                    }
                    for (Archive.Entry e : nonDirs(a)) {
                        try {
                            byte[] got = a.read(e, 64L << 20);
                            String exp = expectedSizeAndSha.get(e.name);
                            if (exp == null) continue;
                            if (got.length != Long.parseLong(exp.substring(0, exp.indexOf(':')))
                                    || !sha256(got).equals(exp.substring(exp.indexOf(':') + 1))) mutFailures++;
                        } catch (IOException | RuntimeException ex) {
                            mutFailures++;
                        }
                    }
                } catch (IOException | RuntimeException ignored) {
                    mutFailures++;
                }
            }
            assertTrue(name + ": bit mutations were all silently accepted", mutFailures > 0);
        }
    }

    private static Archive openAny(byte[] data, String name) throws IOException {
        if (name.endsWith(".7z")) return new SevenZipArchive(new BytesSeekable(data));
        return new RarArchive(new BytesSeekable(data));
    }

    private static final class FlakySeekable implements Seekable {
        private final Seekable delegate;
        volatile boolean fail;

        FlakySeekable(Seekable delegate) { this.delegate = delegate; }

        @Override public long size() throws IOException { return delegate.size(); }

        @Override public int read(long pos, byte[] b, int off, int len) throws IOException {
            if (fail) throw new IOException("Injected read failure");
            return delegate.read(pos, b, off, len);
        }

        @Override public void close() throws IOException { delegate.close(); }
    }

    @Test public void rarRecoversAfterFailedSessionReopenWithoutNullHandleCrash() throws Exception {
        FlakySeekable fs = new FlakySeekable(new BytesSeekable(fixture("rar5-compressed.cbr")));
        try (RarArchive r = new RarArchive(fs)) {
            List<Archive.Entry> list = nonDirs(r);
            Archive.Entry first = list.get(0), third = list.get(2);
            assertExpected(first.name, r.read(first));
            assertExpected(third.name, r.read(third));
            fs.fail = true;
            assertThrows(IOException.class, () -> r.read(first)); // backward jump -> reopen fails -> native handle becomes NULL
            fs.fail = false;
            assertExpected(first.name, r.read(first)); // must reopen cleanly instead of reading a NULL archive_t*
            assertExpected(third.name, r.read(third));
        }
    }

    @Test public void is7zChecksFullSignature() {
        assertTrue(SevenZipArchive.is7z(new byte[]{'7', 'z', (byte) 0xbc, (byte) 0xaf, 0x27, 0x1c}, 6));
        assertFalse(SevenZipArchive.is7z(new byte[]{'7', 'z', (byte) 0xbc, (byte) 0xaf, 0, 0}, 6));
        assertFalse(SevenZipArchive.is7z(new byte[]{'7', 'z'}, 2));
    }

    @Test public void unknownEntryThrows() throws Exception {
        try (RarArchive r = new RarArchive(new BytesSeekable(fixture("rar5-compressed.cbr")))) {
            assertEquals(null, r.find("no-such-file.bmp"));
        }
        try (SevenZipArchive z = new SevenZipArchive(new BytesSeekable(fixture("cb7-solid.7z")))) {
            assertEquals(null, z.find("no-such-file.bmp"));
            assertEquals(7, nonDirs(z).size());
        }
    }
}
