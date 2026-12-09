//! The chooser and an inline body hit share one native copy menu and publication-bound offer.
use super::{Controls, Iter, Window};
use crate::linux::reader_link_hit;
use crate::{linux::{captions, gtk::*, AccountRef}, reader_link_copy::LinkCopyOffer, reader_navigation::ReaderVisit, App};
use std::{cell::{Cell, RefCell}, ffi::{c_char, c_ulong, CStr}, mem::MaybeUninit, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_tree_view_get_bin_window(tree: Widget) -> Widget;
    fn gtk_tree_view_get_path_at_pos(tree: Widget, x: i32, y: i32, path: *mut Widget, col: *mut Widget,
        cell_x: *mut i32, cell_y: *mut i32) -> i32;
    fn gtk_tree_view_get_column(tree: Widget, index: i32) -> Widget;
    fn gtk_tree_view_get_cell_area(tree: Widget, path: Widget, column: Widget, rect: *mut Allocation);
    fn gtk_tree_view_get_selection(tree: Widget) -> Widget;
    fn gtk_tree_selection_get_selected(selection: Widget, model: *mut Widget, iter: *mut Iter) -> i32;
    fn gtk_tree_model_get_path(model: Widget, iter: *const Iter) -> Widget;
    fn gtk_menu_new() -> Widget;
    fn gtk_menu_item_new_with_label(label: *const c_char) -> Widget;
    fn gtk_menu_shell_append(menu: Widget, item: Widget);
    fn gtk_menu_attach_to_widget(menu: Widget, attach: Widget, detach: Option<unsafe extern "C" fn(Widget, Widget)>);
    fn gtk_menu_popup_at_rect(menu: Widget, window: Widget, rect: *const Allocation, rect_anchor: i32, menu_anchor: i32, event: Widget);
    fn gtk_menu_popup_at_pointer(menu: Widget, event: Widget);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn gdk_event_get_coords(event: Widget, x: *mut f64, y: *mut f64) -> i32;
    pub(in crate::linux) fn gdk_event_triggers_context_menu(event: Widget) -> i32;
    fn g_object_ref_sink(object: Widget) -> Widget;
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_get_data(obj: Widget, key: *const c_char) -> Widget;
    fn g_object_set_data_full(obj: Widget, key: *const c_char, value: Widget, free: Option<unsafe extern "C" fn(Widget)>);
    fn g_signal_connect_object(obj: Widget, name: *const c_char, callback: unsafe extern "C" fn(Widget, Widget),
        other: Widget, flags: u32) -> c_ulong;
}

#[derive(Default)]
pub(super) struct Context {
    pub(super) scene: RefCell<Option<(ReaderVisit, u64)>>,
    pub(super) epoch: Cell<u64>,
}

const MENU: &CStr = c"mail-reader-link-context";
const OFFER: &CStr = c"mail-reader-link-copy";
#[derive(Clone, Copy)]
enum Origin { Row(usize), Pointer, Keyboard((i32, i32)) }

impl Origin {
    unsafe fn current(self, host: Widget) -> bool {
        match self {
            Self::Row(i) => selected_index(host) == Some(i),
            Self::Pointer => !reader_link_hit::has_selection(host),
            Self::Keyboard(range) => reader_link_hit::selection(host) == range,
        }
    }
}

struct Posted { owner: AccountRef, offer: Rc<LinkCopyOffer>, origin: Origin, text: bool }

unsafe extern "C" fn free_offer(p: Widget) { drop(Box::from_raw(p.cast::<Posted>())); }
unsafe extern "C" fn free_menu(menu: Widget) { gtk_widget_destroy(menu); super::g_object_unref(menu); }
pub(in crate::linux) unsafe fn clear_menu(host: Widget) { g_object_set_data_full(host, MENU.as_ptr(), ptr::null_mut(), None); }

impl Context {
    pub(super) unsafe fn reset(&self, tree: Widget) -> u64 {
        let epoch = self.epoch.get().wrapping_add(1);
        self.epoch.set(epoch);
        self.scene.take();
        clear_menu(tree);
        epoch
    }
}

pub(super) unsafe fn connect(c: &Controls, window: Widget) {
    super::connect(c.tree, c"button-press-event", pointer as *const (), window);
    super::connect(c.tree, c"popup-menu", keyboard as *const (), window);
    g_signal_connect_object(gtk_tree_view_get_selection(c.tree), c"changed".as_ptr(), selection_changed, c.tree, 0);
    g_signal_connect_object(c.popover, c"closed".as_ptr(), selection_changed, c.tree, 0);
}

unsafe extern "C" fn selection_changed(_: Widget, tree: Widget) { clear_menu(tree); }
unsafe extern "C" fn done(menu: Widget, tree: Widget) {
    if g_object_get_data(tree, MENU.as_ptr()) == menu { clear_menu(tree); }
}

unsafe fn selected_path(tree: Widget) -> Option<Widget> {
    let mut iter = MaybeUninit::<Iter>::uninit();
    let mut model = ptr::null_mut();
    if gtk_tree_selection_get_selected(gtk_tree_view_get_selection(tree), &mut model, iter.as_mut_ptr()) == 0 { return None; }
    let path = gtk_tree_model_get_path(model, iter.as_ptr());
    (!path.is_null()).then_some(path)
}

unsafe fn index(path: Widget) -> Option<usize> {
    let mut depth = 0;
    let indices = super::gtk_tree_path_get_indices_with_depth(path, &mut depth);
    if depth != 1 || indices.is_null() { return None; }
    usize::try_from(*indices).ok()
}

unsafe fn selected_index(tree: Widget) -> Option<usize> {
    let path = selected_path(tree)?;
    let row = index(path);
    super::gtk_tree_path_free(path);
    row
}

unsafe fn offered(w: &Window, path: Widget) -> Option<(usize, LinkCopyOffer)> {
    model_offer(w, path, App::offer_link_copy)
}

pub(super) unsafe fn model_offer(w: &Window, path: Widget, make: fn(&App, usize) -> Option<LinkCopyOffer>) -> Option<(usize, LinkCopyOffer)> {
    let c = &w.reader_links;
    if w.publishing.get() || gtk_widget_get_mapped(c.tree) == 0 || gtk_toggle_button_get_active(c.button) == 0 { return None; }
    let index = index(path)?;
    let app = w.app.try_borrow().ok()?;
    if c.copy.scene.borrow().as_ref()? != &app.drawn_link_scene()? { return None; }
    let offer = make(&app, index)?;
    let model = super::gtk_tree_view_get_model(c.tree);
    let mut iter = MaybeUninit::<Iter>::uninit();
    if super::gtk_tree_model_get_iter(model, iter.as_mut_ptr(), path) == 0 { return None; }
    let mut target = ptr::null_mut::<c_char>();
    super::gtk_tree_model_get(model, iter.as_ptr(), 1i32, &mut target as *mut *mut c_char, -1i32);
    if target.is_null() { return None; }
    let same = CStr::from_ptr(target).to_bytes() == offer.target.as_bytes();
    super::g_free(target.cast());
    same.then_some((index, offer))
}

unsafe fn payload(item: Widget, host: Widget) -> Option<String> {
    let menu = g_object_get_data(host, MENU.as_ptr());
    if menu.is_null() || gtk_widget_get_parent(item) != menu || gtk_widget_get_mapped(host) == 0 { return None; }
    let posted = g_object_get_data(item, OFFER.as_ptr()).cast::<Posted>().as_ref()?;
    if !posted.origin.current(host) { return None; }
    let owner = posted.owner.upgrade()?;
    let app = owner.try_borrow().ok()?;
    if posted.text { app.link_text_to_copy(&posted.offer).map(str::to_owned) }
    else { app.link_to_copy(&posted.offer).map(std::borrow::Cow::into_owned) }
}

unsafe extern "C" fn activate(item: Widget, host: Widget) {
    if let Some(url) = payload(item, host) { copy_text(host, &url); }
}

unsafe fn show(w: &Window, path: Widget, event: Widget) -> bool {
    let c = &w.reader_links;
    let Some((index, offer)) = offered(w, path) else { return false };
    let epoch = c.copy.epoch.get().wrapping_add(1);
    c.copy.epoch.set(epoch); // A newer request, even for this row, supersedes this staging.
    let can_post = || c.copy.epoch.get() == epoch && gtk_toggle_button_get_active(c.button) != 0
        && gtk_widget_get_mapped(c.tree) != 0 && selected_index(c.tree) == Some(index)
        && w.app.try_borrow().is_ok_and(|app| app.drawn_link_scene() == *c.copy.scene.borrow());
    clear_menu(c.tree);
    if !event.is_null() { super::gtk_tree_view_set_cursor(c.tree, path, ptr::null_mut(), 0); }
    post(w, c.tree, Origin::Row(index), offer, can_post, |menu| {
        if !event.is_null() { gtk_menu_popup_at_pointer(menu, event); } else {
            let mut area = MaybeUninit::uninit();
            gtk_tree_view_get_cell_area(c.tree, path, gtk_tree_view_get_column(c.tree, 0), area.as_mut_ptr());
            popup_at(menu, c.tree, gtk_tree_view_get_bin_window(c.tree), area.as_ptr());
        }
    })
}

unsafe fn popup_at(menu: Widget, host: Widget, window: Widget, rect: *const Allocation) {
    let trigger = gtk_get_current_event();
    let rtl = gtk_widget_get_direction(host) == 2;
    gtk_menu_popup_at_rect(menu, window, rect, if rtl { 9 } else { 7 }, if rtl { 3 } else { 1 }, trigger);
    if !trigger.is_null() { gdk_event_free(trigger); }
}

pub(in crate::linux) enum InlineOrigin {
    Pointer(Widget),
    Keyboard { range: (i32, i32), window: Widget, spot: Allocation },
}

pub(in crate::linux) unsafe fn show_inline(w: &Window, offer: LinkCopyOffer, at: InlineOrigin) -> bool {
    if !offer.has_copy_action() || !window_accepts_input(w.root(), Some(w.reader)) { return false; }
    let origin = match &at {
        InlineOrigin::Pointer(_) => Origin::Pointer,
        InlineOrigin::Keyboard { range, .. } => Origin::Keyboard(*range),
    };
    let Some(scene) = w.link_hit.scene.borrow().clone() else { return false };
    let epoch = w.link_hit.dismiss_menu(w.reader);
    let can_post = || w.link_hit.menu_epoch.get() == epoch && !w.publishing.get()
        && gtk_widget_get_mapped(w.reader) != 0 && origin.current(w.reader)
        && window_accepts_input(w.root(), Some(w.reader))
        && w.link_hit.scene.borrow().as_ref() == Some(&scene)
        && w.app.try_borrow().is_ok_and(|app| app.drawn_link_scene().as_ref() == Some(&scene));
    post(w, w.reader, origin, offer, can_post, |menu| match at {
        InlineOrigin::Pointer(event) => gtk_menu_popup_at_pointer(menu, event),
        InlineOrigin::Keyboard { window, spot, .. } => popup_at(menu, w.reader, window, &spot),
    })
}

unsafe fn post(w: &Window, host: Widget, origin: Origin, offer: LinkCopyOffer,
    can_post: impl Fn() -> bool, position: impl FnOnce(Widget)) -> bool {
    let available = || can_post() && g_object_get_data(host, MENU.as_ptr()).is_null();
    if !available() { return false; }
    let menu = g_object_ref_sink(gtk_menu_new());
    use crate::catalog::StockLabel::{CopyLinkAddress, CopyLinkEmail, CopyLinkText};
    let address = if offer.is_email() { CopyLinkEmail } else { CopyLinkAddress };
    let text = w.app.try_borrow().is_ok_and(|app| app.offers_link_text(offer.index()));
    let offer = Rc::new(offer);
    for (label, text_item) in [(Some(address), false), (text.then_some(CopyLinkText), true)] {
        let Some(label) = label else { continue };
        let item = g_object_ref_sink(gtk_menu_item_new_with_label(cstring(label.label(captions::catalogs())).as_ptr()));
        let posted = Posted { owner: Rc::downgrade(&w.app), offer: Rc::clone(&offer), origin, text: text_item };
        g_object_set_data_full(item, OFFER.as_ptr(), Box::into_raw(Box::new(posted)).cast(), Some(free_offer));
        g_signal_connect_object(item, c"activate".as_ptr(), activate, host, 0);
        gtk_widget_show_all(item);
        gtk_menu_shell_append(menu, item);
        super::g_object_unref(item);
    }
    g_signal_connect_object(menu, c"selection-done".as_ptr(), done, host, 0);
    if !available() {
        free_menu(menu);
        return false;
    }
    g_object_set_data_full(host, MENU.as_ptr(), g_object_ref(menu), Some(free_menu));
    gtk_menu_attach_to_widget(menu, host, None);
    if g_object_get_data(host, MENU.as_ptr()) == menu {
        if can_post() { position(menu); } else { clear_menu(host); }
    }
    super::g_object_unref(menu);
    true
}

unsafe extern "C" fn pointer(tree: Widget, event: Widget, data: Widget) -> i32 {
    if gdk_event_triggers_context_menu(event) == 0 || gdk_event_get_window(event) != gtk_tree_view_get_bin_window(tree) { return 0; }
    let (mut x, mut y) = (0., 0.);
    let mut path = ptr::null_mut();
    if gdk_event_get_coords(event, &mut x, &mut y) == 0 || !x.is_finite() || !y.is_finite()
        || gtk_tree_view_get_path_at_pos(tree, x as i32, y as i32, &mut path, ptr::null_mut(), ptr::null_mut(), ptr::null_mut()) == 0 {
        return 0;
    }
    let handled = show(&*data.cast::<Window>(), path, event);
    super::gtk_tree_path_free(path);
    i32::from(handled)
}

unsafe extern "C" fn keyboard(tree: Widget, data: Widget) -> i32 {
    if gtk_widget_has_focus(tree) == 0 { return 0; }
    let Some(path) = selected_path(tree) else { return 0; };
    let handled = show(&*data.cast::<Window>(), path, ptr::null_mut());
    super::gtk_tree_path_free(path);
    i32::from(handled)
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn chooser_copy_uses_the_second_destination_and_retires_posted_authority() {
    use crate::{linux::{async_reader::AsyncReader, reader_back, SinglePane}, reader_load::ReadResult, tests::Fixture};
    unsafe extern "C" {
        fn gtk_window_present(window: Widget);
        fn gtk_tree_path_new_from_indices(first: i32, ...) -> Widget;
        fn gtk_menu_shell_cancel(menu: Widget);
        fn gtk_menu_item_get_label(item: Widget) -> *const c_char;
        fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    }
    unsafe extern "C" fn find(child: Widget, data: Widget) {
        let (want_text, item) = &mut *data.cast::<(bool, Widget)>();
        if g_object_get_data(child, OFFER.as_ptr()).cast::<Posted>().as_ref().is_some_and(|p| p.text == *want_text) { *item = child; }
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::chooser_copy_uses_the_second_destination_and_retires_posted_authority"), &f) { return; }
    f.populate();
    f.exec(cr#"UPDATE message_parts SET mime_type='text/html',data=CAST(
        '<a href="https://example.invalid/first">Same</a> <a href="https://example.invalid/second?q=1&amp;x=2#s">Same</a> <a href="mailto:r%C3%A9ception%2Bdesk@example.invalid?bcc=private@example.invalid">Same</a>' AS BLOB) WHERE id=20"#);
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1000, 640);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let state = ptr::from_mut(&mut *w).cast();
        w.reader_links.connect(state);
        w.app.borrow_mut().select_message(10);
        w.single.set(SinglePane::Reader);
        w.present(root);
        gtk_window_present(root);
        crate::linux::first_launch_tests::resize(root, &w, 1000);
        let c = &w.reader_links;
        gtk_toggle_button_set_active(c.button, 1);
        while g_main_context_iteration(ptr::null_mut(), 0) != 0 {}
        let first = gtk_tree_path_new_from_indices(0, -1i32);
        let second = gtk_tree_path_new_from_indices(1, -1i32);
        let select = |path| super::gtk_tree_view_set_cursor(c.tree, path, ptr::null_mut(), 0);
        let email = gtk_tree_path_new_from_indices(2, -1i32);
        let popup = |path, label: crate::catalog::StockLabel| {
            select(path);
            gtk_widget_grab_focus(c.tree);
            // The native Menu key (like Shift+F10) opens the selection's context menu, not the URI.
            reader_back::emit_key(c.tree, 0xff67, 0);
            let menu = g_object_get_data(c.tree, MENU.as_ptr());
            assert!(!menu.is_null());
            let mut selected: (bool, Widget) = (matches!(label, crate::catalog::StockLabel::CopyLinkText), ptr::null_mut());
            gtk_container_foreach(menu, find, ptr::from_mut(&mut selected).cast());
            let item = selected.1;
            assert!(!item.is_null());
            assert_eq!(CStr::from_ptr(gtk_menu_item_get_label(item)).to_bytes(),
                label.label(captions::catalogs()).as_bytes());
            g_object_ref(item)
        };
        let address_item = popup(email, crate::catalog::StockLabel::CopyLinkEmail);
        assert_eq!(payload(address_item, c.tree).as_deref(), Some("réception+desk@example.invalid"));
        gtk_menu_shell_cancel(g_object_get_data(c.tree, MENU.as_ptr()));
        assert!(payload(address_item, c.tree).is_none());
        super::g_object_unref(address_item);
        let caption_item = popup(second, crate::catalog::StockLabel::CopyLinkText);
        assert_eq!(payload(caption_item, c.tree).as_deref(), Some("Same"));
        select(first);
        assert!(payload(caption_item, c.tree).is_none());
        super::g_object_unref(caption_item);
        const SECOND: &str = "https://example.invalid/second?q=1&x=2#s";
        let posted = popup(second, crate::catalog::StockLabel::CopyLinkAddress);
        assert_eq!(payload(posted, c.tree).as_deref(), Some(SECOND)); // no clipboard write or URI launch
        gtk_menu_shell_cancel(g_object_get_data(c.tree, MENU.as_ptr()));
        assert!(payload(posted, c.tree).is_none());
        super::g_object_unref(posted);
        let posted = popup(second, crate::catalog::StockLabel::CopyLinkAddress);
        select(first);
        assert!(payload(posted, c.tree).is_none());
        super::g_object_unref(posted);

        let posted = popup(second, crate::catalog::StockLabel::CopyLinkAddress);
        // Identical key, index, label and URL in a different accepted document.
        let mut app = w.app.borrow_mut();
        let request = app.reader_header_key().unwrap();
        let scene = mail_reader_document::ReaderDocument::from_html(
            "<a href='https://example.invalid/first'>Same</a> <a href='https://example.invalid/second?q=1&amp;x=2#s'>Same</a>");
        let result = ReadResult { request, source: app.source_file.clone(), scene: scene.map_err(String::from),
            reply: None, recipients: None, forward: None };
        assert!(app.finish_reader(result));
        drop(app);
        assert!(payload(posted, c.tree).is_none());
        assert!(offered(&w, second).is_none(), "an already mapped chooser cannot offer for the replacement");
        w.publish_body();
        assert!(g_object_get_data(c.tree, MENU.as_ptr()).is_null());
        super::g_object_unref(posted);
        super::gtk_tree_path_free(first);
        super::gtk_tree_path_free(second);
        super::gtk_tree_path_free(email);
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[path = "reader_body_copy_tests.rs"]
mod body_tests;
