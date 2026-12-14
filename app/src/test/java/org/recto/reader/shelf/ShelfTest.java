package org.recto.reader.shelf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ShelfTest {
    @Test public void filtersByReadingState() {
        assertTrue(Shelf.visible(Shelf.FILTER_ALL, 0, 0));
        assertTrue(Shelf.visible(Shelf.FILTER_NEW, 0, 0));
        assertFalse(Shelf.visible(Shelf.FILTER_NEW, 5, 0.1f));
        assertTrue(Shelf.visible(Shelf.FILTER_READING, 5, 0.4f));
        assertFalse(Shelf.visible(Shelf.FILTER_READING, 5, 0.98f));
        assertFalse(Shelf.visible(Shelf.FILTER_READING, 0, 0));
        assertTrue(Shelf.visible(Shelf.FILTER_FINISHED, 5, 1f));
        assertTrue(Shelf.visible(Shelf.FILTER_FINISHED, 5, Shelf.FINISHED));
        assertFalse(Shelf.visible(Shelf.FILTER_FINISHED, 5, 0.97f));
        assertTrue(Shelf.visible(99, 0, 0));
    }

    @Test public void filtersFavoritesWithoutChangingReadingState() {
        assertTrue(Shelf.visible(Shelf.FILTER_FAVORITES, 5, .4f, true));
        assertFalse(Shelf.visible(Shelf.FILTER_FAVORITES, 5, .4f, false));
        assertTrue(Shelf.visible(Shelf.FILTER_READING, 5, .4f, true));
    }

    @Test public void recentMatchesTheOldLibraryOrder() {
        assertTrue(Shelf.compare(Shelf.SORT_RECENT, "B", null, 20, 0, "A", null, 10, 0) < 0);
        assertTrue(Shelf.compare(Shelf.SORT_RECENT, "B", null, 10, 0, "A", null, 10, 0) > 0);
    }

    @Test public void titleAuthorAndProgress() {
        assertTrue(Shelf.compare(Shelf.SORT_TITLE, "page2", null, 0, 0, "page10", null, 0, 0) < 0);
        assertTrue(Shelf.compare(Shelf.SORT_AUTHOR, "B", "", 0, 0, "A", "Zola", 0, 0) > 0);
        assertTrue(Shelf.compare(Shelf.SORT_AUTHOR, "B", "Austen", 0, 0, "A", "Zola", 0, 0) < 0);
        assertEquals(0, Shelf.compare(Shelf.SORT_AUTHOR, "Same", "Austen", 1, 0, "Same", "Austen", 9, 1));
        assertTrue(Shelf.compare(Shelf.SORT_PROGRESS, "A", null, 1, 0.2f, "B", null, 1, 0.9f) > 0);
    }

    @Test public void drawingStartsOneRowBeforeTheViewport() {
        assertEquals(0, Shelf.firstVisible(-12, 100, 3));
        assertEquals(0, Shelf.firstVisible(199, 100, 3));
        assertEquals(3, Shelf.firstVisible(200, 100, 3));
        assertEquals(5, Shelf.firstVisible(650, 100, 1));
    }

    @Test public void compactListUsesBothHalvesWhenThereIsRoom() {
        assertEquals(1, Shelf.listColumns(390, 1));
        assertEquals(2, Shelf.listColumns(730, 1));
        assertEquals(1, Shelf.listColumns(730, 1.5f));
    }
}
