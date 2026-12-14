# Recto

A minimal, fast, low-memory reader for Android for **books, comics, manga and documents**.
It is free software (GPL-3.0-or-later) and has **no dependencies, no ads, no tracking and no
network permission at all**.

The whole app is a ~280 KB APK. It runs on Android 5.0 and newer (API 21+) and is tested on
Android 7.0 and Android 16.

<p>
<img src="docs/library.jpg" width="160" alt="Library">
<img src="docs/epub-light.jpg" width="160" alt="EPUB">
<img src="docs/epub-settings.jpg" width="160" alt="Text settings">
<img src="docs/pdf.jpg" width="160" alt="PDF">
<img src="docs/manga.jpg" width="160" alt="Manga">
<img src="docs/webtoon.jpg" width="160" alt="Webtoon">
</p>

## Formats

| Kind | Formats | Notes |
|---|---|---|
| Books | EPUB 2/3, MOBI, AZW, AZW3 (KF8), PRC, FB2, FB2.ZIP, TXT | Reflowable: themes, fonts, size, spacing, margins, hyphenation, paged or scrolling |
| Comics & manga | CBZ/ZIP, CBR (RAR 4/5, stored), CBT/TAR, fixed-layout EPUB, JPEG/PNG/WebP/GIF/BMP/HEIF/AVIF | Paged or continuous (webtoon), left-to-right or right-to-left, `ComicInfo.xml` manga flag |
| Documents | PDF, DOCX, ODT, Markdown, HTML | PDF via the system PDF engine. Search and links on Android 15+ |

## Features

* Paper, Atelier and Black library themes. Switch between a compact list and a grid, with three
  cover sizes. Thumbnails use embedded covers, first pages or the opening text of the book.
  Added folders refresh when you open Recto or return from another app. Going straight back
  from reading skips the scan. Pull down or choose **Rescan** to refresh manually. **Deep scan**
  checks all levels beyond the usual ten. Tap a folder warning to grant access again. Tap **All**
  to clear search and collection filters. **Recent** includes newly added books and recent reads.
* "Open with" from any file manager, `content://` and `file://`.
* Remembers the position in every book, including across font size changes and rotation
  (the reading position is anchored to a character, so it never drifts). Bookmarks keep
  extra positions in the same book, with a name, and jump back to them. Select text in a
  reflowable book to highlight it and optionally add a note, keeping both quote and note. Find
  highlights under Bookmarks and export them as Markdown.
* Long-press a book or use the selection menu to mark books read or unread. Reset progress
  clears the saved position and keeps bookmarks. The reader can remember text settings per book.
* Removing a book from a watched folder hides it from the shelf across scans. Choose
  **Restore hidden books** in the shelf menu to bring it back with its progress and notes.
* **Reading backup** exports progress, bookmarks, notes and settings to a plain JSON file.
  Keep it private. Add the books before restoring. Files, folder permissions and custom fonts
  stay on the original device. Ambiguous matches are skipped. Recto also keeps the previous
  library save locally for automatic recovery. If a save fails or exceeds 32 MiB, Recto
  warns you and keeps the last readable copy.
* Library sort (recent, title, author, progress), filters for new, reading, finished and favorite
  books, custom collections, subfolder series grouping, multi-select actions and a compact list view.
* Edit titles and authors, choose or regenerate covers, inspect file locations and find possible
  duplicates. Folder scans update moved file locations without losing reading positions.
* Tap left/right edge or swipe to turn pages, tap the middle for the menu; volume keys and
  keyboard / D-pad / page keys turn pages too. Page turn animations can be switched off (e-ink).
* Pinch or double-tap zoom with sharp re-rendering, long webtoon strips rendered in tiles.
* **Two pages like an open book on large screens**: unfolding a foldable (e.g. Honor Magic V3,
  Galaxy Z Fold, Pixel Fold) or using a tablet in landscape switches books, PDFs and comics to two
  pages side by side; folding it back returns to one page, keeping the reading position. The first
  page of a PDF / comic stays alone like a cover, landscape pages stay alone and manga pairs read
  right to left. Setting *Two pages*: *Large screen* (default), *Off*, or *Landscape too* (also
  phones in landscape).
* Reading brightness can follow the system or stay at a chosen level. Settings can enable a
  vertical brightness swipe at the left edge and opening the next numbered comic in the same
  folder on a forward turn past the end. The reader panel controls the clock, battery, progress
  and approximate time remaining. One custom font
  (TTF, OTF or WOFF) can be used for reflowable books; it is copied into the app and
  served only inside the page, with no file path exposed.
* Reflowable books: Paper / Sepia / Atelier / Black themes, book, system or custom fonts, line spacing,
  margins, justification, hyphenation, paged (CSS columns) or scroll mode, table of contents,
  full-text search, internal links and footnotes with "back".
* PDF: continuous or paged, fit width / page / auto margin-crop, table of contents (unencrypted PDFs),
  dark mode inversion (hue-preserving), page links, search with highlights (Android 15+),
  password-protected files (Android 15+).
* Text encoding detection for TXT files (UTF-8/16, windows-1250/1251/1252 and others).
* English and Polish UI.

## Download

Pre-built APKs are available on the **[Releases](https://github.com/KubeKoslaw/recto/releases/latest)** page:
* **[apk-debug.apk](https://github.com/KubeKoslaw/recto/releases/latest/download/apk-debug.apk)** (Debug build)
* **[app-release.apk](https://github.com/KubeKoslaw/recto/releases/latest/download/app-release.apk)** (Optimized release build)

## Install

Build it (below) and install `app/build/outputs/apk/release/app-release.apk`, e.g. with
`adb install app/build/outputs/apk/release/app-release.apk`.

## Build

Requirements: JDK 17 or newer and the Android SDK (platform 36, build tools are fetched automatically).

```sh
echo "sdk.dir=$HOME/Android/Sdk" > local.properties   # or set ANDROID_HOME
./gradlew assembleRelease      # minified, signed release APK (~280 KB)
./gradlew assembleDebug        # debug build
./gradlew test lint            # unit tests and lint
```

Without further setup the release APK is signed with your local debug key so it installs right away.
To sign with your own key create `keystore.properties` (it is git-ignored):

```properties
storeFile=release.jks
storePassword=...
keyAlias=recto
keyPassword=...
```

Parser tests can also run against real files: `RECTO_SAMPLES=/path/to/samples ./gradlew test`
(see `ArchiveTest` / `BooksTest` for the file names, e.g. Project Gutenberg EPUB / AZW3 / MOBI downloads).

## How it works

Plain Java and the Android framework only: no AndroidX, no Kotlin runtime, no native code.

* **Fixed layout** (`fixed/`): `PageView` is one custom view that draws pages rendered on a single
  background thread at exactly screen resolution. Tall pages are split into bands and zoomed views
  get a sharp "patch" of the visible area. The bitmap cache is bounded by the device memory class
  and prefetching never exceeds it. PDF pages come from the platform `PdfRenderer` (PDFium);
  images use power-of-two subsampling and `BitmapRegionDecoder`.
* **Reflowable** (`flow/`): every format is turned into HTML chapters (`EpubBook`, `MobiBook`,
  `Fb2Book`, `OfficeBooks`, `TextBooks`) and shown one chapter at a time in a WebView paginated
  with CSS columns (`assets/reader.js`). Content is served only through request interception: no
  file access, no network, and book scripts are blocked by a Content-Security-Policy.
* **Screen** (`screen/`): `Spread` decides between one and two pages from the size of the reader's
  window in dp (shorter side at least 600 dp and close to square or landscape), so it follows
  folding, rotation and split screen without a hinge sensor or Jetpack WindowManager. `PageView`
  pairs pages into spreads that meet at the centre (the fold); `reader.js` lays out two CSS columns
  per screen with the gutter in the middle.
* **Archives** (`io/`): small ZIP (incl. ZIP64), TAR and RAR readers working with positional reads
  on the file descriptor, so nothing is extracted or copied (streams from cloud providers are
  copied to the cache once).

## Limitations

* **Compressed RAR** (most CBR files are stored uncompressed and work) - RAR decompression is not
  available under a free license. Convert such files to CBZ. **CB7 / 7z** is not supported either.
* **DRM-protected** books (Kindle, Adobe) cannot be opened. **DjVu** and **XPS** are not supported.
* PDF search, links and passwords need Android 15+ (that is when the system API gained them).
  PDF tables of contents are read from unencrypted PDFs without non-deflate custom filters.
* Android 8 and older ship an old PDF engine that may draw some PDFs without text
  (for example ones using certain embedded LaTeX fonts). Newer Android versions are fine.
* Android 11+ does not allow choosing the root of the storage or the `Download` folder itself
  as a library folder; pick a subfolder (for example `Download/Books`).

## License

GPL-3.0-or-later, see [LICENSE](LICENSE). Icons are Material Design icons (Apache-2.0).
