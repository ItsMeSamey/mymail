#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern void mail_mime_encode_lines_v1(const uint8_t *input, uint8_t *output, size_t lines);

JNIEXPORT void JNICALL Java_app_smallthings_email_legacy_mail_filter_Base64_encodeMimeLines(
        JNIEnv *env, jclass owner, jbyteArray input, jint offset, jint lines,
        jbyteArray output, jint start) {
    (void)owner;
    // The ordinary 8 KiB attachment block fits in one region pair. Larger caller
    // buffers use the same bounded stack space without pinning the Java heap.
    enum { BLOCK_LINES = 144 };
    uint8_t source[57 * BLOCK_LINES], encoded[78 * BLOCK_LINES];
    while (lines > 0) {
        jint count = lines < BLOCK_LINES ? lines : BLOCK_LINES;
        (*env)->GetByteArrayRegion(env, input, offset, count * 57, (jbyte *)source);
        if ((*env)->ExceptionCheck(env)) return;
        mail_mime_encode_lines_v1(source, encoded, (size_t)count);
        (*env)->SetByteArrayRegion(env, output, start, count * 78, (const jbyte *)encoded);
        if ((*env)->ExceptionCheck(env)) return;
        offset += count * 57;
        start += count * 78;
        lines -= count;
    }
}
