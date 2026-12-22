package org.recto.reader.flow;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Linear-time guarantees on hostile HTML and PalmDOC window bounds. */
public class FlowTextSafetyTest {
    @Test public void htmlToTextDropsBlocksAndDecodesEntities() {
        assertEquals("  Hi there ", FlowBook.htmlToText("<head><title>T</title></head><body> Hi <b>there</b> </body>"));
        assertEquals("  a & b   ", FlowBook.htmlToText(
                "<!--c--> a &amp; b <SCRIPT type=\"x\">alert(1)</SCRIPT><style media=\"x\">p{}</style>"));
        assertEquals("a b", FlowBook.htmlToText("a<!-- mid -->b"));
        assertEquals("keep <tag", FlowBook.htmlToText("keep <tag"));
        assertEquals(2, FlowBook.indexOfIgnoreCase("xxAbCdef", "abc", 0));
        assertEquals(-1, FlowBook.indexOfIgnoreCase("xxAbCdef", "abc", 4));
    }

    @Test(timeout = 5000) public void unclosedCommentsAreLinear() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 50_000; i++) sb.append("<!-- x ");
        assertEquals(" ", FlowBook.htmlToText(sb.toString()));
    }

    @Test(timeout = 5000) public void unclosedScriptsAndStylesAreLinear() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30_000; i++) sb.append("<script>var x = 1; ");
        for (int i = 0; i < 30_000; i++) sb.append("<style>p { color: red } ");
        FlowBook.htmlToText(sb.toString());
    }

    @Test(timeout = 5000) public void manyUnclosedLtAreLinearAndPreserved() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500_000; i++) sb.append('<');
        assertEquals(500_000, FlowBook.htmlToText(sb.toString()).length());
    }

    @Test(timeout = 5000) public void manyUnclosedTitlesAreLinear() {
        StringBuilder sb = new StringBuilder("<html><body>");
        for (int i = 0; i < 50_000; i++) sb.append("<title>x");
        sb.append("</body></html>");
        MemBook b = TextBooks.html(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), "fallback.html");
        assertEquals("fallback", b.title);

        MemBook ok = TextBooks.html("<html><head><TITLE lang=\"pl\">Zażółć &amp; gęślą</TITLE></head><body>t</body></html>"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8), "x.html");
        assertEquals("Zażółć & gęślą", ok.title);
    }

    @Test public void palmdocWindowDoesNotLeakPreviousRecord() {
        byte[] out = new byte[256];
        out[0] = 'Z'; out[1] = 'Z'; out[2] = 'Z'; out[3] = 'Z';
        // Backref with dist 5 (invalid at local position 1, though absolute position is 5), then literal 'x'.
        int x = (5 << 3) | 0; // dist 5, len 3
        byte[] rec = {(byte) (0x80 | (x >> 8)), (byte) x, 'x'};
        int end = MobiBook.palmdoc(rec, rec.length, out, 4);
        assertEquals(5, end);
        assertEquals('x', out[4]);
        assertEquals('Z', out[0]);
    }

    @Test public void palmdocOverlappingBackrefMatchesOldWindow() {
        // 'a', then backref dist 1 len 10 -> 11 'a's total; out starts at offset 7.
        int x = (1 << 3) | (10 - 3);
        byte[] rec = {'a', (byte) (0x80 | (x >> 8)), (byte) x};
        byte[] out = new byte[64];
        int end = MobiBook.palmdoc(rec, rec.length, out, 7);
        assertEquals(7 + 11, end);
        for (int i = 7; i < end; i++) assertEquals('a', out[i]);
        assertTrue(end < out.length);
    }
}
