use std::ptr;

use jni_sys::{jboolean, jclass, jint, jintArray, jstring, JNIEnv};
use mail_backend::compose_quote::{header_quote, html, prefix_quote, LineRules};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_senderChange(
    _env: *mut JNIEnv, _owner: jclass, same: jboolean, editing: jboolean, dirty: jboolean,
    active: jboolean, previous: jboolean, matches: jboolean,
) -> jint {
    use mail_backend::compose_envelope::{sender_change, DraftHandoff, SenderChange};
    match sender_change(same != 0, editing != 0, dirty != 0, active != 0, previous != 0, matches != 0) {
        SenderChange::IdentityOnly => 0,
        SenderChange::Switch { draft, detach_reference, replace } => {
            let handoff = match draft {
                DraftHandoff::KeepPrevious => 0,
                DraftHandoff::ParkActive => 2,
                DraftHandoff::RecoverPrevious => 4,
            };
            1 | handoff | ((detach_reference as jint) << 3) | ((replace as jint) << 4)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_senderPresentation(
    _: *mut JNIEnv, _: jclass, name: jboolean, email: jboolean, signature: jboolean, html: jboolean,
    enabled: jboolean, fallback_html: jboolean, present: jboolean,
) -> jint {
    let plan = mail_backend::compose_envelope::sender_presentation(
        name != 0, email != 0, (signature != 0).then_some(html != 0),
        enabled != 0, fallback_html != 0, present != 0,
    );
    plan.changed as jint | ((plan.signature_changed as jint) << 1) | ((plan.enabled as jint) << 2)
        | ((plan.html as jint) << 3) | ((plan.preview as jint) << 4)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_plainText(
    _env: *mut JNIEnv, _owner: jclass, included: jboolean, quote: jboolean, recipient: jboolean,
) -> jboolean {
    use mail_backend::compose_envelope::{compose_format, ComposeFormat};
    (compose_format(included != 0, quote != 0, recipient != 0) == ComposeFormat::Text) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_draftWriteV2(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint, active: jboolean,
    value: jboolean, edited: jboolean,
) -> jint {
    mail_backend::composer_write::retained_draft_step(state, event, active != 0, value != 0, edited != 0)
        .unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_editorProgressV1(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint, value: jint,
) -> jint {
    mail_backend::composer_write::EditorProgress::from_wire(state).apply(event, value).wire()
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_access(
    _env: *mut JNIEnv, _owner: jclass, pending: jboolean, initializing: jboolean,
) -> jint {
    mail_backend::composer_navigation::editor_access(pending != 0, initializing != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_activityOwnerV1(
    _: *mut JNIEnv, _: jclass, request: jint, camera: jint, success: jboolean,
) -> jint {
    mail_backend::composer_navigation::activity_owner(request, camera, success != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_pickerResultV1(
    _: *mut JNIEnv, _: jclass, request: jint, attachment: jboolean, usable: jboolean,
) -> jint {
    mail_backend::composer_navigation::picker_result(request, attachment != 0, usable != 0)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_content(
    _env: *mut JNIEnv, _owner: jclass, dirty: jboolean, body: jboolean,
    subject: jboolean, attachment: jboolean,
) -> jint {
    mail_backend::composer_navigation::ContentCheck::probe(
        dirty != 0, body != 0, subject != 0, attachment != 0,
    ) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_autosave(
    _env: *mut JNIEnv, _owner: jclass, changing: jboolean, subactivity: jboolean,
    building: jboolean, pending: jboolean, dirty: jboolean, account: jboolean,
    initializing: jboolean, folder: jboolean, missing: jboolean,
) -> jboolean {
    use mail_backend::composer_navigation::{implicit_save_allowed, PauseContext};
    let context = PauseContext {
        changing_configuration: changing != 0, in_subactivity: subactivity != 0,
        building_message: building != 0, pending_write: pending != 0,
    };
    (context.requests_implicit_save() && implicit_save_allowed(
        dirty != 0, account != 0, initializing != 0, folder != 0, missing != 0,
    )) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_sourceBeginV1(
    _: *mut JNIEnv, _: jclass, requested: jint, external: jboolean,
    processed: jboolean, restoring: jboolean, marked: jboolean, failed: jboolean, continued: jboolean,
) -> jint {
    mail_backend::composer_source::AndroidSource::launch(
        requested, external != 0, processed != 0, restoring != 0, marked != 0, failed != 0, continued != 0,
    )
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_sourceTransitionV1(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint,
) -> jint {
    mail_backend::composer_source::AndroidSource::transition(state, event)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_sourceHeaders(
    _: *mut JNIEnv, _: jclass, reply: jboolean, vacant: jboolean, subject: jboolean, parent: jboolean,
) -> jint {
    let plan = mail_backend::composer_source::SourceHeaders::new(
        reply != 0, vacant != 0, subject != 0, parent != 0);
    plan.seed_subject as jint | (plan.parent as jint) << 1 | (plan.chain as jint) << 2
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_sourceDeliveryV2(
    _: *mut JNIEnv, _: jclass, state: jint, edit_quote: jboolean,
    loaded: jboolean, incomplete: jboolean, decoded: jboolean,
) -> jint {
    use mail_backend::composer_source::{AndroidSource, Delivery, SourceReadiness};
    let result = (loaded != 0).then_some(SourceReadiness {
        incomplete: incomplete != 0, decoded_draft_attachments: decoded != 0,
    }).ok_or(());
    match AndroidSource::delivery(state, edit_quote != 0, result) {
        Delivery::Initialize => 1,
        Delivery::RefreshQuote => 2,
        Delivery::RefreshDraftAttachments => 3,
        Delivery::RejectDraftAttachments => 4,
        Delivery::CloseDraft => 5,
        Delivery::Failed { recover: false, .. } => 6,
        Delivery::Failed { recover: true, .. } => 7,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_exitRoute(
    _env: *mut JNIEnv, _owner: jclass, unsaved: jboolean, folder: jboolean,
    saved: jboolean, editing: jboolean, up: jboolean,
) -> jint {
    use mail_backend::composer_navigation::{exit_route, Destination, DraftDialog, ExitRoute};
    match exit_route(unsaved != 0, folder != 0, saved != 0, editing != 0, up != 0) {
        ExitRoute::Ask(DraftDialog::SaveOrDiscard) => 1,
        ExitRoute::Ask(DraftDialog::DiscardWithoutDraftFolder) => 2,
        ExitRoute::Ask(DraftDialog::ConfirmDiscard) => 3,
        ExitRoute::DiscardNew => 4,
        ExitRoute::Close(Destination::Finish) => 5,
        ExitRoute::Close(Destination::DefaultFolder) => 6,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_draftPanelV1(
    _env: *mut JNIEnv, _owner: jclass, sheet: jint, saved: jboolean, up: jboolean,
) -> jint {
    use mail_backend::composer_navigation::DraftDialog;
    let kind = match sheet {
        1 => DraftDialog::SaveOrDiscard,
        2 => DraftDialog::DiscardWithoutDraftFolder,
        3 => DraftDialog::ConfirmDiscard,
        _ => return 0,
    };
    kind.panel(saved != 0, up != 0).wire()
}

#[derive(Clone, Copy)]
struct Span {
    data: *const u16,
    len: usize,
}

// A null anchor array requests the plain-text alternative. Only evaluate
// the selected formatter; the same MIME fields feed both formats.
unsafe fn quote(
    env: *mut JNIEnv, anchors: jintArray, plain: impl FnOnce() -> Result<Vec<u16>, ()>,
    rich: impl FnOnce() -> Result<html::Quote, ()>,
) -> jstring {
    let output = if anchors.is_null() {
        plain().ok()
    } else {
        rich().ok().and_then(|quote| {
            let positions = [quote.header as jint, quote.footer as jint];
            (**env).SetIntArrayRegion.unwrap()(env, anchors, 0, 2, positions.as_ptr());
            (!crate::buffers::exception_pending(env)).then_some(quote.text)
        })
    };
    crate::jvm_text::finish(env, output.and_then(|text| {
        let value = (**env).NewString.unwrap()(env, text.as_ptr(), text.len() as jint);
        (!value.is_null()).then_some(value)
    }))
}

unsafe fn read_span(env: *mut JNIEnv, text: jstring) -> Option<Span> {
    unsafe {
        let len = (**env).GetStringLength.unwrap()(env, text) as usize;
        let data = (**env).GetStringChars.unwrap()(env, text, ptr::null_mut());
        if data.is_null() {
            None
        } else {
            Some(Span { data, len })
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_view_RecipientSelectView_popup(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint, field: jint, units: jint, current: jboolean,
) -> jint {
    mail_backend::compose_recipients::popup::step(state, event, field, units, current != 0)
}

// The callback borrows JVM UTF-16 only for its synchronous invocation.
// Release partial acquisitions even if a JVM allocation has failed.
unsafe fn with_text<const N: usize, T: Default>(
    env: *mut JNIEnv, inputs: [jstring; N], consume: impl FnOnce([Span; N]) -> T,
) -> T {
    let mut spans = [Span { data: ptr::null(), len: 0 }; N];
    let mut count = 0;
    unsafe {
        for (input, slot) in inputs.into_iter().zip(&mut spans) {
            if input.is_null() {
                crate::buffers::throw_new(env, c"java/lang/NullPointerException", c"Missing quote field");
                break;
            }
            let Some(span) = read_span(env, input) else { break };
            *slot = span;
            count += 1;
        }
        let result = if count == N { consume(spans) } else { T::default() };
        for index in (0..count).rev() {
            (**env).ReleaseStringChars.unwrap()(env, inputs[index], spans[index].data);
        }
        result
    }
}

mod draft;
mod mailto;
mod fields;
mod contacts;
mod reply;
mod attachments;
mod journal;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_intentImportV1(
    _: *mut JNIEnv, _: jclass, action: jint,
) -> jint {
    mail_backend::composer_navigation::intent_import(action)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerNavigation_shareHeaderV1(
    env: *mut JNIEnv, _: jclass, subject_present: jboolean, subject_label: jstring, subject: jstring,
    date_label: jstring, date: jstring, from_label: jstring, from: jstring, to_label: jstring, to: jstring,
    cc_label: jstring, cc: jstring,
) -> jstring {
    let input = [subject_label, subject, date_label, date, from_label, from, to_label, to, cc_label, cc];
    unsafe {
        with_text(env, input, |spans| {
            let [subject_label, subject, date_label, date, from_label, from, to_label, to, cc_label, cc] =
                spans.map(|span| std::slice::from_raw_parts(span.data, span.len));
            crate::jvm_text::finish(env,
                mail_backend::compose_quote::share_header(
                    (subject_label, (subject_present != 0).then_some(subject)), (date_label, date),
                    (from_label, from), (to_label, to), (cc_label, cc),
                ).ok().and_then(|text| {
                    let value = (**env).NewString.unwrap()(env, text.as_ptr(), text.len() as jint);
                    (!value.is_null()).then_some(value)
                })
            )
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeMessage_compactReferences(
    env: *mut JNIEnv, _type: jclass, value: jstring,
) -> jstring {
    use std::borrow::Cow;
    unsafe {
        with_text(env, [value], |[span]| {
            let normalized = std::slice::from_raw_parts(span.data, span.len);
            match mail_backend::message_id::compact_references(normalized) {
                Ok(Some(Cow::Borrowed(_))) => value,
                Ok(Some(Cow::Owned(out))) => (**env).NewString.unwrap()(env, out.as_ptr(), out.len() as jint),
                Ok(None) => ptr::null_mut(),
                Err(_) => {
                    crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot compact References");
                    ptr::null_mut()
                }
            }
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_quote_ComposeQuote_replyEnd(
    env: *mut JNIEnv, _type: jclass, text: jstring,
) -> jint {
    unsafe {
        with_text(env, [text], |[s]| {
            mail_backend::compose_quote::reply_end(std::slice::from_raw_parts(s.data, s.len)) as jint
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_quote_ComposeQuote_headerQuote(
    env: *mut JNIEnv, _type: jclass, separator: jstring, from_label: jstring, from: jstring,
    date_label: jstring, date: jstring, to_label: jstring, to: jstring, cc_label: jstring,
    cc: jstring, subject_label: jstring, subject: jstring, body: jstring,
    flags: jint, anchors: jintArray,
) -> jstring {
    let fields = [separator, from_label, from, date_label, date,
        to_label, if to.is_null() { to_label } else { to },
        cc_label, if cc.is_null() { cc_label } else { cc },
        subject_label, if subject.is_null() { subject_label } else { subject }, body];
    unsafe {
        with_text(env, fields, |spans| {
            let s = spans.map(|span| std::slice::from_raw_parts(span.data, span.len));
            let to = (!to.is_null()).then_some(s[6]);
            let cc = (!cc.is_null()).then_some(s[8]);
            let subject = (!subject.is_null()).then_some(s[10]);
            quote(env, anchors, || header_quote(
                s[0], (s[1], s[2]), (s[3], s[4]), (s[5], to.unwrap_or_default()),
                (s[7], cc.unwrap_or_default()), (s[9], subject),
                mail_backend::compose_quote::reply_body(s[11], flags & 8 != 0),
            ), || html::header(s[11], [
                (s[1], Some(s[2])), (s[3], Some(s[4])), (s[5], to), (s[7], cc), (s[9], subject),
            ], flags & 4 != 0))
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_quote_ComposeQuote_prefixQuote(
    env: *mut JNIEnv,
    _type: jclass,
    attribution: jstring,
    body: jstring,
    prefix: jstring,
    flags: jint,
    anchors: jintArray,
) -> jstring {
    unsafe {
        with_text(env, [attribution, body, prefix], |spans| {
            let [label, text, prefix] = spans.map(|span| std::slice::from_raw_parts(span.data, span.len));
            quote(env, anchors, || {
                let body = mail_backend::compose_quote::reply_body(text, flags & 8 != 0);
                prefix_quote(label, body, prefix, LineRules {
                    prefix_empty: flags & 1 != 0, vertical_breaks: flags & 2 != 0,
                })
            }, || html::prefix(text, label, flags & 4 != 0))
        })
    }
}
