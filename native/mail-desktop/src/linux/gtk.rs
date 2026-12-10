//! GTK 3 bindings used by the desktop window, callable on GTK's main thread.
use std::ffi::{c_char, c_float, c_int, c_uint, c_ulong, c_void, CStr, CString};

pub(super) type Widget = *mut c_void;
#[repr(C)]
pub(super) struct ListNode {
    pub data: Widget,
    pub next: *mut ListNode,
    prev: *mut ListNode,
}
unsafe extern "C" {
    pub fn g_list_free(list: *mut ListNode);
}

#[repr(C)]
pub(super) struct Allocation {
    pub x: c_int,
    pub y: c_int,
    pub width: c_int,
    pub height: c_int,
}

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    pub fn gtk_init_check(argc: *mut c_int, argv: *mut *mut *mut c_char) -> c_int;
    pub fn gtk_main();
    pub fn gtk_main_quit();
    pub fn gtk_window_new(kind: c_int) -> Widget;
    pub fn gtk_window_set_icon_name(window: Widget, name: *const c_char);
    pub fn gtk_window_set_title(window: Widget, title: *const c_char);
    pub fn gtk_window_set_default_size(window: Widget, width: c_int, height: c_int);
    pub fn gtk_box_set_spacing(container: Widget, spacing: c_int);
    pub fn gtk_box_new(orientation: c_int, spacing: c_int) -> Widget;
    pub fn gtk_box_pack_start(
        container: Widget,
        child: Widget,
        expand: c_int,
        fill: c_int,
        padding: c_uint,
    );
    pub fn gtk_box_pack_end(
        container: Widget,
        child: Widget,
        expand: c_int,
        fill: c_int,
        padding: c_uint,
    );
    pub fn gtk_combo_box_text_new() -> Widget;
    pub fn gtk_combo_box_text_append_text(combo: Widget, text: *const c_char);
    pub fn gtk_label_new_with_mnemonic(text: *const c_char) -> Widget;
    pub fn gtk_label_set_mnemonic_widget(label: Widget, target: Widget);
    pub fn gtk_combo_box_popdown(widget: Widget);
    pub fn gtk_combo_box_get_active(widget: Widget) -> c_int;
    pub fn gtk_combo_box_set_active(widget: Widget, index: c_int);
    pub fn gtk_bin_get_child(bin: Widget) -> Widget;
    pub fn gtk_check_button_new_with_label(text: *const c_char) -> Widget;
    pub fn gtk_toggle_button_set_active(button: Widget, active: c_int);
    pub fn gtk_toggle_button_get_active(button: Widget) -> c_int;
    pub fn gtk_button_new_from_icon_name(name: *const c_char, size: c_int) -> Widget;
    pub fn gtk_paned_get_position(paned: Widget) -> c_int;
    pub fn gtk_paned_set_position(paned: Widget, position: c_int);
    pub fn gtk_paned_get_handle_window(paned: Widget) -> Widget;
    pub fn gtk_scrolled_window_new(horizontal: Widget, vertical: Widget) -> Widget;
    pub fn gtk_scrolled_window_set_policy(widget: Widget, horizontal: c_int, vertical: c_int);
    pub fn gtk_list_box_new() -> Widget;
    pub fn gtk_list_box_set_selection_mode(list: Widget, mode: c_int);
    pub fn gtk_list_box_set_activate_on_single_click(list: Widget, single: c_int);
    pub fn gtk_list_box_insert(list: Widget, child: Widget, position: c_int);
    pub fn gtk_list_box_row_new() -> Widget;
    pub fn gtk_list_box_get_row_at_index(list: Widget, index: c_int) -> Widget;
    pub fn gtk_list_box_row_get_index(row: Widget) -> c_int;
    pub fn gtk_list_box_select_row(list: Widget, row: Widget);
    pub fn gtk_image_new_from_icon_name(name: *const c_char, size: c_int) -> Widget;
    pub fn gtk_label_new(text: *const c_char) -> Widget;
    pub fn gtk_label_get_selection_bounds(label: Widget, start: *mut i32, end: *mut i32) -> i32;
    fn gtk_widget_get_clipboard(widget: Widget, selection: Widget) -> Widget;
    fn gtk_clipboard_set_text(clipboard: Widget, text: *const c_char, len: i32);
    pub fn gtk_label_get_text(label: Widget) -> *const c_char;
    pub fn gtk_label_select_region(label: Widget, start: c_int, end: c_int);
    pub fn gtk_label_set_text(label: Widget, text: *const c_char);
    pub fn gtk_label_set_xalign(label: Widget, alignment: c_float);
    pub fn gtk_label_set_line_wrap(label: Widget, wrap: c_int);
    pub fn gtk_label_set_line_wrap_mode(label: Widget, mode: c_int);
    pub fn gtk_label_set_selectable(label: Widget, selectable: c_int);
    pub fn gtk_label_set_ellipsize(label: Widget, mode: c_int);
    pub fn gtk_label_set_max_width_chars(label: Widget, count: c_int);
    pub fn gtk_container_get_focus_child(container: Widget) -> Widget;
    pub fn gtk_container_add(container: Widget, child: Widget);
    pub fn gtk_widget_destroy(widget: Widget);
    pub fn gtk_widget_show_all(widget: Widget);
    pub fn gtk_widget_set_visible(widget: Widget, visible: c_int);
    pub fn gtk_widget_set_no_show_all(widget: Widget, no_show_all: c_int);
    pub fn gtk_widget_set_sensitive(widget: Widget, sensitive: c_int);
    pub fn gtk_list_box_get_selected_row(list: Widget) -> Widget;
    pub fn gtk_widget_grab_focus(widget: Widget);
    pub fn gtk_widget_get_toplevel(widget: Widget) -> Widget;
    pub fn gtk_widget_is_sensitive(widget: Widget) -> c_int;
    fn gtk_window_list_toplevels() -> *mut ListNode;
    fn gtk_window_get_group(window: Widget) -> Widget;
    fn gtk_window_group_get_current_grab(group: Widget) -> Widget;
    fn gtk_window_get_modal(window: Widget) -> i32;
    fn gtk_window_get_transient_for(window: Widget) -> Widget;
    pub fn gtk_window_get_focus(window: Widget) -> Widget;
    pub fn gtk_widget_is_ancestor(widget: Widget, ancestor: Widget) -> c_int;
    pub fn gtk_widget_get_mapped(widget: Widget) -> c_int;
    pub fn gtk_widget_has_focus(widget: Widget) -> c_int;
    pub fn gtk_widget_get_direction(widget: Widget) -> c_int;
    pub fn gtk_widget_set_tooltip_text(widget: Widget, text: *const c_char);
    pub fn gtk_widget_set_margin_start(widget: Widget, size: c_int);
    pub fn gtk_widget_set_margin_end(widget: Widget, size: c_int);
    pub fn gtk_widget_set_margin_top(widget: Widget, size: c_int);
    pub fn gtk_widget_set_margin_bottom(widget: Widget, size: c_int);
    pub fn gtk_widget_get_accessible(widget: Widget) -> Widget;
    pub fn gtk_widget_set_name(widget: Widget, name: *const c_char);
    pub fn gtk_get_current_event() -> Widget;
    pub fn gtk_widget_get_style_context(widget: Widget) -> Widget;
    fn gtk_widget_get_pango_context(widget: Widget) -> Widget;
    pub fn gtk_label_set_attributes(label: Widget, attrs: *mut PangoAttrList);
    pub fn gtk_style_context_remove_class(style: Widget, class: *const c_char);
    pub fn gtk_style_context_add_class(style: Widget, class: *const c_char);
    pub(super) fn gtk_container_foreach(
        container: Widget,
        callback: unsafe extern "C" fn(Widget, *mut c_void),
        data: *mut c_void,
    );
}

#[link(name = "libgdk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gdk_atom_intern_static_string(name: *const c_char) -> Widget;
    pub fn gdk_set_program_class(class: *const c_char);
    pub fn gdk_event_get_event_type(event: Widget) -> c_int;
    pub fn gdk_event_get_window(event: Widget) -> Widget;
    pub fn gdk_event_free(event: Widget);
}

#[repr(C)]
pub(super) struct PangoAttrList {
    _opaque: [u8; 0],
}

#[repr(C)]
pub(super) struct PangoAttribute {
    class: *const c_void,
    start_index: c_uint,
    pub(super) end_index: c_uint,
}

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    pub fn g_unix_fd_add_full(
        priority: c_int,
        fd: c_int,
        condition: c_uint,
        callback: unsafe extern "C" fn(c_int, c_uint, Widget) -> c_int,
        data: Widget,
        destroy: Option<unsafe extern "C" fn(Widget)>,
    ) -> c_uint;
}

#[link(name = "libpango-1.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    pub fn pango_attr_list_new() -> *mut PangoAttrList;
    pub fn pango_attr_weight_new(weight: c_int) -> *mut PangoAttribute;
    pub fn pango_attr_list_insert(list: *mut PangoAttrList, attr: *mut PangoAttribute);
    pub fn pango_attr_list_unref(list: *mut PangoAttrList);
    fn pango_context_get_font_description(context: Widget) -> Widget;
    fn pango_font_description_get_size(description: Widget) -> c_int;
    fn pango_font_description_get_size_is_absolute(description: Widget) -> c_int;
}

#[link(
    name = "libpangocairo-1.0.so.0",
    kind = "dylib",
    modifiers = "+verbatim"
)]
unsafe extern "C" {
    fn pango_cairo_context_get_resolution(context: Widget) -> f64;
}

// GTK's default 10pt UI font at 96dpi, in widget-space pixels. Pango
// absolute sizes already include text scaling and must not be scaled again.
fn effective_font_scale(size: c_int, absolute: bool, dpi: f64) -> f32 {
    if size <= 0 {
        return 1.;
    }
    let units = f64::from(size) / 1024.;
    if absolute {
        (units * 72. / (10. * 96.)) as f32
    } else {
        let dpi = if dpi.is_finite() && dpi > 0. {
            dpi
        } else {
            96.
        };
        (units * dpi / (10. * 96.)) as f32
    }
}

/// Borrow GTK's cached context and description rather than measuring text
/// or rebuilding a font description during each window allocation.
pub(super) unsafe fn font_scale(widget: Widget) -> f32 {
    unsafe {
        let ctx = gtk_widget_get_pango_context(widget);
        if ctx.is_null() {
            return 1.;
        }
        let desc = pango_context_get_font_description(ctx);
        if desc.is_null() {
            return 1.;
        }
        let size = pango_font_description_get_size(desc);
        let absolute = pango_font_description_get_size_is_absolute(desc) != 0;
        effective_font_scale(
            size,
            absolute,
            if absolute {
                0.
            } else {
                pango_cairo_context_get_resolution(ctx)
            },
        )
    }
}

#[cfg(test)]
mod tests {
    use super::effective_font_scale as scale;

    #[test]
    fn window_uses_effective_text_size_not_monitor_scale() {
        assert_eq!(scale(10 * 1024, false, 96.), 1.);
        assert_eq!(scale(10 * 1024, false, -1.), 1.);
        assert_eq!(scale(20 * 1024, false, 96.), 2.);
        assert_eq!(scale(10 * 1024, false, 192.), 2.);
        // Absolute sizes are logical pixels; do not apply the DPI twice.
        assert_eq!(scale(20 * 1024, true, 192.), 1.5);
        assert_eq!(scale(0, false, 150.), 1.);
    }
}

#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_signal_lookup(name: *const c_char, ty: usize) -> c_uint;
    pub(super) fn g_signal_emit_by_name(instance: Widget, name: *const c_char, ...);
    pub fn g_object_get(object: Widget, property: *const c_char, ...);
    pub fn g_signal_connect_data(
        instance: Widget,
        signal: *const c_char,
        callback: unsafe extern "C" fn(),
        data: *mut c_void,
        free: Option<unsafe extern "C" fn(*mut c_void, Widget)>,
        flags: c_uint,
    ) -> c_ulong;
}

#[link(name = "libatk-1.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn atk_object_get_type() -> usize;
    fn atk_role_for_name(name: *const c_char) -> c_int;
    fn atk_object_set_role(object: Widget, role: c_int);
    fn atk_object_set_description(object: Widget, description: *const c_char);
    pub fn atk_relation_type_for_name(name: *const c_char) -> c_int;
    pub fn atk_object_add_relationship(object: Widget, relation: c_int, target: Widget) -> c_int;
    pub fn atk_object_remove_relationship(object: Widget, relation: c_int, target: Widget) -> c_int;
    fn atk_object_set_name(object: Widget, name: *const c_char);
}

pub(super) unsafe fn has_announcement() -> bool {
    g_signal_lookup(c"announcement".as_ptr(), atk_object_get_type()) != 0
}

/// Older GTK3/ATK installations still expose the visible label's text and name.
pub(super) unsafe fn announce(widget: Widget, text: &CStr) {
    let ax = gtk_widget_get_accessible(widget);
    if !ax.is_null() && has_announcement() {
        g_signal_emit_by_name(ax, c"announcement".as_ptr(), text.as_ptr());
    }
}

// Application copy actions target this display's CLIPBOARD, never PRIMARY.
pub(super) unsafe fn copy_text(widget: Widget, text: &str) -> bool {
    if text.is_empty() || text.contains('\0') { return false; }
    let Ok(len) = i32::try_from(text.len()) else { return false; };
    let clipboard = gtk_widget_get_clipboard(widget, gdk_atom_intern_static_string(c"CLIPBOARD".as_ptr()));
    if clipboard.is_null() { return false; }
    gtk_clipboard_set_text(clipboard, text.as_ptr().cast(), len);
    true
}

pub(super) fn cstring(text: &str) -> CString {
    CString::new(text)
        .unwrap_or_else(|_| CString::new(text.replace('\0', "�")).expect("NUL bytes replaced"))
}

/// The function pointer must match the named signal, and data must outlive the connection.
pub(super) unsafe fn connect(
    widget: Widget,
    signal: &CStr,
    callback: *const (),
    data: *mut c_void,
) {
    unsafe {
        g_signal_connect_data(
            widget,
            signal.as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(callback),
            data,
            None,
            0,
        );
    }
}

pub(super) unsafe fn accessible_name(widget: Widget, name: &CStr) {
    let object = unsafe { gtk_widget_get_accessible(widget) };
    if !object.is_null() {
        unsafe { atk_object_set_name(object, name.as_ptr()) };
    }
}

pub(super) unsafe fn accessible_description(widget: Widget, description: &CStr) {
    let object = unsafe { gtk_widget_get_accessible(widget) };
    if !object.is_null() {
        unsafe { atk_object_set_description(object, description.as_ptr()) };
    }
}

pub(super) unsafe fn clear(container: Widget) {
    unsafe extern "C" fn remove(child: Widget, _: *mut c_void) {
        unsafe { gtk_widget_destroy(child) };
    }
    unsafe { gtk_container_foreach(container, remove, std::ptr::null_mut()) };
}

pub(super) unsafe fn accessible_role(widget: Widget, name: &CStr) {
    unsafe {
        let object = gtk_widget_get_accessible(widget);
        if !object.is_null() {
            atk_object_set_role(object, atk_role_for_name(name.as_ptr()));
        }
    }
}

pub(super) unsafe fn heading(widget: Widget) {
    unsafe { accessible_role(widget, c"heading") };
}

#[derive(Clone, Copy, Default)]
pub(super) enum KeyLatch {
    #[default]
    Ready,
    Held,
    Released(u32),
}
impl KeyLatch {
    pub(super) fn press(self, time: u32) -> (Self, bool) {
        // X11 may report key repeat as release+press with the same server time.
        let fresh = match self {
            Self::Held => false,
            Self::Released(t) => t != time,
            Self::Ready => true,
        };
        (Self::Held, fresh)
    }
}

// A transient dialog and a popover both own input, but only the former
// appears in the window list. GTK's unqualified grab API uses the default
// group even when the command came from another window group.
pub(super) unsafe fn window_grab(root: Widget) -> Widget {
    gtk_window_group_get_current_grab(gtk_window_get_group(root))
}

pub(super) unsafe fn window_accepts_input(root: Widget, target: Option<Widget>) -> bool {
    window_accepts_any_input(root, target.as_slice())
}

pub(super) unsafe fn window_accepts_any_input(root: Widget, targets: &[Widget]) -> bool {
    let grab = window_grab(root);
    (grab.is_null() || targets.iter().any(|&w| w == grab || gtk_widget_is_ancestor(w, grab) != 0))
        && mapped_modal(root).is_null()
}

pub(super) unsafe fn mapped_modal(root: Widget) -> Widget {
    let head = gtk_window_list_toplevels();
    let mut current = head;
    let mut found = std::ptr::null_mut();
    while !current.is_null() {
        let window = (*current).data;
        if window != root && gtk_window_get_modal(window) != 0 && gtk_widget_get_mapped(window) != 0 {
            let mut parent = gtk_window_get_transient_for(window);
            if parent == root { found = window; break; }
            // A nested chooser can belong to another grab group. Follow only
            // its transient owners, bounded by the snapshot of live windows.
            let mut remaining = head;
            while found.is_null() && !parent.is_null() && !remaining.is_null() {
                parent = gtk_window_get_transient_for(parent);
                if parent == root { found = window; break; }
                remaining = (*remaining).next;
            }
        }
        current = (*current).next;
    }
    g_list_free(head);
    found
}
