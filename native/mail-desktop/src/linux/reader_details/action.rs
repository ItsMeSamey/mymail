//! ATK can retain a button and click it without a GTK press. Never recycle
//! that accessible across reader offers, even at an identical label/position.
use super::super::gtk::*;
use std::{cell::{Cell, RefCell}, ffi::c_ulong, ptr};

unsafe extern "C" {
    fn g_object_ref(widget: Widget) -> Widget;
    fn g_object_ref_sink(widget: Widget) -> Widget;
    fn g_object_unref(widget: Widget);
    fn g_signal_handler_is_connected(widget: Widget, id: c_ulong) -> i32;
    fn g_signal_handler_disconnect(widget: Widget, id: c_ulong);
    fn gtk_box_reorder_child(parent: Widget, child: Widget, position: i32);
}
struct Button<K> { widget: Widget, key: K, signal: Cell<c_ulong> }
impl<K> Button<K> {
    unsafe fn connect(&self, callback: *const (), window: Widget) {
        if !window.is_null() && self.signal.get() == 0 {
            self.signal.set(g_signal_connect_data(self.widget, c"clicked".as_ptr(),
                std::mem::transmute::<*const (), unsafe extern "C" fn()>(callback), window, None, 0));
        }
    }
}
impl<K> Drop for Button<K> {
    fn drop(&mut self) {
        unsafe {
            let id = self.signal.get();
            if id != 0 && g_signal_handler_is_connected(self.widget, id) != 0 {
                g_signal_handler_disconnect(self.widget, id);
            }
            gtk_widget_destroy(self.widget);
            g_object_unref(self.widget);
        }
    }
}

pub(super) struct Slot<K> {
    make: unsafe fn() -> Widget, clicked: *const (), position: i32, host: Cell<Widget>,
    current: RefCell<Option<Button<K>>>, denied: RefCell<Option<K>>, revision: Cell<u64>,
}
impl<K: Clone + Eq> Slot<K> {
    pub(super) fn new(make: unsafe fn() -> Widget, clicked: *const (), position: i32) -> Self {
        Self { make, clicked, position, host: Default::default(), current: Default::default(),
            denied: Default::default(), revision: Default::default() }
    }
    pub(super) unsafe fn connect(&self, host: Widget) {
        self.host.set(host);
        if let Some(b) = self.current.borrow().as_ref() { b.connect(self.clicked, host); }
    }
    pub(super) fn widget(&self) -> Widget {
        self.current.borrow().as_ref().map_or(ptr::null_mut(), |b| b.widget)
    }
    pub(super) unsafe fn offered(&self, widget: Widget) -> Option<K> {
        let current = self.current.borrow();
        let b = current.as_ref()?;
        (b.widget == widget && gtk_widget_get_mapped(widget) != 0 && gtk_widget_is_sensitive(widget) != 0)
            .then(|| b.key.clone())
    }
    pub(super) fn deny(&self, key: K) { self.denied.replace(Some(key)); }

    pub(super) unsafe fn bind(&self, parent: Widget, fallback: Widget, offered: Option<K>) {
        let visit = self.revision.get().wrapping_add(1);
        self.revision.set(visit);
        if self.denied.borrow().as_ref() != offered.as_ref() { self.denied.take(); }
        let wanted = offered.filter(|o| self.denied.borrow().as_ref() != Some(o));
        if self.current.borrow().as_ref().map(|b| &b.key) == wanted.as_ref() { return; }
        let old = self.current.take(); // Revoke before destroy/parent notifications.
        let root = gtk_widget_get_toplevel(parent);
        let moved = old.as_ref().is_some_and(|b| gtk_widget_get_mapped(b.widget) != 0 && gtk_window_get_focus(root) == b.widget);
        drop(old);
        let current = || self.revision.get() == visit;
        if let Some(key) = wanted.filter(|_| current()) {
            let widget = g_object_ref_sink((self.make)());
            let staged = Button { widget, key, signal: Cell::new(0) };
            gtk_box_pack_start(parent, widget, 0, 0, 0);
            if !current() { return; }
            gtk_box_reorder_child(parent, widget, self.position);
            if !current() { return; }
            staged.connect(self.clicked, self.host.get());
            g_object_ref(widget); // show may synchronously retire this publication.
            self.current.replace(Some(staged));
            gtk_widget_show_all(widget);
            g_object_unref(widget);
        }
        if moved && current() && !fallback.is_null() && gtk_window_get_focus(root).is_null()
            && gtk_widget_get_mapped(fallback) != 0 && gtk_widget_is_sensitive(fallback) != 0 {
            gtk_widget_grab_focus(fallback);
        }
    }
}
