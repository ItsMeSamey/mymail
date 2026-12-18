use std::ptr::null_mut;
use jni_sys::{jboolean, jbyteArray, jint, jintArray, jlong, jobject, JNIEnv, JNI_ABORT, JNI_TRUE};
use mail_backend::inbox_session::pager::{self, Snapshot};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_motion(
    _: *mut JNIEnv, _: jobject, dx: f32, dy: f32, slop: jint, body: jboolean, single: jboolean, rtl: jboolean, last: jint,
) -> jint {
    pager::gesture::motion(dx, dy, slop, body == JNI_TRUE, single == JNI_TRUE, rtl == JNI_TRUE, last)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_leases(
    _: *mut JNIEnv, _: jobject, closed: jboolean, accepting: jboolean, spare: jboolean, loans: jint,
    prediction: jboolean, finishing: jboolean, destroyed: jboolean, local_units: jint,
) -> jint {
    pager::leases::Pool {
        closed: closed == JNI_TRUE, accepting: accepting == JNI_TRUE, spare: spare == JNI_TRUE, loans,
        prediction: prediction == JNI_TRUE, finishing: finishing == JNI_TRUE, destroyed: destroyed == JNI_TRUE,
    }.permissions(local_units)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_target(
    _: *mut JNIEnv, _: jobject, selected: jint, lower: jint, last: jint,
) -> jint { pager::gesture::target(selected, lower, last) }

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_duration(
    _: *mut JNIEnv, _: jobject, dx: jint, width: jint, velocity: jint, scale: f32,
) -> jint { pager::gesture::duration(dx, width, velocity, scale) }

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_preview(
    _: *mut JNIEnv, _: jobject, left: jint, right: jint, last: jint,
) -> jint { pager::gesture::preview(left, right, last) }

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_idleStep(
    _: *mut JNIEnv, _: jobject, reader: jboolean, owned: jboolean, settled: jboolean, needed: jboolean, drain: jboolean,
) -> jint {
    pager::idle::step(reader == JNI_TRUE, owned == JNI_TRUE, settled == JNI_TRUE, needed == JNI_TRUE,
        drain == JNI_TRUE) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_idlePermits(
    _: *mut JNIEnv, _: jobject, current: jboolean, resumed: jboolean, trimmed: jboolean, touched: jboolean,
    spent: jboolean, gesture: jboolean, capacity: jboolean, provision: jboolean,
) -> jboolean {
    use pager::idle::{Opportunity, Use};
    let window = Opportunity {
        visible_owner: current == JNI_TRUE, resumed: resumed == JNI_TRUE, trimmed: trimmed == JNI_TRUE,
        touched: touched == JNI_TRUE, spent: spent == JNI_TRUE,
    };
    let usage = if provision == JNI_TRUE { Use::Provision { capacity: capacity == JNI_TRUE } }
        else { Use::Preview { gesture: gesture == JNI_TRUE } };
    window.permits(usage) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_step(
    _: *mut JNIEnv, _: jobject, owner: jlong, event: jint, ticket: jlong, ids_current: jboolean,
    requested: jboolean, applied: jboolean, exact: jboolean, fresh: jboolean, present: jboolean,
) -> jlong {
    let view = Snapshot {
        requested: requested == JNI_TRUE, applied: applied == JNI_TRUE, exact: exact == JNI_TRUE,
        fresh: fresh == JNI_TRUE, present: present == JNI_TRUE,
    };
    pager::step(owner as u64, event, ticket as u64, ids_current == JNI_TRUE, view) as jlong
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_prepare(
    _: *mut JNIEnv, _: jobject, owner: jint, event: jint, matched: jint, neighbors: jint, list_owned: jboolean,
) -> jint { pager::preparation::step(owner, event, matched, neighbors, list_owned == JNI_TRUE) }

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_selectedPreparationV1(
    _: *mut JNIEnv, _: jobject, owner: jlong, event: jint, ticket: jlong, fact: jboolean,
) -> jlong {
    pager::selected_preparation::step(owner as u64, event, ticket as u64, fact == JNI_TRUE) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_pages(
    env: *mut JNIEnv, _: jobject, position: jint, previous: jint, standalone: jboolean, collisions: jbyteArray,
) -> jintArray {
    let j = unsafe { &**env };
    let prior = (previous != i32::MIN).then_some(previous);
    let plan = |rows| pager::pages(position, prior, standalone == JNI_TRUE, rows);
    let result = if collisions.is_null() {
        plan(None)
    } else {
        let n = unsafe { j.GetArrayLength.unwrap()(env, collisions) };
        if n == 0 {
            plan(Some(&[]))
        } else {
            let bytes = unsafe { j.GetByteArrayElements.unwrap()(env, collisions, null_mut()) };
            if bytes.is_null() {
                unsafe { crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot read page identities") };
                return null_mut();
            }
            let order = plan(Some(unsafe { std::slice::from_raw_parts(bytes, n as usize) }));
            unsafe { j.ReleaseByteArrayElements.unwrap()(env, collisions, bytes, JNI_ABORT) };
            order
        }
    };
    let length_error = || {
        unsafe { crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot retain reader pages") };
        null_mut()
    };
    let Ok(order) = result else { return length_error() };
    let Some(order) = order else { return null_mut() };
    let Ok(n) = jint::try_from(order.len()) else { return length_error() };
    let out = unsafe { j.NewIntArray.unwrap()(env, n) };
    if !out.is_null() && n != 0 {
        unsafe { j.SetIntArrayRegion.unwrap()(env, out, 0, n, order.as_ptr()) };
    }
    out
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_pane(
    _: *mut JNIEnv, _: jobject, event: jint, scroll: jint, ready: jboolean,
) -> jint {
    pager::navigation::pane(event, scroll, ready == JNI_TRUE)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_adjacent(
    _: *mut JNIEnv, _: jobject, selected: jint, count: jint, direction: jint,
) -> jint {
    pager::navigation::adjacent(selected, count, direction)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_direction(
    _: *mut JNIEnv, _: jobject, previous: jint, selected: jint, last: jint,
) -> jint {
    pager::navigation::direction(previous, selected, last)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_renewal(
    _: *mut JNIEnv, _: jobject, index: jint, offset: jint, selected: jint, neighbor: jint,
) -> jint {
    pager::navigation::renewal(index, offset, selected, neighbor)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_projection(
    _: *mut JNIEnv, _: jobject, length: jint, retained: jint, replacing: jboolean,
) -> jint {
    pager::navigation::projection(length, retained, replacing == JNI_TRUE)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messageview_ReaderPagerWire_reuse(
    _: *mut JNIEnv, _: jobject, expected: jlong, actual: jlong, incomplete: jboolean, annotated: jboolean,
) -> jboolean {
    pager::navigation::reuse(expected, actual, incomplete == JNI_TRUE, annotated == JNI_TRUE) as jboolean
}
