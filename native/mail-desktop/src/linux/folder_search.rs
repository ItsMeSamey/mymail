//! Modal input without a nested GTK loop. The window owns one search
//! and at most one idle source. Edits and destruction revoke both results
//! and pending reads before another event can publish them.
use super::{gtk::*, SinglePane, Window};
use crate::{reader_navigation::Target, store::search::{input, Search, CHANGED, INVALID, RESULT_LIMIT}};
use std::{cell::{Cell, RefCell}, ffi::{c_char, CStr}, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_dialog_new() -> Widget;
    fn gtk_dialog_get_content_area(dialog: Widget) -> Widget;
    fn gtk_dialog_add_button(dialog: Widget, label: *const c_char, response: i32) -> Widget;
    fn gtk_dialog_set_default_response(dialog: Widget, response: i32);
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_container_set_border_width(container: Widget, width: u32);
    fn gtk_entry_new() -> Widget;
    fn gtk_entry_set_activates_default(entry: Widget, enabled: i32);
    fn gtk_entry_set_max_length(entry: Widget, len: i32);
    fn gtk_entry_get_text(entry: Widget) -> *const c_char;
    fn g_object_ref(widget: Widget) -> Widget;
    fn g_object_ref_sink(widget: Widget) -> Widget;
    fn g_object_unref(widget: Widget);
    fn g_main_current_source() -> Widget;
    fn g_source_get_id(source: Widget) -> u32;
}

const SEARCH: i32 = 1;
const MORE: i32 = 2;
const OPEN: i32 = 3;

pub(super) struct Form {
    dialog: Widget,
    entry: Widget,
    list: Widget,
    note: Widget,
    open: Widget,
    more: Widget,
    idle: Cell<u32>,
    search: RefCell<Search>,
    busy: Cell<bool>,
    edited: Cell<bool>,
    closing: Cell<bool>,
}

struct HeldList(Widget);
impl Drop for HeldList {
    fn drop(&mut self) { unsafe { g_object_unref(self.0); } }
}

impl Form {
    unsafe fn stop(&self) {
        let id = self.idle.replace(0);
        if id != 0 { super::g_source_remove(id); }
    }

    fn owns_dialog(&self, w: &Window) -> bool {
        w.folder_search.borrow().as_ref().is_some_and(|owner| ptr::eq(self, Rc::as_ptr(owner)))
    }

    fn attached(&self, w: &Window) -> bool { !self.closing.get() && self.owns_dialog(w) }

    unsafe fn close_now(&self, w: &Window) {
        if self.owns_dialog(w) {
            w.folder_search.take();
            self.stop();
            gtk_widget_destroy(self.dialog);
        }
    }

    unsafe fn reset(&self, w: &Window) -> bool {
        self.stop();
        if !self.attached(w) { return false; }
        gtk_widget_set_sensitive(self.open, 0);
        if !self.attached(w) { return false; }
        gtk_widget_set_sensitive(self.more, 0);
        if !self.attached(w) { return false; }
        let list = HeldList(g_object_ref(self.list));
        // Don't hand GTK a foreach callback over rows that synchronous native
        // notifications may retire. Drop each current first row separately.
        for _ in 0..RESULT_LIMIT {
            if !self.attached(w) { return false; }
            let row = gtk_list_box_get_row_at_index(list.0, 0);
            if row.is_null() { return true; }
            gtk_widget_destroy(row);
        }
        self.attached(w) && gtk_list_box_get_row_at_index(list.0, 0).is_null()
    }

    unsafe fn finish(&self, w: &Window) {
        // Edits revoke the logical batch immediately, but clearing controls
        // inside the native insert/select stack would invalidate their pointers.
        if self.edited.replace(false) && self.reset(w) {
            gtk_label_set_text(self.note, c"".as_ptr());
        }
        self.edited.set(false); // reentrant edits during reset already see empty results
        self.busy.set(false);
        if self.closing.get() { self.close_now(w); }
    }
}

pub(super) unsafe fn open(w: &Window, data: Widget) -> bool {
    if w.folder_search_retired.get() || w.folder_search.borrow().is_some() { return true; }
    let Some(search) = w.app.try_borrow().ok().and_then(|app| Search::capture(&app)) else {
        if w.app.try_borrow_mut().is_ok() { w.set_notice(CHANGED); }
        return true;
    };
    let d = gtk_dialog_new();
    if w.folder_search_retired.get() { gtk_widget_destroy(d); return true; }
    gtk_window_set_title(d, c"Search this folder".as_ptr());
    gtk_window_set_transient_for(d, w.root());
    // Window::destroyed and the dialog close/delete handlers retire through
    // Form::finish. Destroy-with-parent would bypass this while GTK is inserting
    // or clearing rows in an outer callback.
    gtk_window_set_modal(d, 1);
    gtk_window_set_default_size(d, 520, 390);
    let content = gtk_box_new(1, 8);
    gtk_container_set_border_width(content, 12);
    gtk_box_pack_start(gtk_dialog_get_content_area(d), content, 1, 1, 0);
    let label = gtk_label_new_with_mnemonic(c"_Subject or sender in cached messages".as_ptr());
    gtk_label_set_xalign(label, 0.0);
    let entry = gtk_entry_new();
    gtk_entry_set_max_length(entry, input::GTK_LIMIT);
    gtk_entry_set_activates_default(entry, 1);
    gtk_label_set_mnemonic_widget(label, entry);
    for item in [label, entry] { gtk_box_pack_start(content, item, 0, 1, 0); }
    let scroll = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
    gtk_scrolled_window_set_policy(scroll, 2, 1);
    let list = gtk_list_box_new();
    gtk_list_box_set_selection_mode(list, 2);
    gtk_list_box_set_activate_on_single_click(list, 0);
    accessible_name(list, c"Search results");
    gtk_container_add(scroll, list);
    gtk_box_pack_start(content, scroll, 1, 1, 0);
    let note = gtk_label_new(ptr::null());
    gtk_label_set_xalign(note, 0.0);
    gtk_label_set_line_wrap(note, 1);
    gtk_box_pack_start(content, note, 0, 1, 0);
    gtk_dialog_add_button(d, c"_Close".as_ptr(), -7);
    gtk_dialog_add_button(d, c"_Search".as_ptr(), SEARCH);
    gtk_dialog_set_default_response(d, SEARCH);
    let more = gtk_dialog_add_button(d, c"_More".as_ptr(), MORE);
    let open = gtk_dialog_add_button(d, c"_Open".as_ptr(), OPEN);
    gtk_widget_set_sensitive(open, 0);
    gtk_widget_set_sensitive(more, 0);
    if w.folder_search_retired.get() || w.folder_search.borrow().is_some() {
        gtk_widget_destroy(d);
        return true;
    }
    let form = Rc::new(Form {
        dialog: d, entry, list, note, open, more, idle: Cell::new(0), search: RefCell::new(search),
        busy: Cell::new(true), edited: Cell::new(false), closing: Cell::new(false),
    });
    w.folder_search.replace(Some(form.clone()));
    connect(d, c"destroy", destroyed as *const (), data);
    connect(d, c"delete-event", deleted as *const (), data);
    connect(d, c"response", respond as *const (), data);
    connect(entry, c"changed", changed as *const (), data);
    connect(list, c"row-activated", activated as *const (), data);
    gtk_widget_show_all(d);
    form.finish(w);
    true
}

pub(super) unsafe fn shutdown(w: &Window) {
    w.folder_search_retired.set(true);
    close(w);
}

pub(super) unsafe fn close(w: &Window) {
    let Some(form) = w.folder_search.borrow().clone() else { return };
    if form.busy.get() {
        // The native list may still be running an insert or selection signal.
        // Revoke ownership now, but don't destroy the dialog inside that call.
        form.closing.set(true);
        form.stop();
    } else {
        form.close_now(w);
    }
}

unsafe extern "C" fn deleted(d: Widget, _: Widget, data: Widget) -> i32 {
    let w = &*data.cast::<Window>();
    let current = w.folder_search.borrow().as_ref().is_some_and(|form| form.dialog == d);
    if current { close(w); }
    1 // suppress GTK's default destruction; close is possibly deferred
}

unsafe extern "C" fn destroyed(d: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    if w.folder_search.borrow().as_ref().is_some_and(|f| f.dialog == d) {
        if let Some(form) = w.folder_search.take() { form.stop(); }
    }
}

unsafe extern "C" fn changed(entry: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let Some(form) = w.folder_search.borrow().clone().filter(|f| f.entry == entry) else { return };
    form.search.borrow_mut().clear();
    form.edited.set(true);
    if !form.busy.replace(true) { form.finish(w); }
}

unsafe extern "C" fn activated(list: Widget, row: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let Some(form) = w.folder_search.borrow().clone().filter(|f| f.list == list) else { return };
    if !row.is_null() && row == gtk_list_box_get_selected_row(list) { respond(form.dialog, OPEN, data); }
}

unsafe extern "C" fn respond(d: Widget, action: i32, data: Widget) {
    let w = &*data.cast::<Window>();
    let Some(form) = w.folder_search.borrow().clone().filter(|f| f.dialog == d) else { return };
    if !matches!(action, SEARCH | MORE | OPEN) { close(w); return; }
    if !form.attached(w) || w.publishing.get() || !window_accepts_input(d, Some(d)) || form.busy.replace(true) { return; }
    respond_current(w, &form, action, data);
    form.finish(w);
}

unsafe fn respond_current(w: &Window, form: &Form, action: i32, data: Widget) {
    if action == OPEN {
        if gtk_widget_is_sensitive(form.open) == 0 { return; }
        let row = gtk_list_box_get_selected_row(form.list);
        if row.is_null() { return; }
        let Ok(index) = usize::try_from(gtk_list_box_row_get_index(row)) else { return };
        let Ok(mut app) = w.app.try_borrow_mut() else { return };
        let request = app.cross_reader_page(Target::Hit(&form.search.borrow(), index),
            |_, _| true, |req| w.async_reader.request(req).is_ok());
        drop(app);
        form.close_now(w);
        if request.is_none() { w.set_notice(CHANGED); return; }
        w.inline_cids.retire();
        w.single.set(SinglePane::Reader);
        w.publish_messages(None);
        gtk_label_select_region(w.title, 0, 0);
        return;
    }
    if action == MORE && gtk_widget_is_sensitive(form.more) == 0 { return; }
    let original = form.search.borrow().query_revision();
    if !form.reset(w) || form.search.borrow().query_revision() != original { return; }
    let raw = gtk_entry_get_text(form.entry);
    let text = if raw.is_null() { "" } else { CStr::from_ptr(raw).to_str().unwrap_or_default() };
    let started = form.search.borrow_mut().start(text, action == MORE);
    if !started {
        gtk_label_set_text(form.note, cstring(INVALID).as_ptr());
        return;
    }
    let (revision, status) = {
        let search = form.search.borrow();
        (search.query_revision(), search.status())
    };
    gtk_label_set_text(form.note, cstring(status).as_ptr());
    if form.attached(w) && form.search.borrow().query_revision() == revision {
        form.idle.set(super::g_idle_add_full(200, slice, data, None));
    }
}

unsafe extern "C" fn slice(data: Widget) -> i32 {
    let w = &*data.cast::<Window>();
    let Some(form) = w.folder_search.borrow().clone() else { return 0 };
    let source = g_main_current_source();
    if source.is_null() || form.idle.get() != g_source_get_id(source) || !form.attached(w) { return 0; }
    let step = w.app.try_borrow().ok().and_then(|app| form.search.borrow_mut().step(&app));
    if step == Some(true) { return 1; }
    form.idle.set(0);
    if step.is_none() {
        close(w);
        if w.folder_search.borrow().is_none() && w.app.try_borrow_mut().is_ok() { w.set_notice(CHANGED); }
        return 0;
    }
    if form.busy.replace(true) { return 0; }
    publish(w, &form);
    form.finish(w);
    0
}

unsafe fn publish(w: &Window, form: &Form) {
    let Some(results) = form.search.borrow().results() else { return };
    let current = || form.attached(w) && form.search.borrow().owns(&results);
    if !current() { return; }
    let list = HeldList(g_object_ref(form.list));
    for item in results.labels() {
        if !current() { return; }
        let label = g_object_ref_sink(gtk_label_new(cstring(item).as_ptr()));
        gtk_label_set_xalign(label, 0.0);
        gtk_label_set_ellipsize(label, 3);
        gtk_widget_set_tooltip_text(label, cstring(item).as_ptr());
        super::margins(label, 8, 6);
        if current() { gtk_list_box_insert(list.0, label, -1); }
        g_object_unref(label);
    }
    if !current() { return; }
    gtk_widget_show_all(list.0);
    if !current() { return; }
    let first = gtk_list_box_get_row_at_index(list.0, 0);
    if !first.is_null() { gtk_list_box_select_row(list.0, first); }
    if !current() { return; }
    gtk_widget_set_sensitive(form.open, i32::from(!first.is_null()));
    if !current() { return; }
    gtk_widget_set_sensitive(form.more, i32::from(results.more()));
    if current() { gtk_label_set_text(form.note, cstring(results.status()).as_ptr()); }
}
