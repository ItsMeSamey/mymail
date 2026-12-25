//! Synchronous projection of one caller-owned Android transaction. No app
//! references, database context, or receipt escapes this JNI frame.
use crate::buffers::{env_table, exception_pending, throw_new};
use jni_sys::{jboolean, jint, jobject, jstring, jvalue, JNIEnv};
use mail_backend::composer_journal::{self, Error, Reply, Step};
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_ComposerJournalBackend_statementV1(
    env: *mut JNIEnv, _: jobject, op: jint,
) -> jstring {
    composer_journal::statement(op).map_or(null_mut(), |sql| env_table(env).NewStringUTF.unwrap()(env, sql.as_ptr()))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_ComposerJournalBackend_phaseV1(
    env: *mut JNIEnv, _: jobject, word: jstring,
) -> jint {
    crate::jvm_text::with_units(env, word, |word| Some(composer_journal::phase(word))).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_mailstore_ComposerJournalBackend_reentryTableV1(
    _: *mut JNIEnv, _: jobject,
) -> jint {
    composer_journal::reentry_table() as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mailstore_ComposerJournalBackend_prepareV1(
    env: *mut JNIEnv, _: jobject, has_draft: jboolean, host: jobject,
) -> jobject {
    let jni = env_table(env);
    let result = (|| {
        let class = jni.FindClass.unwrap()(env, c"java/util/function/IntFunction".as_ptr());
        if class.is_null() || host.is_null() || jni.IsInstanceOf.unwrap()(env, host, class) == 0 {
            return Err(Error::Bridge);
        }
        let apply = jni.GetMethodID.unwrap()(env, class, c"apply".as_ptr(),
            c"(I)Ljava/lang/Object;".as_ptr());
        if apply.is_null() { return Err(Error::Bridge); }
        let boolean = jni.FindClass.unwrap()(env, c"java/lang/Boolean".as_ptr());
        if boolean.is_null() { return Err(Error::Bridge); }
        let unbox = jni.GetMethodID.unwrap()(env, boolean, c"booleanValue".as_ptr(), c"()Z".as_ptr());
        if unbox.is_null() { return Err(Error::Bridge); }
        let call = |step: Step| {
            jni.CallObjectMethodA.unwrap()(env, host, apply, &jvalue { i: step as jint })
        };
        let result = composer_journal::prepare(has_draft != 0, |step| {
            let value = call(step);
            if exception_pending(env) { return None; }
            if matches!(step, Step::Find | Step::Insert) {
                return Some(Reply::Row((!value.is_null()).then_some(value)));
            }
            if value.is_null() || jni.IsInstanceOf.unwrap()(env, value, boolean) == 0 { return None; }
            let yes = jni.CallBooleanMethodA.unwrap()(env, value, unbox, core::ptr::null()) != 0;
            jni.DeleteLocalRef.unwrap()(env, value);
            (!exception_pending(env)).then_some(Reply::Yes(yes))
        });
        if result == Err(Error::Busy) { call(Step::Busy); } // preserves ComposeSourceBusy's JVM type
        result
    })();
    match result {
        Ok(row) => row,
        Err(error) => {
            let message = match error {
                Error::DifferentSource => c"Check failed.",
                Error::MissingDraft => c"Draft revision is unavailable",
                Error::Busy | Error::Bridge => c"Composer journal unavailable",
            };
            throw_new(env, c"java/lang/IllegalStateException", message);
            null_mut()
        }
    }
}
