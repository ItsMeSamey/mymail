//! Only an actual two-child divider should enter GTK's handle-navigation mode.
use super::gtk::{connect, g_signal_stop_emission_by_name, Widget};
use std::ptr;

unsafe extern "C" {
    fn gtk_paned_get_child1(pane: Widget) -> Widget;
    fn gtk_paned_get_child2(pane: Widget) -> Widget;
    fn gtk_widget_get_visible(widget: Widget) -> i32;
}

pub(super) unsafe fn install(pane: Widget) {
    unsafe { connect(pane, c"cycle-handle-focus", cycle as *const (), ptr::null_mut()) };
}

unsafe extern "C" fn cycle(pane: Widget, _: i32, _: Widget) -> i32 {
    unsafe {
        // GtkPaned draws its handle exactly when both children exist and are
        // visible. Its RUN_LAST focus handler instead visits all realized panes.
        if [gtk_paned_get_child1(pane), gtk_paned_get_child2(pane)]
            .into_iter().any(|w| w.is_null() || gtk_widget_get_visible(w) == 0)
        {
            g_signal_stop_emission_by_name(pane, c"cycle-handle-focus".as_ptr());
            return 1;
        }
        0 // Preserve the native forward and reverse traversal in split view.
    }
}
