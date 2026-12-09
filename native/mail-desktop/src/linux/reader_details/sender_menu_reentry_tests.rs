//! Re-enter the real publication from GtkMenuShell::insert, after GTK has
//! parented the first proposed item but before the outer publisher returns.
use super::*;
use std::ffi::c_ulong;
use crate::linux::{drafts::mounted_sender_fixture, reader_back};

unsafe extern "C" {
    fn gtk_container_remove(container: Widget, child: Widget);
    fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn gtk_widget_get_tooltip_text(widget: Widget) -> *mut c_char;
    fn g_free(memory: Widget);
    fn g_object_weak_ref(object: Widget, notify: unsafe extern "C" fn(Widget, Widget), data: Widget);
    fn g_object_ref(object: Widget) -> Widget;
    fn g_signal_handler_disconnect(object: Widget, handler: c_ulong);
}

#[derive(Clone, Copy)]
enum Interrupt { Dismiss, Reopen, Replace }

struct Probe {
    window: Widget,
    next: Cell<Option<Interrupt>>,
    native_popup: Cell<bool>,
    finalized: Cell<u32>,
    held: Cell<Widget>,
}
unsafe extern "C" fn released(data: Widget, _: Widget) {
    let probe = &*data.cast::<Probe>();
    probe.finalized.set(probe.finalized.get() + 1);
}

unsafe extern "C" fn inserted(menu: Widget, item: Widget, _: i32, data: Widget) {
    let probe = &*data.cast::<Probe>();
    let Some(interrupt) = probe.next.take() else { return };
    let window = &*probe.window.cast::<Window>();
    let card = &window.details.sender_menu;
    g_object_weak_ref(item, released, data);
    if matches!(interrupt, Interrupt::Replace) { probe.held.set(g_object_ref(item)); }
    // Release GTK's container reference while the outer insert is still on
    // the stack. The publisher must hold its own reference through rollback.
    gtk_container_remove(menu, item);
    card.dismiss();
    if matches!(interrupt, Interrupt::Replace) { window.open_row(1); }
    if !matches!(interrupt, Interrupt::Dismiss) {
        // Re-enter the same native publisher, including the identical-key case.
        if probe.native_popup.get() { gtk_toggle_button_set_active(card.button, 1); }
        else { card.show_items(probe.window); }
    }
}

unsafe extern "C" fn collect(child: Widget, data: Widget) { (*data.cast::<Vec<Widget>>()).push(child); }

#[test]
#[ignore = "requires a private GTK display"]
fn nested_insert_retires_only_its_own_rows_and_never_retargets() {
    let fixture = crate::tests::Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::nested_insert_retires_only_its_own_rows_and_never_retargets"), &fixture) { return; }
    unsafe {
        let (root, window) = mounted_sender_fixture(&fixture);
        let card = &window.details.sender_menu;
        let owner = ptr::from_ref(&*window).cast_mut().cast();
        let probe = Probe { window: owner, next: Cell::new(None), native_popup: Cell::new(false), finalized: Cell::new(0), held: Cell::new(ptr::null_mut()) };
        // A new connection to the same fixture can produce both the same
        // key and the same native labels before the old card is repainted.
        card.show_items(owner);
        let items = card.offer.borrow().as_ref().unwrap().items.as_ref().unwrap().0;
        let first = window.app.borrow().drawn_reader_visit().unwrap();
        let mut reopened = App::open(&fixture.path());
        assert_eq!(reopened.begin_reader(first.key.id), Some(first.key));
        assert_ne!(reopened.drawn_reader_visit().unwrap(), first);
        assert_eq!(reopened.sender_address(first.key), Some("first@example.invalid"));
        for item in items {
            assert!(card.activation(&window.app.borrow(), item).is_some());
            assert!(card.activation(&reopened, item).is_none());
        }
        card.dismiss();
        let signal = g_signal_connect_data(card.menu, c"insert".as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(inserted as *const ()),
            ptr::from_ref(&probe).cast_mut().cast(), None, 0);
        for native in [false, true] {
            probe.native_popup.set(native);
            assert!(window.open_row(0));
            let original = window.app.borrow().reader_header_key().unwrap();
            for interrupt in [Interrupt::Dismiss, Interrupt::Reopen, Interrupt::Replace] {
                probe.finalized.set(0);
                probe.next.set(Some(interrupt));
                if native {
                    gtk_toggle_button_set_active(card.button, 1);
                    // An insert interrupted inside GtkMenu::show can precede the
                    // actual native popup window's map or keyboard/pointer grab.
                    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
                    while card.interrupted_map.get() {
                        assert!(std::time::Instant::now() < deadline, "GTK never finished the interrupted map");
                        if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
                            std::thread::sleep(std::time::Duration::from_millis(1));
                        }
                    }
                    assert_eq!(gtk_widget_get_mapped(card.menu) != 0, !matches!(interrupt, Interrupt::Dismiss));
                } else { card.show_items(owner); }
                assert!(probe.next.get().is_none());
                let mut visible: Vec<Widget> = Vec::new();
                gtk_container_foreach(card.menu, collect, ptr::from_mut(&mut visible).cast());
                let app = window.app.borrow();
                let bound_ref = card.offer.borrow();
                let bound = bound_ref.as_ref().unwrap();
                assert_eq!(Some(bound.visit.key), app.reader_header_key());
                let count = match interrupt { Interrupt::Dismiss => 0, Interrupt::Reopen => 3, Interrupt::Replace => 2 };
                assert_eq!(visible.len(), count);
                let admitted: Vec<_> = bound.items.iter().flat_map(|items| items.0.iter().copied())
                    .filter(|item| !item.is_null()).collect();
                assert_eq!(visible, admitted, "no orphan row or stale publication");
                if matches!(interrupt, Interrupt::Replace) {
                    assert_ne!(bound.visit.key, original);
                    assert_eq!(&*bound.address, "next@example.invalid");
                    let stale = probe.held.replace(ptr::null_mut());
                    assert!(!stale.is_null() && card.activation(&app, stale).is_none());
                    g_object_unref(stale);
                } else { assert_eq!(bound.visit.key, original); }
                assert_eq!(probe.finalized.get(), 1);
                drop(bound_ref);
                drop(app);
                card.dismiss();
            }
        }
        g_signal_handler_disconnect(card.menu, signal);
        card.dismiss();
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}


#[test]
#[ignore = "requires a private GTK display"]
fn reentrant_card_notify_does_not_restore_stale_accessible_name_tooltip_or_visibility() {
    let fixture = crate::tests::Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::reentrant_card_notify_does_not_restore_stale_accessible_name_tooltip_or_visibility"), &fixture) { return; }
    struct Rebind { window: Widget, next: Cell<Option<bool>> }
    unsafe extern "C" fn notify(_: Widget, _: Widget, data: Widget) {
        let rebind = &*data.cast::<Rebind>();
        let Some(active) = rebind.next.take() else { return; };
        let w = &*rebind.window.cast::<Window>();
        let visit = w.app.borrow().drawn_reader_visit().unwrap();
        w.details.sender_menu.bind(active.then_some((visit, SenderOffer { address: "current@example.invalid", name: Some("Current") })), "Current");
    }
    unsafe {
        let (root, w) = mounted_sender_fixture(&fixture);
        let card = &w.details.sender_menu;
        let visit = w.app.borrow().drawn_reader_visit().unwrap();
        let data = Rebind { window: ptr::from_ref(&*w).cast_mut().cast(), next: Cell::new(None) };
        let accessible = gtk_widget_get_accessible(card.button);
        for (widget, signal, next_active) in [
            (accessible, c"notify::accessible-name", true),
            (card.button, c"notify::tooltip-text", false),
            (card.chevron, c"notify::visible", true),
        ] {
            // Start passive so that the outer bind changes every property.
            card.bind(None, "");
            data.next.set(Some(next_active));
            let id = g_signal_connect_data(widget, signal.as_ptr(),
                std::mem::transmute::<*const (), unsafe extern "C" fn()>(notify as *const ()),
                ptr::from_ref(&data).cast_mut().cast(), None, 0);
            card.bind(Some((visit.clone(), SenderOffer { address: "stale@example.invalid", name: Some("Stale") })), "Stale");
            g_signal_handler_disconnect(widget, id);
            assert!(data.next.get().is_none());
            assert_eq!(gtk_widget_get_visible(card.button) != 0, next_active);
            assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)), if next_active { c"Current, current@example.invalid" } else { c"" });
            let tip = gtk_widget_get_tooltip_text(card.button);
            if next_active {
                assert!(!tip.is_null());
                assert_eq!(CStr::from_ptr(tip), c"current@example.invalid");
            } else { assert!(tip.is_null()); }
            g_free(tip.cast());
            assert_eq!(card.offer.borrow().as_ref().map(|o| o.address.as_ref()), next_active.then_some("current@example.invalid"));
        }
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
