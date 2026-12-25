/* ZIP / 7z / RAR extraction for the mod manager. SPDX-License-Identifier: LGPL-3.0-or-later */
#include <archive.h>
#include <archive_entry.h>
#include <errno.h>
#include <locale.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>

#define MAX_UNPACKED ((int64_t)2 << 30)

/* Rejects absolute paths and ".." components. */
static int safe_name(const char *p)
{
    if (!*p || *p == '/') return 0;
    while (*p) {
        size_t n = strcspn(p, "/");
        if (n == 2 && p[0] == '.' && p[1] == '.') return 0;
        p += n;
        if (*p) p++;
    }
    return 1;
}

static int make_parents(char *path)
{
    for (char *s = path + 1; (s = strchr(s, '/')) != NULL; s++) {
        *s = 0;
        int rc = mkdir(path, 0770);
        *s = '/';
        if (rc && errno != EEXIST) return -1;
    }
    return 0;
}

/* Returns 0 on success; otherwise writes a message into err. */
int pvz_extract(const char *file, const char *dest, char *err, size_t errLen)
{
    struct archive *a = archive_read_new();
    struct archive_entry *entry;
    char path[4096], name[2048], buf[65536];
    int64_t total = 0;
    int count = 0, rc = 1, r;

    setlocale(LC_CTYPE, "C.UTF-8"); /* non-ASCII names */
    archive_read_support_filter_all(a);
    archive_read_support_format_zip(a);
    archive_read_support_format_7zip(a);
    archive_read_support_format_rar(a);
    archive_read_support_format_rar5(a);
    if (archive_read_open_filename(a, file, sizeof buf) != ARCHIVE_OK) goto fail;

    while ((r = archive_read_next_header(a, &entry)) != ARCHIVE_EOF) {
        if (r < ARCHIVE_WARN) goto fail;
        if (archive_entry_filetype(entry) != AE_IFREG) continue; /* folders and links */
        if (archive_entry_is_encrypted(entry)) {
            snprintf(err, errLen, "password-protected archives are not supported");
            goto done;
        }
        const char *raw = archive_entry_pathname_utf8(entry);
        if (!raw) raw = archive_entry_pathname(entry);
        if (!raw || strlen(raw) >= sizeof name) {
            snprintf(err, errLen, "unreadable file name in archive");
            goto done;
        }
        strcpy(name, raw);
        for (char *s = name; *s; s++)
            if (*s == '\\') *s = '/';
        if (!safe_name(name)) {
            snprintf(err, errLen, "unsafe path in archive");
            goto done;
        }
        if ((size_t)snprintf(path, sizeof path, "%s/%s", dest, name) >= sizeof path || make_parents(path)) {
            snprintf(err, errLen, "cannot create folders for %.100s", name);
            goto done;
        }
        FILE *out = fopen(path, "wb");
        if (!out) {
            snprintf(err, errLen, "cannot write %.100s", name);
            goto done;
        }
        la_ssize_t n;
        while ((n = archive_read_data(a, buf, sizeof buf)) > 0) {
            total += n;
            if (total > MAX_UNPACKED || fwrite(buf, 1, (size_t)n, out) != (size_t)n) {
                fclose(out);
                snprintf(err, errLen, total > MAX_UNPACKED ? "archive is too large" : "write failed (storage full?)");
                goto done;
            }
        }
        if (fclose(out)) {
            snprintf(err, errLen, "write failed (storage full?)");
            goto done;
        }
        if (n < 0) goto fail;
        count++;
    }
    if (count == 0) {
        snprintf(err, errLen, "the archive is empty");
        goto done;
    }
    rc = 0;
    goto done;
fail:
    snprintf(err, errLen, "%s", archive_error_string(a) ? archive_error_string(a) : "unreadable archive");
done:
    archive_read_free(a);
    return rc;
}

#ifdef __ANDROID__
#include <jni.h>
JNIEXPORT jstring JNICALL
Java_io_github_wszqkzqk_pvzportable_XDelta_extractArchive(JNIEnv *env, jclass cls, jstring f, jstring d)
{
    char err[256];
    const char *file = (*env)->GetStringUTFChars(env, f, NULL);
    const char *dest = (*env)->GetStringUTFChars(env, d, NULL);
    int rc = pvz_extract(file, dest, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, f, file);
    (*env)->ReleaseStringUTFChars(env, d, dest);
    if (!rc) return NULL;
    for (char *s = err; *s; s++)
        if ((unsigned char)*s >= 0x80) *s = '?'; /* NewStringUTF needs modified UTF-8 */
    return (*env)->NewStringUTF(env, err);
}
#endif
