//! Native GtkPaned exposes one position property to both AtkValue and layout.
use super::{gtk::*, Window};
use std::{ffi::c_char, ptr};

unsafe extern "C" {
    fn gtk_widget_get_allocated_width(w: Widget) -> i32;
    fn gtk_window_is_active(root: Widget) -> i32;
    fn gtk_paned_get_child1(pane: Widget) -> Widget;
    fn gtk_paned_get_child2(pane: Widget) -> Widget;
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) struct Bounds { width: i32, min: i32, max: i32 }

impl Bounds {
    unsafe fn read(pane: Widget) -> Self {
        let (mut min, mut max) = (0, 0);
        g_object_get(pane, c"min-position".as_ptr(), ptr::from_mut(&mut min),
            c"max-position".as_ptr(), ptr::from_mut(&mut max), ptr::null::<c_char>());
        Self { width: gtk_widget_get_allocated_width(pane), min, max }
    }
}

// GtkWidget emits this after its size-allocate class handler: positions
// imposed while allocating the two children precede this settled snapshot.
unsafe extern "C" fn allocated(pane: Widget, _: *const Allocation, data: Widget) {
    let s = &*data.cast::<Window>();
    if let Some(i) = s.shell.dividers().iter().position(|&p| p == pane) {
        s.divider_bounds[i].set(Some(Bounds::read(pane)));
    }
}

pub(super) unsafe fn connect(pane: Widget, data: Widget) {
    super::gtk::connect(pane, c"size-allocate", allocated as *const (), data);
    super::gtk::connect(pane, c"notify::position", super::position_changed as *const (), data);
}

pub(super) unsafe fn admits_value(s: &Window, pane: Widget, index: usize) -> bool {
    if s.pending_layout.get() != 0 || s.publishing.get() || gtk_widget_get_mapped(pane) == 0
        || gtk_widget_is_sensitive(pane) == 0 || gtk_window_is_active(gtk_widget_get_toplevel(pane)) == 0
        || [gtk_paned_get_child1(pane), gtk_paned_get_child2(pane)].into_iter()
            .any(|child| child.is_null() || gtk_widget_get_mapped(child) == 0) { return false; }

    // The retained SplitPanes packs fixed first / expanding second children.
    // A native allocation can clamp an explicit position when bounds change,
    // even on a focused handle with no input event. Never save that clamp or
    // GTK's automatic (position-set=false) sizing. App layout is separately
    // guarded by Window::arranging. AT does not need to move keyboard focus.
    let bounds = Bounds::read(pane);
    if s.divider_bounds[index].get() != Some(bounds) { return false; }
    let mut explicit = 0i32;
    g_object_get(pane, c"position-set".as_ptr(), ptr::from_mut(&mut explicit), ptr::null::<c_char>());
    explicit != 0 && (bounds.min..=bounds.max).contains(&gtk_paned_get_position(pane))
}

#[cfg(test)]
mod tests;
