use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back}, tests::Fixture};
use std::{ffi::{c_ulong, CStr}, fs};

unsafe extern "C" {
    fn gtk_menu_button_get_popover(button: Widget) -> Widget;
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_grab_add(widget: Widget);
    fn gtk_grab_remove(widget: Widget);
    fn g_signal_handler_disconnect(object: Widget, id: c_ulong);
    fn gtk_widget_get_type() -> usize;
    fn g_signal_lookup(name: *const c_char, ty: usize) -> u32;
    fn g_signal_handler_find(obj: Widget, mask: u32, id: u32, detail: u32, closure: Widget, func: Widget, data: Widget) -> c_ulong;
    fn g_signal_handler_block(obj: Widget, id: c_ulong);
    fn gtk_container_get_children(container: Widget) -> *mut ListNode;
    fn gtk_check_menu_item_get_active(item: Widget) -> i32;
    fn gtk_menu_shell_activate_item(menu: Widget, item: Widget, unmap: i32);
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn atk_object_get_description(object: Widget) -> *const c_char;
}

unsafe fn mount(profile: &std::path::Path, app: App) -> (Widget, Box<Window>) {
    let root = gtk_window_new(0);
    gtk_window_set_default_size(root, 900, 580);
    let mut w = Box::new(Window::new(app, root, AsyncReader::new(profile).unwrap()));
    w.inbox_settings.startup.connect(ptr::from_mut(&mut *w).cast());
    w.present(root);
    let pop = gtk_menu_button_get_popover(w.settings);
    let owner = g_object_get_data(pop, c"mail-service-controls".as_ptr());
    let mapper = g_signal_handler_find(pop, 1 | 16, g_signal_lookup(c"map".as_ptr(), gtk_widget_get_type()), 0,
        ptr::null_mut(), ptr::null_mut(), owner);
    assert_ne!(mapper, 0);
    g_signal_handler_block(pop, mapper); // The independent service query is not part of the fixture.
    gtk_toggle_button_set_active(w.settings, 1);
    (root, w)
}

unsafe fn choose(w: &Window, wanted: Option<i64>, expected_checked: &[Option<i64>]) {
    choose_after(w, wanted, expected_checked, |_| {});
}

unsafe fn choose_after(w: &Window, wanted: Option<i64>, expected_checked: &[Option<i64>],
    before_activate: impl FnOnce(Widget)) {
    let field = w.inbox_settings.startup;
    gtk_toggle_button_set_active(field.button, 1);
    assert_ne!(gtk_widget_get_mapped(field.menu), 0);
    let children = gtk_container_get_children(field.menu);
    let mut node = children;
    let mut chosen = ptr::null_mut();
    let mut checked = Vec::new();
    while !node.is_null() {
        let item = (*node).data;
        let Target::Folder(id) = (*g_object_get_data(item, c"mail-settings-choice".as_ptr()).cast::<Choice>()).target else { panic!("not a folder choice"); };
        if matches!(id, Some(31 | 47)) {
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(item))), c"Shared");
        }
        if id == wanted { chosen = item; }
        if gtk_check_menu_item_get_active(item) != 0 { checked.push(id); }
        node = (*node).next;
    }
    g_list_free(children);
    assert_eq!(checked.as_slice(), expected_checked);
    assert!(!chosen.is_null());
    before_activate(chosen);
    gtk_menu_shell_activate_item(field.menu, chosen, 1);
}

pub(in crate::linux) unsafe fn choose_quote(w: &Window, previous: Option<QuoteStyle>, next: QuoteStyle) {
    let field = w.inbox_settings.quoting;
    let ax = gtk_widget_get_accessible(field.button);
    assert_eq!(CStr::from_ptr(atk_object_get_name(ax)).to_str().unwrap(), StockLabel::QuoteStyle.label(captions::catalogs()));
    assert_eq!(CStr::from_ptr(atk_object_get_description(ax)).to_str().unwrap(), quote_label(previous.unwrap_or_default()));
    gtk_widget_grab_focus(field.button);
    gtk_toggle_button_set_active(field.button, 1);
    assert_ne!(gtk_widget_get_mapped(field.menu), 0);
    let children = gtk_container_get_children(field.menu);
    let mut node = children;
    let mut chosen = ptr::null_mut();
    for style in [QuoteStyle::Prefix, QuoteStyle::Header] {
        assert!(!node.is_null());
        let item = (*node).data;
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(item))).to_str().unwrap(), quote_label(style));
        assert_eq!(gtk_check_menu_item_get_active(item) != 0, previous == Some(style));
        if style == next { chosen = item; }
        node = (*node).next;
    }
    assert!(node.is_null());
    g_list_free(children);
    gtk_menu_shell_activate_item(field.menu, chosen, 1);
    assert_eq!(gtk_widget_get_mapped(field.menu), 0);
}

#[test]
#[ignore = "requires a private GTK display"]
fn setting_targets_an_id_without_navigating_and_only_restores_it_for_the_next_account_open() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(),"::setting_targets_an_id_without_navigating_and_only_restores_it_for_the_next_account_open"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        INSERT INTO folders(id,name,server_id,visible,type) VALUES(31,'Shared','first',1,'regular'),(47,'Shared','second',1,'regular');");
    let path = f.path();
    let unchanged = fs::read(&path).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let mut app = App::open(&path); app.select_message(10);
        let (root, w) = mount(&path, app);
        let key = w.app.borrow().reader_header_key().unwrap();
        let cursor = gtk_list_box_get_selected_row(w.feed);
        // A native menu item may still deliver activation after the enclosing Settings
        // pane was disabled or a transient dialog took input. Neither is a preference edit.
        let field = w.inbox_settings.startup;
        choose_after(&w, Some(31), &[None], |_| gtk_widget_set_sensitive(field.group, 0));
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        gtk_widget_set_sensitive(field.group, 1);
        choose_after(&w, Some(31), &[None], |item| gtk_widget_set_sensitive(item, 0));
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        let dialog = gtk_window_new(0);
        gtk_window_set_transient_for(dialog, root);
        gtk_window_set_modal(dialog, 1);
        choose_after(&w, Some(31), &[None], |_| {
            gtk_widget_show_all(dialog);
            assert_eq!(mapped_modal(root), dialog);
        });
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        gtk_widget_destroy(dialog);

        // The chooser above may itself own a second dialog. A late activation
        // must not write behind it even when the main window has no modal child.
        let secondary = gtk_window_new(0);
        gtk_window_set_transient_for(secondary, root);
        let nested = gtk_window_new(0);
        gtk_window_set_transient_for(nested, secondary);
        gtk_window_set_modal(nested, 1);
        choose_after(&w, Some(31), &[None], |_| {
            gtk_widget_show_all(secondary);
            gtk_widget_show_all(nested);
            assert_eq!(mapped_modal(root), nested);
        });
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        gtk_widget_destroy(nested);
        gtk_widget_destroy(secondary);

        // GTK deactivates the menu before delivering its item's activation.
        // A grab installed in that interval owns input even without a dialog.
        unsafe extern "C" fn grab_on_dismiss(_: Widget, other: Widget) { gtk_grab_add(other); }
        let handler = g_signal_connect_data(field.menu, c"deactivate".as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(grab_on_dismiss as *const ()),
            w.feed, None, 0);
        choose(&w, Some(31), &[None]);
        assert_eq!(window_grab(root), w.feed);
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        g_signal_handler_disconnect(field.menu, handler);
        gtk_grab_remove(w.feed);
        choose(&w, Some(47), &[None]);
        assert_eq!(w.app.borrow().startup_folder_id(), Some(47));
        assert_eq!(w.app.borrow().folder_id, Some(1));
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        let pref = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
        let lock = fs::File::open(&pref).unwrap();
        crate::linux_platform::try_exclusive(&lock).unwrap();
        choose(&w, Some(31), &[Some(47)]);
        assert_eq!(w.app.borrow().startup_folder_id(), Some(47));
        assert!(CStr::from_ptr(gtk_label_get_text(w.status)).to_bytes().starts_with(b"Could not save presentation setting:"));
        drop(lock);
        let mut peer = App::open(&path);
        choose_after(&w, None, &[Some(47)], |_| {
            let (_, seen) = w.prefs.inspect_startup(&mut peer).unwrap();
            peer.set_startup_folder_with(Some(31), |key, token| w.prefs.save_startup_folder(key, seen.as_deref(), token)).unwrap();
        });
        assert_eq!(w.app.borrow().startup_folder_id(), Some(31)); // not reset to Automatic
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        assert_eq!(gtk_list_box_get_selected_row(w.feed), cursor);
        choose(&w, Some(47), &[Some(31)]);
        gtk_widget_destroy(root);
        let (root, w) = mount(&path, App::open(&path));
        assert_eq!(w.app.borrow().folder_id, Some(47));
        assert_eq!(w.app.borrow().startup_folder_id(), Some(47));
        gtk_widget_destroy(root);
        assert_eq!(fs::read(&path).unwrap(), unchanged);

        f.exec(c"UPDATE folders SET visible=0 WHERE id=47;");
        let config = pref.join("presentation.conf");
        let date_key = App::open(&path).inbox_order_pref_key().unwrap();
        let mut saved = fs::read_to_string(&config).unwrap();
        saved.push_str(&format!("{date_key}=invalid\n"));
        fs::write(&config, &saved).unwrap();
        let (root, w) = mount(&path, App::open(&path));
        assert_eq!(w.app.borrow().folder_id, Some(1));
        assert_eq!(w.app.borrow().startup_folder_id(), None);
        let field = w.inbox_settings.startup;
        let missing = StockLabel::FolderNotFound.label(captions::catalogs());
        assert!(w.app.borrow().startup_folder_unavailable());
        assert_eq!(CStr::from_ptr(gtk_label_get_text(field.value)).to_str().unwrap(), missing);
        let ax = gtk_widget_get_accessible(field.button);
        assert_eq!(CStr::from_ptr(atk_object_get_description(ax)).to_str().unwrap(), missing);
        assert_eq!(CStr::from_ptr(atk_object_get_name(ax)).to_str().unwrap(), StockLabel::AutoSelectFolder.label(captions::catalogs()));
        assert_eq!(CStr::from_ptr(gtk_label_get_text(w.status)).to_str().unwrap(),
            format!("{missing}\nCould not read presentation setting: Invalid date order"));
        assert_eq!(fs::read_to_string(&config).unwrap(), saved); // neither fallback rewrites a preference
        choose(&w, None, &[]); // no checked item while the stored assignment is unavailable
        assert!(!w.app.borrow().startup_folder_unavailable());
        assert_eq!(CStr::from_ptr(gtk_label_get_text(field.value)).to_str().unwrap(), none());
        assert_eq!(CStr::from_ptr(atk_object_get_description(ax)).to_str().unwrap(), none());
        assert!(!fs::read_to_string(config).unwrap().lines().any(|line| line.starts_with("startup-folder-")));
        gtk_widget_destroy(root);
    }
}
