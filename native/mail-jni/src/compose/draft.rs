//! Android transports strings and offsets only. Desktop and Android share
//! the same query escaping, header folding and legacy draft decoder.
use crate::buffers::{env_table, exception_pending};
use crate::jvm_text::{finish, read, write};
use jni_sys::{jboolean, jclass, jint, jobjectArray, jstring, JNIEnv, JNI_TRUE};
use mail_backend::draft_identity::{build, parse, BuildIdentityHeader, ComposedSpan, FIELDS};

unsafe fn optional(env: *mut JNIEnv, value: jstring) -> Option<Option<String>> {
    if value.is_null() { Some(None) } else { read(env, value).map(Some) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderBuilder_encode(
    env: *mut JNIEnv, _: jclass, length: jint, offset: jint, has_plain: jboolean,
    plain_length: jint, plain_offset: jint, footer: jint, style: jstring, format: jstring,
    use_signature: jboolean, signature_changed: jboolean, signature: jstring, html: jboolean,
    identity_changed: jboolean, name: jstring, email: jstring, reference: jstring,
    cursor: jint, mode: jstring,
) -> jstring {
    finish(env, (|| {
        let signature_use = use_signature == JNI_TRUE;
        let signature_changed = signature_changed == JNI_TRUE;
        let identity_changed = identity_changed == JNI_TRUE;
        let signature = if signature_use && signature_changed { optional(env, signature)? } else { None };
        let name = if identity_changed { optional(env, name)? } else { None };
        let email = if identity_changed { optional(env, email)? } else { None };
        let header = build(&BuildIdentityHeader {
            body_text: "", // Both fallback spans already count UTF-16 in the JVM.
            body_span: Some(ComposedSpan { length, offset }),
            plain_body: (has_plain == JNI_TRUE).then_some(Some(ComposedSpan {
                length: plain_length, offset: plain_offset,
            })),
            footer_offset: (footer >= 0).then_some(footer),
            quote_style: &read(env, style)?,
            message_format: &read(env, format)?,
            signature_use, signature_changed, signature: signature.as_deref(),
            signature_is_html: html == JNI_TRUE,
            identity_changed, name: name.as_deref(), email: email.as_deref(),
            original_message: optional(env, reference)?.as_deref(),
            cursor_position: cursor,
            quoted_text_mode: &read(env, mode)?,
        });
        write(env, header)
    })())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_decode(
    env: *mut JNIEnv, _: jclass, input: jstring,
) -> jobjectArray {
    finish(env, (|| {
        let header = parse(&read(env, input)?);
        crate::jvm_text::fields(env, FIELDS.map(|field| header.get(field)))
    })())
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_quoteControlV1(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint, value: jint,
) -> jint {
    mail_backend::compose_presentation::quote_control(state, event, value)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_draftQuote(
    env: *mut JNIEnv, _: jclass, format: jstring, mode: jstring, style: jstring,
    single: jobjectArray, offset: jboolean, length: jboolean, alternative: jboolean,
) -> jint {
    use mail_backend::compose_presentation::{auto_part, draft_quote, AutoPart};
    let single = (|| {
        if single.is_null() { return None; }
        let jni = env_table(env);
        let n = jni.GetArrayLength.unwrap()(env, single);
        if !(1..=9).contains(&n) { return None; }
        for i in 0..n {
            let value = jni.GetObjectArrayElement.unwrap()(env, single, i);
            if value.is_null() { return None; }
            let part = crate::jvm_text::with_units(env, value as jstring, auto_part);
            jni.DeleteLocalRef.unwrap()(env, value);
            match part? {
                AutoPart::Wrapper if i + 1 < n => (),
                AutoPart::Body(kind) if i + 1 == n => return Some(kind),
                _ => return None,
            }
        }
        None
    })();
    if exception_pending(env) { return -1; }
    (|| Some(draft_quote(
        optional(env, format)?.as_deref(), optional(env, mode)?.as_deref(), optional(env, style)?.as_deref(),
        single, offset != 0, length != 0, alternative != 0,
    )))().unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_restore(
    env: *mut JNIEnv, _: jclass, source: jstring, html: jboolean, offset: jstring, length: jstring,
    parts: jobjectArray,
) -> jint {
    restore_parts(env, source, html, Span::Editor(offset, length), parts)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_restoreExact(
    env: *mut JNIEnv, _: jclass, source: jstring, html: jboolean, offset: jint, length: jint,
    parts: jobjectArray,
) -> jint {
    restore_parts(env, source, html, Span::Exact(offset, length), parts)
}

/// Strict host inputs are already-decoded text and integer evidence. No
/// provider or editor callbacks occur. Stage a receipt before exposing any
/// fields, so a malformed footer or alternative leaves no partial output.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_stageStrictV1(
    env: *mut JNIEnv, _: jclass, marked: jboolean, prefix: jboolean,
    format: jstring, plain: jstring, html: jstring, offset: jint, length: jint,
    footer: jint, alt_offset: jint, alt_length: jint, parts: jobjectArray, anchors: jni_sys::jintArray,
) -> jint {
    use crate::jvm_text::with_units;
    use mail_backend::{compose_body::restore_exact, compose_presentation::{QuoteFormat, StrictDraftBody as D,
        StrictDraftError as Error}, html_conversion::html_to_text};
    let jni = env_table(env);
    if parts.is_null() || anchors.is_null() || jni.GetArrayLength.unwrap()(env, parts) != 3 ||
        jni.GetArrayLength.unwrap()(env, anchors) != 2 { return Error::Invalid as jint; }

    let string = |source, size: usize, slice: &[u16]| {
        if slice.len() == size { return Some(source); }
        let copy = jni.NewString.unwrap()(env, slice.as_ptr(), slice.len() as jint);
        (!copy.is_null()).then_some(copy)
    };
    let render = || {
        let format = optional(env, format)?;
        let plan = match D::plan(marked == JNI_TRUE, format.as_deref(), offset, length) {
            Ok(value) => value,
            Err(error) => return Some(Err(error)),
        };
        let D::Written(format, span) = plan else {
            let authored = if !plain.is_null() { plain }
                else if html.is_null() { write(env, "")? }
                else {
                    let text = finish(env, read(env, html).and_then(|value| write(env, html_to_text(&value))));
                    if text.is_null() { return None; }
                    text
                };
            return Some(Ok(([authored, core::ptr::null_mut(), core::ptr::null_mut()], None, 0)));
        };
        let rich = matches!(format, QuoteFormat::Html);
        let source = if rich { html } else { plain };
        if source.is_null() { return Some(Err(Error::MissingBody)); }
        if !span.fits(jni.GetStringLength.unwrap()(env, source)) { return Some(Err(Error::Invalid)); }
        let primary = with_units(env, source, |text| {
            let Some(split) = restore_exact(text, rich, span.offset, span.length).ok()? else {
                return Some(Err(Error::Invalid));
            };
            let authored = if rich { write(env, html_to_text(&String::from_utf16_lossy(split.authored)))? }
                else { string(source, text.len(), split.authored)? };
            let quote = string(source, text.len(), &split.quote)?;
            let places = if rich && !split.quote.is_empty() {
                let footer = match D::footer(split.quote.len(), footer) {
                    Ok(result) => result, Err(error) => return Some(Err(error)),
                };
                let mut header = span.offset;
                if prefix == JNI_TRUE && footer == Some(span.offset) {
                    header = super::html::restore_header(&split.quote, span.offset as usize).map_or(header, |at| at as jint);
                }
                Some([header, footer.unwrap_or(span.offset)])
            } else { None };
            Some(Ok((authored, quote, places)))
        })?;
        let (authored, quote, places) = match primary {
            Ok(value) => value,
            Err(error) => return Some(Err(error)),
        };
        let mut output = [authored, quote, core::ptr::null_mut()];
        if !rich { return Some(Ok((output, None, 1))); }
        let alt = match D::alternative(!plain.is_null(), alt_offset, alt_length) {
            Ok(value) => value,
            Err(error) => return Some(Err(error)),
        };
        if let Some(span) = alt {
            if !span.fits(jni.GetStringLength.unwrap()(env, plain)) { return Some(Err(Error::Invalid)); }
            let quote = with_units(env, plain, |text| {
                let Some(split) = restore_exact(text, false, span.offset, span.length).ok()? else {
                    return Some(Err(Error::Invalid));
                };
                Some(Ok(string(plain, text.len(), &split.quote)?))
            })?;
            match quote {
                Ok(value) => output[2] = value,
                Err(error) => return Some(Err(error)),
            }
        }
        Some(Ok((output, places, if places.is_some() { 3 } else { 2 })))
    };
    match render() {
        Some(Ok((output, places, mode))) => {
            for (i, piece) in output.into_iter().enumerate() {
                jni.SetObjectArrayElement.unwrap()(env, parts, i as jint, piece);
                if exception_pending(env) { return Error::Invalid as jint; }
            }
            if let Some(places) = places {
                jni.SetIntArrayRegion.unwrap()(env, anchors, 0, 2, places.as_ptr());
                if exception_pending(env) { return Error::Invalid as jint; }
            }
            mode
        }
        Some(Err(error)) => error as jint,
        None => {
            crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot restore draft");
            Error::Invalid as jint
        }
    }
}

/// Host supplies MIME source choices and legacy Java integer evidence in
/// exactly the old order, never editor or delivery capabilities. No host IO
/// is invoked while text is borrowed from the JVM.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_IdentityHeaderParser_stageEditorV1(
    env: *mut JNIEnv, _: jclass, plan: jint, prefix: jboolean,
    offset: jstring, length: jstring, alt_offset: jstring, alt_length: jstring,
    parts: jobjectArray, anchors: jni_sys::jintArray, input: jni_sys::jobject,
) -> jint {
    use mail_backend::compose_presentation::DraftHydration;
    unsafe {
        let Some(plan) = DraftHydration::from_plan(plan) else { return -1 };
        let jni = env_table(env);
        if input.is_null() || parts.is_null() || anchors.is_null() ||
            jni.GetArrayLength.unwrap()(env, parts) != 3 || jni.GetArrayLength.unwrap()(env, anchors) != 2 {
            return -1;
        }
        let owner = jni.FindClass.unwrap()(env,
            c"app/smallthings/email/legacy/message/IdentityHeaderParser$DraftInput".as_ptr());
        if owner.is_null() { return -1; }
        let read_part = jni.GetMethodID.unwrap()(env, owner, c"readPart".as_ptr(), c"(I)Ljava/lang/String;".as_ptr());
        if read_part.is_null() { return -1; }
        let footer_id = jni.GetMethodID.unwrap()(env, owner, c"footer".as_ptr(), c"()J".as_ptr());
        if footer_id.is_null() { return -1; }

        let read_part = |kind| jni.CallObjectMethodA.unwrap()(env, input, read_part, &jni_sys::jvalue { i: kind });
        let primary = read_part(plan.primary);
        if exception_pending(env) { return -1; }
        if primary.is_null() { return -2; }
        jni.SetObjectArrayElement.unwrap()(env, parts, 0, primary);
        if exception_pending(env) { return -1; }
        if plan.primary == 0 {
            return if plan.recover && jni.GetStringLength.unwrap()(env, primary) == 0 { -2 } else { 0 };
        }

        let start = if plan.requires_split(!length.is_null()) {
            restore_to(env, primary, plan.html(), Span::Editor(offset, length), parts, Some(0), 1)
        } else { -1 };
        if exception_pending(env) { return -1; }
        let authored = jni.GetObjectArrayElement.unwrap()(env, parts, 0);
        if authored.is_null() { return -1; }
        let authored_empty = jni.GetStringLength.unwrap()(env, authored) == 0;
        jni.DeleteLocalRef.unwrap()(env, authored);
        if !plan.accepts_range(start, authored_empty) { return -3; }

        if plan.alternative {
            let secondary = read_part(3);
            if exception_pending(env) { return -1; }
            if !secondary.is_null() {
                restore_to(env, secondary, false, Span::Editor(alt_offset, alt_length), parts, None, 2);
                if exception_pending(env) { return -1; }
                jni.DeleteLocalRef.unwrap()(env, secondary);
            }
        }
        if !plan.html() { return 1; }

        let footer = jni.CallLongMethodA.unwrap()(env, input, footer_id, core::ptr::null());
        if exception_pending(env) { return -1; }
        let footer = if footer == 1 << 32 { None } else {
            let Ok(footer) = i32::try_from(footer) else { return -4 };
            Some(footer)
        };
        let source = jni.GetObjectArrayElement.unwrap()(env, parts, 1);
        if source.is_null() { return -1; }
        if jni.GetStringLength.unwrap()(env, source) == 0 { return 2; }
        let mut header = start;
        if prefix == JNI_TRUE && footer == Some(start) {
            use crate::jvm_text::with_units;
            header = with_units(env, source, |text| {
                super::html::restore_header(text, start as usize).map(|value| value as jint)
            }).unwrap_or(start);
            if exception_pending(env) { return -1; }
        }
        let positions = [header, footer.unwrap_or(start)];
        jni.SetIntArrayRegion.unwrap()(env, anchors, 0, 2, positions.as_ptr());
        if exception_pending(env) { -1 } else { 3 }
    }
}

enum Span {
    Editor(jstring, jstring),
    Exact(jint, jint),
}

unsafe fn restore_parts(
    env: *mut JNIEnv, source: jstring, html: jboolean, span: Span, parts: jobjectArray,
) -> jint {
    let jni = env_table(env);
    let count = if parts.is_null() { 0 } else { jni.GetArrayLength.unwrap()(env, parts) };
    if count != 2 && !(count == 1 && html != JNI_TRUE) {
        crate::buffers::throw_new(env, c"java/lang/IllegalArgumentException", c"Invalid draft output");
        return -1;
    }
    restore_to(env, source, html == JNI_TRUE, span, parts, (count == 2).then_some(0), count - 1)
}

unsafe fn restore_to(env: *mut JNIEnv, source: jstring, html: bool, span: Span, parts: jobjectArray,
    authored_slot: Option<jint>, quote_slot: jint,
) -> jint {
    use crate::jvm_text::with_units;
    use mail_backend::{compose_body, html_conversion};
    let jni = env_table(env);
    let number = |s| optional(env, s).map(|s| s.as_deref().unwrap_or("0").parse::<i32>().ok());
    let result = (|| {
        let (offset, length, exact) = match span {
            Span::Exact(offset, length) => (offset, length, true),
            Span::Editor(offset, length) => {
                let Some(offset) = number(offset)? else { return Some(-1) };
                let Some(length) = number(length)? else { return Some(-1) };
                (offset, length, false)
            }
        };
        let restore = if exact { compose_body::restore_exact } else { compose_body::restore };
        with_units(env, source, |text| {
            let Some(split) = restore(text, html, offset, length).ok()? else {
                return Some(-1);
            };
            let string = |slice: &[u16]| {
                if slice.len() == text.len() { return Some(source); }
                let s = jni.NewString.unwrap()(env, slice.as_ptr(), slice.len() as jint);
                (!s.is_null()).then_some(s)
            };
            if let Some(slot) = authored_slot {
                let reply = if html {
                    write(env, html_conversion::html_to_text(&String::from_utf16_lossy(split.authored)))?
                } else {
                    string(split.authored)?
                };
                jni.SetObjectArrayElement.unwrap()(env, parts, slot, reply);
                if exception_pending(env) { return None; }
            }
            let quoted = string(&split.quote)?;
            jni.SetObjectArrayElement.unwrap()(env, parts, quote_slot, quoted);
            Some(split.offset as jint)
        })
    })();
    result.unwrap_or_else(|| {
        crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot restore draft");
        -1
    })
}
