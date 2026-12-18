use jni_sys::*;
use smallthingz_native_ui::settings_label::stui_mail_settings_label_v1_style;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeSettingsLabel_styleNative(
    env: *mut JNIEnv, _: jclass, role: jint,
) -> jintArray {
    let s = stui_mail_settings_label_v1_style(role);
    crate::arrays::ints(env, &[s.size_sp, s.height_sp, s.weight, s.ink_role, s.preserve_outer_leading])
}
