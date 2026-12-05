//! The popover's native button owns focus, action and accessible name. Draw
//! the shared monochrome mark using the current style's foreground.
use super::{captions::catalogs, gtk::*};
use smallthingz_native_ui::reader_actions::direct_reply::{label, ICON};


unsafe extern "C" {
    fn gtk_button_new() -> Widget;
    fn gtk_button_set_image(w: Widget, image: Widget);
    fn gtk_button_set_always_show_image(w: Widget, show: i32);
    fn gtk_drawing_area_new() -> Widget;
    fn gtk_widget_set_size_request(w: Widget, width: i32, height: i32);
    fn gtk_style_context_get_color(context: Widget, state: u32, color: *mut [f64; 4]);
    fn gtk_widget_get_state_flags(w: Widget) -> u32;
}
#[link(name = "libcairo.so.2", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn cairo_rectangle(cr: Widget, x: f64, y: f64, w: f64, h: f64);
    fn cairo_set_source_rgba(cr: Widget, r: f64, g: f64, b: f64, a: f64);
    fn cairo_fill(cr: Widget);
}
unsafe extern "C" fn draw(icon: Widget, cr: Widget, _: Widget) -> i32 {
    let mut ink = [0.; 4];
    gtk_style_context_get_color(gtk_widget_get_style_context(icon), gtk_widget_get_state_flags(icon), &mut ink);
    cairo_set_source_rgba(cr, ink[0], ink[1], ink[2], ink[3]);
    let rtl = gtk_widget_get_direction(icon) == 2;
    for (y, mut row) in ICON.into_iter().enumerate() {
        while row != 0 {
            let x = row.trailing_zeros();
            cairo_rectangle(cr, f64::from(if rtl {23-x} else {x}), y as f64, 1., 1.);
            row &= row-1;
        }
    }
    cairo_fill(cr);
    0
}
pub(super) unsafe fn new() -> Widget {
    let title = cstring(label(catalogs()));
    let button = gtk_button_new();
    accessible_name(button, &title);
    gtk_widget_set_tooltip_text(button, title.as_ptr());
    gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
    let icon = gtk_drawing_area_new();
    gtk_widget_set_size_request(icon, 24, 24);
    connect(icon, c"draw", draw as *const (), std::ptr::null_mut());
    gtk_widget_show_all(icon);
    gtk_button_set_image(button, icon);
    gtk_button_set_always_show_image(button, 1);
    button
}
