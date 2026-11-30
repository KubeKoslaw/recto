package org.recto.reader;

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
import android.graphics.Rect;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.util.TypedValue;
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
import android.widget.ProgressBar;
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
    private static final int REQ_OPEN = 1, REQ_FOLDER = 2, REQ_COVER = 3;
    private static boolean scannedThisRun;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private Prefs prefs;
    private Library library;
    private Palette palette;
    private ScrollView scroller;
    private ShelfBoard board;
    private TextView empty, emptyTitle, librarySummary;
    private TextView continueTitle, continueAuthor, continuePercent;
    private ImageView continueCover;
    private ProgressBar continueProgress;
    private View continueCard;
    private Library.Book continueBook;
    private String continueId, coverBookId;
    private EditText query;
    private List<Library.Book> all = new ArrayList<>();
    private final List<Library.Book> shown = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private boolean selectionMode;
    private Rect menuBounds;
    private int themeApplied;

    @Override protected void onCreate(Bundle state) {
        prefs = new Prefs(this);
        themeApplied = prefs.appTheme();
        if (themeApplied == 1) setTheme(R.style.AppTheme_Light);
        else if (themeApplied == 2) setTheme(R.style.AppTheme_Dark);
        super.onCreate(state);
        library = Library.get(this);
        setContentView(R.layout.activity_library);
        palette = new Palette(isNight());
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
        continueProgress = findViewById(R.id.continueProgress);
        query = findViewById(R.id.query);
        styleLibrary();
        board.setPick(new ShelfBoard.Pick() {
            @Override public void open(int index, Rect screen) { openBook(shown.get(index), screen); }

            @Override public void menu(int index, Rect screen) {
                menuBounds = screen;
                bookMenu(shown.get(index));
            }

            @Override public void cover(int index, String id) {
                if (index < 0 || index >= shown.size()) return;
                Library.Book b = shown.get(index);
                if (!id.equals(b.id)) return;
                Bitmap cached = Covers.cached(id);
                if (cached != null) {
                    board.setCover(id, cached);
                    return;
                }
                Covers.load(LibraryActivity.this, b, (loadedId, loaded) -> runOnUiThread(() -> {
                    if (!isDestroyed()) board.setCover(loadedId, loaded);
                }));
            }

            @Override public void select(int index) {
                if (index < 0 || index >= shown.size()) return;
                toggleSelection(shown.get(index).id);
            }
        });
        findViewById(R.id.open).setOnClickListener(v -> {
            if (selectionMode) exitSelection(); else addMenu(v);
        });
        findViewById(R.id.emptyAction).setOnClickListener(this::addMenu);
        findViewById(R.id.menu).setOnClickListener(this::menu);
        findViewById(R.id.filter).setOnClickListener(v -> toggleFilter());
        continueCard.setOnClickListener(v -> openContinue());
        findViewById(R.id.continueOpen).setOnClickListener(v -> openContinue());
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}

            @Override public void afterTextChanged(Editable s) { filter(); }
        });
        buildShelf();
        if (!scannedThisRun && !folders().isEmpty()) {
            scannedThisRun = true;
            scan();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (prefs.appTheme() != themeApplied) {
            recreate();
            return;
        }
        reload();
    }

    @Override protected void onDestroy() {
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
        View fab = findViewById(R.id.open);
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
            scroller.setPadding(0, 0, 0, b + dp(96));
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) fab.getLayoutParams();
            lp.bottomMargin = b + dp(20);
            fab.setLayoutParams(lp);
            return ins;
        });
    }

    private boolean isNight() {
        int t = prefs.appTheme();
        if (t != 0) return t == 2;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private int dp(float v) { return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())); }

    private void styleLibrary() {
        findViewById(R.id.root).setBackgroundColor(palette.background);
        scroller.setBackgroundColor(palette.background);
        TextView title = findViewById(R.id.libraryTitle);
        title.setTypeface(Typefaces.display(this));
        title.setTextColor(palette.accent);
        TextView heading = findViewById(R.id.libraryHeading);
        heading.setTypeface(Typefaces.display(this));
        heading.setTextColor(palette.text);
        Chrome.muted(this, findViewById(R.id.librarySubtitle), palette);
        Chrome.muted(this, librarySummary, palette);
        Chrome.icon(this, findViewById(R.id.filter), palette);
        Chrome.icon(this, findViewById(R.id.menu), palette);
        ImageButton add = findViewById(R.id.open);
        add.setImageTintList(ColorStateList.valueOf(palette.onAccent));
        add.setBackground(Chrome.rounded(this, palette.accent, 30));
        query.setTypeface(Typefaces.body(this));
        query.setTextColor(palette.text);
        query.setHintTextColor(palette.muted);
        query.setBackground(Chrome.rounded(this, palette.surfaceAlt, 14));
        query.setPadding(dp(16), dp(8), dp(16), dp(8));

        continueCard.setBackground(Chrome.card(this, palette));
        continueTitle.setTypeface(Typefaces.display(this));
        continueTitle.setTextColor(palette.text);
        Chrome.muted(this, continueAuthor, palette);
        Chrome.muted(this, continuePercent, palette);
        TextView eyebrow = findViewById(R.id.continueEyebrow);
        eyebrow.setTypeface(Typefaces.medium(this));
        eyebrow.setTextColor(palette.accent);
        Chrome.chip(this, findViewById(R.id.continueOpen), palette, true);
        continueCover.setBackground(Chrome.rounded(this, palette.accentSoft, 8));
        continueCover.setClipToOutline(true);
        continueProgress.setProgressTintList(ColorStateList.valueOf(palette.accent));
        continueProgress.setProgressBackgroundTintList(ColorStateList.valueOf(palette.outline));

        emptyTitle.setTypeface(Typefaces.display(this));
        emptyTitle.setTextColor(palette.text);
        Chrome.muted(this, empty, palette);
        Chrome.chip(this, findViewById(R.id.emptyAction), palette, true);
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, palette.night ? R.style.AppTheme_Dialog_Atelier : R.style.AppTheme_Dialog_Paper);
    }

    // ---- list -------------------------------------------------------------------------------------

    private void reload() {
        all = library.all();
        updateContinue();
        filter();
    }

    private void updateContinue() {
        continueBook = null;
        for (Library.Book b : all) {
            if (b.opened > 0 && b.uri != null && b.progress < Shelf.FINISHED) {
                continueBook = b;
                break;
            }
        }
        if (continueBook == null) {
            continueId = null;
            continueCard.setVisibility(View.GONE);
            return;
        }
        continueCard.setVisibility(View.VISIBLE);
        continueId = continueBook.id;
        continueTitle.setText(continueBook.title == null ? "?" : continueBook.title);
        String author = continueBook.author == null || continueBook.author.isEmpty() ? continueBook.format : continueBook.author;
        continueAuthor.setText(author == null || author.isEmpty() ? getString(R.string.unknown_author) : author);
        int percent = Math.round(Math.max(0, Math.min(1, continueBook.progress)) * 100);
        continuePercent.setText(percent + "%");
        continueProgress.setProgress(percent * 10);
        continueProgress.setContentDescription(getString(R.string.reading_progress, percent));
        continueCover.setScaleType(ImageView.ScaleType.CENTER);
        continueCover.setPadding(dp(14), dp(20), dp(14), dp(20));
        continueCover.setColorFilter(palette.accent);
        continueCover.setImageResource(R.drawable.ic_book);
        Bitmap cover = Covers.cached(continueBook.id);
        if (cover != null) showContinueCover(cover);
        else Covers.load(this, continueBook, (id, loaded) -> runOnUiThread(() -> {
            if (!isDestroyed() && id.equals(continueId) && loaded != null) showContinueCover(loaded);
        }));
    }

    private void showContinueCover(Bitmap cover) {
        continueCover.setPadding(0, 0, 0, 0);
        continueCover.clearColorFilter();
        continueCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        continueCover.setImageBitmap(cover);
    }

    private void openContinue() {
        if (continueBook != null && continueBook.uri != null)
            startReader(Uri.parse(continueBook.uri), continueBook, null);
    }

    private void filter() {
        String q = query.getVisibility() == View.VISIBLE ? query.getText().toString().trim().toLowerCase(Locale.getDefault()) : "";
        String collection = prefs.s("shelfCollection", "");
        int mode = Shelf.filter(prefs.shelfFilter());
        shown.clear();
        for (Library.Book b : all) {
            if (!Shelf.visible(mode, b.opened, b.progress, b.favorite)) continue;
            if (!collection.isEmpty() && !b.inCollection(collection)) continue;
            if (q.isEmpty() || (b.title != null && b.title.toLowerCase(Locale.getDefault()).contains(q))
                    || (b.author != null && b.author.toLowerCase(Locale.getDefault()).contains(q))) shown.add(b);
        }
        final int sort = Shelf.sort(prefs.shelfSort());
        java.util.Collections.sort(shown, (a, b) -> Shelf.compare(sort, a.title, a.author, a.opened, a.progress,
                b.title, b.author, b.opened, b.progress));
        List<ShelfBoard.Slot> slots = new ArrayList<>();
        for (Library.Book b : shown) {
            String author = b.author == null || b.author.isEmpty() ? b.format : b.author;
            ShelfBoard.Slot slot = new ShelfBoard.Slot(b.id, b.title, author == null ? "" : author, true,
                    b.opened > 0 ? b.progress : 0f, Shelf.spineColor(b.id));
            slot.cover = Covers.cached(b.id);
            slots.add(slot);
        }
        board.setNight(isNight());
        board.setMotion(prefs.animations());
        board.setCompact(prefs.b("compactLibrary", false));
        board.setSlots(slots);
        board.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
        int count = shown.size();
        librarySummary.setText(getResources().getQuantityString(R.plurals.books_count, count, count));
        boolean noBooks = all.isEmpty();
        if (shown.isEmpty() && !noBooks) empty.setText(R.string.shelf_empty);
        else empty.setText(R.string.empty);
        empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        emptyTitle.setVisibility(noBooks ? View.VISIBLE : View.GONE);
        findViewById(R.id.emptyAction).setVisibility(noBooks ? View.VISIBLE : View.GONE);
        updateSelectionHeader();
    }

    private void buildShelf() {
        LinearLayout row = findViewById(R.id.shelfRow);
        row.removeAllViews();
        int filter = Shelf.filter(prefs.shelfFilter());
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
        chip(t, on);
        t.setOnClickListener(v -> {
            exitSelection();
            prefs.put(key, value);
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
        chip(t, name.equals(prefs.s("shelfCollection", "")));
        t.setOnClickListener(v -> {
            exitSelection();
            String active = prefs.s("shelfCollection", "");
            prefs.put("shelfCollection", name.equals(active) ? "" : name);
            buildShelf();
            filter();
        });
    }

    private void updateSelectionHeader() {
        TextView heading = findViewById(R.id.libraryHeading);
        TextView subtitle = findViewById(R.id.librarySubtitle);
        if (selectionMode) {
            int count = selected.size();
            heading.setText(getResources().getQuantityString(R.plurals.selected_count, count, count));
            subtitle.setText(R.string.selection_hint);
            findViewById(R.id.open).setContentDescription(getString(R.string.cancel_selection));
        } else {
            heading.setText(R.string.library_heading);
            subtitle.setText(R.string.library_tagline);
            findViewById(R.id.open).setContentDescription(getString(R.string.add_books));
        }
        board.setSelection(selected, selectionMode);
    }

    private void toggleFilter() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (query.getVisibility() == View.VISIBLE) {
            query.setText("");
            query.setVisibility(View.GONE);
            if (imm != null) imm.hideSoftInputFromWindow(query.getWindowToken(), 0);
        } else {
            query.setVisibility(View.VISIBLE);
            query.requestFocus();
            if (imm != null) imm.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
        }
        filter();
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
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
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
            scan();
        }
    }

    private void openBook(Library.Book b) { openBook(b, menuBounds); }

    private void openBook(Library.Book b, Rect bounds) {
        if (b.uri == null) return;
        startReader(Uri.parse(b.uri), b, bounds);
    }

    private void startReader(Uri uri) { startReader(uri, null, null); }

    private void startReader(Uri uri, Library.Book b, Rect bounds) {
        Intent i = new Intent(this, ReaderActivity.class);
        i.setData(uri);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (prefs.animations() && b != null && bounds != null && bounds.width() > 0) {
            i.putExtra("recto.l", bounds.left);
            i.putExtra("recto.t", bounds.top);
            i.putExtra("recto.r", bounds.right);
            i.putExtra("recto.b", bounds.bottom);
            i.putExtra("recto.face", Shelf.face(b.format, b.comic));
            i.putExtra("recto.title", b.title == null ? "" : b.title);
            i.putExtra("recto.color", Shelf.spineColor(b.id));
            i.putExtra("recto.progress", b.opened > 0 ? b.progress : 0f);
            i.putExtra("recto.id", b.id);
            startActivity(i);
            overridePendingTransition(0, 0);
        } else {
            startActivity(i);
        }
    }

    private void bookMenu(Library.Book b) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(20), dp(24), dp(4));
        ImageView cover = new ImageView(this);
        cover.setBackground(Chrome.rounded(this, palette.accentSoft, 8));
        cover.setClipToOutline(true);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap bitmap = Shelf.face(b.format, b.comic) ? Covers.cached(b.id) : null;
        if (bitmap != null) cover.setImageBitmap(bitmap);
        else cover.setImageResource(R.drawable.ic_book);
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

        AlertDialog bookDialog = dialog().setView(box)
                .setPositiveButton(R.string.open, (d, w) -> openBook(b, null))
                .setNeutralButton(R.string.remove, (d, w) -> {
                    library.remove(b.id);
                    Covers.forget(this, b.id);
                    releaseIfUnused(b.uri);
                    reload();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        favorite.setOnClickListener(v -> {
            b.favorite = !b.favorite;
            library.put(b);
            bookDialog.dismiss();
            reload();
        });
        organise.setOnClickListener(v -> {
            bookDialog.dismiss();
            selected.clear();
            selected.add(b.id);
            selectionMode = true;
            updateSelectionHeader();
            chooseCollection();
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
                    if (!newTitle.isEmpty()) b.title = newTitle;
                    b.author = author.getText().toString().trim();
                    b.metadataEdited = true;
                    library.put(b);
                    reload();
                    Toast.makeText(this, R.string.metadata_saved, Toast.LENGTH_SHORT).show();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void coverOptions(Library.Book b) {
        String[] items = {getString(R.string.choose_cover), getString(R.string.regenerate_cover)};
        dialog().setTitle(R.string.cover_options).setItems(items, (d, which) -> {
            if (which == 0) pickCover(b.id);
            else {
                Covers.forget(this, b.id);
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

    private void releaseIfUnused(String uri) {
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

    private void scan() {
        final Set<String> roots = folders();
        Toast.makeText(this, R.string.scanning, Toast.LENGTH_SHORT).show();
        bg.execute(() -> {
            List<Library.Book> found = new ArrayList<>();
            // Roots that could not be listed completely (revoked access, unmounted card, provider
            // error): their books are kept rather than treated as deleted.
            List<String> incomplete = new ArrayList<>();
            for (String f : roots) {
                Uri tree = Uri.parse(f);
                boolean complete;
                try {
                    complete = walk(tree, DocumentsContract.getTreeDocumentId(tree), 0, found);
                } catch (Exception e) {
                    complete = false;
                }
                if (!complete) incomplete.add(f);
            }
            Set<String> ids = new HashSet<>();
            final int[] movedCount = {0};
            List<Library.Book> updates = new ArrayList<>();
            for (Library.Book b : found) {
                if (!ids.add(b.id)) continue;
                Library.Book old = library.find(b.id);
                if (old == null) {
                    // Same document already known under another id (e.g. its size was not reported).
                    Library.Book same = library.findByUri(b.uri);
                    if (same != null) {
                        ids.add(same.id);
                        Library.Book known = same.copy();
                        known.folder = true;
                        known.size = b.size;
                        known.format = b.format;
                        if (!known.metadataEdited) known.title = b.title;
                        updates.add(known);
                    } else updates.add(b);
                } else if (old.uri == null || !old.uri.equals(b.uri)) {
                    Library.Book moved = old.copy(); // never mutate shared entries off the UI thread
                    moved.uri = b.uri;
                    updates.add(moved);
                    movedCount[0]++;
                }
            }
            List<String> removes = new ArrayList<>();
            for (Library.Book b : library.all()) {
                if (!b.folder || b.opened != 0 || ids.contains(b.id)) continue;
                boolean keep = false;
                for (String f : incomplete) if (b.uri != null && b.uri.startsWith(f)) keep = true;
                if (!keep) removes.add(b.id);
            }
            library.putAll(updates, removes);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                reload();
                if (movedCount[0] > 0) Toast.makeText(this,
                        getResources().getQuantityString(R.plurals.moved_count, movedCount[0], movedCount[0]),
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    /** Lists a folder tree; returns false if some folder could not be read. */
    private boolean walk(Uri tree, String docId, int depth, List<Library.Book> out) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        List<String> dirs = new ArrayList<>();
        try (Cursor c = getContentResolver().query(children, cols, null, null, null)) {
            if (c == null) return false;
            long now = System.currentTimeMillis();
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (name == null || name.startsWith(".")) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    dirs.add(id);
                } else if (Opener.supportedName(name)) {
                    long size = c.isNull(3) ? 0 : c.getLong(3);
                    Library.Book b = new Library.Book();
                    b.id = Library.idFor(name, size);
                    b.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString();
                    b.title = Text.baseName(name);
                    String ext = name.toLowerCase(Locale.ROOT).endsWith(".fb2.zip") ? "fb2" : Text.ext(name);
                    b.format = ext.toUpperCase(Locale.ROOT);
                    b.size = size;
                    b.added = now;
                    b.folder = true;
                    out.add(b);
                }
            }
        } catch (Exception e) {
            return false;
        }
        boolean complete = true;
        if (depth < 10) for (String d : dirs) complete &= walk(tree, d, depth + 1, out);
        return complete;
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
                .setNeutralButton(R.string.rescan, (d, w) -> scan())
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
                    List<String> removes = new ArrayList<>();
                    for (Library.Book book : library.all()) if (book.folder && book.opened == 0) removes.add(book.id);
                    library.putAll(new ArrayList<>(), removes);
                    if (!f.isEmpty()) scan();
                    reload();
                })
                .setNegativeButton(android.R.string.cancel, null).show());
        b.show();
    }

    // ---- menu, settings, about ------------------------------------------------------------------

    private void menu(View anchor) {
        if (selectionMode) {
            selectionMenu(anchor);
            return;
        }
        PopupMenu m = new PopupMenu(this, anchor);
        int[] sorting = {R.string.sort_recent, R.string.sort_title, R.string.sort_author, R.string.sort_progress};
        for (int i = 0; i < sorting.length; i++) m.getMenu().add(0, 10 + i, i, sorting[i]);
        m.getMenu().add(0, 4, 4, R.string.select_books);
        m.getMenu().add(0, 5, 5, R.string.compact_view).setCheckable(true).setChecked(prefs.b("compactLibrary", false));
        m.getMenu().add(0, 6, 6, R.string.collections);
        m.getMenu().add(0, 7, 7, R.string.duplicates);
        m.getMenu().add(0, 1, 8, R.string.settings);
        m.getMenu().add(0, 2, 9, R.string.folders);
        m.getMenu().add(0, 3, 10, R.string.about);
        m.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id >= 10 && id <= 13) {
                prefs.put("shelfSort", id - 10);
                filter();
                return true;
            }
            switch (id) {
                case 1: settings(); break;
                case 2: manageFolders(); break;
                case 3: about(); break;
                case 4: startSelection(); break;
                case 5:
                    prefs.put("compactLibrary", !prefs.b("compactLibrary", false));
                    filter();
                    break;
                case 6: manageCollections(); break;
                case 7: showDuplicates(); break;
                default: break;
            }
            return true;
        });
        m.show();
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
        updateSelectionHeader();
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
        updateSelectionHeader();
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
        m.getMenu().add(0, 3, 2, R.string.remove_selected);
        m.getMenu().add(0, 4, 3, R.string.cancel_selection);
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: if (hasSelection()) chooseCollection(); break;
                case 2: if (hasSelection()) favoriteSelected(); break;
                case 3: if (hasSelection()) removeSelected(); break;
                default: exitSelection();
            }
            return true;
        });
        m.show();
    }

    private void favoriteSelected() {
        for (Library.Book b : library.all()) if (selected.contains(b.id)) {
            b.favorite = true;
            library.put(b);
        }
        exitSelection();
        reload();
    }

    private void removeSelected() {
        dialog().setTitle(R.string.remove_selected).setMessage(R.string.remove_selected_q)
                .setPositiveButton(R.string.remove, (d, w) -> {
                    for (Library.Book b : new ArrayList<>(all)) if (selected.contains(b.id)) {
                        library.remove(b.id);
                        Covers.forget(this, b.id);
                        releaseIfUnused(b.uri);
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

    private void chooseCollection() {
        List<String> names = collections();
        if (names.isEmpty()) {
            createCollection(this::assignSelection);
            return;
        }
        String[] items = new String[names.size() + 1];
        for (int i = 0; i < names.size(); i++) items[i] = names.get(i);
        items[names.size()] = getString(R.string.collection_new);
        dialog().setTitle(R.string.add_to_collection).setItems(items, (d, which) -> {
            if (which == names.size()) createCollection(this::assignSelection);
            else assignSelection(names.get(which));
        }).show();
    }

    private void assignSelection(String name) {
        for (Library.Book b : library.all()) if (selected.contains(b.id)) {
            b.setCollection(name, true);
            library.put(b);
        }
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
            for (Library.Book b : library.all()) if (b.inCollection(old)) {
                b.setCollection(old, false);
                b.setCollection(name, true);
                library.put(b);
            }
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
                    for (Library.Book b : library.all()) if (b.inCollection(name)) {
                        b.setCollection(name, false);
                        library.put(b);
                    }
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
        TextView themeLabel = new TextView(this);
        themeLabel.setText(R.string.app_theme);
        themeLabel.setTextSize(13);
        themeLabel.setTypeface(Typefaces.medium(this));
        themeLabel.setTextColor(palette.text);
        themeLabel.setPadding(0, dp(8), 0, dp(8));
        box.addView(themeLabel);
        final int[] themeNames = {R.string.theme_system, R.string.theme_light, R.string.theme_dark};
        LinearLayout row = new LinearLayout(this);
        List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            TextView t = new TextView(this);
            t.setText(themeNames[i]);
            t.setTextSize(13);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMarginEnd(dp(6));
            row.addView(t, lp);
            chips.add(t);
            final int idx = i;
            t.setOnClickListener(v -> {
                prefs.put("appTheme", idx);
                for (int k = 0; k < chips.size(); k++) chip(chips.get(k), k == idx);
            });
            chip(t, i == prefs.appTheme());
        }
        box.addView(row);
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
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    if (prefs.appTheme() != themeApplied) recreate();
                }).show();
    }

    private void chip(TextView t, boolean on) {
        Chrome.chip(this, t, palette, on);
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
                .setMessage(R.string.about_text).setPositiveButton(android.R.string.ok, null).show();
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
