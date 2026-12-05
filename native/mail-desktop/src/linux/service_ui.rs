//! Async settings work holds only lightweight Rust state. A GTask callback
//! runs on the GTK context that created it and never revives a closed popover.
use super::{captions::caption, gtk::*};
use smallthingz_native_ui::gtk_status_menu::{StatusControls, StatusMenu};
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
    fn g_object_set_data_full(object: Pointer, key: *const c_char, value: Pointer, destroy: Destroy);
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
    panel: StatusControls,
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
        Ok(current) => match (current.enabled, current.running) {
            (true, true) => OnRunning,
            (true, false) => OnStopped,
            (false, true) => OffRunning,
            (false, false) => Off,
        },
        Err(_) => ReadFailure,
    };
    let state = caption(state);
    let failed_message = reply.change_error.as_ref().map(|_| {
        cstring(&format!("{}\n{}", state.to_string_lossy(), caption(WriteFailure).to_string_lossy()))
    });
    let diagnostic = reply.change_error.as_ref().or(reply.observed.as_ref().err())
        .map(|error| cstring(&error.to_string()));
    ui.panel.settled(reply.observed.as_ref().ok().map(|s| s.enabled),
        failed_message.as_deref().unwrap_or(state), diagnostic.as_deref());
    ui.busy.set(false);
}

unsafe fn submit(ui: &Controls, request: Request) {
    if ui.destroyed.get() || ui.busy.replace(true) { return; }
    let message = match &request {
        Request::Read => Checking,
        Request::Set { enabled, .. } => {
            *CHANGES.lock().unwrap_or_else(|poison| poison.into_inner()) += 1;
            if *enabled { Starting } else { Stopping }
        }
    };
    ui.panel.pending(caption(message));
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
unsafe extern "C" fn toggle(_: Widget, data: Pointer) {
    let ui = &*data.cast::<Controls>();
    if !ui.busy.get() {
        submit(ui, Request::Set {
            enabled: ui.panel.active(), profile: ui.profile.clone(),
        });
    }
}
unsafe extern "C" fn destroyed(_: Widget, data: Pointer) {
    (&*data.cast::<Controls>()).destroyed.set(true);
}

pub(super) unsafe fn button(root: Widget, profile: &Path) -> Widget {
    let menu = StatusMenu::new(c"preferences-system-symbolic", caption(Settings),
        caption(BackgroundService), caption(Retry), Some(super::storage_ui::action(root, profile)));
    let (check, retry) = (menu.controls.toggle(), menu.controls.retry());
    let ui = Rc::into_raw(Rc::new(Controls {
        profile: profile.to_owned(), panel: menu.controls, busy: Cell::new(false), destroyed: Cell::new(false),
    })).cast_mut().cast();
    g_object_set_data_full(menu.popover, c"mail-service-controls".as_ptr(), ui, Some(drop_controls));
    connect(menu.popover, c"destroy", destroyed as *const (), ui);
    connect(menu.popover, c"show", read as *const (), ui);
    connect(check, c"toggled", toggle as *const (), ui);
    connect(retry, c"clicked", read as *const (), ui);
    menu.button
}
