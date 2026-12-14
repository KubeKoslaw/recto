package org.recto.reader;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.recto.reader.fixed.PageView;
import org.recto.reader.fixed.PdfSource;
import org.recto.reader.fixed.PdfToc;
import org.recto.reader.flow.FlowBook;
import org.recto.reader.flow.FlowView;
import org.recto.reader.flow.UserFont;
import org.recto.reader.marks.Marks;
import org.recto.reader.screen.Light;
import org.recto.reader.ui.Chrome;
import org.recto.reader.ui.Palette;
import org.recto.reader.ui.Typefaces;

import java.io.FileNotFoundException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shows one document: fixed pages ({@link PageView}) or reflowable text ({@link FlowView}). */
public final class ReaderActivity extends Activity implements PageView.Listener, FlowView.Listener {
    private static final int MODE_PAGED = 0, MODE_CONTINUOUS = 1;
    private static final int REQ_STORAGE = 7, REQ_FONT = 8, REQ_EXPORT_NOTES = 9;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private Prefs prefs;
    private Library library;
    private Palette palette;
    private Library.Book entry;
    private Opener.Doc doc;
    private Uri uri;
    private PageView pageView;
    private FlowView flowView;
    private View root, top, bottom, panelScroll;
    private FrameLayout content;
    private LinearLayout panel;
    private TextView title, chapterLabel, pageLabel, status, noteButton;
    private SeekBar seek;
    private ProgressBar progress;
    private boolean uiShown, seeking, showStatus, destroyed;
    private int chromeGen, panelGen;
    private int insetTop, insetBottom, insetLeft, insetRight, cutTop, cutBottom, cutLeft, cutRight;
    private Object backCallback;
    private final HashMap<Integer, List<Object[]>> pdfLinks = new HashMap<>();
    private final ExecutorService linkLoader = Executors.newSingleThreadExecutor();

    interface IntPick {
        void pick(int i);
    }

    // ---- lifecycle ---------------------------------------------------------------------------

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_OK);
        prefs = new Prefs(this);
        library = Library.get(this);
        palette = new Palette(isNight());
        setContentView(R.layout.activity_reader);
        root = findViewById(R.id.root);
        content = findViewById(R.id.content);
        top = findViewById(R.id.top);
        bottom = findViewById(R.id.bottom);
        panelScroll = findViewById(R.id.panel);
        panel = findViewById(R.id.panelBody);
        title = findViewById(R.id.title);
        chapterLabel = findViewById(R.id.chapter);
        pageLabel = findViewById(R.id.pageLabel);
        status = findViewById(R.id.status);
        seek = findViewById(R.id.seek);
        progress = findViewById(R.id.progress);

        applyChrome();
        edgeToEdge();
        if (prefs.keepScreenOn()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyBrightness();
        applyOrientation();
        setSystemBars(false);

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.toc).setOnClickListener(v -> showToc());
        findViewById(R.id.search).setOnClickListener(v -> showSearch());
        findViewById(R.id.settings).setOnClickListener(v -> togglePanel());
        findViewById(R.id.more).setOnClickListener(this::showMore);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (!user) return;
                if (pageView != null) pageLabel.setText((p + 1) + " / " + pageView.getCount());
                else pageLabel.setText(Math.round(p / 10f) + "%");
            }

            @Override public void onStartTrackingTouch(SeekBar s) { seeking = true; }

            @Override public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                if (pageView != null) pageView.goTo(s.getProgress(), 0);
                else if (flowView != null) flowView.seek(s.getProgress() / 1000f);
            }
        });

        uri = getIntent().getData();
        if (uri == null) {
            finish();
            return;
        }
        open(null);
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(clockTick);
        lastTurn = 0;
        savePosition();
        if (flowView != null) flowView.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (doc != null) refreshStatus();
        if (flowView != null) flowView.onResume();
        if (!uiShown) setSystemBars(false);
    }

    @Override protected void onStop() {
        super.onStop();
        // A trip outside the reader may have changed the watched folders.
        if (!isFinishing() && !isChangingConfigurations()) setResult(RESULT_CANCELED);
    }

    @Override protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        if (pageView != null) pageView.release();
        else if (doc != null && doc.pages != null) doc.close();
        if (flowView != null) {
            flowView.destroy();
            if (doc != null) doc.close();
        }
        bg.shutdown();
        linkLoader.shutdown();
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (pageView != null && level >= TRIM_MEMORY_RUNNING_LOW) pageView.trimMemory();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (flowView != null && prefs.readerTheme() == Prefs.THEME_AUTO) applyFlowStyle();
        if (pageView != null) applyFixedOptions();
        applyChrome();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus && !uiShown) setSystemBars(false);
    }

    // ---- window / insets -------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) Compat.V30.edgeToEdge(getWindow(), !palette.night);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int[] bars = new int[4], cut = new int[4];
                Compat.V30.insets(ins, bars, cut, false);
                insetLeft = bars[0];
                insetTop = bars[1];
                insetRight = bars[2];
                insetBottom = bars[3];
                cutLeft = cut[0];
                cutTop = cut[1];
                cutRight = cut[2];
                cutBottom = cut[3];
            } else {
                insetTop = ins.getStableInsetTop();
                insetBottom = ins.getStableInsetBottom();
                insetLeft = ins.getStableInsetLeft();
                insetRight = ins.getStableInsetRight();
                if (Build.VERSION.SDK_INT >= 28 && ins.getDisplayCutout() != null) {
                    cutTop = ins.getDisplayCutout().getSafeInsetTop();
                    cutBottom = ins.getDisplayCutout().getSafeInsetBottom();
                    cutLeft = ins.getDisplayCutout().getSafeInsetLeft();
                    cutRight = ins.getDisplayCutout().getSafeInsetRight();
                }
            }
            applyInsets();
            return ins;
        });
    }

    private void applyInsets() {
        boolean full = prefs.fullscreen();
        top.setPadding(insetLeft, insetTop, insetRight, 0);
        bottom.setPadding(dp(16) + insetLeft, dp(6), dp(12) + insetRight, dp(6) + insetBottom);
        panel.setPadding(dp(20) + insetLeft, dp(12), dp(20) + insetRight, dp(16) + insetBottom);
        if (full) content.setPadding(cutLeft, cutTop, cutRight, cutBottom);
        else content.setPadding(insetLeft, insetTop, insetRight, insetBottom);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) status.getLayoutParams();
        lp.bottomMargin = full ? cutBottom : insetBottom;
        status.setLayoutParams(lp);
        ViewGroup.LayoutParams pl = panelScroll.getLayoutParams();
        pl.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        panelScroll.setLayoutParams(pl);
    }

    @SuppressWarnings("deprecation")
    private void setSystemBars(boolean show) {
        if (!prefs.fullscreen()) show = true;
        if (Build.VERSION.SDK_INT >= 30) {
            Compat.V30.systemBars(getWindow(), show, !palette.night);
        } else {
            int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!show) f |= View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            if (!palette.night && Build.VERSION.SDK_INT >= 23) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (!palette.night && Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(f);
            if (Build.VERSION.SDK_INT < 23) getWindow().setStatusBarColor(palette.night ? Color.TRANSPARENT : 0x55000000);
            if (Build.VERSION.SDK_INT < 26) getWindow().setNavigationBarColor(palette.night ? Color.TRANSPARENT : 0x55000000);
        }
    }

    private boolean lightCandidate, adjustingLight;
    private float startX, startY, initialLight;

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            startX = e.getX();
            startY = e.getY();
            lightCandidate = !uiShown && !panelVisible() && doc != null && startX < insetLeft + dp(32)
                    && prefs.b("edgeLight", false);
        } else if (lightCandidate && !adjustingLight) {
            float dy = Math.abs(e.getY() - startY);
            if (e.getPointerCount() > 1 || Math.abs(e.getX() - startX) > dp(12)) lightCandidate = false;
            else if (action == MotionEvent.ACTION_MOVE && dy > dp(18)) {
                initialLight = prefs.brightness();
                if (Light.system(initialLight)) {
                    int raw = android.provider.Settings.System.getInt(
                            getContentResolver(), android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
                    int max = 255;
                    if (raw > 255) {
                        int res = android.content.res.Resources.getSystem().getIdentifier(
                                "config_screenBrightnessSettingMaximum", "integer", "android");
                        if (res != 0) max = Math.max(255, android.content.res.Resources.getSystem().getInteger(res));
                    }
                    initialLight = Math.max(.05f, Math.min(1f, raw / (float) max));
                }
                e.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(e);
                e.setAction(action);
                adjustingLight = true;
            }
        }
        if (!adjustingLight) return super.dispatchTouchEvent(e);
        if (action == MotionEvent.ACTION_MOVE) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = Math.max(.05f, Math.min(1f, initialLight + (startY - e.getY()) / Math.max(1, root.getHeight())));
            getWindow().setAttributes(lp);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (action == MotionEvent.ACTION_UP) prefs.put("brightness", getWindow().getAttributes().screenBrightness);
            else applyBrightness();
            adjustingLight = lightCandidate = false;
        }
        return true;
    }

    private void applyBrightness() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = Light.window(prefs.brightness());
        getWindow().setAttributes(lp);
    }

    private String brightnessLabel() {
        float v = prefs.brightness();
        return Light.system(v) ? getString(R.string.brightness_system) : Light.percent(v) + "%";
    }

    @SuppressLint("SourceLockedOrientationActivity") // user-chosen rotation lock
    private void applyOrientation() {
        switch (prefs.orientation()) {
            case 1: setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT); break;
            case 2: setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); break;
            default: setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
    }

    private int dp(float v) { return Chrome.dp(this, v); }

    boolean isNight() {
        int t = prefs.appTheme();
        if (t != 0) return t >= 2;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private boolean readerNight() {
        if (flowView != null) {
            switch (prefs.readerTheme()) {
                case Prefs.THEME_LIGHT: case Prefs.THEME_SEPIA: return false;
                case Prefs.THEME_DARK: case Prefs.THEME_BLACK: return true;
                default: break;
            }
        }
        return isNight();
    }

    private void applyChrome() {
        palette = new Palette(readerNight());
        top.setBackgroundColor(palette.surface);
        bottom.setBackgroundColor(palette.surface);
        panelScroll.setBackground(Chrome.rounded(this, palette.surface, 22));
        title.setTypeface(Typefaces.medium(this));
        title.setTextColor(palette.text);
        title.setTextSize(17);
        Chrome.muted(this, chapterLabel, palette);
        pageLabel.setTypeface(Typefaces.medium(this));
        pageLabel.setTextColor(palette.accent);
        int[] buttons = {R.id.back, R.id.toc, R.id.search, R.id.settings, R.id.more};
        for (int id : buttons) Chrome.icon(this, (ImageButton) findViewById(id), palette);
        ColorStateList accent = ColorStateList.valueOf(palette.accent);
        seek.setProgressTintList(accent);
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(palette.outline));
        seek.setThumbTintList(accent);
        progress.setIndeterminateTintList(accent);
        if (noteButton != null) Chrome.chip(this, noteButton, palette, true);
        setSystemBars(uiShown);
        if (panelVisible()) buildPanel();
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, palette.night ? R.style.AppTheme_Dialog_Atelier : R.style.AppTheme_Dialog_Paper);
    }

    // ---- opening ---------------------------------------------------------------------------------

    private void open(String password) {
        progress.setVisibility(View.VISIBLE);
        bg.execute(() -> {
            try {
                Opener.Doc d = Opener.open(getApplicationContext(), uri, password);
                Library.Book e = library.findByUri(uri.toString());
                if (d.pages != null && d.pages.count() > 0) {
                    int p = e != null ? fixedPage(e.pos, d.pages.count()) : 0;
                    float[] s = new float[2];
                    try {
                        d.pages.size(p, s);
                        d.firstW = s[0];
                        d.firstH = s[1];
                    } catch (Exception ignored) {}
                }
                handler.post(() -> {
                    if (destroyed) d.close();
                    else show(d);
                });
            } catch (Opener.PasswordNeeded e) {
                handler.post(this::askPassword);
            } catch (Opener.Failure e) {
                handler.post(() -> fail(getString(e.message)));
            } catch (SecurityException | FileNotFoundException e) {
                handler.post(() -> {
                    if ("file".equals(uri.getScheme()) && Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 32
                            && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
                    } else fail(getString(R.string.err_access));
                });
            } catch (Throwable e) {
                handler.post(() -> fail(getString(R.string.err_corrupt)));
            }
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_STORAGE) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) open(null);
        else fail(getString(R.string.err_access));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQ_EXPORT_NOTES) {
            if (result == RESULT_OK && data != null && data.getData() != null && entry != null) {
                final Uri target = data.getData();
                final String md = Marks.toMarkdown(entry.title, entry.author, Marks.read(entry.marks));
                bg.execute(() -> {
                    boolean ok = false;
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(target, "wt")) {
                        if (out != null) {
                            out.write(md.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            ok = true;
                        }
                    } catch (Exception ignored) {}
                    final boolean saved = ok;
                    handler.post(() -> {
                        if (!destroyed) Toast.makeText(this, saved ? R.string.notes_exported : R.string.notes_export_error, Toast.LENGTH_SHORT).show();
                    });
                });
            }
            return;
        }
        if (request != REQ_FONT) return;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            if (panelVisible()) buildPanel();
            return;
        }
        final Uri picked = data.getData();
        final String name = Source.info(this, picked).name;
        if (!UserFont.supported(name)) {
            Toast.makeText(this, R.string.font_bad, Toast.LENGTH_SHORT).show();
            if (panelVisible()) buildPanel();
            return;
        }
        bg.execute(() -> {
            long stored;
            try (InputStream in = getContentResolver().openInputStream(picked)) {
                stored = in == null ? 0 : UserFont.store(in, UserFont.file(getFilesDir()));
            } catch (Exception e) {
                stored = 0;
            }
            final long n = stored;
            handler.post(() -> {
                if (destroyed) return;
                if (n < 0) Toast.makeText(this, R.string.err_too_large, Toast.LENGTH_SHORT).show();
                else if (n == 0) Toast.makeText(this, R.string.font_bad, Toast.LENGTH_SHORT).show();
                else {
                    prefs.put("userFontMime", UserFont.mime(name));
                    prefs.put("font", UserFont.SLOT);
                    if (flowView != null) flowView.setUserFont(UserFont.file(getFilesDir()), prefs.userFontMime());
                    applyFlowStyle();
                    Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
                }
                if (panelVisible()) buildPanel();
            });
        });
    }

    private void chooseFont(int i) {
        if (i != UserFont.SLOT) {
            prefs.put("font", i);
            applyFlowStyle();
            return;
        }
        if (prefs.font() != UserFont.SLOT && UserFont.file(getFilesDir()).isFile()) {
            prefs.put("font", UserFont.SLOT);
            if (flowView != null) flowView.setUserFont(UserFont.file(getFilesDir()), prefs.userFontMime());
            applyFlowStyle();
            return;
        }
        pickFont();
    }

    private void pickFont() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "font/ttf", "font/otf", "font/woff", "application/x-font-ttf",
                "application/x-font-otf", "application/font-sfnt", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_FONT);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    private void askPassword() {
        progress.setVisibility(View.GONE);
        AlertDialog.Builder b = dialog();
        EditText input = new EditText(b.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        FrameLayout box = new FrameLayout(b.getContext());
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        b.setTitle(R.string.password).setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> open(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private void fail(String msg) {
        if (destroyed) return;
        progress.setVisibility(View.GONE);
        dialog().setTitle(R.string.cannot_open).setMessage(msg)
                .setPositiveButton(android.R.string.ok, (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .show();
    }

    private static int fixedPage(String pos, int count) {
        try {
            if (pos != null && pos.startsWith("p:")) return Math.max(0, Math.min(count - 1, Integer.parseInt(pos.split(":")[1])));
        } catch (Exception ignored) {}
        return 0;
    }

    private void show(Opener.Doc d) {
        doc = d;
        progress.setVisibility(View.GONE);
        long now = System.currentTimeMillis();
        entry = library.findByUri(uri.toString());
        if (entry == null) {
            entry = new Library.Book();
            entry.id = library.availableId(d.id);
            entry.added = now;
        }
        String previousCover = entry.coverKey();
        if (!entry.folder) entry.uri = uri.toString();
        if (!entry.metadataEdited) {
            entry.title = d.title;
            entry.author = d.author;
        }
        entry.format = d.format;
        entry.hidden = false;
        entry.updateSource(d.size, d.modified);
        d.id = entry.coverKey();
        entry.opened = now;
        library.put(entry);
        bg.execute(() -> {
            if (!previousCover.equals(d.id)) Covers.forget(this, previousCover);
            Covers.fromDoc(getApplicationContext(), d);
        });
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
        title.setText(entry.title);
        if (d.pages != null) showFixed(d);
        else showFlow(d);
        boolean rtl = flowView != null ? d.book.rtl : fixedRtl();
        seek.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        boolean hasToc = flowView != null || (d.pdfToc != null && !d.pdfToc.isEmpty());
        findViewById(R.id.toc).setVisibility(hasToc ? View.VISIBLE : View.GONE);
        boolean search = flowView != null || (d.pages instanceof PdfSource && PdfSource.canSearch());
        findViewById(R.id.search).setVisibility(search ? View.VISIBLE : View.GONE);
        applyChrome();
        refreshStatus();
    }

    private void showFixed(Opener.Doc d) {
        pageView = new PageView(this);
        pageView.setListener(this);
        content.addView(pageView, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        int count = d.pages.count();
        int page = fixedPage(entry.pos, count);
        float off = 0;
        try {
            String[] p = entry.pos.split(":");
            if (p.length > 2) off = Float.parseFloat(p[2]);
        } catch (Exception ignored) {}
        entry.pages = count;
        applyFixedOptions();
        pageView.setSource(d.pages, page, off, d.firstW, d.firstH);
        seek.setMax(Math.max(1, count - 1));
        showStatus = prefs.b(d.comic ? "comicStatus" : "status", !d.comic);
        if (d.comic) status.setTextColor(Color.WHITE);
        status.setVisibility(showStatus ? View.VISIBLE : View.GONE);
        loadLinks(page);
    }

    private void showFlow(Opener.Doc d) {
        prefs.bind(entry);
        flowView = new FlowView(this);
        flowView.setMarks(entry.marks);
        flowView.setListener(this);
        flowView.setTapZones(prefs.tapZones());
        flowView.setSpreadMode(prefs.spread());
        flowView.setUserFont(UserFont.file(getFilesDir()), prefs.userFontMime());
        content.addView(flowView, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        int ch = 0, tp = -1;
        float frac = 0;
        try {
            String[] p = entry.pos != null ? entry.pos.split(":") : new String[0];
            if (p.length >= 4 && p[0].equals("c")) {
                ch = Integer.parseInt(p[1]);
                tp = Integer.parseInt(p[2]);
                frac = Float.parseFloat(p[3]);
            }
        } catch (Exception ignored) {}
        if (ch >= d.book.chapters.size()) {
            ch = 0;
            tp = -1;
        }
        seek.setMax(1000);
        showStatus = prefs.b("status", true);
        FlowView.Style s = style();
        root.setBackgroundColor(s.bg);
        status.setTextColor(s.fg);
        flowView.open(d.book, s, ch, tp, frac);
        status.setVisibility(showStatus ? View.VISIBLE : View.GONE);
    }

    // ---- fixed layout options -------------------------------------------------------------------

    private void applyFixedOptions() {
        if (pageView == null || doc == null) return;
        boolean comic = doc.comic;
        boolean invert = fixedInvert();
        boolean dark = isNight() || invert;
        Palette fixed = new Palette(dark);
        int bg = comic ? Color.BLACK : (dark ? fixed.surface : fixed.surfaceAlt);
        root.setBackgroundColor(comic ? Color.BLACK : fixed.background);
        int fit = fixedFit();
        boolean crop = !comic && fit == 2;
        pageView.setOptions(fixedMode() == MODE_CONTINUOUS, fixedRtl(), fit == 1, crop, invert, prefs.animations(), prefs.tapZones(), prefs.lowMemory(), bg);
        pageView.setSpreadMode(prefs.spread());
        if (!comic) status.setTextColor(fixed.muted);
    }

    private int fixedMode() {
        return entry.mode >= 0 ? entry.mode : doc.comic ? prefs.i("comicMode", MODE_PAGED) : prefs.i("docMode", MODE_CONTINUOUS);
    }

    private int fixedFit() {
        if (entry.fit >= 0) return doc.comic && entry.fit == 2 ? 1 : entry.fit;
        if (doc.comic) return prefs.b("comicFitWidth", false) ? 1 : 0;
        return prefs.i("docFit", prefs.b("docFitWidth", false) ? 1 : 0);
    }

    private boolean fixedInvert() {
        return entry.invert >= 0 ? entry.invert == 1 : !doc.comic && isNight() && prefs.b("autoInvert", true);
    }

    private boolean fixedRtl() {
        return entry.dir >= 0 ? entry.dir == 1 : doc.rtl || doc.comic && prefs.b("comicRtl", false);
    }

    // ---- reflowable style -------------------------------------------------------------------------

    private FlowView.Style style() {
        FlowView.Style s = new FlowView.Style();
        s.fontPercent = prefs.fontSize();
        s.font = prefs.font();
        s.lineHeight = prefs.lineHeight();
        s.align = prefs.textAlign();
        s.hyphens = prefs.hyphens();
        s.scroll = prefs.scrollMode();
        s.marginH = dp(prefs.margin());
        s.marginV = dp(Math.max(10, Math.min(prefs.margin(), 28)));
        s.insetTop = dp(4);
        s.insetBottom = dp(14);
        int t = prefs.readerTheme();
        if (t == Prefs.THEME_AUTO) t = prefs.appTheme() == 3 ? Prefs.THEME_BLACK : isNight() ? Prefs.THEME_DARK : Prefs.THEME_LIGHT;
        switch (t) {
            case Prefs.THEME_SEPIA:
                s.bg = 0xfff4ecd8; s.fg = 0xff3b2f20; s.link = 0xff7a4b16; s.forceBg = true; break;
            case Prefs.THEME_DARK:
                s.bg = 0xff121311; s.fg = 0xffe8e5dc; s.link = 0xffc3a875; s.forceBg = true; s.forceFg = true; break;
            case Prefs.THEME_BLACK:
                s.bg = 0xff000000; s.fg = 0xffc9c9c9; s.link = 0xffc3a875; s.forceBg = true; s.forceFg = true; break;
            default:
                s.bg = 0xfff7f4ee; s.fg = 0xff1d2522; s.link = 0xff176b57;
        }
        return s;
    }

    private void applyFlowStyle() {
        if (flowView == null) return;
        FlowView.Style s = style();
        root.setBackgroundColor(s.bg);
        status.setTextColor(s.fg);
        flowView.setStyle(s);
        if (palette.night != readerNight()) applyChrome();
    }

    // ---- UI chrome --------------------------------------------------------------------------------

    private void showUi(boolean show) {
        uiShown = show;
        if (!show) hidePanel();
        int gen = ++chromeGen;
        fade(top, show, gen);
        fade(bottom, show && !panelVisible(), gen);
        status.setVisibility(!show && showStatus ? View.VISIBLE : View.GONE);
        setSystemBars(show);
        updateLabels();
    }

    /** Bars fade when page-turn animations are on, and appear at once when they are off. */
    private void fade(View v, boolean show, int gen) {
        v.animate().cancel();
        if (!prefs.animations()) {
            v.setAlpha(1f);
            v.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        if (show) {
            if (v.getVisibility() != View.VISIBLE) v.setAlpha(0f);
            v.setVisibility(View.VISIBLE);
            v.animate().alpha(1f).setDuration(180).start();
        } else if (v.getVisibility() == View.VISIBLE) {
            v.animate().alpha(0f).setDuration(160).withEndAction(() -> {
                if (gen != chromeGen) return;
                v.setVisibility(View.GONE);
                v.setAlpha(1f);
            }).start();
        }
    }

    private boolean panelVisible() { return panelScroll.getVisibility() == View.VISIBLE; }

    private void hidePanel() {
        if (!panelVisible()) return;
        final int gen = ++panelGen;
        panelScroll.animate().cancel();
        if (!prefs.animations()) {
            panelScroll.setTranslationY(0);
            panelScroll.setVisibility(View.GONE);
            if (uiShown) bottom.setVisibility(View.VISIBLE);
            updateBack();
            return;
        }
        float h = panelScroll.getHeight() > 0 ? panelScroll.getHeight() : dp(160);
        panelScroll.animate().translationY(h).setDuration(200).withEndAction(() -> {
            if (gen != panelGen) return;
            panelScroll.setVisibility(View.GONE);
            panelScroll.setTranslationY(0);
            if (uiShown) {
                bottom.setAlpha(0f);
                bottom.setVisibility(View.VISIBLE);
                bottom.animate().alpha(1f).setDuration(160).start();
            }
            updateBack();
        }).start();
        updateBack();
    }

    private void togglePanel() {
        if (panelVisible()) {
            hidePanel();
            return;
        }
        buildPanel();
        panelGen++;
        bottom.animate().cancel();
        bottom.setVisibility(View.GONE);
        panelScroll.setAlpha(1f);
        panelScroll.setVisibility(View.VISIBLE);
        int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.6f);
        panelScroll.measure(View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
        ViewGroup.LayoutParams lp = panelScroll.getLayoutParams();
        lp.height = panelScroll.getMeasuredHeight() > max ? max : ViewGroup.LayoutParams.WRAP_CONTENT;
        panelScroll.setLayoutParams(lp);
        int slide = Math.min(max, panelScroll.getMeasuredHeight());
        if (!prefs.animations()) {
            panelScroll.setTranslationY(0);
        } else {
            panelScroll.setTranslationY(slide > 0 ? slide : dp(160));
            panelScroll.animate().translationY(0).setDuration(160).start();
        }
        updateBack();
    }

    private long lastTurn;
    private int lastPage = -1, lastChapter = -1;
    private float secondsPerPage;
    private String clock = "";
    private final Runnable clockTick = this::refreshStatus;

    private void refreshStatus() {
        handler.removeCallbacks(clockTick);
        clock = "";
        if (showStatus && prefs.b("clock", false)) {
            long now = System.currentTimeMillis();
            clock = "   ·   " + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(now));
            android.os.BatteryManager battery = (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            int level = battery == null ? -1 : battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (level > 0 && level <= 100) clock += "  " + level + "%";
            handler.postDelayed(clockTick, 60000 - now % 60000);
        }
        updateLabels();
    }

    private void setStatus(String label, int page, int count) {
        if (!showStatus) return;
        if (prefs.b("eta", false) && !label.isEmpty()) {
            int chapter = flowView == null ? 0 : flowView.chapter();
            if (page != lastPage || chapter != lastChapter || lastTurn == 0) {
                long now = android.os.SystemClock.elapsedRealtime();
                float elapsed = (now - lastTurn) / 1000f;
                int step = page - lastPage;
                boolean forward = step == 1 || (step == 2 && pageView != null && pageView.isSpread());
                if (lastTurn > 0 && chapter == lastChapter && forward && elapsed >= 3 && elapsed <= 300)
                    secondsPerPage = secondsPerPage == 0 ? elapsed : .7f * secondsPerPage + .3f * elapsed;
                lastTurn = now;
                lastPage = page;
                lastChapter = chapter;
            }
            float minutes = (secondsPerPage == 0 ? (doc.comic ? 15 : 45) : secondsPerPage) / 60;
            int left = Math.max(0, count - page - 1);
            if (flowView != null && flowView.book().chapters.size() > 1) {
                label += "   ·   " + getString(R.string.chapter_eta, (int) Math.ceil(left * minutes));
                left += flowView.laterPages();
            } else if (pageView != null && pageView.isSpread()) left = (left + 1) / 2;
            label += "   ·   " + getString(R.string.book_eta, (int) Math.ceil(left * minutes));
        }
        status.setText(label + clock);
    }

    private void updateLabels() {
        if (pageView != null) {
            int p = pageView.getPage(), n = pageView.getCount(), m = pageView.getMate();
            String t = (m >= 0 ? (Math.min(p, m) + 1) + "–" + (Math.max(p, m) + 1) : String.valueOf(p + 1)) + " / " + n;
            pageLabel.setText(t);
            setStatus(t, Math.max(p, m), n);
            chapterLabel.setVisibility(View.GONE);
            if (!seeking) seek.setProgress(p);
        } else if (flowView != null && flowView.book() != null) {
            FlowBook b = flowView.book();
            String ch = chapterTitle(b, flowView.chapter());
            chapterLabel.setVisibility(ch != null ? View.VISIBLE : View.GONE);
            chapterLabel.setText(ch);
            float prog = flowView.progress();
            int pct = Math.round(prog * 100);
            pageLabel.setText(pct + "%");
            setStatus(flowView.isLoading() ? "" : (flowView.page() + 1) + " / " + flowView.pages() + "  ·  " + pct + "%",
                    flowView.page(), flowView.pages());
            if (!seeking) seek.setProgress(Math.round(prog * 1000));
        }
    }

    private static String chapterTitle(FlowBook b, int ch) {
        String t = null;
        for (FlowBook.TocEntry e : b.toc) {
            if (e.chapter >= 0 && e.chapter <= ch) t = e.title;
            if (e.chapter > ch) break;
        }
        return t;
    }

    // ---- position ---------------------------------------------------------------------------------

    private final Runnable saveLater = this::savePosition;

    private void scheduleSave() {
        handler.removeCallbacks(saveLater);
        handler.postDelayed(saveLater, 1500);
    }

    private void savePosition() {
        handler.removeCallbacks(saveLater);
        if (entry == null) return;
        String pos = currentPos();
        if (pos == null) return;
        float prog = entry.progress;
        if (pageView != null && pageView.getCount() > 0)
            prog = (Math.max(pageView.getPage(), pageView.getMate()) + 1f) / pageView.getCount();
        else if (flowView != null) prog = flowView.progress();
        final float p = prog;
        library.edit(() -> {
            entry.opened = System.currentTimeMillis();
            entry.pos = pos;
            entry.progress = p;
        });
    }

    /** Same encoding as {@link #savePosition()}: {@code p:page:offset} or {@code c:chapter:text:fraction}. */
    private String currentPos() {
        if (pageView != null && pageView.getCount() > 0)
            return "p:" + pageView.getPage() + ":" + String.format(Locale.ROOT, "%.4f", pageView.pageOffset());
        if (flowView != null && !flowView.isLoading() && flowView.chapter() >= 0) {
            float frac = flowView.pages() > 0 ? flowView.page() / (float) flowView.pages() : 0;
            return "c:" + flowView.chapter() + ":" + flowView.textPos() + ":" + String.format(Locale.ROOT, "%.4f", frac);
        }
        return null;
    }

    private String bookmarkLabel() {
        if (pageView != null && pageView.getCount() > 0) {
            int p = pageView.getPage(), m = pageView.getMate();
            if (m >= 0) return (Math.min(p, m) + 1) + "\u2013" + (Math.max(p, m) + 1);
            return getString(R.string.page_n, p + 1);
        }
        if (flowView != null && flowView.book() != null) {
            String ch = chapterTitle(flowView.book(), flowView.chapter());
            if (ch != null && !ch.isEmpty()) return ch;
            return Math.round(flowView.progress() * 100) + "%";
        }
        return "";
    }

    // ---- listeners from the views -------------------------------------------------------------

    @Override public void onPageChanged(int page) {
        updateLabels();
        scheduleSave();
        loadLinks(page);
        pageView.highlight(-1, null);
    }

    @Override public void onEnd() {
        if (isFinishing() || doc == null || !doc.comic || !prefs.b("nextVolume", false)) return;
        Library.Book next = Library.nextVolume(entry, library.all());
        if (next == null) return;
        savePosition();
        startActivity(new Intent(this, ReaderActivity.class).setData(Uri.parse(next.uri))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_FORWARD_RESULT));
        finish();
    }

    @Override public void onCenterTap() { showUi(!uiShown); }

    @Override public boolean onPageTap(int page, float x, float y) {
        List<Object[]> links = pdfLinks.get(page);
        if (links == null) return false;
        for (Object[] l : links) {
            if (!((RectF) l[0]).contains(x, y)) continue;
            if (l[1] instanceof Integer) pageView.goTo((Integer) l[1], 0);
            else onExternalLink((String) l[1]);
            return true;
        }
        return false;
    }

    /** PDF links (Android 15+) are fetched per page in the background so taps never block. */
    private void loadLinks(int page) {
        if (doc == null || !(doc.pages instanceof PdfSource) || !PdfSource.canSearch()) return;
        final PdfSource pdf = (PdfSource) doc.pages;
        for (int p = page; p <= page + 1; p++) {
            if (pdfLinks.containsKey(p) || p >= pdf.count()) continue;
            final int fp = p;
            pdfLinks.put(fp, new ArrayList<>());
            linkLoader.execute(() -> {
                try {
                    List<Object[]> l = pdf.links(fp);
                    handler.post(() -> pdfLinks.put(fp, l));
                } catch (Throwable ignored) {}
            });
        }
    }

    @Override public void onFlowPosition() {
        updateLabels();
        scheduleSave();
        updateBack();
    }

    /** Link schemes handed to other apps (file:// would crash with FileUriExposedException). */
    private static boolean externalScheme(String scheme) {
        if (scheme == null) return false;
        switch (scheme.toLowerCase(Locale.ROOT)) {
            case "http": case "https": case "mailto": case "tel": case "geo":
                return true;
            default:
                return false;
        }
    }

    @Override public void onExternalLink(String url) {
        if (url == null || !externalScheme(Uri.parse(url).getScheme())) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show();
            return;
        }
        dialog().setTitle(R.string.open_link).setMessage(url)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (RuntimeException e) { // no app, not allowed, or a URI the system refuses
                        Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override public void onActionModeStarted(ActionMode mode) {
        super.onActionModeStarted(mode);
        if (flowView == null) return;
        flowView.setSelecting(true);
        if (noteButton == null) {
            noteButton = new TextView(this);
            noteButton.setText(R.string.highlight_note);
            Chrome.chip(this, noteButton, palette, true);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(48) + insetBottom;
            content.addView(noteButton, lp);
        }
        noteButton.setVisibility(View.VISIBLE);
        noteButton.setOnClickListener(v -> {
            int chapter = flowView.chapter();
            flowView.selection(value -> {
                if (destroyed || chapter != flowView.chapter()) return;
                try {
                    org.json.JSONArray selection = new org.json.JSONArray(value);
                    int start = selection.getInt(0), end = selection.getInt(1);
                    if (start < 0 || end <= start) return;
                    mode.finish();
                    saveMark("c:" + chapter + ":" + start + ":0:" + end, selection.getString(2), true);
                } catch (org.json.JSONException ignored) {}
            });
        });
    }

    @Override public void onActionModeFinished(ActionMode mode) {
        super.onActionModeFinished(mode);
        if (flowView != null) flowView.setSelecting(false);
        if (noteButton != null) {
            noteButton.setVisibility(View.GONE);
            noteButton.setOnClickListener(null);
        }
    }

    // ---- navigation & keys ---------------------------------------------------------------------

    private void next() {
        if (pageView != null) pageView.next();
        else if (flowView != null) flowView.next();
    }

    private void prev() {
        if (pageView != null) pageView.prev();
        else if (flowView != null) flowView.prev();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean vol = code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP;
        if (doc != null && vol && prefs.volumeKeys()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN) next(); else prev();
            }
            return true;
        }
        if (doc != null && !panelVisible() && e.getAction() == KeyEvent.ACTION_DOWN) {
            boolean rtl = pageView != null ? fixedRtl() : flowView != null && flowView.book() != null && flowView.book().rtl;
            switch (code) {
                case KeyEvent.KEYCODE_PAGE_DOWN: case KeyEvent.KEYCODE_SPACE: case KeyEvent.KEYCODE_DPAD_DOWN:
                    next();
                    return true;
                case KeyEvent.KEYCODE_PAGE_UP: case KeyEvent.KEYCODE_DPAD_UP:
                    prev();
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (rtl) prev(); else next();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (rtl) next(); else prev();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    showUi(!uiShown);
                    return true;
                default: break;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private boolean handleBack() {
        if (panelVisible()) {
            hidePanel();
            return true;
        }
        if (flowView != null && flowView.canGoBack()) {
            flowView.goBack();
            return true;
        }
        return false;
    }

    /** Back before Android 13 (newer versions use {@link #updateBack()}). */
    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (!handleBack()) super.onBackPressed();
    }

    /** Predictive back (Android 13+): only intercept while there is something to go back to. */
    private void updateBack() {
        if (Build.VERSION.SDK_INT < 33) return;
        boolean need = panelVisible() || (flowView != null && flowView.canGoBack());
        if (need && backCallback == null) {
            backCallback = Compat.V33.registerBack(this, () -> {
                handleBack();
                updateBack();
            });
        } else if (!need && backCallback != null) {
            Compat.V33.unregisterBack(this, backCallback);
            backCallback = null;
        }
    }

    // ---- settings panel ---------------------------------------------------------------------------

    private void buildPanel() {
        panel.removeAllViews();
        TextView heading = new TextView(this);
        heading.setText(R.string.reader_panel_title);
        heading.setTypeface(Typefaces.display(this));
        heading.setTextColor(palette.text);
        heading.setTextSize(28);
        heading.setPadding(0, 0, 0, dp(8));
        panel.addView(heading);
        if (flowView != null) {
            section(R.string.panel_text);
            toggle(R.string.book_style, entry.style != null, local -> {
                library.edit(() -> entry.style = local ? prefs.currentStyle() : null);
                applyFlowStyle();
                buildPanel();
            });
            stepper(R.string.font_size, prefs.fontSize() + "%", d -> {
                prefs.put("fontSize", Math.max(50, Math.min(300, prefs.fontSize() + d * 10)));
                applyFlowStyle();
                return prefs.fontSize() + "%";
            });
            choices(R.string.font, new int[]{R.string.font_book, R.string.font_serif, R.string.font_sans, R.string.font_mono, R.string.font_custom},
                    Math.min(prefs.font(), UserFont.SLOT), this::chooseFont);
            final int[] lh = {0, 12, 14, 16, 18, 20};
            int cur = 0;
            for (int i = 0; i < lh.length; i++) if (lh[i] == prefs.lineHeight()) cur = i;
            choicesText(R.string.line_spacing, new String[]{getString(R.string.font_book), "1.2", "1.4", "1.6", "1.8", "2.0"}, cur,
                    i -> { prefs.put("lineHeight", lh[i]); applyFlowStyle(); });
            stepper(R.string.margins, prefs.margin() + "", d -> {
                prefs.put("margin", Math.max(0, Math.min(64, prefs.margin() + d * 4)));
                applyFlowStyle();
                return prefs.margin() + "";
            });
            choices(R.string.alignment, new int[]{R.string.font_book, R.string.justify, R.string.left},
                    prefs.textAlign(), i -> { prefs.put("align", i); applyFlowStyle(); });
            section(R.string.panel_layout);
            choices(R.string.layout, new int[]{R.string.pages, R.string.scroll},
                    prefs.scrollMode() ? 1 : 0, i -> { prefs.put("scroll", i == 1); applyFlowStyle(); });
            toggle(R.string.hyphenation, prefs.hyphens(), v -> { prefs.put("hyphens", v); applyFlowStyle(); });
            section(R.string.panel_screen);
            choices(R.string.theme, new int[]{R.string.theme_auto, R.string.theme_light, R.string.theme_sepia, R.string.theme_dark, R.string.theme_black},
                    prefs.readerTheme(), i -> { prefs.put("readerTheme", i); applyFlowStyle(); });
        } else if (pageView != null) {
            section(R.string.panel_layout);
            boolean comic = doc.comic;
            choices(R.string.layout, new int[]{R.string.pages, R.string.continuous}, fixedMode(), i -> { entry.mode = i; applyFixedOptions(); });
            choices(R.string.direction, new int[]{R.string.ltr, R.string.rtl}, fixedRtl() ? 1 : 0, i -> {
                entry.dir = i;
                applyFixedOptions();
                seek.setLayoutDirection(i == 1 ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            });
            if (comic) {
                choices(R.string.fit, new int[]{R.string.fit_page, R.string.fit_width}, fixedFit(), i -> { entry.fit = i; applyFixedOptions(); });
            } else {
                choices(R.string.fit, new int[]{R.string.fit_page, R.string.fit_width, R.string.fit_crop}, fixedFit(), i -> {
                    entry.fit = i;
                    pdfLinks.clear();
                    applyFixedOptions();
                    loadLinks(pageView.getPage());
                });
            }
            choices(R.string.colors, new int[]{R.string.colors_normal, R.string.colors_invert}, fixedInvert() ? 1 : 0, i -> { entry.invert = i; applyFixedOptions(); });
            TextView def = new TextView(this);
            def.setText(comic ? R.string.default_comics : R.string.default_docs);
            def.setTextSize(14);
            Chrome.chip(this, def, palette, false);
            LinearLayout.LayoutParams defParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            defParams.topMargin = dp(12);
            panel.addView(def, defParams);
            def.setOnClickListener(v -> {
                String k = comic ? "comic" : "doc";
                if (entry.mode >= 0) prefs.put(k + "Mode", entry.mode);
                if (entry.fit >= 0) {
                    if (!comic) prefs.put("docFit", entry.fit);
                    prefs.put(k + "FitWidth", entry.fit == 1);
                }
                if (comic && entry.dir >= 0) prefs.put("comicRtl", entry.dir == 1);
                Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
            });
            section(R.string.panel_screen);
        }
        choices(R.string.spread, new int[]{R.string.spread_auto, R.string.spread_off, R.string.spread_on},
                prefs.spread(), i -> {
                    prefs.put("spread", i);
                    if (flowView != null) flowView.setSpreadMode(i);
                    if (pageView != null) pageView.setSpreadMode(i);
                    updateLabels();
                });
        stepper(R.string.brightness, brightnessLabel(), d -> {
            prefs.put("brightness", Light.step(prefs.brightness(), d));
            applyBrightness();
            return brightnessLabel();
        });
        toggle(R.string.show_status, showStatus, on -> {
            prefs.put(doc.comic ? "comicStatus" : "status", on);
            showStatus = on;
            refreshStatus();
            buildPanel();
        });
        if (showStatus) {
            toggle(R.string.show_clock, prefs.b("clock", false), on -> { prefs.put("clock", on); refreshStatus(); });
            toggle(R.string.show_eta, prefs.b("eta", false), on -> { prefs.put("eta", on); refreshStatus(); });
        }
        choices(R.string.rotation, new int[]{R.string.rotation_auto, R.string.rotation_portrait, R.string.rotation_landscape},
                prefs.orientation(), i -> { prefs.put("orientation", i); applyOrientation(); });
    }

    private void section(int res) {
        TextView t = new TextView(this);
        t.setText(res);
        t.setTextColor(palette.accent);
        t.setTypeface(Typefaces.medium(this));
        t.setTextSize(12);
        t.setAllCaps(true);
        t.setLetterSpacing(.12f);
        t.setPadding(0, dp(18), 0, dp(4));
        panel.addView(t);
    }

    private TextView label(int res) {
        TextView t = new TextView(this);
        t.setText(res);
        Chrome.muted(this, t, palette);
        t.setTextSize(13);
        t.setPadding(0, dp(12), 0, dp(6));
        panel.addView(t);
        return t;
    }

    private void choices(int labelRes, int[] options, int selected, IntPick pick) {
        String[] s = new String[options.length];
        for (int i = 0; i < s.length; i++) s[i] = getString(options[i]);
        choicesText(labelRes, s, selected, pick);
    }

    private void choicesText(int labelRes, String[] options, int selected, IntPick pick) {
        label(labelRes);
        boolean scrolling = options.length > 3;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        List<TextView> views = new ArrayList<>();
        for (int i = 0; i < options.length; i++) {
            TextView t = new TextView(this);
            t.setText(options[i]);
            t.setTextSize(13);
            t.setMaxLines(2);
            if (scrolling) t.setMinWidth(dp(88));
            LinearLayout.LayoutParams lp = scrolling
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            lp.setMarginEnd(i < options.length - 1 ? dp(6) : 0);
            row.addView(t, lp);
            views.add(t);
            final int idx = i;
            t.setOnClickListener(v -> {
                for (int k = 0; k < views.size(); k++) Chrome.chip(this, views.get(k), palette, k == idx);
                pick.pick(idx);
            });
            Chrome.chip(this, t, palette, i == selected);
        }
        if (scrolling) {
            HorizontalScrollView scroller = new HorizontalScrollView(this);
            scroller.setHorizontalScrollBarEnabled(false);
            scroller.addView(row);
            panel.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else panel.addView(row);
    }

    interface Step {
        String step(int delta);
    }

    private void stepper(int labelRes, String value, Step step) {
        label(labelRes);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView minus = new TextView(this), val = new TextView(this), plus = new TextView(this);
        minus.setText("−");
        plus.setText("+");
        val.setText(value);
        for (TextView t : new TextView[]{minus, plus}) {
            t.setTextSize(22);
            Chrome.chip(this, t, palette, false);
        }
        Chrome.body(this, val, palette);
        val.setTextSize(15);
        val.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams minusParams = new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT);
        minusParams.setMarginEnd(dp(8));
        LinearLayout.LayoutParams plusParams = new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT);
        plusParams.setMarginStart(dp(8));
        row.addView(minus, minusParams);
        row.addView(val, new LinearLayout.LayoutParams(0, dp(48), 1));
        row.addView(plus, plusParams);
        minus.setOnClickListener(v -> val.setText(step.step(-1)));
        plus.setOnClickListener(v -> val.setText(step.step(1)));
        panel.addView(row);
    }

    interface BoolPick {
        void pick(boolean v);
    }

    private void toggle(int labelRes, boolean on, BoolPick pick) {
        Switch s = new Switch(this);
        s.setText(labelRes);
        Chrome.body(this, s, palette);
        s.setTextSize(15);
        s.setMinHeight(dp(48));
        s.setChecked(on);
        s.setPadding(0, dp(8), 0, dp(4));
        s.setOnCheckedChangeListener((b, v) -> pick.pick(v));
        panel.addView(s);
    }

    // ---- dialogs ----------------------------------------------------------------------------------

    private void showMore(View anchor) {
        android.view.ContextThemeWrapper themed = new android.view.ContextThemeWrapper(this,
                palette.night ? R.style.AppTheme_Dark : R.style.AppTheme_Light);
        PopupMenu m = new PopupMenu(themed, anchor);
        m.getMenu().add(0, 1, 0, pageView != null ? R.string.go_to_page : R.string.go_to_percent);
        m.getMenu().add(0, 3, 0, R.string.bookmark);
        m.getMenu().add(0, 4, 0, R.string.bookmarks);
        m.getMenu().add(0, 2, 0, R.string.book_info);
        m.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) showGoTo();
            else if (item.getItemId() == 3) addBookmark();
            else if (item.getItemId() == 4) showBookmarks();
            else showInfo();
            return true;
        });
        m.show();
    }

    private void showGoTo() {
        AlertDialog.Builder b = dialog();
        EditText input = new EditText(b.getContext());
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(pageView != null ? "1 - " + pageView.getCount() : "0 - 100");
        FrameLayout box = new FrameLayout(b.getContext());
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        AlertDialog d = b.setTitle(pageView != null ? R.string.go_to_page : R.string.go_to_percent).setView(box)
                .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                    try {
                        int v = Integer.parseInt(input.getText().toString().trim());
                        if (pageView != null) pageView.goTo(v - 1, 0);
                        else if (flowView != null) flowView.seek(Math.max(0, Math.min(100, v)) / 100f);
                    } catch (NumberFormatException ignored) {}
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private void addBookmark() {
        if (entry == null) return;
        final String pos = currentPos();
        if (pos == null) return;
        saveMark(pos, bookmarkLabel(), false);
    }

    private void saveMark(String pos, String auto, boolean note) {
        List<Marks.Mark> existing = Marks.read(entry.marks);
        if (existing.size() >= Marks.MAX) {
            boolean replacing = false;
            for (Marks.Mark mark : existing) if (pos.equals(mark.pos)) replacing = true;
            if (!replacing) {
                Toast.makeText(this, R.string.bookmarks_full, Toast.LENGTH_LONG).show();
                return;
            }
        }
        AlertDialog.Builder b = dialog();
        EditText input = new EditText(b.getContext());
        if (note) {
            input.setMaxLines(4);
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(Marks.MAX_NOTE)});
        } else {
            input.setSingleLine(true);
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(Marks.MAX_LABEL)});
            input.setText(auto);
        }
        input.setHint(note ? R.string.note_optional : R.string.bookmark_name);
        input.setSelection(input.getText().length());
        FrameLayout box = new FrameLayout(b.getContext());
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        if (note) b.setMessage(auto);
        AlertDialog d = b.setTitle(note ? R.string.highlight_note : R.string.bookmark).setView(box)
                .setPositiveButton(android.R.string.ok, (dlg, w) -> {
                    String text = input.getText().toString();
                    library.edit(() -> entry.marks = Marks.write(note
                                    ? Marks.add(existing, pos, auto, text, auto, System.currentTimeMillis())
                                    : Marks.add(existing, pos, text, "", auto, System.currentTimeMillis())),
                            getString(R.string.bookmark_added));
                    if (flowView != null) flowView.setMarks(entry.marks);
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private void showBookmarks() {
        if (entry == null) return;
        final List<Marks.Mark> marks = new ArrayList<>(Marks.read(entry.marks));
        if (marks.isEmpty()) {
            Toast.makeText(this, R.string.no_bookmarks, Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder b = dialog();
        final ListView list = new ListView(b.getContext());
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(b.getContext(), android.R.layout.simple_list_item_1, labels(marks));
        list.setAdapter(adapter);
        final AlertDialog d = b.setTitle(R.string.bookmarks).setView(list)
                .setNeutralButton(R.string.export_notes, (dlg, w) -> exportNotes())
                .setNegativeButton(android.R.string.cancel, null).create();
        list.setOnItemClickListener((p, v, pos, id) -> {
            jump(marks.get(pos).pos);
            d.dismiss();
            showUi(false);
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            dialog().setTitle(R.string.delete_bookmark).setMessage(marks.get(pos).label)
                    .setPositiveButton(R.string.delete, (dlg, w) -> {
                        marks.remove(pos);
                        library.edit(() -> entry.marks = Marks.write(marks));
                        if (flowView != null) flowView.setMarks(entry.marks);
                        if (marks.isEmpty()) d.dismiss();
                        else {
                            adapter.clear();
                            adapter.addAll(labels(marks));
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null).show();
            return true;
        });
        d.show();
    }

    private void exportNotes() {
        if (entry == null) return;
        String base = entry.title == null || entry.title.trim().isEmpty() ? "notes"
                : entry.title.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/markdown").putExtra(Intent.EXTRA_TITLE, base + "-notes.md");
        try {
            startActivityForResult(i, REQ_EXPORT_NOTES);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    private static List<String> labels(List<Marks.Mark> marks) {
        List<String> s = new ArrayList<>();
        for (Marks.Mark m : marks) {
            String title = m.label == null || m.label.isEmpty() ? m.pos : m.label;
            String item = m.pos.split(":").length == 5 ? "✎  " + title : title;
            if (m.note != null && !m.note.isEmpty()) item += "\n" + m.note;
            s.add(item);
        }
        return s;
    }

    private void jump(String pos) {
        if (pos == null) return;
        try {
            String[] p = pos.split(":");
            if (pageView != null && p.length >= 2 && "p".equals(p[0])) {
                float off = p.length > 2 ? Float.parseFloat(p[2]) : 0;
                pageView.goTo(Integer.parseInt(p[1]), off);
            } else if (flowView != null && p.length >= 3 && "c".equals(p[0])) {
                float frac = p.length > 3 ? Float.parseFloat(p[3]) : 0;
                flowView.goPos(Integer.parseInt(p[1]), Integer.parseInt(p[2]), frac);
            }
            updateLabels();
            scheduleSave();
        } catch (RuntimeException ignored) {}
    }

    private void showInfo() {
        if (doc == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.info_title)).append(": ").append(doc.title).append('\n');
        if (doc.author != null) sb.append(getString(R.string.info_author)).append(": ").append(doc.author).append('\n');
        sb.append(getString(R.string.info_format)).append(": ").append(doc.format).append('\n');
        if (pageView != null) sb.append(getString(R.string.info_pages)).append(": ").append(pageView.getCount()).append('\n');
        if (flowView != null) sb.append(getString(R.string.info_chapters)).append(": ").append(doc.book.chapters.size()).append('\n');
        sb.append(getString(R.string.info_file)).append(": ").append(doc.name).append('\n');
        sb.append(getString(R.string.info_size)).append(": ").append(Formatter.formatShortFileSize(this, doc.size));
        dialog().setTitle(R.string.book_info).setMessage(sb).setPositiveButton(android.R.string.ok, null).show();
    }

    private void showToc() {
        if (pageView != null && doc != null && doc.pdfToc != null && !doc.pdfToc.isEmpty()) {
            showPdfToc(doc.pdfToc);
            return;
        }
        if (flowView == null || flowView.book() == null) return;
        final List<FlowBook.TocEntry> toc = flowView.book().toc;
        if (toc.isEmpty()) {
            Toast.makeText(this, R.string.no_toc, Toast.LENGTH_SHORT).show();
            return;
        }
        int current = 0;
        for (int i = 0; i < toc.size(); i++) if (toc.get(i).chapter >= 0 && toc.get(i).chapter <= flowView.chapter()) current = i;
        final int sel = current;
        AlertDialog.Builder b = dialog();
        ArrayAdapter<FlowBook.TocEntry> a = new ArrayAdapter<FlowBook.TocEntry>(b.getContext(), android.R.layout.simple_list_item_1, toc) {
            @Override public View getView(int pos, View v, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, v, parent);
                FlowBook.TocEntry e = getItem(pos);
                t.setText(e.title);
                t.setPadding(dp(20 + 16 * Math.min(e.depth, 5)), dp(4), dp(16), dp(4));
                t.setTypeface(null, pos == sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                t.setAlpha(e.chapter < 0 ? 0.6f : 1f);
                return t;
            }
        };
        AlertDialog d = b.setTitle(R.string.contents).setAdapter(a, (dlg, which) -> {
            FlowBook.TocEntry e = toc.get(which);
            int ch = e.chapter;
            for (int k = which + 1; ch < 0 && k < toc.size(); k++) ch = toc.get(k).chapter;
            if (ch >= 0) {
                flowView.goChapter(ch, e.chapter >= 0 ? e.anchor : null);
                showUi(false);
            }
        }).setNegativeButton(android.R.string.cancel, null).create();
        d.show();
        d.getListView().setSelection(Math.max(0, sel - 3));
    }

    private void showPdfToc(List<PdfToc.Entry> toc) {
        int current = 0;
        for (int i = 0; i < toc.size(); i++) if (toc.get(i).page >= 0 && toc.get(i).page <= pageView.getPage()) current = i;
        final int sel = current;
        AlertDialog.Builder b = dialog();
        ArrayAdapter<PdfToc.Entry> a = new ArrayAdapter<PdfToc.Entry>(b.getContext(), android.R.layout.simple_list_item_1, toc) {
            @Override public View getView(int pos, View v, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, v, parent);
                PdfToc.Entry e = getItem(pos);
                t.setText(e.title);
                t.setPadding(dp(20 + 16 * Math.min(e.depth, 5)), dp(4), dp(16), dp(4));
                t.setTypeface(null, pos == sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                t.setAlpha(e.page < 0 ? 0.6f : 1f);
                return t;
            }
        };
        AlertDialog d = b.setTitle(R.string.contents).setAdapter(a, (dlg, which) -> {
            int pg = toc.get(which).page;
            for (int k = which + 1; pg < 0 && k < toc.size(); k++) pg = toc.get(k).page;
            if (pg >= 0) {
                pageView.goTo(pg, 0);
                showUi(false);
            }
        }).setNegativeButton(android.R.string.cancel, null).create();
        d.show();
        d.getListView().setSelection(Math.max(0, sel - 3));
    }

    private void showSearch() {
        AlertDialog.Builder b = dialog();
        android.content.Context c = b.getContext();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText input = new EditText(c);
        input.setSingleLine(true);
        input.setHint(R.string.search_hint);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        ProgressBar spinner = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        spinner.setIndeterminate(true);
        spinner.setVisibility(View.INVISIBLE);
        ListView list = new ListView(c);
        final List<Object[]> hits = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(c, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        box.addView(input);
        box.addView(spinner, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        final AlertDialog d = b.setTitle(R.string.search).setView(box).setNegativeButton(android.R.string.cancel, null).create();
        // Each search has its own cancel flag: a new search or closing the dialog stops the old one.
        final AtomicBoolean[] running = {null};
        final String[] query = {null};
        d.setOnDismissListener(x -> {
            if (running[0] != null) running[0].set(true);
        });
        list.setOnItemClickListener((p, v, pos, id) -> {
            Object[] h = hits.get(pos);
            if (flowView != null) flowView.goFind((Integer) h[0], query[0], (Integer) h[1], (String) h[2]);
            else if (pageView != null) {
                pageView.goTo((Integer) h[0], 0);
                @SuppressWarnings("unchecked") List<RectF> rects = (List<RectF>) h[1];
                pageView.highlight((Integer) h[0], rects);
            }
            d.dismiss();
            showUi(false);
        });
        input.setOnEditorActionListener((v, action, ev) -> {
            String q = input.getText().toString().trim();
            if (q.isEmpty()) return true;
            query[0] = q;
            hits.clear();
            adapter.clear();
            spinner.setVisibility(View.VISIBLE);
            final int token = q.hashCode() ^ (int) System.nanoTime();
            if (running[0] != null) running[0].set(true);
            final AtomicBoolean cancel = new AtomicBoolean();
            running[0] = cancel;
            list.setTag(token);
            new Thread(() -> runSearch(q, hits, adapter, spinner, list, token, cancel), "search").start();
            return true;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
    }

    private void runSearch(String q, List<Object[]> hits, ArrayAdapter<String> adapter, ProgressBar spinner, ListView list, int token, AtomicBoolean cancel) {
        // Locale-independent, like JavaScript's toLowerCase() used by the page.
        String lq = q.toLowerCase(Locale.ROOT);
        int found = 0;
        try {
            if (flowView != null && doc != null && doc.book != null) {
                FlowBook b = doc.book;
                for (int ch = 0; ch < b.chapters.size() && !cancel.get() && found < 300; ch++) {
                    String text = b.chapterText(ch);
                    String lower = text.toLowerCase(Locale.ROOT);
                    if (lower.length() != text.length()) lower = text; // keep snippet offsets valid
                    int n = 0;
                    List<Object[]> batch = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    for (int i = lower.indexOf(lq); i >= 0 && found < 300; i = lower.indexOf(lq, i + Math.max(1, lq.length()))) {
                        batch.add(new Object[]{ch, n++, FlowView.matchContext(lower, i)});
                        labels.add(snippet(text, i, q.length()));
                        found++;
                    }
                    if (!batch.isEmpty()) postHits(hits, adapter, list, token, batch, labels);
                }
            } else if (doc != null && doc.pages instanceof PdfSource && PdfSource.canSearch()) {
                PdfSource pdf = (PdfSource) doc.pages;
                for (int p = 0; p < pdf.count() && !cancel.get() && found < 300; p++) {
                    List<RectF> rects = pdf.search(p, q);
                    if (rects.isEmpty()) continue;
                    String text = pdf.text(p);
                    String lower = text.toLowerCase(Locale.ROOT);
                    int i = lower.length() == text.length() ? lower.indexOf(lq) : -1;
                    List<Object[]> batch = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    batch.add(new Object[]{p, rects});
                    labels.add(getString(R.string.page_n, p + 1) + "   " + (i >= 0 ? snippet(text, i, q.length()) : ""));
                    found++;
                    postHits(hits, adapter, list, token, batch, labels);
                }
            }
        } catch (Throwable ignored) {}
        final int total = found;
        handler.post(() -> {
            if (!Integer.valueOf(token).equals(list.getTag())) return;
            spinner.setVisibility(View.INVISIBLE);
            if (total == 0) Toast.makeText(this, R.string.no_results, Toast.LENGTH_SHORT).show();
        });
    }

    private void postHits(List<Object[]> hits, ArrayAdapter<String> adapter, ListView list, int token, List<Object[]> batch, List<String> labels) {
        handler.post(() -> {
            if (!Integer.valueOf(token).equals(list.getTag())) return;
            hits.addAll(batch);
            adapter.addAll(labels);
        });
    }

    private static String snippet(String text, int at, int len) {
        int s = Math.max(0, at - 40), e = Math.min(text.length(), at + len + 60);
        String t = text.substring(s, e).replaceAll("\\s+", " ").trim();
        return (s > 0 ? "…" : "") + t + (e < text.length() ? "…" : "");
    }
}
