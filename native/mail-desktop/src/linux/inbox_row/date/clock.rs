//! GNOME keeps an explicit clock-format override separately from LC_TIME.
//! Other desktops and absent schemas use the system locale's clock.
use super::{CStr, Widget};
use std::{ffi::c_char, ptr};

unsafe extern "C" {
    fn g_settings_schema_source_get_default() -> Widget;
    fn g_settings_schema_source_lookup(source: Widget, id: *const c_char, recursive: i32) -> Widget;
    fn g_settings_schema_has_key(schema: Widget, key: *const c_char) -> i32;
    fn g_settings_schema_unref(schema: Widget);
    fn g_settings_new_full(schema: Widget, backend: Widget, path: *const c_char) -> Widget;
    fn g_settings_get_user_value(settings: Widget, key: *const c_char) -> Widget;
    fn g_variant_get_string(value: Widget, len: *mut usize) -> *const c_char;
    fn g_variant_is_of_type(value: Widget, ty: *const c_char) -> i32;
    fn g_variant_unref(value: Widget);
    fn g_object_unref(object: Widget);
}

pub(super) fn hour24() -> Option<bool> {
    unsafe {
        let source = g_settings_schema_source_get_default();
        if source.is_null() { return None; }
        let schema = g_settings_schema_source_lookup(source, c"org.gnome.desktop.interface".as_ptr(), 1);
        if schema.is_null() { return None; }
        let key = c"clock-format".as_ptr();
        let mut result = None;
        if g_settings_schema_has_key(schema, key) != 0 {
            let settings = g_settings_new_full(schema, ptr::null_mut(), ptr::null());
            if !settings.is_null() {
                let value = g_settings_get_user_value(settings, key);
                if !value.is_null() {
                    if g_variant_is_of_type(value, c"s".as_ptr()) != 0 {
                        result = match CStr::from_ptr(g_variant_get_string(value, ptr::null_mut())).to_bytes() {
                            b"12h" => Some(false), b"24h" => Some(true), _ => None,
                        };
                    }
                    g_variant_unref(value);
                }
                g_object_unref(settings);
            }
        }
        g_settings_schema_unref(schema);
        result
    }
}
