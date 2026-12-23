# Changelog

## 1.9.0 — 2026-12-23

- Added compressed CBR support (RAR 4 and RAR 5; non-solid RAR 4 and non-solid/solid RAR 5) and CB7/7z support (LZMA/LZMA2, solid and non-solid) through bundled C decoders (libarchive and LZMA SDK). Stored CBR entries still stream directly in Java.
- Added `.cb7` and `.7z` format detection, file-picker support, VIEW intent MIME types, and next-volume matching. Encrypted archives, split/multi-volume archives, solid RAR4, and encrypted 7z files get clear rejection messages.
- Added **Licenses** viewer to **About** with bundled third-party copyright and license notices.
- Halved fragment-heavy KF8 parse time in benchmarks (272 → 134 ms median; GC collections 70 → 10) and removed per-record PalmDOC scratch buffers, with byte-identical chapter output.
- Replaced backtracking regexes in HTML-to-text and HTML `<title>` extraction with linear-time scanners so malformed books with many unclosed comments, `<script>`/`<style>` blocks, or `<title>` tags cannot stall loading or search.

## 1.8.1 — 2026-12-20

- Redesigned the launcher icon with a turning page that stays visible when Android themed icons are enabled.
- Updated the README with new screenshots and guides to reading, taking notes and moving your library to another device.

## 1.7.0 — 2026-12-14

- Added JSON reading backup export/restore for progress, bookmarks, notes and settings, automatic `.bak` library recovery and a 32 MiB save limit safeguard.
- Added text highlights and optional notes in reflowable books, per-book text settings and the Black theme.
- Added left-edge brightness swipe, auto-opening the next comic volume, optional clock/battery/ETA status bar, reading status actions (mark read/unread, reset progress) and cover size options.
- Improved folder scanning with pull-to-refresh, deep scan, move tracking, hidden-book restoration, unreadable-folder warnings and faster text-file cover previews.
- Hardened RAR/MOBI/ZIP parsers and fixed zoom patch bitmap recycling, two-page ETA tracking, high-scale brightness swipes and synchronized library writes.

## 1.6.0 — 2026-12-01

- Added favorites, custom collections, multi-select actions and a compact library list.
- Added manual title and author editing without overwriting changes when a book is reopened.
- Added custom cover images, cover regeneration and detailed file locations.
- Added conservative duplicate detection and notifications for updated file locations.

## 1.5.0 — 2026-11-30

- Introduced Paper and Atelier themes with shared interface typography.
- Redesigned the library around front covers, horizontal titles and readable progress.
- Added a Continue reading card, book details and simpler filters and sorting.
- Reorganised reader controls into Text, Layout and Screen sections.
- Improved touch targets, large-font behaviour, dialogs and system bars.
- Made cover loading lazy and reliable when several views request the same thumbnail.
- Kept existing library data, reading positions and preferences compatible.
