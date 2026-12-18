//! Bind only class names and native palette values, never an authored document.
use super::{env_table, finish, throw_new, with_units, write};
use jni_sys::{jboolean, jint, jobject, jobjectArray, jsize, jstring, JNIEnv, JNI_TRUE};
use mail_backend::reader_css::sheet::{self, Color, Palette};

unsafe fn output(env: *mut JNIEnv, text: Vec<u16>) -> Option<jstring> {
    let size = jsize::try_from(text.len()).ok()?;
    let result = env_table(env).NewString.unwrap()(env, text.as_ptr(), size);
    (!result.is_null()).then_some(result)
}

// The longest template contains ten substitutions. Keep names in one short-lived
// UTF-16 buffer; don't hold a JVM character pointer over an array lookup.
unsafe fn style(env: *mut JNIEnv, kind: jint, names: jobjectArray) -> Option<jstring> {
    let jni = env_table(env);
    let expected = match kind { 0 => 10, 2 => 4, 1 | 3 | 4 => 0, _ => -1 };
    if expected < 0 || names.is_null() || jni.GetArrayLength.unwrap()(env, names) != expected {
        throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid reader style fields");
        return None;
    }
    let mut ends = [0; 11];
    let mut buffer = Vec::<u16>::new();
    for i in 0..expected {
        let name = jni.GetObjectArrayElement.unwrap()(env, names, i);
        if crate::buffers::exception_pending(env) { return None; }
        if name.is_null() {
            // Kotlin string templates append the literal "null" for platform-null getters.
            buffer.extend("null".encode_utf16());
        } else {
            let length = jni.GetStringLength.unwrap()(env, name);
            let start = buffer.len();
            buffer.try_reserve(length as usize).ok()?;
            buffer.resize(start + length as usize, 0);
            if length > 0 {
                jni.GetStringRegion.unwrap()(env, name, 0, length, buffer[start..].as_mut_ptr());
            }
            jni.DeleteLocalRef.unwrap()(env, name);
            if crate::buffers::exception_pending(env) { return None; }
        }
        ends[i as usize + 1] = buffer.len();
    }
    let mut fields: [&[u16]; 10] = [&[]; 10];
    for i in 0..expected as usize { fields[i] = &buffer[ends[i]..ends[i + 1]]; }
    output(env, sheet::sheet(kind, &fields[..expected as usize])?)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_MessageHtmlThemeSlot_sheet(
    env: *mut JNIEnv, _: jobject, kind: jint, names: jobjectArray,
) -> jstring {
    finish(env, style(env, kind, names))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_MessageHtmlThemeSlot_canvasSheet(
    env: *mut JNIEnv, _: jobject, dark: jboolean, paper: jint, ink: jint, link: jint, fallback: jint, share: jint,
) -> jstring {
    let css = sheet::canvas(dark == JNI_TRUE, Color(paper as u32), Color(ink as u32),
        Color(link as u32), Color(fallback as u32), share);
    finish(env, write(env, css))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_MessageHtmlThemeSlot_paletteSheet(
    env: *mut JNIEnv, _: jobject, reader: jboolean, dark: jboolean, background: jint, ink: jint,
    outline: jint, muted: jint, primary: jint, tertiary: jint, quote: jstring,
) -> jstring {
    let palette = Palette {
        background: Color(background as u32), ink: Color(ink as u32), outline: Color(outline as u32),
        muted: Color(muted as u32), primary: Color(primary as u32), tertiary: Color(tertiary as u32),
    };
    let mode = (reader == JNI_TRUE).then_some(dark == JNI_TRUE);
    let css = with_units(env, quote, |name| palette.sheet(mode, name));
    finish(env, css.and_then(|text| output(env, text)))
}
