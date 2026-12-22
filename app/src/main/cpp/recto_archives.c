#include <jni.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "archive.h"
#include "archive_entry.h"
#include "archive_private.h"
#include "7z.h"
#include "7zCrc.h"
#include "7zTypes.h"

#define IO_BUF_SIZE 65536
#define MAX_RAR_HEADERS_PER_SEEK 1000000
#define MAX_7Z_FILES 1000000u
#define MAX_7Z_ENTRY_BYTES (256ULL << 20)
#define MAX_7Z_BLOCK_BYTES (256ULL << 20)
#define SEVENZ_AES_METHOD_ID 0x06F10701u

typedef struct {
    JavaVM *vm;
    jobject src_global;
    jmethodID read_mid;
    jmethodID size_mid;
    jbyteArray java_buf_global;
    uint8_t *bounce;
    int64_t size;
    int64_t pos;
    int io_error;
} SeekSource;

typedef struct {
    SeekSource ss;
    struct archive *a;
    const uint8_t *blk;
    size_t blk_left;
    int headers_read;
} RarHandle;

typedef struct {
    ISeekInStream seek;
    SeekSource ss;
    CSzArEx db;
    CLookToRead2 ltr;
    UInt32 block_index;
    Byte *block_buf;
    size_t block_buf_size;
    int db_open;
} SevenZHandle;

static JNIEnv *get_env(JavaVM *vm) {
    JNIEnv *env = NULL;
    if (!vm || (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return NULL;
    return env;
}

static void throw_io(JNIEnv *env, const char *msg) {
    if (!env || (*env)->ExceptionCheck(env)) return;
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls) {
        (*env)->ThrowNew(env, cls, msg ? msg : "Archive error");
        (*env)->DeleteLocalRef(env, cls);
    }
}

static void throw_index_oob(JNIEnv *env) {
    if (!env || (*env)->ExceptionCheck(env)) return;
    jclass cls = (*env)->FindClass(env, "java/lang/IndexOutOfBoundsException");
    if (cls) {
        (*env)->ThrowNew(env, cls, "Index out of bounds");
        (*env)->DeleteLocalRef(env, cls);
    }
}

static int seek_source_init(JNIEnv *env, SeekSource *s, jobject seekable) {
    memset(s, 0, sizeof(*s));
    if ((*env)->GetJavaVM(env, &s->vm) != JNI_OK) return -1;
    jclass cls = (*env)->GetObjectClass(env, seekable);
    if (!cls) return -1;
    s->read_mid = (*env)->GetMethodID(env, cls, "read", "(J[BII)I");
    s->size_mid = (*env)->GetMethodID(env, cls, "size", "()J");
    (*env)->DeleteLocalRef(env, cls);
    if (!s->read_mid || !s->size_mid) return -1;

    s->src_global = (*env)->NewGlobalRef(env, seekable);
    jbyteArray local_buf = (*env)->NewByteArray(env, IO_BUF_SIZE);
    if (local_buf) {
        s->java_buf_global = (*env)->NewGlobalRef(env, local_buf);
        (*env)->DeleteLocalRef(env, local_buf);
    }
    s->bounce = (uint8_t *)malloc(IO_BUF_SIZE);
    if (!s->src_global || !s->java_buf_global || !s->bounce) {
        throw_io(env, "Out of memory opening archive source");
        return -1;
    }
    s->size = (int64_t)(*env)->CallLongMethod(env, seekable, s->size_mid);
    if ((*env)->ExceptionCheck(env) || s->size < 0) return -1;
    s->pos = 0;
    return 0;
}

static void seek_source_free(JNIEnv *env, SeekSource *s) {
    if (s->src_global) (*env)->DeleteGlobalRef(env, s->src_global);
    if (s->java_buf_global) (*env)->DeleteGlobalRef(env, s->java_buf_global);
    s->src_global = NULL;
    s->java_buf_global = NULL;
    free(s->bounce);
    s->bounce = NULL;
}

/* One positional chunk read into java_buf_global and copied to dst. Returns bytes read or -1 on error. */
static int seek_read_chunk(JNIEnv *env, SeekSource *s, int64_t at, uint8_t *dst, int want) {
    if (at >= s->size) return 0;
    if ((int64_t)want > s->size - at) want = (int)(s->size - at);
    jint n = (*env)->CallIntMethod(env, s->src_global, s->read_mid,
                                  (jlong)at, s->java_buf_global, 0, (jint)want);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        s->io_error = 1;
        return -1;
    }
    if (n <= 0) return 0;
    if (n > want) n = want;
    (*env)->GetByteArrayRegion(env, s->java_buf_global, 0, n, (jbyte *)dst);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        s->io_error = 1;
        return -1;
    }
    return (int)n;
}

static la_ssize_t la_read_cb(struct archive *a, void *client_data, const void **buffer) {
    (void)a;
    SeekSource *s = (SeekSource *)client_data;
    JNIEnv *env = get_env(s->vm);
    if (!env) return -1;
    *buffer = s->bounce;
    int n = seek_read_chunk(env, s, s->pos, s->bounce, IO_BUF_SIZE);
    if (n < 0) return -1;
    s->pos += n;
    return (la_ssize_t)n;
}

static la_int64_t la_skip_cb(struct archive *a, void *client_data, la_int64_t request) {
    (void)a;
    SeekSource *s = (SeekSource *)client_data;
    if (request <= 0 || s->pos >= s->size) return 0;
    if (request > s->size - s->pos) request = s->size - s->pos;
    s->pos += request;
    return request;
}

static la_int64_t la_seek_cb(struct archive *a, void *client_data, la_int64_t offset, int whence) {
    (void)a;
    SeekSource *s = (SeekSource *)client_data;
    int64_t target = 0;
    switch (whence) {
        case SEEK_SET:
            target = (int64_t)offset;
            break;
        case SEEK_CUR:
            if (__builtin_add_overflow((int64_t)s->pos, (int64_t)offset, &target)) return ARCHIVE_FATAL;
            break;
        case SEEK_END:
            if (__builtin_add_overflow((int64_t)s->size, (int64_t)offset, &target)) return ARCHIVE_FATAL;
            break;
        default:
            return ARCHIVE_FATAL;
    }
    if (target < 0) return ARCHIVE_FATAL;
    s->pos = target;
    return target;
}

static int la_open_cb(struct archive *a, void *client_data) {
    (void)a;
    SeekSource *s = (SeekSource *)client_data;
    s->pos = 0;
    s->io_error = 0;
    return ARCHIVE_OK;
}

static int la_close_cb(struct archive *a, void *client_data) {
    (void)a;
    (void)client_data;
    return ARCHIVE_OK;
}

static int rar_session_open(JNIEnv *env, RarHandle *h) {
    h->blk = NULL;
    h->blk_left = 0;
    h->headers_read = 0;
    h->ss.pos = 0;
    h->ss.io_error = 0;

    struct archive *a = archive_read_new();
    if (!a) {
        throw_io(env, "Out of memory opening RAR archive");
        return -1;
    }
    /* Pin libarchive's default target charset to UTF-8; nl_langinfo needs Android API 26. */
    char *utf8_code = (char *)malloc(6);
    if (!utf8_code) {
        archive_read_free(a);
        throw_io(env, "Out of memory opening RAR archive");
        return -1;
    }
    memcpy(utf8_code, "UTF-8", 6);
    free(a->current_code);
    a->current_code = utf8_code;
    archive_read_set_callback_data(a, &h->ss);
    archive_read_set_open_callback(a, la_open_cb);
    archive_read_set_read_callback(a, la_read_cb);
    archive_read_set_skip_callback(a, la_skip_cb);
    archive_read_set_seek_callback(a, la_seek_cb);
    archive_read_set_close_callback(a, la_close_cb);
    archive_read_support_filter_none(a);
    archive_read_support_format_rar(a);
    archive_read_support_format_rar5(a);

    int r = archive_read_open1(a);
    if (r < ARCHIVE_OK) {
        char msg[256];
        const char *es = archive_error_string(a);
        snprintf(msg, sizeof(msg), "%s", h->ss.io_error ? "I/O error opening RAR archive" : (es ? es : "Invalid RAR archive"));
        archive_read_free(a);
        throw_io(env, msg);
        return -1;
    }
    h->a = a;
    return 0;
}

static void rar_session_close(RarHandle *h) {
    h->blk = NULL;
    h->blk_left = 0;
    if (h->a) {
        archive_read_free(h->a);
        h->a = NULL;
    }
}

static int rar_session_reopen(JNIEnv *env, RarHandle *h) {
    rar_session_close(h);
    return rar_session_open(env, h);
}

/* Consumes skip_bytes of current entry, keeping blk/blk_left aligned. 0 ok, -1 error thrown. */
static int rar_discard_current(JNIEnv *env, RarHandle *h, int64_t skip_bytes) {
    while (skip_bytes > 0) {
        if (h->blk_left == 0) {
            const void *data = NULL;
            size_t bsize = 0;
            la_int64_t boff = 0;
            int r = archive_read_data_block(h->a, &data, &bsize, &boff);
            if (r == ARCHIVE_EOF) {
                throw_io(env, "Truncated RAR entry");
                return -1;
            }
            if (r < ARCHIVE_OK || h->ss.io_error) {
                throw_io(env, h->ss.io_error ? "I/O error reading RAR archive" :
                         (archive_error_string(h->a) ? archive_error_string(h->a) : "RAR decompression error"));
                return -1;
            }
            h->blk = (const uint8_t *)data;
            h->blk_left = bsize;
            if (bsize == 0) continue;
        }
        size_t take = h->blk_left < (size_t)skip_bytes ? h->blk_left : (size_t)skip_bytes;
        h->blk += take;
        h->blk_left -= take;
        skip_bytes -= (int64_t)take;
    }
    return 0;
}

/* Returns 1 found, 0 clean EOF before match, -1 error thrown. */
static int rar_find_forward(JNIEnv *env, RarHandle *h, const uint8_t *name, size_t name_len,
                            int64_t size, int64_t offset_in_entry) {
    if (!h || !h->a) {
        throw_io(env, "RAR stream is closed");
        return -1;
    }
    for (int count = 0; count < MAX_RAR_HEADERS_PER_SEEK; count++) {
        h->blk = NULL;
        h->blk_left = 0;
        struct archive_entry *entry = NULL;
        int r = archive_read_next_header(h->a, &entry);
        if (r == ARCHIVE_EOF) {
            if (h->ss.io_error) {
                throw_io(env, "I/O error reading RAR archive");
                return -1;
            }
            return 0;
        }
        if (r < ARCHIVE_OK || !entry) {
            throw_io(env, h->ss.io_error ? "I/O error reading RAR archive" :
                     (archive_error_string(h->a) ? archive_error_string(h->a) : "Cannot read RAR header"));
            return -1;
        }
        h->headers_read++;
        if (archive_entry_filetype(entry) == AE_IFDIR) continue;
        if ((int64_t)archive_entry_size(entry) != size) continue;
        const char *p = archive_entry_pathname_utf8(entry);
        if (!p) p = archive_entry_pathname(entry);
        if (!p || strlen(p) != name_len) continue;
        if (memcmp(p, name, name_len) != 0) continue;
        if (offset_in_entry > 0 && rar_discard_current(env, h, offset_in_entry) != 0) return -1;
        return 1;
    }
    throw_io(env, "Too many headers in RAR archive");
    return -1;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm;
    (void)reserved;
    CrcGenerateTable();
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL Java_org_recto_reader_io_NativeArchives_rarOpen(
        JNIEnv *env, jclass cls, jobject seekable) {
    (void)cls;
    RarHandle *h = (RarHandle *)calloc(1, sizeof(RarHandle));
    if (!h) {
        throw_io(env, "Out of memory opening RAR archive");
        return 0;
    }
    if (seek_source_init(env, &h->ss, seekable) != 0) {
        seek_source_free(env, &h->ss);
        free(h);
        if (!(*env)->ExceptionCheck(env)) throw_io(env, "Cannot open RAR source");
        return 0;
    }
    if (rar_session_open(env, h) != 0) {
        rar_session_close(h);
        seek_source_free(env, &h->ss);
        free(h);
        return 0;
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL Java_org_recto_reader_io_NativeArchives_rarSeek(
        JNIEnv *env, jclass cls, jlong handle, jbyteArray name_utf8, jlong size,
        jboolean from_start, jlong offset_in_entry) {
    (void)cls;
    RarHandle *h = (RarHandle *)(intptr_t)handle;
    if (!h || !name_utf8 || offset_in_entry < 0) {
        throw_io(env, "Invalid RAR seek request");
        return;
    }
    jsize nlen = (*env)->GetArrayLength(env, name_utf8);
    uint8_t stack_name[1024];
    uint8_t *name = nlen <= (jsize)sizeof(stack_name) ? stack_name : (uint8_t *)malloc((size_t)nlen);
    if (!name) {
        throw_io(env, "Out of memory seeking RAR entry");
        return;
    }
    (*env)->GetByteArrayRegion(env, name_utf8, 0, nlen, (jbyte *)name);
    if ((*env)->ExceptionCheck(env)) {
        if (name != stack_name) free(name);
        return;
    }

    if (!h->a) {
        if (rar_session_reopen(env, h) != 0) {
            if (name != stack_name) free(name);
            return;
        }
    }

    int reopened = 0;
    if (from_start && h->headers_read > 0) {
        if (rar_session_reopen(env, h) != 0) {
            if (name != stack_name) free(name);
            return;
        }
        reopened = 1;
    }

    int rc = rar_find_forward(env, h, name, (size_t)nlen, (int64_t)size, (int64_t)offset_in_entry);
    if (rc == 0 && !reopened) {
        if (rar_session_reopen(env, h) == 0)
            rc = rar_find_forward(env, h, name, (size_t)nlen, (int64_t)size, (int64_t)offset_in_entry);
        else
            rc = -1;
    }
    if (name != stack_name) free(name);
    if (rc == 0) throw_io(env, "Entry not found in RAR archive");
}

JNIEXPORT jint JNICALL Java_org_recto_reader_io_NativeArchives_rarRead(
        JNIEnv *env, jclass cls, jlong handle, jbyteArray out, jint off, jint len) {
    (void)cls;
    RarHandle *h = (RarHandle *)(intptr_t)handle;
    if (!h || !out || !h->a) {
        throw_io(env, "RAR stream is closed");
        return -1;
    }
    jsize alen = (*env)->GetArrayLength(env, out);
    if (off < 0 || len < 0 || off > alen - len) {
        throw_index_oob(env);
        return -1;
    }
    if (len == 0) return 0;

    jint total = 0;
    int empty_blocks = 0;
    while (total < len) {
        if (h->blk_left == 0) {
            const void *data = NULL;
            size_t bsize = 0;
            la_int64_t boff = 0;
            int r = archive_read_data_block(h->a, &data, &bsize, &boff);
            if (r == ARCHIVE_EOF) return total > 0 ? total : -1;
            if (r < ARCHIVE_OK || h->ss.io_error) {
                throw_io(env, h->ss.io_error ? "I/O error reading RAR archive" :
                         (archive_error_string(h->a) ? archive_error_string(h->a) : "RAR decompression error"));
                return -1;
            }
            h->blk = (const uint8_t *)data;
            h->blk_left = bsize;
            if (bsize == 0) {
                if (++empty_blocks > 1024) {
                    throw_io(env, "Stalled RAR stream");
                    return -1;
                }
                continue;
            }
            empty_blocks = 0;
        }
        size_t n = h->blk_left < (size_t)(len - total) ? h->blk_left : (size_t)(len - total);
        (*env)->SetByteArrayRegion(env, out, off + total, (jint)n, (const jbyte *)h->blk);
        if ((*env)->ExceptionCheck(env)) return -1;
        h->blk += n;
        h->blk_left -= n;
        total += (jint)n;
    }
    return total;
}

JNIEXPORT void JNICALL Java_org_recto_reader_io_NativeArchives_rarClose(
        JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    RarHandle *h = (RarHandle *)(intptr_t)handle;
    if (!h) return;
    rar_session_close(h);
    seek_source_free(env, &h->ss);
    free(h);
}

static void *sz_alloc(ISzAllocPtr p, size_t size) {
    (void)p;
    return size ? malloc(size) : NULL;
}

static void sz_free(ISzAllocPtr p, void *address) {
    (void)p;
    free(address);
}

static const ISzAlloc g_sz_alloc = {sz_alloc, sz_free};

static SRes sz_seek_read(ISeekInStreamPtr p, void *buf, size_t *size) {
    SevenZHandle *h = (SevenZHandle *)p;
    SeekSource *s = &h->ss;
    JNIEnv *env = get_env(s->vm);
    if (!env) return SZ_ERROR_READ;
    size_t want = *size;
    size_t got = 0;
    while (got < want) {
        size_t chunk = want - got;
        if (chunk > IO_BUF_SIZE) chunk = IO_BUF_SIZE;
        int n = seek_read_chunk(env, s, s->pos, (uint8_t *)buf + got, (int)chunk);
        if (n < 0) {
            *size = got;
            return SZ_ERROR_READ;
        }
        if (n == 0) break;
        s->pos += n;
        got += (size_t)n;
    }
    *size = got;
    return SZ_OK;
}

static SRes sz_seek_seek(ISeekInStreamPtr p, Int64 *pos, ESzSeek origin) {
    SevenZHandle *h = (SevenZHandle *)p;
    SeekSource *s = &h->ss;
    int64_t target = 0;
    switch (origin) {
        case SZ_SEEK_SET:
            target = (int64_t)*pos;
            break;
        case SZ_SEEK_CUR:
            if (__builtin_add_overflow((int64_t)s->pos, (int64_t)*pos, &target)) return SZ_ERROR_FAIL;
            break;
        case SZ_SEEK_END:
            if (__builtin_add_overflow((int64_t)s->size, (int64_t)*pos, &target)) return SZ_ERROR_FAIL;
            break;
        default:
            return SZ_ERROR_PARAM;
    }
    if (target < 0) return SZ_ERROR_FAIL;
    s->pos = target;
    *pos = target;
    return SZ_OK;
}

static const char *sz_error_text(SRes r, int io_error) {
    if (io_error) return "I/O error reading 7z archive";
    switch (r) {
        case SZ_ERROR_NO_ARCHIVE: return "Not a 7z archive";
        case SZ_ERROR_ARCHIVE: return "Invalid 7z archive header";
        case SZ_ERROR_CRC: return "7z CRC mismatch";
        case SZ_ERROR_INPUT_EOF:
        case SZ_ERROR_OUTPUT_EOF: return "Truncated 7z archive";
        case SZ_ERROR_MEM: return "Not enough memory for 7z archive";
        case SZ_ERROR_UNSUPPORTED: return "Unsupported or encrypted 7z compression";
        default: return "Unsupported or corrupt 7z archive";
    }
}

static void seven_z_free(JNIEnv *env, SevenZHandle *h) {
    if (!h) return;
    if (h->db_open) SzArEx_Free(&h->db, &g_sz_alloc);
    h->db_open = 0;
    ISzAlloc_Free(&g_sz_alloc, h->block_buf);
    h->block_buf = NULL;
    h->block_buf_size = 0;
    seek_source_free(env, &h->ss);
    free(h);
}

JNIEXPORT jlong JNICALL Java_org_recto_reader_io_NativeArchives_sevenZOpen(
        JNIEnv *env, jclass cls, jobject seekable) {
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)calloc(1, sizeof(SevenZHandle));
    if (!h) {
        throw_io(env, "Out of memory opening 7z archive");
        return 0;
    }
    SzArEx_Init(&h->db);
    h->block_index = (UInt32)-1;
    if (seek_source_init(env, &h->ss, seekable) != 0) {
        seven_z_free(env, h);
        if (!(*env)->ExceptionCheck(env)) throw_io(env, "Cannot open 7z source");
        return 0;
    }

    h->seek.Read = sz_seek_read;
    h->seek.Seek = sz_seek_seek;
    LookToRead2_CreateVTable(&h->ltr, 1);
    LookToRead2_INIT(&h->ltr);
    h->ltr.realStream = (ISeekInStreamPtr)&h->seek;
    h->ltr.buf = h->ss.bounce;
    h->ltr.bufSize = IO_BUF_SIZE;

    SRes r = SzArEx_Open(&h->db, (ILookInStreamPtr)&h->ltr.vt, &g_sz_alloc, &g_sz_alloc);
    if (r != SZ_OK) {
        /* SzArEx_Open frees db internals on failure itself. */
        seek_source_free(env, &h->ss);
        ISzAlloc_Free(&g_sz_alloc, h->block_buf);
        free(h);
        throw_io(env, sz_error_text(r, 0));
        return 0;
    }
    h->db_open = 1;

    if (h->db.NumFiles > MAX_7Z_FILES) {
        seven_z_free(env, h);
        throw_io(env, "Too many files in 7z archive");
        return 0;
    }

    for (UInt32 fi = 0; fi < h->db.db.NumFolders; fi++) {
        CSzFolder folder;
        memset(&folder, 0, sizeof(folder));
        CSzData sd;
        sd.Data = h->db.db.CodersData + h->db.db.FoCodersOffsets[fi];
        sd.Size = h->db.db.FoCodersOffsets[(size_t)fi + 1] - h->db.db.FoCodersOffsets[fi];
        if (SzGetNextFolderItem(&folder, &sd) != SZ_OK) continue;
        for (UInt32 ci = 0; ci < folder.NumCoders; ci++) {
            if (folder.Coders[ci].MethodID == SEVENZ_AES_METHOD_ID) {
                seven_z_free(env, h);
                throw_io(env, "Encrypted 7z archives are not supported");
                return 0;
            }
        }
    }
    return (jlong)(intptr_t)h;
}

JNIEXPORT jint JNICALL Java_org_recto_reader_io_NativeArchives_sevenZCount(
        JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)(intptr_t)handle;
    return h ? (jint)h->db.NumFiles : 0;
}

JNIEXPORT jstring JNICALL Java_org_recto_reader_io_NativeArchives_sevenZName(
        JNIEnv *env, jclass cls, jlong handle, jint index) {
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)(intptr_t)handle;
    if (!h || index < 0 || (UInt32)index >= h->db.NumFiles) {
        throw_index_oob(env);
        return NULL;
    }
    size_t n = SzArEx_GetFileNameUtf16(&h->db, (size_t)index, NULL);
    UInt16 stack_u16[2048];
    UInt16 *u16 = n <= sizeof(stack_u16) / sizeof(stack_u16[0])
            ? stack_u16 : (UInt16 *)malloc(n * sizeof(UInt16));
    if (!u16) {
        throw_io(env, "Out of memory reading 7z filename");
        return NULL;
    }
    SzArEx_GetFileNameUtf16(&h->db, (size_t)index, u16);
    jsize chars = n > 0 ? (jsize)(n - 1) : 0;
    jstring s = (*env)->NewString(env, (const jchar *)u16, chars);
    if (u16 != stack_u16) free(u16);
    return s;
}

JNIEXPORT jlong JNICALL Java_org_recto_reader_io_NativeArchives_sevenZSize(
        JNIEnv *env, jclass cls, jlong handle, jint index) {
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)(intptr_t)handle;
    if (!h || index < 0 || (UInt32)index >= h->db.NumFiles) {
        throw_index_oob(env);
        return 0;
    }
    UInt64 s = SzArEx_GetFileSize(&h->db, (UInt32)index);
    return s > (UInt64)INT64_MAX ? -1 : (jlong)s;
}

JNIEXPORT jboolean JNICALL Java_org_recto_reader_io_NativeArchives_sevenZIsDir(
        JNIEnv *env, jclass cls, jlong handle, jint index) {
    (void)env;
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)(intptr_t)handle;
    if (!h || index < 0 || (UInt32)index >= h->db.NumFiles) return JNI_FALSE;
    return SzArEx_IsDir(&h->db, (UInt32)index) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL Java_org_recto_reader_io_NativeArchives_sevenZExtract(
        JNIEnv *env, jclass cls, jlong handle, jint file_index) {
    (void)cls;
    SevenZHandle *h = (SevenZHandle *)(intptr_t)handle;
    if (!h || file_index < 0 || (UInt32)file_index >= h->db.NumFiles) {
        throw_index_oob(env);
        return NULL;
    }
    UInt32 fi = (UInt32)file_index;
    UInt64 fsize = SzArEx_GetFileSize(&h->db, fi);
    if (fsize > MAX_7Z_ENTRY_BYTES) {
        throw_io(env, "7z entry too large");
        return NULL;
    }
    UInt32 folder = h->db.FileToFolder[fi];
    if (folder != (UInt32)-1) {
        UInt64 bsize = SzAr_GetFolderUnpackSize(&h->db.db, folder);
        if (bsize > MAX_7Z_BLOCK_BYTES) {
            throw_io(env, "7z solid block too large");
            return NULL;
        }
    }

    size_t offset = 0, out_size = 0;
    h->ss.io_error = 0;
    SRes r = SzArEx_Extract(&h->db, (ILookInStreamPtr)&h->ltr.vt, fi,
                            &h->block_index, &h->block_buf, &h->block_buf_size,
                            &offset, &out_size, &g_sz_alloc, &g_sz_alloc);
    if (r != SZ_OK) {
        ISzAlloc_Free(&g_sz_alloc, h->block_buf);
        h->block_buf = NULL;
        h->block_buf_size = 0;
        h->block_index = (UInt32)-1;
        int io_err = h->ss.io_error;
        h->ss.io_error = 0;
        throw_io(env, sz_error_text(r, io_err));
        return NULL;
    }
    if (out_size > 0x7fffffffu || offset + out_size > h->block_buf_size ||
            (out_size > 0 && !h->block_buf)) {
        throw_io(env, "Corrupt 7z entry offset");
        return NULL;
    }
    jbyteArray out = (*env)->NewByteArray(env, (jsize)out_size);
    if (!out) return NULL;
    if (out_size > 0) (*env)->SetByteArrayRegion(env, out, 0, (jsize)out_size, (const jbyte *)(h->block_buf + offset));
    return out;
}

JNIEXPORT void JNICALL Java_org_recto_reader_io_NativeArchives_sevenZClose(
        JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    seven_z_free(env, (SevenZHandle *)(intptr_t)handle);
}
