use crate::arrays::{sized, Ints};
use jni_sys::*;
use smallthingz_native_ui::choice_window::*;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeChoiceWindow_orderNative(
    env: *mut JNIEnv, _: jclass, count: jint, selected: jint, footer: jboolean, current_first: jboolean,
) -> jintArray {
    if u16::try_from(count).is_err() { return null_mut(); }
    let array = (**env).NewIntArray.unwrap()(env, count + 2);
    if array.is_null() { return null_mut(); }
    let Some(mut output) = Ints::borrow(env, array) else { return null_mut() };
    if !stui_choice_window_v1_order(count, selected, footer != 0, current_first != 0, output.ptr, output.len as usize) {
        return null_mut();
    }
    output.commit();
    array
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeChoiceWindow_layoutNative(
    env: *mut JNIEnv, _: jclass, facts: jintArray, output: jintArray, measure_width: jboolean,
) -> jboolean {
    if !sized(env, facts, 22) || !sized(env, output, 20) { return JNI_FALSE; }
    let j = &**env;
    let mut input = [0; 22];
    let mut result = [0; 20];
    j.GetIntArrayRegion.unwrap()(env, facts, 0, 22, input.as_mut_ptr());
    if j.ExceptionCheck.unwrap()(env) != 0 || !stui_choice_window_v1_layout(&input, &mut result, measure_width != 0) {
        return JNI_FALSE;
    }
    j.SetIntArrayRegion.unwrap()(env, output, 0, 20, result.as_ptr());
    (j.ExceptionCheck.unwrap()(env) == 0) as jboolean
}
