use super::*;
use crate::{catalog::StockLabel, tests::Fixture, AppStatus};
use std::{env, fs, process::Command, time::{Duration, Instant}};

unsafe extern "C" {
    fn gtk_window_resize(window: Widget, width: i32, height: i32);
    fn gtk_button_clicked(button: Widget);
    fn atk_object_get_name(object: Widget) -> *const std::ffi::c_char;
    fn atk_object_get_role(object: Widget) -> i32;
    fn atk_role_get_name(role: i32) -> *const std::ffi::c_char;
    fn atk_text_get_character_count(text: Widget) -> i32;
    fn atk_text_get_text(text: Widget, start: i32, end: i32) -> *mut std::ffi::c_char;
    fn g_free(memory: Widget);
    fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    fn atk_object_ref_relation_set(object: Widget) -> Widget;
    fn atk_object_ref_state_set(object: Widget) -> Widget;
    fn atk_state_type_for_name(name: *const std::ffi::c_char) -> i32;
    fn atk_state_set_contains_state(set: Widget, state: i32) -> i32;
    fn atk_relation_set_contains_target(set: Widget, relation: i32, target: Widget) -> i32;
    fn g_object_unref(object: Widget);
}

unsafe fn assert_reader_text(window: &Window, expected: &str) {
    let text = gtk_widget_get_accessible(window.reader);
    assert_eq!(atk_text_get_character_count(text), expected.chars().count() as i32);
    if !expected.is_empty() {
        let value = atk_text_get_text(text, 0, -1);
        assert!(!value.is_null());
        let matches = CStr::from_ptr(value).to_bytes() == expected.as_bytes();
        g_free(value.cast());
        assert!(matches, "unexpected accessible reader text");
    }
}

pub(super) unsafe fn assert_refresh_offered(refresh: Widget, offered: bool) {
    assert_eq!(gtk_widget_get_mapped(refresh) != 0, offered);
    let set = atk_object_ref_state_set(gtk_widget_get_accessible(refresh));
    for name in [c"visible", c"sensitive", c"focusable"] {
        assert_eq!(atk_state_set_contains_state(set, atk_state_type_for_name(name.as_ptr())) != 0, offered);
    }
    if !offered {
        assert_eq!(atk_state_set_contains_state(set, atk_state_type_for_name(c"showing".as_ptr())), 0);
    }
    g_object_unref(set);
}

pub(super) unsafe fn described_by_status(window: &Window, widget: Widget) -> bool {
    let set = atk_object_ref_relation_set(gtk_widget_get_accessible(widget));
    let relation = atk_relation_type_for_name(c"described-by".as_ptr());
    let present = atk_relation_set_contains_target(set, relation, gtk_widget_get_accessible(window.status));
    g_object_unref(set);
    present != 0
}

pub(super) unsafe fn resize(root: Widget, window: &Window, width: i32) {
    gtk_window_resize(root, width, 580);
    let end = Instant::now() + Duration::from_secs(3);
    while window.viewport.get().is_none_or(|v| v.width != width) || window.pending_layout.get() != 0 {
        assert!(Instant::now() < end, "GTK did not allocate the requested width {width}");
        if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
            std::thread::sleep(Duration::from_millis(2));
        }
    }
}

fn private_display_test(name: &str, fixture: &Fixture, language: Option<&str>) -> bool {
    let profile = fixture.path();
    const CHILD: &str = "MAIL_GTK_FIRST_LAUNCH_TEST_CHILD";
    if env::var_os(CHILD).is_none() {
        let module = module_path!().split_once("::").unwrap().1;
        let test = format!("{module}::{name}");
        let mut child = Command::new(env::current_exe().unwrap());
        if let Some(language) = language { child.env("LANGUAGE", language); }
        assert!(child.args(["--ignored", "--exact", &test])
            .env(CHILD, "1").env("XDG_CONFIG_HOME", profile.with_file_name("config"))
            .env("XDG_DATA_HOME", profile.with_file_name("data"))
            .env("XDG_CACHE_HOME", profile.with_file_name("cache"))
            .env_remove("XDG_RUNTIME_DIR")
            .env("DBUS_SESSION_BUS_ADDRESS", "unix:path=/dev/null")
            .env("GSETTINGS_BACKEND", "memory").env("NO_AT_BRIDGE", "1").status().unwrap().success());
        return false;
    }
    true
}

#[test]
#[ignore = "requires a private GTK display"]
fn selected_reader_is_described_only_by_its_current_load_error() {
    let fixture = Fixture::new();
    if !private_display_test("selected_reader_is_described_only_by_its_current_load_error", &fixture, None) { return; }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut window = Box::new(Window::new(fixture.selected_body_states(), root,
            async_reader::AsyncReader::new(&fixture.path()).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(window.column, c"size-allocate", allocated as *const (), data);
        window.async_reader.connect(data).unwrap();
        window.present(root);
        let finish = |ready: &dyn Fn() -> bool| {
            let end = Instant::now() + Duration::from_secs(8);
            while !ready() {
                assert!(Instant::now() < end, "reader never published the selected message");
                if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
                    std::thread::sleep(Duration::from_millis(2));
                }
            }
        };
        let described = || described_by_status(&window, window.reader);
        assert!(window.open_row(0));
        finish(&|| !window.app.borrow().body_text().is_empty());
        assert_reader_text(&window, "Fixture body.");
        gtk_widget_grab_focus(window.reader);
        assert!(window.open_row(1));
        assert_reader_text(&window, "");
        assert!(window.app.borrow().drawn_reply().is_none() && !described());
        finish(&|| window.app.borrow().drawn_reply().is_some());
        assert_reader_text(&window, "");
        assert!(!described() && gtk_widget_get_mapped(window.status) == 0);
        let failed = || window.app.borrow().reader_owns_status;
        for replace_with_notice in [true, false] {
            assert!(window.open_row(2));
            assert!(!described());
            finish(&failed);
            assert_reader_text(&window, "");
            assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)), c"No readable message body");
            assert!(gtk_widget_get_mapped(window.status) != 0 && described());
            assert_eq!(gtk_window_get_focus(root), window.reader);
            if replace_with_notice {
                window.set_notice("Refreshing mail…");
                assert!(!described());
            }
        }
        // Unlike a foreground notice, this diagnostic belongs only to the
        // failed request. Sorting re-admits even the same physical message.
        let prior = window.app.borrow().inbox_sort();
        for next in [prior.choose(prior.field()), prior] {
            let visit = window.app.borrow().reader_generation;
            change_inbox_sort(&window, next, None).unwrap();
            assert_ne!(window.app.borrow().reader_generation, visit);
            assert!(!failed() && !described() && gtk_widget_get_mapped(window.status) == 0);
            assert_eq!(sort_feedback::source(window.status), 0);
            finish(&failed);
            assert!(described()); // Re-established by this request's error, not restored on faith.
        }
        assert!(window.open_row(0));
        assert!(!described());
        window.set_notice("Refreshing mail…");
        finish(&|| !window.app.borrow().body_text().is_empty());
        assert_reader_text(&window, "Fixture body.");
        assert!(!described());
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)), c"Refreshing mail…");
        assert_eq!(gtk_window_get_focus(root), window.reader);
        let pending = window.pending_layout.replace(0);
        if pending != 0 { g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn first_launch_restores_panes_for_an_empty_local_account() {
    let fixture = Fixture::new();
    if !private_display_test("first_launch_restores_panes_for_an_empty_local_account", &fixture, None) { return; }
    let profile = fixture.path();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 320, 580);
        let mut window = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(window.column, c"size-allocate", allocated as *const (), data);
        window.account.connect(data);
        window.async_reader.connect(data).unwrap();
        window.panes.borrow_mut().restore_widths(91., 299.);
        window.present(root);
        let mapped = |w| gtk_widget_get_mapped(w) != 0;
        let setup = || {
            for w in [window.shell.root(), window.shell.inner(), window.rail_scroll, window.pager.root(),
                window.reader_scroll, window.back, window.folders.chooser()] {
                assert!(!mapped(w));
            }
            assert!(mapped(window.account.choose()) && mapped(window.status));
            assert!(described_by_status(&window, window.account.choose()));
            assert!(mapped(window.account.open) && described_by_status(&window, window.account.open));
            assert_refresh_offered(window.account.refresh(), false);
            for hidden in [window.reader, window.back, window.folders.chooser(), window.account.refresh()] {
                gtk_widget_grab_focus(hidden);
                assert_eq!(gtk_window_get_focus(root), window.account.choose());
            }
            assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), window.app.borrow().status.text(captions::catalogs()).as_bytes());
            assert!(!profile.exists());
        };
        setup();
        resize(root, &window, 1100);
        setup();
        let maildir = profile.with_file_name("maildir");
        let finish = || {
            let end = Instant::now() + Duration::from_secs(8);
            while window.app.borrow().status.text(captions::catalogs()) == "Refreshing mail…" {
                assert!(Instant::now() < end, "foreground scan did not finish");
                if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
                    std::thread::sleep(Duration::from_millis(2));
                }
            }
        };
        let refresh_label = || CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(window.account.refresh())));
        // A real, scannable Maildir appeared behind the missing-account page.
        // GTK can still emit clicked on a hidden button; neither it nor a
        // direct invocation can publish a notice, enter busy state or import mail.
        let raced = profile.with_file_name("raced");
        for part in ["cur", "new", "tmp"] { fs::create_dir_all(raced.join(part)).unwrap(); }
        fs::write(raced.join("new/arrival"), crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        crate::sync::configure_maildir(&profile, &raced).unwrap();
        let unchanged = fs::read(&profile).unwrap();
        let notice = window.app.borrow().status.clone();
        gtk_button_clicked(window.account.refresh());
        assert_eq!(window.app.borrow().status, notice);
        account::start(&window, None);
        assert_eq!(window.app.borrow().status, notice);
        assert!(window.app.borrow().profile_missing && App::open(&profile).maildir_first_scan_pending());
        assert_eq!(fs::read(&profile).unwrap(), unchanged);
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        fs::rename(&profile, profile.with_extension("raced")).unwrap();
        fs::create_dir(&maildir).unwrap();
        fixture.populate(); // Another profile appeared while the picker was open.
        account::start(&window, Some(maildir.clone()));
        finish();
        assert!(window.app.borrow().profile_missing && !mapped(window.shell.root()));
        assert_refresh_offered(window.account.refresh(), false);
        assert_eq!(window.app.borrow().status.text(captions::catalogs()), "Choose a Maildir containing cur, new and tmp directories.");
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        assert_eq!(App::open(&profile).messages[0].1, "Fixture subject");
        fs::rename(&profile, profile.with_extension("unrelated")).unwrap();
        for part in ["cur", "new", "tmp"] { fs::create_dir_all(maildir.join(part)).unwrap(); }
        for part in ["new/duplicate", "cur/duplicate!2,S"] {
            fs::write(maildir.join(part), b"Subject: Synthetic\r\n\r\nBody").unwrap();
        }
        account::start(&window, Some(maildir.clone()));
        finish();
        let failed_scan = "Could not read the complete Maildir snapshot.";
        assert_eq!(window.app.borrow().status.text(captions::catalogs()), failed_scan);
        assert_refresh_offered(window.account.refresh(), true);
        assert_eq!(refresh_label(), caption(PaneLabel::Retry));
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());
        assert!(!window.app.borrow().profile_missing && mapped(window.shell.root()));
        gtk_button_clicked(window.account.refresh());
        finish();
        assert_eq!(window.app.borrow().status.text(captions::catalogs()), failed_scan);
        assert_refresh_offered(window.account.refresh(), true);
        assert_eq!(refresh_label(), caption(PaneLabel::Retry));
        for part in ["new/duplicate", "cur/duplicate!2,S"] { fs::remove_file(maildir.join(part)).unwrap(); }
        gtk_button_clicked(window.account.refresh());
        finish();
        assert_refresh_offered(window.account.refresh(), true);
        assert_eq!(refresh_label(), caption(PaneLabel::SyncNow));
        for w in [window.shell.root(), window.shell.inner(), window.rail_scroll, window.pager.root(),
            window.reader_scroll, window.folders.chooser()] { assert!(mapped(w)); }
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), StockLabel::EmptyMessages.label(captions::catalogs()).as_bytes());
        assert!(!described_by_status(&window, window.account.choose()));
        assert!(!mapped(window.account.open) && !described_by_status(&window, window.account.open));
        assert_eq!(window.panes.borrow().remembered_widths(), (91., 299.));
        assert_eq!((gtk_paned_get_position(window.shell.root()), gtk_paned_get_position(window.shell.inner())), (91, 299));
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());
        assert_reader_text(&window, "");
        let wire = maildir.join("new/tide");
        fs::write(&wire, crate::tests::LINKED_MAILDIR_MESSAGE).unwrap();
        gtk_button_clicked(window.account.refresh());
        finish();
        assert_eq!(window.app.borrow().messages.len(), 1);
        assert!(window.app.borrow().message_id.is_none());
        assert_reader_text(&window, caption(PaneLabel::SelectMessage).to_str().unwrap());
        assert!(!mapped(window.reader_links.button) && !mapped(window.title));
        assert!(window.open_row(0));
        let end = Instant::now() + Duration::from_secs(8);
        while !mapped(window.reader_links.button) {
            assert!(Instant::now() < end, "reader never published the message link");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
                std::thread::sleep(Duration::from_millis(2));
            }
        }
        assert_reader_text(&window, "Verify the blue marker. Tide schedule.");
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.title)), c"Tide table for Thursday");
        fs::remove_file(wire).unwrap();
        gtk_button_clicked(window.account.refresh());
        finish();
        assert_reader_text(&window, "");
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), StockLabel::EmptyMessages.label(captions::catalogs()).as_bytes());
        assert!(window.app.borrow().messages.is_empty());
        assert!(!mapped(window.reader_links.button) && !mapped(window.title));
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.title)), c"");
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());
        gtk_widget_grab_focus(window.reader);
        assert_eq!(gtk_window_get_focus(root), window.reader);
        gtk_widget_grab_focus(window.account.choose());
        resize(root, &window, 320);
        assert!(mapped(window.folders.chooser()) && mapped(window.pager.root()));
        assert!(!mapped(window.reader_scroll) && !mapped(window.rail_scroll));
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        // One Maildir Inbox and no Manage command: read its title/value at
        // either width, without offering a pointless popup or tab stop.
        let chooser = window.folders.chooser();
        let accessible = gtk_widget_get_accessible(chooser);
        assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)), caption(PaneLabel::Folders));
        assert_eq!(gtk_combo_box_get_active(chooser), 0);
        assert_eq!(gtk_widget_is_sensitive(chooser), 0);
        gtk_widget_grab_focus(chooser);
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        resize(root, &window, 1100);
        assert!(mapped(chooser) && mapped(window.rail_scroll));
        assert_eq!(gtk_combo_box_get_active(chooser), 0);
        assert_eq!(gtk_widget_is_sensitive(chooser), 0);

        fs::rename(&profile, profile.with_extension("saved")).unwrap();
        fs::write(&profile, b"invalid test database").unwrap();
        window.refresh_loaded();
        assert!(!window.app.borrow().profile_missing);
        assert!(!described_by_status(&window, window.account.choose()));
        assert_refresh_offered(window.account.choose(), false);
        assert_refresh_offered(window.account.open, false); // Losing an admitted account is not a first-use visit.
        assert!(mapped(window.shell.root()) && mapped(window.status));
        assert!(!window.app.borrow().status.is_empty());
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), window.app.borrow().status.text(captions::catalogs()).as_bytes());
        fs::remove_file(&profile).unwrap();
        gtk_widget_grab_focus(window.account.refresh());
        window.refresh_loaded();
        assert_refresh_offered(window.account.refresh(), false);
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        assert!(described_by_status(&window, window.account.choose()));
        let pending = window.pending_layout.replace(0);
        if pending != 0 { g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn reopened_registered_maildir_offers_retry_without_rescanning_a_completed_registration() {
    let fixture = Fixture::new();
    if !private_display_test("reopened_registered_maildir_offers_retry_without_rescanning_a_completed_registration", &fixture, None) { return; }
    let profile = fixture.path();
    let maildir = profile.with_file_name("maildir");
    for part in ["cur", "new", "tmp"] { fs::create_dir_all(maildir.join(part)).unwrap(); }
    crate::sync::configure_maildir(&profile, &maildir).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(window.column, c"size-allocate", allocated as *const (), data);
        window.account.connect(data);
        window.present(root);
        resize(root, &window, 900);
        let label = || CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(window.account.refresh())));
        assert!(App::open(&profile).maildir_first_scan_pending()); // No scan merely from opening the window.
        assert_eq!(label(), caption(PaneLabel::Retry));
        assert_refresh_offered(window.drafts.feed_button(), false);
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());
        assert!(window.app.borrow().messages.is_empty());
        assert_ne!(window.app.borrow().status, AppStatus::EmptyMessages);

        // Another writer completed even this empty first scan. A file arriving
        // afterwards must not turn a click on the stale Retry into an ordinary sync.
        crate::sync::run_pending(&profile).unwrap();
        fs::write(maildir.join("new/later"), b"Subject: Later\r\n\r\nNot the first snapshot.").unwrap();
        let retry = || {
            gtk_button_clicked(window.account.refresh());
            let deadline = Instant::now() + Duration::from_secs(8);
            while window.app.borrow().status.text(captions::catalogs()) == "Refreshing mail…" {
                assert!(Instant::now() < deadline, "typed first-scan retry did not finish");
                if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
            }
        };
        retry();
        assert!(!window.app.borrow().maildir_first_scan_pending());
        assert_eq!(label(), caption(PaneLabel::SyncNow));
        assert_refresh_offered(window.drafts.feed_button(), true);
        assert_eq!(window.app.borrow().status, AppStatus::EmptyMessages);
        assert!(window.app.borrow().messages.is_empty());
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());

        // Rebind to a fresh pending registration. Restore the completed file
        // behind its path *after* publication. The issued Retry must fail and
        // refresh just the display: in particular it must not ingest new/later.
        let completed = profile.with_extension("completed");
        fs::rename(&profile, &completed).unwrap();
        crate::sync::configure_maildir(&profile, &maildir).unwrap();
        window.refresh_loaded();
        assert_eq!(label(), caption(PaneLabel::Retry));
        fs::rename(&completed, &profile).unwrap();
        retry();
        assert_eq!(window.app.borrow().status.text(captions::catalogs()), "The selected Maildir profile changed.");
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)), c"The selected Maildir profile changed.");
        assert!(!window.app.borrow().maildir_first_scan_pending());
        assert_eq!(label(), caption(PaneLabel::SyncNow));
        assert_eq!(gtk_window_get_focus(root), window.account.refresh());
        assert!(window.app.borrow().messages.is_empty() && App::open(&profile).messages.is_empty());
        let pending = window.pending_layout.replace(0);
        if pending != 0 { g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn check_mail_reloads_the_presented_offline_inbox_without_syncing() {
    let f = Fixture::new();
    if !private_display_test("check_mail_reloads_the_presented_offline_inbox_without_syncing", &f, None) { return; }
    f.populate();
    f.exec(c"DELETE FROM messages;
        ALTER TABLE messages ADD COLUMN uid TEXT;
        CREATE TABLE folder_extra_values(folder_id INTEGER NOT NULL,name TEXT NOT NULL,
            value_text TEXT,value_integer INTEGER,PRIMARY KEY(folder_id,name));
        INSERT INTO folder_extra_values(folder_id,name,value_integer) VALUES(1,'imapUidValidity',217)");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = f.path();
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut window = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(window.column, c"size-allocate", allocated as *const (), data);
        connect(window.feed, c"row-activated", message_chosen as *const (), data);
        reader_back::connect(root, data);
        window.account.connect(data);
        window.async_reader.connect(data).unwrap();
        window.present(root);
        let check = window.account.refresh();
        let accessible = gtk_widget_get_accessible(check);
        assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)), caption(PaneLabel::SyncNow));
        assert_eq!(window.app.borrow().status, AppStatus::EmptyMessages);
        assert!(matches!(window.app.borrow().foreground_refresh(), Ok(crate::ForegroundRefresh::LocalAccount)));
        assert!(gtk_list_box_get_row_at_index(window.feed, 0).is_null());
        gtk_widget_grab_focus(check);

        // The existing button should see a change in this same physical account,
        // without an asynchronous Maildir/IMAP operation or any profile write.
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id,uid)
                 VALUES(901,1,'Offline arrival',0,0,2000,20,'42')");
        let committed = fs::read(&profile).unwrap();
        gtk_button_clicked(check);
        assert_eq!(fs::read(&profile).unwrap(), committed);
        assert_eq!(gtk_widget_get_accessible(check), accessible);
        assert_eq!(gtk_window_get_focus(root), check);
        let row = gtk_list_box_get_row_at_index(window.feed, 0);
        assert!(!row.is_null() && gtk_widget_get_mapped(row) != 0);
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(row))), c"Offline arrival");
        assert_eq!(window.app.borrow().messages[0].0, 901);
        assert!(window.open_row(0));
        let deadline = Instant::now() + Duration::from_secs(5);
        while window.app.borrow().body_text() != "Fixture body." {
            assert!(Instant::now() < deadline);
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
        }
        gtk_list_box_select_row(window.feed, row);
        gtk_widget_grab_focus(row);
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date,uid)
                 VALUES(902,1,'Second arrival',0,0,3000,'43')");
        gtk_button_clicked(check);
        let retained = gtk_list_box_get_row_at_index(window.feed, 1);
        assert!(!retained.is_null());
        assert_eq!(gtk_list_box_get_selected_row(window.feed), retained);
        assert_eq!(gtk_window_get_focus(root), retained);
        assert_eq!((window.app.borrow().folder_id, window.app.borrow().message_id), (Some(1), Some(901)));

        // Only the folder's UIDVALIDITY changes. Both rows, server UIDs, the
        // account inode and the old message's body remain exactly as before.
        let other_row = gtk_list_box_get_row_at_index(window.feed, 0);
        gtk_widget_grab_focus(other_row);
        gtk_list_box_select_row(window.feed, other_row);
        assert_eq!(window.feed_row_id(other_row), Some(902));
        f.exec(c"UPDATE folder_extra_values SET value_integer=218
                 WHERE folder_id=1 AND name='imapUidValidity'");
        let after_epoch = fs::read(&profile).unwrap();
        gtk_button_clicked(check);
        let cursor = gtk_list_box_get_selected_row(window.feed);
        assert_eq!(window.feed_row_id(cursor), Some(902));
        assert_eq!(gtk_window_get_focus(root), cursor);
        assert_eq!(window.app.borrow().message_id, None);
        assert_eq!(window.app.borrow().reader_header_key(), None);
        assert_eq!(window.open_index.get(), -1);
        assert_eq!(gtk_widget_get_mapped(window.title), 0);
        assert_eq!(window.single.get(), SinglePane::Feed);
        assert_reader_text(&window, caption(PaneLabel::SelectMessage).to_str().unwrap());

        // Focusing/selecting the recycled row still isn't an activation.
        let retained = gtk_list_box_get_row_at_index(window.feed, 1);
        assert_eq!(window.feed_row_id(retained), Some(901));
        gtk_widget_grab_focus(retained);
        gtk_list_box_select_row(window.feed, retained);
        assert_eq!(window.app.borrow().message_id, None);
        assert_reader_text(&window, caption(PaneLabel::SelectMessage).to_str().unwrap());
        unsafe extern "C" { fn g_signal_emit_by_name(widget: Widget, name: *const std::ffi::c_char, ...); }
        g_signal_emit_by_name(window.feed, c"row-activated".as_ptr(), retained);
        let deadline = Instant::now() + Duration::from_secs(5);
        while window.app.borrow().body_text() != "Fixture body." {
            assert!(Instant::now() < deadline, "explicit activation did not load the new visit");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
        }
        assert_eq!(window.app.borrow().message_id, Some(901));
        assert_reader_text(&window, "Fixture body.");
        assert_eq!(fs::read(&profile).unwrap(), after_epoch);

        // F5 is a live feed command, not a window accelerator. The menu and
        // reader retain their input; a focused row uses the original Check
        // mail button and source-bound reload without losing the reader.
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date,uid)
                 VALUES(903,1,'Key arrival',0,0,1000,'44')");
        let key_page = fs::read(&profile).unwrap();
        let count = || window.app.borrow().messages.len();
        service_ui::open_settings_without_service(&window);
        reader_back::emit_key(root, 0xffc2, 0);
        assert_eq!(count(), 2);
        gtk_toggle_button_set_active(window.settings, 0);
        gtk_widget_grab_focus(window.reader);
        reader_back::emit_key(root, 0xffc2, 0);
        assert_eq!(count(), 2);
        gtk_widget_grab_focus(retained);
        unsafe extern "C" { fn gtk_window_present(window: Widget); }
        gtk_window_present(root);
        let deadline = Instant::now() + Duration::from_secs(3);
        while gtk_widget_has_focus(retained) == 0 {
            assert!(Instant::now() < deadline, "the feed didn't receive keyboard focus");
            g_main_context_iteration(ptr::null_mut(), 0);
        }
        reader_back::emit_key(root, 0xffc2, 4); // Ctrl+F5
        assert_eq!(count(), 2);
        gtk_widget_set_sensitive(check, 0);
        reader_back::emit_key_at(root, 0xffc2, 0, 5, true);
        gtk_widget_set_sensitive(check, 1);
        reader_back::emit_key_at(root, 0xffc2, 0, 6, true); // admitted again, but still held
        assert_eq!(count(), 2);
        reader_back::emit_key_at(root, 0xffc2, 0, 7, false);
        reader_back::emit_key_at(root, 0xffc2, 0, 8, true);
        assert_eq!(count(), 3);
        let generation = window.app.borrow().reader_generation;
        reader_back::emit_key_at(root, 0xffc2, 0, 10, false);
        reader_back::emit_key_at(root, 0xffc2, 0, 10, true); // X11 repeat
        assert_eq!(window.app.borrow().reader_generation, generation);
        let retained = gtk_list_box_get_row_at_index(window.feed, 1);
        assert_eq!(gtk_window_get_focus(root), retained);
        assert_eq!(window.feed_row_id(gtk_list_box_get_selected_row(window.feed)), Some(901));
        assert_eq!(window.app.borrow().message_id, Some(901));
        assert_eq!(gtk_widget_get_accessible(window.account.refresh()), accessible);
        assert_eq!(fs::read(&profile).unwrap(), key_page);

        // Row IDs alone don't identify an account. A stale click may report
        // the replacement but must not publish or sync the foreign account.
        let other = Fixture::new();
        other.populate();
        other.exec(c"UPDATE messages SET id=901,subject='Foreign reused id' WHERE id=10");
        fs::rename(other.path(), &profile).unwrap();
        let foreign = fs::read(&profile).unwrap();
        let refused = window.app.borrow().foreground_refresh().unwrap_err();
        gtk_button_clicked(check);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), refused.as_bytes());
        assert_eq!(gtk_widget_get_accessible(check), accessible);
        assert_eq!(fs::read(&profile).unwrap(), foreign);
        assert_eq!(gtk_list_box_get_row_at_index(window.feed, 1), retained);
        assert_eq!(gtk_window_get_focus(root), retained);
        assert_eq!(window.app.borrow().messages[1].1, "Offline arrival");
        assert_eq!(window.app.borrow().message_id, Some(901));
        let pending = window.pending_layout.replace(0);
        if pending != 0 { g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn folder_and_message_empty_states_keep_literal_notices_and_the_same_accessible_label() {
    let f = Fixture::new();
    if !private_display_test("folder_and_message_empty_states_keep_literal_notices_and_the_same_accessible_label", &f, Some("fr")) { return; }
    f.populate();
    f.exec(c"UPDATE folders SET visible=0");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = f.path();
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(window.column, c"size-allocate", allocated as *const (), data);
        window.present(root);
        let label = gtk_widget_get_accessible(window.status);
        assert_eq!(CStr::from_ptr(atk_role_get_name(atk_object_get_role(label))), c"label");
        let check = |expected: &str| {
            assert_ne!(gtk_widget_get_mapped(window.status), 0);
            assert_eq!(gtk_widget_get_accessible(window.status), label);
            assert_eq!(CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), expected.as_bytes());
            assert_eq!(CStr::from_ptr(atk_object_get_name(label)).to_bytes(), expected.as_bytes());
            assert!(!described_by_status(&window, window.reader));
        };
        assert!(captions::catalogs().contains(&"fr"));
        let folders = StockLabel::EmptyFolders.label(&["fr"]);
        let messages = StockLabel::EmptyMessages.label(&["fr"]);
        assert_eq!(window.app.borrow().status, AppStatus::EmptyFolders);
        check(folders);
        assert_eq!(gtk_widget_get_mapped(window.folders.chooser()), 0);
        f.exec(c"UPDATE folders SET visible=1 WHERE id=2");
        window.refresh_loaded();
        assert_eq!(window.app.borrow().folder_id, Some(2));
        assert_eq!(window.app.borrow().status, AppStatus::EmptyMessages);
        check(messages);
        assert_ne!(gtk_widget_get_mapped(window.folders.chooser()), 0);
        assert_eq!(gtk_widget_is_sensitive(window.folders.chooser()), 0);
        for notice in ["No messages", "This folder is empty."] {
            window.set_notice(notice);
            assert!(matches!(&window.app.borrow().status, AppStatus::Notice(s) if s == notice));
            check(notice);
        }
        window.refresh_loaded();
        assert_eq!(window.app.borrow().status, AppStatus::EmptyMessages);
        check(messages);
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(41,2,'Arrival',0,0,9000)");
        window.refresh_loaded();
        assert!(window.app.borrow().status.is_empty());
        assert_eq!(gtk_widget_get_mapped(window.status), 0);
        assert_eq!(gtk_widget_get_accessible(window.status), label);
        // An alternative makes the same title actionable. Its keyboard focus
        // and selected row survive crossing the split breakpoint both ways.
        let chooser = window.folders.chooser();
        f.exec(c"UPDATE folders SET visible=1 WHERE id=1");
        window.refresh_loaded();
        resize(root, &window, 1100);
        assert_ne!(gtk_widget_is_sensitive(chooser), 0);
        gtk_widget_grab_focus(chooser);
        let focus = gtk_window_get_focus(root);
        assert!(!focus.is_null() && (focus == chooser || gtk_widget_is_ancestor(focus, chooser) != 0));
        let selected = gtk_combo_box_get_active(chooser);
        for width in [320, 1100] {
            resize(root, &window, width);
            assert_eq!(gtk_window_get_focus(root), focus);
            assert_ne!(gtk_widget_get_mapped(chooser), 0);
            assert_eq!(gtk_combo_box_get_active(chooser), selected);
            assert_eq!(gtk_widget_get_mapped(window.rail_scroll) != 0, width == 1100);
        }
        f.exec(c"UPDATE folders SET visible=0");
        window.refresh_loaded();
        assert_eq!(gtk_widget_get_mapped(chooser), 0);
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        let pending = window.pending_layout.replace(0);
        if pending != 0 { g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn message_only_publication_preserves_the_open_folder_chooser_and_focused_rail() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::message_only_publication_preserves_the_open_folder_chooser_and_focused_rail"), &f) { return; }
    f.populate();
    f.exec(c"UPDATE folders SET name='Mailbox';
        ALTER TABLE messages ADD COLUMN read INTEGER NOT NULL DEFAULT 0;
        ALTER TABLE messages ADD COLUMN flagged INTEGER NOT NULL DEFAULT 0;
        WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<101)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,flagged)
        SELECT 100+x,2,'Other folder',0,0,10,x<=2 FROM n");
    unsafe extern "C" {
        fn g_object_ref(object: Widget) -> Widget;
        fn gtk_combo_box_get_popup_accessible(combo: Widget) -> Widget;
        fn atk_object_ref_accessible_child(object: Widget, index: i32) -> Widget;
        fn atk_object_get_description(object: Widget) -> *const std::ffi::c_char;
        fn gtk_combo_box_get_model(combo: Widget) -> Widget;
        fn atk_action_do_action(action: Widget, index: i32) -> i32;
        fn gtk_tree_row_reference_new(model: Widget, path: Widget) -> Widget;
        fn gtk_tree_row_reference_valid(reference: Widget) -> i32;
        fn gtk_tree_row_reference_free(reference: Widget);
        fn gtk_tree_path_new_from_indices(first: i32, ...) -> Widget;
        fn gtk_tree_path_free(path: Widget);
    }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = f.path();
        let root = gtk_window_new(0);
        let mut w = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", allocated as *const (), data);
        folder_descriptions::connect_to(&w, data);
        connect(w.folders.chooser(), c"changed", combo_changed as *const (), data);
        w.account.connect(data);
        w.present(root);
        let rail = w.folders.rail();
        let combo = w.folders.chooser();
        let shown = || {
            let mut flag = 0i32;
            g_object_get(combo, c"popup-shown".as_ptr(), ptr::from_mut(&mut flag), ptr::null::<std::ffi::c_char>());
            flag != 0
        };
        let show = || {
            gtk_widget_grab_focus(combo);
            assert_ne!(atk_action_do_action(gtk_widget_get_accessible(combo), 0), 0);
            let end = Instant::now() + Duration::from_secs(3);
            while !shown() {
                assert!(Instant::now() < end, "the GtkComboBox popup didn't map");
                g_main_context_iteration(ptr::null_mut(), 0);
            }
        };
        let reference = || {
            let path = gtk_tree_path_new_from_indices(0, -1i32);
            let row = gtk_tree_row_reference_new(gtk_combo_box_get_model(combo), path);
            gtk_tree_path_free(path);
            assert!(!row.is_null() && gtk_tree_row_reference_valid(row) != 0);
            row
        };
        resize(root, &w, 320);
        let first = g_object_ref(gtk_list_box_get_row_at_index(rail, 0));
        let first_combo = reference();
        let desc = |ax| {
            let p = atk_object_get_description(ax);
            if p.is_null() { String::new() } else { CStr::from_ptr(p).to_str().unwrap().to_owned() }
        };
        let closed = gtk_widget_get_accessible(combo);
        let rail_ax = gtk_widget_get_accessible(first);
        let rail_desc = desc(rail_ax);
        assert!(desc(closed).is_empty());
        assert!(w.app.borrow().folders.iter().all(|f| f.unread_count.is_none() && f.starred_count.is_none()));
        show();
        let popup = gtk_combo_box_get_popup_accessible(combo);
        let (a, b) = (atk_object_ref_accessible_child(popup,0), atk_object_ref_accessible_child(popup,1));
        let labels = crate::catalog::FolderCountLabels::from_ids(captions::catalogs());
        let counts = |u,s| labels.description(Some(u), Some(s), crate::folder_counts::number).unwrap();
        assert_eq!(CStr::from_ptr(atk_object_get_name(a)), c"Mailbox");
        assert_eq!(CStr::from_ptr(atk_object_get_name(b)), c"Mailbox");
        assert_eq!(desc(a), counts(1,0));
        assert_eq!(desc(b), counts(101,2)); // Full number, never the capped visual badge.
        assert!(desc(closed).is_empty());
        assert_eq!(desc(rail_ax), rail_desc);
        let focus = gtk_window_get_focus(root);
        f.exec(c"UPDATE messages SET read=1,flagged=0 WHERE folder_id=2");
        assert_eq!(w.refresh_loaded(), crate::FeedChange::Unchanged);
        let same = atk_object_ref_accessible_child(popup,1);
        assert_eq!(same,b);
        g_object_unref(same);
        assert!(shown() && desc(b).is_empty() && gtk_window_get_focus(root)==focus);
        assert_eq!(desc(a), counts(1,0));
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(12,1,'New arrival',0,0,2000000000)");
        gtk_button_clicked(w.account.refresh()); // real local read-only refresh, no service
        assert_eq!(w.app.borrow().messages[0].0, 12);
        assert!(shown() && gtk_tree_row_reference_valid(first_combo) != 0);
        assert_eq!(gtk_list_box_get_row_at_index(rail, 0), first);
        assert_eq!(w.app.borrow().folder_id, Some(1));
        assert_eq!(desc(a), counts(2,0));
        gtk_combo_box_popdown(combo);
        assert!(desc(a).is_empty() && desc(b).is_empty());

        resize(root, &w, 1100);
        let alternate = gtk_list_box_get_row_at_index(rail, 1);
        gtk_widget_grab_focus(alternate);
        let selection = gtk_list_box_get_selected_row(rail);
        assert_eq!(gtk_window_get_focus(root), alternate);
        f.exec(c"UPDATE messages SET subject='Revised arrival' WHERE id=12");
        gtk_button_clicked(w.account.refresh());
        assert_eq!(w.app.borrow().messages[0].1, "Revised arrival");
        assert_eq!(gtk_window_get_focus(root), alternate);
        assert_eq!(gtk_list_box_get_row_at_index(rail, 1), alternate);
        assert_eq!(gtk_list_box_get_selected_row(rail), selection);

        resize(root, &w, 320);
        show();
        f.exec(c"UPDATE folders SET name='Renamed Inbox' WHERE id=1");
        gtk_button_clicked(w.account.refresh());
        assert!(!shown() && gtk_tree_row_reference_valid(first_combo) == 0);
        assert!(desc(a).is_empty() && desc(b).is_empty());
        g_object_unref(a); g_object_unref(b);
        assert_ne!(gtk_list_box_get_row_at_index(rail, 0), first);
        gtk_tree_row_reference_free(first_combo);
        g_object_unref(first);
        let after_rename = reference();
        show();
        let next = Fixture::new();
        next.populate();
        next.exec(c"UPDATE folders SET name=CASE id WHEN 1 THEN 'Renamed Inbox' ELSE 'Mailbox' END");
        fs::rename(next.path(), &profile).unwrap();
        // A fresh opening against the displaced source must not reuse the
        // last good decorations while the old folder list is still mounted.
        gtk_combo_box_popdown(combo);
        show();
        let stale = atk_object_ref_accessible_child(gtk_combo_box_get_popup_accessible(combo), 0);
        assert!(desc(stale).is_empty());
        g_object_unref(stale);
        assert_eq!(w.refresh_loaded(), crate::FeedChange::OtherMailbox);
        assert!(!shown() && gtk_tree_row_reference_valid(after_rename) == 0);
        gtk_tree_row_reference_free(after_rename);
        assert_eq!(w.app.borrow().folder_id, Some(1));
        let source = w.pending_layout.replace(0);
        if source != 0 { g_source_remove(source); }
        w.account.close();
        w.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn collapsing_a_rail_row_uses_only_a_live_folder_action() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::collapsing_a_rail_row_uses_only_a_live_folder_action"), &f) { return; }
    f.populate();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = f.path();
        let root = gtk_window_new(0);
        let mut w = Box::new(Window::new(App::open(&profile), root, async_reader::AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", allocated as *const (), data);
        w.present(root);
        let rail = w.folders.rail();
        let combo = w.folders.chooser();
        resize(root, &w, 1100);
        let other = gtk_list_box_get_row_at_index(rail, 1);
        gtk_widget_grab_focus(other);
        assert_eq!(gtk_window_get_focus(root), other);
        assert_eq!(w.app.borrow().folder_id, Some(1));
        resize(root, &w, 320);
        let inside = gtk_window_get_focus(root);
        assert!(!inside.is_null() && (inside == combo || gtk_widget_is_ancestor(inside, combo) != 0));
        assert_eq!(w.app.borrow().folder_id, Some(1)); // focus is not activation
        resize(root, &w, 1100);
        assert_eq!(gtk_window_get_focus(root), inside);

        f.exec(c"UPDATE folders SET visible=0 WHERE id=2");
        w.refresh_loaded();
        assert_eq!(gtk_widget_is_sensitive(combo), 0);
        // Simulate the existing disabled account action without starting a refresh.
        gtk_widget_set_sensitive(w.account.choose(), 0);
        let only = gtk_list_box_get_row_at_index(rail, 0);
        gtk_widget_grab_focus(only);
        assert_eq!(gtk_window_get_focus(root), only);
        resize(root, &w, 320);
        let focus = gtk_window_get_focus(root);
        assert!(!focus.is_null() && (focus == w.settings || gtk_widget_is_ancestor(focus, w.settings) != 0));
        assert_eq!(w.app.borrow().folder_id, Some(1));
        assert!(w.app.borrow().message_id.is_none());
        let source = w.pending_layout.replace(0);
        if source != 0 { g_source_remove(source); }
        gtk_widget_destroy(root);
    }
}
