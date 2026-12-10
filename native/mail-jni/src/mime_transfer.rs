use jni_sys::{jbyteArray, jclass, jint, JNIEnv, JNI_FALSE};

extern "C" {
    fn mail_mime_encode_lines_v1(input: *const u8, output: *mut u8, lines: usize);
}

const BLOCK_LINES: jint = 144;
const INPUT_LINE: jint = 57;
const OUTPUT_LINE: jint = 78;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_filter_Base64_encodeMimeLines(
    env: *mut JNIEnv,
    _owner: jclass,
    input: jbyteArray,
    mut offset: jint,
    mut lines: jint,
    output: jbyteArray,
    mut start: jint,
) {
    if lines <= 0 {
        return;
    }
    let jni = &**env;
    let get = jni.GetByteArrayRegion.unwrap();
    let set = jni.SetByteArrayRegion.unwrap();
    let exception = jni.ExceptionCheck.unwrap();

    // An ordinary 8 KiB attachment block fits in one region pair. Larger
    // buffers reuse the same bounded stack space without pinning Java arrays.
    let mut source = [0u8; (INPUT_LINE * BLOCK_LINES) as usize];
    let mut encoded = [0u8; (OUTPUT_LINE * BLOCK_LINES) as usize];
    while lines > 0 {
        let count = lines.min(BLOCK_LINES);
        let input_len = count * INPUT_LINE;
        let output_len = count * OUTPUT_LINE;
        get(env, input, offset, input_len, source.as_mut_ptr().cast());
        if exception(env) != JNI_FALSE {
            return;
        }
        mail_mime_encode_lines_v1(source.as_ptr(), encoded.as_mut_ptr(), count as usize);
        set(env, output, start, output_len, encoded.as_ptr().cast());
        if exception(env) != JNI_FALSE {
            return;
        }
        offset += input_len;
        start += output_len;
        lines -= count;
    }
}
