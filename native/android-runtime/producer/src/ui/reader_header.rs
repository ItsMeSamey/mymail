use jni_sys::*;
use smallthingz_native_ui::reader_header::*;
use std::ffi::c_void;

struct Labels {
    env: *mut JNIEnv,
    labels: jobject,
    measure: jmethodID,
}

// The component calls back synchronously. Android shapes and measures the
// localized label; the component never stores the view or this stack borrow.
extern "C" fn measure(ctx: *mut c_void, additional: bool, count: i32) -> i32 {
    unsafe {
        let h = &*ctx.cast::<Labels>();
        let j = &**h.env;
        if j.ExceptionCheck.unwrap()(h.env) != 0 { return 0; }
        let args = [jvalue { z: additional as jboolean }, jvalue { i: count }];
        j.CallIntMethodA.unwrap()(h.env, h.labels, h.measure, args.as_ptr())
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeReaderHeader_selectRecipients(
    env: *mut JNIEnv, labels: jobject, names: jint, limit: jint, total: jint, width: jint, gap: jint,
) -> jlong {
    let j = &**env;
    let class = j.GetObjectClass.unwrap()(env, labels);
    if class.is_null() { return 0; }
    let method = j.GetMethodID.unwrap()(env, class, c"measureLabel".as_ptr(), c"(ZI)I".as_ptr());
    j.DeleteLocalRef.unwrap()(env, class);
    if method.is_null() { return 0; }
    let mut host = Labels { env, labels, measure: method };
    stui_reader_recipient_selection(names, limit, total, width, gap, (&mut host as *mut Labels).cast(), measure) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeReaderHeader_nameSlot(
    _: *mut JNIEnv, _: jclass, width: jint, count: jint, gap: jint,
) -> jlong {
    stui_reader_recipient_slot(width, count, gap) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeReaderHeader_positions(
    _: *mut JNIEnv, _: jclass, width: jint, name: jint, count: jint, gap: jint, rtl: jboolean,
) -> jlong {
    stui_reader_recipient_positions(width, name, count, gap, rtl != 0) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeReaderHeader_inlineDate(
    _: *mut JNIEnv, _: jclass, width: jint, date: jint, crypto: jint, size: jfloat, density: jfloat,
) -> jboolean {
    stui_reader_inline_date(width, date, crypto, size, density) as jboolean
}
