use jni_sys::{jboolean, jint, jobject, JNIEnv, JNI_TRUE};
use mail_backend::outbox::{AttemptWindow, ProviderReport, Receipt};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_receiptV1(
    _env: *mut JNIEnv,
    _owner: jobject,
    report: jint,
    observed: jboolean,
    charged: jint,
    limit: jint,
) -> jint {
    let report = match report {
        1 => ProviderReport::Accepted,
        2 => ProviderReport::Authentication,
        3 => ProviderReport::Certificate,
        4 => ProviderReport::Rejected { permanent: true },
        5 => ProviderReport::Rejected { permanent: false },
        _ => ProviderReport::Unconfirmed,
    };
    let receipt = report.receipt((observed == JNI_TRUE).then_some(AttemptWindow { charged, limit }));
    if observed == JNI_TRUE && !matches!(receipt, Receipt::Ready | Receipt::Exhausted) {
        return Receipt::KeepClaim as jint;
    }
    receipt as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_controller_MessagingController_outboxV2(
    env: *mut JNIEnv,
    _owner: jobject,
) -> jni_sys::jbyteArray {
    unsafe { crate::smtp::load(env, &mail_backend::outbox::coordination::PLAN) }
}

use crate::buffers::{env_table, exception_pending, throw_new};
use mail_backend::outbox::journal;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_journalReadV1(
    env: *mut JNIEnv, _: jobject, key: jint,
) -> jni_sys::jstring {
    let Some(sql) = journal::READ.get(key as usize).and_then(|s| std::ffi::CString::new(*s).ok()) else {
        return core::ptr::null_mut();
    };
    unsafe { env_table(env).NewStringUTF.unwrap()(env, sql.as_ptr()) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_journalWriteV1(
    env: *mut JNIEnv, _: jobject, op: jint, limit: jint, db: jobject,
) -> jboolean {
    // At most three synchronous operations. The callback owns all bindings
    // and runs on the same thread; preserve its pending SQLite exception.
    let result = (|| unsafe {
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/ToLongBiFunction".as_ptr());
        if class.is_null() || db.is_null() || jni.IsInstanceOf.unwrap()(env, db, class) == 0 { return None; }
        let apply = jni.GetMethodID.unwrap()(env, class, c"applyAsLong".as_ptr(), c"(Ljava/lang/Object;Ljava/lang/Object;)J".as_ptr());
        if apply.is_null() { return None; }
        journal::write(op, limit, |sql, bindings| {
            let string = |text: &str| {
                let text = std::ffi::CString::new(text).ok()?;
                let s = jni.NewStringUTF.unwrap()(env, text.as_ptr());
                (!s.is_null()).then_some(jni_sys::jvalue { l: s })
            };
            let args = [string(sql)?, string(bindings)?];
            let n = jni.CallLongMethodA.unwrap()(env, db, apply, args.as_ptr());
            (!exception_pending(env)).then_some(n)
        })
    })();
    result.unwrap_or_else(|| {
        // Never mask the adapter's SQLite, cancellation or interrupt exception.
        if !unsafe { exception_pending(env) } {
            unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Outbox submission ownership changed") };
        }
        false
    }) as jboolean
}
