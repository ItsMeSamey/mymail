//! A short sort confirmation on the existing status label, not mailbox state.
use super::gtk::*;
use std::{ffi::{c_char, CStr}, ptr};

const SOURCE: &CStr = c"mail-sort-confirmation-source";
const SHORT_MS: u32 = 2_000;

unsafe extern "C" {
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
    fn g_object_set_data(object: Widget, key: *const c_char, data: Widget);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
    fn g_timeout_add(interval: u32, callback: unsafe extern "C" fn(Widget) -> i32, data: Widget) -> u32;
    fn g_main_current_source() -> Widget;
    fn g_source_get_id(source: Widget) -> u32;
}

pub(super) unsafe fn bind(label: Widget) {
    connect(label, c"destroy", destroyed as *const (), ptr::null_mut());
}
pub(super) unsafe fn source(label: Widget) -> u32 {
    g_object_get_data(label, SOURCE.as_ptr()) as usize as u32
}
pub(super) unsafe fn cancel(label: Widget) {
    let old = source(label);
    if old != 0 {
        g_object_set_data(label, SOURCE.as_ptr(), ptr::null_mut());
        super::g_source_remove(old);
    }
}
unsafe extern "C" fn destroyed(label: Widget, _: Widget) { cancel(label); }

pub(super) unsafe fn show(label: Widget, caption: &CStr) {
    cancel(label);
    g_object_ref(label); // GTK notifications may destroy the window before show returns.
    let id = g_timeout_add(SHORT_MS, expired, label);
    g_object_set_data(label, SOURCE.as_ptr(), id as usize as Widget);
    gtk_label_set_text(label, caption.as_ptr());
    if source(label) == id { gtk_widget_set_visible(label, 1); }
    if source(label) == id { announce(label, caption); }
    g_object_unref(label);
}
unsafe extern "C" fn expired(label: Widget) -> i32 {
    if source(label) == g_source_get_id(g_main_current_source()) {
        g_object_ref(label);
        g_object_set_data(label, SOURCE.as_ptr(), ptr::null_mut());
        gtk_label_set_text(label, c"".as_ptr());
        // Text notification may have published a new sort or a real notice.
        if *gtk_label_get_text(label) == 0 { gtk_widget_set_visible(label, 0); }
        g_object_unref(label);
    }
    0 // G_SOURCE_REMOVE
}
