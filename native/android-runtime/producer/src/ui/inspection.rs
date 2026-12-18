//! Android owns text, theme and real child measurement. The shared Rust
//! component owns dialog revisions, leased frames, input and footer geometry.
use crate::arrays::{raise, sized, Bytes, Callback, Longs};
use jni_sys::*;
use smallthingz_native_ui::{abi::*, footer::Size, inspection_surface::*};
use std::ptr::{null, null_mut};

struct Strings {
    env: *mut JNIEnv,
    held: [(jstring, *const jchar); 4],
}

impl Drop for Strings {
    fn drop(&mut self) {
        unsafe {
            let j = &**self.env;
            for (s, units) in self.held {
                if !units.is_null() { j.ReleaseStringChars.unwrap()(self.env, s, units); }
                if !s.is_null() { j.DeleteLocalRef.unwrap()(self.env, s); }
            }
        }
    }
}

unsafe fn labels<T>(env: *mut JNIEnv, input: jobjectArray, bind: impl FnOnce(Labels) -> T) -> Option<T> {
    if !sized(env, input, 4) { return None; }
    let j = &**env;
    let mut strings = Strings { env, held: [(null_mut(), null()); 4] };
    let mut lengths = [0; 4];
    for (i, (s, units)) in strings.held.iter_mut().enumerate() {
        *s = j.GetObjectArrayElement.unwrap()(env, input, i as jsize);
        if s.is_null() || j.ExceptionCheck.unwrap()(env) != 0 { return None; }
        lengths[i] = j.GetStringLength.unwrap()(env, *s) as usize;
        *units = j.GetStringChars.unwrap()(env, *s, null_mut());
        if units.is_null() { return None; }
    }
    let spans = std::array::from_fn(|i| TextSpan { data: strings.held[i].1, len: lengths[i] });
    Some(bind(Labels { spans }))
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_openNative(
    env: *mut JNIEnv, _: jclass, revision: jlong, selectable: jboolean, input: jobjectArray,
) -> jlong {
    labels(env, input, |text| stui_v1_open(1, revision as u64, u32::from(selectable == JNI_TRUE), text).id as jlong)
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_bindNative(
    env: *mut JNIEnv, _: jclass, scene: jlong, previous: jlong, revision: jlong, selectable: jboolean, input: jobjectArray,
) -> jint {
    labels(env, input, |text| stui_v1_bind(scene as u64, previous as u64, revision as u64,
        u32::from(selectable == JNI_TRUE), text)).unwrap_or(INVALID) as jint
}

unsafe fn publish(out: &mut Longs, state: Snapshot, effect: u32) {
    let words = [state.revision as jlong, state.transition as jlong, state.phase.into(), state.pressed.into(),
        state.selectable.into(), state.progress.to_bits().into(), effect.into()];
    std::ptr::copy_nonoverlapping(words.as_ptr(), out.ptr, 7);
    out.commit();
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_eventNative(
    env: *mut JNIEnv, _: jclass, scene: jlong, revision: jlong, token: jlong, kind: jint,
    target: jint, source: jint, progress: jfloat, output: jlongArray,
) -> jint {
    if output.is_null() || (**env).GetArrayLength.unwrap()(env, output) < 7 { return SHORT_BUFFER as jint; }
    let Some(mut out) = Longs::borrow(env, output) else { return CAPACITY as jint };
    let result = stui_v1_event(scene as u64, Event {
        revision: revision as u64, transition: token as u64, kind: kind as u32,
        target: target as u32, source: source as u32, progress,
    });
    if result.status == OK { publish(&mut out, result.state, result.effect); }
    result.status as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_frameNative(
    env: *mut JNIEnv, _: jclass, scene: jlong, output: jlongArray,
) -> jlong {
    if output.is_null() || (**env).GetArrayLength.unwrap()(env, output) < 7 { return 0; }
    let Some(mut out) = Longs::borrow(env, output) else { return 0 };
    let frame = stui_v1_frame(scene as u64);
    publish(&mut out, frame.state, frame.status);
    frame.lease as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_textNative(
    env: *mut JNIEnv, _: jclass, scene: jlong, lease: jlong, label: jint,
) -> jstring {
    let j = &**env;
    let get = |ptr, n| stui_v1_text(scene as u64, lease as u64, label as u32, ptr, n);
    let length = get(null_mut(), 0);
    if length.status == OK && length.needed == 0 { return j.NewStringUTF.unwrap()(env, c"".as_ptr()); }
    let error = c"java/lang/IllegalStateException";
    if length.status != SHORT_BUFFER || length.needed > jsize::MAX as usize {
        raise(env, error, c"Invalid inspection text lease");
        return null_mut();
    }
    let mut units = Vec::<u16>::new();
    if units.try_reserve_exact(length.needed).is_err() {
        raise(env, error, c"Unable to allocate inspection text");
        return null_mut();
    }
    let result = get(units.as_mut_ptr(), length.needed);
    if result.status != OK || result.needed > length.needed {
        raise(env, error, c"Expired inspection text lease");
        return null_mut();
    }
    j.NewString.unwrap()(env, units.as_ptr(), result.needed as jsize)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeInspection_releaseNative(
    _: *mut JNIEnv, _: jclass, scene: jlong, lease: jlong,
) -> jint {
    stui_v1_release(scene as u64, lease as u64) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeInspection_selectCatalogNative(
    env: *mut JNIEnv, _: jclass, scene: jlong, revision: jlong, catalog: jbyteArray,
) -> jint {
    if catalog.is_null() { return INVALID as jint; }
    let Some(bytes) = Bytes::borrow(env, catalog) else { return CAPACITY as jint };
    if bytes.len == 0 { return NO_MATCH as jint; }
    stui_v1_select_catalog(scene as u64, revision as u64, bytes.ptr.cast(), bytes.len as usize) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeInspection_closeNative(
    _: *mut JNIEnv, _: jclass, scene: jlong,
) -> jint {
    stui_v1_close(scene as u64) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeInspection_validateNative(
    _: *mut JNIEnv, _: jclass, scene: jlong, lease: jlong,
) -> jint {
    stui_v1_validate_frame(scene as u64, lease as u64) as jint
}

extern "C" fn measure(context: u64, index: u32, exact: u32, width: u32) -> Measured {
    let host = unsafe { &*(context as usize as *const Callback) };
    match unsafe { host.measure(index as i32, exact as i32, width as i32) } {
        Some(dims) => Measured { size: Size { width: (dims >> 32) as u32, height: dims as u32 }, status: OK, reserved: 0 },
        None => Measured { status: INVALID, ..Default::default() },
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_InspectionFooterGeometry_nativeLayout(
    env: *mut JNIEnv, footer: jobject, width: jint, height: jint, bounded: jboolean, rtl: jboolean,
    count: jint, min0: jint, min1: jint, density: jfloat, output: jintArray,
) -> jint {
    if width < 0 || height < 0 || min0 < 0 || min1 < 0 || output.is_null() { return INVALID as jint; }
    let j = &**env;
    let n = j.GetArrayLength.unwrap()(env, output);
    if n < 11 { return INVALID as jint; }
    let Some(mut host) = Callback::lookup(env, footer, c"measureAction", c"(III)J") else { return INVALID as jint };
    let input = FooterInput {
        width: width as u32, height: height as u32, height_bounded: u32::from(bounded == JNI_TRUE),
        rtl: u32::from(rtl == JNI_TRUE), count: count as u32, minimums: [min0 as u32, min1 as u32], density,
    };
    let result = stui_v1_inspection_footer(input, host.context() as usize as u64, Some(measure));
    let layout = result.footer;
    if j.ExceptionCheck.unwrap()(env) != 0 || layout.status != OK { return INVALID as jint; }
    let mut values = [0; 15];
    values[..3].copy_from_slice(&[layout.content_height as jint, layout.clearance as jint, layout.stacked as jint]);
    for (slot, r) in values[3..].chunks_exact_mut(4).zip(layout.actions.into_iter().chain([result.divider])) {
        slot.copy_from_slice(&[r.x as jint, r.y as jint, r.width as jint, r.height as jint]);
    }
    j.SetIntArrayRegion.unwrap()(env, output, 0, if n >= 15 { 15 } else { 11 }, values.as_ptr());
    OK as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_core_ui_dialog_InspectionActionSurface_containsNative(
    _: *mut JNIEnv, _: jclass, x: jfloat, y: jfloat, width: jfloat, height: jfloat, radius: jfloat,
) -> jboolean {
    (stui_v1_inspection_contains(x, y, width, height, radius) != 0) as jboolean
}
