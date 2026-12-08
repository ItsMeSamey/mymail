//! User-initiated Maildir configuration and one-shot refresh.
use super::{captions::{caption, catalogs}, gtk::*, PaneLabel, Window};
use crate::{linux_platform::worker, sync};
use smallthingz_native_ui::common_action::CommonAction;
use std::{
    cell::Cell,
    ffi::{c_char, c_void, CStr, OsStr},
    os::unix::ffi::OsStrExt,
    path::PathBuf,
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
    fn gtk_native_dialog_show(dialog: Widget);
    fn gtk_native_dialog_destroy(dialog: Widget);
    fn g_free(p: *mut c_void);
    fn g_object_unref(p: Widget);

}

pub(super) struct Controls {
    root: Widget,
    pub(super) choose: Widget,
    pub(super) refresh: Widget,
    dialog: Cell<Widget>,
    busy: Cell<bool>,
    retry_first_scan: Cell<bool>,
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
        Self {
            root,
            choose: action(
                bar,
                c"folder-open-symbolic",
                c"Choose a local Maildir folder",
            ),
            refresh: action(bar, c"view-refresh-symbolic", caption(PaneLabel::SyncNow)),
            dialog: Cell::new(ptr::null_mut()),
            busy: Cell::new(false),
            retry_first_scan: Cell::new(false),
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
        for b in [self.choose, self.refresh] {
            gtk_widget_set_sensitive(b, i32::from(enabled));
        }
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
    if a.busy.get() || !a.dialog.get().is_null() {
        return;
    }
    let d = gtk_file_chooser_native_new(
        c"Choose a local Maildir folder".as_ptr(),
        a.root,
        2,
        c"Choose folder".as_ptr(),
        cstring(CommonAction::Cancel.label(catalogs())).as_ptr(),
    );
    a.dialog.set(d);
    gtk_native_dialog_set_modal(d, 1);
    connect(d, c"response", response as *const (), data);
    gtk_native_dialog_show(d);
}

unsafe extern "C" fn response(d: Widget, id: i32, data: *mut c_void) {
    let s = &*data.cast::<Window>();
    if s.account.dialog.replace(ptr::null_mut()) != d {
        return;
    }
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
    if let Some(path) = path {
        start(s, Some(path));
    } else if id == -3 {
        status(s, "Choose a folder on the local filesystem.");
    }
}

unsafe extern "C" fn refresh(_: Widget, data: *mut c_void) {
    start(&*data.cast::<Window>(), None);
}

fn run(db: PathBuf, source: Option<PathBuf>) -> Result<sync::Outcome, sync::RefreshError> {
    sync::refresh_selected(&db, source.as_deref(), || {
        match worker::request_sync(&db).map_err(|e| format!("Mail refresh failed: {e}"))? {
            Some(outcome) => Ok(outcome),
            None => sync::run_pending(&db),
        }
    })
}

unsafe fn status(s: &Window, message: &str) {
    s.app.borrow_mut().set_notice(message.to_owned());
    gtk_label_set_text(s.status, cstring(message).as_ptr());
    gtk_widget_set_visible(s.status, 1);
}

// Only the main loop dereferences the Window, after checking that its original
// owner is still alive. Closing a window never waits on a Maildir scan.
struct Done {
    window: usize,
    alive: Arc<AtomicBool>,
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
                    if !s.account.retry_first_scan.get() { s.account.label_refresh(PaneLabel::SyncNow); }
                    s.refresh_dates();
                    status(s, "Choose a local Maildir folder before refreshing.");
                } else {
                    s.account.retry_first_scan.set(false);
                    s.account.label_refresh(if more { PaneLabel::ContinueSync } else { PaneLabel::SyncNow });
                    s.refresh_loaded();
                    if let Some(focus) = focus {
                        focus.restore(s, s.account.refresh);
                    }
                    if more {
                        status(s, PaneLabel::MoreAvailable.label(catalogs()));
                    }
                }
            }
            Err(failure) => {
                if failure.maildir_registered && s.app.borrow().profile_missing {
                    s.refresh_loaded();
                    if !s.app.borrow().profile_missing {
                        s.account.retry_first_scan.set(true);
                        s.account.label_refresh(PaneLabel::Retry);
                        if gtk_window_get_focus(s.account.root) == s.account.choose {
                            gtk_widget_grab_focus(s.account.refresh);
                        }
                    }
                } else {
                    s.refresh_dates();
                }
                status(s, &failure.message);
            }
        }
    }
    0
}
unsafe extern "C" fn release(data: *mut c_void) {
    drop(Box::from_raw(data.cast::<Done>()));
}

pub(super) unsafe fn start(s: &Window, source: Option<PathBuf>) {
    if s.account.busy.get() || !s.account.alive.load(Ordering::Acquire) {
        return;
    }
    let db = s.app.borrow().profile.clone();
    let alive = s.account.alive.clone();
    let window = s as *const Window as usize;
    s.account.begin(source.is_none());
    status(s, "Refreshing mail…");
    if let Err(e) = std::thread::Builder::new()
        .name("mail-refresh".into())
        .spawn(move || {
            let result = run(db, source);
            let done = Box::new(Done {
                window,
                alive,
                result,
            });
            super::g_idle_add_full(0, complete, Box::into_raw(done).cast(), Some(release));
        })
    {
        s.account.finish();
        status(s, &format!("Could not start mail refresh: {e}"));
    }
}
