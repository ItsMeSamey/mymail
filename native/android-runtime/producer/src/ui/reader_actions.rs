use jni_sys::*;
use smallthingz_native_ui::reader_actions::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeReaderActions_bindNative(
    _: *mut JNIEnv, _: jclass, previous: jlong, surface: jint, facts: jint,
) -> jlong {
    stui_reader_bind(previous as u64, surface as u32, facts as u32) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeReaderActions_commandsNative(
    _: *mut JNIEnv, _: jclass, current: jlong, drawn: jlong, group: jint,
) -> jint {
    stui_reader_commands(current as u64, drawn as u64, group as u32) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeReaderActions_arrangeNative(
    env: *mut JNIEnv, _: jclass, width: jint, target: jint, rtl: jboolean, badge: jint, pairs: jintArray,
) -> jint {
    if pairs.is_null() { return -1; }
    let j = &**env;
    let n = j.GetArrayLength.unwrap()(env, pairs);
    let mut cells = [0; 16];
    if n > 16 || n % 2 != 0 { return -1; }
    j.GetIntArrayRegion.unwrap()(env, pairs, 0, n, cells.as_mut_ptr());
    if j.ExceptionCheck.unwrap()(env) != 0 { return -1; }
    let height = stui_reader_arrange(width, target, rtl.into(), badge, cells.as_mut_ptr(), n as usize / 2);
    if height >= 0 { j.SetIntArrayRegion.unwrap()(env, pairs, 0, n, cells.as_ptr()); }
    height
}
