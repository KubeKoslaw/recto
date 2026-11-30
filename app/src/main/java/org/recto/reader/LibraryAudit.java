package org.recto.reader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Conservative duplicate candidates; never removes or merges books automatically. */
final class LibraryAudit {
    private LibraryAudit() {}

    static List<List<Library.Book>> duplicates(List<Library.Book> books) {
        Map<String, List<Library.Book>> groups = new LinkedHashMap<>();
        for (Library.Book b : books) {
            if (b == null || b.size <= 0 || b.title == null || b.title.trim().isEmpty()) continue;
            String title = b.title.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            String key = title + "\n" + b.size;
            List<Library.Book> group = groups.get(key);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(key, group);
            }
            group.add(b);
        }
        List<List<Library.Book>> result = new ArrayList<>();
        for (List<Library.Book> group : groups.values()) if (group.size() > 1) result.add(group);
        java.util.Collections.sort(result, (a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.get(0).title, b.get(0).title));
        return result;
    }
}
