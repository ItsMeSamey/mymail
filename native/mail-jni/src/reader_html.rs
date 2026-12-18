//! The JVM retains the cache lease and platform SHA-256 provider. Rust owns the HTML tree
//! and releases it before the sanitized result crosses back to the reader.
use crate::buffers::{env_table, throw_new};
use jni_sys::{jboolean, jintArray, jobject, jobjectArray, jsize, jstring, JNIEnv, JNI_TRUE};
use mail_backend::html_conversion;
use std::ptr::null_mut;

use crate::jvm_text::{finish, read, with_units, write};

mod compose_body;
mod cache_keys;
mod disk_record;
mod extended;
mod newsletter;
mod readable;
mod theme;
mod sheet;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_HtmlSanitizer_evidence(
    env: *mut JNIEnv, _: jobject, decoded: jstring, plain: jboolean,
) -> jni_sys::jint {
    use mail_backend::reader_extract::assembly::{classify_body, EmptyBodyEvidence::*};
    // Do not pin/copy a large MIME body just to reject it.
    if decoded.is_null() || env_table(env).GetStringLength.unwrap()(env, decoded) > 8192 {
        return 0;
    }
    let Some(text) = read(env, decoded) else { return 0; };
    match classify_body(&text, plain == JNI_TRUE, true) {
        EmptyPlain => 1,
        EmptyHtml => 2,
        RemoteImagesOnly => 3,
        Unknown | VisiblePlainText => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_Utility_remoteImages(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jboolean {
    read(env, html).is_some_and(|html| {
        mail_backend::reader_extract::remote_images::detected(&html)
    }).into()
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ReaderRaster_signatureMaskV1(
    env: *mut JNIEnv, _: jni_sys::jclass, input: jni_sys::jbyteArray, length: jsize,
) -> jni_sys::jint {
    use mail_backend::reader_extract::remote_images::{raster_mask, RASTER_PREFIX};
    if input.is_null() || !(1..=RASTER_PREFIX as jsize).contains(&length) { return 0; }
    unsafe {
        let jni = env_table(env);
        if jni.GetArrayLength.unwrap()(env, input) < length { return 0; }
        let mut prefix = [0u8; RASTER_PREFIX];
        jni.GetByteArrayRegion.unwrap()(env, input, 0, length, prefix.as_mut_ptr().cast());
        if crate::buffers::exception_pending(env) { return 0; }
        raster_mask(&prefix[..length as usize]).into()
    }
}

unsafe fn strings(env: *mut JNIEnv, classes: jobjectArray) -> Option<Vec<String>> {
    let jni = env_table(env);
    if classes.is_null() {
        throw_new(env, c"java/lang/NullPointerException", c"Missing reader strings");
        return None;
    }
    let count = jni.GetArrayLength.unwrap()(env, classes);
    let mut names = Vec::new();
    names.try_reserve_exact(count as usize).ok()?;
    for index in 0..count {
        let class = jni.GetObjectArrayElement.unwrap()(env, classes, index);
        let name = read(env, class);
        if !class.is_null() { jni.DeleteLocalRef.unwrap()(env, class); }
        names.push(name?);
    }
    Some(names)
}

unsafe fn document(
    env: *mut JNIEnv, input: jstring, generated: jboolean, prefix: jstring,
    head: jstring, classes: jobjectArray,
) -> Option<jstring> {
    let names = strings(env, classes)?;
    let names = names.iter().map(String::as_str).collect::<Vec<_>>();
    // Null means the provider doesn't opt into reader prose. Empty is distinct.
    let prefix = if prefix.is_null() { None } else { Some(read(env, prefix)?) };
    let head = read(env, head)?;
    let html = read(env, input)?;
    let output = mail_backend::reader_extract::clean_for_display(
        &html, generated == JNI_TRUE, prefix.as_deref(), &head, &names,
    );
    drop(html);
    write(env, output)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_HtmlSanitizer_clean(
    env: *mut JNIEnv, _: jobject, input: jstring, generated: jboolean, prefix: jstring,
    head: jstring, classes: jobjectArray,
) -> jstring {
    finish(env, document(env, input, generated, prefix, head, classes))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_HtmlConverter_plain(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jstring {
    let text = read(env, html).map(|html| html_conversion::html_to_text(&html));
    finish(env, text.and_then(|text| write(env, text)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_HtmlConverter_cleanSignature(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jstring {
    let cleaned = read(env, html).map(|html| html_conversion::sanitize_signature(&html));
    finish(env, cleaned.and_then(|text| write(env, text)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_HtmlConverter_stripSignature(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jstring {
    let quoted = read(env, html).and_then(|html| html_conversion::strip_signature(&html));
    finish(env, quoted.and_then(|text| write(env, text)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_HtmlConverter_quote(
    env: *mut JNIEnv, _: jobject, text: jstring, pre: jstring, border: jstring,
) -> jstring {
    let html = read(env, pre).and_then(|pre| {
        let border = read(env, border)?;
        with_units(env, text, |units| html_conversion::text_document(units, &pre, &border))
    });
    finish(env, html.and_then(|html| write(env, html)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_UriMatcher_ranges(
    env: *mut JNIEnv, _: jobject, text: jstring,
) -> jintArray {
    let ranges = read(env, text).and_then(|text| html_conversion::link_ranges(&text));
    let result = ranges.and_then(|ranges| {
        let count = jsize::try_from(ranges.len()).ok()?;
        let jni = env_table(env);
        let array = jni.NewIntArray.unwrap()(env, count);
        if array.is_null() { return None; }
        if count > 0 {
            jni.SetIntArrayRegion.unwrap()(env, array, 0, count, ranges.as_ptr());
        }
        Some(array)
    });
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot allocate link ranges");
        null_mut()
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_MessageViewInfoExtractor_readerLeafPlansV1(
    env: *mut JNIEnv, _: jobject,
) -> jintArray {
    let plan = mail_backend::reader_extract::projection::single_table();
    let jni = env_table(env);
    let result = jni.NewIntArray.unwrap()(env, plan.len() as jsize);
    if !result.is_null() { jni.SetIntArrayRegion.unwrap()(env, result, 0, plan.len() as jsize, plan.as_ptr()); }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_MessageViewInfoExtractor_readerPlan(
    env: *mut JNIEnv, _: jobject, roots: jsize, both: jboolean, inspect: jobject,
) -> jintArray {
    let jni = env_table(env);
    let result = (|| {
        let class = jni.FindClass.unwrap()(env, c"java/util/function/IntToLongFunction".as_ptr());
        if class.is_null() || inspect.is_null() || jni.IsInstanceOf.unwrap()(env, inspect, class) == 0 {
            return None;
        }
        let apply = jni.GetMethodID.unwrap()(env, class, c"applyAsLong".as_ptr(), c"(I)J".as_ptr());
        if apply.is_null() { return None; }
        let plan = mail_backend::reader_extract::projection::schedule(roots.try_into().ok()?, both == JNI_TRUE, |index| {
            let arg = jni_sys::jvalue { i: index.try_into().ok()? };
            let shape = jni.CallLongMethodA.unwrap()(env, inspect, apply, &arg);
            (!crate::buffers::exception_pending(env)).then_some(shape)
        })?;
        let length = jsize::try_from(plan.len()).ok()?;
        let array = jni.NewIntArray.unwrap()(env, length);
        if array.is_null() { return None; }
        jni.SetIntArrayRegion.unwrap()(env, array, 0, length, plan.as_ptr());
        Some(array)
    })();
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/IllegalStateException", c"Invalid reader part projection");
        null_mut()
    })
}

// Only small MIME framing data crosses this boundary, never the bodies.
// Both projections use the same localized field snapshot and filename.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_MessageViewInfoExtractor_readerFrame(
    env: *mut JNIEnv, _: jobject, filename: jstring, fields: jobjectArray, html: jboolean, text: jboolean,
) -> jobjectArray {
    use mail_backend::reader_extract::assembly::{add_divider, add_message_rows};
    let jni = env_table(env);
    let result = (|| {
        let name = if filename.is_null() { None } else { Some(read(env, filename)?) };
        let mut rows = Vec::new();
        if !fields.is_null() {
            if jni.GetArrayLength.unwrap()(env, fields) != 10 {
                throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid reader fields");
                return None;
            }
            for index in (0..10).step_by(2) {
                let label = jni.GetObjectArrayElement.unwrap()(env, fields, index);
                if crate::buffers::exception_pending(env) { return None; }
                if label.is_null() { continue; }
                let caption = read(env, label);
                jni.DeleteLocalRef.unwrap()(env, label);
                let caption = caption?;
                let value = jni.GetObjectArrayElement.unwrap()(env, fields, index + 1);
                if crate::buffers::exception_pending(env) { return None; }
                if value.is_null() { return None; }
                let content = read(env, value);
                jni.DeleteLocalRef.unwrap()(env, value);
                rows.push((caption, content?));
            }
        }
        let class = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
        if class.is_null() { return None; }
        let pair = jni.NewObjectArray.unwrap()(env, 2, class, null_mut());
        if pair.is_null() { return None; }
        for (slot, enabled) in [(0, html), (1, text)] {
            if enabled != JNI_TRUE { continue; }
            let mut frame = String::new();
            if let Some(filename) = &name { add_divider(&mut frame, filename, slot == 0); }
            if !fields.is_null() {
                add_message_rows(&mut frame, rows.iter().map(|(k,v)| (k.as_str(), v.as_str())), slot == 0);
            }
            let output = write(env, frame)?;
            jni.SetObjectArrayElement.unwrap()(env, pair, slot, output);
            if crate::buffers::exception_pending(env) { return None; }
        }
        Some(pair)
    })();
    result.unwrap_or_else(|| {
        throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot allocate reader framing");
        null_mut()
    })
}
