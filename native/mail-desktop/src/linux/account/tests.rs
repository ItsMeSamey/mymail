//! Exercise the actual native dialog signals and the normal account action.
use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back}, tests::Fixture, App};
use std::time::{Duration, Instant};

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

unsafe extern "C" {
    fn gtk_file_chooser_set_filename(chooser: Widget, name: *const c_char) -> i32;
    fn gtk_file_chooser_get_action(chooser: Widget) -> i32;
    fn gtk_dialog_get_widget_for_response(dialog: Widget, id: i32) -> Widget;
    fn gtk_native_dialog_get_title(dialog: Widget) -> *const c_char;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn g_main_context_iteration(context: Widget, block: i32) -> i32;
}
unsafe fn until(mut ready: impl FnMut() -> bool) {
    let end = Instant::now() + Duration::from_secs(8);
    while !ready() {
        assert!(Instant::now() < end, "GTK did not publish the expected selection");
        if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
    }
}
unsafe fn pick(s: &Window, path: &Path, response: i32, republish: bool) {
    pick_from(s, s.account.open, path, response, || if republish { s.refresh_loaded(); });
}
unsafe fn pick_from(s: &Window, action: Widget, path: &Path, response: i32, before_response: impl FnOnce()) {
    gtk_widget_grab_focus(action);
    gtk_button_clicked(action);
    assert!(!s.account.dialog.get().is_null());
    until(|| !mapped_modal(s.account.root).is_null());
    let dialog = mapped_modal(s.account.root);
    assert_eq!(gtk_file_chooser_get_action(dialog), 0); // OPEN, not SELECT_FOLDER.
    let filename = std::ffi::CString::new(path.as_os_str().as_bytes()).unwrap();
    assert_ne!(gtk_file_chooser_set_filename(dialog, filename.as_ptr()), 0);
    let button = gtk_dialog_get_widget_for_response(dialog, response);
    let accept = gtk_dialog_get_widget_for_response(dialog, -3);
    assert!(!button.is_null() && !accept.is_null());
    until(|| {
        let file = gtk_file_chooser_get_filename(dialog);
        let selected = !file.is_null() && CStr::from_ptr(file) == filename.as_c_str();
        g_free(file.cast());
        selected && gtk_widget_get_mapped(button) != 0 && gtk_widget_is_sensitive(accept) != 0
    });
    let expected = if action == s.account.switch { crate::catalog::StockLabel::ChooseAccount.label(catalogs()) }
        else { crate::catalog::OPEN_ACCOUNT_FILE };
    assert_eq!(CStr::from_ptr(gtk_native_dialog_get_title(s.account.dialog.get())).to_bytes(), expected.as_bytes());
    before_response();
    gtk_button_clicked(button); // The native chooser issues its own response.
    until(|| s.account.dialog.get().is_null());
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn welcome_opens_only_the_accepted_file_and_reads_it_in_the_same_window() {
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::welcome_opens_only_the_accepted_file_and_reads_it_in_the_same_window"), &startup) { return; }
    let selected = Fixture::new();
    selected.populate();
    let source = selected.path();
    let bytes = std::fs::read(&source).unwrap();
    let bad_file = startup.path().with_extension("not-mail");
    std::fs::write(&bad_file, b"not a database").unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1000, 620);
        let mut s = Box::new(Window::new(App::open(&startup.path()), root, AsyncReader::new(&startup.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        connect(s.column, c"size-allocate", crate::linux::allocated as *const (), data);
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        let open = s.account.open;
        let account = std::rc::Rc::downgrade(&s.app);
        let initial = s.app.borrow().status.clone();
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(open))).to_bytes(), crate::catalog::OPEN_ACCOUNT_FILE.as_bytes());
        assert_ne!(gtk_widget_get_mapped(open), 0);
        pick(&s, &source, -6, false); // A selected filename must not survive Cancel.
        assert_eq!(s.app.borrow().status, initial);
        assert!(s.app.borrow().profile_missing && !startup.path().exists());
        assert_eq!(gtk_window_get_focus(root), open);
        pick(&s, &source, -3, true); // Another missing publication invalidates the old offer.
        assert!(s.app.borrow().profile_missing && s.app.borrow().status == initial);
        pick(&s, &bad_file, -3, false);
        assert_eq!(super::super::action_profile(&account), Some(startup.path()));
        assert!(s.app.borrow().profile_missing && s.app.borrow().status != initial);
        assert_eq!(gtk_window_get_focus(root), open);
        assert_ne!(gtk_widget_get_mapped(open), 0);
        pick(&s, &source, -3, false);
        assert_eq!(super::super::action_profile(&account).as_deref(), Some(source.as_path()));
        assert_eq!(gtk_widget_get_toplevel(s.feed), root);
        assert_eq!(gtk_widget_get_mapped(open), 0);
        assert_eq!(gtk_widget_is_sensitive(open), 0);
        let row = gtk_list_box_get_row_at_index(s.feed, 0);
        assert!(!row.is_null() && gtk_window_get_focus(root) == row);
        assert!(s.app.borrow().message_id.is_none());
        gtk_button_clicked(open); // A directly emitted stale click cannot switch accounts.
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        assert_eq!(s.app.borrow().messages[0].1, "Fixture subject");
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        assert_eq!(std::fs::read(&source).unwrap(), bytes);
        assert!(!startup.path().exists());
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn active_settings_switch_retires_the_reader_only_for_a_different_accepted_local_account() {
    use crate::linux::{drafts, service_ui::open_settings_without_service};
    let a = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::active_settings_switch_retires_the_reader_only_for_a_different_accepted_local_account"), &a) { return; }
    let b = Fixture::new();
    a.populate(); b.populate();
    b.exec(c"UPDATE messages SET subject='B subject' WHERE id=10;
        UPDATE message_parts SET data=CAST('Only the second account.' AS BLOB) WHERE id=20;");
    let alias = a.path().with_extension("alias");
    std::fs::hard_link(a.path(), &alias).unwrap();
    let bad = b.path().with_extension("invalid");
    std::fs::write(&bad, b"not an account").unwrap();
    let before = [std::fs::read(a.path()).unwrap(), std::fs::read(b.path()).unwrap()];
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 640);
        let mut s = Box::new(Window::new(App::open(&a.path()), root, AsyncReader::new(&a.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        connect(s.column, c"size-allocate", crate::linux::allocated as *const (), data);
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        crate::linux::first_launch_tests::resize(root, &s, 1100);
        let switch = s.account.switch;
        let field = || {
            if gtk_widget_get_mapped(switch) == 0 { open_settings_without_service(&s); }
            until(|| gtk_widget_get_mapped(switch) != 0);
        };
        assert_eq!(gtk_widget_get_mapped(s.account.open), 0);
        gtk_button_clicked(s.account.open);
        gtk_button_clicked(switch); // the closed Settings menu offers nothing
        assert!(s.account.dialog.get().is_null());
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        let key = s.app.borrow().reader_header_key().unwrap();
        field();
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(switch))).to_bytes(),
            crate::catalog::StockLabel::ChooseAccount.label(catalogs()).as_bytes());
        s.account.begin(false);
        gtk_button_clicked(switch);
        assert!(s.account.dialog.get().is_null());
        s.account.finish();
        assert!(drafts::open_editor(&s.drafts, None));
        gtk_button_clicked(switch);
        assert!(s.account.dialog.get().is_null() && s.drafts.has_live_editor());
        s.drafts.close();
        for (path, response) in [(&b.path(), -6), (&alias, -3), (&bad, -3)] {
            field();
            pick_from(&s, switch, path, response, || {});
            assert_ne!(gtk_widget_get_mapped(switch), 0);
            assert_eq!(gtk_window_get_focus(root), switch);
            assert_eq!(s.app.borrow().profile, a.path());
            assert_eq!(s.app.borrow().reader_header_key(), Some(key));
            assert_eq!(s.app.borrow().body_text(), "Fixture body.");
        }
        assert!(!s.app.borrow().status.is_empty()); // refusal leaves an actionable A
        field();
        pick_from(&s, switch, &b.path(), -3, || { s.refresh_loaded(); });
        assert_eq!(s.app.borrow().profile, a.path()); // A was republished while chooser was open
        until(|| s.app.borrow().reader_header_key().is_some());
        field();
        pick_from(&s, switch, &b.path(), -3, || {});
        assert_eq!(s.app.borrow().profile, b.path());
        assert!(s.app.borrow().message_id.is_none() && s.app.borrow().body_text().is_empty());
        assert_eq!(s.app.borrow().messages[0].1, "B subject"); // same folder/message IDs as A
        assert_eq!(gtk_widget_get_toplevel(s.feed), root);
        assert_eq!(gtk_widget_get_mapped(switch), 0);
        assert_eq!(gtk_window_get_focus(root), gtk_list_box_get_row_at_index(s.feed, 0));
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Only the second account.");
        assert_eq!([std::fs::read(a.path()).unwrap(), std::fs::read(b.path()).unwrap()], before);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn occupied_unopened_startup_recovers_without_offering_or_writing_a_maildir() {
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::occupied_unopened_startup_recovers_without_offering_or_writing_a_maildir"), &startup) { return; }
    std::fs::write(startup.path(), b"Retain this occupied, unreadable mail account.").unwrap();
    assert_occupied_recovery(&startup, None);
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn readable_folders_but_failed_first_page_preserve_the_initial_file_choice() {
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::readable_folders_but_failed_first_page_preserve_the_initial_file_choice"), &startup) { return; }
    startup.populate();
    startup.exec(c"ALTER TABLE messages RENAME COLUMN subject TO incompatible_subject");
    let page_error = {
        let store = crate::store::Store::open(&startup.path()).unwrap();
        assert!(store.folders().unwrap().iter().any(|(id, _)| *id == 1));
        store.messages(1).unwrap_err()
    };
    assert_occupied_recovery(&startup, Some(&page_error));
}

fn assert_occupied_recovery(startup: &Fixture, expected: Option<&str>) {
    use crate::linux::first_launch_tests::{assert_refresh_offered, described_by_status, resize};
    let broken = startup.path();
    let original = std::fs::read(&broken).unwrap();
    let wrong = broken.with_extension("other-data");
    std::fs::write(&wrong, b"Not an account").unwrap();
    let valid = Fixture::new();
    valid.populate();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 320, 580);
        let mut s = Box::new(Window::new(App::open(&broken), root, AsyncReader::new(&broken).unwrap()));
        let diagnostic = s.app.borrow().status.clone();
        assert!(!diagnostic.is_empty());
        if let Some(error) = expected { assert_eq!(diagnostic.text(&[]), error); }
        assert!(!s.app.borrow().profile_missing && s.app.borrow().can_choose_initial_account());
        assert!(s.app.borrow().folders.is_empty() && s.app.borrow().messages.is_empty());
        let data = ptr::from_mut(&mut *s).cast();
        connect(s.column, c"size-allocate", crate::linux::allocated as *const (), data);
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        let open = s.account.open;
        let accessible = gtk_widget_get_accessible(open);
        for width in [320, 1100] {
            resize(root, &s, width);
            assert_eq!(CStr::from_ptr(gtk_label_get_text(s.status)).to_bytes(), diagnostic.text(&[]).as_bytes());
            assert_ne!(gtk_widget_get_mapped(s.status), 0);
            assert_refresh_offered(open, true);
            assert_refresh_offered(s.account.choose, false);
            assert_refresh_offered(s.account.refresh, false);
            assert!(described_by_status(&s, open) && !described_by_status(&s, s.account.choose));
            assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)).to_bytes(), crate::catalog::OPEN_ACCOUNT_FILE.as_bytes());
            assert_eq!(gtk_widget_get_mapped(s.shell.root()), 0);
            for hidden in [s.account.choose, s.account.refresh, s.reader] {
                gtk_widget_grab_focus(hidden);
                assert_eq!(gtk_window_get_focus(root), open);
            }
        }
        gtk_button_clicked(s.account.refresh); // Hidden actions cannot admit a job for the partial account.
        gtk_button_clicked(s.account.choose);
        start(&s, Some(broken.with_extension("Maildir")));
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        assert_eq!(s.app.borrow().status, diagnostic);
        pick(&s, &wrong, -3, false);
        let failure = s.app.borrow().status.clone();
        // A refused Open reports the chosen file's problem, not the original
        // startup diagnostic. Cancel below must leave that current report alone.
        assert_eq!(failure.text(&[]), crate::store::NOT_LOCAL_ACCOUNT);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(s.status)).to_bytes(), crate::store::NOT_LOCAL_ACCOUNT.as_bytes());
        assert!(s.app.borrow().can_choose_initial_account());
        assert_eq!(s.app.borrow().profile, broken);
        assert_refresh_offered(open, true);
        assert_eq!(gtk_window_get_focus(root), open);
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        pick(&s, &valid.path(), -6, false);
        assert_eq!(s.app.borrow().status, failure);
        assert_eq!(gtk_window_get_focus(root), open);
        assert_eq!(std::fs::read(&broken).unwrap(), original);
        pick(&s, &valid.path(), -3, false);
        assert!(!s.app.borrow().can_choose_initial_account());
        assert_eq!(s.app.borrow().profile, valid.path());
        assert_eq!(s.app.borrow().folder_id, Some(1));
        assert_eq!(s.app.borrow().messages[0].0, 10);
        assert!(s.app.borrow().message_id.is_none() && !s.account.busy.get());
        assert_eq!(gtk_widget_get_toplevel(s.feed), root);
        assert_refresh_offered(open, false);
        assert!(!described_by_status(&s, open));
        assert_ne!(gtk_widget_get_mapped(s.shell.root()), 0);
        assert_eq!(gtk_window_get_focus(root), gtk_list_box_get_row_at_index(s.feed, 0));
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        assert_eq!(std::fs::read(&broken).unwrap(), original);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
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
