//! The popover's native button owns focus, action and accessible name. Draw
//! the shared monochrome mark using the current style's foreground.
use super::{captions::catalogs, gtk::*};
use smallthingz_native_ui::reader_actions::direct_reply::label;

unsafe extern "C" {
    fn gtk_button_new() -> Widget;
    fn gtk_button_set_image(w: Widget, image: Widget);
    fn gtk_button_set_always_show_image(w: Widget, show: i32);
}
pub(super) unsafe fn new() -> Widget {
    let title = cstring(label(catalogs()));
    let button = gtk_button_new();
    accessible_name(button, &title);
    gtk_widget_set_tooltip_text(button, title.as_ptr());
    gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
    let icon = super::inbox_row::reader_arrow(&crate::row_status_icon::REPLY);
    gtk_widget_show_all(icon);
    gtk_button_set_image(button, icon);
    gtk_button_set_always_show_image(button, 1);
    button
}
