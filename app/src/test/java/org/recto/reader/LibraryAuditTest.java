package org.recto.reader;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class LibraryAuditTest {
    @Test public void findsOnlyMatchingNormalizedTitleAndSize() {
        List<Library.Book> books = new ArrayList<>();
        books.add(book("1", "  The   Book ", 100));
        books.add(book("2", "the book", 100));
        books.add(book("3", "The Book", 101));
        books.add(book("4", "Another", 100));
        books.add(book("5", "Unknown", 0));
        books.add(book("6", "Unknown", 0));
        List<List<Library.Book>> duplicates = LibraryAudit.duplicates(books);
        assertEquals(1, duplicates.size());
        assertEquals(2, duplicates.get(0).size());
    }

    private static Library.Book book(String id, String title, long size) {
        Library.Book b = new Library.Book();
        b.id = id;
        b.title = title;
        b.size = size;
        return b;
    }
}
