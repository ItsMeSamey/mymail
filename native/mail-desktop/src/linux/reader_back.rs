//! Reader shortcuts run only on their native input owners.
use crate::reader_navigation::{ReaderShortcut, SortShortcut, Step};
use super::{back_clicked, gtk::*, SinglePane, Window};
use std::ptr;

unsafe extern "C" {
    fn gtk_button_clicked(button: Widget);
    fn gtk_window_is_active(window: Widget) -> i32;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_get_has_selection(buffer: Widget) -> i32;
    fn gtk_text_view_get_cursor_visible(view: Widget) -> i32;
    fn gtk_accelerator_get_default_mod_mask() -> u32;
    fn gdk_event_get_keyval(event: Widget, keyval: *mut u32) -> i32;
    fn gdk_keyval_to_unicode(keyval: u32) -> u32;
    fn gdk_event_get_state(event: Widget, state: *mut u32) -> i32;
    fn gdk_event_get_time(event: Widget) -> u32;
}

pub(super) unsafe fn connect(root: Widget, data: Widget) {
    let window = &*data.cast::<Window>();
    window.find.bind(data);
    for owner in [window.title, window.subject_scroll] {
        super::gtk::connect(owner, c"key-press-event", subject_key as *const (), data);
    }
    super::gtk::connect(window.subject_scroll, c"popup-menu", subject_popup as *const (), data);
    super::gtk::connect(window.title, c"populate-popup", super::reader_subject::populate as *const (), data);
    for widget in [window.feed, window.back, window.reader] {
        super::gtk::connect(widget, c"key-press-event", reader_key as *const (), data);
    }
    super::gtk::connect(root, c"key-release-event", release_feed_key as *const (), data);
    super::gtk::connect(root, c"focus-out-event", leave_window as *const (), data);
    g_signal_connect_data(
        root, c"key-press-event".as_ptr(),
        std::mem::transmute::<*const (), unsafe extern "C" fn()>(key_pressed as *const ()),
        data, None, 1, // G_CONNECT_AFTER the GtkWindow class handler and its key propagation.
    );
}

// GTK gives the viewport keyboard focus for native scrolling. Use the original
// heading menu; it owns the selection and validates Show headers against its visit.
unsafe extern "C" fn subject_popup(pane: Widget, data: Widget) -> i32 {
    let w = &*data.cast::<Window>();
    if pane != w.subject_scroll || gtk_widget_has_focus(pane) == 0 || w.publishing.get()
        || gtk_widget_get_mapped(w.title) == 0 || gtk_widget_is_sensitive(w.title) == 0 { return 0; }
    if !window_accepts_input(w.root(), None) { return 1; }
    let mut shown = 0i32;
    g_signal_emit_by_name(w.title, c"popup-menu".as_ptr(), &raw mut shown);
    shown
}

unsafe extern "C" fn subject_key(owner: Widget, event: Widget, data: Widget) -> i32 {
    let (mut key, mut mods) = (0, 0);
    if gdk_event_get_keyval(event, &mut key) == 0 || !matches!(key, 0x63 | 0x43) // c or Caps Lock C
        || gdk_event_get_state(event, &mut mods) == 0
        || mods & (gtk_accelerator_get_default_mod_mask() | 0x1f00) != 4 // GDK_CONTROL_MASK only
        || gtk_widget_has_focus(owner) == 0 { return 0; }
    let w = &*data.cast::<Window>();
    if !window_accepts_input(w.root(), None) { return 1; }
    if owner == w.subject_scroll && !w.publishing.get() && gtk_widget_get_mapped(w.title) != 0
        && gtk_widget_is_sensitive(w.title) != 0
        && gtk_label_get_selection_bounds(w.title, ptr::null_mut(), ptr::null_mut()) != 0 {
        g_signal_emit_by_name(w.title, c"copy-clipboard".as_ptr());
        return 1;
    }
    i32::from(super::reader_subject::keyboard_text(w, w.title).is_some_and(|s| copy_text(w.title, &s)))
}

unsafe fn plain_key(event: Widget) -> Option<u32> {
    let mut key = 0;
    let mut state = 0;
    (gdk_event_get_keyval(event, &mut key) != 0 && gdk_event_get_state(event, &mut state) != 0
        && state & (gtk_accelerator_get_default_mod_mask() | 0x1f00) == 0).then_some(key)
}

fn sort_latch(window: &Window, action: SortShortcut) -> &std::cell::Cell<KeyLatch> {
    &window.sort_keys[match action { SortShortcut::Cycle => 0, SortShortcut::Reverse => 1 }]
}

const F5: u32 = 0xffc2; // GDK_KEY_F5

unsafe fn focused_feed(w: &Window) -> bool {
    let row = gtk_container_get_focus_child(w.feed);
    !w.publishing.get() && gtk_toggle_button_get_active(w.settings) == 0
        && gtk_widget_get_mapped(w.feed) != 0 && gtk_widget_is_sensitive(w.feed) != 0
        && (gtk_widget_has_focus(w.feed) != 0 || (!row.is_null() && gtk_widget_has_focus(row) != 0))
}

unsafe extern "C" fn release_feed_key(_: Widget, event: Widget, data: Widget) -> i32 {
    // Release belongs to the toplevel even if rebuilding feed rows moved focus.
    let mut key = 0;
    if gdk_event_get_keyval(event, &mut key) != 0 {
        let action = char::from_u32(gdk_keyval_to_unicode(key))
            .and_then(|c| ReaderShortcut::letter(u32::from(c.to_ascii_lowercase())));
        let w = &*data.cast::<Window>();
        let latch = if key == F5 { Some(&w.check_key) }
            else if let Some(ReaderShortcut::Sort(action)) = action { Some(sort_latch(w, action)) } else { None };
        if let Some(latch) = latch.filter(|l| matches!(l.get(), KeyLatch::Held)) {
            latch.set(KeyLatch::Released(gdk_event_get_time(event)));
        }
    }
    0
}
unsafe extern "C" fn leave_window(_: Widget, _: Widget, data: Widget) -> i32 {
    let w = &*data.cast::<Window>();
    for latch in w.sort_keys.iter().chain([&w.check_key]) { latch.set(KeyLatch::Ready); }
    0
}

unsafe extern "C" fn reader_key(widget: Widget, event: Widget, data: Widget) -> i32 {
    let window = &*data.cast::<Window>();
    if widget == window.reader || widget == window.feed {
        let (mut key, mut mods) = (0, 0);
        if gdk_event_get_keyval(event, &mut key) != 0 && matches!(key, 0x46 | 0x66)
            && gdk_event_get_state(event, &mut mods) != 0
            && mods & (gtk_accelerator_get_default_mod_mask() | 0x1f00) == 4 {
            if widget == window.feed {
                if !focused_feed(window) || !window_accepts_input(window.root(), None) { return 0; }
                return i32::from(super::folder_search::open(window, data));
            }
            return i32::from(window.find.open(window));
        }
    }
    let Some(key) = plain_key(event) else { return 0 };
    if key == F5 {
        if widget != window.feed || !focused_feed(window) || !window_accepts_input(window.root(), None) { return 0; }
        // Record even a refused press: holding F5 through a busy/Retry
        // transition is not fresh authority to check the next publication.
        let (state, fresh) = window.check_key.get().press(gdk_event_get_time(event));
        window.check_key.set(state);
        if !window.account.check_mail_offered() || window.app.try_borrow_mut().is_err() { return 0; }
        if fresh { gtk_button_clicked(window.account.refresh()); }
        return 1;
    }
    let arrow = matches!(key, 0xff51 | 0xff53);
    let shortcut = match key {
        0xff51 => ReaderShortcut::Move(Step::Previous),
        0xff53 => ReaderShortcut::Move(Step::Next),
        _ => match ReaderShortcut::letter(gdk_keyval_to_unicode(key)) { Some(action) => action, None => return 0 },
    };
    // A transient modal can own input before focus moves, even without a grab in our group.
    if !window_accepts_input(window.root(), None) { return 0; }
    if widget == window.feed {
        if !focused_feed(window) { return 0; }
        return match shortcut {
            ReaderShortcut::Sort(action) => {
                let Ok(app) = window.app.try_borrow_mut() else { return 0 };
                let Some(next) = app.inbox_shortcut_sort(action) else { return 0 };
                drop(app);
                let latch = sort_latch(window, action);
                let (state, fresh) = latch.get().press(gdk_event_get_time(event));
                latch.set(state);
                if fresh {
                    if let Err(error) = super::change_inbox_sort(window, next, None) { window.set_notice(&error); }
                }
                1
            }
            ReaderShortcut::Compose => i32::from(window.drafts.compose_from_shortcut()),
            _ => 0,
        };
    }
    let wide_body = widget == window.reader && window.viewport.get().is_some_and(|v| v.uses_split());
    let compact = window.single.get() == SinglePane::Reader && gtk_widget_get_mapped(window.back) != 0;
    if window.publishing.get() || gtk_widget_has_focus(widget) == 0 || gtk_widget_get_mapped(widget) == 0
        || gtk_widget_is_sensitive(widget) == 0
        || !(wide_body || compact)
        || (arrow && widget == window.reader && gtk_text_view_get_cursor_visible(widget) != 0)
        || gtk_text_buffer_get_has_selection(gtk_text_view_get_buffer(window.reader)) != 0
    {
        return 0;
    }
    let (mut start, mut end) = (0, 0);
    if gtk_label_get_selection_bounds(window.title, &mut start, &mut end) != 0 { return 0; }
    let step = match shortcut {
        ReaderShortcut::Sort(_) => return 0,
        ReaderShortcut::Move(step) => step,
        ReaderShortcut::Reply => return i32::from(window.details.reply_from_keyboard(window)),
        ReaderShortcut::Forward => return i32::from(window.details.forward_from_keyboard(window)),
        ReaderShortcut::Compose => return i32::from(window.drafts.compose_from_shortcut()),
    };
    let row = window.app.borrow().adjacent_row(step);
    if let Some(index) = row {
        let mounted = gtk_list_box_get_row_at_index(window.feed, index as i32);
        let before = window.app.borrow().flag_page_generation();
        if mounted.is_null() || !window.app.borrow_mut().admit_reader_row(index, |req| window.async_reader.request(req).is_ok()) {
            return 0;
        }
        window.inline_cids.retire();
        window.show_open_row(mounted, index, before);
        return 1;
    }
    if window.app.borrow_mut().cross_reader_page(step, |_, _| true, |req| window.async_reader.request(req).is_ok()).is_none() {
        return 0;
    }
    window.inline_cids.retire();
    window.single.set(SinglePane::Reader);
    window.publish_messages(None);
    gtk_label_select_region(window.title, 0, 0);
    1
}

unsafe extern "C" fn key_pressed(root: Widget, event: Widget, data: Widget) -> i32 {
    if plain_key(event) != Some(0xff1b) || gtk_window_is_active(root) == 0 || !window_accepts_input(root, None) { return 0; }
    let window = &*data.cast::<Window>();
    if window.viewport.get().is_some_and(|v| v.uses_split()) {
        let focus = gtk_window_get_focus(root);
        if window.publishing.get() || focus.is_null() || gtk_widget_get_mapped(focus) == 0
            || gtk_widget_is_ancestor(focus, window.reader_scroll) == 0 { return 0; }
        let active = {
            let app = window.app.borrow();
            let Some(index) = app.open_reader_row() else { return 0 };
            let row = gtk_list_box_get_row_at_index(window.feed, index as i32);
            if row.is_null() || gtk_widget_get_mapped(row) == 0 { return 0; }
            app.messages[index].0
        };
        let highlight = window.feed_row_id(gtk_list_box_get_selected_row(window.feed));
        window.async_reader.cancel();
        let changed = window.app.borrow_mut().dismiss_reader();
        window.single.set(SinglePane::Feed);
        if changed {
            // Returning to live flags can move the reader's row off this page.
            // The keyboard target and independently highlighted message are IDs,
            // not GTK row objects or old ordinals.
            window.publish_messages(highlight.or(Some(active)));
        } else {
            window.mark_open(-1);
            window.publish_body();
        }
        let by_id = |id| window.app.borrow().messages.iter().position(|r| r.0 == id)
            .map(|i| gtk_list_box_get_row_at_index(window.feed, i as i32))
            .filter(|&r| !r.is_null() && gtk_widget_get_mapped(r) != 0);
        let cursor = if changed { highlight.and_then(by_id) } else { None };
        if let Some(target) = by_id(active).or(cursor) {
            gtk_widget_grab_focus(target);
            gtk_list_box_select_row(window.feed, cursor.unwrap_or(target));
        } else {
            gtk_list_box_select_row(window.feed, std::ptr::null_mut());
            gtk_widget_grab_focus(window.settings);
        }
        return 1;
    }
    if window.single.get() != SinglePane::Reader || gtk_widget_get_mapped(window.back) == 0 {
        return 0;
    }
    back_clicked(root, data);
    1
}

#[cfg(test)]
pub(super) fn private_child(name: &str, fixture: &crate::tests::Fixture) -> bool {
    use std::{env, process::Command};
    const CHILD: &str = "MAIL_GTK_READER_BACK_TEST_CHILD";
    if env::var_os(CHILD).is_some() { return true; }
    let test = name.split_once("::").unwrap().1;
    assert!(Command::new(env::current_exe().unwrap()).args(["--ignored", "--exact", test])
        .env(CHILD, "1").env("XDG_CONFIG_HOME", fixture.path().with_file_name("config"))
        .env("XDG_DATA_HOME", fixture.path().with_file_name("data"))
        .env("XDG_CACHE_HOME", fixture.path().with_file_name("cache"))
        .env("DBUS_SESSION_BUS_ADDRESS", "unix:path=/dev/null")
        .env("GSETTINGS_BACKEND", "memory").env("NO_AT_BRIDGE", "1").status().unwrap().success());
    false
}

// On headless X11 a mapped window may remember a focus child without ever
// receiving keyboard focus. Exercise shortcuts only after a real focus change.
#[cfg(test)]
pub(super) unsafe fn activate_test_window(root: Widget) {
    unsafe extern "C" {
        fn gtk_window_present(window: Widget);
        fn gtk_widget_get_window(widget: Widget) -> Widget;
        fn gdk_window_focus(window: Widget, timestamp: u32);
        fn g_main_context_iteration(context: Widget, block: i32) -> i32;
    }
    gtk_window_present(root);
    gdk_window_focus(gtk_widget_get_window(root), 0);
    let start = std::time::Instant::now();
    while gtk_window_is_active(root) == 0 {
        assert!(start.elapsed() < std::time::Duration::from_secs(3), "window did not acquire keyboard focus");
        g_main_context_iteration(ptr::null_mut(), 0);
        std::thread::yield_now();
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn compact_escape_returns_to_the_open_message() {
    use super::{async_reader::AsyncReader, message_chosen, Platform, Viewport};
    use crate::{tests::Fixture, App};
    use std::ptr;
    let fixture = Fixture::new();
    if !private_child(concat!(module_path!(), "::compact_escape_returns_to_the_open_message"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(12,1,'Second row',0,0,1000,NULL,NULL);");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&fixture.path()), root, AsyncReader::new(&fixture.path()).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(root, data);
        window.async_reader.connect(data).unwrap();
        window.publish(None);
        gtk_widget_show_all(root);
        activate_test_window(root);
        let viewport = Viewport { width: 1200, height: 640, scale: 1., font_scale: 1.,
            rtl: false, platform: Platform::Desktop };
        window.viewport.set(Some(viewport));
        window.layout();
        let opened = gtk_list_box_get_row_at_index(window.feed, 0);
        let browsed = gtk_list_box_get_row_at_index(window.feed, 1);
        message_chosen(window.feed, opened, data);
        let selection = window.app.borrow().reader_header_key().unwrap();
        gtk_widget_grab_focus(browsed);
        gtk_list_box_select_row(window.feed, browsed);
        emit_key(root, 0xff1b, 0);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), browsed);
        assert_eq!(window.single.get(), SinglePane::Reader);

        let compact = Viewport { width: 320, ..viewport };
        window.viewport.set(Some(compact));
        window.layout();
        assert_eq!(gtk_window_get_focus(root), window.back); // The focused, non-open row withdrew.
        assert_eq!(gtk_list_box_get_selected_row(window.feed), browsed);
        assert_eq!(window.app.borrow().reader_header_key(), Some(selection));
        window.viewport.set(Some(viewport));
        window.layout();
        assert_eq!(gtk_window_get_focus(root), window.reader);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), browsed);
        gtk_widget_grab_focus(window.account.choose()); // A surviving toolbar action keeps its focus.
        window.viewport.set(Some(compact));
        window.layout();
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        gtk_widget_grab_focus(window.back);
        emit_key(root, 0xff1b, 1); // Shift
        assert_eq!(window.single.get(), SinglePane::Reader);
        emit_key(root, 0xff1b, 0);
        assert_eq!(window.single.get(), SinglePane::Feed);
        assert_eq!(gtk_window_get_focus(root), opened);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), opened);
        assert_eq!(window.app.borrow().reader_header_key(), Some(selection));
        // Opening the same row from the compact list starts another visit.
        message_chosen(window.feed, opened, data);
        let active = || window.app.borrow().reader_header_key().unwrap();
        let first = active();
        emit_key(root, u32::from(b'p'), 0);
        emit_key(root, u32::from(b'n'), 4); // Control
        assert_eq!(active(), first);
        emit_key(root, u32::from(b'k'), 0);
        let second = active();
        assert_eq!((second.id, second.generation), (12, first.generation + 1));
        assert_eq!(gtk_window_get_focus(root), window.back);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), browsed);
        emit_key(root, u32::from(b'n'), 0);
        assert_eq!(active(), second);
        gtk_widget_grab_focus(window.title);
        gtk_label_select_region(window.title, 0, 3);
        emit_key(root, u32::from(b'j'), 0);
        assert_eq!(active(), second);
        gtk_label_select_region(window.title, 0, 0);
        gtk_widget_grab_focus(window.reader);
        emit_key(root, u32::from(b'j'), 0);
        assert_eq!(active().id, first.id);
        assert_eq!(gtk_window_get_focus(root), window.reader);
        gtk_widget_grab_focus(window.back);
        emit_key(root, 0xff53, 0); // Right
        assert_eq!(active().id, second.id);
        emit_key(root, 0xff51, 0); // Left
        assert_eq!(active().id, first.id);
        fixture.exec(c"PRAGMA busy_timeout=5000;
            WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<599)
            INSERT INTO messages(id,folder_id,subject,deleted,empty) SELECT x,1,'edge',0,0 FROM n;");
        window.refresh_loaded();
        let edge = gtk_list_box_get_row_at_index(window.feed, 499);
        message_chosen(window.feed, edge, data);
        assert_eq!(active().id, 102);
        emit_key(root, u32::from(b'n'), 0);
        assert_eq!(active().id, 101);
        assert_eq!(gtk_window_get_focus(root), window.back);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), gtk_list_box_get_row_at_index(window.feed, 0));
        emit_key(root, u32::from(b'p'), 0);
        assert_eq!(active().id, 102);
        emit_key(root, 0xff1b, 0);
        let returned = gtk_list_box_get_row_at_index(window.feed, 499);
        assert_eq!(gtk_window_get_focus(root), returned);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), returned);
        // A row-selected handler can take input while Back restores the open ID.
        // Leave the selection on that ID but do not take keyboard focus back.
        message_chosen(window.feed, returned, data);
        let current_index = window.app.borrow().open_reader_row().unwrap();
        let current = gtk_list_box_get_row_at_index(window.feed, current_index as i32);
        let alternate = gtk_list_box_get_row_at_index(window.feed, if current_index == 0 { 1 } else { 0 });
        gtk_list_box_select_row(window.feed, alternate);
        let claim = std::cell::Cell::new(Some(window.settings));
        unsafe extern "C" fn take_input(_: Widget, row: Widget, data: Widget) {
            if !row.is_null() {
                if let Some(target) = (&*data.cast::<std::cell::Cell<Option<Widget>>>()).take() { gtk_widget_grab_focus(target); }
            }
        }
        super::gtk::connect(window.feed, c"row-selected", take_input as *const (), ptr::from_ref(&claim).cast_mut().cast());
        gtk_widget_grab_focus(window.back);
        emit_key(root, 0xff1b, 0);
        assert!(claim.get().is_none());
        assert_eq!(window.single.get(), SinglePane::Feed);
        assert_eq!(gtk_window_get_focus(root), window.settings);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), current);
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn split_reader_keys_follow_the_open_message_only_while_the_body_owns_input() {
    use super::{async_reader::AsyncReader, message_chosen, Platform, Viewport};
    use crate::{tests::Fixture, App};
    use std::{ffi::c_char, ptr};
    unsafe extern "C" {
        fn gtk_window_set_transient_for(window: Widget, parent: Widget);
        fn gtk_window_set_modal(window: Widget, modal: i32);
        fn gtk_window_set_accept_focus(window: Widget, accept: i32);
        fn gtk_window_group_new() -> Widget;
        fn gtk_window_group_add_window(group: Widget, window: Widget);
        fn g_object_unref(object: Widget);
        fn gtk_grab_add(widget: Widget);
        fn gtk_grab_remove(widget: Widget);
        fn gtk_text_view_set_cursor_visible(view: Widget, visible: i32);
        fn gtk_text_buffer_set_text(buffer: Widget, text: *const c_char, len: i32);
        fn g_signal_emit_by_name(object: Widget, name: *const c_char, ...);
    }
    let fixture = Fixture::new();
    if !private_child(concat!(module_path!(), "::split_reader_keys_follow_the_open_message_only_while_the_body_owns_input"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"INSERT INTO messages VALUES(12,1,'Middle',0,0,1000,NULL,NULL),(13,1,'Last',0,0,900,NULL,NULL);");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let group = gtk_window_group_new();
        gtk_window_group_add_window(group, root);
        let mut window = Box::new(Window::new(App::open(&fixture.path()), root, AsyncReader::new(&fixture.path()).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        connect(root, data);
        window.async_reader.connect(data).unwrap();
        window.publish(None);
        gtk_widget_show_all(root);
        activate_test_window(root);
        let wide = Viewport { width: 1200, height: 640, scale: 1., font_scale: 1., rtl: false, platform: Platform::Desktop };
        window.viewport.set(Some(Viewport { width: 320, ..wide }));
        window.layout();
        let row = |i| gtk_list_box_get_row_at_index(window.feed, i);
        message_chosen(window.feed, row(0), data);
        back_clicked(root, data);
        window.viewport.set(Some(wide));
        window.layout();
        assert_eq!(window.single.get(), SinglePane::Feed);
        assert_eq!(gtk_widget_get_mapped(window.back), 0);
        let active = || window.app.borrow().reader_header_key().unwrap();
        let first = active();
        gtk_widget_grab_focus(row(2));
        gtk_list_box_select_row(window.feed, row(2));
        emit_key(root, u32::from(b'n'), 0);
        assert_eq!(active(), first);
        gtk_widget_grab_focus(window.reader);
        let buffer = gtk_text_view_get_buffer(window.reader);
        gtk_text_view_set_cursor_visible(window.reader, 1);
        gtk_text_buffer_set_text(buffer, c"Owned text".as_ptr(), -1);
        emit_key(root, 0xff53, 0);
        emit_key(root, u32::from(b'n'), 4);
        g_signal_emit_by_name(window.reader, c"select-all".as_ptr(), 1i32);
        assert_ne!(gtk_text_buffer_get_has_selection(buffer), 0);
        emit_key(root, u32::from(b'n'), 0);
        assert_eq!(active(), first);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row(2));
        g_signal_emit_by_name(window.reader, c"select-all".as_ptr(), 0i32);
        let other_root = gtk_window_new(0);
        gtk_widget_show_all(other_root);
        activate_test_window(other_root);
        assert_eq!(gtk_window_get_focus(root), window.reader); // remembered, not owned
        assert_eq!(gtk_widget_has_focus(window.reader), 0);
        emit_key(window.reader, u32::from(b'n'), 0);
        emit_key(root, 0xff1b, 0);
        assert_eq!(active(), first);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row(2));
        activate_test_window(root);
        // A queued reader command must respect this window's grab, even if
        // the reader retains focus; a grab in the default group is unrelated.
        gtk_grab_add(window.settings);
        assert_eq!(window_grab(root), window.settings);
        emit_key(window.reader, u32::from(b'n'), 0);
        emit_key(root, 0xff1b, 0);
        assert_eq!(active(), first);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row(2));
        gtk_grab_remove(window.settings);
        // GTK's modal flag and grab have different owners when a transient
        // is in another window group. Focus alone cannot authorize a queued key.
        let dialog = gtk_window_new(0);
        gtk_window_set_transient_for(dialog, root);
        let dialog_group = gtk_window_group_new();
        gtk_window_group_add_window(dialog_group, dialog);
        gtk_window_set_accept_focus(dialog, 0);
        gtk_window_set_modal(dialog, 1);
        gtk_widget_show_all(dialog);
        assert!(window_grab(root).is_null());
        assert_eq!(mapped_modal(root), dialog);
        emit_key(window.reader, u32::from(b'n'), 0);
        emit_key(root, 0xff1b, 0);
        assert_eq!(active(), first);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row(2));
        gtk_widget_destroy(dialog);
        g_object_unref(dialog_group);
        gtk_grab_add(other_root);
        assert!(window_grab(root).is_null());
        emit_key(root, u32::from(b'n'), 0);
        gtk_grab_remove(other_root);
        gtk_widget_destroy(other_root);
        assert_eq!(active().id, 12);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row(1));
        assert_eq!(gtk_window_get_focus(root), window.reader);
        gtk_text_view_set_cursor_visible(window.reader, 0);
        emit_key(root, 0xff51, 0);
        assert_eq!(active().id, 10);
        assert_eq!(window.single.get(), SinglePane::Reader);
        assert_eq!(gtk_window_get_focus(root), window.reader);
        let opened = row(0);
        let other = row(2);
        gtk_list_box_select_row(window.feed, other);
        gtk_widget_grab_focus(other);
        emit_key(root, 0xff1b, 0);
        assert_eq!(active().id, 10);
        gtk_widget_grab_focus(window.reader);
        emit_key(root, 0xff1b, 4); // Control
        assert_eq!(active().id, 10);
        emit_key(root, 0xff1b, 0);
        assert!(window.app.borrow().reader_header_key().is_none());
        assert_eq!(window.open_index.get(), -1);
        assert_eq!(gtk_widget_get_mapped(window.title), 0);
        assert_ne!(gtk_widget_get_mapped(window.reader), 0);
        assert_eq!(gtk_window_get_focus(root), opened);
        assert_eq!(gtk_list_box_get_selected_row(window.feed), opened);
        assert_eq!(row(2), other);
        message_chosen(window.feed, opened, data);
        assert_eq!(active().id, 10);
        window.async_reader.close();
        gtk_widget_destroy(root);
        g_object_unref(group);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn split_dismiss_restores_reader_focus_and_independent_highlight_after_releasing_flag_visits() {
    use super::{async_reader::AsyncReader, Platform, Viewport};
    use crate::{store::{InboxSort, SortField}, tests::Fixture, App};
    use std::{ffi::{c_char, CStr}, ptr};
    unsafe extern "C" { fn atk_object_get_name(object: Widget) -> *const c_char; }
    let f = Fixture::new();
    if !private_child(concat!(module_path!(), "::split_dismiss_restores_reader_focus_and_independent_highlight_after_releasing_flag_visits"), &f) { return; }
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        ALTER TABLE messages ADD COLUMN uid TEXT;
        UPDATE messages SET read=0,uid='A' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read,uid)
        VALUES(12,1,'B',0,0,1000,0,'B'),(13,1,'C',0,0,900,0,'C');");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        w.app.borrow_mut().set_inbox_sort(InboxSort::default().choose(SortField::Unread)).unwrap();
        let data = ptr::from_mut(&mut *w).cast();
        connect(root, data);
        w.async_reader.connect(data).unwrap();
        w.viewport.set(Some(Viewport { width: 1100, height: 640, scale: 1., font_scale: 1., rtl: false, platform: Platform::Desktop }));
        w.present(root);
        activate_test_window(root);
        assert!(w.open_row(0) && w.open_row(1)); // first visit A, now reading B
        f.exec(c"UPDATE messages SET deleted=1 WHERE id=10; UPDATE messages SET read=1 WHERE id=12;");
        w.refresh_loaded();
        let row = |i| gtk_list_box_get_row_at_index(w.feed, i);
        // Check the actual mounted contents rather than deriving a row's ID
        // from its ordinal in the (possibly already reordered) App model.
        let name = |r| CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(r))).to_str().unwrap().to_owned();
        assert_eq!((name(row(0)), name(row(1))), ("B".into(), "C".into()));
        assert_eq!(w.app.borrow().message_id, Some(12));
        gtk_list_box_select_row(w.feed, row(1)); // independent C highlight
        gtk_widget_grab_focus(w.reader);
        emit_key(root, 0xff1b, 0);
        assert_eq!((name(row(0)), name(row(1))), ("C".into(), "B".into()));
        assert!(row(2).is_null() && w.app.borrow().message_id.is_none());
        assert_eq!(gtk_window_get_focus(root), row(1)); // B, not its previous index
        assert_eq!(gtk_list_box_get_selected_row(w.feed), row(0)); // C
        assert_eq!(w.open_index.get(), -1);
        // Evict a surviving stale A only on the fourth distinct activation.
        // That same GTK click must paint and mark D in its new position, not
        // reuse the old row object or a fourth slot now occupied by A.
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date,read,uid)
            VALUES(14,1,'A2',0,0,2000,0,'A2'),(15,1,'N',0,0,800,0,'N'),(16,1,'D',0,0,700,0,'D');");
        w.refresh_loaded();
        assert!(w.open_row(0) && w.open_row(1) && w.open_row(2));
        f.exec(c"UPDATE messages SET read=1 WHERE id=14;");
        w.refresh_loaded();
        assert_eq!((name(row(0)), name(row(3))), ("A2".into(), "D".into()));
        super::message_chosen(w.feed, row(3), data);
        assert_eq!(w.app.borrow().message_id, Some(16));
        assert_eq!((name(row(2)), name(row(3))), ("D".into(), "A2".into()));
        assert_eq!(gtk_list_box_get_selected_row(w.feed), row(2));
        assert_eq!(w.open_index.get(), 2);
        w.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn activating_the_current_rail_folder_returns_to_its_newest_page() {
    use super::{async_reader::AsyncReader, folder_chosen, Platform, Viewport};
    use crate::tests::Fixture;
    use std::ptr;
    unsafe extern "C" {
        fn g_signal_emit_by_name(object: Widget, name: *const std::ffi::c_char, ...);
    }
    let fixture = Fixture::new();
    if !private_child(concat!(module_path!(), "::activating_the_current_rail_folder_returns_to_its_newest_page"), &fixture) { return; }
    let app = fixture.older_inbox();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(app, root, AsyncReader::new(&fixture.path()).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        let rail = window.folders.rail();
        super::gtk::connect(rail, c"row-activated", folder_chosen as *const (), data);
        window.async_reader.connect(data).unwrap();
        window.viewport.set(Some(Viewport { width: 1100, height: 640, scale: 1., font_scale: 1., rtl: false, platform: Platform::Desktop }));
        window.present(root);
        assert!(window.open_row(0));
        let open = window.app.borrow().reader_header_key();
        gtk_list_box_select_row(window.feed, gtk_list_box_get_row_at_index(window.feed, 1));
        let inbox = gtk_list_box_get_selected_row(rail);
        gtk_list_box_select_row(rail, inbox);
        gtk_widget_grab_focus(inbox);
        assert_eq!(window.app.borrow().reader_header_key(), open);
        assert!(window.app.borrow().has_newer());
        g_signal_emit_by_name(rail, c"row-activated".as_ptr(), inbox);
        assert_eq!(window.app.borrow().messages.len(), 500);
        assert!(!window.app.borrow().has_newer() && window.app.borrow().has_older());
        assert!(window.app.borrow().message_id.is_none() && gtk_list_box_get_selected_row(window.feed).is_null());
        assert_eq!(gtk_window_get_focus(root), inbox);

        if window.app.borrow().sort_field_available(crate::store::SortField::Subject) {
            exercise_subject_pages(&window, &fixture, root, inbox, data);
        } else {
            // This build has no authenticated Subject comparator. Preserve
            // the ordinary Date rail test above and the Date-only control.
            assert_eq!(window.app.borrow().inbox_sort().field(), crate::store::SortField::Date);
            assert!(!window.shown_alternatives.get().contains(&true));
        }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
unsafe fn exercise_subject_pages(window: &Window, fixture: &crate::tests::Fixture, root: Widget, inbox: Widget, data: Widget) {
    // In reverse-alphabetical order Next still advances, even when that
    // page contains messages from different chronological groups.
    use crate::store::{DateOrder, SortField};
    use crate::catalog::StockLabel::{PreviousPage, NextPage};
    unsafe extern "C" {
        fn atk_object_get_name(object: Widget) -> *const std::ffi::c_char;
    }
    let sort = window.app.borrow().inbox_sort().choose(SortField::Subject).with_order(DateOrder::EarliestFirst);
    super::change_inbox_sort(window, sort, None).unwrap();
    let [previous, next] = window.pager.buttons();
    for (button, caption) in [(previous, PreviousPage), (next, NextPage)] {
        assert_eq!(std::ffi::CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(button))).to_str().unwrap(),
            caption.label(super::captions::catalogs()));
    }
    super::gtk::connect(previous, c"clicked", super::turn_page::<false> as *const (), data);
    super::gtk::connect(next, c"clicked", super::turn_page::<true> as *const (), data);
    let ids = || window.app.borrow().messages.iter().map(|r| r.0).collect::<Vec<_>>();
    let first = ids();
    assert_eq!((first.len(), first[0], first[499]), (500, 12, 101));
    assert_eq!((gtk_widget_is_sensitive(previous),gtk_widget_is_sensitive(next)), (0,1));
    gtk_button_clicked(next);
    assert_eq!(ids(), [100,10]);
    assert_eq!((gtk_widget_is_sensitive(previous),gtk_widget_is_sensitive(next)), (1,0));
    gtk_button_clicked(previous);
    assert_eq!(ids(), first);
    assert_eq!(gtk_window_get_focus(root), inbox);

    // A stale displayed boundary is not a pane transition. Keep the
    // original native rows, separate keyboard highlight and in-flight
    // body for the current reader. No GUI event is pumped between
    // admitting the second read and issuing the refused page command.
    unsafe extern "C" {
        fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        fn g_object_ref(object: Widget) -> Widget;
        fn g_object_unref(object: Widget);
    }
    let await_body = |expected: &str| {
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while window.app.borrow().body_text() != expected {
            assert!(std::time::Instant::now() < deadline, "expected the admitted reader body");
            if g_main_context_iteration(std::ptr::null_mut(), 0) == 0 { std::thread::sleep(std::time::Duration::from_millis(2)); }
        }
    };
    gtk_button_clicked(next);
    assert!(window.open_row(1));
    await_body("Fixture body.");
    fixture.exec(c"BEGIN; UPDATE messages SET subject='Changed boundary' WHERE id=100;
        UPDATE message_parts SET data=CAST('Replacement fixture body.' AS BLOB) WHERE id=20; COMMIT;");
    assert!(window.open_row(1)); // same selected ID 10, fresh queued read
    let visit = window.app.borrow().reader_header_key().unwrap();
    let row = g_object_ref(gtk_list_box_get_row_at_index(window.feed, 0));
    gtk_list_box_select_row(window.feed, row);
    gtk_widget_grab_focus(row);
    assert_eq!(gtk_window_get_focus(root), row);
    let reason = window.app.borrow().store.as_ref().unwrap().check_page_version().unwrap_err();
    gtk_button_clicked(previous);
    assert_eq!(window.app.borrow().status.text(super::captions::catalogs()), reason);
    assert_eq!(std::ffi::CStr::from_ptr(gtk_label_get_text(window.status)).to_bytes(), reason.as_bytes());
    assert_eq!(ids(), [100,10]);
    assert_eq!(window.single.get(), SinglePane::Reader);
    assert_eq!(window.app.borrow().reader_header_key(), Some(visit));
    assert_eq!(window.app.borrow().body_text(), "Fixture body.");
    assert_eq!(gtk_list_box_get_row_at_index(window.feed, 0), row);
    assert_eq!(gtk_list_box_get_selected_row(window.feed), row);
    assert_eq!(gtk_window_get_focus(root), row);
    await_body("Replacement fixture body.");
    assert_eq!(window.app.borrow().reader_header_key(), Some(visit));
    assert_eq!(window.app.borrow().status.text(super::captions::catalogs()), reason);
    g_object_unref(row);
}

#[cfg(test)]
pub(super) unsafe fn emit_key(root: Widget, keyval: u32, state: u32) {
    emit_key_at(root, keyval, state, 0, true);
}
#[cfg(test)]
pub(super) unsafe fn emit_key_at(root: Widget, keyval: u32, state: u32, time: u32, press: bool) {
    // Fields through keyval in GDK 3's GdkEventKey. GDK owns the full allocation.
    #[repr(C)]
    struct Key { kind: i32, window: Widget, sent: i8, time: u32, state: u32, keyval: u32 }
    unsafe extern "C" {
        fn gdk_event_new(kind: i32) -> Widget;
        fn gdk_event_set_device(event: Widget, device: Widget);
        fn gdk_display_get_default_seat(display: Widget) -> Widget;
        fn gdk_seat_get_keyboard(seat: Widget) -> Widget;
        fn gtk_widget_get_display(widget: Widget) -> Widget;
        fn gtk_widget_get_window(widget: Widget) -> Widget;
        fn gtk_widget_event(widget: Widget, event: Widget) -> i32;
        fn g_object_ref(object: Widget) -> Widget;
    }
    let event = gdk_event_new(if press { 8 } else { 9 }); // GDK_KEY_PRESS / GDK_KEY_RELEASE
    let key = &mut *event.cast::<Key>();
    key.window = g_object_ref(gtk_widget_get_window(root));
    key.keyval = keyval;
    key.state = state;
    key.time = time;
    let seat = gdk_display_get_default_seat(gtk_widget_get_display(root));
    gdk_event_set_device(event, gdk_seat_get_keyboard(seat));
    gtk_widget_event(root, event);
    gdk_event_free(event);
}
