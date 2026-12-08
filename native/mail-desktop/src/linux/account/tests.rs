//! Exercise the actual native dialog signals and the normal account action.
use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back}, tests::Fixture, App};

unsafe extern "C" {
    fn g_object_ref(object: Widget) -> Widget;
    fn gtk_native_dialog_get_visible(dialog: Widget) -> i32;
    fn gtk_button_clicked(button: Widget);
    fn g_signal_emit_by_name(object: Widget, name: *const c_char, ...);
}

struct Interrupted {
    window: *mut Window,
    replacement: Cell<Widget>,
    first_hide: Cell<bool>,
}

// Hiding A during destroy is synchronous, before GTK retires its response handlers.
unsafe extern "C" fn hidden(dialog: Widget, _: Widget, data: Widget) {
    let p = &*data.cast::<Interrupted>();
    if gtk_native_dialog_get_visible(dialog) == 0 && p.first_hide.replace(false) {
        let account = &(*p.window).account;
        gtk_button_clicked(account.choose);
        p.replacement.set(account.dialog.get());
        g_signal_emit_by_name(dialog, c"response".as_ptr(), -3i32);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn retiring_picker_does_not_consume_a_newer_chooser_or_start_refresh() {
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::retiring_picker_does_not_consume_a_newer_chooser_or_start_refresh"), &fixture) { return; }
    unsafe {
        let profile = fixture.path();
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window);
        window.account.connect(data.cast());
        window.present(root);
        let account = &window.account;
        let before = window.app.borrow().status.clone();
        gtk_button_clicked(account.choose);
        let first = account.dialog.get();
        assert!(!first.is_null());
        g_object_ref(first);
        let probe = Interrupted { window: data, replacement: Cell::new(ptr::null_mut()), first_hide: Cell::new(true) };
        connect(first, c"notify::visible", hidden as *const (), ptr::from_ref(&probe).cast_mut().cast());
        g_signal_emit_by_name(first, c"response".as_ptr(), -6i32);
        let second = probe.replacement.get();
        assert!(!second.is_null() && first != second && gtk_native_dialog_get_visible(second) != 0);
        assert_eq!(account.dialog.get(), second);
        gtk_button_clicked(account.choose); // An already active modal keeps admission.
        assert_eq!(account.dialog.get(), second);
        g_object_ref(second);
        g_signal_emit_by_name(second, c"response".as_ptr(), -6i32); // GTK_RESPONSE_CANCEL
        assert!(account.dialog.get().is_null());
        assert_eq!(gtk_native_dialog_get_visible(second), 0);
        assert_eq!(gtk_window_get_focus(root), account.choose);
        assert!(!account.busy.get() && !profile.exists());
        assert_eq!(window.app.borrow().status, before);
        account.close();
        gtk_button_clicked(account.choose);
        assert!(account.dialog.get().is_null());
        g_object_unref(first);
        g_object_unref(second);
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
