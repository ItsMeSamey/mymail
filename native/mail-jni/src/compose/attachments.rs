//! Synchronous value-in/value-out bridge. URIs and LoaderManager stay in Android.
use jni_sys::{jboolean, jclass, jint, jlong, JNIEnv, JNI_TRUE};
use mail_backend::{
    compose_presentation::AttachmentStage,
    composer_attachments::{android_slot_is_restorable, android_slot_step, android_transfer_step, CopyDelivery, CopyPhase},
};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_AttachmentPresenter_transitionV2(
    _: *mut JNIEnv, _: jclass, state: jint, event: jint, value: jint,
    loading: jboolean, failed: jboolean, available: jboolean, incomplete: jboolean,
) -> jint {
    android_transfer_step(state, event, value, loading == JNI_TRUE, failed == JNI_TRUE,
        available == JNI_TRUE, incomplete == JNI_TRUE).unwrap_or(-1)
}

// Enum order is the Android LoadingState wire, not a Rust discriminant cast.
fn stage(value: jint) -> Option<AttachmentStage> {
    use AttachmentStage::*;
    [UriOnly, Metadata, Complete, Cancelled].get(value as usize).copied()
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_AttachmentPresenter_loaderStep(
    _: *mut JNIEnv, _: jclass, offset: jint, first_id: jint,
) -> jlong {
    android_slot_step(offset, (first_id != 0).then_some(first_id))
        .map_or(-1, |(id, next)| (i64::from(next) << 32) | i64::from(id))
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_AttachmentPresenter_loaderRestorable(
    _: *mut JNIEnv, _: jclass, id: jint,
) -> jboolean {
    android_slot_is_restorable(id).into()
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_AttachmentPresenter_loaderRoute(
    _: *mut JNIEnv, _: jclass, value: jint, restoring_inline: jboolean,
) -> jint {
    match stage(value).and_then(CopyPhase::for_stage) {
        Some(CopyPhase::Metadata) if restoring_inline != JNI_TRUE => 1,
        Some(CopyPhase::Content) => 2,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_AttachmentPresenter_loaderResult(
    _: *mut JNIEnv, _: jclass, metadata: jboolean, current: jint, result: jint,
) -> jint {
    let (Some(current), Some(result)) = (stage(current), stage(result)) else { return 0; };
    let phase = if metadata == JNI_TRUE { CopyPhase::Metadata } else { CopyPhase::Content };
    match phase.delivered(current, result) {
        CopyDelivery::Ignore => 0,
        CopyDelivery::Fail => 1,
        CopyDelivery::Accept => 2,
    }
}
