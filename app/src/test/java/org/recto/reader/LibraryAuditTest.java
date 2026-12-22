package org.recto.reader;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class LibraryAuditTest {
    private static final String A = "content://books/tree/A", B = "content://books/tree/AB";

    @Test public void movedBookKeepsItsPlaceWhenAnotherBranchIsTooDeep() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book original = scanned(A, "old"), moved = scanned(A, "new");
        original.parent = A + "/document/root/children";
        moved.parent = A + "/document/other/children";
        original.pos = "p:10:0";
        books.put(original.id, original);
        Library.ScanResult result = Library.mergeScan(books, Collections.singletonList(moved),
                Collections.singleton(original.parent));
        assertEquals(1, result.moved);
        assertEquals(0, result.added);
        assertEquals(1, books.size());
        assertEquals(moved.uri, original.uri);
        assertEquals(moved.parent, original.parent);
        assertEquals("p:10:0", original.pos);
    }

    @Test public void completesAnEarlierPartialMoveOnlyWhenTheNewRecordIsUntouched() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book original = scanned(A, "old"), moved = scanned(A, "new");
        original.progress = .33f;
        original.modified = moved.modified = 100;
        original.added = 1;
        moved.added = 2;
        books.put(original.id, original);
        Library.mergeScan(books, Collections.singletonList(moved), Collections.emptySet());
        assertEquals(2, books.size());
        Library.Book current = scanned(A, "new");
        current.modified = 100;
        moved.favorite = true;
        Library.mergeScan(books, Collections.singletonList(current), Collections.singleton(A));
        assertEquals(2, books.size());
        moved.favorite = false;
        Library.ScanResult result = Library.mergeScan(books, Collections.singletonList(current), Collections.singleton(A));
        assertEquals(1, result.moved);
        assertEquals(1, books.size());
        assertSame(original, books.get(original.id));
        assertEquals(current.uri, original.uri);
        assertEquals(.33f, original.progress, 0f);
    }

    @Test public void unrelatedCompleteDirectoryCannotRemoveOrReassignAnUnreadableBook() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book missing = scanned(A, "old");
        missing.parent = "unreadable";
        books.put(missing.id, missing);
        Library.ScanResult result = Library.mergeScan(books, Collections.singletonList(scanned(A, "new")),
                Collections.singleton("other"));
        assertEquals(0, result.moved);
        assertEquals(2, books.size());
        assertEquals(A + "/document/old", missing.uri);
    }

    @Test public void hiddenBookStaysHiddenAcrossAbsenceAndMove() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book hidden = scanned(A, "one");
        hidden.hidden = true;
        books.put(hidden.id, hidden);
        Library.mergeScan(books, Collections.emptyList(), Collections.singleton(A));
        Library.ScanResult result = Library.mergeScan(books, Collections.singletonList(scanned(A, "two")),
                Collections.singleton(A));
        assertEquals(0, result.added);
        assertSame(hidden, books.get(hidden.id));
        org.junit.Assert.assertTrue(hidden.hidden);
        assertEquals(A + "/document/two", hidden.uri);
    }

    @Test public void saveAcceptsOnlyReadableSizes() throws Exception {
        int limit = Library.LIMIT;
        assertEquals(limit - 1, Library.checkedSize(2, limit - 3));
        assertEquals(limit, Library.checkedSize(2, limit - 2));
        org.junit.Assert.assertThrows(Library.TooLarge.class, () -> Library.checkedSize(2, limit - 1));
    }

    @Test public void replacementRefreshesFrontPageWithoutLosingProgress() {
        Library.Book old = scanned(A, "doc");
        old.pos = "p:2:0";
        old.modified = 10;
        Library.Book fresh = scanned(A, "doc");
        fresh.modified = 11;
        String key = old.coverKey();
        Map<String, Library.Book> books = new LinkedHashMap<>();
        books.put(old.id, old);
        Library.mergeScan(books, Collections.singletonList(fresh), Collections.singleton(A));
        org.junit.Assert.assertNotEquals(key, old.coverKey());
        assertEquals("p:2:0", old.pos);
        key = old.coverKey();
        old.updateSource(0, 0);
        assertEquals(key, old.coverKey());
        old.updateSource(120, 11);
        org.junit.Assert.assertNotEquals(key, old.coverKey());
    }

    @Test public void nextVolumeRequiresAnUnambiguousNumberAndFolder() {
        Library.Book current = scanned(A, "Comics/Series 09.cbz");
        Library.Book next = scanned(A, "Comics/Series 10.cbz");
        Library.Book other = scanned(B, "Other/Series 10.cbz");
        Library.Book later = scanned(A, "Comics/Series 11.cbz");
        assertSame(next, Library.nextVolume(current, Arrays.asList(other, later, next)));
        assertSame(null, Library.nextVolume(current, Arrays.asList(other, later)));
        assertSame(null, Library.nextVolume(current, Arrays.asList(next, scanned(A, "Comics/Series 010.cbz"))));

        Library.Book cb7a = scanned(A, "Comics/Series 01.cb7"), cb7b = scanned(A, "Comics/Series 02.cb7");
        assertSame(cb7b, Library.nextVolume(cb7a, Arrays.asList(cb7a, cb7b)));
    }

    @Test public void unreadWithSavedPositionSurvivesTemporaryAbsence() {
        Library.Book unread = scanned(A, "one");
        unread.pos = "c:0:42:0";
        Map<String, Library.Book> books = new LinkedHashMap<>();
        books.put(unread.id, unread);
        Library.mergeScan(books, Collections.emptyList(), Collections.singleton(A));
        assertSame(unread, books.get(unread.id));
    }

    @Test public void sameNameAndSizeInDifferentFoldersSurviveReorderingAndRemoval() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book a = scanned(A, "one"), b = scanned(B, "two");
        Library.mergeScan(books, Arrays.asList(a, b), Collections.emptySet());
        assertEquals(2, books.size());
        b.favorite = true;
        Library.mergeScan(books, Arrays.asList(scanned(B, "two"), scanned(A, "one")), Collections.singleton(A));
        Library.mergeScan(books, Collections.emptyList(), Collections.singleton(A));
        assertEquals(1, books.size());
        assertSame(b, books.get(b.id));
    }

    @Test public void onlyConfirmedMovesReuseReadingState() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book a = scanned(A, "one");
        a.opened = 1;
        a.pos = "p:7:0";
        books.put(a.id, a);
        assertEquals(1, Library.mergeScan(books, Collections.singletonList(scanned(B, "two")), Collections.singleton(A)).moved);
        assertEquals(B + "/document/two", a.uri);
        assertEquals("p:7:0", books.get(a.id).pos);
        assertEquals(0, Library.mergeScan(books, Collections.singletonList(scanned(A, "three")), Collections.singleton(A)).moved);
        assertEquals(2, books.size());
    }

    @Test public void rescanPicksUpCopiedBookOnceAndKeepsMangaProgress() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book manga = scanned(A, "comic.cbz");
        manga.pos = "p:7:0";
        books.put(manga.id, manga);
        Library.Book novel = scanned(A, "novel.epub");
        novel.id = "novel";
        List<Library.Book> files = Arrays.asList(scanned(A, "comic.cbz"), novel, novel);
        Library.ScanResult first = Library.mergeScan(books, files, Collections.singleton(A));
        assertEquals(2, first.found);
        assertEquals(1, first.added);
        org.junit.Assert.assertTrue(first.changed);
        Library.ScanResult next = Library.mergeScan(books, files, Collections.singleton(A));
        assertEquals(0, next.added);
        org.junit.Assert.assertFalse(next.changed);
        assertEquals(2, books.size());
        assertEquals("p:7:0", books.get(manga.id).pos);
    }

    @Test public void directAndTreeUrisReferToTheSameDocument() {
        Map<String, Library.Book> books = new LinkedHashMap<>();
        Library.Book direct = book("existing", "Edited", 0);
        direct.uri = "content://books/document/one";
        books.put(direct.id, direct);
        Library.mergeScan(books, Collections.singletonList(scanned(A, "one")), Collections.singleton(A));
        assertEquals(1, books.size());
        assertEquals(100, direct.size);
        assertEquals("Edited", direct.title);
    }

    private static Library.Book scanned(String tree, String document) {
        Library.Book b = book("hash", "story", 100);
        b.folder = true;
        b.uri = tree + "/document/" + document;
        return b;
    }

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

    @Test public void readingBackupPositionsAndSettingsValidation() {
        assertTrue(ReadingBackup.validPosition("p:0:0.0000"));
        assertTrue(ReadingBackup.validPosition("c:12:345:0.5000"));
        assertTrue(ReadingBackup.validPosition("c:0:-1:1"));
        assertTrue(ReadingBackup.validPosition("c:1:10:0:25"));
        assertFalse(ReadingBackup.validPosition(null));
        assertFalse(ReadingBackup.validPosition(""));
        assertFalse(ReadingBackup.validPosition("p:0:2.0"));
        assertFalse(ReadingBackup.validPosition("javascript:alert(1)"));

        assertTrue(Prefs.validEntry("fontSize", 50, true));
        assertTrue(Prefs.validEntry("fontSize", 300, true));
        assertFalse(Prefs.validEntry("fontSize", 49, true));
        assertFalse(Prefs.validEntry("fontSize", 301, true));
        assertTrue(Prefs.validEntry("brightness", -1, false));
        assertTrue(Prefs.validEntry("brightness", 0.05, false));
        assertTrue(Prefs.validEntry("brightness", 1.0, false));
        assertFalse(Prefs.validEntry("brightness", 0.04, false));
        assertFalse(Prefs.validEntry("brightness", 1.01, false));
        assertFalse(Prefs.validEntry("brightness", 0.5, true));
        assertTrue(Prefs.validEntry("keepOn", true, false));
        assertTrue(Prefs.validEntry("groupFolders", true, false));
        assertTrue(Prefs.validEntry("docFit", 2, false));
        assertFalse(Prefs.validEntry("docFit", 3, false));
        assertFalse(Prefs.validEntry("keepOn", 1, false));
        assertFalse(Prefs.validEntry("unknown", 1, false));
    }

    @Test public void readingBackupDedupeAndMatching() {
        Library.Book direct = book("id1", "Book", 100);
        direct.uri = "content://books/document/a.epub";
        direct.opened = 5;
        Library.Book tree = book("id1-dup", "Book", 100);
        tree.uri = "content://books/tree/root/document/a.epub";
        tree.opened = 20;
        Library.Book noUri = book("id2", "Missing", 50);

        Map<String, Library.Book> deduped = ReadingBackup.dedupe(Arrays.asList(direct, tree, noUri));
        assertEquals(1, deduped.size());
        assertSame(tree, deduped.values().iterator().next());

        Library.Book savedA = book("a", "A", 100);
        savedA.uri = "content://books/tree/T/document/one";
        Library.Book savedB = book("b", "B", 200);
        savedB.uri = "content://books/tree/T/document/old-b";
        Library.Book savedC = book("c", "C", 300);
        savedC.uri = "content://books/tree/T/document/old-c";
        Library.Book savedD = book("d", "D", 400);
        savedD.uri = "content://books/tree/T/document/old-d";

        Map<String, Library.Book> locations = ReadingBackup.dedupe(Arrays.asList(savedA, savedB, savedC, savedD));
        Map<String, Library.Book> unique = new java.util.HashMap<>();
        for (Library.Book s : Arrays.asList(savedA, savedB, savedC, savedD)) unique.put(s.id, s);

        Library.Book localA = book("other-id", "A", 100);
        localA.uri = "content://books/document/one";
        Library.Book localB = book("b-uuid", "B", 200);
        localB.uri = "content://books/document/moved-b";
        Library.Book wrongSize = book("c", "C", 301);
        wrongSize.uri = "content://books/document/moved-c";
        Library.Book amb1 = book("d", "D1", 400);
        amb1.uri = "content://books/document/d1";
        Library.Book amb2 = book("d-2", "D2", 400);
        amb2.uri = "content://books/document/d2";

        Map<Library.Book, Library.Book> matched = ReadingBackup.match(
                Arrays.asList(localA, localB, wrongSize, amb1, amb2), locations, unique);
        assertEquals(2, matched.size());
        assertSame(savedA, matched.get(localA));
        assertSame(savedB, matched.get(localB));
    }

    private static Library.Book book(String id, String title, long size) {
        Library.Book b = new Library.Book();
        b.id = id;
        b.title = title;
        b.size = size;
        return b;
    }
}
