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

// Use the real registration and writer. Only the existing service response is
// supplied here: no worker or IPC endpoint is started by these dispatch tests.
#[test]
fn choose_never_dispatches_a_withdrawn_registration_or_scans_its_replacement() {
    for replace_before_request in [true, false] {
        let f = Fixture::new();
        let profile = f.path();
        let source = profile.with_file_name("Maildir");
        for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
        std::fs::write(source.join("new/pending"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        let replacement = profile.with_extension("replacement");
        sync::configure_maildir(&replacement, &source).unwrap();
        let bytes = std::fs::read(&replacement).unwrap();
        let calls = Cell::new(0);
        let result = sync::refresh_selected(&profile, Some(&source), |chosen| {
            assert!(chosen.is_some());
            if replace_before_request { std::fs::rename(&replacement, &profile).unwrap(); }
            dispatch(&profile, chosen, None, |_| {
                calls.set(calls.get() + 1);
                assert!(!replace_before_request);
                // The service was absent. While determining that, the selected
                // file was replaced even though the stored Maildir path matches.
                std::fs::rename(&replacement, &profile).unwrap();
                Ok(None)
            })
        });
        let failure = result.expect_err("Choose must reject the replacement");
        assert!(!failure.maildir_registered); // Never reopen a replacement as this choice.
        assert_eq!(calls.get(), usize::from(!replace_before_request));
        assert_eq!(std::fs::read(&profile).unwrap(), bytes);
    }
}

#[test]
fn choose_only_scans_locally_when_no_worker_accepted() {
    let f = Fixture::new();
    let profile = f.path();
    let source = profile.with_file_name("Maildir");
    for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
    std::fs::write(source.join("new/pending"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
    for reply in [Ok(Some(sync::Outcome::NotConfigured)), Err(std::io::Error::other("reply lost")), Ok(None)] {
        let absent = matches!(&reply, Ok(None));
        let ambiguous = reply.is_err();
        let result = sync::refresh_selected(&profile, Some(&source), |chosen| {
            assert!(chosen.is_some());
            dispatch(&profile, chosen, None, |_| reply)
        });
        match result {
            Err(failure) => assert!(ambiguous && failure.maildir_registered && failure.message == "Mail refresh failed: reply lost"),
            Ok(sync::Outcome::NotConfigured) => assert!(!absent && !ambiguous),
            Ok(sync::Outcome::Synced { added: 1, updated: 0, removed: 0 }) => assert!(absent),
            _ => panic!("unexpected Choose outcome"),
        }
        let app = App::open(&profile);
        assert_eq!(app.maildir_first_scan_pending(), !absent);
        assert_eq!(app.messages.len(), usize::from(absent));
    }
}
