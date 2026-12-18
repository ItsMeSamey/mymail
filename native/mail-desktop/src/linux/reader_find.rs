//! Find only the native text already displayed. Never search header metadata,
//! markup, a link destination, hidden recipients or another reader visit.
use super::{gtk::*, reader_text::Iter, Window};
use crate::{reader_navigation::{FindPass, FindRevision, FindVisit}, store::search::input};
use std::{cell::RefCell, ffi::{c_char, CStr}, mem::MaybeUninit, ptr};

unsafe extern "C" {
    fn gtk_search_entry_new() -> Widget;
    fn gtk_entry_set_max_length(entry: Widget, len: i32);
    fn gtk_entry_set_width_chars(entry: Widget, len: i32);
    fn gtk_entry_set_placeholder_text(entry: Widget, text: *const c_char);
    fn gtk_entry_set_text(entry: Widget, text: *const c_char);
    fn gtk_entry_get_text(entry: Widget) -> *const c_char;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_get_selection_bounds(buffer: Widget, start: *mut Iter, end: *mut Iter) -> i32;
    fn gtk_text_buffer_get_bounds(buffer: Widget, start: *mut Iter, end: *mut Iter);
    fn gtk_text_buffer_select_range(buffer: Widget, start: *const Iter, end: *const Iter);
    fn gtk_text_buffer_get_insert(buffer: Widget) -> Widget;
    fn gtk_text_view_scroll_mark_onscreen(view: Widget, mark: Widget);
    fn gtk_text_iter_forward_search(from: *const Iter, text: *const c_char, flags: i32,
        start: *mut Iter, end: *mut Iter, limit: *const Iter) -> i32;
    fn gtk_text_iter_backward_search(from: *const Iter, text: *const c_char, flags: i32,
        start: *mut Iter, end: *mut Iter, limit: *const Iter) -> i32;
}

pub(super) struct Bar {
    row: Widget,
    entry: Widget,
    prior: Widget,
    next: Widget,
    close: Widget,
    note: Widget,
    visit: RefCell<Option<FindVisit>>,
    revision: FindRevision,
}

impl Bar {
    pub(super) unsafe fn new(article: Widget) -> Self {
        let row = gtk_box_new(0, 2);
        let entry = gtk_search_entry_new();
        gtk_entry_set_max_length(entry, input::GTK_LIMIT);
        gtk_entry_set_width_chars(entry, 8);
        gtk_entry_set_placeholder_text(entry, c"Find in message".as_ptr());
        accessible_name(entry, c"Find in message");
        gtk_box_pack_start(row, entry, 1, 1, 0);
        let note = gtk_label_new(ptr::null());
        gtk_box_pack_start(row, note, 0, 1, 0);
        let [prior, next, close] = [
            (c"go-up-symbolic", c"Previous match"),
            (c"go-down-symbolic", c"Next match"),
            (c"window-close-symbolic", c"Close find"),
        ].map(|(icon, name)| {
            let button = gtk_button_new_from_icon_name(icon.as_ptr(), 1);
            accessible_name(button, name);
            gtk_widget_set_tooltip_text(button, name.as_ptr());
            gtk_box_pack_start(row, button, 0, 1, 0);
            button
        });
        gtk_box_pack_start(article, row, 0, 1, 0);
        gtk_widget_show_all(row);
        gtk_widget_set_no_show_all(row, 1);
        gtk_widget_set_visible(row, 0);
        Self { row, entry, prior, next, close, note, visit: RefCell::default(), revision: FindRevision::default() }
    }

    pub(super) unsafe fn bind(&self, data: Widget) {
        for (button, callback) in [(self.prior, previous as *const ()), (self.next, next as *const ()), (self.close, close as *const ())] {
            connect(button, c"clicked", callback, data);
        }
        connect(self.entry, c"activate", next as *const (), data);
        connect(self.entry, c"next-match", next as *const (), data);
        connect(self.entry, c"previous-match", previous as *const (), data);
        connect(self.entry, c"stop-search", close as *const (), data);
        connect(self.entry, c"changed", clear_note as *const (), data);
    }

    pub(super) unsafe fn open(&self, w: &Window) -> bool {
        if w.publishing.get() || gtk_widget_has_focus(w.reader) == 0
            || gtk_widget_get_mapped(w.reader) == 0 || !window_accepts_input(w.root(), None) { return false; }
        let Some(visit) = w.app.try_borrow().ok().and_then(|a| a.find_visit()) else { return false };
        let same_visit = self.visit.borrow().as_ref() == Some(&visit);
        if !same_visit {
            self.retire();
            self.visit.replace(Some(visit));
        }
        gtk_widget_set_visible(self.row, 1);
        gtk_widget_grab_focus(self.entry);
        true
    }

    pub(super) unsafe fn retire(&self) {
        if self.visit.take().is_some() {
            self.revision.advance();
            gtk_widget_set_visible(self.row, 0);
            gtk_entry_set_text(self.entry, c"".as_ptr());
            gtk_label_set_text(self.note, c"".as_ptr());
        }
    }

    fn current(&self, w: &Window) -> bool {
        w.app.try_borrow().ok().and_then(|a| a.find_visit())
            .is_some_and(|visit| self.visit.borrow().as_ref() == Some(&visit))
    }

    unsafe fn search(&self, w: &Window, backwards: bool) {
        if w.publishing.get() || gtk_widget_get_mapped(self.row) == 0
            || !window_accepts_input(w.root(), None) { return; }
        if !self.current(w) { self.retire(); return; }
        let id = self.revision.advance();
        let buffer = gtk_text_view_get_buffer(w.reader);
        // Avoid reopening the source and polling SQLite for each native call.
        // Full visit checks are still performed on entry and after selection.
        let current = || self.revision.owns(id) && !w.publishing.get()
            && gtk_text_view_get_buffer(w.reader) == buffer && self.revision.owns(id);
        if !current() { return; }
        let needle = gtk_entry_get_text(self.entry);
        if needle.is_null() || !CStr::from_ptr(needle).to_str().is_ok_and(input::valid) {
            gtk_label_set_text(self.note, c"1-256 chars".as_ptr());
            return;
        }
        let mut start = MaybeUninit::<Iter>::uninit();
        let mut end = MaybeUninit::<Iter>::uninit();
        let mut left = MaybeUninit::<Iter>::uninit();
        let mut right = MaybeUninit::<Iter>::uninit();
        let search = if backwards { gtk_text_iter_backward_search } else { gtk_text_iter_forward_search };
        let selected = gtk_text_buffer_get_selection_bounds(buffer, left.as_mut_ptr(), right.as_mut_ptr()) != 0;
        for pass in FindPass::plan(selected) {
            if pass != FindPass::Selection {
                gtk_text_buffer_get_bounds(buffer, left.as_mut_ptr(), right.as_mut_ptr());
            }
            let from = pass.origin(backwards, (left.as_ptr(), right.as_ptr()));
            // Entry contents belong to GTK. Reacquire the pointer only for the native call.
            if !current() { return; }
            let needle = gtk_entry_get_text(self.entry);
            if needle.is_null() { return; }
            // GTK_TEXT_SEARCH_VISIBLE_ONLY | GTK_TEXT_SEARCH_CASE_INSENSITIVE
            if search(from, needle, 1 | 4, start.as_mut_ptr(), end.as_mut_ptr(), ptr::null()) != 0 {
                if !current() { return; }
                gtk_text_buffer_select_range(buffer, start.as_ptr(), end.as_ptr());
                // Selection and scrolling can both synchronously replace the query or reader.
                if !current() || !self.current(w) || !current() { return; }
                gtk_text_view_scroll_mark_onscreen(w.reader, gtk_text_buffer_get_insert(buffer));
                if current() {
                    gtk_label_set_text(self.note, if pass == FindPass::Wrapped { c"Wrapped" } else { c"" }.as_ptr());
                }
                return;
            }
        }
        if !current() { return; }
        gtk_label_set_text(self.note, c"No match".as_ptr());
    }
}

unsafe extern "C" fn clear_note(_: Widget, data: Widget) {
    let bar = &(*data.cast::<Window>()).find;
    bar.revision.advance();
    gtk_label_set_text(bar.note, c"".as_ptr());
}
unsafe extern "C" fn next(_: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    w.find.search(w, false);
}
unsafe extern "C" fn previous(_: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    w.find.search(w, true);
}
unsafe extern "C" fn close(_: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    if gtk_widget_get_mapped(w.find.row) == 0 || !window_accepts_input(w.root(), None) { return; }
    w.find.retire();
    if gtk_widget_get_mapped(w.reader) != 0 { gtk_widget_grab_focus(w.reader); }
}
