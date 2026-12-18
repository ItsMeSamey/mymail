use jni_sys::*;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_Utility_subjectRange(
    env: *mut JNIEnv, _: jclass, input: jstring,
) -> jlong {
    if input.is_null() { return -1; }
    let j = &**env;
    let length = j.GetStringLength.unwrap()(env, input) as usize;
    if length == 0 { return 0; }
    if length > isize::MAX as usize / 2 { return -1; }
    let ptr = j.GetStringChars.unwrap()(env, input, null_mut());
    if ptr.is_null() { return -1; }
    let text = std::slice::from_raw_parts(ptr, length);
    // Match the Android runtime's Unicode decimal category without shipping
    // another Unicode database, or looking up a class on the ordinary path.
    let mut method = None;
    let range = mail_backend::inbox_session::subject::caption(text, |ch| {
        let (class, id) = *method.get_or_insert_with(|| {
            let class = j.FindClass.unwrap()(env, c"java/lang/Character".as_ptr());
            if class.is_null() { return (class, null_mut()); }
            let id = j.GetStaticMethodID.unwrap()(env, class, c"isDigit".as_ptr(), c"(I)Z".as_ptr());
            (class, id)
        });
        if id.is_null() || j.ExceptionCheck.unwrap()(env) != 0 { return false; }
        let args = [jvalue { i: ch as jint }];
        j.CallStaticBooleanMethodA.unwrap()(env, class, id, args.as_ptr()) == JNI_TRUE
    });
    j.ReleaseStringChars.unwrap()(env, input, ptr);
    if let Some((class, _)) = method {
        if !class.is_null() { j.DeleteLocalRef.unwrap()(env, class); }
    }
    ((range.start as jlong) << 32) | range.end as jlong
}
