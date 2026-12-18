//! GtkPaned reports positions in whole pixels. When a handle returns to its start,
//! keep the original preference, including its fractional or constrained width.
use super::{gtk::*, Divider, Window};
use crate::pane_drag::DividerDrag;

unsafe extern "C" {
    fn gdk_event_get_button(event: Widget, button: *mut u32) -> i32;
    fn gdk_event_get_device(event: Widget) -> Widget;
    fn gdk_event_get_event_sequence(event: Widget) -> Widget;
}

#[derive(Clone, Copy)]
pub(super) struct Start {
    drag: DividerDrag,
    device: Widget,
    sequence: Widget,
}

pub(super) unsafe fn connect(pane: Widget, data: Widget) {
    super::connect(pane, c"event", begin as *const (), data);
    super::connect(pane, c"event-after", finish as *const (), data);
}

unsafe fn primary(event: Widget) -> bool {
    let mut button = 0;
    gdk_event_get_button(event, &mut button) != 0 && button == 1
}

unsafe extern "C" fn begin(pane: Widget, event: Widget, data: Widget) -> i32 {
    let kind = gdk_event_get_event_type(event);
    if !(kind == 37 || kind == 4 && primary(event)) { return 0; }
    let w = &*data.cast::<Window>();
    w.gesture.set(None);
    let Some(v) = w.viewport.get() else { return 0 };
    if !v.uses_split() || w.in_setup() || gdk_event_get_window(event) != gtk_paned_get_handle_window(pane) { return 0; }
    let divider = if pane == w.shell.root() { Divider::Folders } else { Divider::Feed };
    let position = gtk_paned_get_position(pane);
    if let Some(drag) = DividerDrag::from_native_width(*w.panes.borrow(), v, divider, position) {
        w.gesture.set(Some(Start { drag, device: gdk_event_get_device(event),
            sequence: gdk_event_get_event_sequence(event) }));
    }
    0
}

unsafe extern "C" fn finish(pane: Widget, event: Widget, data: Widget) {
    let kind = gdk_event_get_event_type(event);
    if !(matches!(kind, 39 | 40) || kind == 7 && primary(event)) { return; }
    let w = &*data.cast::<Window>();
    let Some(start) = w.gesture.get() else { return };
    if (pane == w.shell.root()) != (start.drag.divider() == Divider::Folders) || start.device != gdk_event_get_device(event)
        || start.sequence != gdk_event_get_event_sequence(event) { return; }
    w.gesture.set(None);
    // A canceled touch may already have returned to its starting pixel. As on
    // release, keep any actual displacement, but don't save a rounding change.
    if w.in_setup() { return; }
    if let Some(v) = w.viewport.get() { start.drag.settle_native_width(&mut w.panes.borrow_mut(), v, gtk_paned_get_position(pane)); }
}
