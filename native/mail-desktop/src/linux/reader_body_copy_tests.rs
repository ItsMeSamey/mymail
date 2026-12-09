//! Exercise the production hit handler and MenuItem binding, not the chooser's selected row.
use super::*;
use crate::linux::{async_reader::AsyncReader, first_launch_tests, reader_back, reader_text, SinglePane};

#[repr(C)]
struct Button {
    kind: i32, window: Widget, sent: i8, time: u32, x: f64, y: f64,
    axes: *mut f64, state: u32, button: u32,
}

unsafe extern "C" {
    fn gtk_window_present(window: Widget);
    fn gtk_text_view_get_window(view: Widget, kind: i32) -> Widget;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_get_iter_at_offset(buffer: Widget, iter: *mut reader_text::Iter, offset: i32);
    fn gtk_text_buffer_get_tag_table(buffer: Widget) -> Widget;
    fn gtk_text_tag_table_lookup(table: Widget, name: *const std::ffi::c_char) -> Widget;
    fn gtk_text_iter_has_tag(iter: *const reader_text::Iter, tag: Widget) -> i32;
    fn gtk_text_buffer_select_range(buffer: Widget, insert: *const reader_text::Iter, bound: *const reader_text::Iter);
    fn gtk_text_view_get_iter_location(view: Widget, iter: *const reader_text::Iter, rect: *mut Allocation);
    fn gtk_text_view_buffer_to_window_coords(view: Widget, kind: i32, x: i32, y: i32, wx: *mut i32, wy: *mut i32);
    fn gtk_widget_event(view: Widget, event: Widget) -> i32;
    fn gtk_widget_get_display(view: Widget) -> Widget;
    fn gdk_display_get_default_seat(display: Widget) -> Widget;
    fn gdk_seat_get_pointer(seat: Widget) -> Widget;
    fn gdk_event_set_device(event: Widget, device: Widget);
    fn gdk_event_new(kind: i32) -> Widget;
    fn gtk_menu_shell_cancel(menu: Widget);
}

unsafe fn click(view: Widget, offset: i32) {
    let mut iter = MaybeUninit::uninit();
    gtk_text_buffer_get_iter_at_offset(gtk_text_view_get_buffer(view), iter.as_mut_ptr(), offset);
    let mut rect = MaybeUninit::uninit();
    gtk_text_view_get_iter_location(view, iter.as_ptr(), rect.as_mut_ptr());
    let r = rect.assume_init();
    let (mut x, mut y) = (0, 0);
    gtk_text_view_buffer_to_window_coords(view, 2, r.x + r.width / 2, r.y + r.height / 2, &mut x, &mut y);
    let event = gdk_event_new(4);
    let e = &mut *event.cast::<Button>();
    e.window = g_object_ref(gtk_text_view_get_window(view, 2));
    (e.x, e.y, e.button) = (f64::from(x), f64::from(y), 3);
    gdk_event_set_device(event, gdk_seat_get_pointer(gdk_display_get_default_seat(gtk_widget_get_display(view))));
    gtk_widget_event(view, event);
    gdk_event_free(event);
}

unsafe extern "C" fn collect(child: Widget, state: Widget) {
    let items = &mut *state.cast::<[Widget; 2]>();
    let posted = &*g_object_get_data(child, OFFER.as_ptr()).cast::<Posted>();
    items[usize::from(posted.text)] = g_object_ref(child);
}

#[test]
#[ignore = "requires a private GTK display"]
fn secondary_click_copies_the_painted_occurrence_without_opening_a_chooser_or_uri() {
    use crate::tests::Fixture;
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::secondary_click_copies_the_painted_occurrence_without_opening_a_chooser_or_uri"), &f) { return; }
    f.populate();
    f.exec(cr#"UPDATE message_parts SET mime_type='text/html',data=CAST(
        '<p>🎯 <a style="font-family:monospace" href="https://first.invalid/">Même</a> / <code style="font-family:sans-serif"><a href="https://second.invalid/?x=a&amp;y=b">Même</a></code>
        <a href="mailto:%C3%A9quipe@example.invalid?bcc=private@example.invalid">Écrire</a></p>' AS BLOB) WHERE id=20"#);
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1000, 640);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        reader_link_hit::connect(w.reader, data);
        w.app.borrow_mut().select_message(10);
        w.single.set(SinglePane::Reader);
        w.present(root);
        gtk_window_present(root);
        first_launch_tests::resize(root, &w, 1000);
        let buffer = gtk_text_view_get_buffer(w.reader);
        let fixed = gtk_text_tag_table_lookup(gtk_text_buffer_get_tag_table(buffer), c"fixed".as_ptr());
        assert!(!fixed.is_null());
        for (i, expected) in [(0, true), (1, false)] {
            let a = w.app.borrow();
            let offset = a.reader.text[..a.reader.links[i].start].chars().count() as i32;
            let mut iter = MaybeUninit::uninit();
            gtk_text_buffer_get_iter_at_offset(buffer, iter.as_mut_ptr(), offset);
            assert_eq!(gtk_text_iter_has_tag(iter.as_ptr(), fixed) != 0, expected);
        }
        let popup = |i: usize| {
            let at = {
                let a = w.app.borrow();
                i32::try_from(a.reader.text[..a.reader.links[i].start].chars().count()).unwrap()
            };
            click(w.reader, at);
            let menu = g_object_get_data(w.reader, MENU.as_ptr());
            assert!(!menu.is_null());
            let mut items = [ptr::null_mut(); 2];
            gtk_container_foreach(menu, collect, ptr::from_mut(&mut items).cast());
            assert_eq!(gtk_toggle_button_get_active(w.reader_links.button), 0);
            (menu, items)
        };
        let (a, b) = {
            let app = w.app.borrow();
            let link = &app.reader.links[1];
            (app.reader.text[..link.start].chars().count() as i32, app.reader.text[..link.end].chars().count() as i32)
        };
        let select = |a, b| {
            let buffer = gtk_text_view_get_buffer(w.reader);
            let (mut start, mut end) = (MaybeUninit::uninit(), MaybeUninit::uninit());
            gtk_text_buffer_get_iter_at_offset(buffer, start.as_mut_ptr(), a);
            gtk_text_buffer_get_iter_at_offset(buffer, end.as_mut_ptr(), b);
            gtk_text_buffer_select_range(buffer, start.as_ptr(), end.as_ptr());
        };
        gtk_widget_grab_focus(w.reader);
        for (key, mods, range) in [(0xffc7, 1, (b, a)), (0xff67, 0, (a + 1, a + 1))] {
            select(range.0, range.1);
            reader_back::emit_key(w.reader, key, mods); // Shift+F10 / Menu
            let menu = g_object_get_data(w.reader, MENU.as_ptr());
            assert!(!menu.is_null());
            let mut items = [ptr::null_mut(); 2];
            gtk_container_foreach(menu, collect, ptr::from_mut(&mut items).cast());
            assert_eq!(payload(items[0], w.reader).as_deref(), Some("https://second.invalid/?x=a&y=b"));
            assert_eq!(payload(items[1], w.reader).as_deref(), Some("Même"));
            select(a + 1, b); // A stale menu must not copy after the selection changes.
            assert!(items.iter().all(|&item| payload(item, w.reader).is_none()));
            gtk_menu_shell_cancel(menu);
            for item in items { super::super::g_object_unref(item); }
        }
        select(0, 0);
        let (menu, [url, label]) = popup(1);
        assert_eq!(payload(url, w.reader).as_deref(), Some("https://second.invalid/?x=a&y=b"));
        assert_eq!(payload(label, w.reader).as_deref(), Some("Même"));
        gtk_menu_shell_cancel(menu);
        assert_eq!(payload(url, w.reader), None);
        super::super::g_object_unref(url);
        super::super::g_object_unref(label);
        let (_, [recipient, no_label]) = popup(2);
        assert!(no_label.is_null());
        assert_eq!(payload(recipient, w.reader).as_deref(), Some("équipe@example.invalid"));
        w.app.borrow_mut().select_message(10); // even identical content in a new visit is a different offer
        assert_eq!(payload(recipient, w.reader), None);
        w.publish_body();
        assert!(g_object_get_data(w.reader, MENU.as_ptr()).is_null());
        super::super::g_object_unref(recipient);
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
