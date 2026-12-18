use core::ffi::c_void;
use core::ptr::null_mut;
use jni_sys::{jboolean, jint, jintArray, jlong, jobject, jstring, JNIEnv, JNI_TRUE};

#[cfg(feature = "thread-headers")]
mod thread_store;

extern "C" {
    fn mail_thread_headers_v1(
        references: *const u16,
        references_len: i32,
        reply: *const u16,
        reply_len: i32,
        context: *mut c_void,
        receive: unsafe extern "C" fn(*mut c_void, *const i32, i32),
    );
    fn mail_reader_refile_capabilities_v1(
        can_move: bool,
        can_copy: bool,
        current: i64,
        archive: i64,
        spam: i64,
    ) -> u8;
}

struct ThreadOutput {
    env: *mut JNIEnv,
    result: jintArray,
}

unsafe extern "C" fn receive_thread_spans(context: *mut c_void, spans: *const i32, count: i32) {
    let output = &mut *context.cast::<ThreadOutput>();
    let env = output.env;
    let jni = &**env;
    output.result = jni.NewIntArray.unwrap()(env, count);
    if count != 0 && !output.result.is_null() {
        jni.SetIntArrayRegion.unwrap()(env, output.result, 0, count, spans);
    }
}

#[cfg(feature = "thread-headers")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_spans(
    env: *mut JNIEnv,
    _owner: jobject,
    refs: jstring,
    reply: jstring,
) -> jintArray {
    let jni = &**env;
    let length = |string: jstring| {
        if string.is_null() {
            0
        } else {
            jni.GetStringLength.unwrap()(env, string)
        }
    };
    let chars = |string, len| {
        if len == 0 {
            core::ptr::null()
        } else {
            jni.GetStringChars.unwrap()(env, string, null_mut())
        }
    };

    let refs_len = length(refs);
    let reply_len = length(reply);
    let refs_text = chars(refs, refs_len);
    if refs_len != 0 && refs_text.is_null() {
        return null_mut();
    }

    let reply_text = chars(reply, reply_len);
    let mut output = ThreadOutput {
        env,
        result: null_mut(),
    };
    if reply_len == 0 || !reply_text.is_null() {
        mail_thread_headers_v1(
            refs_text,
            refs_len,
            reply_text,
            reply_len,
            (&mut output as *mut ThreadOutput).cast(),
            receive_thread_spans,
        );
    }
    if !reply_text.is_null() {
        jni.ReleaseStringChars.unwrap()(env, reply, reply_text);
    }
    if !refs_text.is_null() {
        jni.ReleaseStringChars.unwrap()(env, refs, refs_text);
    }
    output.result
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_refile(
    _env: *mut JNIEnv,
    _owner: jobject,
    can_move: jboolean,
    can_copy: jboolean,
    current: jlong,
    archive: jlong,
    spam: jlong,
) -> jint {
    unsafe {
        mail_reader_refile_capabilities_v1(
            can_move == JNI_TRUE,
            can_copy == JNI_TRUE,
            current,
            archive,
            spam,
        )
    }
    .into()
}

#[cfg(feature = "reader-refile")]
mod checkpoint;

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_viewerOrderV1(
    _: *mut JNIEnv, _: jobject, generic: jboolean, same: jboolean,
) -> jint {
    let [first, second, last] = mail_backend::attachment::viewer::viewer_order(generic == JNI_TRUE, same == JNI_TRUE);
    first as jint | ((second as jint) << 2) | ((last as jint) << 4)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_route(
    _: *mut JNIEnv, _: jobject, input: jint, mask: jint, outbox: jboolean, fact: jboolean, probe: jint,
) -> jint {
    mail_backend::reader_session::command::route(input, mask, outbox == JNI_TRUE, fact == JNI_TRUE, probe) as jint
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_headerPlansV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::reader_session::command::HEADER_POPUPS;
    unsafe {
        let jni = crate::buffers::env_table(env);
        let count = HEADER_POPUPS.len() as jint;
        let array = jni.NewByteArray.unwrap()(env, count);
        if !array.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, array, 0, count, HEADER_POPUPS.as_ptr().cast());
        }
        array
    }
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_selectedStartPlansV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::reader_session::loader::SELECTED_START_PLANS;
    unsafe {
        let jni = crate::buffers::env_table(env);
        let count = SELECTED_START_PLANS.len() as jint;
        let array = jni.NewByteArray.unwrap()(env, count);
        if !array.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, array, 0, count, SELECTED_START_PLANS.as_ptr().cast());
        }
        array
    }
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_refileRepliesV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::reader_session::command::REFILE_REPLIES;
    unsafe {
        let jni = crate::buffers::env_table(env);
        let count = REFILE_REPLIES.len() as jint;
        let array = jni.NewByteArray.unwrap()(env, count);
        if !array.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, array, 0, count, REFILE_REPLIES.as_ptr().cast());
        }
        array
    }
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_deliver(
    _: *mut JNIEnv, _: jobject, state: jlong, event: jint, facts: jint, reason: jint,
) -> jlong {
    mail_backend::reader_session::delivery::transition(state as u64, event, facts, reason) as jlong
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_contextPlan(
    env: *mut JNIEnv, _: jobject, link: jstring, text: jboolean, image: jstring, resolved: jboolean,
) -> jint {
    // No scheme is distinct from no target. An unknown or long scheme is
    // opaque; never copy a full link or inline-image payload into Rust.
    let scheme = |s: jstring| -> Option<Option<String>> {
        if s.is_null() { return Some(None); }
        let j = crate::buffers::env_table(env);
        if j.GetStringLength.unwrap()(env, s) > 6 { return Some(Some(String::new())); }
        crate::jvm_text::read(env, s).map(Some)
    };
    let Some(link) = scheme(link) else { return 0 };
    let Some(image) = scheme(image) else { return 0 };
    mail_backend::reader_session::content::menu(link.as_deref(), text == JNI_TRUE,
        image.as_deref(), resolved == JNI_TRUE) as jint
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_advance(
    _: *mut JNIEnv, _: jobject, scene: jlong, event: jint, ticket: jlong,
) -> jlong {
    mail_backend::reader_session::presentation::transition(scene as u64, event, ticket as u64) as jlong
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_feedbackV1(
    _: *mut JNIEnv, _: jobject, state: jlong, event: jint, time: jlong,
    facts: jint, current: jint, maximum: jint,
) -> jlong {
    mail_backend::reader_session::loading_feedback::transition(state as u64, event, time as u64, facts, current, maximum) as jlong
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_preview(
    _: *mut JNIEnv, _: jobject, event: jint, owned: jboolean, ticket: jboolean, geometry: jboolean,
) -> jint {
    mail_backend::reader_session::preview::step(event, owned == JNI_TRUE,
        ticket == JNI_TRUE, geometry == JNI_TRUE) as jint
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_wake(
    _: *mut JNIEnv, _: jobject, attempts: jint, sized: jboolean, shown: jboolean,
) -> jint {
    mail_backend::reader_session::preview::wake(attempts, sized == JNI_TRUE, shown == JNI_TRUE) as jint
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_surface(
    _: *mut JNIEnv, _: jobject, scene: jlong, ticket: jlong, visible: jboolean, empty: jboolean,
    cards: jboolean, pending: jboolean, cards_visible: jboolean, no_body: jboolean, window: jboolean,
    evidence: jint, html: jboolean, hidden: jboolean, granted: jboolean,
) -> jint {
    mail_backend::reader_session::presentation::surface(scene as u64, ticket as u64,
        visible == JNI_TRUE, empty == JNI_TRUE, cards == JNI_TRUE, pending == JNI_TRUE,
        cards_visible == JNI_TRUE, no_body == JNI_TRUE, window == JNI_TRUE, evidence,
        html == JNI_TRUE, hidden == JNI_TRUE, granted == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_attachmentPlansV1(
    env: *mut JNIEnv, _: jobject,
) -> jintArray {
    let rules = mail_backend::attachment::binding::plans();
    let count = rules.len() as jint;
    unsafe {
        let jni = crate::buffers::env_table(env);
        let result = jni.NewIntArray.unwrap()(env, count);
        if !result.is_null() {
            jni.SetIntArrayRegion.unwrap()(env, result, 0, count, rules.as_ptr());
        }
        result
    }
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_message_ReaderLoad_transition(
    _: *mut JNIEnv, _: jobject, state: jint, event: jint, a: jboolean, b: jboolean, c: jboolean,
) -> jlong {
    mail_backend::reader_session::loader::transition(state, event, a == JNI_TRUE, b == JNI_TRUE, c == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_message_ReaderLoad_readPlan(
    _: *mut JNIEnv, _: jobject, metadata: jboolean, draft: jboolean, selected: jboolean,
) -> jint {
    mail_backend::reader_session::loader::read_plan(metadata == JNI_TRUE, draft == JNI_TRUE, selected == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_message_ReaderLoad_start(
    _: *mut JNIEnv, _: jobject, changed: jboolean, cached: jboolean, requested: jboolean,
) -> jint {
    mail_backend::reader_session::loader::start(changed == JNI_TRUE, cached == JNI_TRUE, requested == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_message_ReaderLoad_decoderMatches(
    _: *mut JNIEnv, _: jobject, source: jboolean, annotations: jboolean,
    need_plain: jboolean, includes_plain: jboolean, formatted: jboolean,
) -> jboolean {
    mail_backend::reader_session::loader::decoder_matches(source == JNI_TRUE, annotations == JNI_TRUE,
        need_plain == JNI_TRUE, includes_plain == JNI_TRUE, formatted == JNI_TRUE) as jboolean
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ReaderSecurity_catalog(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    let rows = mail_backend::reader_session::security_display::catalog();
    let jni = crate::buffers::env_table(env);
    let result = jni.NewByteArray.unwrap()(env, rows.len() as jint);
    if !result.is_null() {
        jni.SetByteArrayRegion.unwrap()(env, result, 0, rows.len() as jint, rows.as_ptr());
    }
    result
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_view_ReaderSecurity_status(
    _: *mut JNIEnv, _: jobject, error: jint, encryption: jint, signature: jint, sender: jint,
) -> jint {
    match mail_backend::reader_session::security_display::status(error, encryption, signature, sender) {
        Ok(status) => status as jint,
        Err(code) => code,
    }
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_view_ReaderSecurity_interaction(
    _: *mut JNIEnv, _: jobject, pending: jboolean, event: jint, success: jboolean,
) -> jint {
    mail_backend::reader_session::security_display::interaction(pending == JNI_TRUE, event, success == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_document(
    _: *mut JNIEnv, _: jobject, state: jint, event: jint, closed: jboolean, readable: jboolean,
) -> jint {
    mail_backend::reader_session::images::document(state, event, closed == JNI_TRUE, readable == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_contact(
    _: *mut JNIEnv, _: jobject, state: jint, event: jint, current: jboolean, value: jboolean,
) -> jint {
    mail_backend::reader_session::images::contact(state, event, current == JNI_TRUE, value == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPresentation_headerImages(
    _: *mut JNIEnv, _: jobject, state: jint, event: jint, a: jboolean, b: jboolean, c: jboolean,
) -> jint {
    mail_backend::reader_session::images::header(state, event, a == JNI_TRUE, b == JNI_TRUE, c == JNI_TRUE)
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_readerActionPlansV1(
    env: *mut JNIEnv, _: jobject,
) -> jintArray {
    use mail_backend::reader_session::action_lease::POLICY;
    let count = POLICY.len() as jint;
    unsafe {
        let jni = crate::buffers::env_table(env);
        let result = jni.NewIntArray.unwrap()(env, count);
        if !result.is_null() {
            jni.SetIntArrayRegion.unwrap()(env, result, 0, count, POLICY.as_ptr());
        }
        result
    }
}
