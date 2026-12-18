use crate::arrays::{frame, Longs};
use jni_sys::*;
use smallthingz_native_ui::mail::message_details::*;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailMessageDetails_project(
    env: *mut JNIEnv, _: jclass, groups: jintArray, people: jlongArray, crypto: jint,
    folder: jboolean, pictures: jboolean,
) -> jlongArray {
    let j = &**env;
    if groups.is_null() || people.is_null() || j.GetArrayLength.unwrap()(env, groups) != 6 {
        return null_mut();
    }
    let mut counts = [0; 6];
    j.GetIntArrayRegion.unwrap()(env, groups, 0, 6, counts.as_mut_ptr());
    if j.ExceptionCheck.unwrap()(env) != 0 { return null_mut(); }
    let n = stui_mail_details_words(&counts, crypto, folder != 0);
    if n <= 0 { return null_mut(); }
    let Some(ids) = Longs::borrow(env, people) else { return null_mut() };
    frame(env, n, |out| stui_mail_details_project(
        &counts, ids.ptr, ids.len, crypto, folder != 0, pictures != 0, out, n,
    ))
}
