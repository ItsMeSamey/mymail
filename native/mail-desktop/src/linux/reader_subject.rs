//! Reader actions on the subject's native context menu. GtkLabel still owns text selection and range Copy.
pub(super) mod viewport;
use super::{captions, gtk::*, AccountRef, Window};
use crate::{catalog::StockLabel, reader_navigation::ReaderVisit, App};
use std::{cell::RefCell, ffi::{c_char, c_ulong, CStr}, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_menu_get_type() -> usize;
    fn g_type_check_instance_is_a(instance: Widget, ty: usize) -> i32;
    fn gtk_stock_lookup(id: *const c_char, stock: *mut StockItem) -> i32;
    fn gtk_menu_item_get_use_underline(item: Widget) -> i32;
    fn gtk_menu_item_get_label(item: Widget) -> *const c_char;
    fn gtk_container_get_children(container: Widget) -> *mut ListNode;
    fn gtk_menu_item_new_with_label(label: *const c_char) -> Widget;
    fn gtk_menu_shell_prepend(menu: Widget, item: Widget);
    fn g_object_ref_sink(widget: Widget) -> Widget;
    fn g_object_unref(widget: Widget);
    fn gtk_widget_get_sensitive(widget: Widget) -> i32;
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
    fn g_object_set_data_full(object: Widget, key: *const c_char, value: Widget, drop: Option<unsafe extern "C" fn(Widget)>);
    fn g_signal_connect_object(object: Widget, signal: *const c_char, callback: unsafe extern "C" fn(Widget, Widget),
        target: Widget, flags: u32) -> c_ulong;
}

// GTK3's public GtkStockItem. GtkLabel's built-in Copy uses GTK's translated
// mnemonic, which need not be the same as the selected Mail catalog's caption.
#[repr(C)]
struct StockItem {
    id: *const c_char, label: *const c_char, modifiers: u32, key: u32, domain: *const c_char,
}

unsafe fn disabled_native_copy(menu: Widget) -> Option<Widget> {
    let mut stock = std::mem::MaybeUninit::uninit();
    if gtk_stock_lookup(c"gtk-copy".as_ptr(), stock.as_mut_ptr()) == 0 { return None; }
    let label = stock.assume_init().label;
    if label.is_null() { return None; }
    let children = gtk_container_get_children(menu);
    let mut node = children;
    let mut matched = None;
    while !node.is_null() {
        let child = (*node).data;
        node = (*node).next;
        if gtk_widget_get_sensitive(child) != 0 || gtk_menu_item_get_use_underline(child) == 0 { continue; }
        let child_label = gtk_menu_item_get_label(child);
        if !child_label.is_null() && CStr::from_ptr(child_label) == CStr::from_ptr(label) {
            if matched.is_some() { matched = None; break; } // Ambiguous extension: leave both intact.
            matched = Some(child);
        }
    }
    g_list_free(children);
    matched
}

unsafe fn whole_heading(label: Widget) -> bool {
    gtk_widget_get_mapped(label) != 0 && gtk_widget_is_sensitive(label) != 0
        && gtk_label_get_selection_bounds(label, ptr::null_mut(), ptr::null_mut()) == 0
}

unsafe fn text(app: &App, visit: &ReaderVisit, label: Widget, no_subject: &str) -> Option<String> {
    if !whole_heading(label) { return None; }
    let subject = app.reader_subject_for_copy(visit, no_subject)?;
    (CStr::from_ptr(gtk_label_get_text(label)).to_bytes() == subject.as_bytes()).then_some(subject)
}

pub(super) unsafe fn keyboard_text(w: &Window, label: Widget) -> Option<String> {
    if w.publishing.get() || label != w.title { return None; }
    let app = w.app.try_borrow().ok()?;
    text(&app, &app.drawn_reader_visit()?, label, captions::no_subject())
}

struct Offer { app: AccountRef, visit: ReaderVisit, presented: String, menu: Widget }
const OFFER: &CStr = c"mail-reader-copy-subject";

unsafe extern "C" fn release(data: Widget) { drop(Box::from_raw(data.cast::<Offer>())); }
unsafe extern "C" fn retire(_: Widget, item: Widget) {
    // GTK unmaps its menu before activation, but selection-done follows activation or cancellation.
    g_object_set_data_full(item, OFFER.as_ptr(), ptr::null_mut(), None);
}

unsafe fn menu_text(item: Widget, label: Widget, no_subject: &str) -> Option<String> {
    let offer = g_object_get_data(item, OFFER.as_ptr()).cast::<Offer>().as_ref()?;
    if gtk_widget_get_parent(item) != offer.menu || gtk_widget_get_mapped(label) == 0
        || !window_accepts_input(gtk_widget_get_toplevel(label), Some(offer.menu)) { return None; }
    let owner = offer.app.upgrade()?;
    let app = owner.try_borrow().ok()?;
    text(&app, &offer.visit, label, no_subject).filter(|s| s == &offer.presented)
}

unsafe extern "C" fn activate(item: Widget, label: Widget) {
    if let Some(value) = menu_text(item, label, captions::no_subject()) { copy_text(label, &value); }
}

// A native menu item may outlive the popup which offered it. Tie the command
// both to that menu's lifetime and to the actual reader file and visit.
struct Headers {
    app: AccountRef, visit: ReaderVisit, menu: Widget, mode: Rc<RefCell<Option<ReaderVisit>>>,
}
const HEADERS: &CStr = c"mail-reader-view-headers";
unsafe extern "C" fn free_headers(data: Widget) { drop(Box::from_raw(data.cast::<Headers>())); }
unsafe extern "C" fn retire_headers(_: Widget, item: Widget) {
    g_object_set_data_full(item, HEADERS.as_ptr(), ptr::null_mut(), None);
}
unsafe extern "C" fn show_headers(item: Widget, button: Widget) {
    let Some(offer) = g_object_get_data(item, HEADERS.as_ptr()).cast::<Headers>().as_ref() else { return };
    if gtk_widget_get_parent(item) != offer.menu || gtk_widget_get_mapped(button) == 0
        || gtk_widget_is_sensitive(button) == 0 || gtk_toggle_button_get_active(button) != 0
        || !window_accepts_input(gtk_widget_get_toplevel(button), Some(offer.menu)) { return; }
    let Some(app) = offer.app.upgrade() else { return };
    if !app.try_borrow().is_ok_and(|a| a.drawn_reader_visit().as_ref() == Some(&offer.visit)) { return; }
    let mode = offer.mode.clone();
    let visit = offer.visit.clone();
    mode.replace(Some(visit.clone()));
    // GtkMenuShell deactivates before invoking the chosen item. Let the normal
    // GtkMenuButton own opening, grabs, Escape and focus return.
    gtk_toggle_button_set_active(button, 1);
    if gtk_toggle_button_get_active(button) == 0 && mode.borrow().as_ref() == Some(&visit) { mode.take(); }
}

pub(super) unsafe extern "C" fn populate(label: Widget, menu: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    if w.publishing.get() || label != w.title || gtk_widget_get_mapped(label) == 0
        || gtk_widget_is_sensitive(label) == 0 || g_type_check_instance_is_a(menu, gtk_menu_get_type()) == 0 { return; }
    let Some((visit, presented)) = w.app.try_borrow().ok().and_then(|app| {
        let visit = app.drawn_reader_visit()?;
        let presented = text(&app, &visit, label, captions::no_subject());
        Some((visit, presented))
    }) else { return };
    let Some((button, mode)) = w.details.header_action(&visit) else { return };
    let headers = g_object_ref_sink(gtk_menu_item_new_with_label(
        cstring(StockLabel::ShowHeaders.label(captions::catalogs())).as_ptr()));
    let offered = Headers { app: Rc::downgrade(&w.app), visit: visit.clone(), menu, mode };
    g_object_set_data_full(headers, HEADERS.as_ptr(), Box::into_raw(Box::new(offered)).cast(), Some(free_headers));
    g_signal_connect_object(headers, c"activate".as_ptr(), show_headers, button, 0);
    g_signal_connect_object(menu, c"selection-done".as_ptr(), retire_headers, headers, 0);
    g_signal_connect_object(menu, c"destroy".as_ptr(), retire_headers, headers, 0);
    gtk_widget_show_all(headers);
    if !g_object_get_data(headers, HEADERS.as_ptr()).is_null() { gtk_menu_shell_prepend(menu, headers); }
    let still_open = !g_object_get_data(headers, HEADERS.as_ptr()).is_null();
    g_object_unref(headers);
    let Some(presented) = presented.filter(|_| still_open) else { return }; // Range Copy is native.
    let name = cstring(StockLabel::CopyAction.label(captions::catalogs()));
    let item = g_object_ref_sink(gtk_menu_item_new_with_label(name.as_ptr()));
    let offer = Box::new(Offer { app: Rc::downgrade(&w.app), visit, presented, menu });
    g_object_set_data_full(item, OFFER.as_ptr(), Box::into_raw(offer).cast(), Some(release));
    // Neither the retained item nor its AT accessible keeps the heading/window alive.
    g_signal_connect_object(item, c"activate".as_ptr(), activate, label, 0);
    g_signal_connect_object(menu, c"selection-done".as_ptr(), retire, item, 0);
    g_signal_connect_object(menu, c"destroy".as_ptr(), retire, item, 0);
    // Only replace GTK's known, disabled Copy. Leave all other commands
    // (including disabled items provided by other populate-popup handlers) alone.
    if let Some(builtin) = disabled_native_copy(menu) {
        g_object_ref_sink(builtin); // A notify handler may retire this popup during either setter.
        gtk_widget_set_no_show_all(builtin, 1);
        gtk_widget_set_visible(builtin, 0);
        g_object_unref(builtin);
    }
    gtk_widget_show_all(item);
    if !g_object_get_data(item, OFFER.as_ptr()).is_null() { gtk_menu_shell_prepend(menu, item); }
    g_object_unref(item);
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn whole_copy_uses_the_painted_visit_and_leaves_range_copy_to_gtk() {
    use super::{async_reader::AsyncReader, reader_back};
    use crate::tests::Fixture;
    use std::cell::Cell;
    unsafe extern "C" {
        fn g_signal_emit_by_name(obj: Widget, signal: *const c_char, ...);
        fn g_object_ref(obj: Widget) -> Widget;
        fn gtk_menu_shell_cancel(menu: Widget);
        fn gtk_widget_get_visible(widget: Widget) -> i32;
        fn atk_object_get_role(obj: Widget) -> i32;
        fn atk_role_for_name(name: *const c_char) -> i32;
    }
    unsafe extern "C" fn extension(_: Widget, menu: Widget, data: Widget) {
        let item = gtk_menu_item_new_with_label(c"Fixture extension".as_ptr());
        gtk_widget_set_sensitive(item, 0);
        gtk_widget_show_all(item);
        gtk_menu_shell_prepend(menu, item);
        (*data.cast::<Cell<Widget>>()).set(item);
    }
    unsafe extern "C" fn popup(_: Widget, menu: Widget, data: Widget) {
        (*data.cast::<Cell<Widget>>()).set(g_object_ref(menu));
    }
    unsafe extern "C" fn find(item: Widget, data: Widget) {
        if !g_object_get_data(item, OFFER.as_ptr()).is_null() { *data.cast::<Widget>() = item; }
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::whole_copy_uses_the_painted_visit_and_leaves_range_copy_to_gtk"), &f) { return; }
    f.populate();
    f.exec(c"UPDATE messages SET subject='Café ☕ 雪' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(12,1,'',0,0,0)");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1000, 600);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        let added: Cell<Widget> = Cell::new(ptr::null_mut());
        connect(w.title, c"populate-popup", extension as *const (), ptr::from_ref(&added).cast_mut().cast());
        reader_back::connect(root, data);
        let captured = Cell::new(ptr::null_mut());
        connect(w.title, c"populate-popup", popup as *const (), ptr::from_ref(&captured).cast_mut().cast());
        w.present(root);
        assert!(w.open_row(0));
        let title = w.title;
        gtk_widget_grab_focus(title);
        let open = |source: Widget| {
            let mut handled = 0i32;
            g_signal_emit_by_name(source, c"popup-menu".as_ptr(), &mut handled);
            let menu = captured.take();
            assert!(handled != 0 && !menu.is_null());
            assert!(!added.get().is_null() && gtk_widget_get_visible(added.get()) != 0);
            assert_eq!(gtk_widget_get_sensitive(added.get()), 0, "extension keeps its own availability");
            let mut item: Widget = ptr::null_mut();
            gtk_container_foreach(menu, find, ptr::from_mut(&mut item).cast());
            (menu, item)
        };
        let expected = "Café ☕ 雪";
        assert_eq!(atk_object_get_role(gtk_widget_get_accessible(title)), atk_role_for_name(c"heading".as_ptr()));
        gtk_label_select_region(title, 1, 4);
        assert!(keyboard_text(&w, title).is_none());
        let (menu, custom) = open(title);
        assert!(custom.is_null(), "range Copy stays native");
        gtk_menu_shell_cancel(menu);
        g_object_unref(menu);
        let (mut start, mut end) = (0, 0);
        assert_ne!(gtk_label_get_selection_bounds(title, &mut start, &mut end), 0);
        assert_eq!((start, end), (1, 4));
        // The scroll pane's keyboard menu must be the very same heading menu:
        // range Copy stays native and opening it must not reselect the whole title.
        unsafe extern "C" {
            fn gtk_window_present(window: Widget);
            fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        }
        gtk_window_present(root);
        gtk_widget_grab_focus(w.subject_scroll);
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(2);
        while gtk_widget_has_focus(w.subject_scroll) == 0 {
            assert!(std::time::Instant::now() < deadline, "scroll pane never received focus");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
        }
        gtk_label_select_region(title, 1, 4);
        let (menu, custom) = open(w.subject_scroll);
        assert!(custom.is_null());
        gtk_menu_shell_cancel(menu);
        g_object_unref(menu);
        assert_ne!(gtk_label_get_selection_bounds(title, &mut start, &mut end), 0);
        assert_eq!((start, end), (1, 4));
        gtk_widget_grab_focus(title);

        gtk_label_select_region(title, 2, 2);
        assert_eq!(keyboard_text(&w, title).as_deref(), Some(expected));
        let (menu, item) = open(title);
        assert!(!item.is_null());
        if let Some(builtin) = disabled_native_copy(menu) { assert_eq!(gtk_widget_get_visible(builtin), 0); }
        g_object_ref(item);
        assert_eq!(CStr::from_ptr(gtk_menu_item_get_label(item)).to_bytes(),
            StockLabel::CopyAction.label(captions::catalogs()).as_bytes());
        assert_eq!(menu_text(item, title, captions::no_subject()).as_deref(), Some(expected)); // payload, no OS clipboard access
        gtk_menu_shell_cancel(menu);
        assert!(menu_text(item, title, captions::no_subject()).is_none(), "Escape retired the old action");
        g_object_unref(item);
        g_object_unref(menu);

        let (menu, posted) = open(title);
        assert!(!posted.is_null());
        g_object_ref(posted);
        // Same row and caption re-opened; the old menu can't copy for the new visit.
        assert!(w.open_row(0));
        assert!(menu_text(posted, title, captions::no_subject()).is_none());
        gtk_menu_shell_cancel(menu);
        g_object_unref(posted);
        g_object_unref(menu);
        assert_eq!(keyboard_text(&w, title).as_deref(), Some(expected));
        gtk_label_set_text(title, c"Old painted title".as_ptr());
        assert!(keyboard_text(&w, title).is_none());
        let (menu, unavailable) = open(title);
        assert!(unavailable.is_null(), "no full-copy item for stale initial paint");
        gtk_menu_shell_cancel(menu);
        g_object_unref(menu);
        w.publish_body();
        assert_eq!(keyboard_text(&w, title).as_deref(), Some(expected));

        let blank = w.app.borrow().messages.iter().position(|m| m.0 == 12).unwrap();
        assert!(w.open_row(blank));
        let (menu, posted) = open(title);
        assert!(!posted.is_null());
        g_object_ref(posted);
        assert_eq!(menu_text(posted, title, captions::no_subject()).as_deref(), Some(captions::no_subject()));
        let alternate = c"Different no-subject caption";
        let alternate_text = alternate.to_str().unwrap();
        gtk_label_set_text(title, alternate.as_ptr());
        // Both the unchanged visit and its painted heading now agree with the
        // new locale caption, but that is not the string this popup offered.
        {
            let app = w.app.borrow();
            assert_eq!(text(&app, &app.drawn_reader_visit().unwrap(), title, alternate_text).as_deref(),
                Some(alternate_text));
        }
        assert!(menu_text(posted, title, alternate_text).is_none());
        gtk_menu_shell_cancel(menu);
        g_object_unref(posted);
        g_object_unref(menu);
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { super::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
mod headers_tests;
