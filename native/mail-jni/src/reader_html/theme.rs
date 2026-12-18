//! The projection is a splice, not an HTML round-trip. In particular keep
//! every UTF-16 unit of authored classes, legacy doctypes and body content.
use super::{env_table, finish, with_units};
use jni_sys::{jboolean, jobject, jsize, jstring, JNIEnv, JNI_TRUE};
use std::ptr::null_mut;

const START: &str = "<!--smallthings-email-native-defaults-start-->";
const END: &str = "<!--smallthings-email-native-defaults-end-->";
const READER: &str = " data-email-reader";
const LOCAL: &str = "<meta http-equiv=\"Content-Security-Policy\" content=\"img-src cid: data:\">";

struct Head { root: usize, content: usize, generated: Option<usize> }

fn space(c: u16) -> bool {
    matches!(c, 9..=13 | 28..=32 | 0xa0 | 0x1680 | 0x2000..=0x200a
        | 0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000)
}

fn locate(source: &[u16]) -> Option<Head> {
    let starts = |at: usize, token: &str| source.get(at..at + token.len())
        .is_some_and(|s| s.iter().copied().eq(token.encode_utf16()));
    let skip = |at: usize| at + source[at..].iter().take_while(|&&c| space(c)).count();
    let mut offset = skip(0);
    let marker = b"<!doctype";
    if source.get(offset..offset + marker.len()).is_some_and(|s| {
        s.iter().zip(marker).all(|(&c, b)| u8::try_from(c).is_ok_and(|v| v.eq_ignore_ascii_case(b)))
    }) {
        offset += marker.len();
        if !space(*source.get(offset)?) { return None; }
        let mut quote = None;
        loop {
            let next = *source.get(offset)?;
            offset += 1;
            match (quote, next) {
                (Some(open), _) if open == next => quote = None,
                (None, 34 | 39) => quote = Some(next),
                (None, 62) => break,
                _ => {}
            }
        }
        offset = skip(offset);
    }
    let root = offset + "<html".len();
    let class = "<html class=\"";
    let after = if starts(offset, "<html>") {
        root + 1
    } else if starts(offset, "<html dir=\"auto\">") {
        offset + "<html dir=\"auto\">".len()
    } else if starts(offset, class) {
        let first = offset + class.len();
        // Match cleaner::bounded_class: 512 units including class="".
        let n = source[first..].iter().take(505).position(|&c| matches!(c, 34 | 60 | 62))?;
        if n == 0 || !starts(first + n, "\">") { return None; }
        first + n + 2
    } else { return None; };
    let open = skip(after);
    if !starts(open, "<head>") { return None; }
    let content = open + "<head>".len();
    let slot = skip(content);
    let generated = (starts(slot, START) && starts(slot + START.len(), END)).then_some(slot + START.len());
    Some(Head { root, content, generated })
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_MessageHtmlThemeSlot_isGeneratedReaderDocument(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jboolean {
    if html.is_null() { return 0; }
    // Avoid pinning an entire newsletter to inspect its generated prefix.
    let jni = env_table(env);
    let mut prefix = [0u16; 1024];
    let length = jni.GetStringLength.unwrap()(env, html) as usize;
    let n = length.min(prefix.len());
    jni.GetStringRegion.unwrap()(env, html, 0, n as jsize, prefix.as_mut_ptr());
    if jni.ExceptionCheck.unwrap()(env) != 0 { return 0; }
    if let Some(head) = locate(&prefix[..n]) {
        if head.generated.is_some() { return JNI_TRUE; }
        if n == length || prefix[head.content..n].iter().skip_while(|&&c| space(c)).count() >= START.len() + END.len() {
            return 0;
        }
    } else if n == length { return 0; }
    with_units(env, html, |src| locate(src)?.generated).is_some().into()
}

unsafe fn assemble(
    env: *mut JNIEnv, source: &[u16], head: Head, canvas: jstring,
    defaults: jstring, allow_remote: bool,
) -> Option<jstring> {
    let jni = env_table(env);
    let policy = if allow_remote { "" } else { LOCAL };
    let mut size = source.len();
    if !canvas.is_null() { size = size.checked_add(READER.len() + policy.len())?; }
    for css in [canvas, defaults] {
        if !css.is_null() {
            size = size.checked_add(jni.GetStringLength.unwrap()(env, css) as usize + "<style></style>".len())?;
        }
    }
    let count = jsize::try_from(size).ok()?;
    let mut out = Vec::<u16>::new();
    out.try_reserve_exact(size).ok()?;
    let style = |buf: &mut Vec<u16>, css| {
        buf.extend("<style>".encode_utf16());
        with_units(env, css, |units| Some(buf.extend_from_slice(units)))?;
        buf.extend("</style>".encode_utf16());
        Some(())
    };
    let mut cursor = 0;
    if !canvas.is_null() {
        out.extend_from_slice(&source[..head.root]);
        out.extend(READER.encode_utf16());
        out.extend_from_slice(&source[head.root..head.content]);
        out.extend(policy.encode_utf16());
        style(&mut out, canvas)?;
        cursor = head.content;
    }
    if let Some(slot) = head.generated {
        out.extend_from_slice(&source[cursor..slot]);
        style(&mut out, defaults)?;
        cursor = slot;
    }
    out.extend_from_slice(&source[cursor..]);
    if out.len() != size { return None; }
    let result = jni.NewString.unwrap()(env, out.as_ptr(), count);
    (!result.is_null()).then_some(result)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_MessageHtmlThemeSlot_render(
    env: *mut JNIEnv, _: jobject, html: jstring, canvas: jstring, defaults: jstring, remote: jboolean,
) -> jstring {
    let result = with_units(env, html, |source| {
        let Some(head) = locate(source) else { return Some(null_mut()); };
        if head.generated.is_none() && canvas.is_null() { return Some(html); }
        if head.generated.is_none() != defaults.is_null() { return Some(null_mut()); }
        assemble(env, source, head, canvas, defaults, remote == JNI_TRUE)
    });
    finish(env, result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn class_bound_and_quoted_fake_markers_use_original_utf16_offsets() {
        let fake = format!("<!DOCTYPE html SYSTEM '<html><head>{START}{END}>'>");
        let html = |n| format!("{fake}<html class=\"{}\"><head> {START}{END}", "💌".repeat(n))
            .encode_utf16().collect::<Vec<_>>();
        let valid = html(252);
        assert_eq!(locate(&valid).unwrap().generated, Some(valid.len() - END.len()));
        assert!(locate(&html(253)).is_none());
        assert!(locate(&"<html><body><head>".encode_utf16().collect::<Vec<_>>()).is_none());
    }
}
