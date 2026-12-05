//! A shared cell layout keeps the selected folder and menu rows identical.
use super::gtk::Widget;
use std::ffi::{c_char, c_int, CStr};
use std::ptr;

const NAME: c_int = 0;
const ICON: c_int = 1;
const G_TYPE_STRING: usize = 16 << 2; // G_TYPE_MAKE_FUNDAMENTAL(16)

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_list_store_new(columns: c_int, ...) -> Widget;
    fn gtk_list_store_insert_with_values(store: Widget, iter: Widget, position: c_int, ...);
    fn gtk_list_store_clear(store: Widget);
    fn gtk_combo_box_new_with_model(model: Widget) -> Widget;
    fn gtk_combo_box_set_popup_fixed_width(combo: Widget, fixed: c_int);
    fn gtk_combo_box_get_model(combo: Widget) -> Widget;
    fn gtk_cell_renderer_pixbuf_new() -> Widget;
    fn gtk_cell_renderer_text_new() -> Widget;
    fn gtk_cell_layout_pack_start(layout: Widget, renderer: Widget, expand: c_int);
    fn gtk_cell_layout_add_attribute(
        layout: Widget,
        renderer: Widget,
        attribute: *const c_char,
        column: c_int,
    );
}

#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_set(object: Widget, property: *const c_char, ...);
    fn g_object_unref(object: Widget);
}

pub(super) unsafe fn new() -> Widget {
    unsafe {
        let store = gtk_list_store_new(2, G_TYPE_STRING, G_TYPE_STRING);
        let combo = gtk_combo_box_new_with_model(store);
        g_object_unref(store); // The combo retains its own reference.
        let icon = gtk_cell_renderer_pixbuf_new();
        gtk_cell_layout_pack_start(combo, icon, 0);
        gtk_cell_layout_add_attribute(combo, icon, c"icon-name".as_ptr(), ICON);
        let name = gtk_cell_renderer_text_new();
        // The closed chooser may shrink before the action buttons; the popup
        // still measures full names against its own available width.
        g_object_set(name, c"ellipsize".as_ptr(), 3i32, ptr::null::<c_char>());
        gtk_combo_box_set_popup_fixed_width(combo, 0);
        gtk_cell_layout_pack_start(combo, name, 1);
        gtk_cell_layout_add_attribute(combo, name, c"text".as_ptr(), NAME);
        combo
    }
}

pub(super) unsafe fn append(widget: Widget, name: &CStr, icon: &CStr) {
    unsafe {
        gtk_list_store_insert_with_values(
            gtk_combo_box_get_model(widget),
            ptr::null_mut(),
            -1,
            NAME,
            name.as_ptr(),
            ICON,
            icon.as_ptr(),
            -1i32,
        );
    }
}

pub(super) unsafe fn clear(widget: Widget) {
    unsafe { gtk_list_store_clear(gtk_combo_box_get_model(widget)) }
}
