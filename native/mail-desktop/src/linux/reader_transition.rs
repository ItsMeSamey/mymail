//! Keep a mapped reader mapped across a desktop split/compact transition.
use super::{gtk::*, SinglePane, Viewport, Window};
use std::ffi::c_void;

// GTK 3's GdkEventConfigure, delivered before GtkWindow allocates its panes.
#[repr(C)]
pub(super) struct Configure {
    _kind: i32,
    window: Widget,
    _sent: i8,
    _x: i32,
    _y: i32,
    width: i32,
    _height: i32,
}

unsafe extern "C" {
    fn gtk_grab_get_current() -> Widget;
    fn gtk_widget_get_window(widget: Widget) -> Widget;
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
}

enum Owner { Rail, Pager, Back, Reader }

/// Only a real breakpoint crossing withdraws these input owners. Keep a live
/// popup, modal, unrelated control or a focus change made during layout alone.
pub(super) struct Withdrawn(Owner, Widget);

impl Withdrawn {
    pub(super) unsafe fn capture(w: &Window, split: bool, pane: SinglePane, setup: bool) -> Option<Self> {
        if setup || !gtk_grab_get_current().is_null() { return None; }
        let focus = gtk_window_get_focus(gtk_widget_get_toplevel(w.bar));
        if focus.is_null() { return None; }
        if split {
            return (focus == w.back && gtk_widget_get_mapped(w.back) != 0).then_some(Self(Owner::Back, focus));
        }
        if gtk_widget_get_mapped(w.rail_scroll) == 0 { return None; }
        let inside = |area| focus == area || gtk_widget_is_ancestor(focus, area) != 0;
        let owner = if inside(w.rail_scroll) { Owner::Rail }
            else if pane == SinglePane::Reader && inside(w.pager.root()) { Owner::Pager }
            else if pane == SinglePane::Feed && inside(w.reader_scroll) { Owner::Reader }
            else { return None };
        Some(Self(owner, focus))
    }

    pub(super) unsafe fn restore(self, w: &Window) {
        let focus = gtk_window_get_focus(gtk_widget_get_toplevel(w.bar));
        if !gtk_grab_get_current().is_null() || (!focus.is_null() &&
            (focus != self.1 || gtk_widget_get_mapped(focus) != 0)) { return; }
        let chooser = w.folders.chooser();
        let choices = match self.0 {
            Owner::Rail => [chooser, w.account.choose(), w.settings],
            Owner::Pager => [w.back, w.reader, w.settings],
            Owner::Back => [w.reader, chooser, w.settings],
            Owner::Reader => [gtk_list_box_get_selected_row(w.feed), chooser, w.settings],
        };
        if let Some(target) = choices.into_iter().find(|&t|
            !t.is_null() && gtk_widget_get_mapped(t) != 0 && gtk_widget_is_sensitive(t) != 0)
        { gtk_widget_grab_focus(target); }
    }
}

fn crossing(current: Viewport, pane: SinglePane, frame_width: i32, inset: i32) -> Option<Viewport> {
    if pane != SinglePane::Reader || frame_width <= 1 {
        return None;
    }
    let next = Viewport { width: frame_width.saturating_sub(inset.max(0)), ..current };
    (next.width > 0 && current.uses_split() != next.uses_split()).then_some(next)
}

pub(super) unsafe extern "C" fn configured(root: Widget, event: *const Configure, data: *mut c_void) -> i32 {
    unsafe {
        let s = &*data.cast::<Window>();
        let Some(current) = s.viewport.get() else { return 0 };
        if s.arranging.get() || (*event).window != gtk_widget_get_window(root) {
            return 0;
        }
        let inset = gtk_widget_get_allocated_width(root) - gtk_widget_get_allocated_width(s.shell.root());
        if let Some(next) = crossing(current, s.single.get(), (*event).width, inset) {
            // A large shrink with the old fixed feed temporarily gives the reader zero
            // width and GTK unmaps its menu anchor. Lay out the incoming topology first;
            // size-allocate still reconciles the actual client area. Never reopen a menu.
            s.viewport.set(Some(next));
            s.layout();
        }
        0 // GtkWindow must still process the configure event.
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use smallthingz_native_ui::mail::adaptive_layout::Platform;

    #[test]
    fn only_reader_topology_changes_are_prepared() {
        let wide = Viewport { width: 1100, height: 618, scale: 1.0, font_scale: 1.0,
            rtl: false, platform: Platform::Desktop };
        let compact = crossing(wide, SinglePane::Reader, 328, 8).unwrap();
        assert_eq!(compact.width, 320);
        assert!(crossing(compact, SinglePane::Reader, 420, 0).is_none());
        assert_eq!(crossing(compact, SinglePane::Reader, 1100, 0).unwrap().width, 1100);
        assert!(crossing(wide, SinglePane::Feed, 320, 0).is_none());
        assert!(crossing(wide, SinglePane::Reader, 1090, 0).is_none());
        assert!(crossing(wide, SinglePane::Reader, 1, 0).is_none());
    }
}
