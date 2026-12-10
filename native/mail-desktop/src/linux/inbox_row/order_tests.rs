//! The appearance option changes the existing feed, not the selected document.
use super::*;
use crate::{App, linux::{self, Window, async_reader::AsyncReader, reader_back}, tests::Fixture};
use std::ptr;

unsafe extern "C" {
    fn gtk_label_get_lines(label: Widget) -> i32;
    fn gtk_label_get_layout(label: Widget) -> Widget;
    fn pango_layout_get_line_count(layout: Widget) -> i32;
    fn atk_selection_ref_selection(selection: Widget, index: i32) -> Widget;
    fn g_object_unref(widget: Widget);
    fn gtk_button_clicked(button: Widget);
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn atk_object_get_description(object: Widget) -> *const c_char;
    fn atk_object_get_role(object: Widget) -> i32;
    fn atk_role_get_name(role: i32) -> *const c_char;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
}
unsafe fn text(label: Widget) -> String {
    CStr::from_ptr(gtk_label_get_text(label)).to_str().unwrap().to_owned()
}
unsafe fn summary_label(row: Widget) -> Widget {
    let summary = g_object_get_data(row, SUMMARY.as_ptr());
    assert!(!summary.is_null());
    let mut first = ptr::null_mut();
    unsafe extern "C" fn remember_first(w: Widget, data: Widget) {
        let first = &mut *data.cast::<Widget>();
        if first.is_null() { *first = w; }
    }
    gtk_container_foreach(summary, remember_first, ptr::from_mut(&mut first).cast());
    first
}

unsafe fn assert_row(row: Widget, primary: &str, lead: &str, lines: i32) {
    let title = g_object_get_data(row, TITLE.as_ptr());
    assert_eq!(text(title), primary);
    let a = gtk_widget_get_accessible(row);
    assert_eq!(CStr::from_ptr(atk_object_get_name(a)).to_str().unwrap(), primary);
    let first = summary_label(row);
    let painted = text(first);
    if lines == 0 {
        assert_eq!(painted, lead);
    } else {
        assert_eq!(painted, format!("{lead} – Preview {}", "Ｗ".repeat(236)));
    }
    assert_eq!(gtk_label_get_lines(first), lines.max(1));
    assert_eq!(pango_layout_get_line_count(gtk_label_get_layout(first)), lines.max(1));
    let speech = CStr::from_ptr(atk_object_get_description(a)).to_str().unwrap();
    assert!(speech.contains(lead) && !speech.contains(primary));
    assert_eq!(speech.contains("Preview Ｗ"), lines != 0);
}

#[test]
#[ignore = "requires a private GTK display"]
fn settings_reproject_feed_order_and_preview_lines_and_persist_for_the_next_window() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::settings_reproject_feed_order_and_preview_lines_and_persist_for_the_next_window"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        ALTER TABLE messages ADD COLUMN preview_type TEXT;
        UPDATE messages SET sender_list='zoe@example.invalid;'||char(1)||'Zoë',preview='Preview'||char(13,10)||replace(hex(zeroblob(118)),'0','Ｗ'),preview_type='text' WHERE id=10; UPDATE messages SET date=1589730060000 WHERE id=10;
        WITH RECURSIVE a(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM a WHERE n<45)
        INSERT INTO messages(id,folder_id,subject,date,deleted,empty) SELECT 100+n,1,'Next',1500000000-n,0,0 FROM a;");
    let p = f.path();
    let original = std::fs::read(&p).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut app = App::open(&p);
        app.select_message(10);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(app, root, AsyncReader::new(&p).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.inbox_settings.sender_order, c"toggled", linux::appearance_changed as *const (), data);
        connect(w.inbox_settings.correspondent_names, c"toggled", linux::appearance_changed as *const (), data);
        connect(w.inbox_settings.preview_lines, c"changed", linux::appearance_changed as *const (), data);
        connect(w.inbox_settings.date_format, c"changed", linux::appearance_changed as *const (), data);
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        w.present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        let open = gtk_list_box_get_row_at_index(w.feed, 0);
        let cursor = gtk_list_box_get_row_at_index(w.feed, 6);
        gtk_list_box_select_row(w.feed, cursor);
        gtk_widget_grab_focus(cursor);
        let adjustment = gtk_list_box_get_adjustment(w.feed);
        gtk_adjustment_set_value(adjustment, 120.);
        let before = gtk_adjustment_get_value(adjustment);
        let top = gtk_list_box_get_row_at_y(w.feed, before as i32);
        assert!(!top.is_null());
        let offset = before - f64::from(allocation(top).y);
        assert!(before > 0. && offset >= 0.);
        let key = w.app.borrow().reader_header_key().unwrap();
        let buffer = gtk_text_view_get_buffer(w.reader);
        let toggle = gtk_widget_get_accessible(w.inbox_settings.sender_order);
        assert_eq!(CStr::from_ptr(atk_role_get_name(atk_object_get_role(toggle))), c"check box");
        assert_eq!(CStr::from_ptr(atk_object_get_name(toggle)).to_str().unwrap(),
            StockLabel::SenderAboveSubject.label(linux::captions::catalogs()));
        assert_eq!(gtk_toggle_button_get_active(w.inbox_settings.sender_order), 0);
        assert_row(open, "Fixture subject", "Zoë", 2);
        let names = w.inbox_settings.correspondent_names;
        let names_ax = gtk_widget_get_accessible(names);
        assert_eq!(CStr::from_ptr(atk_role_get_name(atk_object_get_role(names_ax))), c"check box");
        assert_eq!(CStr::from_ptr(atk_object_get_name(names_ax)).to_str().unwrap(),
            StockLabel::ShowCorrespondentNames.label(linux::captions::catalogs()));
        assert_ne!(gtk_toggle_button_get_active(names), 0);
        gtk_button_clicked(names);
        assert_eq!(gtk_toggle_button_get_active(names), 0);
        assert_row(open, "Fixture subject", "zoe@example.invalid", 2);
        assert!(!CStr::from_ptr(atk_object_get_description(gtk_widget_get_accessible(open))).to_str().unwrap().contains("Zoë"));
        gtk_button_clicked(w.inbox_settings.sender_order);
        assert_row(open, "zoe@example.invalid", "Fixture subject", 2);
        gtk_button_clicked(names);
        assert_ne!(gtk_toggle_button_get_active(w.inbox_settings.sender_order), 0);
        assert_row(open, "Zoë", "Fixture subject", 2);
        let combo = w.inbox_settings.preview_lines;
        let combo_ax = gtk_widget_get_accessible(combo);
        assert_eq!(CStr::from_ptr(atk_role_get_name(atk_object_get_role(combo_ax))), c"combo box");
        assert_eq!(CStr::from_ptr(atk_object_get_name(combo_ax)).to_str().unwrap(),
            StockLabel::PreviewLines.label(linux::captions::catalogs()));
        assert_eq!(gtk_combo_box_get_active(combo), 2);
        for lines in [6, 1, 0] {
            gtk_combo_box_set_active(combo, lines);
            assert_eq!(gtk_combo_box_get_active(combo), lines);
            let selected = atk_selection_ref_selection(combo_ax, 0);
            assert!(!selected.is_null());
            assert_eq!(CStr::from_ptr(atk_object_get_name(selected)).to_str().unwrap(), lines.to_string());
            g_object_unref(selected);
            assert_row(open, "Zoë", "Fixture subject", lines);
        }
        let chooser = w.inbox_settings.date_format;
        let ax = gtk_widget_get_accessible(chooser);
        let ids = linux::captions::catalogs();
        assert_eq!(CStr::from_ptr(atk_role_get_name(atk_object_get_role(ax))), c"combo box");
        assert_eq!(CStr::from_ptr(atk_object_get_name(ax)).to_str().unwrap(), StockLabel::DateTimeFormat.label(ids));
        assert_eq!(gtk_combo_box_get_active(chooser), i32::from(InboxDateFormat::Contextual.index()));
        let stamp = w.app.borrow().messages[0].2.timestamp_ms.unwrap();
        let summary = g_object_get_data(open, SUMMARY.as_ptr());
        let date = g_object_get_data(open, DATE_LABEL.as_ptr());
        let mut last = text(date);
        for mode in [InboxDateFormat::Full, InboxDateFormat::Iso] {
            gtk_combo_box_set_active(chooser, i32::from(mode.index()));
            let selected = atk_selection_ref_selection(ax, 0);
            assert!(!selected.is_null());
            assert_eq!(CStr::from_ptr(atk_object_get_name(selected)).to_str().unwrap(), mode.label(ids));
            g_object_unref(selected);
            let expected = Dates::now().with(stamp, mode, CStr::to_owned).unwrap();
            let actual = text(date);
            assert_eq!(actual, expected.to_str().unwrap());
            assert_ne!(actual, last);
            last = actual;
            assert!(CStr::from_ptr(atk_object_get_description(gtk_widget_get_accessible(open))).to_str().unwrap().ends_with(&last));
            assert_eq!(g_object_get_data(open, SUMMARY.as_ptr()), summary);
            assert_eq!(g_object_get_data(open, DATE_LABEL.as_ptr()), date);
        }
        // Force the ordinary clock refresh to republish the ordered description.
        gtk_label_set_text(g_object_get_data(open, DATE_LABEL.as_ptr()), c"old date".as_ptr());
        w.refresh_dates();
        assert_row(open, "Zoë", "Fixture subject", 0);
        assert_eq!(gtk_list_box_get_row_at_index(w.feed, 0), open);
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        assert_eq!(gtk_window_get_focus(root), cursor);
        let after = gtk_adjustment_get_value(adjustment);
        assert_eq!(gtk_list_box_get_row_at_y(w.feed, after as i32), top);
        assert_eq!(after - f64::from(allocation(top).y), offset);
        assert_eq!(w.app.borrow().reader_header_key().unwrap(), key);
        assert_eq!(gtk_text_view_get_buffer(w.reader), buffer);
        assert_eq!(text(w.title), "Fixture subject");
        // Neither the open reader nor its independently browsed feed row changes
        // when only the compact correspondent format is persisted.
        gtk_button_clicked(names);
        assert_row(open, "zoe@example.invalid", "Fixture subject", 0);
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        assert_eq!(gtk_text_view_get_buffer(w.reader), buffer);
        assert_eq!(gtk_window_get_focus(root), cursor);
        let config = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
        let owner = std::fs::File::open(config).unwrap();
        crate::linux_platform::try_exclusive(&owner).unwrap();
        gtk_button_clicked(names);
        assert_eq!(gtk_toggle_button_get_active(names), 0); // save failed; the checkbox and row must agree
        gtk_combo_box_set_active(chooser, i32::from(InboxDateFormat::Contextual.index()));
        assert_eq!(gtk_combo_box_get_active(chooser), i32::from(InboxDateFormat::Iso.index()));
        assert_eq!(text(date), last);
        gtk_combo_box_set_active(combo, 5);
        assert_eq!(gtk_combo_box_get_active(combo), 0);
        assert_row(open, "zoe@example.invalid", "Fixture subject", 0);
        gtk_button_clicked(w.inbox_settings.sender_order); // busy competing writer: roll back the check, not the feed
        assert_ne!(gtk_toggle_button_get_active(w.inbox_settings.sender_order), 0);
        assert!(text(w.status).starts_with("Could not save presentation setting:"));
        assert_row(open, "zoe@example.invalid", "Fixture subject", 0);
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        drop(owner);
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);

        let second = gtk_window_new(0);
        let reopened = Window::new(App::open(&p), second, AsyncReader::new(&p).unwrap());
        reopened.present(second);
        assert_eq!(gtk_combo_box_get_active(reopened.inbox_settings.date_format), i32::from(InboxDateFormat::Iso.index()));
        assert_eq!(text(g_object_get_data(gtk_list_box_get_row_at_index(reopened.feed, 0), DATE_LABEL.as_ptr())), last);
        assert_ne!(gtk_toggle_button_get_active(reopened.inbox_settings.sender_order), 0);
        assert_eq!(gtk_combo_box_get_active(reopened.inbox_settings.preview_lines), 0);
        assert_eq!(gtk_toggle_button_get_active(reopened.inbox_settings.correspondent_names), 0);
        assert_row(gtk_list_box_get_row_at_index(reopened.feed, 0), "zoe@example.invalid", "Fixture subject", 0);
        gtk_widget_destroy(second);
        assert_eq!(std::fs::read(&p).unwrap(), original);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn encrypted_preview_is_localized_in_the_feed_and_removed_from_both_outputs() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::encrypted_preview_is_localized_in_the_feed_and_removed_from_both_outputs"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT;
        ALTER TABLE messages ADD COLUMN preview_type TEXT;
        UPDATE messages SET sender_list='zoe@example.invalid;'||char(1)||'Zoë',preview='Stale private excerpt',
            preview_type='encrypted' WHERE id=10;");
    let profile = f.path();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut w = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let combo = w.inbox_settings.preview_lines;
        connect(combo, c"changed", linux::appearance_changed as *const (), ptr::from_mut(&mut *w).cast());
        w.present(root);
        let read = |row, encrypted| {
            let caption = StockLabel::EncryptedPreview.label(linux::captions::catalogs());
            let painted = text(summary_label(row));
            let description = CStr::from_ptr(atk_object_get_description(gtk_widget_get_accessible(row))).to_str().unwrap();
            assert_eq!(painted, if encrypted { format!("Zoë – {caption}") } else { "Zoë".to_owned() });
            assert_eq!(description.matches(caption).count(), usize::from(encrypted));
            assert!(description.contains("Zoë") && !description.contains("Stale private excerpt"));
            assert_eq!(text(g_object_get_data(row, TITLE.as_ptr())), "Fixture subject");
        };
        let row = gtk_list_box_get_row_at_index(w.feed, 0);
        read(row, true);
        gtk_list_box_select_row(w.feed, row);
        for (lines, encrypted) in [(0, false), (2, true)] {
            gtk_combo_box_set_active(combo, lines);
            assert_eq!(gtk_list_box_get_selected_row(w.feed), row);
            read(row, encrypted);
        }
        // Same physical message, no longer an encrypted preview. The fresh
        // row must not retain its previous visible or accessible placeholder.
        f.exec(c"UPDATE messages SET preview_type='none' WHERE id=10");
        w.refresh_loaded();
        read(gtk_list_box_get_row_at_index(w.feed, 0), false);
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

use crate::linux::service_ui::open_settings_without_service;

#[test]
#[ignore = "requires a private GTK display"]
fn sender_sort_uses_the_current_display_names_and_commits_them_with_the_reordered_page() {
    use crate::store::SortField::{Date, Sender, Subject};
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::sender_sort_uses_the_current_display_names_and_commits_them_with_the_reordered_page"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET sender_list='zulu@example.invalid;'||char(1)||'Alpha' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list) VALUES
          (22,1,'Other',0,0,200,'alpha@example.invalid;'||char(1)||'Zulu'),
          (31,1,'Missing',0,0,300,NULL);
        WITH RECURSIVE n(i) AS (VALUES(1000) UNION ALL SELECT i+1 FROM n WHERE i<1499)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list)
          SELECT i,1,'Other cached mail',0,0,1,'filler@example.invalid' FROM n;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list)
          VALUES(1500,1,'Opaque sender off the current page',0,0,0,x'ff')");
    let path = f.path();
    let mut committed = std::fs::read(&path).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut app = App::open(&path);
        app.select_message(10);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 600);
        let mut w = Box::new(Window::new(app, root, AsyncReader::new(&path).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.async_reader.connect(data).unwrap();
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        let by = w.inbox_settings.sort_by;
        by.connect(data);
        connect(w.inbox_settings.date_order, c"changed", linux::date_order_changed as *const (), data);
        let names = w.inbox_settings.correspondent_names;
        for control in [names, w.inbox_settings.sender_order] {
            connect(control, c"toggled", linux::appearance_changed as *const (), data);
        }
        w.present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        let supported = w.app.borrow().sort_field_available(Sender);
        assert_eq!(supported, w.app.borrow().sort_field_available(Subject)); // genuine OS case comparator
        let ids = |window: &Window| window.app.borrow().messages.iter().filter(|r| matches!(r.0,10|22)).map(|r| r.0).collect::<Vec<_>>();
        if supported {
            let row = |id| {
                let index = w.app.borrow().messages.iter().position(|r| r.0 == id).unwrap();
                gtk_list_box_get_row_at_index(w.feed, index as i32)
            };
            gtk_list_box_select_row(w.feed, row(22));
            open_settings_without_service(&w);
            gtk_button_clicked(w.inbox_settings.sender_order); // expose the very sort key as the AX name
            // An unsupported key outside the painted page can withdraw an
            // initially offered field. Nothing in the accepted page moves.
            assert!(!w.app.borrow().messages.iter().any(|r| r.0 == 1500));
            let highlighted = row(22);
            let visit = w.app.borrow().reader_generation;
            let config = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
            let settings = config.join("presentation.conf");
            let saved = std::fs::read(&settings).unwrap();
            gtk_widget_grab_focus(by.button);
            by.choose_sort(&[Date, Subject, Sender], Date, Sender);
            assert_eq!(text(w.status), crate::store::INVALID_SENDER_ORDER);
            assert!(!w.app.borrow().sort_field_available(Sender));
            assert_eq!(w.shown_alternatives.get(), linux::settings_choice::ALTERNATIVES.map(|field| field == Subject));
            by.inspect_sort(&[Date, Subject], Date, None);
            assert_eq!(w.app.borrow().inbox_sort().field(), Date);
            assert_eq!(gtk_list_box_get_selected_row(w.feed), highlighted);
            assert_eq!(w.app.borrow().reader_generation, visit);
            assert_eq!(std::fs::read(&settings).unwrap(), saved);
            assert_eq!(w.app.borrow().message_id, Some(10));
            assert_eq!(w.app.borrow().body_text(), "Fixture body.");
            assert_eq!(gtk_window_get_focus(root), by.button);
            assert_eq!(std::fs::read(&path).unwrap(), committed);
            // Repair the synthetic source, not its saved settings. A fresh
            // publication can once again offer the now-complete field.
            f.exec(c"DELETE FROM messages WHERE id BETWEEN 1000 AND 1500");
            committed = std::fs::read(&path).unwrap();
            w.refresh_loaded();
            assert!(w.app.borrow().sort_field_available(Sender));
            by.choose_sort(&[Date, Subject, Sender], Date, Sender);
            let label = |id| CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(row(id)))).to_str().unwrap().to_owned();
            assert_eq!(ids(&w), [10,22]);
            assert_eq!(label(10), "Alpha");
            assert_eq!(label(22), "Zulu");
            assert_eq!(label(31), StockLabel::UnknownSender.label(linux::captions::catalogs()));
            gtk_widget_grab_focus(names);
            gtk_button_clicked(names);
            assert_eq!(ids(&w), [22,10]); // same subject/date, reversed only by display-mode policy
            assert_eq!(label(10), "zulu@example.invalid");
            assert_eq!(label(22), "alpha@example.invalid");
            assert_eq!(label(31), StockLabel::UnknownSender.label(linux::captions::catalogs()));
            assert_eq!(w.feed_row_id(gtk_list_box_get_selected_row(w.feed)), Some(22));
            assert_eq!(w.app.borrow().message_id, Some(10));
            assert_eq!(w.app.borrow().body_text(), "Fixture body.");
            assert_eq!(gtk_window_get_focus(root), names);
            let held = row(22);
            let generation = w.app.borrow().reader_generation;
            let lock = std::fs::File::open(config).unwrap();
            crate::linux_platform::try_exclusive(&lock).unwrap();
            gtk_button_clicked(names);
            assert_eq!(gtk_toggle_button_get_active(names), 0);
            assert_eq!(ids(&w), [22,10]);
            assert_eq!(gtk_list_box_get_selected_row(w.feed), held);
            assert_eq!(w.app.borrow().reader_generation, generation);
            assert_eq!(gtk_window_get_focus(root), names);
            assert!(text(w.status).starts_with("Could not save presentation setting:"));
            drop(lock);
            assert_eq!(std::fs::read(&path).unwrap(), committed);
            // A committed external update makes the painted page stale. The
            // source check must fail before a successful settings write too.
            f.exec(c"UPDATE messages SET date=date+1 WHERE id=10");
            committed = std::fs::read(&path).unwrap();
            gtk_button_clicked(names);
            assert_eq!(gtk_toggle_button_get_active(names), 0);
            assert_eq!(ids(&w), [22,10]);
            assert_eq!(gtk_list_box_get_selected_row(w.feed), held);
            assert_eq!(w.app.borrow().reader_generation, generation);
            assert_eq!(gtk_window_get_focus(root), names);
        } else {
            // Even a pref saved on a capable host must not invent an option here.
            let key = linux::pane_prefs::PanePrefs::order_key(&w.app.borrow()).unwrap();
            w.prefs.save_sort(&key, w.app.borrow().inbox_sort().choose(Sender)).unwrap();
        }
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
        let second = gtk_window_new(0);
        let reopened = Window::new(App::open(&path), second, AsyncReader::new(&path).unwrap());
        reopened.present(second);
        if supported {
            assert_eq!(reopened.app.borrow().inbox_sort().field(), Sender);
            assert_eq!(gtk_toggle_button_get_active(reopened.inbox_settings.correspondent_names), 0);
            assert_eq!(ids(&reopened), [22,10]); // initialize names before restoring Sender
        } else {
            assert_eq!(reopened.app.borrow().inbox_sort().field(), Date);
            assert!(!reopened.app.borrow().sort_field_available(Sender));
        }
        gtk_widget_destroy(second);
        assert_eq!(std::fs::read(&path).unwrap(), committed);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn date_order_changes_the_page_not_the_open_message_and_a_refused_write_restores_the_choice() {
    use crate::store::DateOrder;
    unsafe extern "C" {
        fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
        fn g_main_context_find_source_by_id(context: Widget, id: u32) -> Widget;
        fn g_source_set_ready_time(source: Widget, monotonic_usec: i64);
    }
    unsafe extern "C" fn heard(_: Widget, message: *const c_char, data: Widget) {
        (&*data.cast::<std::cell::RefCell<Vec<String>>>()).borrow_mut()
            .push(CStr::from_ptr(message).to_string_lossy().into_owned());
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::date_order_changes_the_page_not_the_open_message_and_a_refused_write_restores_the_choice"), &f) { return; }
    f.populate();
    // A stripped/incompatible thread relation cannot authenticate a Subject
    // boundary; the ordinary physical date order is still usable.
    f.exec(c"CREATE TABLE threads(incompatible INTEGER);
        INSERT INTO messages VALUES(12,1,'Earlier',0,0,1000,NULL,NULL)");
    let p = f.path();
    let before = std::fs::read(&p).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut app = App::open(&p);
        app.select_message(10);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 680);
        let mut w = Box::new(Window::new(app, root, AsyncReader::new(&p).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        let combo = w.inbox_settings.date_order;
        w.async_reader.connect(data).unwrap();
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        connect(combo, c"changed", linux::date_order_changed as *const (), data);
        let status_ax = gtk_widget_get_accessible(w.status);
        let announcements = std::cell::RefCell::new(Vec::<String>::new());
        let supported = linux::gtk::has_announcement();
        if supported {
            connect(status_ax, c"announcement", heard as *const (), ptr::from_ref(&announcements).cast_mut().cast());
        }
        w.present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        let ids = || w.app.borrow().messages.iter().map(|r| r.0).collect::<Vec<_>>();
        assert_eq!(ids(), [10,12]);
        let old_key = w.app.borrow().reader_header_key().unwrap();
        gtk_list_box_select_row(w.feed, gtk_list_box_get_row_at_index(w.feed, 1));
        // A hidden Settings action cannot dispatch Change into this account.
        gtk_combo_box_set_active(combo, 1);
        assert_eq!(gtk_combo_box_get_active(combo), 0);
        assert!(announcements.borrow().is_empty() && gtk_widget_get_mapped(w.status) == 0);
        // Open the real popup but omit its *independent* service-status query.
        open_settings_without_service(&w);
        assert_eq!(gtk_widget_get_mapped(w.inbox_settings.sort_by.button), 0); // no eligible alternative
        assert_ne!(gtk_widget_get_mapped(combo), 0);
        gtk_widget_grab_focus(combo);
        let menu_focus = gtk_window_get_focus(root);
        assert!(!menu_focus.is_null() && (menu_focus == combo || gtk_widget_is_ancestor(menu_focus, combo) != 0));
        gtk_combo_box_set_active(combo, 1);
        assert_eq!(ids(), [12,10]);
        let feedback = StockLabel::SortEarliest.label(linux::captions::catalogs());
        assert_ne!(gtk_widget_get_mapped(w.status), 0);
        assert_eq!(text(w.status), feedback);
        assert_eq!(CStr::from_ptr(atk_object_get_name(status_ax)).to_bytes(), feedback.as_bytes());
        assert!(w.app.borrow().status.is_empty()); // Not a mailbox or reader error.
        if supported { assert_eq!(announcements.borrow().as_slice(), [feedback]); }
        assert_eq!(w.open_index.get(), 1);
        assert_eq!(w.app.borrow().message_id, Some(10));
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while w.app.borrow().reader_header_key().is_none() {
            assert!(std::time::Instant::now() < deadline, "reordered reader was not delivered");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
        }
        let key = w.app.borrow().reader_header_key().unwrap();
        assert_ne!(key, old_key);
        assert_eq!(w.app.borrow().body_text(), "Fixture body.");
        let cursor = gtk_list_box_get_selected_row(w.feed);
        let same = w.app.borrow().inbox_sort();
        linux::change_inbox_sort(&w, same, None).unwrap();
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        if linux::sort_feedback::source(w.status) != 0 { assert_eq!(text(w.status), feedback); }
        else { assert_eq!(gtk_widget_get_mapped(w.status), 0); } // Short feedback can already have expired.
        if supported { assert_eq!(announcements.borrow().as_slice(), [feedback]); }
        assert_eq!(w.feed_row_id(cursor), Some(12));
        assert_eq!(gtk_window_get_focus(root), menu_focus);
        assert_eq!(w.app.borrow().date_order(), DateOrder::EarliestFirst);
        let a = gtk_widget_get_accessible(combo);
        assert_eq!(CStr::from_ptr(atk_object_get_name(a)).to_str().unwrap(), StockLabel::SortDate.label(linux::captions::catalogs()));
        let selected = atk_selection_ref_selection(a, 0);
        assert_eq!(CStr::from_ptr(atk_object_get_name(selected)).to_str().unwrap(), StockLabel::SortEarliest.label(linux::captions::catalogs()));
        g_object_unref(selected);
        let config = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
        let lock = std::fs::File::open(&config).unwrap();
        crate::linux_platform::try_exclusive(&lock).unwrap();
        gtk_combo_box_set_active(combo, 0);
        assert_eq!(gtk_combo_box_get_active(combo), 1);
        assert_eq!(ids(), [12,10]);
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        assert_eq!(gtk_window_get_focus(root), menu_focus);
        let failure = text(w.status);
        assert!(failure.starts_with("Could not save presentation setting:"));
        drop(lock);
        // Successful explicit sorts don't replace an outstanding primary notice.
        for order in [0, 1] {
            gtk_combo_box_set_active(combo, order);
            assert_eq!(gtk_combo_box_get_active(combo), order);
            assert_eq!(text(w.status), failure);
            assert_eq!(gtk_window_get_focus(root), menu_focus);
        }
        w.refresh_loaded();
        assert_eq!(linux::sort_feedback::source(w.status), 0);
        if supported { assert_eq!(announcements.borrow().as_slice(), [feedback]); }
        let current = || linux::sort_feedback::source(w.status);
        let find = |id| g_main_context_find_source_by_id(ptr::null_mut(), id);
        gtk_combo_box_set_active(combo, 0);
        let replaced = current();
        assert_ne!(replaced, 0);
        gtk_combo_box_set_active(combo, 1);
        let fresh = current();
        assert!(fresh != 0 && fresh != replaced && find(replaced).is_null());
        assert_eq!(text(w.status), feedback);
        // Dispatch the actual one-shot immediately without a wall-clock sleep.
        g_source_set_ready_time(find(fresh), 0);
        while current() == fresh {
            assert_ne!(g_main_context_iteration(ptr::null_mut(), 0), 0);
        }
        assert!(find(fresh).is_null() && text(w.status).is_empty() && gtk_widget_get_mapped(w.status) == 0);
        assert_eq!(gtk_window_get_focus(root), menu_focus);
        gtk_combo_box_set_active(combo, 0);
        let superseded = current();
        assert_ne!(superseded, 0);
        w.set_notice("Foreground fixture error");
        assert!(find(superseded).is_null() && current() == 0);
        gtk_combo_box_set_active(combo, 1); // Keep the persisted order, not a replacement caption.
        assert_eq!(text(w.status), "Foreground fixture error");
        assert_eq!(gtk_window_get_focus(root), menu_focus);
        if supported { assert_eq!(announcements.borrow().len(), 4); }
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
        let second = gtk_window_new(0);
        let reopened = Window::new(App::open(&p), second, AsyncReader::new(&p).unwrap());
        reopened.present(second);
        assert_eq!(gtk_combo_box_get_active(reopened.inbox_settings.date_order), 1);
        assert!(linux::sort_feedback::source(reopened.status) == 0 && gtk_widget_get_mapped(reopened.status) == 0);
        assert_eq!(reopened.app.borrow().messages[0].0, 12);
        let next = reopened.app.borrow().inbox_sort().with_order(DateOrder::LatestFirst);
        linux::change_inbox_sort(&reopened, next, None).unwrap();
        let destroying = linux::sort_feedback::source(reopened.status);
        assert_ne!(destroying, 0);
        gtk_widget_destroy(second);
        assert!(find(destroying).is_null()); // No callback into a dismantled window.
        assert_eq!(std::fs::read(&p).unwrap(), before);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn arrival_field_and_feed_reverse_reorder_the_real_page_but_not_the_reader() {
    use crate::catalog::SortFieldLabels as _;
    use crate::store::{SortField, DateOrder};
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::arrival_field_and_feed_reverse_reorder_the_real_page_but_not_the_reader"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN internal_date INTEGER;
        UPDATE messages SET internal_date=300 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,internal_date)
            VALUES(22,1,'B',0,0,200,500),(31,1,'A',0,0,300,100);");
    let p = f.path();
    let original = std::fs::read(&p).unwrap();
    unsafe {
        unsafe extern "C" {
            fn gtk_window_present(window: Widget);
            fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        }
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut a = App::open(&p);
        a.select_message(10);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(a, root, AsyncReader::new(&p).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.async_reader.connect(data).unwrap();
        reader_back::connect(root, data);
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        let by = w.inbox_settings.sort_by;
        let direction = w.inbox_settings.date_order;
        by.connect(data);
        connect(direction, c"changed", linux::date_order_changed as *const (), data);
        w.present(root);
        gtk_window_present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        let ids = || w.app.borrow().messages.iter().map(|r| r.0).collect::<Vec<_>>();
        assert_eq!(ids(), [10,31,22]); // sent date, not arrival
        gtk_list_box_select_row(w.feed, gtk_list_box_get_row_at_index(w.feed, 2));
        open_settings_without_service(&w);
        assert_ne!(gtk_widget_get_mapped(by.button), 0);
        gtk_combo_box_set_active(direction, 1);
        assert_eq!(ids(), [22,31,10]);
        let has_subject = w.app.borrow().sort_field_available(SortField::Subject);
        let fields: &[SortField] = if has_subject { &[SortField::Date, SortField::Arrival, SortField::Subject] }
            else { &[SortField::Date, SortField::Arrival] };
        by.choose_sort(fields, SortField::Date, SortField::Arrival);
        assert_eq!(w.app.borrow().inbox_sort().field(), SortField::Arrival);
        assert_eq!(gtk_combo_box_get_active(direction), 0); // independent default
        assert_eq!(ids(), [22,10,31]); // the oldest sent message arrived last
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(direction))).to_str().unwrap(),
            StockLabel::SortArrival.label(linux::captions::catalogs()));
        by.choose_sort(fields, SortField::Arrival, SortField::Arrival);
        assert_eq!(ids(), [31,10,22]); // deliberate checked field vs redraw
        by.choose_sort(fields, SortField::Arrival, SortField::Arrival);
        assert_eq!(ids(), [22,10,31]);
        if has_subject {
            // Alphabetical by the stored subject (A, B, Fixture subject), not
            // received or sent chronology. Keep the open reader and independent
            // feed cursor; a rejected reverse may not even replace its native row.
            gtk_widget_grab_focus(by.button);
            by.choose_sort(fields, SortField::Arrival, SortField::Subject);
            let subject = SortField::Subject;
            let ids_locale = linux::captions::catalogs();
            let alpha_label = |order| {
                let ax = gtk_widget_get_accessible(direction);
                assert_eq!(CStr::from_ptr(atk_object_get_name(ax)).to_str().unwrap(), subject.label().label(ids_locale));
                let value = atk_selection_ref_selection(ax, 0);
                assert!(!value.is_null());
                assert_eq!(CStr::from_ptr(atk_object_get_name(value)).to_str().unwrap(), subject.direction_label(order).label(ids_locale));
                g_object_unref(value);
            };
            assert_eq!(ids(), [31,22,10]);
            alpha_label(DateOrder::LatestFirst);
            assert_eq!(gtk_window_get_focus(root), by.button);
            let cursor = gtk_list_box_get_selected_row(w.feed);
            assert_eq!(w.feed_row_id(cursor), Some(22));
            assert_eq!(w.app.borrow().message_id, Some(10));
            let config = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
            let lock = std::fs::File::open(config).unwrap();
            crate::linux_platform::try_exclusive(&lock).unwrap();
            let generation = w.app.borrow().reader_generation;
            gtk_combo_box_set_active(direction, 1);
            assert!(text(w.status).starts_with("Could not save presentation setting:"));
            assert_eq!(w.app.borrow().reader_generation, generation);
            assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
            assert_eq!(gtk_window_get_focus(root), by.button);
            assert_eq!(ids(), [31,22,10]);
            alpha_label(DateOrder::LatestFirst);
            drop(lock);
            by.choose_sort(fields, subject, subject); // deliberate checked item reverses
            assert_eq!(ids(), [10,22,31]);
            alpha_label(DateOrder::EarliestFirst);
            assert_eq!(w.app.borrow().body_text(), "Fixture body.");
            by.choose_sort(fields, subject, SortField::Arrival);
            assert_eq!(ids(), [22,10,31]); // restore that field's independent direction
        }
        gtk_widget_grab_focus(by.button);
        let before = w.app.borrow().inbox_sort();
        for key in ['i','o'] { reader_back::emit_key(root, u32::from(key), 0); }
        assert_eq!(w.app.borrow().inbox_sort(), before); // chooser owns these keys
        gtk_toggle_button_set_active(w.settings, 0);
        gtk_widget_grab_focus(w.reader);
        for key in ['o','i'] { reader_back::emit_key(root, u32::from(key), 0); }
        assert_eq!(w.app.borrow().inbox_sort(), before); // reader text is not the feed
        assert_eq!(gtk_window_get_focus(root), w.reader);
        let cursor = gtk_list_box_get_selected_row(w.feed);
        gtk_widget_grab_focus(cursor);
        let until = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while gtk_widget_has_focus(cursor) == 0 {
            assert!(std::time::Instant::now()<until, "feed did not receive focus");
            g_main_context_iteration(ptr::null_mut(), 0);
        }
        reader_back::emit_key(root, u32::from('i'), 0);
        reader_back::emit_key(root, u32::from('i'), 0); // held, no release
        assert_eq!(ids(), [31,10,22]);
        assert_eq!(w.app.borrow().inbox_sort().order(), DateOrder::EarliestFirst);
        assert_eq!(w.app.borrow().message_id, Some(10));
        assert_eq!(w.feed_row_id(gtk_list_box_get_selected_row(w.feed)), Some(22));
        assert_eq!(w.feed_row_id(gtk_window_get_focus(root)), Some(22));
        assert_eq!(w.app.borrow().body_text(), "Fixture body.");
        // The two physical keys latch independently. A refused cycle must not
        // publish a row or claim that focus/highlight changed. A synthetic X11
        // release/press pair at the same server time is still one held key.
        let sort = w.app.borrow().inbox_sort();
        let held = gtk_window_get_focus(root);
        let generation = w.app.borrow().reader_generation;
        let o = u32::from('o');
        reader_back::emit_key_at(root, o, 4, 9, true); // Ctrl+O is not this command
        assert_eq!(w.app.borrow().inbox_sort(), sort);
        let config = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
        let lock = std::fs::File::open(config).unwrap();
        crate::linux_platform::try_exclusive(&lock).unwrap();
        reader_back::emit_key_at(root, o, 0, 10, true);
        assert!(text(w.status).starts_with("Could not save presentation setting:"));
        drop(lock);
        reader_back::emit_key_at(root, o, 0, 11, true);
        reader_back::emit_key_at(root, o, 0, 12, false);
        reader_back::emit_key_at(root, o, 0, 12, true);
        assert_eq!(w.app.borrow().inbox_sort(), sort);
        assert_eq!(w.app.borrow().reader_generation, generation);
        assert_eq!(gtk_list_box_get_selected_row(w.feed), held);
        assert_eq!(gtk_window_get_focus(root), held);
        reader_back::emit_key_at(root, o, 0, 13, false);
        reader_back::emit_key_at(root, o, 0, 14, true);
        let cycled = if has_subject { SortField::Subject } else { SortField::Date };
        assert_eq!(w.app.borrow().inbox_sort(), sort.choose(cycled));
        assert_eq!(ids(), if has_subject { [10,22,31] } else { [22,31,10] });
        assert_eq!(w.app.borrow().message_id, Some(10));
        assert_eq!(w.feed_row_id(gtk_list_box_get_selected_row(w.feed)), Some(22));
        assert_eq!(w.feed_row_id(gtk_window_get_focus(root)), Some(22));
        // The menu reads the actual keyboard publication, and switching back
        // remembers Arrival's independent reversed order across reopening.
        gtk_toggle_button_set_active(w.settings, 1);
        by.choose_sort(fields, cycled, SortField::Arrival);
        assert_eq!(w.app.borrow().inbox_sort(), sort);
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
        let second = gtk_window_new(0);
        let restored = Window::new(App::open(&p), second, AsyncReader::new(&p).unwrap());
        restored.present(second);
        assert_eq!(restored.app.borrow().inbox_sort().field(), SortField::Arrival);
        assert_eq!(gtk_combo_box_get_active(restored.inbox_settings.date_order), 1);
        assert_eq!(restored.app.borrow().messages[0].0, 31);
        gtk_widget_destroy(second);
        assert_eq!(std::fs::read(&p).unwrap(), original);
    }
}

// This fixture has no answer/forward status, so the title is a direct
// child of the headline and the clip is its only drawing area.
unsafe fn mounted_clips(row: Widget) -> usize {
    unsafe extern "C" {
        fn gtk_widget_get_parent(widget: Widget) -> Widget;
        fn gtk_drawing_area_get_type() -> usize;
        fn g_type_check_instance_is_a(widget: Widget, ty: usize) -> i32;
    }
    unsafe extern "C" fn inspect(child: Widget, out: Widget) {
        if g_type_check_instance_is_a(child, gtk_drawing_area_get_type()) != 0 && gtk_widget_get_mapped(child) != 0 {
            *out.cast::<usize>() += 1;
        }
    }
    let mut count = 0usize;
    gtk_container_foreach(gtk_widget_get_parent(g_object_get_data(row, TITLE.as_ptr())), inspect, ptr::from_mut(&mut count).cast());
    count
}

#[test]
#[ignore = "requires a private GTK display"]
fn flag_sort_offers_only_physical_fields_and_rebinds_direction_in_place() {
    use crate::store::SortField::{Date, Subject, Starred, Unread, Attachment};
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::flag_sort_offers_only_physical_fields_and_rebinds_direction_in_place"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        ALTER TABLE messages ADD COLUMN attachment_count INTEGER;
        ALTER TABLE messages ADD COLUMN flagged INTEGER;
        ALTER TABLE messages ADD COLUMN uid TEXT;
        UPDATE messages SET read=1,flagged=0,uid='ten' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read,flagged,uid)
            VALUES(22,1,'Earlier unread',0,0,200,0,0,'twenty-two'),
                  (31,1,'Starred',0,0,300,1,1,'thirty-one');
        UPDATE messages SET attachment_count=CASE id WHEN 10 THEN 1 WHEN 22 THEN 2 END;");
    let path = f.path();
    let before = std::fs::read(&path).unwrap();
    unsafe {
        unsafe extern "C" {
            fn gtk_window_present(window: Widget);
            fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        }
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut app = App::open(&path);
        app.select_message(10);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(app, root, AsyncReader::new(&path).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.async_reader.connect(data).unwrap();
        reader_back::connect(root, data);
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        let by = w.inbox_settings.sort_by;
        let direction = w.inbox_settings.date_order;
        by.connect(data);
        connect(direction, c"changed", linux::date_order_changed as *const (), data);
        w.present(root);
        gtk_window_present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        gtk_list_box_select_row(w.feed, gtk_list_box_get_row_at_index(w.feed, 2));
        open_settings_without_service(&w);
        let ids = || w.app.borrow().messages.iter().map(|r| r.0).collect::<Vec<_>>();
        let check = |order: StockLabel| {
            let selection = atk_selection_ref_selection(gtk_widget_get_accessible(direction), 0);
            assert!(!selection.is_null());
            assert_eq!(CStr::from_ptr(atk_object_get_name(selection)).to_str().unwrap(), order.label(linux::captions::catalogs()));
            g_object_unref(selection);
            assert_eq!(w.app.borrow().message_id, Some(10));
            assert_eq!(w.feed_row_id(gtk_list_box_get_selected_row(w.feed)), Some(22));
        };
        let fields: &[_] = if w.app.borrow().sort_field_available(Subject) { &[Date, Subject, Starred, Unread, Attachment] }
            else { &[Date, Starred, Unread, Attachment] }; // independent of absent internal_date
        by.choose_sort(fields, Date, Unread);
        assert_eq!(ids(), [22,10,31]);
        check(StockLabel::SortUnreadFirst);
        gtk_combo_box_set_active(direction, 1);
        assert_eq!(ids(), [10,31,22]);
        check(StockLabel::SortUnreadLast);
        by.choose_sort(fields, Unread, Starred);
        assert_eq!(ids(), [31,10,22]);
        check(StockLabel::SortStarredFirst);
        by.choose_sort(fields, Starred, Starred);
        assert_eq!(ids(), [10,22,31]);
        check(StockLabel::SortStarredLast);
        by.choose_sort(fields, Starred, Unread);
        check(StockLabel::SortUnreadLast); // switching fields remembers both directions
        assert_eq!(ids(), [10,31,22]);
        gtk_widget_grab_focus(by.button);
        by.choose_sort(fields, Unread, Attachment);
        let verify = |expected: &[(i64, bool)]| {
            assert_eq!(w.app.borrow().messages.len(), expected.len());
            for (i, &(id, attached)) in expected.iter().enumerate() {
                let row = gtk_list_box_get_row_at_index(w.feed, i as i32);
                assert_eq!(w.feed_row_id(row), Some(id));
                assert_eq!(mounted_clips(row), usize::from(attached), "paperclip for {id}");
            }
            assert_eq!(w.app.borrow().message_id, Some(10));
            assert_eq!(w.app.borrow().body_text(), "Fixture body.");
            assert_eq!(w.feed_row_id(gtk_list_box_get_selected_row(w.feed)), Some(22));
            assert_eq!(gtk_window_get_focus(root), by.button);
        };
        // Counts 1 and 2 form ONE group; descending Date, not count,
        // puts the newer single-attachment message first.
        verify(&[(10,true),(22,true),(31,false)]);
        check(StockLabel::SortAttachmentsFirst);
        assert_eq!(std::fs::read(&path).unwrap(), before);
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while w.app.borrow().reader_header_key().is_none() {
            assert!(std::time::Instant::now() < deadline, "attachment sort lost the reader");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
        }
        let cursor = gtk_list_box_get_selected_row(w.feed);
        let generation = w.app.borrow().reader_generation;
        // Like Android Cursor.getInt(), the last physical INTEGER narrows to 1.
        f.exec(c"UPDATE messages SET attachment_count=CASE id WHEN 10 THEN 0 WHEN 22 THEN 2 WHEN 31 THEN 4294967297 END;");
        let changed_source = std::fs::read(&path).unwrap();
        let refused = w.app.borrow().store.as_ref().unwrap().check_page_version().unwrap_err();
        gtk_combo_box_set_active(direction, 1); // stale revision refuses reverse
        assert_eq!(text(w.status), refused);
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        assert_eq!(w.app.borrow().reader_generation, generation);
        assert_eq!(w.app.borrow().inbox_sort().order(), crate::store::DateOrder::LatestFirst);
        check(StockLabel::SortAttachmentsFirst);
        verify(&[(10,true),(22,true),(31,false)]); // neither icon nor placement changes before reload
        w.refresh_using(|app| app.reload_local_account(true)).unwrap();
        verify(&[(31,true),(22,true),(10,false)]);
        by.choose_sort(fields, Attachment, Attachment);
        verify(&[(10,false),(31,true),(22,true)]);
        check(StockLabel::SortAttachmentsLast);
        let mut reopened = App::open(&path);
        w.prefs.restore_account(&mut reopened);
        assert_eq!(reopened.inbox_sort(), w.app.borrow().inbox_sort());
        assert_eq!(reopened.messages.iter().map(|r| r.0).collect::<Vec<_>>(), [10,31,22]);
        drop(reopened);
        by.choose_sort(fields, Attachment, Unread);
        check(StockLabel::SortUnreadLast);
        assert_eq!(ids(), [10,31,22]);
        gtk_toggle_button_set_active(w.settings, 0);
        let focused = gtk_list_box_get_selected_row(w.feed);
        gtk_widget_grab_focus(focused);
        let until = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while gtk_widget_has_focus(focused) == 0 {
            assert!(std::time::Instant::now() < until, "feed did not receive focus");
            g_main_context_iteration(ptr::null_mut(), 0);
        }
        reader_back::emit_key(root, u32::from('i'), 0);
        assert_eq!(ids(), [22,10,31]);
        assert_eq!(w.app.borrow().message_id, Some(10));
        assert_eq!(w.feed_row_id(gtk_window_get_focus(root)), Some(22));
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
        let other = gtk_window_new(0);
        let restored = Window::new(App::open(&path), other, AsyncReader::new(&path).unwrap());
        restored.present(other);
        assert_eq!(restored.app.borrow().inbox_sort().field(), Unread);
        assert_eq!(gtk_combo_box_get_active(restored.inbox_settings.date_order), 0);
        gtk_widget_destroy(other);
        assert_eq!(std::fs::read(&path).unwrap(), changed_source);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn arrivals_follow_top_or_keep_the_visible_message_and_one_pixel_offset() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::arrivals_follow_top_or_keep_the_visible_message_and_one_pixel_offset"), &f) { return; }
    f.populate();
    f.exec(c"WITH RECURSIVE a(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM a WHERE n<60)
        INSERT INTO messages(id,folder_id,subject,date,deleted,empty)
        SELECT 100+n,1,'Inbox',100000-n,0,0 FROM a UNION ALL SELECT 200+n,2,'Archive',100000-n,0,0 FROM a;");
    let path = f.path();
    unsafe {
        unsafe extern "C" {
            fn g_main_context_iteration(context: Widget, block: i32) -> i32;
            fn gtk_window_present(window: Widget);
            fn gtk_adjustment_get_page_size(adjustment: Widget) -> f64;
        }
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(App::open(&path), root, AsyncReader::new(&path).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        connect(w.feed, c"row-activated", linux::message_chosen as *const (), data);
        w.present(root);
        gtk_window_present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        let adj = gtk_list_box_get_adjustment(w.feed);
        let expect = |id, offset| {
            let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
            loop {
                while g_main_context_iteration(ptr::null_mut(), 0) != 0 {}
                let y = gtk_adjustment_get_value(adj);
                let row = gtk_list_box_get_row_at_y(w.feed, y as i32);
                if !row.is_null() && allocation(row).height > 1 && w.feed_row_id(row) == Some(id)
                    && y - f64::from(allocation(row).y) == offset { break; }
                assert!(std::time::Instant::now() < deadline, "expected message {id} at pixel offset {offset}, got {:?} at adjustment {y}", w.feed_row_id(row));
                std::thread::sleep(std::time::Duration::from_millis(2));
            }
            assert!(w.app.borrow().message_id.is_none());
        };
        // A retained keyboard selection away from the viewport is not actual focus.
        let offscreen = gtk_list_box_get_row_at_index(w.feed, 35);
        gtk_list_box_select_row(w.feed, offscreen);
        gtk_widget_grab_focus(w.settings);
        assert_eq!(gtk_window_get_focus(root), w.settings);
        gtk_adjustment_set_value(adj, 0.);
        expect(10, 0.);
        f.exec(c"INSERT INTO messages(id,folder_id,subject,date,deleted,empty) VALUES(301,1,'First arrival',1800000000,0,0)");
        w.refresh_loaded();
        expect(301, 0.);
        gtk_adjustment_set_value(adj, 1.);
        expect(301, 1.);
        f.exec(c"INSERT INTO messages(id,folder_id,subject,date,deleted,empty) VALUES(302,1,'Second arrival',1900000000,0,0)");
        w.refresh_loaded();
        expect(301, 1.);
        // A pending arrival belongs to the original folder. A user scroll in Archive
        // must survive the Inbox allocation that was queued before the switch.
        f.exec(c"INSERT INTO messages(id,folder_id,subject,date,deleted,empty) VALUES(303,1,'Third arrival',2000000000,0,0)");
        w.refresh_loaded();
        let archive = w.app.borrow().folders.iter().position(|row| row.id == 2).unwrap();
        w.choose_folder(archive as i32, true);
        gtk_adjustment_set_value(adj, 5.);
        expect(201, 5.);

        // Start exactly at the top with an actually focused, fully visible row near
        // the bottom. Focus acquisition may scroll by itself, so re-establish and
        // verify the initial viewport after grabbing focus.
        gtk_adjustment_set_value(adj, 0.);
        let height = gtk_adjustment_get_page_size(adj);
        let bottom = gtk_list_box_get_row_at_y(w.feed, height as i32 - 1);
        assert!(!bottom.is_null() && gtk_list_box_row_get_index(bottom) > 1);
        let row = gtk_list_box_get_row_at_index(w.feed, gtk_list_box_row_get_index(bottom) - 1);
        let focused = w.feed_row_id(row).unwrap();
        gtk_widget_grab_focus(row);
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while gtk_widget_has_focus(row) == 0 {
            assert!(std::time::Instant::now() < deadline, "feed row did not acquire keyboard focus");
            g_main_context_iteration(ptr::null_mut(), 0);
        }
        gtk_adjustment_set_value(adj, 0.);
        expect(201, 0.);
        assert_eq!(gtk_window_get_focus(root), row);
        assert!(allocation(row).y > 0 && f64::from(allocation(row).y + allocation(row).height) <= height);
        f.exec(c"WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<50)
            INSERT INTO messages(id,folder_id,subject,date,deleted,empty)
            SELECT 400+i,2,'Archive arrival',2100000000+i,0,0 FROM n");
        w.refresh_loaded();
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(3);
        loop {
            while g_main_context_iteration(ptr::null_mut(), 0) != 0 {}
            let index = w.app.borrow().messages.iter().position(|message| message.0 == focused).unwrap();
            let row = gtk_list_box_get_row_at_index(w.feed, index as i32);
            let y = gtk_adjustment_get_value(adj);
            let a = allocation(row);
            if gtk_widget_has_focus(row) != 0 && gtk_window_get_focus(root) == row && a.height > 1 && y > 0.
                && f64::from(a.y) >= y && f64::from(a.y + a.height) <= y + gtk_adjustment_get_page_size(adj) { break; }
            assert!(std::time::Instant::now() < deadline, "the surviving focused row must remain visible");
            std::thread::sleep(std::time::Duration::from_millis(2));
        }
        assert!(w.app.borrow().message_id.is_none());
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
