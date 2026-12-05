//! Native GTK binding regression. Run the ignored test on a private display.
#![cfg(target_os = "linux")]
#[allow(dead_code)]
#[path = "../src/linux/gtk.rs"]
mod gtk;
#[path = "../src/linux/handle_focus.rs"]
mod handle_focus;

use gtk::*;
use std::{ffi::c_char, ptr, time::{Duration, Instant}};

unsafe extern "C" {
    fn gtk_bindings_activate(widget: Widget, keyval: u32, modifiers: u32) -> i32;
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn gtk_main_iteration_do(block: i32) -> i32;
    fn gdk_window_is_visible(window: Widget) -> i32;
    fn gtk_text_view_new() -> Widget;
    fn gtk_text_view_set_editable(view: Widget, editable: i32);
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_set_text(buffer: Widget, text: *const c_char, length: i32);
}

const F8: u32 = 0xffc5;
const RIGHT: u32 = 0xff53;
const HOME: u32 = 0xff50;
const ENTER: u32 = 0xff0d;
const SHIFT: u32 = 1;

// Start at the actual GTK focus owner, bubbling only unhandled bindings.
unsafe fn binding(root: Widget, key: u32, mods: u32) {
    let mut w = gtk_window_get_focus(root);
    while !w.is_null() {
        if gtk_bindings_activate(w, key, mods) != 0 { return; }
        w = gtk_widget_get_parent(w);
    }
    panic!("unhandled GTK binding {key:#x} modifiers={mods}");
}

unsafe fn cursor(buffer: Widget) -> i32 {
    let mut pos = -1i32;
    g_object_get(buffer, c"cursor-position".as_ptr(), &mut pos as *mut i32, ptr::null::<c_char>());
    pos
}

unsafe fn wait_handles(panes: [Widget; 2], visible: bool) {
    let deadline = Instant::now() + Duration::from_secs(3);
    while !panes.iter().all(|&p| {
        let h = gtk_paned_get_handle_window(p);
        !h.is_null() && (gdk_window_is_visible(h) != 0) == visible
    }) {
        assert!(Instant::now() < deadline, "expected handle visibility {visible}");
        gtk_main_iteration_do(0);
        std::thread::sleep(Duration::from_millis(1));
    }
}

unsafe fn exercise(installed: bool) {
    let root = gtk_window_new(0);
    gtk_window_set_default_size(root, 720, 300);
    let outer = gtk_paned_new(0);
    let inner = gtk_paned_new(0);
    let rail = gtk_label_new(c"Folders".as_ptr());
    let feed = gtk_label_new(c"Messages".as_ptr());
    let reader = gtk_text_view_new();
    let buffer = gtk_text_view_get_buffer(reader);
    gtk_text_view_set_editable(reader, 0);
    gtk_text_buffer_set_text(buffer, c"harbor".as_ptr(), -1);
    gtk_container_add(root, outer);
    gtk_paned_pack1(outer, rail, 0, 1);
    gtk_paned_pack2(outer, inner, 1, 1);
    gtk_paned_pack1(inner, feed, 0, 1);
    gtk_paned_pack2(inner, reader, 1, 1);
    gtk_paned_set_position(outer, 120);
    gtk_paned_set_position(inner, 240);
    let panes = [outer, inner];
    if installed { for p in panes { handle_focus::install(p); } }
    gtk_widget_show_all(root);
    wait_handles(panes, true);
    gtk_widget_grab_focus(reader);

    // Both directions must reach both real handles and return to the reader.
    for mods in [0, SHIFT] {
        let mut visited = [false; 2];
        for _ in panes {
            binding(root, F8, mods);
            let focus = gtk_window_get_focus(root);
            let i = panes.iter().position(|&p| p == focus).expect("visible divider focus");
            assert!(!visited[i]);
            visited[i] = true;
            let pos = gtk_paned_get_position(focus);
            binding(root, RIGHT, 0);
            assert_eq!(gtk_paned_get_position(focus), pos + 1);
        }
        binding(root, F8, mods);
        assert_eq!(gtk_window_get_focus(root), reader);
    }

    for missing in [false, true] {
        if missing {
            gtk_widget_destroy(feed);
            gtk_widget_destroy(rail);
        } else {
            gtk_widget_set_visible(feed, 0);
            gtk_widget_set_visible(rail, 0);
        }
        wait_handles(panes, false);
        for mods in [0, SHIFT] {
            binding(root, HOME, 0);
            assert_eq!(cursor(buffer), 0);
            binding(root, F8, mods);
            let focus = gtk_window_get_focus(root);
            if installed { assert_eq!(focus, reader); } else { assert!(panes.contains(&focus)); }
            binding(root, RIGHT, 0);
            assert_eq!(cursor(buffer), i32::from(installed), "installed={installed} missing={missing} mods={mods}");
            if !installed {
                binding(root, ENTER, 0);
                assert_eq!(gtk_window_get_focus(root), reader);
            }
        }
        if installed {
            // The nested reader reaches inner first; check outer separately.
            assert_ne!(gtk_bindings_activate(outer, F8, 0), 0);
            assert_eq!(gtk_window_get_focus(root), reader);
        }
    }
    gtk_widget_destroy(root);
}

#[test]
#[ignore = "requires GTK 3 on a private display"]
fn compact_keeps_text_caret_and_split_retains_native_dividers() {
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0, "GTK display required");
        exercise(false);
        exercise(true);
    }
}
