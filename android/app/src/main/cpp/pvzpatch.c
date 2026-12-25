/* VCDIFF (.xdelta) decoder for the mod manager. SPDX-License-Identifier: LGPL-3.0-or-later
 * Uses xdelta3 3.1 (Apache-2.0, see xdelta3/LICENSE). */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>
#include <assert.h>

#define SIZEOF_SIZE_T __SIZEOF_SIZE_T__
#define SIZEOF_UNSIGNED_INT __SIZEOF_INT__
#define SIZEOF_UNSIGNED_LONG __SIZEOF_LONG__
#define SIZEOF_UNSIGNED_LONG_LONG __SIZEOF_LONG_LONG__
#define SECONDARY_DJW 1
#define SECONDARY_FGK 1
#define SECONDARY_LZMA 1
#include "xdelta3/xdelta3.c"

#define WINDOW (1 << 22)

/* Returns 0 on success; otherwise writes a message into err. */
int pvz_patch(const char *srcPath, const char *patchPath, const char *outPath, char *err, size_t errLen)
{
    FILE *sf = fopen(srcPath, "rb"), *pf = fopen(patchPath, "rb"), *of = NULL;
    uint8_t *src = NULL, *in = malloc(WINDOW);
    xd3_stream stream;
    xd3_config config;
    xd3_source source;
    long srcLen = 0;
    int rc = 1, ready = 0;

    snprintf(err, errLen, "could not open the files");
    if (!sf || !pf || !in) goto done;
    if (fseek(sf, 0, SEEK_END) || (srcLen = ftell(sf)) <= 0 || fseek(sf, 0, SEEK_SET)) goto done;
    src = malloc((size_t)srcLen);
    if (!src || fread(src, 1, (size_t)srcLen, sf) != (size_t)srcLen) goto done;
    of = fopen(outPath, "wb");
    if (!of) goto done;

    memset(&stream, 0, sizeof stream);
    memset(&source, 0, sizeof source);
    xd3_init_config(&config, 0);
    config.winsize = WINDOW;
    if (xd3_config_stream(&stream, &config)) goto done;
    ready = 1;

    /* The whole source file is held as a single block. */
    source.blksize = (usize_t)srcLen;
    source.curblk = src;
    source.curblkno = 0;
    source.onblk = (usize_t)srcLen;
    source.max_winsize = (xoff_t)srcLen;
    if (xd3_set_source_and_size(&stream, &source, (xoff_t)srcLen)) goto done;

    for (;;) {
        size_t n = fread(in, 1, WINDOW, pf);
        if (ferror(pf)) goto done;
        if (n < WINDOW) xd3_set_flags(&stream, stream.flags | XD3_FLUSH);
        xd3_avail_input(&stream, in, (usize_t)n);
        for (;;) {
            int ret = xd3_decode_input(&stream);
            if (ret == XD3_INPUT) break;
            if (ret == XD3_OUTPUT) {
                if (fwrite(stream.next_out, 1, stream.avail_out, of) != stream.avail_out) {
                    snprintf(err, errLen, "write failed (storage full?)");
                    goto done;
                }
                xd3_consume_output(&stream);
            } else if (ret == XD3_GOTHEADER || ret == XD3_WINSTART || ret == XD3_WINFINISH) {
                continue;
            } else if (ret == XD3_GETSRCBLK && source.getblkno == 0) {
                continue;
            } else {
                snprintf(err, errLen, "%s", stream.msg ? stream.msg : "patch does not match this file");
                goto done;
            }
        }
        if (n < WINDOW) break;
    }
    if (xd3_close_stream(&stream)) {
        snprintf(err, errLen, "patch file is truncated");
        goto done;
    }
    rc = 0;
done:
    if (ready) xd3_free_stream(&stream);
    if (sf) fclose(sf);
    if (pf) fclose(pf);
    if (of && fclose(of) && rc == 0) { rc = 1; snprintf(err, errLen, "write failed (storage full?)"); }
    if (rc && of) remove(outPath);
    free(src);
    free(in);
    return rc;
}

#ifdef __ANDROID__
#include <jni.h>
JNIEXPORT jstring JNICALL
Java_io_github_wszqkzqk_pvzportable_XDelta_apply(JNIEnv *env, jclass cls, jstring s, jstring p, jstring o)
{
    char err[256];
    const char *src = (*env)->GetStringUTFChars(env, s, NULL);
    const char *patch = (*env)->GetStringUTFChars(env, p, NULL);
    const char *out = (*env)->GetStringUTFChars(env, o, NULL);
    int rc = pvz_patch(src, patch, out, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, s, src);
    (*env)->ReleaseStringUTFChars(env, p, patch);
    (*env)->ReleaseStringUTFChars(env, o, out);
    return rc ? (*env)->NewStringUTF(env, err) : NULL;
}
#endif
