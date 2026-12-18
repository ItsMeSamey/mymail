//! Async settings work holds only lightweight Rust state. A GTask callback
//! runs on the GTK context that created it and never revives a closed popover.
use super::{captions::caption, gtk::*};
use smallthingz_native_ui::gtk_status_menu::{StatusControls, StatusMenu};
use smallthingz_native_ui::mail::pane_labels::PaneLabel::*;
use crate::linux_platform::service;
use std::cell::Cell;
use std::ffi::{c_char, c_void};
use std::path::PathBuf;
use std::ptr;
use std::rc::Rc;
use std::sync::{Condvar, Mutex};

type Pointer = *mut c_void;
type Destroy = Option<unsafe extern "C" fn(Pointer)>;

#[link(name = "libgio-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_task_new(source: Pointer, cancellable: Pointer,
        callback: unsafe extern "C" fn(Pointer, Pointer, Pointer), data: Pointer) -> Pointer;
    fn g_task_set_task_data(task: Pointer, data: Pointer, destroy: Destroy);
    fn g_task_run_in_thread(task: Pointer, worker: unsafe extern "C" fn(Pointer, Pointer, Pointer, Pointer));
    fn g_task_return_pointer(task: Pointer, result: Pointer, destroy: Destroy);
    fn g_task_propagate_pointer(task: Pointer, error: *mut Pointer) -> Pointer;
}
unsafe extern "C" {
    fn g_object_set_data_full(object: Pointer, key: *const c_char, value: Pointer, destroy: Destroy);
    fn g_object_ref(object: Pointer) -> Pointer;
    fn g_object_unref(object: Pointer);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    pub(super) fn gtk_menu_button_get_popover(button: Widget) -> Widget;
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
    fn gtk_combo_box_text_remove_all(combo: Widget);
    fn gtk_widget_get_allocated_height(widget: Widget) -> i32;
    fn gtk_container_remove(container: Widget, child: Widget);
    fn gtk_label_get_type() -> usize;
    fn g_type_check_instance_is_a(instance: Widget, ty: usize) -> i32;
    fn gtk_scrolled_window_set_propagate_natural_width(scroll: Widget, natural: i32);
    fn gtk_scrolled_window_set_propagate_natural_height(scroll: Widget, natural: i32);
    fn gtk_scrolled_window_set_max_content_height(scroll: Widget, height: i32);
    fn gtk_cell_layout_get_cells(layout: Widget) -> *mut ListNode;
    fn g_object_set(object: Widget, property: *const c_char, ...);
}

enum Request {
    Read,
    Set { enabled: bool, profile: PathBuf },
}

// Commit an explicit change even if the last window closes before systemd
// replies. Waiting at shutdown never dispatches callbacks into destroyed UI.
static CHANGES: Mutex<usize> = Mutex::new(0);
static FINISHED: Condvar = Condvar::new();

pub(super) unsafe fn changing_service(settings: Widget) -> bool {
    let popover = gtk_menu_button_get_popover(settings);
    g_object_get_data(popover, c"mail-service-controls".as_ptr()).cast::<Controls>()
        .as_ref().is_none_or(|ui| ui.changing.get())
}

pub(super) fn finish_changes() {
    let pending = CHANGES.lock().unwrap_or_else(|poison| poison.into_inner());
    drop(FINISHED.wait_while(pending, |count| *count != 0)
        .unwrap_or_else(|poison| poison.into_inner()));
}

struct Reply {
    observed: std::io::Result<service::Status>,
    change_error: Option<std::io::Error>,
}

// At most one GTask. Zero means idle; every mapped presentation has a
// nonzero epoch. Reopening while busy requests only a fresh observation.
#[derive(Default)]
struct StatusWork {
    origin: Cell<u64>,
    failure: Cell<Option<std::io::Error>>,
}
impl StatusWork {
    fn begin(&self, visible: Option<u64>) -> bool {
        let Some(visit) = visible else { return false };
        if self.origin.get() != 0 { return false; }
        self.origin.set(visit);
        true
    }

    fn finish(&self, failed: Option<std::io::Error>, visible: impl Fn() -> Option<u64>,
        publish: impl FnOnce(Option<&std::io::Error>)) -> bool {
        let origin = self.origin.get();
        if let Some(error) = failed { self.failure.set(Some(error)); }
        if visible() == Some(origin) {
            let error = self.failure.take();
            publish(error.as_ref()); // may synchronously unmap/remap
            if visible() != Some(origin) { self.failure.set(error); }
        }
        self.origin.set(0);
        visible().is_some_and(|v| v != origin)
    }
}

struct Controls {
    account: super::AccountRef,
    panel: StatusControls,
    popover: Widget,
    inbox: InboxControls,
    visit: Cell<u64>,
    status: StatusWork,
    changing: Cell<bool>,
    destroyed: Cell<bool>,
}

impl Controls {
    /// The pinned StatusMenu keeps its toggle, status and retry in the same box.
    /// A GTK property or toggle signal can destroy that box during a shared
    /// update. Hold its children for this call only, across all native setters.
    unsafe fn with_panel(&self, update: impl FnOnce(&StatusControls)) {
        struct Children(Vec<Widget>);
        impl Drop for Children {
            fn drop(&mut self) {
                for &widget in &self.0 { unsafe { g_object_unref(widget) }; }
            }
        }
        unsafe extern "C" fn retain(widget: Widget, data: Pointer) {
            (*data.cast::<Children>()).0.push(g_object_ref(widget));
        }
        let mut children = Children(Vec::with_capacity(4));
        gtk_container_foreach(gtk_widget_get_parent(self.panel.toggle()), retain,
            ptr::from_mut(&mut children).cast());
        update(&self.panel);
    }
}

unsafe extern "C" fn free_box<T>(data: Pointer) {
    drop(Box::from_raw(data.cast::<T>()));
}

unsafe extern "C" fn drop_controls(data: Pointer) {
    drop(Rc::from_raw(data.cast::<Controls>()));
}

unsafe extern "C" fn work(task: Pointer, _: Pointer, data: Pointer, _: Pointer) {
    let change_error = match &*data.cast::<Request>() {
        Request::Read => None,
        Request::Set { enabled, profile } => {
            let result = service::set_enabled_for_profile(*enabled, profile).err();
            let mut pending = CHANGES.lock().unwrap_or_else(|poison| poison.into_inner());
            *pending -= 1;
            FINISHED.notify_all();
            result
        }
    };
    // A failed command may still have changed the unit before it failed.
    let reply = Reply { observed: service::status(), change_error };
    g_task_return_pointer(task, Box::into_raw(Box::new(reply)).cast(), Some(free_box::<Reply>));
}

unsafe extern "C" fn finish(_: Pointer, task: Pointer, data: Pointer) {
    let ui = Rc::from_raw(data.cast::<Controls>());
    let Reply { observed, change_error } =
        *Box::from_raw(g_task_propagate_pointer(task, ptr::null_mut()).cast::<Reply>());
    if ui.destroyed.get() { return; }
    let refresh = ui.status.finish(change_error, || visible(&ui), |error| {
        present(&ui, &observed, error);
    });
    ui.changing.set(false);
    if refresh { submit(ui, None); } // read only: never replay a SET
}

unsafe fn visible(ui: &Controls) -> Option<u64> {
    (!ui.destroyed.get() && gtk_widget_get_mapped(ui.popover) != 0).then(|| ui.visit.get())
}

unsafe fn present(ui: &Controls, observed: &std::io::Result<service::Status>, error: Option<&std::io::Error>) {
    let state = match observed {
        Ok(current) => match (current.enabled, current.running) {
            (true, true) => OnRunning,
            (true, false) => OnStopped,
            (false, true) => OffRunning,
            (false, false) => Off,
        },
        Err(_) => ReadFailure,
    };
    let state = caption(state);
    let failed_message = error.map(|_| {
        cstring(&format!("{}\n{}", state.to_string_lossy(), caption(WriteFailure).to_string_lossy()))
    });
    let diagnostic = error.or(observed.as_ref().err())
        .map(|error| cstring(&error.to_string()));
    // The shared service panel focuses its toggle or retry on settlement.
    // Do not take the user's focus away from the independent appearance choice.
    let visit = visible(ui);
    let root = gtk_widget_get_toplevel(ui.popover);
    let focus = gtk_window_get_focus(root);
    let keep = [ui.inbox.sender_order, ui.inbox.correspondent_names, ui.inbox.preview_lines, ui.inbox.date_format, ui.inbox.sort_by.button, ui.inbox.date_order, ui.inbox.startup.button, ui.inbox.quoting.button, ui.inbox.switch, ui.inbox.manage].into_iter().find(|&w| {
        visit.is_some() && !focus.is_null() && (focus == w || gtk_widget_is_ancestor(focus, w) != 0)
    });
    ui.with_panel(|panel| panel.settled(observed.as_ref().ok().map(|s| s.enabled),
        failed_message.as_deref().unwrap_or(state), diagnostic.as_deref()));
    if let Some(w) = keep {
        if visible(ui) == visit && [ui.panel.toggle(), ui.panel.retry()].contains(&gtk_window_get_focus(root)) {
            gtk_widget_grab_focus(w);
        }
    }
}

unsafe fn submit(ui: Rc<Controls>, enabled: Option<bool>) {
    let change = match enabled {
        Some(on) => {
            let Some(path) = super::action_profile(&ui.account) else { return };
            Some((on, path))
        }
        None => None,
    };
    if !ui.status.begin(visible(&ui)) { return; }
    ui.changing.set(enabled.is_some());
    let (message, request) = match change {
        None => (Checking, Request::Read),
        Some((enabled, profile)) => {
            *CHANGES.lock().unwrap_or_else(|poison| poison.into_inner()) += 1;
            (if enabled { Starting } else { Stopping },
                Request::Set { enabled, profile })
        }
    };
    ui.with_panel(|panel| panel.pending(caption(message)));
    if enabled.is_some() && visible(&ui).is_some_and(|v| v != ui.status.origin.get()) {
        // If pending() reentered a different visit, its final Starting/Stopping
        // label must not overwrite the new visit's Checking state.
        ui.with_panel(|panel| panel.pending(caption(Checking)));
    }
    // The launching signal owns a strong lease across pending(), which can
    // reenter. An admitted SET must finish even if its menu was just closed.
    let task = g_task_new(ptr::null_mut(), ptr::null_mut(), finish, Rc::into_raw(ui).cast_mut().cast());
    g_task_set_task_data(task, Box::into_raw(Box::new(request)).cast(), Some(free_box::<Request>));
    g_task_run_in_thread(task, work);
    g_object_unref(task);
}

unsafe fn lease(data: Pointer) -> Rc<Controls> {
    let ui = data.cast::<Controls>();
    Rc::increment_strong_count(ui);
    Rc::from_raw(ui)
}

unsafe extern "C" fn mapped(_: Widget, data: Pointer) {
    let ui = lease(data);
    if let Some(visit) = visible(&ui) {
        let origin = ui.status.origin.get();
        if origin == 0 { submit(ui, None); }
        else if origin != visit { ui.with_panel(|panel| panel.pending(caption(Checking))); }
    }
}
unsafe extern "C" fn read(_: Widget, data: Pointer) {
    submit(lease(data), None);
}
unsafe extern "C" fn toggle(_: Widget, data: Pointer) {
    let ui = lease(data);
    if ui.status.origin.get() == 0 && visible(&ui).is_some() {
        let enabled = ui.panel.active();
        submit(ui, Some(enabled));
    }
}
// One physical edge per departure. GtkPopover::closed and GtkWidget::hide
// are companion notifications and must not retire a subsequent mapped visit.
unsafe extern "C" fn end_visit(_: Widget, data: Pointer) {
    let ui = &*data.cast::<Controls>();
    ui.visit.set(ui.visit.get().checked_add(1).expect("exhausted settings visits"));
}

unsafe extern "C" fn destroyed(_: Widget, data: Pointer) {
    (&*data.cast::<Controls>()).destroyed.set(true);
}

#[derive(Clone, Copy)]
pub(super) struct InboxControls { pub sender_order: Widget, pub correspondent_names: Widget, pub preview_lines: Widget, pub date_format: Widget, pub sort_by: super::settings_choice::Field, pub date_order: Widget, order_caption: Widget, pub startup: super::settings_choice::Field, pub quoting: super::settings_choice::Field, pub switch: Widget, pub manage: Widget, scroll: Widget }

impl InboxControls {
    pub(super) unsafe fn bind_sort(&self, app: &crate::App, window: &super::Window) {
        use crate::catalog::SortFieldLabels as _;
        use crate::store::DateOrder::EarliestFirst;
        let sort = app.inbox_sort();
        let previous = window.shown_sort.replace(sort);
        let field = sort.field();
        let alternatives = super::settings_choice::ALTERNATIVES.map(|f| app.sort_field_available(f));
        let changed = window.shown_alternatives.replace(alternatives) != alternatives;
        let available = alternatives.contains(&true);
        let button = self.sort_by.button;
        let restore = if (changed || (previous != sort && self.sort_by.popup_mapped())) && gtk_widget_get_mapped(button) != 0 {
            let root = gtk_widget_get_toplevel(button);
            let focus = gtk_window_get_focus(root);
            let owned = !focus.is_null() && (focus == button || gtk_widget_is_ancestor(focus, button) != 0);
            self.sort_by.dismiss(window);
            (owned && !available).then_some(root)
        } else { None };
        let ids = super::captions::catalogs();
        let caption = field.label().label(ids);
        self.sort_by.bind_value(caption, available);
        let name = cstring(caption);
        if std::ffi::CStr::from_ptr(gtk_label_get_text(self.order_caption)) != name.as_c_str() {
            gtk_label_set_text(self.order_caption, name.as_ptr());
            accessible_name(self.date_order, &name);
        }
        // The criterion is already visible on Sort by. Keep the direction's
        // accessible name in both presentations; only Date-only needs a heading.
        gtk_widget_set_visible(self.order_caption, i32::from(!available));
        gtk_widget_set_sensitive(self.date_order, i32::from(app.store.is_some()));
        if restore.is_some_and(|root| app.store.is_some() && gtk_window_get_focus(root).is_null()) {
            gtk_widget_grab_focus(self.date_order);
        }
        if previous.field() != field {
            // Withdraw any open direction popup before its labels change meaning.
            gtk_combo_box_popdown(self.date_order);
            let next = field.direction_labels(ids);
            if previous.field().direction_labels(ids) != next {
                gtk_combo_box_text_remove_all(self.date_order);
                for text in next { gtk_combo_box_text_append_text(self.date_order, cstring(text).as_ptr()); }
            }
        }
        let index = i32::from(sort.order() == EarliestFirst);
        if gtk_combo_box_get_active(self.date_order) != index { gtk_combo_box_set_active(self.date_order, index); }
    }

    pub(super) unsafe fn fit(&self, anchor: Widget, viewport: super::Viewport) {
        let (width, height) = (viewport.width, viewport.height);
        // In a compact popover GtkComboBoxText's single-line natural width
        // can exceed the window even with a wrapping cell. Request its wrapped
        // minimum there; retain the natural width in spacious windows.
        gtk_scrolled_window_set_propagate_natural_width(self.scroll, i32::from(!super::compact_chrome(viewport)));
        // The popover arrow, border and its toolbar anchor must also fit the
        // window. Wide/tall windows still get the content's natural size.
        let headroom = gtk_widget_get_allocated_height(anchor) + 40;
        gtk_scrolled_window_set_max_content_height(self.scroll, (height - headroom).max(1));
        for combo in [self.date_format, self.date_order] {
            let cells = gtk_cell_layout_get_cells(combo);
            if !cells.is_null() {
                // The native selected value and both popup rows share this text
                // renderer. Keep the full caption; wrap long translations rather
                // than ellipsizing the very words that distinguish the choices.
                g_object_set((*cells).data, c"wrap-width".as_ptr(), (width - 100).max(1),
                    c"wrap-mode".as_ptr(), 2i32, ptr::null::<c_char>());
            }
            g_list_free(cells);
        }
    }
}

pub(super) unsafe fn wrap_caption(label: Widget) {
    gtk_label_set_line_wrap(label, 1);
    gtk_label_set_line_wrap_mode(label, 2);
    gtk_label_set_max_width_chars(label, 14);
}

unsafe fn check(actions: Widget, caption: &str, active: bool) -> Widget {
    let button = gtk_check_button_new_with_label(cstring(caption).as_ptr());
    gtk_toggle_button_set_active(button, i32::from(active));
    wrap_caption(gtk_bin_get_child(button));
    gtk_box_pack_start(actions, button, 0, 1, 0);
    button
}

unsafe fn choice<const N: usize>(actions: Widget, title: &str, values: [&str; N], selected: u8, stacked: bool) -> (Widget, Widget) {
    let name = cstring(title);
    let label = gtk_label_new(name.as_ptr());
    gtk_label_set_xalign(label, 0.);
    wrap_caption(label);
    let combo = gtk_combo_box_text_new();
    for value in values { gtk_combo_box_text_append_text(combo, cstring(value).as_ptr()); }
    gtk_combo_box_set_active(combo, i32::from(selected));
    accessible_name(combo, &name);
    gtk_label_set_mnemonic_widget(label, combo);
    // Date-format choices are translated words, not single digits. Give them
    // the popover's full width rather than competing with the translated title.
    let pair = gtk_box_new(i32::from(stacked), 4);
    gtk_box_pack_start(pair, label, i32::from(!stacked), 1, 0);
    gtk_box_pack_end(pair, combo, 0, i32::from(stacked), 0);
    gtk_box_pack_start(actions, pair, 0, 1, 0);
    (combo, label)
}

pub(super) unsafe fn button(root: Widget, account: super::AccountRef, initial: crate::store::InboxAppearance) -> (Widget, InboxControls) {
    use crate::catalog::{SortFieldLabels as _, StockLabel};
    let ids = super::captions::catalogs();
    let actions = gtk_box_new(1, 4);
    let sender_order = check(actions, StockLabel::SenderAboveSubject.label(ids), initial.sender_first);
    let correspondent_names = check(actions, StockLabel::ShowCorrespondentNames.label(ids), initial.show_correspondent_names);
    let (preview_lines, _) = choice(actions, StockLabel::PreviewLines.label(ids), ["0","1","2","3","4","5","6"],
        initial.preview_lines.get(), false);
    let (date_format, _) = choice(actions, StockLabel::DateTimeFormat.label(ids),
        crate::calendar::InboxDateFormat::ALL.map(|mode| mode.label(ids)), initial.date_format.index(), true);
    let sort_by = super::settings_choice::Field::new(actions, StockLabel::SortBy);
    let (date_order, order_caption) = choice(actions, StockLabel::SortDate.label(ids),
        crate::store::SortField::Date.direction_labels(ids), 0, true);
    gtk_widget_set_no_show_all(order_caption, 1);
    let startup = super::settings_choice::Field::new(actions, StockLabel::AutoSelectFolder);
    let quoting = super::settings_choice::Field::new(actions, StockLabel::QuoteStyle);
    let switch = super::account::open_action(StockLabel::ChooseAccount.label(ids), 'o');
    gtk_widget_set_no_show_all(switch, 1);
    gtk_box_pack_start(actions, switch, 0, 1, 0);
    let manage = super::account::open_action(crate::catalog::IMAP_MANAGE, 'i');
    gtk_widget_set_no_show_all(manage, 1);
    gtk_box_pack_start(actions, manage, 0, 1, 0);
    gtk_box_pack_start(actions, super::storage_ui::action(root, account.clone()), 0, 1, 0);
    let menu = StatusMenu::new(c"preferences-system-symbolic", caption(Settings),
        caption(BackgroundService), caption(Retry), Some(actions));
    let (check, retry) = (menu.controls.toggle(), menu.controls.retry());
    // Keep the supplier's original toggle/status/retry and action box together
    // in one viewport. GTK then scrolls whichever actual child gained focus.
    wrap_caption(gtk_bin_get_child(check));
    unsafe extern "C" fn wrap_status(child: Widget, _: Widget) {
        if g_type_check_instance_is_a(child, gtk_label_get_type()) != 0 { wrap_caption(child); }
    }
    let panel = g_object_ref(gtk_bin_get_child(menu.popover));
    gtk_container_foreach(panel, wrap_status, ptr::null_mut());
    gtk_container_remove(menu.popover, panel);
    let scroll = super::scroll(panel);
    g_object_unref(panel);
    gtk_scrolled_window_set_propagate_natural_width(scroll, 1);
    gtk_scrolled_window_set_propagate_natural_height(scroll, 1);
    gtk_container_add(menu.popover, scroll);
    gtk_widget_show_all(scroll);
    let inbox = InboxControls { sender_order, correspondent_names, preview_lines, date_format, sort_by, date_order, order_caption, startup, quoting, switch, manage, scroll };
    let ui = Rc::into_raw(Rc::new(Controls {
        account, panel: menu.controls, popover: menu.popover, inbox,
        visit: Cell::new(1), status: StatusWork::default(), changing: Cell::new(false), destroyed: Cell::new(false),
    })).cast_mut().cast();
    g_object_set_data_full(menu.popover, c"mail-service-controls".as_ptr(), ui, Some(drop_controls));
    connect(menu.popover, c"destroy", destroyed as *const (), ui);
    connect(menu.popover, c"unmap", end_visit as *const (), ui);
    connect(menu.popover, c"map", mapped as *const (), ui);
    connect(check, c"toggled", toggle as *const (), ui);
    connect(retry, c"clicked", read as *const (), ui);
    (menu.button, inbox)
}

#[cfg(test)]
pub(super) unsafe fn open_settings_without_service(w: &super::Window) {
    unsafe extern "C" {
        fn gtk_widget_get_type() -> usize;
        fn g_signal_lookup(name: *const c_char, ty: usize) -> u32;
        fn g_signal_handler_find(instance: Widget, mask: u32, id: u32, detail: u32,
            closure: Widget, func: Widget, data: Widget) -> std::ffi::c_ulong;
        fn g_signal_handler_block(instance: Widget, handler: std::ffi::c_ulong);
    }
    let pop = gtk_menu_button_get_popover(w.settings);
    let service = g_object_get_data(pop, c"mail-service-controls".as_ptr());
    let handler = g_signal_handler_find(pop, 1 | 16, g_signal_lookup(c"map".as_ptr(), gtk_widget_get_type()),
        0, ptr::null_mut(), ptr::null_mut(), service);
    assert!(handler != 0);
    g_signal_handler_block(pop, handler);
    gtk_toggle_button_set_active(w.settings, 1);
}
