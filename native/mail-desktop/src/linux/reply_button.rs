//! Each native reader button owns focus, action and its accessible name. Draw
//! the shared monochrome mark using the current style's foreground.
use super::{captions::catalogs, gtk::*};
use crate::{catalog::StockLabel, row_status_icon::{Segment, REPLY, FORWARD}};
use smallthingz_native_ui::reader_actions::direct_reply::label;

unsafe extern "C" {
    fn gtk_button_new() -> Widget;
    fn gtk_button_set_image(w: Widget, image: Widget);
    fn gtk_button_set_always_show_image(w: Widget, show: i32);
}
pub(super) unsafe fn new() -> Widget {
    button(label(catalogs()), &REPLY)
}

pub(super) unsafe fn forward() -> Widget {
    button(StockLabel::Forward.label(catalogs()), &FORWARD)
}

unsafe fn button(caption: &str, shape: &'static &'static [Segment]) -> Widget {
    let title = cstring(caption);
    let button = gtk_button_new();
    accessible_name(button, &title);
    gtk_widget_set_tooltip_text(button, title.as_ptr());
    gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
    let icon = super::inbox_row::reader_arrow(shape);
    gtk_widget_show_all(icon);
    gtk_button_set_image(button, icon);
    gtk_button_set_always_show_image(button, 1);
    button
}
