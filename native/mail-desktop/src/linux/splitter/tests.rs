use super::*;
use crate::{linux::{self, async_reader::AsyncReader}, tests::Fixture, App};
use std::time::{Duration, Instant};

unsafe extern "C" {
    fn atk_value_set_value(value: Widget, position: f64);
    fn gtk_widget_set_default_direction(direction: i32);
    fn gtk_window_present(window: Widget);
    fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
}

unsafe fn wait_for(test: impl Fn() -> bool) {
    let deadline = Instant::now() + Duration::from_secs(3);
    while !test() {
        assert!(Instant::now() < deadline, "native splitter did not settle");
        if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
    }
}

#[test]
#[ignore = "requires a private GTK display"]
fn real_atk_edits_survive_layout_but_compact_allocation_cannot_edit_either_width() {
    let fixture = Fixture::new();
    if !linux::reader_back::private_child(concat!(module_path!(), "::real_atk_edits_survive_layout_but_compact_allocation_cannot_edit_either_width"), &fixture) { return; }
    fixture.populate();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        for dir in [1, 2] {
            gtk_widget_set_default_direction(dir);
            let root = gtk_window_new(0);
            gtk_window_set_default_size(root, 1100, 580);
            let path = fixture.path();
            let mut w = Box::new(Window::new(App::open(&path), root, AsyncReader::new(&path).unwrap()));
            let data = ptr::from_mut(&mut *w).cast();
            linux::gtk::connect(w.column, c"size-allocate", linux::allocated as *const (), data);
            let panes = w.shell.dividers();
            for p in panes { super::connect(p, data); }
            w.present(root);
            gtk_window_present(root);
            linux::first_launch_tests::resize(root, &w, 1100);
            let ready = |i: usize| w.pending_layout.get() == 0 && admits_value(&w, panes[i], i);
            wait_for(|| ready(0) && ready(1));
            // Virtual accessibility focus does not imply GTK keyboard focus.
            gtk_widget_grab_focus(w.settings);
            for (i, p) in panes.iter().copied().enumerate() {
                wait_for(|| ready(i));
                assert_eq!(gtk_window_get_focus(root), w.settings);
                let width = gtk_paned_get_position(p) + 11;
                atk_value_set_value(gtk_widget_get_accessible(p), f64::from(width));
                let (folders, feed) = w.panes.borrow().remembered_widths();
                assert_eq!(if i == 0 { folders } else { feed }, width as f32);
                w.layout();
                assert_eq!(gtk_paned_get_position(p), width);
            }
            let remembered = w.panes.borrow().remembered_widths();
            linux::first_launch_tests::resize(root, &w, 450);
            for pane in panes { atk_value_set_value(gtk_widget_get_accessible(pane), 23.); }
            linux::first_launch_tests::resize(root, &w, 1100);
            assert_eq!(w.panes.borrow().remembered_widths(), remembered);
            assert_eq!((gtk_paned_get_position(panes[0]), gtk_paned_get_position(panes[1])),
                (remembered.0 as i32, remembered.1 as i32));
            w.async_reader.close();
            let pending = w.pending_layout.replace(0);
            if pending != 0 { linux::g_source_remove(pending); }
            gtk_widget_destroy(root);
        }
    }
}
