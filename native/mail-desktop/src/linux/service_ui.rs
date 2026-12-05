//! Async settings work holds only lightweight Rust state. A GTask callback
//! runs on the GTK context that created it and never revives a closed popover.
use super::{captions::caption, gtk::*};
use smallthingz_native_ui::mail::pane_labels::PaneLabel::*;
use crate::linux_platform::service;
use std::cell::Cell;
use std::ffi::{c_char, c_void};
use std::path::{Path, PathBuf};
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
    fn gtk_menu_button_new() -> Widget;
    fn gtk_button_set_image(button: Widget, image: Widget);
    fn gtk_button_set_always_show_image(button: Widget, show: i32);
    fn gtk_toggle_button_set_inconsistent(button: Widget, inconsistent: i32);
    fn gtk_widget_get_mapped(widget: Widget) -> i32;
    fn gtk_menu_button_set_popover(button: Widget, popover: Widget);
    fn gtk_popover_new(relative_to: Widget) -> Widget;
    fn gtk_container_set_border_width(container: Widget, width: u32);
    fn gtk_button_new_with_label(label: *const c_char) -> Widget;
    fn g_object_set_data_full(object: Pointer, key: *const c_char, value: Pointer, destroy: Destroy);
    fn g_signal_connect_object(object: Pointer, signal: *const c_char, callback: unsafe extern "C" fn(Widget, Widget),
        target: Pointer, flags: u32) -> std::ffi::c_ulong;
    fn g_object_unref(object: Pointer);
}

enum Request {
    Read,
    Set { enabled: bool, profile: PathBuf },
}

// Commit an explicit change even if the last window closes before systemd
// replies. Waiting at shutdown never dispatches callbacks into destroyed UI.
static CHANGES: Mutex<usize> = Mutex::new(0);
static FINISHED: Condvar = Condvar::new();

pub(super) fn finish_changes() {
    let pending = CHANGES.lock().unwrap_or_else(|poison| poison.into_inner());
    drop(FINISHED.wait_while(pending, |count| *count != 0)
        .unwrap_or_else(|poison| poison.into_inner()));
}

struct Reply {
    observed: std::io::Result<service::Status>,
    change_error: Option<std::io::Error>,
}

struct Controls {
    profile: PathBuf,
    check: Widget,
    status: Widget,
    retry: Widget,
    busy: Cell<bool>,
    destroyed: Cell<bool>,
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
    let reply = Box::from_raw(g_task_propagate_pointer(task, ptr::null_mut()).cast::<Reply>());
    if ui.destroyed.get() { return; }

    let state = match &reply.observed {
        Ok(current) => {
            gtk_toggle_button_set_active(ui.check, i32::from(current.enabled));
            match (current.enabled, current.running) {
                (true, true) => OnRunning,
                (true, false) => OnStopped,
                (false, true) => OffRunning,
                (false, false) => Off,
            }
        }
        Err(_) => ReadFailure,
    };
    let readable = reply.observed.is_ok();
    let failed = reply.change_error.is_some() || !readable;
    let state = caption(state);
    if reply.change_error.is_some() {
        let text = format!("{}\n{}", state.to_string_lossy(), caption(WriteFailure).to_string_lossy());
        gtk_label_set_text(ui.status, cstring(&text).as_ptr());
    } else {
        gtk_label_set_text(ui.status, state.as_ptr());
    }
    // Keep system diagnostics available without expanding the status row.
    let detail = reply.change_error.as_ref().or(reply.observed.as_ref().err())
        .map(|error| cstring(&error.to_string()));
    gtk_widget_set_tooltip_text(ui.status, detail.as_ref().map_or(ptr::null(), |text| text.as_ptr()));
    gtk_widget_set_visible(ui.retry, i32::from(failed));
    gtk_widget_set_sensitive(ui.retry, 1);
    gtk_toggle_button_set_inconsistent(ui.check, i32::from(!readable));
    gtk_widget_set_sensitive(ui.check, i32::from(readable));
    if gtk_widget_get_mapped(ui.check) != 0
        && gtk_widget_has_focus(ui.check) == 0 && gtk_widget_has_focus(ui.retry) == 0
    {
        gtk_widget_grab_focus(if readable { ui.check } else { ui.retry });
    }
    ui.busy.set(false);
}

unsafe fn submit(ui: &Controls, request: Request) {
    if ui.destroyed.get() || ui.busy.replace(true) { return; }
    gtk_widget_set_sensitive(ui.check, 0);
    gtk_widget_set_sensitive(ui.retry, 0);
    let message = match &request {
        Request::Read => Checking,
        Request::Set { enabled, .. } => {
            *CHANGES.lock().unwrap_or_else(|poison| poison.into_inner()) += 1;
            if *enabled { Starting } else { Stopping }
        }
    };
    gtk_widget_set_tooltip_text(ui.status, ptr::null());
    gtk_label_set_text(ui.status, caption(message).as_ptr());
    // Only the completion, never the worker, receives this reference.
    let state = ptr::from_ref(ui);
    Rc::increment_strong_count(state);
    let task = g_task_new(ptr::null_mut(), ptr::null_mut(), finish, state.cast_mut().cast());
    g_task_set_task_data(task, Box::into_raw(Box::new(request)).cast(), Some(free_box::<Request>));
    g_task_run_in_thread(task, work);
    g_object_unref(task);
}

unsafe extern "C" fn read(_: Widget, data: Pointer) {
    submit(&*data.cast::<Controls>(), Request::Read);
}
unsafe extern "C" fn toggle(widget: Widget, data: Pointer) {
    let ui = &*data.cast::<Controls>();
    if !ui.busy.get() {
        submit(ui, Request::Set {
            enabled: gtk_toggle_button_get_active(widget) != 0, profile: ui.profile.clone(),
        });
    }
}
unsafe extern "C" fn destroyed(_: Widget, data: Pointer) {
    (&*data.cast::<Controls>()).destroyed.set(true);
}

unsafe extern "C" fn close_popover(popover: Widget, _: Widget) {
    gtk_widget_destroy(popover);
}

pub(super) unsafe fn button(root:Widget, profile: &Path) -> Widget {
    let button = gtk_menu_button_new();
    gtk_button_set_image(button, gtk_image_new_from_icon_name(c"preferences-system-symbolic".as_ptr(), 4));
    gtk_button_set_always_show_image(button, 1);
    let settings = caption(Settings);
    accessible_name(button, settings);
    gtk_widget_set_tooltip_text(button, settings.as_ptr());

    let popover = gtk_popover_new(ptr::null_mut());
    let content = gtk_box_new(1, 8);
    gtk_container_set_border_width(content, 12);
    let check = gtk_check_button_new_with_label(caption(BackgroundService).as_ptr());
    let status = gtk_label_new(ptr::null());
    gtk_label_set_xalign(status, 0.0);
    gtk_label_set_line_wrap(status, 1);
    gtk_label_set_max_width_chars(status, 36);
    gtk_label_set_line_wrap_mode(status, 2);
    let retry = gtk_button_new_with_label(caption(Retry).as_ptr());
    gtk_widget_set_no_show_all(retry, 1);
    gtk_box_pack_start(content, check, 0, 0, 0);
    gtk_box_pack_start(content, status, 0, 0, 0);
    gtk_box_pack_start(content, retry, 0, 0, 0);
    gtk_box_pack_start(content,super::storage_ui::action(root,profile),0,1,0);
    gtk_container_add(popover, content);
    gtk_widget_show_all(content);
    gtk_menu_button_set_popover(button, popover);

    let ui = Rc::into_raw(Rc::new(Controls {
        profile: profile.to_owned(), check, status, retry, busy: Cell::new(false), destroyed: Cell::new(false),
    })).cast_mut().cast();
    g_object_set_data_full(popover, c"mail-service-controls".as_ptr(), ui, Some(drop_controls));
    // The menu button normally detaches its popover. Explicit destruction
    // also releases the visible/modal and focus state on window teardown.
    g_signal_connect_object(button, c"destroy".as_ptr(), close_popover, popover, 2); // G_CONNECT_SWAPPED
    connect(popover, c"destroy", destroyed as *const (), ui);
    connect(popover, c"show", read as *const (), ui);
    connect(check, c"toggled", toggle as *const (), ui);
    connect(retry, c"clicked", read as *const (), ui);
    button
}
