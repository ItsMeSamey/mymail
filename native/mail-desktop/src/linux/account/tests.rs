//! Exercise the actual native dialog signals and the normal account action.
use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back}, tests::Fixture, App};
use std::time::{Duration, Instant};

unsafe extern "C" {
    fn g_object_ref(object: Widget) -> Widget;
    fn gtk_native_dialog_get_visible(dialog: Widget) -> i32;
    fn gtk_button_clicked(button: Widget);
    fn gtk_window_mnemonic_activate(window: Widget, key: u32, modifiers: u32) -> i32;
    fn g_signal_emit_by_name(object: Widget, name: *const c_char, ...);
}

// Retain GTK/ATK's actual objects as a delayed native activation or an
// accessibility client can. Prove the old host handlers are disconnected
// before delivering any late input; the negative case never needs a worker.
struct ToolbarOffer([(Widget, Widget, i32); 2]);
impl ToolbarOffer {
    unsafe fn position(bar: Widget, w: Widget) -> i32 {
        unsafe extern "C" { fn gtk_container_child_get(parent: Widget, child: Widget, name: *const c_char, ...); }
        let mut position: i32 = -1;
        gtk_container_child_get(bar, w, c"position".as_ptr(), &mut position as *mut i32, ptr::null::<c_char>());
        assert!(position >= 0);
        position
    }
    unsafe fn retain(s: &Window) -> Self {
        Self([s.account.choose(), s.account.refresh()].map(|w|
            (g_object_ref(w), g_object_ref(gtk_widget_get_accessible(w)), Self::position(s.account.bar,w))))
    }
    unsafe fn assert_bound(&self, s: &Window, choose_changed: bool, refresh_changed: bool) {
        unsafe extern "C" {
            fn g_signal_handler_find(widget: Widget, mask: u32, signal: u32, detail: u32,
                closure: Widget, callback: Widget, data: Widget) -> std::ffi::c_ulong;
            fn atk_action_do_action(action: Widget, index: i32) -> i32;
        }
        let before = s.app.borrow().status.clone();
        for (((old, ax, position), live), changed) in self.0.into_iter().zip([s.account.choose(), s.account.refresh()])
            .zip([choose_changed, refresh_changed]) {
            assert_eq!(Self::position(s.account.bar, live), position);
            assert_eq!(old != live, changed);
            assert_eq!(gtk_widget_get_accessible(live) != ax, changed);
            let listener = g_signal_handler_find(old, 1 << 4, 0, 0, ptr::null_mut(),
                ptr::null_mut(), ptr::from_ref(s).cast_mut().cast());
            assert_eq!(listener == 0, changed);
            if changed {
                assert_eq!(gtk_widget_get_mapped(old), 0);
                assert_eq!(atk_action_do_action(ax, 0), 0);
                gtk_button_clicked(old);
            }
        }
        assert_eq!(s.app.borrow().status, before);
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
    }
}
impl Drop for ToolbarOffer {
    fn drop(&mut self) { unsafe { for (w,a,_) in self.0 { g_object_unref(a); g_object_unref(w); } } }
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
        gtk_button_clicked(account.choose());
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
        gtk_button_clicked(account.choose());
        let first = account.dialog.get();
        assert!(!first.is_null());
        g_object_ref(first);
        let probe = Interrupted { window: data, replacement: Cell::new(ptr::null_mut()), first_hide: Cell::new(true) };
        connect(first, c"notify::visible", hidden as *const (), ptr::from_ref(&probe).cast_mut().cast());
        g_signal_emit_by_name(first, c"response".as_ptr(), -6i32);
        let second = probe.replacement.get();
        assert!(!second.is_null() && first != second && gtk_native_dialog_get_visible(second) != 0);
        assert_eq!(account.dialog.get(), second);
        gtk_button_clicked(account.choose()); // An already active modal keeps admission.
        assert_eq!(account.dialog.get(), second);
        g_object_ref(second);
        g_signal_emit_by_name(second, c"response".as_ptr(), -6i32); // GTK_RESPONSE_CANCEL
        assert!(account.dialog.get().is_null());
        assert_eq!(gtk_native_dialog_get_visible(second), 0);
        assert_eq!(gtk_window_get_focus(root), account.choose());
        assert!(!account.busy.get() && !profile.exists());
        assert_eq!(window.app.borrow().status, before);
        account.close();
        gtk_button_clicked(account.choose());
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
    fn gtk_widget_activate(widget: Widget) -> i32;
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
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
    let folder = action == s.account.choose();
    assert_eq!(gtk_file_chooser_get_action(dialog), if folder { 2 } else { 0 });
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
    let expected = if folder { "Choose a local Maildir folder" }
        else if action == s.account.switch { crate::catalog::StockLabel::ChooseAccount.label(catalogs()) }
        else { crate::catalog::OPEN_ACCOUNT_FILE };
    assert_eq!(CStr::from_ptr(gtk_native_dialog_get_title(s.account.dialog.get())).to_bytes(), expected.as_bytes());
    before_response();
    gtk_button_clicked(button); // The native chooser issues its own response.
    until(|| s.account.dialog.get().is_null());
}

#[test]
#[ignore = "requires a private GTK display"]
fn toolbar_completion_does_not_claim_focus_behind_an_open_dialog() {
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::toolbar_completion_does_not_claim_focus_behind_an_open_dialog"), &fixture) { return; }
    unsafe extern "C" {
        fn gtk_window_set_focus(window: Widget, focus: Widget);
        fn gtk_entry_new() -> Widget;
        fn gtk_entry_get_text(entry: Widget) -> *const c_char;
        fn gtk_entry_set_text(entry: Widget, text: *const c_char);
    }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&fixture.path()), root, AsyncReader::new(&fixture.path()).unwrap()));
        let owner = ptr::from_mut(&mut *window);
        window.account.connect(owner.cast());
        window.present(root);
        let controls = &window.account;
        let choose = controls.choose();
        let modal = gtk_window_new(0);
        let edit = gtk_entry_new();
        gtk_window_set_transient_for(modal, root);
        gtk_window_set_modal(modal, 1);
        gtk_container_add(modal, edit);
        gtk_entry_set_text(edit, c"draft".as_ptr());

        for blocked in [true, false] {
            gtk_widget_grab_focus(choose);
            assert_eq!(gtk_window_get_focus(root), choose);
            controls.begin(false); // Only the normal UI admission/disable; no worker or provider.
            gtk_window_set_focus(root, ptr::null_mut());
            if blocked { gtk_widget_show_all(modal); gtk_widget_grab_focus(edit); }
            controls.finish();
            assert_ne!(gtk_widget_is_sensitive(choose), 0);
            if blocked {
                assert!(gtk_window_get_focus(root).is_null());
                assert_eq!(gtk_window_get_focus(modal), edit);
                assert_eq!(CStr::from_ptr(gtk_entry_get_text(edit)), c"draft");
                gtk_widget_set_visible(modal, 0);
            } else {
                assert_eq!(gtk_window_get_focus(root), choose);
            }
        }
        gtk_widget_destroy(modal);
        controls.close();
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn opening_an_account_preserves_the_focus_return_of_a_new_modal() {
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::opening_an_account_preserves_the_focus_return_of_a_new_modal"), &startup) { return; }
    opening_account_focus(&startup, true);
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn opening_an_account_keeps_focus_claimed_by_another_main_window_control() {
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::opening_an_account_keeps_focus_claimed_by_another_main_window_control"), &startup) { return; }
    opening_account_focus(&startup, false);
}

fn opening_account_focus(startup: &Fixture, open_modal: bool) {
    let source = Fixture::new();
    source.populate();
    unsafe extern "C" fn withdrawn(open: Widget, _: Widget, data: Widget) {
        if gtk_widget_get_visible(open) != 0 { return; }
        let &(settings, modal) = &*data.cast::<(Widget, Widget)>();
        gtk_widget_grab_focus(settings);
        if !modal.is_null() { gtk_widget_show_all(modal); }
    }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut s = Box::new(Window::new(App::open(&startup.path()), root, AsyncReader::new(&startup.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        let modal = if open_modal {
            let modal = gtk_window_new(0);
            gtk_window_set_transient_for(modal, root);
            gtk_window_set_modal(modal, 1);
            modal
        } else { ptr::null_mut() };
        let target = (s.settings, modal);
        let probe = ptr::from_ref(&target).cast_mut().cast();
        connect(s.account.open, c"notify::visible", withdrawn as *const (), probe);
        pick(&s, &source.path(), -3, false);
        g_signal_handlers_disconnect_matched(s.account.open, 1 << 4, 0, 0, ptr::null_mut(), ptr::null_mut(), probe);
        assert_eq!(mapped_modal(root), modal);
        assert_eq!(s.app.borrow().profile, source.path());
        assert!(!gtk_list_box_get_row_at_index(s.feed, 0).is_null());
        if !modal.is_null() { gtk_widget_destroy(modal); }
        assert_eq!(gtk_window_get_focus(root), s.settings);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn retired_welcome_actions_cannot_open_a_delayed_picker() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::retired_welcome_actions_cannot_open_a_delayed_picker"), &f) { return; }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = f.path();
        let root = gtk_window_new(0);
        let mut s = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        s.account.connect(ptr::from_ref(&*s).cast_mut().cast());
        s.present(root);
        let before = s.app.borrow().status.clone();
        unsafe extern "C" fn delivered(_: Widget, count: Widget) {
            let count = &*count.cast::<Cell<usize>>();
            count.set(count.get() + 1);
        }
        let clicks = Cell::new(0usize);
        for button in [s.account.choose(), s.account.open, s.account.imap] {
            connect(button, c"clicked", delivered as *const (), ptr::from_ref(&clicks).cast_mut().cast());
            for hidden in [false, true] {
                let previous = clicks.get();
                assert_ne!(gtk_widget_activate(button), 0);
                assert_eq!(clicks.get(), previous);
                if hidden { gtk_widget_set_visible(button, 0); }
                else { gtk_widget_set_sensitive(root, 0); }
                until(|| clicks.get() == previous + 1);
                assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
                assert!(s.app.borrow().profile_missing && !profile.exists());
                assert_eq!(s.app.borrow().status, before);
                if hidden { gtk_widget_set_visible(button, 1); }
                else { gtk_widget_set_sensitive(root, 1); }
            }
            // Re-exposing the same action permits a fresh keyboard activation.
            assert_ne!(gtk_widget_activate(button), 0);
            until(|| !s.account.dialog.get().is_null());
            g_signal_emit_by_name(s.account.dialog.get(), c"response".as_ptr(), -6i32);
        }
        assert_eq!(clicks.get(), 9);
        assert!(s.account.dialog.get().is_null() && !profile.exists());
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn imap_dialog_rejects_invalid_fields_and_saves_without_checking_mail() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::imap_dialog_rejects_invalid_fields_and_saves_without_checking_mail"), &f) { return; }
    unsafe {
        unsafe extern "C" { fn gtk_entry_set_text(entry: Widget, text: *const c_char); }
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut s = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        gtk_button_clicked(s.account.imap);
        let dialog = s.account.dialog.get();
        assert!(!dialog.is_null());
        g_signal_emit_by_name(dialog, c"response".as_ptr(), -3i32);
        assert_eq!(s.account.dialog.get(), dialog);
        assert!(!f.path().exists());
        let Some(Offer::Imap(form)) = s.account.opening.take() else { panic!("form lost") };
        gtk_entry_set_text(form.fields[0], c"mail.example.invalid".as_ptr());
        gtk_entry_set_text(form.fields[2], c"Fixture".as_ptr());
        s.account.opening.set(Some(Offer::Imap(form)));
        g_signal_emit_by_name(dialog, c"response".as_ptr(), -3i32);
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        assert!(f.path().exists() && !s.app.borrow().offers_imap_setup());
        assert!(s.app.borrow().manual_request().is_ok());
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn first_maildir_chooser_yields_to_its_windows_modal_at_open_and_accept() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::first_maildir_chooser_yields_to_its_windows_modal_at_open_and_accept"), &f) { return; }
    let profile = f.path();
    let source = profile.with_file_name("local-mail");
    std::fs::create_dir(&source).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut s = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        s.account.connect(data);
        s.present(root);
        let before = s.app.borrow().status.clone();
        let modal = gtk_window_new(0);
        gtk_window_set_transient_for(modal, root);
        gtk_window_set_modal(modal, 1);
        unsafe extern "C" fn delivered(_: Widget, flag: Widget) { (*flag.cast::<Cell<bool>>()).set(true); }
        let seen = Cell::new(false);
        connect(s.account.choose(), c"clicked", delivered as *const (), ptr::from_ref(&seen).cast_mut().cast());
        assert_ne!(gtk_widget_activate(s.account.choose()), 0);
        assert!(!seen.get());
        gtk_widget_show_all(modal);
        until(|| seen.get());
        assert_ne!(gtk_widget_get_mapped(modal), 0);
        assert!(s.account.dialog.get().is_null());
        gtk_widget_set_visible(modal, 0);

        // Showing a modal while the chooser is open cannot turn its late
        // Accept into a source change, nor overwrite the current notice.
        pick_from(&s, s.account.choose(), &source, -3, || {
            gtk_widget_show_all(modal);
            until(|| gtk_widget_get_mapped(modal) != 0);
        });
        assert!(s.app.borrow().profile_missing && !s.account.busy.get() && !profile.exists());
        assert_eq!(s.app.borrow().status, before);
        assert_ne!(gtk_widget_get_mapped(modal), 0);

        gtk_widget_destroy(modal);
        gtk_button_clicked(s.account.choose());
        let fresh = s.account.dialog.get();
        assert!(!fresh.is_null());
        g_signal_emit_by_name(fresh, c"response".as_ptr(), -6i32);
        assert!(s.account.dialog.get().is_null() && !profile.exists());

        // Native Accept from this still-live chooser must not write through
        // a welcome path that another window occupied in the meantime.
        let marker = b"synthetic other window";
        pick_from(&s, s.account.choose(), &source, -3, || std::fs::write(&profile, marker).unwrap());
        assert!(!s.account.busy.get() && s.app.borrow().profile_missing);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(s.status)).to_bytes(), crate::store::SOURCE_CHANGED.as_bytes());
        assert_eq!(std::fs::read(&profile).unwrap().as_slice(), marker);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn late_check_mail_leaves_the_presented_inbox_unchanged_under_its_modal() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::late_check_mail_leaves_the_presented_inbox_unchanged_under_its_modal"), &f) { return; }
    f.populate();
    let profile = f.path();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut s = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        s.account.connect(data);
        s.present(root);
        let refresh = s.account.refresh();
        assert!(s.account.check_mail_offered());
        f.exec(c"UPDATE messages SET subject='Updated after the dialog' WHERE id=10");
        let title = || s.app.borrow().messages[0].1.clone();
        let generation = s.app.borrow().reader_generation;
        let modal = gtk_window_new(0);
        gtk_window_set_modal(modal, 1);
        gtk_window_set_transient_for(modal, root);
        unsafe extern "C" fn delivered(_: Widget, count: Widget) { let n = &*count.cast::<Cell<i32>>(); n.set(n.get()+1); }
        let count = Cell::new(0i32);
        connect(refresh, c"clicked", delivered as *const (), ptr::from_ref(&count).cast_mut().cast());
        assert_ne!(gtk_widget_activate(refresh), 0);
        assert_eq!(count.get(), 0);
        gtk_widget_show_all(modal);
        until(|| count.get() == 1);
        assert!(!s.account.check_mail_offered());
        assert_eq!(title(), "Fixture subject");
        assert_eq!(s.app.borrow().reader_generation, generation);

        gtk_widget_destroy(modal);
        assert!(s.account.check_mail_offered());
        // Settings has a GtkPopover grab rather than a transient GtkWindow.
        // Its own Choose account stays eligible; neither queued Check mail
        // nor an underlying Choose Maildir activation belongs to that menu.
        assert_ne!(gtk_widget_activate(refresh), 0);
        crate::linux::service_ui::open_settings_without_service(&s);
        until(|| count.get() == 2 && gtk_widget_get_mapped(s.account.switch) != 0);
        assert!(mapped_modal(root).is_null());
        assert!(can_open_file(&s, s.account.switch));
        assert!(!s.account.check_mail_offered());
        gtk_button_clicked(s.account.choose());
        assert!(s.account.dialog.get().is_null());
        assert_eq!(title(), "Fixture subject");
        assert_eq!(s.app.borrow().reader_generation, generation);
        gtk_toggle_button_set_active(s.settings, 0);
        until(|| gtk_widget_get_mapped(s.account.switch) == 0 && s.account.check_mail_offered());
        gtk_button_clicked(refresh);
        assert_eq!(title(), "Updated after the dialog");
        assert_eq!(count.get(), 3);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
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
        // Alt+E is the same first-use action as clicking the button. Cancel
        // leaves the offer and its accessible name intact, without opening a profile.
        assert_ne!(gtk_window_mnemonic_activate(root, u32::from(b'e'), 8), 0);
        until(|| !mapped_modal(root).is_null());
        let cancel = gtk_dialog_get_widget_for_response(mapped_modal(root), -6);
        assert!(!cancel.is_null());
        gtk_button_clicked(cancel);
        until(|| s.account.dialog.get().is_null());
        assert_eq!(s.app.borrow().status, initial);
        assert!(s.app.borrow().profile_missing && !startup.path().exists());
        // The native chooser stays alive after the launch control is withdrawn.
        // Its positive response must not replace the welcome page or touch the target.
        let visit = s.app.borrow().reader_generation;
        pick_from(&s, open, &source, -3, || gtk_widget_set_visible(open, 0));
        assert_eq!(s.app.borrow().reader_generation, visit);
        assert_eq!(s.app.borrow().status, initial);
        assert!(s.app.borrow().profile_missing && !startup.path().exists());
        assert_eq!(std::fs::read(&source).unwrap(), bytes);
        gtk_widget_set_visible(open, 1);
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
        let welcome = ToolbarOffer::retain(&s);
        // Stage exactly as a successful Open response does, but make a real
        // same-file commit after preference restoration and before publication.
        let generation = s.app.borrow().reader_generation;
        let mut staged = s.app.borrow().open_existing_account(&source).unwrap();
        s.prefs.restore_account(&mut staged);
        assert_eq!(staged.messages[0].1, "Fixture subject");
        assert_eq!(std::fs::read(&source).unwrap(), bytes);
        selected.exec(c"BEGIN; UPDATE messages SET subject='Revised subject' WHERE id=10;
            UPDATE message_parts SET data=CAST('Revised body.' AS BLOB) WHERE id=20; COMMIT;");
        let revised = std::fs::read(&source).unwrap();
        publish_chosen(&s, staged, None);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(s.status)).to_bytes(), crate::store::SOURCE_CHANGED.as_bytes());
        assert!(s.app.borrow().can_choose_initial_account() && s.app.borrow().messages.is_empty());
        assert_eq!(s.app.borrow().reader_generation, generation);
        assert!(s.app.borrow().reader_header_key().is_none());
        assert!(gtk_list_box_get_row_at_index(s.feed, 0).is_null());
        assert_eq!(super::super::action_profile(&account), Some(startup.path()));
        assert_ne!(gtk_widget_get_mapped(open), 0);
        assert_eq!(gtk_window_get_focus(root), open);
        welcome.assert_bound(&s, false, false);

        // The real OPEN now stages the committed revision and binds its reader.
        pick(&s, &source, -3, false);
        welcome.assert_bound(&s, true, true);
        assert_eq!(super::super::action_profile(&account).as_deref(), Some(source.as_path()));
        assert_eq!(gtk_widget_get_toplevel(s.feed), root);
        assert_eq!(gtk_widget_get_mapped(open), 0);
        assert_eq!(gtk_widget_is_sensitive(open), 0);
        let row = gtk_list_box_get_row_at_index(s.feed, 0);
        assert!(!row.is_null() && gtk_window_get_focus(root) == row);
        assert!(s.app.borrow().message_id.is_none());
        gtk_button_clicked(open); // A directly emitted stale click cannot switch accounts.
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        assert_eq!(s.app.borrow().messages[0].1, "Revised subject");
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Revised body.");
        assert_eq!(std::fs::read(&source).unwrap(), revised);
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
        let status = s.app.borrow().status.clone();
        gtk_button_clicked(switch); // the closed Settings menu offers nothing
        assert!(s.account.dialog.get().is_null());
        assert_eq!(s.app.borrow().status, status);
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
        // The existing chooser was opened while B still owned its pathname.
        // Displace that file during the modal visit. The old offer cannot
        // silently switch to A, bind the replacement, or drop B's live reader.
        let replacement = Fixture::new();
        replacement.populate();
        replacement.exec(c"UPDATE messages SET subject='Replacement subject' WHERE id=10;
            UPDATE message_parts SET data=CAST('Only the replacement account.' AS BLOB) WHERE id=20;");
        let replacement_bytes = std::fs::read(replacement.path()).unwrap();
        let parked = b.path().with_extension("displaced");
        let held = s.app.borrow().drawn_reader_visit().unwrap();
        field();
        pick_from(&s, switch, &a.path(), -3, || {
            std::fs::rename(b.path(), &parked).unwrap();
            std::fs::rename(replacement.path(), b.path()).unwrap();
        });
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        assert_eq!(s.app.borrow().drawn_reader_visit().as_ref(), Some(&held));
        assert_eq!(s.app.borrow().body_text(), "Only the second account.");
        assert_eq!(s.app.borrow().messages[0].1, "B subject");
        assert_eq!(gtk_window_get_focus(root), switch);
        assert!(!s.account.busy.get() && s.account.dialog.get().is_null());

        // A staged choice also belongs to the exact displacement present
        // when its chooser opened, not to just any file other than held B.
        let origin = s.app.borrow().account_picker_origin().unwrap();
        let mut staged = s.app.borrow().open_picked_account(&origin, &a.path()).unwrap().unwrap();
        s.prefs.restore_account(&mut staged);
        std::fs::rename(b.path(), replacement.path()).unwrap();
        // While that pathname is absent the mapped command still belongs to B,
        // but cannot bind a picker. Explain the refusal without disturbing its reader.
        s.set_notice("Prior fixture notice");
        gtk_button_clicked(switch);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(s.status)).to_bytes(), crate::store::SOURCE_CHANGED.as_bytes());
        assert!(s.account.dialog.get().is_null() && !s.account.busy.get());
        assert_eq!(s.app.borrow().drawn_reader_visit().as_ref(), Some(&held));
        assert_eq!(gtk_window_get_focus(root), switch);
        std::fs::rename(&alias, b.path()).unwrap(); // different occupant, target A itself remains valid
        publish_chosen(&s, staged, Some(&origin));
        assert_eq!(s.app.borrow().profile, b.path());
        assert_eq!(s.app.borrow().drawn_reader_visit().as_ref(), Some(&held));
        assert_eq!(s.app.borrow().body_text(), "Only the second account.");
        assert_eq!(gtk_window_get_focus(root), switch);
        std::fs::rename(replacement.path(), b.path()).unwrap();

        // A fresh explicit OPEN may choose the newly present occupant of the
        // very same pathname. No automatic reload/registration is involved.
        field();
        pick_from(&s, switch, &b.path(), -3, || {});
        assert_eq!(s.app.borrow().profile, b.path());
        assert!(s.app.borrow().message_id.is_none());
        assert_eq!(s.app.borrow().messages[0].1, "Replacement subject");
        assert_eq!(gtk_window_get_focus(root), gtk_list_box_get_row_at_index(s.feed, 0));
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Only the replacement account.");
        assert_ne!(s.app.borrow().drawn_reader_visit().as_ref(), Some(&held));
        assert_eq!(std::fs::read(b.path()).unwrap(), replacement_bytes);
        assert_eq!(std::fs::read(parked).unwrap(), before[1]);
        assert_eq!(std::fs::read(a.path()).unwrap(), before[0]);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn switching_a_registered_maildir_restores_its_retry_reader_and_private_drafts_without_scanning() {
    use crate::linux::service_ui::open_settings_without_service;
    use std::fs;
    let physical = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::switching_a_registered_maildir_restores_its_retry_reader_and_private_drafts_without_scanning"), &physical) { return; }
    physical.populate();
    let startup = Fixture::new();
    let mirror = Fixture::new();
    let maildir = mirror.path().with_file_name("Maildir");
    for name in ["cur", "new", "tmp"] { fs::create_dir_all(maildir.join(name)).unwrap(); }
    fs::write(maildir.join("new/not-scanned"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
    sync::configure_maildir(&mirror.path(), &maildir).unwrap(); // original registration, no first scan
    let original = fs::read(physical.path()).unwrap();
    let pending_file = fs::read(mirror.path()).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 640);
        let mut s = Box::new(Window::new(App::open(&startup.path()), root, AsyncReader::new(&startup.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        connect(s.column, c"size-allocate", crate::linux::allocated as *const (), data);
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.drafts.connect();
        s.present(root);
        crate::linux::first_launch_tests::resize(root, &s, 1100);
        let field = || {
            if gtk_widget_get_mapped(s.account.switch) == 0 { open_settings_without_service(&s); }
            until(|| gtk_widget_get_mapped(s.account.switch) != 0);
        };
        let pick_account = |path: &Path| { field(); pick_from(&s, s.account.switch, path, -3, || {}); };
        let refresh_name = || CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(s.account.refresh())));
        let assert_pending = || {
            assert_eq!(s.app.borrow().profile, mirror.path());
            assert!(s.app.borrow().maildir_first_scan_pending() && s.app.borrow().messages.is_empty());
            assert_eq!(gtk_widget_get_mapped(s.account.open), 0);
            assert_eq!(refresh_name(), caption(PaneLabel::Retry));
            assert_eq!(gtk_window_get_focus(root), s.account.refresh());
            assert_eq!(gtk_widget_get_mapped(s.drafts.feed_button()), 0);
            assert!(!s.account.busy.get());
        };
        // Welcome opens the existing registration. It does not register its
        // directory again, scan the waiting message or create the startup file.
        pick(&s, &mirror.path(), -3, false);
        assert_pending();
        assert_eq!(fs::read(mirror.path()).unwrap(), pending_file);
        assert!(!startup.path().exists());
        pick_account(&physical.path());
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        let physical_commands = ToolbarOffer::retain(&s);
        pick_account(&mirror.path());
        physical_commands.assert_bound(&s, true, true);
        assert_pending();

        let pending_commands = ToolbarOffer::retain(&s);
        s.refresh_loaded();
        pending_commands.assert_bound(&s, false, false);
        assert_eq!(gtk_window_get_focus(root), s.account.refresh());

        // Same held DB, externally replaced registration bytes during a live OPEN.
        field();
        pick_from(&s, s.account.switch, &physical.path(), -3, || {
            mirror.exec(c"UPDATE mirror SET source=CAST(source || '/.' AS BLOB)");
        });
        assert_eq!(s.app.borrow().profile, mirror.path());
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        assert_eq!(gtk_window_get_focus(root), s.account.switch);
        // Publishing that changed registration must withdraw *both* controls
        // even though the file, visible labels and command roles are unchanged.
        gtk_toggle_button_set_active(s.settings, 0);
        until(|| gtk_widget_get_mapped(s.account.switch) == 0);
        gtk_widget_grab_focus(s.account.refresh());
        assert_eq!(gtk_window_get_focus(root), s.account.refresh());
        assert_eq!(s.refresh_loaded(), crate::FeedChange::OtherMailbox);
        pending_commands.assert_bound(&s, true, true);
        assert_eq!(gtk_window_get_focus(root), s.account.refresh());
        mirror.exec(c"UPDATE mirror SET source=substr(source,1,length(source)-2)");
        assert_eq!(s.refresh_loaded(), crate::FeedChange::OtherMailbox);
        // Changing only first-scan evidence retires Retry, not Choose folder.
        let same_source = ToolbarOffer::retain(&s);
        mirror.exec(c"UPDATE mirror SET first_scan_pending=0");
        s.refresh_loaded();
        same_source.assert_bound(&s, false, true);
        assert_eq!(refresh_name(), caption(PaneLabel::SyncNow));
        assert_eq!(gtk_window_get_focus(root), s.account.refresh());
        pick_account(&physical.path());
        assert_eq!(s.app.borrow().profile, physical.path());
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");

        // Publish a synthetic pre-existing cached message (not a scan). The actual
        // registration, owned tables and reader views are the first-run writer's.
        mirror.exec(c"BEGIN; UPDATE mirror SET first_scan_pending=0;
            INSERT INTO maildir_messages(id,source_key,flags,modified,nanos,bytes,subject)
                VALUES(10,X'63',0,100,0,18,'Cached mirror');
            INSERT INTO maildir_bodies(id,body) VALUES(10,CAST('Mirror body only.' AS BLOB)); COMMIT;");
        let cached = fs::read(mirror.path()).unwrap();
        pick_account(&mirror.path());
        assert!(!s.app.borrow().maildir_first_scan_pending() && s.app.borrow().message_id.is_none());
        assert_eq!(refresh_name(), caption(PaneLabel::SyncNow));
        assert_eq!(gtk_window_get_focus(root), gtk_list_box_get_row_at_index(s.feed, 0));
        assert_eq!(s.app.borrow().messages.len(), 1);
        assert_eq!(s.app.borrow().messages[0].0, 10); // physical reader used the same ID
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Mirror body only.");
        let drafts = crate::draft::Drafts::open(&mirror.path()).unwrap();
        gtk_button_clicked(s.drafts.feed_button());
        s.drafts.save_subject_for_test(c"Only the mirror draft");
        until(|| drafts.list().is_ok_and(|v| v.iter().any(|d| !d.autosaved && d.subject == "Only the mirror draft")));
        s.drafts.close();
        assert!(crate::draft::Drafts::open(&physical.path()).unwrap().list().unwrap().is_empty());

        // Separate SELECT_FOLDER operation: an identically registered *different
        // file* cannot receive old input. Select an empty non-Maildir directory
        // so even a regression cannot contact a service via a valid registration.
        let replacement = mirror.path().with_extension("same-registration");
        let retired = mirror.path().with_extension("held");
        let inert = maildir.with_file_name("ordinary-directory");
        fs::create_dir(&inert).unwrap();
        sync::configure_maildir(&replacement, &maildir).unwrap();
        let other_bytes = fs::read(&replacement).unwrap();
        pick_from(&s, s.account.choose(), &inert, -3, || {
            fs::rename(mirror.path(), &retired).unwrap();
            fs::rename(&replacement, mirror.path()).unwrap();
        });
        assert!(!s.account.busy.get());
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        assert_eq!(s.app.borrow().body_text(), "Mirror body only.");
        assert_eq!(fs::read(mirror.path()).unwrap(), other_bytes);
        fs::rename(&retired, mirror.path()).unwrap();
        pick_account(&physical.path());
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        assert_eq!(fs::read(mirror.path()).unwrap(), cached);
        assert_eq!(fs::read(physical.path()).unwrap(), original);
        assert_eq!(fs::read(maildir.join("new/not-scanned")).unwrap(), crate::tests::LINKED_MAILDIR_MESSAGE);
        s.account.close();
        s.async_reader.close();
        let pending = s.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display using the non-portal file chooser"]
fn settings_opens_only_the_published_imap_cache_without_running_sync() {
    use crate::linux::service_ui::open_settings_without_service;
    use std::fs;
    let startup = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::settings_opens_only_the_published_imap_cache_without_running_sync"), &startup) { return; }
    let local = Fixture::new();
    local.populate();
    let cache = Fixture::new();
    // Fixture setup only: the supported writer creates its actual current schema.
    // Reused UID 1 appears in old, active and incomplete replacement epochs.
    sync::configure_imap(&cache.path(), "cache.invalid", 993, "fixture", "INBOX").unwrap();
    cache.exec(c"BEGIN; UPDATE remote SET active=6,epoch=8,through_uid=1,instance=417;
        INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html,text_start)
          SELECT id,epoch,1,4,subject,CAST('Subject: '||subject||char(13,10,13,10)||body AS BLOB),1,0,length('Subject: '||subject)+5
          FROM (SELECT 10 AS id,7 AS epoch,'Published cache' AS subject,'Offline body.' AS body
            UNION ALL SELECT 11,8,'Unpublished replacement','Wrong epoch.'
            UNION ALL SELECT 12,6,'Former cache','Retired body.');
        INSERT INTO imap_dates SELECT id,id FROM imap_messages; COMMIT;");
    let original = fs::read(local.path()).unwrap();
    let before = fs::read(cache.path()).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 640);
        let mut s = Box::new(Window::new(App::open(&startup.path()), root, AsyncReader::new(&startup.path()).unwrap()));
        let data = ptr::from_mut(&mut *s).cast();
        connect(s.column, c"size-allocate", crate::linux::allocated as *const (), data);
        s.account.connect(data);
        s.async_reader.connect(data).unwrap();
        s.present(root);
        crate::linux::first_launch_tests::resize(root, &s, 1100);

        let show_settings = || {
            if gtk_widget_get_mapped(s.account.switch) == 0 { open_settings_without_service(&s); }
            until(|| gtk_widget_get_mapped(s.account.switch) != 0);
        };
        let read_cache = || {
            assert_eq!(s.app.borrow().profile, cache.path());
            assert_eq!(s.app.borrow().messages.len(), 1);
            assert_eq!(s.app.borrow().messages[0].0, 10);
            assert!(s.app.borrow().message_id.is_none() && s.app.borrow().body_text().is_empty());
            let row = gtk_list_box_get_row_at_index(s.feed, 0);
            assert!(!row.is_null() && gtk_window_get_focus(root) == row);
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(row))), c"Published cache");
            assert!(gtk_list_box_get_row_at_index(s.feed, 1).is_null());
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(s.account.refresh()))), caption(PaneLabel::SyncNow));
            assert!(!s.account.busy.get());
            assert!(s.open_row(0));
            until(|| s.app.borrow().body_text() == "Offline body.");
            row
        };
        // The active IMAP epoch changes after preference restoration, but
        // before the first reader is bound. Stay on Welcome with its error.
        let mut staged = s.app.borrow().open_existing_account(&cache.path()).unwrap();
        s.prefs.restore_account(&mut staged);
        assert_eq!(staged.messages[0].1, "Former cache");
        assert_eq!(fs::read(cache.path()).unwrap(), before);
        cache.exec(c"UPDATE remote SET active=7");
        let cached = fs::read(cache.path()).unwrap();
        gtk_widget_grab_focus(s.account.open);
        publish_chosen(&s, staged, None);
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        assert!(s.app.borrow().can_choose_initial_account() && s.app.borrow().messages.is_empty());
        assert_eq!(gtk_window_get_focus(root), s.account.open);
        pick(&s, &cache.path(), -6, false);
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        pick(&s, &cache.path(), -3, false);
        read_cache();
        assert_eq!(fs::read(cache.path()).unwrap(), cached);
        assert!(!startup.path().exists());

        show_settings();
        pick_from(&s, s.account.switch, &local.path(), -3, || {});
        assert!(s.open_row(0));
        until(|| s.app.borrow().body_text() == "Fixture body.");
        let old_commands = ToolbarOffer::retain(&s);
        show_settings();
        pick_from(&s, s.account.switch, &cache.path(), -3, || {});
        old_commands.assert_bound(&s, true, true);
        let row = read_cache();
        let key = s.app.borrow().reader_header_key().unwrap();
        show_settings();
        pick_from(&s, s.account.switch, &local.path(), -6, || {});
        assert_eq!(s.app.borrow().reader_header_key(), Some(key));
        assert_eq!(gtk_window_get_focus(root), s.account.switch);
        assert_eq!(fs::read(cache.path()).unwrap(), cached);

        // An ordinary publisher can replace a registration in the same file
        // during the chooser. Reject the stale source before touching the old
        // reader, focus, visible rows or loader. Never press Check mail here.
        show_settings();
        pick_from(&s, s.account.switch, &local.path(), -3, || cache.exec(c"UPDATE remote SET instance=418"));
        assert_eq!(s.app.borrow().status.text(&[]), crate::store::SOURCE_CHANGED);
        assert_eq!(s.app.borrow().reader_header_key(), Some(key));
        assert_eq!(s.app.borrow().body_text(), "Offline body.");
        assert_eq!(gtk_list_box_get_row_at_index(s.feed, 0), row);
        assert_eq!(gtk_window_get_focus(root), s.account.switch);
        assert!(!s.account.busy.get() && s.account.dialog.get().is_null());
        assert_eq!(fs::read(local.path()).unwrap(), original);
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
            assert_refresh_offered(s.account.choose(), false);
            assert_refresh_offered(s.account.refresh(), false);
            assert!(described_by_status(&s, open) && !described_by_status(&s, s.account.choose()));
            assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)).to_bytes(), crate::catalog::OPEN_ACCOUNT_FILE.as_bytes());
            assert_eq!(gtk_widget_get_mapped(s.shell.root()), 0);
            for hidden in [s.account.choose(), s.account.refresh(), s.reader] {
                gtk_widget_grab_focus(hidden);
                assert_eq!(gtk_window_get_focus(root), open);
            }
        }
        gtk_button_clicked(s.account.refresh()); // Hidden actions cannot admit a job for the partial account.
        gtk_button_clicked(s.account.choose());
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
            dispatch(&profile, chosen.unwrap(), |_, _| {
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
            dispatch(&profile, chosen.unwrap(), |_, _| reply)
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
