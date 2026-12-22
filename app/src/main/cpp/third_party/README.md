# Vendored native archive sources

Only the sources needed for read-only RAR 4 / RAR 5 and 7z comic decoding are kept here so
Android builds need no network access and no external runtime libraries beyond Android's
system `libz.so`. All original copyright headers and license files are preserved.

## libarchive (`libarchive/`)

- Upstream: https://github.com/libarchive/libarchive
- Release: 3.8.1 (tag `v3.8.1`)
- Tarball: https://codeload.github.com/libarchive/libarchive/tar.gz/refs/tags/v3.8.1
- Tarball SHA-256: `ad5dfe0d9a5999494c445b9bc3271d84160950bb1790cf892fb132f563d036b6`
- License: BSD-2-Clause (see `libarchive/COPYING` and per-file headers). The BLAKE2 reference
  files are triple-licensed CC0 1.0 / OpenSSL / Apache-2.0 at the user's option; Recto selects
  CC0 1.0. PPMd (`archive_ppmd7.c`) is public domain (Igor Pavlov / Dmitry Shkarin file headers).
- Selected `.c` files: 18 read/entry/string/core files plus the RAR, RAR5, and "none" filter
  readers. `libarchive/` also contains their transitive internal/public headers plus
  `android_lf.h` from `contrib/android/include`.
- Compiled with Recto's `app/src/main/cpp/la_config.h` (`PLATFORM_CONFIG_H`), derived from
  upstream `contrib/android/config/android.h` with `HAVE_LIBLZMA` disabled and explicit
  `HAVE_DECL_INT32_MAX`, `HAVE_DECL_INT32_MIN`, `HAVE_DECL_UINT64_MIN` (avoiding macro redefinitions).
  Only `archive_read_support_format_rar` and `archive_read_support_format_rar5` are registered.
  The JNI bridge sets each `archive` handle's `current_code` to `"UTF-8"` so filename conversion
  targets UTF-8 directly without `nl_langinfo` (Android API 26+) or process-locale dependence.

## LZMA SDK (`lzmasdk/`)

- Upstream: https://github.com/ip7z/7zip (LZMA SDK download linked from https://www.7-zip.org/sdk.html)
- Release: LZMA SDK 26.06 (`lzma2606.7z`)
- SHA-256 of `lzma2606.7z`: `1d9da340870b12712e9068be178a4436fbad785486b62aed6e2aa88ea1e3bb65`
- License: public domain (see `lzmasdk/LICENSE.txt` and per-file headers).
- Selected `.c` files from upstream `C/`: `7zArcIn.c`, `7zBuf.c`, `7zCrc.c`, `7zCrcOpt.c`,
  `7zDec.c`, `7zStream.c`, `Bcj2.c`, `Bra.c`, `Bra86.c`, `CpuArch.c`, `Delta.c`, `Lzma2Dec.c`,
  `LzmaDec.c` (13 files), plus their transitive local headers (`Precomp.h` included).
- Compiled without `Z7_PPMD_SUPPORT` and without AES/encryption decoders; supported methods are
  Copy, LZMA, and LZMA2 with the standard branch/Delta filters. Encrypted folders are rejected
  at open time by the JNI bridge.
