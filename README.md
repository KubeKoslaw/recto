# Recto

A small, offline reader for Android. Open a book, comic or document, read it full screen,
and pick up where you left off. Your files stay in the folders you chose.

Recto has **no ads, tracking, accounts or internet permission**. The app uses the Android
framework with no AndroidX, Kotlin or Maven runtime dependencies. It bundles a small C decoder
for compressed RAR and 7z archives; the universal release APK (all four ABIs) is about 675 KiB.

**[Download the APK](https://github.com/KubeKoslaw/recto/releases/latest/download/app-release.apk)** ·
[Release notes](https://github.com/KubeKoslaw/recto/releases) ·
[Formats](#supported-formats) · [Build from source](#build-from-source)

Android 5.0 and newer (API 21+) · English and Polish · GPL-3.0-or-later

<p>
  <a href="docs/cover-grid.jpg"><img src="docs/cover-grid.jpg" width="32%" alt="Library sorted by progress, with Alice’s Adventures in Wonderland ready to resume at 45%"></a>
  <a href="docs/reading-settings.jpg"><img src="docs/reading-settings.jpg" width="32%" alt="Reading settings over a chapter in the Atelier theme, with serif type at 120% and 1.4 line spacing"></a>
  <a href="docs/bookmarks.jpg"><img src="docs/bookmarks.jpg" width="32%" alt="Bookmarks in Moby-Dick showing a saved passage, a note and the Export Markdown action"></a>
</p>

*Cover grid, reading settings and bookmarks. Captured on an Android 14 emulator with books
from [Project Gutenberg](https://www.gutenberg.org/). Tap a screenshot to enlarge it.*

## Start reading

1. Download **app-release.apk** from [the latest release](https://github.com/KubeKoslaw/recto/releases/latest)
   and open it on your Android device. If Android asks, allow your browser or file manager to install the APK.
2. Choose **Open file** for a single book or **Add folder** for a whole shelf. On Android 11 and
   newer, choose a subfolder such as `Download/Books` instead of the storage root or `Download` itself.
3. Tap a cover to read. Swipe or tap an edge to turn a page. Tap the middle to show the controls.
   When you come back, **Continue reading** opens your last book at the saved position.

You can also choose **Open with → Recto** in a file manager. To add more books from the shelf, tap **+**.

## Supported formats

| Kind | Files | How they open |
| --- | --- | --- |
| Books | EPUB 2/3, MOBI, AZW, AZW3 (KF8), PRC, FB2, FB2.ZIP, FBZ, TXT | Adjustable text in pages or a continuous scroll. TXT encoding is detected automatically. |
| Comics and manga | CBZ/ZIP, CBT/TAR, CBR (RAR 4 and RAR 5, stored or compressed, unencrypted single volume; solid RAR5), CB7/7z (LZMA/LZMA2), fixed-layout EPUB | Page by page or as a continuous strip. Recto reads the manga flag in `ComicInfo.xml`. |
| PDF | PDF, including password-protected files on Android 15+ | Whole page, fit to width or crop blank margins. Search and page links also need Android 15+. |
| Text documents | DOCX, ODT, Markdown, HTML, XHTML | Text reflows to the screen. Markdown supports a subset of CommonMark. Single-file HTML cannot load external styles or images. |
| Images | JPEG, PNG, WebP, GIF, BMP, HEIF, AVIF | Open individual images directly. Decoding depends on the Android version. |

Recto cannot open DRM-protected books, encrypted or split/multi-volume archives, solid RAR4 comics,
PPMd-compressed 7z files, DjVu or XPS. Convert those files to CBZ (zip) to read them.

## Your library

- **Find a book.** Search by title or author, filter by reading status or favorites, or sort by
  recent activity, title, author or progress. Tap **All** to clear the search and filters.
- **Organize a series.** Make collections or turn on **Group shelf by subfolder**. Switch between
  a compact list and a cover grid, choose a cover size, and use Paper, Atelier or Black for the shelf.
- **Tidy up.** Long-press a book to edit its title, author or cover, inspect its location or change
  its reading status. **Reset progress** keeps bookmarks and notes. Use **Select books** for bulk
  actions and **Possible duplicates** to review similar entries.
- **Remove a book.** Removing it from the library leaves the file alone. A book from a watched
  folder stays hidden across scans. **Restore hidden books** brings it back with its reading data.

Recto checks added folders when you open the app or return from another app. Going straight back
from the reader skips the scan. Pull down or choose **Rescan** to refresh the shelf yourself.

## While you read

**Books.** Jump to a chapter from **Contents**, search the full text or follow a footnote and
press Back to return. Recto tracks your place by character when you rotate the screen or resize the type.

**Text settings.** Open **View settings** to adjust type size, spacing, margins, alignment and
hyphenation. Choose Paper, Sepia, Atelier or Black, or use **Auto** to match the app theme.
You can import one TTF, OTF or WOFF font (up to 8 MiB). Turn on **Text settings for this book only**
before changing a particular book.

**Comics and manga.** Choose **Right to left (manga)** for reading direction or **Continuous** for
webtoons. Pinch or double-tap to zoom. For a numbered series in one folder, enable
**Open next comic volume at the end** to continue with a forward page turn.

**PDFs.** Under **Fit**, choose **Crop** to make small print easier to read without changing the file.
Use the contents button on supported unencrypted PDFs. Color inversion is available for night reading.

**Tablets and foldables.** In paged mode, Recto shows two pages side by side when the window is large
and wide enough. Fold the device or narrow the window to return to a single page. In PDFs and comics,
covers and wide pages stand alone. Manga pairs read right to left. Under **Two pages (book)**, choose
**Off** for single pages or **Landscape too** to allow spreads on landscape phones.

**Controls.** Volume keys, a keyboard or a D-pad can turn pages. In **Settings**, disable animations
for e-ink or enable **Swipe left edge for brightness**. In the reader, choose whether to show the
clock, battery, progress and estimated reading time.

## Bookmarks, highlights and notes

- To save a position, tap the middle of the page and choose **⋮ → Bookmark**. Give it a name or keep the suggested one.
- In a reflowable book, select a passage and tap **Highlight and note**. The note is optional.
- Open **⋮ → Bookmarks** to jump to a saved place. Long-press an entry to delete it.
- Choose **Export Markdown** there to save the book’s annotations as a readable text file.

## Back up or move to another device

1. On the library screen, choose **⋮ → Reading backup → Export reading data**. Keep the JSON file
   private. It contains reading positions, bookmarks, highlighted text, notes and settings.
2. Copy your books separately. On the new device, add the books or folders to Recto first.
   Grant folder access again and reimport any custom font.
3. Choose **⋮ → Reading backup → Restore reading data** and select the JSON file.
   Restoring replaces settings and the reading data for matching books. Recto skips ambiguous matches.

Recto has no internet permission. If you select a file from a cloud provider, that provider can
fetch it for Android. Android’s own [backup rules](app/src/main/res/xml/data_extraction_rules.xml)
also allow the library and preferences to be included in system backups and device transfers.

## Troubleshooting

| Problem | What to try |
| --- | --- |
| A book is missing | Tap **All**, then **Rescan**. For folders more than ten levels deep, choose **Deep scan**. Open standalone images and generic ZIP or TAR archives directly. |
| A folder is unavailable | Tap the folder warning to grant access again. If a file moved, rescan or open it again from your file manager. |
| A large comic is slow | Enable **Low memory mode for comics** in **Settings**. |
| A PDF is missing text | On Android 8 and older, the system PDF renderer can have trouble with embedded fonts. Try the same file on a newer Android version. |
| The library won’t save | Check free space. Recto keeps the previous save for recovery and warns if the library exceeds its 32 MiB save limit. |

If the problem persists, [open an issue](https://github.com/KubeKoslaw/recto/issues/new) with the
Recto version, Android version, file format, steps to reproduce and what you expected to see.
Leave private books, notes and backup files out of the report.

## Build from source

Use a **JDK** (17 or newer, CI uses 21) and the **Android SDK** with platform 36, NDK
`28.2.13676358` and CMake `3.22.1` (AGP downloads missing SDK packages when licenses are accepted,
or install them with `sdkmanager`). Set `ANDROID_HOME` to the SDK directory or set `sdk.dir` in
`local.properties`. Run the Gradle wrapper from the repository root.

```sh
./gradlew check assembleDebug assembleRelease
```

This runs unit tests and Android lint and builds both APKs. On Linux with system `cmake` and a C
compiler, unit tests also build a host copy of the C decoder and run the RAR/7z fixture tests on
the JVM (those native tests skip automatically where host build tools are unavailable). Use
`gradlew.bat` on Windows.
Prebuilt [debug](https://github.com/KubeKoslaw/recto/releases/latest/download/apk-debug.apk)
and [release](https://github.com/KubeKoslaw/recto/releases/latest/download/app-release.apk) APKs are also available.

| Build | Output |
| --- | --- |
| Debug | `app/build/outputs/apk/debug/app-debug.apk` |
| Optimized release | `app/build/outputs/apk/release/app-release.apk` |

With a device or emulator connected, install the local release build using
`adb install app/build/outputs/apk/release/app-release.apk`.

<details>
<summary>Signing and upgrades</summary>

Local release builds use the local debug key by default. Android requires the same signing key
for updates. A self-built APK generally cannot update an installed GitHub release. Export your
reading data before uninstalling or switching builds.

To use your own key, create a git-ignored `keystore.properties` in the repository root.
The keystore path is relative to that root.

```properties
storeFile=release.jks
storePassword=...
keyAlias=recto
keyPassword=...
```

</details>

<details>
<summary>Optional parser tests with real books</summary>

```sh
RECTO_SAMPLES=/path/to/samples ./gradlew test
```

The sample tests skip missing files. For the EPUB test, provide `alice.epub` and
`war_and_peace.epub`. See [BooksTest](app/src/test/java/org/recto/reader/BooksTest.java) and
[ArchiveTest](app/src/test/java/org/recto/reader/ArchiveTest.java) for the other filenames.

</details>

## How Recto stays small

Recto uses plain Java and Android’s built-in components, with no AndroidX or Kotlin runtime
and no bundled native rendering engine. The only bundled native code is a small C library
(`librecto_archives.so`, about 145–210 KiB stripped per ABI) for compressed RAR and 7z archives.

- [Reflowable books](app/src/main/java/org/recto/reader/flow/) become HTML chapters. A WebView
  displays one chapter at a time. [reader.js](app/src/main/assets/reader.js) lays out pages in
  CSS columns. File access is disabled and a content security policy blocks scripts from books.
- [PDFs and images](app/src/main/java/org/recto/reader/fixed/) share a page view. Android’s
  `PdfRenderer` draws PDFs. A background thread renders visible areas at reading resolution,
  splits tall pages into tiles and keeps a bounded bitmap cache.
- [Spread](app/src/main/java/org/recto/reader/screen/Spread.java) uses the window size to decide
  when two pages fit, so rotation, folding and split screen work without a hinge sensor.
- [Archive readers](app/src/main/java/org/recto/reader/io/) read ZIP, ZIP64, TAR and stored RAR
  entries directly. Compressed CBR and 7z entries decode in native C through JNI; RAR streams
  through one forward-moving native cursor and 7z caches the current solid block. Recto caches a
  stream when the file provider cannot seek within it.

## License and credits

Recto is free software under the [GNU GPL version 3 or later](LICENSE).
Material Design icons are licensed under Apache 2.0.

Native archive decoding uses [libarchive](https://github.com/libarchive/libarchive) (BSD-2-Clause;
BLAKE2 reference files used under CC0 1.0) and [LZMA SDK](https://www.7-zip.org/sdk.html) (public domain).
Vendored sources and license files are under `app/src/main/cpp/third_party/`, and full notices ship
in the APK under **⋮ → About → Licenses** and in `app/src/main/assets/third_party_notices.txt`.
[DM Sans](app/src/main/assets/fonts/DM-Sans-OFL.txt) and
[Instrument Serif](app/src/main/assets/fonts/Instrument-Serif-OFL.txt) use the SIL Open Font License 1.1.
