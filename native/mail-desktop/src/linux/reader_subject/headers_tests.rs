use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back}, tests::Fixture};
use std::cell::Cell;

unsafe extern "C" {
    fn g_signal_emit_by_name(obj: Widget, name: *const c_char, ...);
    fn g_object_ref(widget: Widget) -> Widget;
    fn gtk_menu_shell_activate_item(menu: Widget, item: Widget, deactivate: i32);
    fn gtk_menu_shell_cancel(menu: Widget);
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_menu_button_get_popover(button: Widget) -> Widget;
    fn gtk_container_get_type() -> usize;
    fn gtk_label_get_type() -> usize;
    fn gtk_label_get_selectable(label: Widget) -> i32;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn gtk_settings_get_default() -> Widget;
    fn g_object_set(widget: Widget, property: *const c_char, ...);
    fn g_main_context_iteration(context: Widget, block: i32) -> i32;
}

unsafe extern "C" fn capture(_: Widget, menu: Widget, out: Widget) {
    (*out.cast::<Cell<Widget>>()).set(g_object_ref(menu));
}
unsafe extern "C" fn find_action(widget: Widget, out: Widget) {
    if !g_object_get_data(widget, HEADERS.as_ptr()).is_null() { *out.cast::<Widget>() = widget; }
}
unsafe fn menu(title: Widget, captured: &Cell<Widget>) -> (Widget, Widget) {
    let mut handled = 0i32;
    g_signal_emit_by_name(title, c"popup-menu".as_ptr(), &mut handled);
    let popup = captured.take();
    assert!(handled != 0 && !popup.is_null());
    let mut item: Widget = ptr::null_mut();
    gtk_container_foreach(popup, find_action, ptr::from_mut(&mut item).cast());
    assert!(!item.is_null());
    assert_eq!(CStr::from_ptr(gtk_menu_item_get_label(item)).to_bytes(),
        StockLabel::ShowHeaders.label(captions::catalogs()).as_bytes());
    (popup, g_object_ref(item))
}
unsafe extern "C" fn find_text(widget: Widget, out: Widget) {
    if g_type_check_instance_is_a(widget, gtk_label_get_type()) != 0 && gtk_label_get_selectable(widget) != 0 {
        assert!((*out.cast::<Widget>()).is_null(), "only one selectable disclosure");
        *out.cast::<Widget>() = widget;
    } else if g_type_check_instance_is_a(widget, gtk_container_get_type()) != 0 {
        gtk_container_foreach(widget, find_text, out);
    }
}
unsafe fn pump() { while g_main_context_iteration(ptr::null_mut(), 0) != 0 {} }

#[test]
#[ignore = "requires a private GTK display"]
fn subject_menu_opens_bound_selectable_headers_without_replacing_details() {
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::subject_menu_opens_bound_selectable_headers_without_replacing_details"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"UPDATE message_parts SET header=CAST('X-Hop: first'||char(13,10)||
        'X-Hop: second'||char(13,10,9)||'continued'||char(13,10)||'X-Note: =?ISO-8859-2?B?WmG/87Pm?='||
        char(13,10,9)||'=?iso-8859-2?b?IGfqtmyx?=' AS BLOB) WHERE id=20");
    let other = Fixture::new();
    other.populate(); // same row IDs, no stored header
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        g_object_set(gtk_settings_get_default(), c"gtk-enable-animations".as_ptr(), 0i32, ptr::null::<c_char>());
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1000, 600);
        let mut w = Box::new(Window::new(App::open(&fixture.path()), root, AsyncReader::new(&fixture.path()).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.details.connect(data);
        reader_back::connect(root, data);
        let captured = Cell::new(ptr::null_mut());
        connect(w.title, c"populate-popup", capture as *const (), ptr::from_ref(&captured).cast_mut().cast());
        w.present(root);
        assert!(w.open_row(0));
        let first = w.app.borrow().drawn_reader_visit().unwrap();
        let button = w.details.header_action(&first).unwrap().0;
        let panel = gtk_menu_button_get_popover(button);
        gtk_widget_grab_focus(w.title);
        gtk_label_select_region(w.title, 1, 4); // View headers does not sacrifice range Copy
        let (popup, item) = menu(w.title, &captured);
        gtk_menu_shell_activate_item(popup, item, 1);
        pump();
        assert_ne!(gtk_widget_get_mapped(panel), 0);
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(panel))).to_bytes(),
            StockLabel::ShowHeaders.label(captions::catalogs()).as_bytes());
        let mut label: Widget = ptr::null_mut();
        find_text(panel, ptr::from_mut(&mut label).cast());
        assert!(!label.is_null());
        assert_eq!(CStr::from_ptr(gtk_label_get_text(label)), c"X-Hop: first\n\nX-Hop: second\tcontinued\n\nX-Note: Zażółć gęślą");
        gtk_toggle_button_set_active(button, 0);
        pump();
        assert_eq!(gtk_widget_get_mapped(panel), 0);
        assert_eq!(gtk_window_get_focus(root), w.title);
        let (mut start, mut end) = (0, 0);
        assert_ne!(gtk_label_get_selection_bounds(w.title, &mut start, &mut end), 0);
        assert_eq!((start, end), (1, 4));
        gtk_toggle_button_set_active(button, 1);
        pump();
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(panel))),
            captions::caption(smallthingz_native_ui::mail::pane_labels::PaneLabel::DetailsTitle));
        assert!(!CStr::from_ptr(gtk_label_get_text(label)).to_bytes().starts_with(b"X-Hop:"));
        gtk_toggle_button_set_active(button, 0);
        g_object_unref(item);
        g_object_unref(popup);

        let (popup, item) = menu(w.title, &captured);
        // GtkMenuShell deactivates before emitting activate. A modal that
        // appears in that interval must retain input, even on the same visit.
        unsafe extern "C" fn open_dialog(_: Widget, dialog: Widget) { gtk_widget_show_all(dialog); }
        let dialog = gtk_window_new(0);
        gtk_window_set_transient_for(dialog, root);
        gtk_window_set_modal(dialog, 1);
        g_signal_connect_object(popup, c"deactivate".as_ptr(), open_dialog, dialog, 0);
        gtk_menu_shell_activate_item(popup, item, 1);
        pump();
        assert_ne!(gtk_widget_get_mapped(dialog), 0);
        assert_eq!(gtk_toggle_button_get_active(button), 0);
        assert_eq!(gtk_widget_get_mapped(panel), 0);
        gtk_widget_destroy(dialog);
        g_object_unref(item);
        g_object_unref(popup);
        pump();

        let (popup, item) = menu(w.title, &captured);
        // Another file may expose the same ReadRequest.
        let mut next = App::open(&other.path());
        next.begin_reader(first.key.id).unwrap();
        assert_eq!(next.drawn_reader_visit().unwrap().key, first.key);
        *w.app.borrow_mut() = next;
        w.publish_body();
        gtk_menu_shell_activate_item(popup, item, 1);
        assert_eq!(gtk_toggle_button_get_active(button), 0);
        g_object_unref(item);
        g_object_unref(popup);

        let (popup, item) = menu(w.title, &captured);
        gtk_menu_shell_cancel(popup);
        g_signal_emit_by_name(item, c"activate".as_ptr());
        assert_eq!(gtk_toggle_button_get_active(button), 0);
        g_object_unref(item);
        g_object_unref(popup);
        let (popup, item) = menu(w.title, &captured);
        gtk_menu_shell_activate_item(popup, item, 1);
        pump();
        assert_eq!(CStr::from_ptr(gtk_label_get_text(label)).to_bytes(),
            StockLabel::HeaderLoadError.label(captions::catalogs()).as_bytes());
        w.app.borrow_mut().dismiss_reader();
        w.publish_body();
        assert_eq!(gtk_widget_get_mapped(panel), 0);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(label)), c"");
        g_object_unref(item);
        g_object_unref(popup);
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
