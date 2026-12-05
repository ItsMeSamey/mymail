//! Selectable, inert rich text in GTK's scrolling, line-oriented text view.
use super::gtk::Widget;
use mail_reader_document::{InlineStyle, ReaderDocument};
use std::ffi::{c_char, c_int, c_void, CStr};
use std::mem::MaybeUninit;
use std::ptr;

// Stack ABI from GTK 3 gtk/gtktextiter.h.
#[repr(C)]
#[derive(Clone, Copy)]
pub(super) struct Iter {
    p1: [*mut c_void; 2],
    i1: [c_int; 6],
    p2: [*mut c_void; 2],
    i2: [c_int; 3],
    p3: *mut c_void,
}

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_text_view_new() -> Widget;
    fn gtk_text_view_set_editable(view: Widget, editable: c_int);
    fn gtk_text_view_set_wrap_mode(view: Widget, mode: c_int);
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_view_set_buffer(view: Widget, buffer: Widget);
    fn gtk_text_view_set_left_margin(view: Widget, margin: c_int);
    fn gtk_text_view_set_right_margin(view: Widget, margin: c_int);
    fn gtk_text_buffer_new(table: Widget) -> Widget;
    fn gtk_text_buffer_get_tag_table(buffer: Widget) -> Widget;
    fn gtk_text_buffer_create_tag(buffer: Widget, name: *const c_char, property: *const c_char, ...) -> Widget;
    fn gtk_text_tag_table_lookup(table: Widget, name: *const c_char) -> Widget;
    fn gtk_text_buffer_set_text(buffer: Widget, text: *const c_char, len: c_int);
    fn gtk_text_buffer_get_start_iter(buffer: Widget, iter: *mut Iter);
    fn gtk_text_buffer_place_cursor(buffer: Widget, iter: *const Iter);
    fn gtk_text_iter_forward_chars(iter: *mut Iter, count: c_int) -> c_int;
    fn gtk_text_buffer_apply_tag(buffer: Widget, tag: Widget, start: *const Iter, end: *const Iter);
}
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_unref(object: Widget);
}

const TAGS: [&CStr; 5] = [c"strong", c"emphasis", c"fixed", c"underline", c"strike"];

pub(super) unsafe fn start_cursor(buffer: Widget) {
    let mut iter = MaybeUninit::<Iter>::uninit();
    gtk_text_buffer_get_start_iter(buffer, iter.as_mut_ptr());
    gtk_text_buffer_place_cursor(buffer, iter.as_ptr());
}

pub(super) unsafe fn new() -> Widget {
    let view = gtk_text_view_new();
    gtk_text_view_set_editable(view, 0);
    gtk_text_view_set_wrap_mode(view, 3); // GTK_WRAP_WORD_CHAR
    gtk_text_view_set_left_margin(view, 16);
    gtk_text_view_set_right_margin(view, 16);
    register_tags(gtk_text_view_get_buffer(view));
    view
}

unsafe fn register_tags(buf: Widget) {
    let nil = ptr::null::<c_char>();
    gtk_text_buffer_create_tag(buf, TAGS[0].as_ptr(), c"weight".as_ptr(), 700i32, nil);
    gtk_text_buffer_create_tag(buf, TAGS[1].as_ptr(), c"style".as_ptr(), 2i32, nil);
    gtk_text_buffer_create_tag(buf, TAGS[2].as_ptr(), c"family".as_ptr(), c"monospace".as_ptr(), nil);
    gtk_text_buffer_create_tag(buf, TAGS[3].as_ptr(), c"underline".as_ptr(), 1i32, nil);
    gtk_text_buffer_create_tag(buf, TAGS[4].as_ptr(), c"strikethrough".as_ptr(), 1i32, nil);
}

unsafe fn styled_buffer(table: Widget, doc: &ReaderDocument) -> Widget {
    let buffer = gtk_text_buffer_new(table);
    let mut limit = doc.text.len().min((c_int::MAX - 1) as usize);
    while !doc.text.is_char_boundary(limit) {
        limit -= 1;
    }
    let body = &doc.text[..limit];
    if body.as_bytes().contains(&0) {
        let safe = body.replace('\0', " ");
        gtk_text_buffer_set_text(buffer, safe.as_ptr().cast(), safe.len() as c_int);
    } else {
        gtk_text_buffer_set_text(buffer, body.as_ptr().cast(), body.len() as c_int);
    }
    let mut cursor = MaybeUninit::<Iter>::uninit();
    gtk_text_buffer_get_start_iter(buffer, cursor.as_mut_ptr());
    gtk_text_buffer_place_cursor(buffer, cursor.as_ptr());
    if !doc.spans.is_empty() {
        let tags = TAGS.map(|name| gtk_text_tag_table_lookup(table, name.as_ptr()));
        let mut pos = 0;
        for span in &doc.spans {
            let end = span.end.min(limit);
            if span.start < pos || span.start >= end || !body.is_char_boundary(span.start) || !body.is_char_boundary(end) {
                continue;
            }
            gtk_text_iter_forward_chars(cursor.as_mut_ptr(), body[pos..span.start].chars().count() as c_int);
            let start = cursor;
            gtk_text_iter_forward_chars(cursor.as_mut_ptr(), body[span.start..end].chars().count() as c_int);
            pos = end;
            let style = span.style;
            for (active, tag) in [
                style.contains(InlineStyle::BOLD),
                style.contains(InlineStyle::ITALIC) || style.contains(InlineStyle::QUOTE),
                style.contains(InlineStyle::MONOSPACE),
                style.contains(InlineStyle::UNDERLINE),
                style.contains(InlineStyle::STRIKE),
            ].into_iter().zip(tags) {
                if active {
                    gtk_text_buffer_apply_tag(buffer, tag, start.as_ptr(), cursor.as_ptr());
                }
            }
        }
    }
    buffer
}

pub(super) unsafe fn set(view: Widget, doc: &ReaderDocument) {
    // Populate off-view: one swap avoids per-run layout and AT notifications.
    let table = gtk_text_buffer_get_tag_table(gtk_text_view_get_buffer(view));
    let buffer = styled_buffer(table, doc);
    gtk_text_view_set_buffer(view, buffer);
    g_object_unref(buffer);
}

pub(super) unsafe fn clear(view: Widget, text: &CStr) {
    let buffer = gtk_text_view_get_buffer(view);
    gtk_text_buffer_set_text(buffer, text.as_ptr(), -1);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[link(name = "libgdk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
    unsafe extern "C" {
        fn gdk_color_get_type() -> usize;
    }

    unsafe extern "C" {
        fn g_object_get(object: Widget, property: *const c_char, ...);
        fn gtk_text_buffer_get_iter_at_offset(buffer: Widget, iter: *mut Iter, offset: c_int);
        fn gtk_text_iter_has_tag(iter: *const Iter, tag: Widget) -> c_int;
    }

    unsafe fn tagged(buffer: Widget, tag: Widget, offset: i32) -> bool {
        let mut iter = MaybeUninit::<Iter>::uninit();
        gtk_text_buffer_get_iter_at_offset(buffer, iter.as_mut_ptr(), offset);
        gtk_text_iter_has_tag(iter.as_ptr(), tag) != 0
    }

    #[test]
    fn native_buffer_strikes_only_the_old_price_and_keeps_overlapping_bold() {
        let doc = ReaderDocument::from_html("<p>€💌 <a href='https://shop.invalid/sale'><s><b>€90</b></s> €45</a></p>").unwrap();
        assert_eq!(doc.text, "€💌 €90 €45");
        unsafe {
            // GTK 3 resolves deprecated text-tag color properties by registered name.
            // This buffer test deliberately does not open a display with gtk_init_check.
            assert_ne!(gdk_color_get_type(), 0);
            let seed = gtk_text_buffer_new(ptr::null_mut());
            register_tags(seed);
            let table = gtk_text_buffer_get_tag_table(seed);
            let strike = gtk_text_tag_table_lookup(table, c"strike".as_ptr());
            let bold = gtk_text_tag_table_lookup(table, c"strong".as_ptr());
            assert!(!strike.is_null() && !bold.is_null());
            let mut drawn = 0i32;
            g_object_get(strike, c"strikethrough".as_ptr(), &mut drawn, ptr::null::<c_char>());
            assert_ne!(drawn, 0);
            let styled = styled_buffer(table, &doc);
            let plain = styled_buffer(table, &ReaderDocument::from_plain(&doc.text));
            // GTK offsets are characters, not UTF-8 bytes. Check both half-open ends.
            for i in 0..doc.text.chars().count() as i32 {
                assert_eq!(tagged(styled, strike, i), (3..6).contains(&i));
                assert_eq!(tagged(styled, bold, i), (3..6).contains(&i));
                assert!(!tagged(plain, strike, i));
            }
            for obj in [plain, styled, seed] { g_object_unref(obj); }
        }
    }
}
