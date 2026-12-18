use jni_sys::*;
use smallthingz_native_ui::mail::storage_category::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeStorageCategory_usageNative(
    _: *mut JNIEnv, _: jobject, group: jboolean, reading: jboolean, measuring: jboolean, failed: jboolean,
    bytes: jlong, eligible: jboolean, warning: jboolean, target: jboolean, limit_mib: jlong,
) -> jint {
    stui_mail_storage_detail_v1_usage(group != 0, reading != 0, measuring != 0, failed != 0, bytes,
        eligible != 0, warning != 0, target != 0, limit_mib) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeStorageCategory_listNative(
    _: *mut JNIEnv, _: jobject, group: jboolean, warning: jboolean, items: jboolean, removable: jboolean,
    selecting: jboolean, selection: jboolean, removing: jboolean, loading: jboolean, list_failed: jboolean,
    failed_more: jboolean, next: jboolean, usage_failed: jboolean,
) -> jint {
    stui_mail_storage_detail_v1_list(group != 0, warning != 0, items != 0, removable != 0,
        selecting != 0, selection != 0, removing != 0, loading != 0, list_failed != 0,
        failed_more != 0, next != 0, usage_failed != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeStorageCategory_itemNative(
    _: *mut JNIEnv, _: jobject, group: jboolean, selecting: jboolean, removing: jboolean,
    removable: jboolean, browsable: jboolean,
) -> jint {
    stui_mail_storage_detail_v1_item(group != 0, selecting != 0, removing != 0, removable != 0, browsable != 0) as jint
}
