//! One JNI call per stored column or editor candidate batch. The parse=false
//! constructor materializes records without reentering the parser.
use super::{null_mut, env_table, throw_new, jclass, jint, jstring, jvalue, JNIEnv, Vm};
use crate::mime_decode::with_text;
use jni_sys::{jobjectArray, JNI_FALSE};
use mail_backend::message_domain::{entered_address, packed_address::{android_record_count, android_records, append}};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_AddressStorage_unpack(
    env: *mut JNIEnv, _: jclass, data: jstring,
) -> jobjectArray {
    unsafe { decode(env, data, None) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_AddressStorage_tokenize(
    env: *mut JNIEnv, _: jclass, data: jstring, first: jni_sys::jboolean,
) -> jobjectArray {
    unsafe { decode(env, data, Some(first != JNI_FALSE)) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_AddressStorage_completesOnSeparator(
    env: *mut JNIEnv, _: jclass, prefix: jstring, separator: jni_sys::jchar,
) -> jni_sys::jboolean {
    unsafe {
        with_text(env, prefix, JNI_FALSE, |units| entered_address::completes_on_separator(units, separator) as _)
    }
}

unsafe fn decode(env: *mut JNIEnv, data: jstring, entered: Option<bool>) -> jobjectArray {
    let result = unsafe {
        with_text(env, data, Err(()), |units| {
            let Some(first) = entered else {
                return array(env, android_record_count(units), android_records(units), None);
            };
            if entered_address::bare(units, first) {
                return array(env, 1, core::iter::once((units, None)), None);
            }
            let parsed = entered_address::parse(units, first)?;
            let rows = parsed.rows();
            array(env, rows.len(), rows, None)
        })
    };
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Cannot read stored addresses"); }
        null_mut()
    })
}

/// Ordinary results keep the existing Address[] representation. Only the
/// rejected receipt needs Object[] so its trailing String can carry the exact
/// original mailbox. Accepted rows still go through the host's unchanged
/// MIME normalization before it reports that failure.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_AddressStorage_editorCandidatesV1(
    env: *mut JNIEnv, _: jclass, data: jstring,
) -> jobjectArray {
    use mail_backend::mailbox::{recipient, RecipientValidation::*};
    let result = unsafe {
        with_text(env, data, Err(()), |units| {
            if entered_address::bare(units, false) {
                return match recipient(units) {
                    Accept => array(env, 1, core::iter::once((units, None)), None),
                    Skip => array(env, 0, core::iter::empty(), None),
                    NonAscii => array(env, 0, core::iter::empty(), Some(units)),
                };
            }
            let parsed = entered_address::parse(units, false)?.for_editor();
            let rows = parsed.rows();
            array(env, rows.len(), rows, parsed.unsupported())
        })
    };
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Cannot read stored addresses"); }
        null_mut()
    })
}

unsafe fn array<'a>(env: *mut JNIEnv, count: usize,
    rows: impl Iterator<Item = (&'a [u16], Option<&'a [u16]>)>, rejected: Option<&[u16]>,
) -> Result<jobjectArray, ()> {
    let vm = Vm(env);
    unsafe {
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"app/smallthings/email/legacy/mail/Address".as_ptr());
        if class.is_null() { return Err(()); }
        let ctor = vm.method(class, c"<init>", c"(Ljava/lang/String;Ljava/lang/String;Z)V")?;
        let n = jint::try_from(count.checked_add(usize::from(rejected.is_some())).ok_or(())?).map_err(|_| ())?;
        let row_class = if rejected.is_some() {
            let object = jni.FindClass.unwrap()(env, c"java/lang/Object".as_ptr());
            if object.is_null() { return Err(()); }
            object
        } else { class };
        let array = jni.NewObjectArray.unwrap()(env, n, row_class, null_mut());
        if array.is_null() { return Err(()); }
        let string = |slice: &[u16]| {
            let text = jni.NewString.unwrap()(env, slice.as_ptr(), slice.len() as jint);
            if text.is_null() { Err(()) } else { Ok(text) }
        };
        for (i, (mailbox, personal)) in rows.enumerate() {
            vm.frame(|| {
                let name = personal.map(&string).transpose()?.unwrap_or(null_mut());
                let args = [jvalue { l: string(mailbox)? }, jvalue { l: name }, jvalue { z: JNI_FALSE }];
                let item = jni.NewObjectA.unwrap()(env, class, ctor, args.as_ptr());
                vm.check()?;
                if item.is_null() { return Err(()); }
                jni.SetObjectArrayElement.unwrap()(env, array, i as jint, item);
                vm.check()
            })?;
        }
        if let Some(mailbox) = rejected {
            let address = string(mailbox)?;
            jni.SetObjectArrayElement.unwrap()(env, array, n - 1, address);
            vm.check()?;
        }
        Ok(array)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_AddressStorage_pack(
    env: *mut JNIEnv, _: jclass, array: jobjectArray,
) -> jstring {
    let vm = Vm(env);
    let result = (|| unsafe {
        if array.is_null() { return Err(()); }
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"app/smallthings/email/legacy/mail/Address".as_ptr());
        if class.is_null() { return Err(()); }
        let field = |name: &core::ffi::CStr| {
            let id = jni.GetFieldID.unwrap()(env, class, name.as_ptr(), c"Ljava/lang/String;".as_ptr());
            if id.is_null() { Err(()) } else { Ok(id) }
        };
        let address = field(c"address")?;
        let personal = field(c"personal")?;
        let mut output = Vec::new();
        for i in 0..jni.GetArrayLength.unwrap()(env, array) {
            vm.frame(|| {
                let item = jni.GetObjectArrayElement.unwrap()(env, array, i);
                if item.is_null() { return Err(()); }
                let mailbox = jni.GetObjectField.unwrap()(env, item, address);
                if mailbox.is_null() { return Err(()); }
                let name = jni.GetObjectField.unwrap()(env, item, personal);
                vm.check()?;
                with_text(env, mailbox, None, |units| {
                    if name.is_null() { return append(&mut output, i as usize, units, None); }
                    with_text(env, name, None, |label| append(&mut output, i as usize, units, Some(label)))
                }).ok_or(())
            })?;
        }
        let n = jint::try_from(output.len()).map_err(|_| ())?;
        let text = jni.NewString.unwrap()(env, output.as_ptr(), n);
        if text.is_null() { Err(()) } else { Ok(text) }
    })();
    result.unwrap_or_else(|_| {
        unsafe { throw_new(env, c"java/lang/IllegalStateException", c"Cannot write stored addresses"); }
        null_mut()
    })
}
