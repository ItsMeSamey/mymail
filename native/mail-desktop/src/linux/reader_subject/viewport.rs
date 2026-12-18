//! Keep the stock three-line subject budget without cutting off selectable text.
//! The GTK viewport scrolls the original heading, not a second copy or renderer.
use super::super::gtk::Widget;
use super::g_signal_connect_object;

unsafe extern "C" {
    fn gtk_label_get_layout(label: Widget) -> Widget;
    fn pango_layout_get_iter(layout: Widget) -> Widget;
    fn pango_layout_iter_get_line_yrange(iter: Widget, y0: *mut i32, y1: *mut i32);
    fn pango_layout_iter_next_line(iter: Widget) -> i32;
    fn pango_layout_iter_free(iter: Widget);
    fn gtk_widget_get_margin_top(widget: Widget) -> i32;
    fn gtk_widget_get_margin_bottom(widget: Widget) -> i32;
    fn gtk_scrolled_window_get_min_content_height(scroll: Widget) -> i32;
    fn gtk_scrolled_window_set_min_content_height(scroll: Widget, height: i32);
    fn gtk_scrolled_window_get_vadjustment(scroll: Widget) -> Widget;
    fn gtk_adjustment_get_lower(adjustment: Widget) -> f64;
    fn gtk_adjustment_set_value(adjustment: Widget, value: f64);
}

pub(in crate::linux) unsafe fn new(title: Widget) -> Widget {
    let scroll = super::super::scroll(title);
    // Keyboard users can focus the scroll pane itself. Keep its name distinct from
    // the selectable heading's complete message text, using the stock field label.
    let name = smallthingz_native_ui::mail::draft_labels::DraftLabel::Subject.label(super::captions::catalogs());
    super::accessible_name(scroll, &super::cstring(name));
    // The layout has the allocated width and the actual styled font, including fallback glyphs.
    // Connect weakly: a retained heading must not call into a destroyed viewport.
    // Text can change without an allocation (e.g. the same scrolled box after returning
    // to a short subject). Style can change the line heights even at the same width.
    for signal in [c"size-allocate", c"notify::label"] {
        g_signal_connect_object(title, signal.as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn(Widget, Widget)>(resized as *const ()), scroll, 0);
    }
    g_signal_connect_object(title, c"style-updated".as_ptr(), measure, scroll, 0);
    scroll
}

unsafe extern "C" fn resized(title: Widget, _: Widget, scroll: Widget) { measure(title, scroll); }

unsafe extern "C" fn measure(title: Widget, scroll: Widget) {
    let iter = pango_layout_get_iter(gtk_label_get_layout(title));
    if iter.is_null() { return; }
    let (mut top, mut bottom) = (0, 0);
    pango_layout_iter_get_line_yrange(iter, &mut top, &mut bottom);
    for _ in 1..3 {
        if pango_layout_iter_next_line(iter) == 0 { break; }
        let mut next_top = 0;
        pango_layout_iter_get_line_yrange(iter, &mut next_top, &mut bottom);
    }
    pango_layout_iter_free(iter);
    // PANGO_SCALE is 1024. Round up once after measuring the complete visible lines.
    let lines = (i64::from(bottom) - i64::from(top) + 1023) / 1024;
    let height = (lines + i64::from(gtk_widget_get_margin_top(title)) + i64::from(gtk_widget_get_margin_bottom(title)))
        .clamp(1, i64::from(i32::MAX)) as i32;
    if gtk_scrolled_window_get_min_content_height(scroll) != height {
        gtk_scrolled_window_set_min_content_height(scroll, height);
    }
}

pub(in crate::linux) unsafe fn rewind(scroll: Widget) {
    let adj = gtk_scrolled_window_get_vadjustment(scroll);
    gtk_adjustment_set_value(adj, gtk_adjustment_get_lower(adj));
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn long_subject_scroll_belongs_to_the_open_reader_visit() {
    use crate::{App, linux::{Window, async_reader::AsyncReader, gtk::*, reader_back}, tests::Fixture};
    use std::{ffi::{CStr, CString}, ptr, time::{Duration, Instant}};
    unsafe extern "C" {
        fn gtk_adjustment_get_value(a: Widget) -> f64;
        fn gtk_adjustment_get_upper(a: Widget) -> f64;
        fn gtk_adjustment_get_page_size(a: Widget) -> f64;
        fn gtk_widget_get_allocated_height(w: Widget) -> i32;
        fn g_main_context_iteration(context: Widget, block: i32) -> i32;
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::long_subject_scroll_belongs_to_the_open_reader_visit"), &f) { return; }
    f.populate();
    let heading = "Subject · 日本語 · très longue · عنوان الرسالة · ".repeat(34);
    let sql = CString::new(format!("UPDATE messages SET subject='{heading}' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
        SELECT 12,folder_id,subject,0,0,date-1000,message_part_id FROM messages WHERE id=10;")).unwrap();
    f.exec(&sql);
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 520, 540);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        reader_back::connect(root, ptr::from_mut(&mut *w).cast());
        w.present(root);
        let index = |id| w.app.borrow().messages.iter().position(|r| r.0 == id).unwrap();
        assert_eq!(w.app.borrow().messages[index(10)].1.chars().count(), crate::store::FEED_SUBJECT_CHARS);
        assert!(w.open_row(index(10)));
        let a = gtk_scrolled_window_get_vadjustment(w.subject_scroll);
        let end = Instant::now() + Duration::from_secs(3);
        while gtk_adjustment_get_upper(a) <= gtk_adjustment_get_page_size(a) || gtk_adjustment_get_page_size(a) <= 1. {
            assert!(Instant::now() < end, "the original subject did not become scrollable");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
        }
        assert_eq!(CStr::from_ptr(gtk_label_get_text(w.title)).to_str().unwrap(), heading);
        unsafe extern "C" { fn atk_object_get_name(accessible: Widget) -> *const std::ffi::c_char; }
        let ax_name = atk_object_get_name(gtk_widget_get_accessible(w.subject_scroll));
        assert!(!ax_name.is_null());
        assert_eq!(CStr::from_ptr(ax_name).to_str().unwrap(),
            smallthingz_native_ui::mail::draft_labels::DraftLabel::Subject.label(super::captions::catalogs()));
        assert!(gtk_widget_get_allocated_height(w.reader) > 1);
        gtk_label_select_region(w.title, 1040, 1053);
        gtk_adjustment_set_value(a, gtk_adjustment_get_upper(a));
        let offset = gtk_adjustment_get_value(a);
        assert!(offset > gtk_adjustment_get_lower(a));
        w.publish_body();
        let (mut start, mut stop) = (0, 0);
        assert_ne!(gtk_label_get_selection_bounds(w.title, &mut start, &mut stop), 0);
        assert_eq!((start, stop), (1040, 1053));
        assert_eq!(gtk_adjustment_get_value(a), offset);
        assert!(w.open_row(index(12))); // Identical text, different message.
        assert_eq!(gtk_adjustment_get_value(a), gtk_adjustment_get_lower(a));
        gtk_widget_destroy(root);
    }
}
