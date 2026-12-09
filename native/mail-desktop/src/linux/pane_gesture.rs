//! GtkPaned reports positions in whole pixels. When a handle returns to its start,
//! keep the original preference, including its fractional or constrained width.
use super::{gtk::*, Divider, PaneState, SinglePane, Viewport, Window};

unsafe extern "C" {
    fn gdk_event_get_button(event: Widget, button: *mut u32) -> i32;
    fn gdk_event_get_device(event: Widget) -> Widget;
    fn gdk_event_get_event_sequence(event: Widget) -> Widget;
}

#[derive(Clone, Copy)]
pub(super) struct Start {
    divider: Divider,
    viewport: Viewport,
    widths: (f32, f32),
    position: i32,
    rail_present: bool,
    device: Widget,
    sequence: Widget,
}

impl Start {
    fn restore(self, panes: &mut PaneState, v: Viewport, position: i32) {
        let old = self.viewport;
        if position != self.position || old.width != v.width || old.height != v.height ||
            old.scale != v.scale || old.font_scale != v.font_scale || old.rtl != v.rtl || !v.uses_split() {
            return;
        }
        let layout = panes.layout(v, SinglePane::Feed);
        if (layout.folders.width > 0) != self.rail_present { return; }
        let (folders, feed) = panes.remembered_widths();
        match self.divider {
            Divider::Folders if layout.folders.width == position && feed == self.widths.1 && folders != self.widths.0 =>
                panes.restore_widths(self.widths.0, feed),
            Divider::Feed if layout.feed.width == position && folders == self.widths.0 && feed != self.widths.1 =>
                panes.restore_widths(folders, self.widths.1),
            _ => {}
        }
    }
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
    let panes = w.panes.borrow();
    let layout = panes.layout(v, w.single.get());
    let divider = if pane == w.shell.root() { Divider::Folders } else { Divider::Feed };
    let position = gtk_paned_get_position(pane);
    if position == match divider { Divider::Folders => layout.folders.width, Divider::Feed => layout.feed.width } {
        w.gesture.set(Some(Start { divider, viewport: v, widths: panes.remembered_widths(), position,
            rail_present: layout.folders.width > 0, device: gdk_event_get_device(event),
            sequence: gdk_event_get_event_sequence(event) }));
    }
    0
}

unsafe extern "C" fn finish(pane: Widget, event: Widget, data: Widget) {
    let kind = gdk_event_get_event_type(event);
    if !(matches!(kind, 39 | 40) || kind == 7 && primary(event)) { return; }
    let w = &*data.cast::<Window>();
    let Some(start) = w.gesture.get() else { return };
    if (pane == w.shell.root()) != (start.divider == Divider::Folders) || start.device != gdk_event_get_device(event)
        || start.sequence != gdk_event_get_event_sequence(event) { return; }
    w.gesture.set(None);
    // A canceled touch may already have returned to its starting pixel. As on
    // release, keep any actual displacement, but don't save a rounding change.
    if w.in_setup() { return; }
    if let Some(v) = w.viewport.get() { start.restore(&mut w.panes.borrow_mut(), v, gtk_paned_get_position(pane)); }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_round_trip_retains_fractional_and_constrained_preferences() {
        let v = Viewport { width: 1100, height: 600, scale: 1., font_scale: 1., rtl: false, platform: super::super::Platform::Desktop };
        for (divider, widths) in [(Divider::Folders, (147.5, 350.)), (Divider::Feed, (147.5, 1400.))] {
            let mut panes = PaneState::default();
            panes.restore_widths(widths.0, widths.1);
            let layout = panes.layout(v, SinglePane::Feed);
            let pos = if divider == Divider::Folders { layout.folders.width } else { layout.feed.width };
            let start = Start { divider, viewport: v, widths, position: pos, rail_present: true,
                device: std::ptr::null_mut(), sequence: std::ptr::null_mut() };
            panes.nudge(v, divider, -17);
            let away = panes.remembered_widths();
            start.restore(&mut panes, v, pos - 17);
            assert_eq!(panes.remembered_widths(), away);
            panes.nudge(v, divider, 17);
            assert_ne!(panes.remembered_widths(), widths);
            start.restore(&mut panes, Viewport { width: v.width + 1, ..v }, pos);
            assert_ne!(panes.remembered_widths(), widths);
            start.restore(&mut panes, v, pos);
            assert_eq!(panes.remembered_widths(), widths);
        }
    }
}
