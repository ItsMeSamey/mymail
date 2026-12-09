//! The visible Home action and explicit window/reader commands have different scopes.
use super::*;
use crate::{App, linux::{self, async_reader::AsyncReader, first_launch_tests::{assert_refresh_offered as offered, resize}, reader_back, Window}, tests::Fixture};

unsafe extern "C" {
    fn gtk_window_group_new() -> Widget;
    fn gtk_window_group_add_window(group: Widget, window: Widget);
    fn gtk_window_group_remove_window(group: Widget, window: Widget);
    fn gtk_accel_groups_activate(root: Widget, key: u32, mods: u32) -> i32;
    fn gtk_button_get_image(button: Widget) -> Widget;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn gtk_widget_get_allocated_width(w: Widget) -> i32;
    fn gtk_widget_get_allocated_height(w: Widget) -> i32;
}

#[test]
#[ignore = "requires a private GTK display"]
fn one_feed_compose_button_but_explicit_commands_still_work_in_the_reader_and_setup() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::one_feed_compose_button_but_explicit_commands_still_work_in_the_reader_and_setup"), &f) { return; }
    let profile = f.path();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 320, 580);
        let mut w = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        w.drafts.connect();
        reader_back::connect(root, data);
        w.async_reader.connect(data).unwrap();
        w.present(root);
        let button = w.drafts.compose;
        let name = gtk_widget_get_accessible(button);
        let icon = gtk_button_get_image(button);
        assert!(!icon.is_null());
        let ctrl_n = || {
            assert_ne!(gtk_accel_groups_activate(root, u32::from(b'n'), 4), 0);
            assert!(w.drafts.has_live_editor());
            w.drafts.close();
        };
        offered(button, false);
        gtk_button_clicked(button);
        assert!(!w.drafts.has_live_editor() && gtk_window_get_focus(root) == w.account.choose());
        ctrl_n();
        assert!(!profile.exists());

        f.populate();
        w.refresh_loaded();
        resize(root, &w, 1100);
        offered(button, true);
        assert_eq!(CStr::from_ptr(atk_object_get_name(name)), compose_caption());
        assert_eq!((gtk_widget_get_allocated_width(icon), gtk_widget_get_allocated_height(icon)), (24,24));
        // The pencil remains mapped while Settings owns input. Neither a late
        // activation nor an explicit accelerator should displace the popover.
        let group = gtk_window_group_new();
        gtk_window_group_add_window(group, root);
        linux::service_ui::open_settings_without_service(&w);
        let pop = await_action(|| linux::service_ui::gtk_menu_button_get_popover(w.settings));
        assert_eq!(window_grab(root), pop);
        let focus = gtk_window_get_focus(root);
        gtk_button_clicked(button);
        gtk_accel_groups_activate(root, u32::from(b'n'), 4);
        w.account.recover_focus(button);
        assert!(!w.drafts.has_live_editor());
        assert_eq!(gtk_window_get_focus(root), focus);
        assert_eq!(window_grab(root), pop);
        gtk_toggle_button_set_active(w.settings, 0);
        assert!(window_grab(root).is_null());
        gtk_window_group_remove_window(group, root);
        g_object_unref(group);
        gtk_button_clicked(button);
        assert!(w.drafts.has_live_editor());
        w.drafts.close();
        assert!(w.open_row(0)); // Split still displays the feed beside the selected message.
        offered(button, true);
        let key = w.app.borrow().reader_header_key();
        gtk_widget_grab_focus(button);
        resize(root, &w, 320); // Compact reader: do not strand keyboard focus in the hidden action.
        offered(button, false);
        assert_eq!(gtk_window_get_focus(root), w.back);
        gtk_button_clicked(button);
        assert!(!w.drafts.has_live_editor());
        ctrl_n();
        gtk_widget_grab_focus(w.back);
        reader_back::emit_key(root, u32::from(b'c'), 0);
        assert!(w.drafts.has_live_editor());
        w.drafts.close();
        assert_eq!(w.app.borrow().reader_header_key(), key);

        linux::back_clicked(w.back, data);
        offered(button, true);
        assert_eq!(gtk_widget_get_accessible(button), name);
        assert_eq!(gtk_button_get_image(button), icon);
        // A successfully read account with no visible folders is still an admitted feed.
        f.exec(c"UPDATE folders SET visible=0");
        w.refresh_loaded();
        assert!(w.app.borrow().folders.is_empty());
        offered(button, true);
        // During a rebuild the model can retire this account before the old
        // GtkButton is unmapped. A delayed click is not an explicit Ctrl+N.
        std::fs::rename(&profile, profile.with_extension("withdrawn")).unwrap();
        w.app.borrow_mut().reload();
        assert!(!w.app.borrow().offers_feed_compose());
        offered(button, true);
        gtk_button_clicked(button);
        assert!(!w.drafts.has_live_editor());
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        w.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn compose_is_the_single_logical_neighbor_of_the_actual_folder_chooser_at_both_widths() {
    unsafe extern "C" {
        fn gtk_widget_set_default_direction(direction: i32);
        fn gtk_widget_translate_coordinates(from: Widget, to: Widget, x: i32, y: i32, to_x: *mut i32, to_y: *mut i32) -> i32;
        fn gtk_box_get_spacing(container: Widget) -> i32;
        fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    }
    unsafe extern "C" fn count_compose(child: Widget, data: Widget) {
        let name = atk_object_get_name(gtk_widget_get_accessible(child));
        if !name.is_null() && CStr::from_ptr(name) == compose_caption() { *data.cast::<usize>() += 1; }
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::compose_is_the_single_logical_neighbor_of_the_actual_folder_chooser_at_both_widths"), &f) { return; }
    f.populate();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", linux::allocated as *const (), data);
        w.present(root);
        let (chooser, button) = (w.folders.chooser(), w.drafts.feed_button());
        let rect = |child| {
            let (mut x, mut y) = (0, 0);
            assert_eq!(gtk_widget_get_parent(child), w.bar);
            assert_ne!(gtk_widget_translate_coordinates(child, w.bar, 0, 0, &mut x, &mut y), 0);
            (x, x + gtk_widget_get_allocated_width(child))
        };
        for direction in [1, 2] { // LTR, RTL; inherited by the actual toolbar.
            gtk_widget_set_default_direction(direction);
            for width in [320, 1100] {
                resize(root, &w, width);
                offered(button, true);
                assert_ne!(gtk_widget_get_mapped(chooser), 0);
                gtk_widget_grab_focus(button);
                // Applying the responsive box spacing can queue a second GTK allocation.
                let end = std::time::Instant::now() + std::time::Duration::from_secs(3);
                loop {
                    let ((x1, x2), (x3, x4)) = (rect(chooser), rect(button));
                    let actual = if direction == 1 { x3 - x2 } else { x1 - x4 };
                    if actual == gtk_box_get_spacing(w.bar) { break; }
                    assert!(std::time::Instant::now() < end, "Compose is not adjacent to the folder: gap {actual}");
                    if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
                }
                let mut count = 0usize;
                gtk_container_foreach(w.bar, count_compose, ptr::from_mut(&mut count).cast());
                assert_eq!(count, 1);
                assert_eq!(gtk_window_get_focus(root), button);
            }
        }
        let pending = w.pending_layout.replace(0);
        if pending != 0 { linux::g_source_remove(pending); }
        w.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn mapping_compose_reserves_its_slot_until_the_original_editor_or_withdrawal_wins() {
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::mapping_compose_reserves_its_slot_until_the_original_editor_or_withdrawal_wins"), &f) { return; }
    unsafe extern "C" {
        fn gtk_widget_get_type() -> usize;
        fn g_signal_lookup(name: *const c_char, ty: usize) -> u32;
        fn g_signal_add_emission_hook(id: u32, detail: u32,
            hook: unsafe extern "C" fn(Widget, u32, Widget, Widget) -> i32, data: Widget,
            destroy: Option<unsafe extern "C" fn(Widget)>) -> std::ffi::c_ulong;
        fn g_signal_remove_emission_hook(id: u32, hook: std::ffi::c_ulong);
        fn g_value_get_object(value: Widget) -> Widget;
        fn gtk_window_get_transient_for(window: Widget) -> Widget;
    }
    struct Probe<'a> { host: &'a Controls, cancel: bool, seen: Cell<bool>, held: Cell<bool>, nested: Cell<bool> }
    unsafe extern "C" fn mapped(_: Widget, _: u32, values: Widget, data: Widget) -> i32 {
        let probe = &*data.cast::<Probe<'_>>();
        let widget = g_value_get_object(values);
        if widget == gtk_widget_get_toplevel(widget) && gtk_window_get_transient_for(widget) == probe.host.root
            && !probe.seen.replace(true) {
            if probe.cancel { probe.host.close(); }
            probe.held.set(probe.host.has_live_editor());
            probe.nested.set(open_editor(probe.host, None));
        }
        1
    }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        w.drafts.connect();
        gtk_widget_show_all(root);
        let signal = g_signal_lookup(c"map".as_ptr(), gtk_widget_get_type());
        for cancel in [false, true, false] {
            let probe = Probe { host: &w.drafts, cancel, seen: Cell::new(false), held: Cell::new(false), nested: Cell::new(false) };
            let hook = g_signal_add_emission_hook(signal, 0, mapped, ptr::from_ref(&probe).cast_mut().cast(), None);
            assert_ne!(hook, 0);
            let opened = open_editor(&w.drafts, None);
            g_signal_remove_emission_hook(signal, hook);
            assert!(probe.seen.get() && probe.held.get() && !probe.nested.get());
            assert_eq!(opened, !cancel);
            assert_eq!(w.drafts.has_live_editor(), !cancel);
            w.drafts.close();
        }
        w.async_reader.close();
        gtk_widget_destroy(root);
    }
}
