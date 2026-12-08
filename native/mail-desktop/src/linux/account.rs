//! User-initiated Maildir configuration and one-shot refresh.
use super::{captions::{caption, catalogs}, gtk::*, PaneLabel, Window};
use crate::{linux_platform::worker, sync};
use std::{
    cell::Cell,
    ffi::{c_char, c_void, CStr, OsStr},
    os::unix::ffi::OsStrExt,
    path::{Path, PathBuf},
    ptr,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
};

unsafe extern "C" {
    fn gtk_file_chooser_native_new(
        title: *const c_char,
        parent: Widget,
        action: i32,
        accept: *const c_char,
        cancel: *const c_char,
    ) -> Widget;
    fn gtk_file_chooser_get_filename(chooser: Widget) -> *mut c_char;
    fn gtk_native_dialog_set_modal(dialog: Widget, modal: i32);
    fn gtk_widget_set_can_focus(widget: Widget, can_focus: i32);
    fn gtk_native_dialog_show(dialog: Widget);
    fn gtk_native_dialog_destroy(dialog: Widget);
    fn g_free(p: *mut c_void);
    fn g_object_unref(p: Widget);

}

#[derive(Clone, Copy, PartialEq, Eq)]
enum RefreshAction { Hidden, Sync, Retry }

pub(super) struct Controls {
    root: Widget,
    pub(super) choose: Widget,
    pub(super) refresh: Widget,
    dialog: Cell<Widget>,
    busy: Cell<bool>,
    refresh_action: Cell<RefreshAction>, // Only a published action can be issued.
    pending_disable: Cell<u32>,
    initiating_focus: Cell<Widget>,
    alive: Arc<AtomicBool>,
}

impl Controls {
    pub(super) unsafe fn new(root: Widget, bar: Widget) -> Self {
        unsafe fn action(bar: Widget, icon: &CStr, label: &CStr) -> Widget {
            let b = gtk_button_new_from_icon_name(icon.as_ptr(), 1);
            gtk_style_context_add_class(gtk_widget_get_style_context(b), c"flat".as_ptr());
            accessible_name(b, label);
            gtk_widget_set_tooltip_text(b, label.as_ptr());
            gtk_box_pack_end(bar, b, 0, 0, 0);
            b
        }
        let choose = action(bar, c"folder-open-symbolic", c"Choose a local Maildir folder");
        let refresh = action(bar, c"view-refresh-symbolic", caption(PaneLabel::SyncNow));
        gtk_widget_set_no_show_all(refresh, 1); // Account publication owns visibility.
        gtk_widget_set_sensitive(refresh, 0);
        gtk_widget_set_can_focus(refresh, 0);
        Self {
            root, choose, refresh,
            dialog: Cell::new(ptr::null_mut()),
            busy: Cell::new(false),
            refresh_action: Cell::new(RefreshAction::Hidden),
            pending_disable: Cell::new(0),
            initiating_focus: Cell::new(ptr::null_mut()),
            alive: Arc::new(AtomicBool::new(true)),
        }
    }

    pub(super) unsafe fn connect(&self, window: *mut c_void) {
        connect(self.choose, c"clicked", choose as *const (), window);
        connect(self.refresh, c"clicked", refresh as *const (), window);
    }

    pub(super) unsafe fn close(&self) {
        self.alive.store(false, Ordering::Release);
        self.cancel_pending_disable();
        let dialog = self.dialog.replace(ptr::null_mut());
        if !dialog.is_null() {
            gtk_native_dialog_destroy(dialog);
            g_object_unref(dialog);
        }
    }

    unsafe fn sensitive(&self, enabled: bool) {
        gtk_widget_set_sensitive(self.choose, i32::from(enabled));
        gtk_widget_set_sensitive(self.refresh, i32::from(enabled && self.refresh_action.get() != RefreshAction::Hidden));
    }

    pub(super) unsafe fn bind_refresh(&self, available: bool, pending: bool) {
        let action = if !available { RefreshAction::Hidden } else if pending { RefreshAction::Retry } else { RefreshAction::Sync };
        if self.refresh_action.replace(action) == action { return; }
        if !available && gtk_window_get_focus(self.root) == self.refresh {
            gtk_widget_grab_focus(self.choose);
        }
        if available { self.label_refresh(if pending { PaneLabel::Retry } else { PaneLabel::SyncNow }); }
        gtk_widget_set_can_focus(self.refresh, i32::from(available));
        gtk_widget_set_sensitive(self.refresh, i32::from(available && !self.busy.get()));
        gtk_widget_set_visible(self.refresh, i32::from(available));
    }

    unsafe fn label_refresh(&self, action: PaneLabel) {
        let label = caption(action);
        accessible_name(self.refresh, label);
        gtk_widget_set_tooltip_text(self.refresh, label.as_ptr());
    }

    unsafe fn cancel_pending_disable(&self) {
        let id = self.pending_disable.replace(0);
        if id != 0 {
            super::g_source_remove(id);
        }
    }

    unsafe fn begin(&self, from_refresh_button: bool) {
        self.busy.set(true);
        let focus = gtk_window_get_focus(self.root);
        self.initiating_focus.set(if focus == self.choose || focus == self.refresh { focus } else { ptr::null_mut() });
        if from_refresh_button {
            // Let GtkButton finish release and queued pointer crossings before disabling it.
            // GTK handles input at priority 0 and redraw at 120. Admission is already closed.
            const HIGH_IDLE: i32 = 100;
            self.pending_disable.set(super::g_idle_add_full(
                HIGH_IDLE, disable_actions, ptr::from_ref(self).cast_mut().cast(), None,
            ));
        } else {
            self.sensitive(false);
        }
    }

    unsafe fn finish(&self) {
        self.cancel_pending_disable();
        self.busy.set(false);
        self.sensitive(true);
        let origin = self.initiating_focus.replace(ptr::null_mut());
        if !origin.is_null() && gtk_window_get_focus(self.root).is_null() {
            gtk_widget_grab_focus(origin);
        }
    }
}

unsafe extern "C" fn disable_actions(data: *mut c_void) -> i32 {
    let controls = &*data.cast::<Controls>();
    // Controls lives in the boxed window; close cancels this source before that box drops.
    controls.pending_disable.set(0);
    controls.sensitive(false);
    0
}

impl Drop for Controls {
    fn drop(&mut self) {
        unsafe {
            self.close();
        }
    }
}

unsafe extern "C" fn choose(_: Widget, data: *mut c_void) {
    let s = &*data.cast::<Window>();
    let a = &s.account;
    if !a.alive.load(Ordering::Acquire) || a.busy.get() || !a.dialog.get().is_null() {
        return;
    }
    let d = gtk_file_chooser_native_new(
        c"Choose a local Maildir folder".as_ptr(),
        a.root,
        2,
        ptr::null(),
        ptr::null(),
    );
    a.dialog.set(d);
    gtk_native_dialog_set_modal(d, 1);
    connect(d, c"response", response as *const (), data);
    gtk_native_dialog_show(d);
}

unsafe extern "C" fn response(d: Widget, id: i32, data: *mut c_void) {
    let s = &*data.cast::<Window>();
    // Destroy/hide notifies GTK observers before the old response handler is
    // disconnected. A nested response from that dialog must not consume a new one.
    if s.account.dialog.get() != d { return; }
    s.account.dialog.set(ptr::null_mut());
    let file = if id == -3 {
        gtk_file_chooser_get_filename(d)
    } else {
        ptr::null_mut()
    };
    let path = (!file.is_null())
        .then(|| PathBuf::from(OsStr::from_bytes(CStr::from_ptr(file).to_bytes())))
        .filter(|p| !p.as_os_str().is_empty());
    g_free(file.cast());
    gtk_native_dialog_destroy(d);
    g_object_unref(d);
    if !s.account.alive.load(Ordering::Acquire) || !s.account.dialog.get().is_null() { return; }
    if let Some(path) = path {
        start(s, Some(path));
    } else if id == -3 {
        s.set_notice("Choose a folder on the local filesystem.");
    }
}

unsafe extern "C" fn refresh(_: Widget, data: *mut c_void) {
    start(&*data.cast::<Window>(), None);
}

enum Request {
    Choose(PathBuf),
    Sync(Option<sync::ManualMaildirTarget>),
    Retry(sync::FirstMaildirScan),
}

fn run(db: PathBuf, request: Request) -> Result<sync::Outcome, sync::RefreshError> {
    let (source, target) = match request {
        // This typed retry is bound to its original registration. Never send it
        // as a generic path-only sync or fall through to the ordinary worker.
        Request::Retry(target) => return sync::retry_first_maildir_scan(&db, &target)
            .map_err(|message| sync::RefreshError { message, maildir_registered: false }),
        Request::Choose(path) => (Some(path), None),
        Request::Sync(target) => (None, target),
    };
    sync::refresh_selected(&db, source.as_deref(), |chosen| {
        dispatch(&db, chosen, target.as_ref(), worker::request_sync)
    })
}

fn dispatch(profile: &Path, chosen: Option<&sync::RegisteredMaildir>, target: Option<&sync::ManualMaildirTarget>,
    request: impl FnOnce(&Path) -> std::io::Result<Option<sync::Outcome>>,
) -> Result<sync::Outcome, String> {
    // The existing service accepts only a profile path. Check the receipt
    // immediately before requesting its normal watcher rebind and scan.
    if chosen.is_some_and(|r| !r.is_current(profile)) {
        return Err("The selected Maildir registration changed.".into());
    }
    match request(profile).map_err(|e| format!("Mail refresh failed: {e}"))? {
        Some(outcome) => Ok(outcome),
        None => match chosen {
            Some(receipt) => receipt.scan(profile),
            None => sync::run_pending_selected(profile, target),
        },
    }
}

// Only the main loop dereferences the Window, after checking that its original
// owner is still alive. Closing a window never waits on a Maildir scan.
struct Done {
    window: usize,
    alive: Arc<AtomicBool>,
    first_scan_retry: bool,
    result: Result<sync::Outcome, sync::RefreshError>,
}

unsafe extern "C" fn complete(data: *mut c_void) -> i32 {
    let done = &*data.cast::<Done>();
    if done.alive.load(Ordering::Acquire) {
        let s = &*(done.window as *const Window);
        // Capture before reload: keyboard focus and the open message need not coincide.
        let focus = super::refresh_focus::RowFocus::capture(s, s.account.root);
        s.account.finish();
        match &done.result {
            Ok(outcome) => {
                let more = matches!(outcome, sync::Outcome::MoreAvailable { .. });
                if matches!(outcome, sync::Outcome::NotConfigured) {
                    if !s.app.borrow().maildir_first_scan_pending() { s.account.label_refresh(PaneLabel::SyncNow); }
                    s.refresh_dates();
                    s.set_notice("Choose a local Maildir folder before refreshing.");
                } else {
                    let change = s.refresh_loaded();
                    if !s.app.borrow().maildir_first_scan_pending() {
                        s.account.label_refresh(if more { PaneLabel::ContinueSync } else { PaneLabel::SyncNow });
                    }
                    if let Some(focus) = focus {
                        focus.restore(s, s.account.refresh, change);
                    }
                    if more {
                        s.set_notice(PaneLabel::MoreAvailable.label(catalogs()));
                    }
                }
            }
            Err(failure) => {
                if done.first_scan_retry {
                    // The retained registration may have been withdrawn or replaced.
                    // Republish the page, never redispatch this request against it.
                    let change = s.refresh_loaded();
                    if let Some(focus) = focus {
                        let fallback = if s.app.borrow().profile_missing { s.account.choose } else { s.account.refresh };
                        focus.restore(s, fallback, change);
                    }
                } else if failure.maildir_registered && s.app.borrow().profile_missing {
                    s.refresh_loaded();
                    if s.app.borrow().maildir_first_scan_pending() && gtk_window_get_focus(s.account.root) == s.account.choose {
                        gtk_widget_grab_focus(s.account.refresh);
                    }
                } else {
                    s.refresh_dates();
                }
                s.set_notice(&failure.message);
            }
        }
    }
    0
}
unsafe extern "C" fn release(data: *mut c_void) {
    drop(Box::from_raw(data.cast::<Done>()));
}

pub(super) unsafe fn start(s: &Window, source: Option<PathBuf>) {
    let from_refresh = source.is_none();
    if s.account.busy.get() || !s.account.alive.load(Ordering::Acquire) || (from_refresh && s.publishing.get()) {
        return;
    }
    let request = if let Some(path) = source {
        Request::Choose(path)
    } else {
        match s.account.refresh_action.get() {
            // An emitted click can reach even a hidden, insensitive GtkButton.
            // A path appearing after setup was drawn is not a presented account.
            RefreshAction::Hidden => return,
            RefreshAction::Retry => {
                let target = s.app.borrow().first_scan_target();
                let Some(target) = target else {
                    s.refresh_loaded();
                    s.set_notice(PaneLabel::SyncFailure.label(catalogs()));
                    return;
                };
                Request::Retry(target)
            }
            RefreshAction::Sync => {
                let route = s.app.borrow().foreground_refresh();
                match route {
                    Ok(crate::ForegroundRefresh::Unavailable) => return,
                    Ok(crate::ForegroundRefresh::LocalAccount) => {
                        // Read the already presented account. Never turn this
                        // into a request to a path-only worker on failure.
                        let focus = super::refresh_focus::RowFocus::capture(s, s.account.root);
                        s.account.begin(true);
                        let result = s.refresh_using(|a| a.reload_local_account(true));
                        s.account.finish();
                        match result {
                            Ok(change) => if let Some(focus) = focus { focus.restore(s, s.account.refresh, change); },
                            Err(error) => s.set_notice(&error),
                        }
                        return;
                    }
                    Ok(crate::ForegroundRefresh::Registered) => Request::Sync(s.app.borrow().manual_refresh_target()),
                    Err(error) => { s.set_notice(&error); return; }
                }
            }
        }
    };
    let db = s.app.borrow().profile.clone();
    let alive = s.account.alive.clone();
    let window = s as *const Window as usize;
    s.account.begin(from_refresh);
    s.set_notice("Refreshing mail…");
    if let Err(e) = std::thread::Builder::new()
        .name("mail-refresh".into())
        .spawn(move || {
            let first_scan_retry = matches!(&request, Request::Retry(_));
            let result = run(db, request);
            let done = Box::new(Done {
                window,
                alive,
                first_scan_retry,
                result,
            });
            super::g_idle_add_full(0, complete, Box::into_raw(done).cast(), Some(release));
        })
    {
        s.account.finish();
        s.set_notice(&format!("Could not start mail refresh: {e}"));
    }
}

#[cfg(test)]
mod tests;
