package org.recto.reader.marks;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class MarksTest {
    @Test public void newestFirstAndBlankLabelFallsBack() {
        List<Marks.Mark> a = Marks.add(null, "p:3:0.0000", "  ", "Page 4", 10);
        assertEquals(1, a.size());
        assertEquals("Page 4", a.get(0).label);
        assertEquals("p:3:0.0000", a.get(0).pos);

        List<Marks.Mark> b = Marks.add(a, "c:1:20:0.5000", "Chapter", null, 20);
        assertEquals("c:1:20:0.5000", b.get(0).pos);
        assertEquals("p:3:0.0000", b.get(1).pos);
    }

    @Test public void samePositionMovesToFront() {
        List<Marks.Mark> a = Marks.add(null, "p:1:0", "One", null, 1);
        a = Marks.add(a, "p:2:0", "Two", null, 2);
        a = Marks.add(a, "p:1:0", "One again", null, 3);
        assertEquals(2, a.size());
        assertEquals("p:1:0", a.get(0).pos);
        assertEquals("One again", a.get(0).label);
        assertEquals("p:2:0", a.get(1).pos);
    }

    @Test public void capsTheList() {
        List<Marks.Mark> a = new ArrayList<>();
        for (int i = 0; i < Marks.MAX + 5; i++) a = Marks.add(a, "p:" + i + ":0", "L" + i, null, i);
        assertEquals(Marks.MAX, a.size());
        assertEquals("p:" + (Marks.MAX + 4) + ":0", a.get(0).pos);
        assertEquals("p:5:0", a.get(a.size() - 1).pos);
    }

    @Test public void readNullIsEmpty() {
        assertTrue(Marks.read(null).isEmpty());
    }

    @Test public void highlightKeepsQuoteAndNoteAndExportsMarkdown() {
        List<Marks.Mark> list = Marks.add(null, "c:0:10:0:25", "Quoted passage", "My thought", "Quoted passage", 100);
        list = Marks.add(list, "p:3:0.0000", "Chapter 2", "", "Page 4", 200);
        assertEquals(2, list.size());
        assertEquals("Quoted passage", list.get(1).label);
        assertEquals("My thought", list.get(1).note);

        String md = Marks.toMarkdown("The Book", "Author Name", list);
        assertTrue(md.contains("# The Book\n*Author Name*"));
        assertTrue(md.contains("> Quoted passage\n\nMy thought"));
        assertTrue(md.contains("- Chapter 2"));
        assertTrue(md.indexOf("> Quoted passage") < md.indexOf("- Chapter 2"));
    }
}
