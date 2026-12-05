//! Reader popovers have horizontal scrolling disabled. On GTK 3 this means a
//! GtkScrolledWindow's min-content-width does not set its requisition.
use super::gtk::{Allocation, Widget};
use std::ffi::{c_char, c_int, c_ulong};
use std::ptr;

unsafe extern "C" {
    fn gtk_widget_get_toplevel(widget: Widget) -> Widget;
    fn gtk_widget_is_toplevel(widget: Widget) -> c_int;
    fn gtk_widget_get_allocated_width(widget: Widget) -> c_int;
    fn gtk_widget_get_size_request(widget: Widget, width: *mut c_int, height: *mut c_int);
    fn gtk_widget_set_size_request(widget: Widget, width: c_int, height: c_int);
    fn g_object_get_data(obj: Widget, key: *const c_char) -> Widget;
    fn g_object_set_data(obj: Widget, key: *const c_char, data: Widget);
    fn g_signal_connect_object(
        object: Widget, signal: *const c_char, callback: unsafe extern "C" fn(Widget, Widget),
        target: Widget, flags: u32,
    ) -> c_ulong;
}

const ROOT: *const c_char = c"mail-reader-popover-root".as_ptr();

fn width_for(viewport: c_int) -> Option<c_int> {
    // Leave space for popover chrome and both screen edges, even on compact windows.
    (viewport > 1).then(|| (viewport - 40).clamp(1, 420))
}

unsafe fn resize(scroll: Widget, viewport: c_int) {
    let Some(width) = width_for(viewport) else { return };
    let (mut old, mut height) = (-1, -1);
    gtk_widget_get_size_request(scroll, &mut old, &mut height);
    if old != width {
        gtk_widget_set_size_request(scroll, width, height);
    }
}

unsafe extern "C" fn allocated(root: Widget, rect: *const Allocation, scroll: Widget) {
    if g_object_get_data(scroll, ROOT) == root {
        resize(scroll, (*rect).width);
    }
}

/// Call after the anchor is attached to its window. Reopening a popover does
/// not add another listener. GTK disconnects the listener when either widget dies.
pub(super) unsafe fn fit(scroll: Widget, anchor: Widget) {
    let root = gtk_widget_get_toplevel(anchor);
    if root.is_null() || gtk_widget_is_toplevel(root) == 0 { return; }
    if !ptr::eq(g_object_get_data(scroll, ROOT), root) {
        g_object_set_data(scroll, ROOT, root); // identity only; never dereferenced
        g_signal_connect_object(root, c"size-allocate".as_ptr(),
            std::mem::transmute::<unsafe extern "C" fn(Widget, *const Allocation, Widget),
                                 unsafe extern "C" fn(Widget, Widget)>(allocated),
            scroll, 0);
    }
    resize(scroll, gtk_widget_get_allocated_width(root));
}

#[cfg(test)]
mod tests {
    use super::width_for;
    #[test]
    fn uses_window_not_icon_and_stays_within_compact_viewport() {
        assert_eq!(width_for(1100), Some(420));
        assert_eq!(width_for(420), Some(380));
        assert_eq!(width_for(280), Some(240));
        assert_eq!(width_for(22), Some(1));
        assert_eq!(width_for(1), None); // GTK pre-allocation sentinel
    }
}
