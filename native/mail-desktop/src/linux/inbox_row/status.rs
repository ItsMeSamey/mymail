//! Decorative app vectors, tinted with the current native foreground.
use crate::linux::gtk::*;
use crate::row_status_icon::{path, Segment, ATTACHMENT, ATTACHMENT_VIEWPORT, COMPOSE, VIEWPORT};
use crate::store::RowStatus;

unsafe extern "C" {
    fn gtk_drawing_area_new() -> Widget;
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
    fn gtk_widget_get_allocated_height(widget: Widget) -> i32;
    fn gtk_widget_set_size_request(widget: Widget, width: i32, height: i32);
    fn gtk_widget_set_valign(widget: Widget, align: i32);
    fn gtk_style_context_get_color(context: Widget, state: u32, color: *mut [f64; 4]);
    fn gtk_widget_get_state_flags(widget: Widget) -> u32;
}
#[link(name = "libcairo.so.2", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn cairo_set_source_rgba(cr: Widget, r: f64, g: f64, b: f64, a: f64);
    fn cairo_save(cr: Widget);
    fn cairo_restore(cr: Widget);
    fn cairo_translate(cr: Widget, x: f64, y: f64);
    fn cairo_scale(cr: Widget, x: f64, y: f64);
    fn cairo_move_to(cr: Widget, x: f64, y: f64);
    fn cairo_line_to(cr: Widget, x: f64, y: f64);
    fn cairo_curve_to(cr: Widget, x1: f64, y1: f64, x2: f64, y2: f64, x3: f64, y3: f64);
    fn cairo_close_path(cr: Widget);
    fn cairo_fill(cr: Widget);
}

unsafe extern "C" fn draw(icon: Widget, cr: Widget, data: Widget) -> i32 {
    // Signal data is the projected scalar, not an address or a borrow of the mail row.
    paint(icon, cr, path(RowStatus::from_plan(data as usize as u32)), VIEWPORT, true)
}

unsafe extern "C" fn draw_compose(icon: Widget, cr: Widget, _: Widget) -> i32 {
    paint(icon, cr, COMPOSE, VIEWPORT, false)
}

unsafe extern "C" fn draw_attachment(icon: Widget, cr: Widget, _: Widget) -> i32 {
    paint(icon, cr, ATTACHMENT, ATTACHMENT_VIEWPORT, false)
}

unsafe fn paint(icon: Widget, cr: Widget, shape: &[Segment], viewport: i32, auto_mirrored: bool) -> i32 {
    let w = f64::from(gtk_widget_get_allocated_width(icon));
    let h = f64::from(gtk_widget_get_allocated_height(icon));
    let s = w.min(h);
    if s <= 0.0 { return 0; }
    let rtl = auto_mirrored && gtk_widget_get_direction(icon) == 2;
    let scale = s / f64::from(viewport);
    let mut ink = [0.0; 4];
    gtk_style_context_get_color(gtk_widget_get_style_context(icon), gtk_widget_get_state_flags(icon), &mut ink);
    cairo_save(cr);
    cairo_set_source_rgba(cr, ink[0], ink[1], ink[2], ink[3]);
    cairo_translate(cr, (w - s) / 2.0 + if rtl { s } else { 0.0 }, (h - s) / 2.0);
    cairo_scale(cr, if rtl { -scale } else { scale }, scale);
    for &segment in shape {
        match segment {
            Segment::Move(x, y) => cairo_move_to(cr, x.into(), y.into()),
            Segment::Line(x, y) => cairo_line_to(cr, x.into(), y.into()),
            Segment::Cubic(a, b, c, d, x, y) => cairo_curve_to(cr, a.into(), b.into(), c.into(), d.into(), x.into(), y.into()),
            Segment::Close => cairo_close_path(cr),
        }
    }
    cairo_fill(cr);
    cairo_restore(cr);
    0
}

unsafe fn icon(width: i32, height: i32, draw: *const (), data: Widget) -> Widget {
    let area = gtk_drawing_area_new();
    gtk_widget_set_size_request(area, width, height);
    gtk_widget_set_valign(area, 3); // GTK_ALIGN_CENTER
    accessible_role(area, c"redundant object");
    connect(area, c"draw", draw, data);
    area
}

unsafe extern "C" fn draw_reader_arrow(icon: Widget, cr: Widget, shape: Widget) -> i32 {
    paint(icon, cr, *shape.cast::<&[Segment]>(), VIEWPORT, true)
}

/// A reader action uses its own app vector with the original mirror behavior.
pub(in crate::linux) unsafe fn reader_arrow(shape: &'static &'static [Segment]) -> Widget {
    icon(24, 24, draw_reader_arrow as *const (), std::ptr::from_ref(shape).cast_mut().cast())
}

pub(in crate::linux) unsafe fn compose_icon() -> Widget {
    icon(24, 24, draw_compose as *const (), std::ptr::null_mut())
}

pub(super) unsafe fn attachment_icon() -> Widget {
    icon(24, 24, draw_attachment as *const (), std::ptr::null_mut())
}

pub(super) unsafe fn pack_title(headline: Widget, title: Widget, plan: u32) {
    let leading = if RowStatus::from_plan(plan) == RowStatus::None {
        headline // Neutral rows keep their existing widget tree and reserve no status space.
    } else {
        // Use Android's 18×20 status slot and 2px logical gap without changing date/clip spacing.
        let group = gtk_box_new(0, 2);
        gtk_box_pack_start(headline, group, 1, 1, 0);
        gtk_box_pack_start(group, icon(18, 20, draw as *const (), plan as usize as Widget), 0, 0, 0);
        group
    };
    gtk_box_pack_start(leading, title, 1, 1, 0);
}

/// Read pixels from the mounted drawing area, optionally normalizing mirrored arrows.
#[cfg(test)]
pub(super) unsafe fn mounted_mask<const W: usize, const H: usize>(icon: Widget, auto_mirrored: bool) -> [u32; H] {
    unsafe extern "C" {
        fn cairo_image_surface_create(format: i32, width: i32, height: i32) -> Widget;
        fn cairo_create(surface: Widget) -> Widget;
        fn gtk_widget_draw(widget: Widget, cr: Widget);
        fn cairo_destroy(cr: Widget);
        fn cairo_surface_flush(surface: Widget);
        fn cairo_image_surface_get_data(surface: Widget) -> *const u8;
        fn cairo_image_surface_get_stride(surface: Widget) -> i32;
        fn cairo_surface_destroy(surface: Widget);
    }
    assert_eq!((gtk_widget_get_allocated_width(icon), gtk_widget_get_allocated_height(icon)), (W as i32, H as i32));
    assert!(W <= u32::BITS as usize);
    let surface = cairo_image_surface_create(2, W as i32, H as i32); // CAIRO_FORMAT_A8
    let cr = cairo_create(surface);
    gtk_widget_draw(icon, cr);
    cairo_destroy(cr);
    cairo_surface_flush(surface);
    let data = cairo_image_surface_get_data(surface);
    let stride = cairo_image_surface_get_stride(surface) as usize;
    assert!(!data.is_null() && stride >= W);
    let rtl = auto_mirrored && gtk_widget_get_direction(icon) == 2;
    let mask = std::array::from_fn(|y| (0..W).fold(0, |row, x|
        row | (u32::from(*data.add(y * stride + x) >= 128) << if rtl { W - 1 - x } else { x })));
    cairo_surface_destroy(surface);
    mask
}
