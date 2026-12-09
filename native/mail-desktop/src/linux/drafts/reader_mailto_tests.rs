//! Real GtkTreeView activation and GtkPopover dismissal into the existing editor.
use super::*;
use crate::{linux::{self, async_reader::AsyncReader, reader_back, SinglePane, Window}, reader_load::ReadResult,
    tests::Fixture, App, ReaderDocument};

unsafe extern "C" {
    fn gtk_menu_button_get_popover(button: Widget) -> Widget;
    fn gtk_tree_view_get_model(tree: Widget) -> Widget;
    fn atk_table_ref_at(table: Widget, row: i32, column: i32) -> Widget;
    fn atk_table_get_n_columns(table: Widget) -> i32;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn atk_text_get_text(text: Widget, start: i32, end: i32) -> *mut c_char;
    fn gtk_tree_path_new_from_indices(first: i32, ...) -> Widget;
    fn gtk_tree_path_free(path: Widget);
    fn gtk_tree_view_row_activated(tree: Widget, path: Widget, column: Widget);
    fn gtk_tree_view_get_column(tree: Widget, n: i32) -> Widget;
    fn g_main_context_iteration(context: Widget, block: i32) -> i32;
}

const HTML: &str = r#"<a href="https://example.invalid/public">Same</a>
<a href="mailto:one%2Btag@example.invalid?cc=two@example.invalid&amp;subject=Local%20draft&amp;body=Line%201%0D%0ALine%202">Same</a>
<a href="mailto:%C3%89lodie@example.invalid?bcc=hidden@example.invalid">Same</a>
<a href="mailto:?to=query@example.invalid&amp;cc=secret@example.invalid">Same</a>
<a href="https://catalog.invalid/list">Contact: MaIlTo:?bcc=private@example.invalid</a>
<a href="mailto:safe@example.invalid">Email: mai&#x2066;lto:?body=private</a>"#;

#[test]
#[ignore = "requires a private GTK display"]
fn chooser_rechecks_the_mailto_after_popdown_before_opening_the_unsent_editor() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::chooser_rechecks_the_mailto_after_popdown_before_opening_the_unsent_editor"), &f) { return; }
    f.populate();
    f.exec(&CString::new(format!("UPDATE message_parts SET mime_type='text/html',data=CAST('{HTML}' AS BLOB) WHERE id=20")).unwrap());
    struct Hook { window: *const Window, replace: Cell<bool> }
    unsafe extern "C" fn removed(_: Widget, _: Widget, data: Widget) {
        let h = &*data.cast::<Hook>();
        if !h.replace.replace(false) { return; }
        // The exact same URI, row index, display caption, DB and ReadRequest
        // do not grant a posted action authority on a newer body publication.
        let mut app = (*h.window).app.borrow_mut();
        let result = ReadResult { request: app.reader_header_key().unwrap(), source: app.source_file.clone(),
            scene: ReaderDocument::from_html(HTML).map_err(String::from), reply: None, recipients: None, forward: None };
        assert!(app.finish_reader(result));
    }
    unsafe fn until(f: impl Fn() -> bool) {
        let end = std::time::Instant::now() + std::time::Duration::from_secs(3);
        while !f() {
            assert!(std::time::Instant::now() < end, "link chooser or editor did not settle");
            if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
        }
    }

    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let bytes = std::fs::read(f.path()).unwrap();
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.reader_links.connect(data);
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        w.app.borrow_mut().select_message(10);
        w.single.set(SinglePane::Reader);
        w.present(root);
        gtk_window_present(root);
        linux::first_launch_tests::resize(root, &w, 1100);
        until(|| gtk_window_is_active(root) != 0);
        let button = w.reader_links.button;
        let popup = gtk_menu_button_get_popover(button);
        let tree = gtk_bin_get_child(gtk_bin_get_child(popup));
        let path = gtk_tree_path_new_from_indices(1, -1i32);
        let activate = |check_cells: bool| {
            gtk_toggle_button_set_active(button, 1);
            until(|| gtk_widget_get_mapped(tree) != 0);
            if check_cells {
                let table = gtk_widget_get_accessible(tree);
                assert_eq!(atk_table_get_n_columns(table), 1); // exact URI column is not presented
                let compose = L::Compose.label(catalogs());
                for (row, expected) in [
                    (1, format!("{compose} — one+tag@example.invalid — Same")),
                    (2, format!("{compose} — Élodie@example.invalid — Same")),
                    (3, format!("{compose} — Same")),
                    (4, "catalog.invalid".to_owned()),
                    (5, format!("{compose} — safe@example.invalid")),
                ] {
                    let cell = atk_table_ref_at(table, row, 0);
                    assert!(!cell.is_null());
                    let name = atk_object_get_name(cell);
                    assert!(!name.is_null());
                    assert_eq!(CStr::from_ptr(name).to_bytes(), expected.as_bytes());
                    let text = atk_text_get_text(cell, 0, -1);
                    assert!(!text.is_null());
                    assert_eq!(CStr::from_ptr(text).to_bytes(), expected.as_bytes());
                    g_free(text.cast());
                    g_object_unref(cell);
                }
                assert!(!w.drafts.has_live_editor());
            }
            gtk_tree_view_row_activated(tree, path, gtk_tree_view_get_column(tree, 0));
            until(|| gtk_widget_get_mapped(popup) == 0);
        };
        let before = {
            let app = w.app.borrow();
            let byte = app.reader.links[1].start;
            let offer = app.offer_reader_link_at(byte).unwrap();
            assert_eq!(app.offer_reader_link(1).as_ref(), Some(&offer));
            offer
        };
        let hook = Hook { window: ptr::from_ref(&*w), replace: Cell::new(true) };
        connect(gtk_tree_view_get_model(tree), c"row-deleted", removed as *const (), ptr::from_ref(&hook).cast_mut().cast());
        activate(true);
        assert!(!hook.replace.get() && !w.drafts.has_live_editor());
        assert_ne!(w.app.borrow().offer_reader_link(1).as_ref(), Some(&before));
        // A pressed inline link from that retired publication cannot dispatch either.
        assert!(!linux::reader_links::activate_offer(&w, &before, 0));
        assert!(w.app.borrow().offer_link_copy(0).is_some() && w.app.borrow().offer_link_copy(1).is_some());
        activate(false);
        until(|| w.drafts.has_live_editor());
        let body_entry = w.drafts.editor.borrow().as_ref().unwrap().inputs[4];
        until(|| gtk_widget_has_focus(body_entry) != 0); // recipient and subject already supplied
        {
            let editors = w.drafts.editor.borrow();
            let e = editors.as_ref().unwrap();
            assert_editor_title(e, crate::catalog::StockLabel::ComposeTitle);
            for (i, value) in [(0,"one+tag@example.invalid"),(1,"two@example.invalid"),(3,"Local draft")] {
                assert_ne!(gtk_widget_get_mapped(e.inputs[i]), 0);
                assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[i])).to_bytes(), value.as_bytes());
            }
            let session = e.session.borrow();
            let session = session.as_ref().unwrap();
            assert_eq!(session.fields().body, "Line 1\nLine 2");
            assert!(session.key().is_none() && !session.is_dirty() && session.fields().bcc.is_empty());
        }
        assert!(w.app.borrow().message_id == Some(10));
        assert_eq!(std::fs::read(f.path()).unwrap(), bytes);
        assert!(!crate::app_data_dir().unwrap().join("drafts/local.sqlite3").exists());
        gtk_tree_path_free(path);
        w.drafts.close();
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
