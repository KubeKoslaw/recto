package org.recto.reader;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.MotionEvent;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.recto.reader.shelf.Shelf;
import org.recto.reader.shelf.ShelfBoard;
import org.recto.reader.ui.Chrome;
import org.recto.reader.ui.Palette;
import org.recto.reader.ui.Typefaces;
import org.recto.reader.util.Text;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Home screen: recently read books, books found in chosen folders, open-file button. */
public final class LibraryActivity extends Activity {
    private static final int REQ_OPEN = 1, REQ_FOLDER = 2, REQ_COVER = 3, REQ_EXPORT = 4, REQ_IMPORT = 5, REQ_READER = 6;
    private static final int[] SORTS = {R.string.sort_recent, R.string.sort_title, R.string.sort_author, R.string.sort_progress};
    private enum Scan { AUTO, RESCAN, DEEP }
    private Scan pendingScan;
    private boolean readerReturned;
    private String dismissedFolders;
    private boolean firstScan = true;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private Prefs prefs;
    private Library library;
    private Palette palette;
    private ScrollView scroller;
    private ShelfBoard board;
    private TextView empty, emptyTitle, librarySummary;
    private TextView continueTitle, continueAuthor, continuePercent;
    private ImageView continueCover;
    private View continueCard;
    private Library.Book continueBook;
    private String continueId, coverBookId;
    private EditText query;
    private List<Library.Book> all = new ArrayList<>();
    private final List<ShelfEntry> shown = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private int visibleBookCount;
    private String activeFolder, activeFolderName;
    private Object backCallback;
    private View folderBar;
    private TextView folderTitle;
    private boolean selectionMode;
    private boolean pulling, refreshing;
    private float pullX, pullY;
    private int themeApplied;

    private static final class ShelfEntry {
        final Library.Book book;
        final String folderKey, folderName;
        final List<Library.Book> items;

        ShelfEntry(Library.Book book) {
            this.book = book;
            this.folderKey = null;
            this.folderName = null;
            this.items = null;
        }

        ShelfEntry(String folderKey, String folderName, List<Library.Book> items, Library.Book coverBook) {
            this.book = coverBook;
            this.folderKey = folderKey;
            this.folderName = folderName;
            this.items = items;
        }

        boolean isFolder() { return items != null; }

        String slotId() { return items != null ? "f:" + folderKey : book.id; }
    }

    @Override protected void onCreate(Bundle state) {
        prefs = new Prefs(this);
        themeApplied = prefs.appTheme();
        if (themeApplied == 1) setTheme(R.style.AppTheme_Light);
        else if (themeApplied >= 2) setTheme(R.style.AppTheme_Dark);
        super.onCreate(state);
        library = Library.get(this);
        setContentView(R.layout.activity_library);
        palette = new Palette(isNight(), themeApplied == 3);
        edgeToEdge();
        scroller = findViewById(R.id.scroller);
        board = findViewById(R.id.board);
        empty = findViewById(R.id.empty);
        emptyTitle = findViewById(R.id.emptyTitle);
        librarySummary = findViewById(R.id.librarySummary);
        continueCard = findViewById(R.id.continueCard);
        continueTitle = findViewById(R.id.continueTitle);
        continueAuthor = findViewById(R.id.continueAuthor);
        continuePercent = findViewById(R.id.continuePercent);
        continueCover = findViewById(R.id.continueCover);
        folderBar = findViewById(R.id.folderBar);
        folderTitle = findViewById(R.id.folderTitle);
        findViewById(R.id.sort).setOnClickListener(this::sortMenu);
        query = findViewById(R.id.query);
        styleLibrary();
        board.setPick(new ShelfBoard.Pick() {
            @Override public void restoreTop(int y) { scroller.scrollTo(0, board.getTop() + y); }

            @Override public void open(int index) {
                ShelfEntry e = shown.get(index);
                if (e.isFolder()) openFolder(e);
                else openBook(e.book);
            }

            @Override public void menu(int index) {
                ShelfEntry e = shown.get(index);
                if (e.isFolder()) folderGroupMenu(e);
                else bookMenu(e.book);
            }

            @Override public void cover(int index, String id) {
                if (index < 0 || index >= shown.size()) return;
                ShelfEntry e = shown.get(index);
                if (!id.equals(e.slotId())) return;
                Library.Book b = e.book;
                Bitmap cached = Covers.cached(b.coverKey());
                if (cached != null) {
                    board.setCover(id, cached);
                    return;
                }
                Covers.load(LibraryActivity.this, b, (loadedId, loaded) -> runOnUiThread(() -> {
                    if (!isDestroyed() && loadedId.equals(b.coverKey())) board.setCover(id, loaded);
                }));
            }

            @Override public void select(int index) {
                if (index < 0 || index >= shown.size()) return;
                ShelfEntry e = shown.get(index);
                if (!e.isFolder()) toggleSelection(e.book.id);
            }
        });
        findViewById(R.id.open).setOnClickListener(v -> {
            if (selectionMode) exitSelection(); else addMenu(v);
        });
        findViewById(R.id.emptyAction).setOnClickListener(v -> pickFile());
        findViewById(R.id.emptyFolder).setOnClickListener(v -> pickFolder());
        findViewById(R.id.layoutToggle).setOnClickListener(v -> {
            prefs.put("compactLibrary", !prefs.b("compactLibrary", true));
            updateLayout();
        });
        findViewById(R.id.menu).setOnClickListener(this::menu);
        findViewById(R.id.filter).setOnClickListener(v -> toggleFilter());
        continueCard.setOnClickListener(v -> openContinue());
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void afterTextChanged(Editable s) { filter(); }
        });
        buildShelf();
    }

    @Override protected void onResume() {
        super.onResume();
        if (prefs.appTheme() != themeApplied) {
            recreate();
            return;
        }
        reload();
        Scan request = pendingScan;
        pendingScan = null;
        if (!readerReturned || request != null) scan(request == null ? Scan.AUTO : request);
        readerReturned = false;
    }

    @Override protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            Compat.V33.unregisterBack(this, backCallback);
            backCallback = null;
        }
        bg.shutdown();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        View root = findViewById(R.id.root);
        boolean night = isNight();
        if (Build.VERSION.SDK_INT >= 30) {
            Compat.V30.edgeToEdge(getWindow(), !night);
        } else {
            int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!night && Build.VERSION.SDK_INT >= 23) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (!night && Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(f);
            // Before Android 6 status bar icons are always white: keep the bar readable.
            if (Build.VERSION.SDK_INT < 23) getWindow().setStatusBarColor(0x55000000);
            if (Build.VERSION.SDK_INT < 26) getWindow().setNavigationBarColor(0x55000000);
        }
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int t, b, l, r;
            if (Build.VERSION.SDK_INT >= 30) {
                int[] i = new int[4];
                Compat.V30.insets(ins, i, null, true);
                l = i[0]; t = i[1]; r = i[2]; b = i[3];
            } else {
                t = ins.getSystemWindowInsetTop(); b = ins.getSystemWindowInsetBottom();
                l = ins.getSystemWindowInsetLeft(); r = ins.getSystemWindowInsetRight();
            }
            v.setPadding(l, t, r, 0);
            scroller.setPadding(0, 0, 0, b + dp(8));
            return ins;
        });
    }

    private boolean isNight() {
        int t = prefs.appTheme();
        if (t != 0) return t >= 2;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private int dp(float v) { return Chrome.dp(this, v); }

    private void styleLibrary() {
        findViewById(R.id.root).setBackgroundColor(palette.background);
        TextView title = findViewById(R.id.libraryTitle);
        title.setTypeface(Typefaces.medium(this));
        title.setTextColor(palette.text);
        TextView sort = findViewById(R.id.sort);
        sort.setTypeface(Typefaces.medium(this));
        sort.setTextColor(palette.text);
        Chrome.muted(this, findViewById(R.id.librarySubtitle), palette);
        Chrome.muted(this, librarySummary, palette);
        Chrome.icon(this, findViewById(R.id.filter), palette);
        Chrome.icon(this, findViewById(R.id.menu), palette);
        Chrome.icon(this, findViewById(R.id.layoutToggle), palette);
        ImageButton folderBack = findViewById(R.id.folderBack);
        Chrome.icon(this, folderBack, palette);
        folderBack.setOnClickListener(v -> exitFolder());
        folderTitle.setTypeface(Typefaces.medium(this));
        folderTitle.setTextColor(palette.text);
        board.setNight(palette.night);
        updateLayout();
        ImageButton add = findViewById(R.id.open);
        Chrome.icon(this, add, palette);
        add.setImageTintList(ColorStateList.valueOf(palette.accent));
        query.setTypeface(Typefaces.body(this));
        query.setTextColor(palette.text);
        query.setHintTextColor(palette.muted);
        query.setBackground(Chrome.rounded(this, palette.surfaceAlt, 14));
        query.setPadding(dp(16), dp(8), dp(16), dp(8));

        View warning = findViewById(R.id.folderWarning);
        warning.setBackground(Chrome.rounded(this, palette.accentSoft, 10));
        TextView access = findViewById(R.id.folderAccess);
        Chrome.body(this, access, palette);
        access.setOnClickListener(v -> pickFolder());
        ImageButton dismiss = findViewById(R.id.dismissWarning);
        Chrome.icon(this, dismiss, palette);
        dismiss.setOnClickListener(v -> {
            dismissedFolders = (String) warning.getTag();
            warning.setVisibility(View.GONE);
        });

        continueCard.setBackground(Chrome.rounded(this, palette.accentSoft, 12));
        continueTitle.setTypeface(Typefaces.medium(this));
        continueTitle.setTextColor(palette.text);
        Chrome.muted(this, continueAuthor, palette);
        continuePercent.setTypeface(Typefaces.medium(this));
        continuePercent.setTextColor(palette.accent);
        TextView eyebrow = findViewById(R.id.continueEyebrow);
        eyebrow.setTypeface(Typefaces.medium(this));
        eyebrow.setTextColor(palette.accent);

        emptyTitle.setTypeface(Typefaces.medium(this));
        emptyTitle.setTextColor(palette.text);
        Chrome.muted(this, empty, palette);
        Chrome.chip(this, findViewById(R.id.emptyAction), palette, true);
        Chrome.chip(this, findViewById(R.id.emptyFolder), palette, false);
    }

    private void updateLayout() {
        boolean compact = prefs.b("compactLibrary", true);
        board.setCompact(compact);
        board.setSizeStep(prefs.i("coverSize", 1) - 1);
        ImageButton toggle = findViewById(R.id.layoutToggle);
        toggle.setImageResource(compact ? R.drawable.ic_grid : R.drawable.ic_toc);
        toggle.setContentDescription(getString(compact ? R.string.grid_view : R.string.compact_view));
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, palette.night ? R.style.AppTheme_Dialog_Atelier : R.style.AppTheme_Dialog_Paper);
    }

    // ---- list -------------------------------------------------------------------------------------

    private void reload() {
        all = library.all();
        updateContinue();
        int sort = Shelf.sort(prefs.shelfSort());
        if (sort != Shelf.SORT_RECENT) {
            java.util.Collections.sort(all, (a, b) -> Shelf.compare(sort, a.title, a.author, a.opened, a.progress,
                    b.title, b.author, b.opened, b.progress));
        }
        TextView sorting = findViewById(R.id.sort);
        sorting.setText(SORTS[sort]);
        sorting.setContentDescription(getString(R.string.sort_by, sorting.getText()));
        filter();
    }

    private void updateContinue() {
        continueBook = null;
        for (Library.Book b : all) {
            if (b.opened > 0 && b.uri != null && b.progress < Shelf.FINISHED
                    && (continueBook == null || b.opened > continueBook.opened))
                continueBook = b;
        }
        if (continueBook == null) {
            continueId = null;
            return;
        }
        continueId = continueBook.coverKey();
        continueTitle.setText(continueBook.title == null ? "?" : continueBook.title);
        String author = continueBook.author == null || continueBook.author.isEmpty() ? continueBook.format : continueBook.author;
        continueAuthor.setText(author == null || author.isEmpty() ? getString(R.string.unknown_author) : author);
        int percent = Math.round(Math.max(0, Math.min(1, continueBook.progress)) * 100);
        continuePercent.setText(percent + "%");
        continuePercent.setContentDescription(getString(R.string.reading_progress, percent));
        continueCover.setVisibility(View.GONE);
        Bitmap cover = Covers.cached(continueId);
        if (cover != null) showContinueCover(cover);
        else Covers.load(this, continueBook, (id, loaded) -> runOnUiThread(() -> {
            if (!isDestroyed() && id.equals(continueId) && loaded != null) showContinueCover(loaded);
        }));
    }

    private void showContinueCover(Bitmap cover) {
        continueCover.setVisibility(View.VISIBLE);
        continueCover.setImageBitmap(cover);
    }

    private void openContinue() {
        if (continueBook != null && continueBook.uri != null)
            openBook(continueBook);
    }

    private void filter() {
        String q = query.getVisibility() == View.VISIBLE ? query.getText().toString().trim().toLowerCase(Locale.getDefault()) : "";
        String collection = prefs.s("shelfCollection", "");
        int mode = Shelf.filter(prefs.shelfFilter());
        List<Library.Book> matched = new ArrayList<>();
        for (Library.Book b : all) {
            if (!Shelf.visible(mode, b.opened, b.progress, b.favorite)) continue;
            if (!collection.isEmpty() && !b.inCollection(collection)) continue;
            if (q.isEmpty() || (b.title != null && b.title.toLowerCase(Locale.getDefault()).contains(q))
                    || (b.author != null && b.author.toLowerCase(Locale.getDefault()).contains(q))) matched.add(b);
        }
        List<Library.Book> displayBooks = matched;
        if (!prefs.b("groupFolders", true) && activeFolder != null) {
            activeFolder = activeFolderName = null;
            updateBack();
        }
        if (activeFolder != null) {
            List<Library.Book> inFolder = new ArrayList<>();
            for (Library.Book b : matched) {
                String[] sf = Shelf.subfolder(b.uri);
                if (sf != null && activeFolder.equals(sf[0])) inFolder.add(b);
            }
            if (inFolder.isEmpty()) {
                activeFolder = activeFolderName = null;
                updateBack();
            } else {
                displayBooks = inFolder;
            }
        }
        folderBar.setVisibility(activeFolder != null ? View.VISIBLE : View.GONE);
        if (activeFolderName != null) folderTitle.setText(activeFolderName);

        shown.clear();
        visibleBookCount = displayBooks.size();
        boolean group = prefs.b("groupFolders", true) && activeFolder == null && q.isEmpty() && !selectionMode;
        if (group) {
            java.util.Map<String, List<Library.Book>> groups = new java.util.LinkedHashMap<>();
            java.util.Map<String, String> names = new java.util.HashMap<>();
            for (Library.Book b : displayBooks) {
                if (!b.folder) continue;
                String[] sf = Shelf.subfolder(b.uri);
                if (sf == null) continue;
                List<Library.Book> bucket = groups.get(sf[0]);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    groups.put(sf[0], bucket);
                }
                bucket.add(b);
                names.put(sf[0], sf[1]);
            }
            Set<String> emitted = new HashSet<>();
            for (Library.Book b : displayBooks) {
                String[] sf = b.folder ? Shelf.subfolder(b.uri) : null;
                List<Library.Book> list = sf != null ? groups.get(sf[0]) : null;
                if (list != null && list.size() >= 2) {
                    if (emitted.add(sf[0])) {
                        shown.add(new ShelfEntry(sf[0], names.get(sf[0]), list, pickCoverBook(list)));
                    }
                } else {
                    shown.add(new ShelfEntry(b));
                }
            }
        } else {
            for (Library.Book b : displayBooks) shown.add(new ShelfEntry(b));
        }

        List<ShelfBoard.Slot> slots = new ArrayList<>(shown.size());
        for (ShelfEntry e : shown) {
            if (e.isFolder()) {
                float sum = 0f;
                for (Library.Book b : e.items) sum += b.opened > 0 ? b.progress : 0f;
                String sub = getResources().getQuantityString(R.plurals.books_count, e.items.size(), e.items.size());
                slots.add(new ShelfBoard.Slot(e.slotId(), e.folderName, sub, sum / e.items.size(), true));
            } else {
                Library.Book b = e.book;
                String author = b.author == null || b.author.isEmpty() ? b.format : b.author;
                slots.add(new ShelfBoard.Slot(b.id, b.title, author, b.opened > 0 ? b.progress : 0f));
            }
        }
        board.setMotion(prefs.animations());
        board.setSlots(slots);
        board.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
        boolean noBooks = all.isEmpty();
        if (shown.isEmpty() && !noBooks) empty.setText(R.string.shelf_empty);
        else empty.setText(R.string.empty);
        empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        emptyTitle.setVisibility(noBooks ? View.VISIBLE : View.GONE);
        findViewById(R.id.emptyActions).setVisibility(noBooks ? View.VISIBLE : View.GONE);
        findViewById(R.id.shelfHeader).setVisibility(noBooks ? View.GONE : View.VISIBLE);
        findViewById(R.id.shelf).setVisibility(noBooks ? View.GONE : View.VISIBLE);
        findViewById(R.id.open).setVisibility(noBooks ? View.GONE : View.VISIBLE);
        findViewById(R.id.filter).setVisibility(noBooks && query.getVisibility() != View.VISIBLE ? View.GONE : View.VISIBLE);
        updateSelectionHeader();
    }

    private static Library.Book pickCoverBook(List<Library.Book> list) {
        Library.Book best = null;
        for (Library.Book b : list) {
            if (b.opened > 0 && b.progress < Shelf.FINISHED && (best == null || b.opened > best.opened)) best = b;
        }
        if (best != null) return best;
        best = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            Library.Book b = list.get(i);
            String ta = best.title == null ? "" : best.title, tb = b.title == null ? "" : b.title;
            if (org.recto.reader.util.Natural.cmp(tb, ta) < 0) best = b;
        }
        return best;
    }

    private void openFolder(ShelfEntry e) {
        activeFolder = e.folderKey;
        activeFolderName = e.folderName;
        scroller.scrollTo(0, 0);
        filter();
        updateBack();
    }

    private void exitFolder() {
        if (activeFolder == null) return;
        activeFolder = activeFolderName = null;
        scroller.scrollTo(0, 0);
        filter();
        updateBack();
    }

    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (activeFolder != null) exitFolder();
        else super.onBackPressed();
    }

    private void updateBack() {
        if (Build.VERSION.SDK_INT < 33) return;
        boolean need = activeFolder != null;
        if (need && backCallback == null) {
            backCallback = Compat.V33.registerBack(this, this::exitFolder);
        } else if (!need && backCallback != null) {
            Compat.V33.unregisterBack(this, backCallback);
            backCallback = null;
        }
    }

    private void folderGroupMenu(ShelfEntry group) {
        String[] items = {
                getString(R.string.open),
                getString(R.string.mark_all_read),
                getString(R.string.mark_all_unread),
                getString(R.string.add_to_collection)
        };
        dialog().setTitle(group.folderName).setItems(items, (d, which) -> {
            if (which == 0) {
                openFolder(group);
            } else if (which == 1 || which == 2) {
                long now = System.currentTimeMillis();
                library.edit(() -> {
                    for (Library.Book b : group.items) {
                        b.opened = which == 1 ? now : 0;
                        b.progress = which == 1 ? 1f : 0f;
                    }
                });
                reload();
            } else {
                chooseCollection(group.items);
            }
        }).show();
    }

    private void buildShelf() {
        LinearLayout row = findViewById(R.id.shelfRow);
        row.removeAllViews();
        int filter = Shelf.filter(prefs.shelfFilter());
        if (filter == Shelf.FILTER_ALL && !prefs.s("shelfCollection", "").isEmpty()) filter = -1;
        int[] filterLabels = {R.string.shelf_all, R.string.shelf_new, R.string.shelf_reading, R.string.shelf_finished, R.string.favorites};
        for (int i = 0; i < filterLabels.length; i++) shelfChip(row, filterLabels[i], i == filter, "shelfFilter", i);
        for (String name : collections()) collectionChip(row, name);
    }

    private void shelfChip(LinearLayout row, int label, boolean on, String key, int value) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        row.addView(t, lp);
        Chrome.chip(this, t, palette, on);
        t.setOnClickListener(v -> {
            exitSelection();
            prefs.put(key, value);
            if (value == Shelf.FILTER_ALL) {
                prefs.put("shelfCollection", "");
                activeFolder = activeFolderName = null;
                updateBack();
                if (query.getVisibility() == View.VISIBLE) toggleFilter();
                scroller.scrollTo(0, 0);
            }
            buildShelf();
            filter();
        });
    }

    private void collectionChip(LinearLayout row, String name) {
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        row.addView(t, lp);
        Chrome.chip(this, t, palette, name.equals(prefs.s("shelfCollection", "")));
        t.setOnClickListener(v -> {
            exitSelection();
            String active = prefs.s("shelfCollection", "");
            prefs.put("shelfCollection", name.equals(active) ? "" : name);
            buildShelf();
            filter();
        });
    }

    private void updateSelectionHeader() {
        TextView subtitle = findViewById(R.id.librarySubtitle);
        int count = selectionMode ? selected.size() : visibleBookCount;
        librarySummary.setText(getResources().getQuantityString(
                selectionMode ? R.plurals.selected_count : R.plurals.books_count, count, count));
        findViewById(R.id.open).setContentDescription(getString(selectionMode ? R.string.cancel_selection : R.string.add_books));
        subtitle.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        continueCard.setVisibility(continueBook != null && !selectionMode && activeFolder == null && query.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
        findViewById(R.id.open).setRotation(selectionMode ? 45 : 0);
        board.setSelection(selected, selectionMode);
    }

    private void toggleFilter() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (query.getVisibility() == View.VISIBLE) {
            query.setVisibility(View.GONE);
            query.setText("");
            if (imm != null) imm.hideSoftInputFromWindow(query.getWindowToken(), 0);
        } else {
            query.setVisibility(View.VISIBLE);
            query.requestFocus();
            if (imm != null) imm.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
            scroller.scrollTo(0, 0);
            updateSelectionHeader();
        }
    }

    // ---- opening ----------------------------------------------------------------------------------

    private void addMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, REQ_OPEN, 0, R.string.open_file);
        menu.getMenu().add(0, REQ_FOLDER, 1, R.string.add_folder);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == REQ_OPEN) pickFile();
            else pickFolder();
            return true;
        });
        menu.show();
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_OPEN);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void pickFolder() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == REQ_READER) {
            readerReturned = result == RESULT_OK;
            return;
        }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_EXPORT || req == REQ_IMPORT) {
            transferBackup(uri, req == REQ_EXPORT);
            return;
        }
        if (req == REQ_COVER) {
            storeCustomCover(uri);
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        if (req == REQ_OPEN) {
            startReader(uri);
        } else if (req == REQ_FOLDER) {
            Set<String> f = folders();
            f.add(uri.toString());
            prefs.put("folders", join(f));
            pendingScan = Scan.RESCAN;
        }
    }

    private void openBook(Library.Book b) {
        if (b.uri != null) startReader(Uri.parse(b.uri));
    }

    private void startReader(Uri uri) {
        startActivityForResult(new Intent(this, ReaderActivity.class).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), REQ_READER);
    }

    private void bookMenu(Library.Book b) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(20), dp(24), dp(4));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap bitmap = Covers.cached(b.coverKey());
        if (bitmap != null) cover.setImageBitmap(bitmap);
        else cover.setVisibility(View.GONE);
        LinearLayout.LayoutParams coverParams = new LinearLayout.LayoutParams(dp(96), dp(144));
        coverParams.gravity = Gravity.CENTER_HORIZONTAL;
        coverParams.bottomMargin = dp(20);
        box.addView(cover, coverParams);

        TextView title = new TextView(this);
        title.setText(b.title == null ? "?" : b.title);
        title.setTypeface(Typefaces.display(this));
        title.setTextColor(palette.text);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(title);
        TextView author = new TextView(this);
        author.setText(b.author == null || b.author.isEmpty() ? getString(R.string.unknown_author) : b.author);
        author.setGravity(Gravity.CENTER_HORIZONTAL);
        author.setTextSize(15);
        author.setPadding(0, dp(4), 0, dp(12));
        Chrome.muted(this, author, palette);
        box.addView(author);

        StringBuilder meta = new StringBuilder();
        if (b.format != null && !b.format.isEmpty()) meta.append(b.format);
        if (b.size > 0) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(Formatter.formatShortFileSize(this, b.size));
        }
        if (b.pages > 0) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(getString(R.string.info_pages)).append(": ").append(b.pages);
        }
        if (b.opened > 0) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(Math.round(b.progress * 100)).append('%');
        }
        TextView details = new TextView(this);
        details.setText(meta.toString());
        details.setGravity(Gravity.CENTER_HORIZONTAL);
        details.setTextSize(13);
        Chrome.muted(this, details, palette);
        box.addView(details);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(16), 0, dp(4));
        TextView favorite = new TextView(this), organise = new TextView(this);
        favorite.setText(b.favorite ? R.string.favorite_remove : R.string.favorite_add);
        organise.setText(R.string.collections);
        favorite.setTextSize(13);
        organise.setTextSize(13);
        Chrome.chip(this, favorite, palette, b.favorite);
        Chrome.chip(this, organise, palette, false);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        actionParams.setMarginEnd(dp(6));
        actions.addView(favorite, actionParams);
        actions.addView(organise, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(actions);
        if (b.uri != null) {
            String path = Uri.decode(Uri.parse(b.uri).getLastPathSegment());
            TextView file = new TextView(this);
            file.setText(getString(R.string.info_file) + ": " + (path == null ? b.uri : path));
            file.setTextSize(11);
            file.setMaxLines(3);
            file.setPadding(0, dp(8), 0, 0);
            Chrome.muted(this, file, palette);
            box.addView(file);
        }

        LinearLayout metadataActions = new LinearLayout(this);
        metadataActions.setOrientation(LinearLayout.HORIZONTAL);
        TextView editMetadata = new TextView(this), coverButton = new TextView(this);
        editMetadata.setText(R.string.edit_metadata);
        coverButton.setText(R.string.cover_options);
        editMetadata.setTextSize(13);
        coverButton.setTextSize(13);
        Chrome.chip(this, editMetadata, palette, false);
        Chrome.chip(this, coverButton, palette, false);
        LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        editParams.setMarginEnd(dp(6));
        metadataActions.addView(editMetadata, editParams);
        metadataActions.addView(coverButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(metadataActions);

        TextView state = new TextView(this);
        state.setText(R.string.reading_state);
        Chrome.chip(this, state, palette, false);
        box.addView(state);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog bookDialog = dialog().setView(scroll)
                .setPositiveButton(R.string.open, (d, w) -> openBook(b))
                .setNeutralButton(R.string.remove, (d, w) -> {
                    removeBook(b);
                    reload();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        state.setOnClickListener(v -> {
            bookDialog.dismiss();
            readingState(java.util.Collections.singletonList(b));
        });
        favorite.setOnClickListener(v -> {
            library.edit(() -> b.favorite = !b.favorite);
            bookDialog.dismiss();
            reload();
        });
        organise.setOnClickListener(v -> {
            bookDialog.dismiss();
            chooseCollection(java.util.Collections.singletonList(b));
        });
        editMetadata.setOnClickListener(v -> {
            bookDialog.dismiss();
            editMetadata(b);
        });
        coverButton.setOnClickListener(v -> {
            bookDialog.dismiss();
            coverOptions(b);
        });
    }

    private void editMetadata(Library.Book b) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText title = new EditText(this), author = new EditText(this);
        title.setHint(R.string.info_title);
        author.setHint(R.string.info_author);
        title.setSingleLine(true);
        author.setSingleLine(true);
        title.setText(b.title);
        author.setText(b.author);
        box.addView(title);
        box.addView(author);
        dialog().setTitle(R.string.edit_metadata).setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String newTitle = title.getText().toString().trim();
                    String newAuthor = author.getText().toString().trim();
                    library.edit(() -> {
                        if (!newTitle.isEmpty()) b.title = newTitle;
                        b.author = newAuthor;
                        b.metadataEdited = true;
                    }, getString(R.string.metadata_saved));
                    reload();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void coverOptions(Library.Book b) {
        String[] items = {getString(R.string.choose_cover), getString(R.string.regenerate_cover)};
        dialog().setTitle(R.string.cover_options).setItems(items, (d, which) -> {
            if (which == 0) pickCover(b.coverKey());
            else {
                Covers.forget(this, b.coverKey());
                reload();
            }
        }).show();
    }

    private void pickCover(String id) {
        coverBookId = id;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, REQ_COVER);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void storeCustomCover(Uri uri) {
        final String id = coverBookId;
        if (id == null) return;
        bg.execute(() -> {
            boolean ok = false;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                ok = in != null && Covers.importImage(this, id, in);
            } catch (Exception ignored) {}
            final boolean saved = ok;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                coverBookId = null;
                Toast.makeText(this, saved ? R.string.cover_updated : R.string.cover_update_failed, Toast.LENGTH_SHORT).show();
                if (saved) reload();
            });
        });
    }

    private void removeBook(Library.Book b) {
        library.remove(b);
        if (b.hidden) return;
        Covers.forget(this, b.coverKey());
        String uri = b.uri;
        if (uri == null) return;
        for (String f : folders()) if (uri.startsWith(f)) return; // still covered by a folder grant
        try {
            getContentResolver().releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
    }

    // ---- folders ---------------------------------------------------------------------------------

    private Set<String> folders() {
        Set<String> s = new LinkedHashSet<>();
        for (String f : prefs.s("folders", "").split("\n")) if (!f.isEmpty()) s.add(f);
        return s;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pullX = e.getX();
            pullY = e.getY();
            pulling = !selectionMode && !refreshing && query.getVisibility() != View.VISIBLE
                    && scroller.getScrollY() == 0 && pullY >= scroller.getY() && !prefs.s("folders", "").isEmpty();
        } else if (pulling) {
            float dy = e.getY() - pullY;
            if (action == MotionEvent.ACTION_CANCEL || e.getPointerCount() > 1 || dy < -dp(8)
                    || Math.abs(e.getX() - pullX) > Math.max(dp(20), dy)) pulling = false;
            else if (action == MotionEvent.ACTION_UP && dy >= dp(88) && scroller.getScrollY() == 0) {
                pulling = false;
                e.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(e);
                e.setAction(action);
                scan(Scan.RESCAN);
                return true;
            }
        }
        return super.dispatchTouchEvent(e);
    }

    private void scan(Scan request) {
        final Set<String> roots = folders();
        if (roots.isEmpty()) {
            showFolderWarning(java.util.Collections.emptySet());
            return;
        }
        if (refreshing) {
            if (pendingScan == null || request.ordinal() > pendingScan.ordinal()) pendingScan = request;
            return;
        }
        refreshing = true;
        // Earlier libraries did not record the containing directory.
        boolean indexParents = false;
        if (firstScan) {
            firstScan = false;
            for (Library.Book b : all) if (b.parent == null && roots.contains(Library.treeRoot(b))) {
                indexParents = true;
                break;
            }
        }
        boolean deep = request == Scan.DEEP || indexParents;
        if (request != Scan.AUTO) Toast.makeText(this, R.string.scanning, Toast.LENGTH_SHORT).show();
        bg.execute(() -> {
            List<Library.Book> found = new ArrayList<>();
            // Keep entries under revoked grants, unmounted cards and incomplete listings.
            Set<String> complete = new HashSet<>(), unreadable = new LinkedHashSet<>();
            for (String f : roots) {
                Uri tree = Uri.parse(f);
                try {
                    if (walk(tree, deep, found, complete, unreadable)) complete.add(f);
                } catch (Exception e) {
                    unreadable.add(f);
                }
            }
            runOnUiThread(() -> {
                refreshing = false;
                if (isDestroyed()) return;
                Scan pending = pendingScan;
                pendingScan = null;
                if (!roots.equals(folders())) {
                    scan(pending == null ? Scan.AUTO : pending);
                    return;
                }
                showFolderWarning(unreadable);
                Library.ScanResult result = library.applyScan(getApplicationContext(), found, complete);
                if (result.changed) reload();
                if (pending != null) scan(pending);
                String message = null;
                if (result.added > 0 || request != Scan.AUTO)
                    message = getString(R.string.scan_result, result.found, result.added);
                if (result.moved > 0 && result.added == 0)
                    message = getResources().getQuantityString(R.plurals.moved_count, result.moved, result.moved);
                if (message != null && visibleBookCount < all.size()) message += " " + getString(R.string.scan_filtered);
                if (request != Scan.AUTO && !complete.containsAll(roots))
                    message = getString(unreadable.isEmpty() ? R.string.scan_partial : R.string.scan_unreadable);
                if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            });
        });
    }

    private void showFolderWarning(Set<String> unreadable) {
        View warning = findViewById(R.id.folderWarning);
        String key = join(unreadable);
        if (unreadable.isEmpty()) dismissedFolders = null;
        warning.setTag(key);
        if (unreadable.isEmpty() || key.equals(dismissedFolders)) {
            warning.setVisibility(View.GONE);
            return;
        }
        List<String> names = new ArrayList<>();
        for (String root : unreadable) names.add(Uri.parse(root).getLastPathSegment());
        TextView access = findViewById(R.id.folderAccess);
        access.setText(getString(R.string.folder_access, android.text.TextUtils.join(", ", names)));
        warning.setVisibility(View.VISIBLE);
    }

    /** A partial listing can add books, but cannot prove that any are gone. */
    private boolean walk(Uri tree, boolean deep, List<Library.Book> out, Set<String> complete, Set<String> unreadable) {
        Set<String> visited = new HashSet<>();
        List<String> level = java.util.Collections.singletonList(DocumentsContract.getTreeDocumentId(tree));
        for (int depth = 0; !level.isEmpty(); depth++) {
            if (!deep && depth > 10) return false;
            List<String> next = new ArrayList<>();
            for (String id : level) {
                if (isDestroyed()) return false;
                if (!visited.add(id)) continue;
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
                if (listFolder(tree, children, next, out)) complete.add(children.toString());
                else unreadable.add(tree.toString());
            }
            level = next;
        }
        return !unreadable.contains(tree.toString());
    }

    private boolean listFolder(Uri tree, Uri children, List<String> dirs, List<Library.Book> out) {
        try (Cursor c = getContentResolver().query(children, null, null, null, null)) {
            if (c == null) return false;
            int idCol = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameCol = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int typeCol = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int sizeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            int timeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
            long now = System.currentTimeMillis();
            while (c.moveToNext()) {
                String id = c.getString(idCol), name = c.getString(nameCol), mime = c.getString(typeCol);
                if (name == null || name.startsWith(".")) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    dirs.add(id);
                } else if (Opener.supportedName(name)) {
                    long size = sizeCol < 0 || c.isNull(sizeCol) ? 0 : c.getLong(sizeCol);
                    Library.Book b = new Library.Book();
                    b.id = Library.idFor(name, size);
                    b.parent = children.toString();
                    b.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                    b.title = Text.baseName(name);
                    String ext = name.toLowerCase(Locale.ROOT).endsWith(".fb2.zip") ? "fb2" : Text.ext(name);
                    b.format = ext.toUpperCase(Locale.ROOT);
                    b.size = size;
                    if (timeCol >= 0 && !c.isNull(timeCol)) b.modified = c.getLong(timeCol);
                    b.added = now;
                    b.folder = true;
                    out.add(b);
                }
            }
            Bundle extras = c.getExtras();
            if (extras != null && (extras.getBoolean(DocumentsContract.EXTRA_LOADING)
                    || extras.getString(DocumentsContract.EXTRA_ERROR) != null)) return false;
        } catch (Exception e) {
            return false;
        }
        return true;
    }

    private void manageFolders() {
        final List<String> f = new ArrayList<>(folders());
        String[] names = new String[f.size()];
        for (int i = 0; i < names.length; i++) {
            String path = Uri.decode(Uri.parse(f.get(i)).getLastPathSegment());
            names[i] = path != null ? path : f.get(i);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(R.string.folders)
                .setPositiveButton(R.string.add_folder, (d, w) -> pickFolder())
                .setNeutralButton(R.string.rescan, (d, w) -> scan(Scan.RESCAN))
                .setNegativeButton(android.R.string.cancel, null);
        if (f.isEmpty()) b.setMessage(R.string.no_folders);
        else b.setItems(names, (d, which) -> new AlertDialog.Builder(this).setTitle(names[which])
                .setMessage(R.string.remove_folder_q)
                .setPositiveButton(R.string.remove, (d2, w2) -> {
                    String uri = f.remove(which);
                    prefs.put("folders", join(f));
                    try {
                        getContentResolver().releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {}
                    library.applyScan(getApplicationContext(), java.util.Collections.emptyList(), java.util.Collections.singleton(uri));
                    scan(Scan.AUTO);
                    reload();
                })
                .setNegativeButton(android.R.string.cancel, null).show());
        b.show();
    }

    // ---- menu, settings, about ------------------------------------------------------------------

    private void sortMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        for (int i = 0; i < SORTS.length; i++) menu.getMenu().add(0, i, i, SORTS[i]);
        menu.getMenu().setGroupCheckable(0, true, true);
        menu.getMenu().getItem(Shelf.sort(prefs.shelfSort())).setChecked(true);
        menu.setOnMenuItemClickListener(item -> {
            prefs.put("shelfSort", item.getItemId());
            reload();
            scroller.scrollTo(0, 0);
            return true;
        });
        menu.show();
    }

    private void menu(View anchor) {
        if (selectionMode) {
            selectionMenu(anchor);
            return;
        }
        PopupMenu m = new PopupMenu(this, anchor);
        if (!folders().isEmpty()) {
            m.getMenu().add(0, 9, 1, R.string.rescan);
            m.getMenu().add(0, 10, 2, R.string.deep_scan);
        }
        List<Library.Book> hidden = library.list(true);
        if (!hidden.isEmpty()) m.getMenu().add(0, 11, 3, R.string.restore_hidden);
        m.getMenu().add(0, 4, 4, R.string.select_books);
        m.getMenu().add(0, 6, 6, R.string.collections);
        m.getMenu().add(0, 7, 7, R.string.duplicates);
        m.getMenu().add(0, 1, 8, R.string.settings);
        m.getMenu().add(0, 2, 9, R.string.folders);
        m.getMenu().add(0, 8, 10, R.string.backup);
        m.getMenu().add(0, 3, 11, R.string.about);
        m.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            switch (id) {
                case 1: settings(); break;
                case 2: manageFolders(); break;
                case 3: about(); break;
                case 4: startSelection(); break;
                case 6: manageCollections(); break;
                case 7: showDuplicates(); break;
                case 9: scan(Scan.RESCAN); break;
                case 10: scan(Scan.DEEP); break;
                case 11: restoreHidden(hidden); break;
                case 8:
                    dialog().setTitle(R.string.backup)
                            .setItems(new String[]{getString(R.string.export_state), getString(R.string.import_state)},
                                    (d, index) -> pickBackup(index == 0)).show();
                    break;
                default: break;
            }
            return true;
        });
        m.show();
    }

    private void restoreHidden(List<Library.Book> hidden) {
        String[] names = new String[hidden.size()];
        boolean[] restore = new boolean[hidden.size()];
        for (int i = 0; i < hidden.size(); i++) {
            Library.Book book = hidden.get(i);
            String file = book.uri == null ? "" : Uri.parse(book.uri).getLastPathSegment();
            names[i] = (book.title == null ? "?" : book.title) + (file == null || file.isEmpty() ? "" : "\n" + file);
        }
        dialog().setTitle(R.string.restore_hidden)
                .setMultiChoiceItems(names, restore, (d, i, checked) -> restore[i] = checked)
                .setPositiveButton(R.string.restore, (d, w) -> {
                    library.edit(() -> {
                        for (int i = 0; i < restore.length; i++) if (restore[i]) hidden.get(i).hidden = false;
                    });
                    reload();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void pickBackup(boolean export) {
        Intent i = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE).setType("application/json");
        if (export) i.putExtra(Intent.EXTRA_TITLE, "Recto.json");
        try {
            startActivityForResult(i, export ? REQ_EXPORT : REQ_IMPORT);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void transferBackup(Uri uri, boolean export) {
        bg.execute(() -> {
            try {
                if (export) {
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        ReadingBackup.write(out, library.snapshots(), prefs);
                    }
                    runOnUiThread(() -> Toast.makeText(this, R.string.backup_saved, Toast.LENGTH_SHORT).show());
                } else {
                    ReadingBackup backup;
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                        backup = new ReadingBackup(in);
                    }
                    runOnUiThread(() -> {
                        if (isDestroyed() || isFinishing()) return;
                        dialog().setTitle(R.string.import_state).setMessage(R.string.restore_confirm)
                                .setPositiveButton(R.string.import_state, (d, w) -> restoreBackup(backup))
                                .setNegativeButton(android.R.string.cancel, null).show();
                    });
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, R.string.backup_error, Toast.LENGTH_LONG).show());
            }
        });
    }

    private void restoreBackup(ReadingBackup backup) {
        try {
            int restored = library.restore(backup, prefs);
            library.save(getString(R.string.restore_done, restored, Math.max(0, backup.total() - restored)));
            recreate();
        } catch (org.json.JSONException e) {
            Toast.makeText(this, R.string.backup_error, Toast.LENGTH_LONG).show();
        }
    }

    private void showDuplicates() {
        List<List<Library.Book>> groups = LibraryAudit.duplicates(all);
        if (groups.isEmpty()) {
            dialog().setTitle(R.string.duplicates).setMessage(R.string.no_duplicates)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        StringBuilder message = new StringBuilder();
        int limit = Math.min(groups.size(), 10);
        for (int i = 0; i < limit; i++) {
            List<Library.Book> group = groups.get(i);
            if (message.length() > 0) message.append("\n\n");
            message.append(group.get(0).title).append(" · ").append(group.size()).append("×");
            for (Library.Book b : group) {
                message.append('\n').append(b.format == null ? "" : b.format).append(" · ")
                        .append(Formatter.formatShortFileSize(this, b.size));
            }
        }
        if (groups.size() > limit) message.append("\n…");
        dialog().setTitle(R.string.duplicates).setMessage(message.toString())
                .setPositiveButton(android.R.string.ok, null).show();
    }

    private void startSelection() {
        if (shown.isEmpty()) return;
        selectionMode = true;
        selected.clear();
        filter();
    }

    private void toggleSelection(String id) {
        if (!selectionMode) return;
        if (!selected.add(id)) selected.remove(id);
        updateSelectionHeader();
    }

    private void exitSelection() {
        if (!selectionMode) return;
        selectionMode = false;
        selected.clear();
        filter();
    }

    private boolean hasSelection() {
        if (!selected.isEmpty()) return true;
        Toast.makeText(this, R.string.no_selection, Toast.LENGTH_SHORT).show();
        return false;
    }

    private void selectionMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, R.string.add_to_collection);
        m.getMenu().add(0, 2, 1, R.string.favorite_add);
        m.getMenu().add(0, 5, 2, R.string.reading_state);
        m.getMenu().add(0, 3, 2, R.string.remove_selected);
        m.getMenu().add(0, 4, 3, R.string.cancel_selection);
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    if (hasSelection()) {
                        List<Library.Book> targets = new ArrayList<>();
                        for (Library.Book b : all) if (selected.contains(b.id)) targets.add(b);
                        chooseCollection(targets);
                    }
                    break;
                case 2: if (hasSelection()) favoriteSelected(); break;
                case 3: if (hasSelection()) removeSelected(); break;
                case 5:
                    if (hasSelection()) {
                        List<Library.Book> targets = new ArrayList<>();
                        for (Library.Book b : all) if (selected.contains(b.id)) targets.add(b);
                        readingState(targets);
                    }
                    break;
                default: exitSelection();
            }
            return true;
        });
        m.show();
    }

    private void readingState(List<Library.Book> targets) {
        String[] items = {getString(R.string.mark_read), getString(R.string.mark_unread), getString(R.string.reset_progress)};
        dialog().setTitle(R.string.reading_state).setItems(items, (d, which) -> {
            Runnable change = () -> {
                library.edit(() -> {
                    for (Library.Book b : targets) {
                        b.opened = which == 0 ? System.currentTimeMillis() : 0;
                        b.progress = which == 0 ? 1f : 0f;
                        if (which == 2) b.pos = null;
                    }
                });
                exitSelection();
                reload();
            };
            if (which == 2) dialog().setTitle(R.string.reset_progress).setMessage(R.string.reset_confirm)
                    .setPositiveButton(android.R.string.ok, (dlg, w) -> change.run())
                    .setNegativeButton(android.R.string.cancel, null).show();
            else change.run();
        }).show();
    }

    private void favoriteSelected() {
        library.edit(() -> {
            for (Library.Book b : all) if (selected.contains(b.id)) b.favorite = true;
        });
        exitSelection();
        reload();
    }

    private void removeSelected() {
        dialog().setTitle(R.string.remove_selected).setMessage(R.string.remove_selected_q)
                .setPositiveButton(R.string.remove, (d, w) -> {
                    for (Library.Book b : new ArrayList<>(all)) if (selected.contains(b.id)) {
                        removeBook(b);
                    }
                    exitSelection();
                    reload();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    interface NamePick { void pick(String name); }

    private List<String> collections() {
        Set<String> unique = new LinkedHashSet<>();
        for (String name : prefs.s("collections", "").split("\n")) {
            name = name.trim();
            if (!name.isEmpty()) unique.add(name);
        }
        List<String> names = new ArrayList<>(unique);
        java.util.Collections.sort(names, String::compareToIgnoreCase);
        return names;
    }

    private String findCollection(String name) {
        for (String existing : collections()) if (existing.equalsIgnoreCase(name)) return existing;
        return null;
    }

    private void storeCollections(List<String> names) { prefs.put("collections", join(names)); }

    private void collectionDialog(int title, String initial, NamePick done) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.collection_name);
        input.setText(initial);
        input.setSelection(input.getText().length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        dialog().setTitle(title).setView(box).setPositiveButton(android.R.string.ok, (d, w) -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) {
                Toast.makeText(this, R.string.collection_name_required, Toast.LENGTH_SHORT).show();
                return;
            }
            String existing = findCollection(name);
            if (existing != null && !existing.equals(initial)) {
                Toast.makeText(this, R.string.collection_exists, Toast.LENGTH_SHORT).show();
                return;
            }
            if (name.contains("\n")) return;
            done.pick(name);
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void createCollection(NamePick done) {
        collectionDialog(R.string.collection_new, "", name -> {
            List<String> names = collections();
            names.add(name);
            storeCollections(names);
            done.pick(name);
        });
    }

    private void chooseCollection(List<Library.Book> targets) {
        List<String> names = collections();
        if (names.isEmpty()) {
            createCollection(name -> assignCollection(targets, name));
            return;
        }
        String[] items = new String[names.size() + 1];
        for (int i = 0; i < names.size(); i++) items[i] = names.get(i);
        items[names.size()] = getString(R.string.collection_new);
        dialog().setTitle(R.string.add_to_collection).setItems(items, (d, which) -> {
            if (which == names.size()) createCollection(name -> assignCollection(targets, name));
            else assignCollection(targets, names.get(which));
        }).show();
    }

    private void assignCollection(List<Library.Book> targets, String name) {
        library.edit(() -> {
            for (Library.Book b : targets) b.setCollection(name, true);
        });
        exitSelection();
        buildShelf();
        reload();
    }

    private void manageCollections() {
        List<String> names = collections();
        AlertDialog.Builder b = dialog().setTitle(R.string.collections)
                .setPositiveButton(R.string.collection_new, (d, w) -> createCollection(name -> {
                    buildShelf();
                    filter();
                })).setNegativeButton(android.R.string.cancel, null);
        if (names.isEmpty()) {
            b.setMessage(R.string.collection_empty);
        } else {
            String[] items = names.toArray(new String[0]);
            b.setItems(items, (d, which) -> collectionOptions(names.get(which)));
        }
        b.show();
    }

    private void collectionOptions(String name) {
        String[] items = {getString(R.string.open), getString(R.string.rename), getString(R.string.delete)};
        dialog().setTitle(name).setItems(items, (d, which) -> {
            if (which == 0) {
                prefs.put("shelfCollection", name);
                buildShelf();
                filter();
            } else if (which == 1) renameCollection(name);
            else confirmDeleteCollection(name);
        }).show();
    }

    private void renameCollection(String old) {
        collectionDialog(R.string.rename, old, name -> {
            library.edit(() -> {
                for (Library.Book b : library.records()) if (b.inCollection(old)) {
                    b.setCollection(old, false);
                    b.setCollection(name, true);
                }
            });
            List<String> names = collections();
            names.remove(old);
            names.add(name);
            storeCollections(names);
            if (old.equals(prefs.s("shelfCollection", ""))) prefs.put("shelfCollection", name);
            buildShelf();
            reload();
        });
    }

    private void confirmDeleteCollection(String name) {
        dialog().setTitle(name).setMessage(R.string.collection_delete_q)
                .setPositiveButton(R.string.delete, (d, w) -> {
                    library.edit(() -> {
                        for (Library.Book b : library.records()) if (b.inCollection(name)) b.setCollection(name, false);
                    });
                    List<String> names = collections();
                    names.remove(name);
                    storeCollections(names);
                    if (name.equals(prefs.s("shelfCollection", ""))) prefs.put("shelfCollection", "");
                    buildShelf();
                    reload();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void settings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), dp(8));
        settingChoices(box, R.string.app_theme, "appTheme", 0,
                R.string.theme_system, R.string.theme_light, R.string.theme_dark, R.string.theme_black);
        settingChoices(box, R.string.cover_size, "coverSize", 1,
                R.string.size_small, R.string.size_medium, R.string.size_large);
        addSwitch(box, R.string.group_folders, "groupFolders", true);
        addSwitch(box, R.string.edge_light, "edgeLight", false);
        addSwitch(box, R.string.next_volume, "nextVolume", false);
        addSwitch(box, R.string.keep_screen_on, "keepOn", true);
        addSwitch(box, R.string.volume_keys, "volKeys", true);
        addSwitch(box, R.string.tap_zones, "tapZones", true);
        addSwitch(box, R.string.animations, "anim", true);
        addSwitch(box, R.string.fullscreen, "fullscreen", true);
        addSwitch(box, R.string.auto_invert, "autoInvert", true);
        addSwitch(box, R.string.low_memory, "lowMem", false);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        dialog().setTitle(R.string.settings).setView(sv)
                .setPositiveButton(android.R.string.ok, null).setOnDismissListener(d -> {
                    if (prefs.appTheme() != themeApplied) recreate();
                    else {
                        updateLayout();
                        filter();
                    }
                }).show();
    }

    private void settingChoices(LinearLayout box, int label, String key, int def, int... labels) {
        TextView heading = new TextView(this);
        heading.setText(label);
        heading.setTextSize(13);
        heading.setTypeface(Typefaces.medium(this));
        heading.setTextColor(palette.text);
        heading.setPadding(0, dp(8), 0, dp(8));
        box.addView(heading);
        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
        LinearLayout row = new LinearLayout(this);
        scroll.addView(row);
        box.addView(scroll);
        for (int i = 0; i < labels.length; i++) {
            TextView t = new TextView(this);
            t.setText(labels[i]);
            t.setTextSize(13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginEnd(dp(6));
            row.addView(t, lp);
            final int idx = i;
            t.setOnClickListener(v -> {
                prefs.put(key, idx);
                for (int k = 0; k < row.getChildCount(); k++) Chrome.chip(this, (TextView) row.getChildAt(k), palette, k == idx);
            });
            Chrome.chip(this, t, palette, i == prefs.i(key, def));
        }
    }

    private void addSwitch(LinearLayout box, int label, String key, boolean def) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(15);
        s.setTypeface(Typefaces.body(this));
        s.setTextColor(palette.text);
        s.setMinHeight(dp(48));
        s.setChecked(prefs.b(key, def));
        s.setPadding(0, dp(8), 0, dp(8));
        s.setOnCheckedChangeListener((b, v) -> prefs.put(key, v));
        box.addView(s);
    }

    private void about() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        dialog().setTitle(getString(R.string.app_name) + " " + version)
                .setMessage(R.string.about_text).setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.licenses, (d, w) -> showLicenses()).show();
    }

    private void showLicenses() {
        TextView tv = new TextView(this);
        Chrome.body(this, tv, palette);
        tv.setTextSize(12);
        tv.setTextIsSelectable(true);
        int pad = dp(16);
        tv.setPadding(pad, pad, pad, pad);
        try (InputStream in = getAssets().open("third_party_notices.txt")) {
            tv.setText(new String(Text.readAll(in, 1 << 20), StandardCharsets.UTF_8));
        } catch (Exception e) {
            tv.setText(R.string.err_corrupt);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        dialog().setTitle(R.string.licenses).setView(sv).setPositiveButton(android.R.string.ok, null).show();
    }

    private static String join(Iterable<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }
}
