//! Exercises the Mail projection and the shared GTK body via their normal public APIs.
#![cfg(target_os = "linux")]
use mail_reader_document::ReaderDocument;
use smallthingz_native_ui::mail::linux::reader_body::{self, Iter};
use std::{ffi::{c_char, c_int, c_void, CStr}, mem::MaybeUninit, ptr};

type Widget = *mut c_void;
#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_init_check(argc: *mut c_int, argv: *mut *mut *mut c_char) -> c_int;
    fn gtk_window_new(kind: c_int) -> Widget;
    fn gtk_container_add(parent: Widget, child: Widget);
    fn gtk_widget_show_all(widget: Widget);
    fn gtk_widget_get_mapped(widget: Widget) -> c_int;
    fn gtk_widget_destroy(widget: Widget);
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_get_tag_table(buffer: Widget) -> Widget;
    fn gtk_text_tag_table_lookup(table: Widget, name: *const c_char) -> Widget;
    fn gtk_text_buffer_get_iter_at_offset(buffer: Widget, iter: *mut Iter, offset: c_int);
    fn gtk_text_iter_has_tag(iter: *const Iter, tag: Widget) -> c_int;
}
unsafe fn tagged(view: Widget, name: &CStr, index: i32) -> bool {
    let buffer = gtk_text_view_get_buffer(view);
    let tag = gtk_text_tag_table_lookup(gtk_text_buffer_get_tag_table(buffer), name.as_ptr());
    assert!(!tag.is_null());
    let mut iter = MaybeUninit::<Iter>::uninit();
    gtk_text_buffer_get_iter_at_offset(buffer, iter.as_mut_ptr(), index);
    gtk_text_iter_has_tag(iter.as_ptr(), tag) != 0
}

#[test]
#[ignore = "requires a private GTK display; run this test target explicitly with --ignored"]
fn parsed_sale_price_survives_shared_widget_and_is_cleared_on_reuse() {
    let doc = ReaderDocument::from_html(
        "<p>€💌 <a href='https://shop.invalid/sale'><s><b>€90</b></s> €45</a></p>",
    ).unwrap();
    assert_eq!(doc.text, "€💌 €90 €45");
    assert_eq!(doc.links.len(), 1);
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0, "GTK display unavailable");
        let root = gtk_window_new(0);
        let body = reader_body::new();
        gtk_container_add(root, body);
        reader_body::set(body, &doc.text, &doc.spans);
        gtk_widget_show_all(root);
        assert_ne!(gtk_widget_get_mapped(body), 0);
        for i in 0..doc.text.chars().count() as i32 {
            assert_eq!(tagged(body, c"strike", i), (3..6).contains(&i));
            assert_eq!(tagged(body, c"strong", i), (3..6).contains(&i));
        }
        reader_body::clear(body, c"Select message");
        assert!(!tagged(body, c"strike", 3));
        reader_body::set(body, &doc.text, &[]);
        assert!(!tagged(body, c"strong", 4));
        gtk_widget_destroy(root);
    }
}
