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
    fn gtk_button_new() -> Widget;
    fn gtk_widget_set_halign(widget: Widget, align: i32);
    fn gtk_widget_get_visible(widget: Widget) -> i32;
    fn gtk_window_list_toplevels() -> *mut ListNode;
    fn gtk_window_get_group(window: Widget) -> Widget;
    fn gtk_window_group_get_current_grab(group: Widget) -> Widget;
    fn gtk_window_get_modal(window: Widget) -> i32;
    fn gtk_window_get_transient_for(window: Widget) -> Widget;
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
    fn g_signal_handlers_disconnect_matched(widget: Widget, mask: u32, id: u32, detail: u32,
        closure: Widget, callback: Widget, data: Widget) -> u32;

}

#[derive(Clone, Copy, PartialEq, Eq)]
enum RefreshAction { Hidden, Sync, Retry }
impl RefreshAction {
    fn from_state(available: bool, pending: bool) -> Self {
        if !available { Self::Hidden } else if pending { Self::Retry } else { Self::Sync }
    }
}

#[derive(Clone, Copy)]
pub(super) enum Command { Choose, Refresh }
impl Command {
    unsafe fn append(self, bar: Widget) -> Widget {
        let (icon, label) = match self {
            Self::Choose => (c"folder-open-symbolic", c"Choose a local Maildir folder"),
            Self::Refresh => (c"view-refresh-symbolic", caption(PaneLabel::SyncNow)),
        };
        let b = gtk_button_new_from_icon_name(icon.as_ptr(), 1);
        gtk_style_context_add_class(gtk_widget_get_style_context(b), c"flat".as_ptr());
        accessible_name(b, label);
        gtk_widget_set_tooltip_text(b, label.as_ptr());
        let image = gtk_bin_get_child(b);
        if !image.is_null() { gtk_widget_show_all(image); }
        gtk_widget_set_no_show_all(b, 1);
        gtk_widget_set_can_focus(b, 0);
        gtk_widget_set_sensitive(b, 0);
        gtk_box_pack_end(bar, b, 0, 0, 0);
        b
    }
    unsafe fn listen(self, button: Widget, window: Widget) {
        if !window.is_null() {
            let clicked = match self { Self::Choose => choose as *const (), Self::Refresh => refresh as *const () };
            connect(button, c"clicked", clicked, window);
        }
    }
    fn widget(self, controls: &Controls) -> Widget {
        match self { Self::Choose => controls.choose(), Self::Refresh => controls.refresh() }
    }
}

pub(super) struct Controls {
    root: Widget,
    bar: Widget,
    host: Cell<Widget>,
    choose: Cell<Widget>,
    pub(super) open: Widget,
    open_offered: Cell<bool>,
    maildir_offered: Cell<bool>,
    chooser_visit: Cell<u64>,
    opening: Cell<Option<Offer>>,
    switch: Widget,
    refresh: Cell<Widget>,
    dialog: Cell<Widget>,
    busy: Cell<bool>,
    refresh_action: Cell<RefreshAction>, // Only a published action can be issued.
    pending_disable: Cell<u32>,
    initiating_focus: Cell<Option<Command>>,
    alive: Arc<AtomicBool>,
}

pub(super) unsafe fn open_action(caption: &str) -> Widget {
    let open = gtk_button_new();
    let line = gtk_box_new(0, 6);
    gtk_box_pack_start(line, gtk_image_new_from_icon_name(c"document-open-symbolic".as_ptr(), 1), 0, 0, 0);
    let title = cstring(caption);
    let label = gtk_label_new(title.as_ptr());
    gtk_label_set_line_wrap(label, 1);
    gtk_box_pack_start(line, label, 0, 1, 0);
    gtk_container_add(open, line);
    gtk_widget_show_all(line);
    accessible_name(open, &title);
    open
}

impl Controls {
    pub(super) unsafe fn new(root: Widget, bar: Widget, switch: Widget) -> Self {
        let choose = Command::Choose.append(bar);
        let open = open_action(crate::catalog::OPEN_ACCOUNT_FILE);
        gtk_widget_set_halign(open, 1); // GTK_ALIGN_START, including RTL.
        gtk_widget_set_margin_start(open, 12);
        gtk_widget_set_margin_end(open, 12);
        gtk_widget_set_no_show_all(open, 1);
        let refresh = Command::Refresh.append(bar);
        Self {
            root, bar, host: Cell::new(ptr::null_mut()), choose: Cell::new(choose),
            open, refresh: Cell::new(refresh),
            open_offered: Cell::new(false),
            maildir_offered: Cell::new(false),
            chooser_visit: Cell::new(0),
            opening: Cell::new(None), switch,
            dialog: Cell::new(ptr::null_mut()),
            busy: Cell::new(false),
            refresh_action: Cell::new(RefreshAction::Hidden),
            pending_disable: Cell::new(0),
            initiating_focus: Cell::new(None),
            alive: Arc::new(AtomicBool::new(true)),
        }
    }

    pub(super) unsafe fn connect(&self, window: *mut c_void) {
        self.host.set(window);
        Command::Choose.listen(self.choose(), window);
        connect(self.open, c"clicked", open_file as *const (), window);
        connect(self.switch, c"clicked", open_file as *const (), window);
        Command::Refresh.listen(self.refresh(), window);
    }

    pub(super) fn choose(&self) -> Widget { self.choose.get() }
    pub(super) fn refresh(&self) -> Widget { self.refresh.get() }

    /// Feed inputs may invoke the displayed Check mail command, never a Retry
    /// that happens to share its toolbar position.
    pub(super) unsafe fn check_mail_offered(&self) -> bool {
        self.refresh_action.get() == RefreshAction::Sync && self.refresh_input_open()
    }

    // GtkButton::activate can deliver clicked after a popover takes the grab.
    // The toolbar remains mapped and sensitive; commands inside Settings are
    // still legitimate. Check this window's group, not just the default group.
    unsafe fn accepts_input(&self, widget: Widget) -> bool {
        let grab = gtk_window_group_get_current_grab(gtk_window_get_group(self.root));
        (grab.is_null() || grab == widget || gtk_widget_is_ancestor(widget, grab) != 0)
            && mapped_modal(self.root).is_null()
    }

    unsafe fn refresh_input_open(&self) -> bool {
        let button = self.refresh();
        self.dialog.get().is_null() && !self.busy.get()
            && gtk_widget_get_mapped(button) != 0 && gtk_widget_is_sensitive(button) != 0
            && self.accepts_input(button)
    }

    fn focused_command(&self, focus: Widget) -> Option<Command> {
        [Command::Choose, Command::Refresh].into_iter().find(|c| c.widget(self) == focus)
    }

    // GTK can deliver GtkButton::activate's deferred click *after* a new
    // account has been published. The widget/ATK object, not just its label,
    // owns the command. Keep it unchanged on normal same-account repaints.
    pub(super) unsafe fn replace_commands(&self, mailbox: bool, available: bool, pending: bool) -> Option<Command> {
        if !mailbox && self.refresh_action.get() == RefreshAction::from_state(available, pending) { return None; }
        let focus = self.focused_command(gtk_window_get_focus(self.root));
        // These are the final two pack-end children. Append replacements in
        // the original order (only Refresh is replaced on a role change).
        let renew = |command: Command, slot: &Cell<Widget>| {
            let next = command.append(self.bar);
            let old = slot.replace(next);
            let host = self.host.get();
            if !host.is_null() {
                const MATCH_DATA: u32 = 1 << 4;
                g_signal_handlers_disconnect_matched(old, MATCH_DATA, 0, 0, ptr::null_mut(), ptr::null_mut(), host);
            }
            gtk_widget_destroy(old);
            command.listen(next, host);
        };
        if mailbox { renew(Command::Choose, &self.choose); }
        renew(Command::Refresh, &self.refresh);
        self.refresh_action.set(RefreshAction::Hidden);
        focus
    }

    // A main-loop completion can re-enable its toolbar while a dialog owns
    // input. Grabbing focus on the parent then changes GTK's return target.
    pub(super) unsafe fn recover_focus(&self, target: Widget) {
        if self.dialog.get().is_null() && mapped_modal(self.root).is_null() {
            gtk_widget_grab_focus(target);
        }
    }

    pub(super) unsafe fn restore_command_focus(&self, command: Option<Command>) {
        let Some(command) = command else { return };
        if !gtk_window_get_focus(self.root).is_null() { return; }
        if let Some(widget) = [command.widget(self), self.choose(), self.open].into_iter().find(|&w|
            gtk_widget_get_mapped(w) != 0 && gtk_widget_is_sensitive(w) != 0) {
            self.recover_focus(widget);
        }
    }

    pub(super) unsafe fn close(&self) {
        self.alive.store(false, Ordering::Release);
        self.cancel_pending_disable();
        self.opening.take();
        let dialog = self.dialog.replace(ptr::null_mut());
        if !dialog.is_null() {
            gtk_native_dialog_destroy(dialog);
            g_object_unref(dialog);
        }
    }

    unsafe fn sensitive(&self, enabled: bool) {
        gtk_widget_set_sensitive(self.open, i32::from(enabled && self.open_offered.get()));
        gtk_widget_set_sensitive(self.switch, i32::from(enabled && gtk_widget_get_visible(self.switch) != 0));
        gtk_widget_set_sensitive(self.choose(), i32::from(enabled && self.maildir_offered.get()));
        gtk_widget_set_sensitive(self.refresh(), i32::from(enabled && self.refresh_action.get() != RefreshAction::Hidden));
    }

    pub(super) unsafe fn bind_sources(&self, open: bool, maildir: bool, switch: bool) {
        let move_to_open = open && !maildir && gtk_window_get_focus(self.root) == self.choose();
        self.open_offered.set(open);
        self.maildir_offered.set(maildir);
        for (control, offered) in [(self.open, open), (self.choose(), maildir), (self.switch, switch)] {
            gtk_widget_set_sensitive(control, i32::from(offered && !self.busy.get()));
            gtk_widget_set_can_focus(control, i32::from(offered));
            gtk_widget_set_visible(control, i32::from(offered));
        }
        if move_to_open {
            let focus = gtk_window_get_focus(self.root);
            if focus.is_null() || focus == self.choose() { self.recover_focus(self.open); }
        }
    }

    pub(super) unsafe fn bind_refresh(&self, available: bool, pending: bool) {
        let action = RefreshAction::from_state(available, pending);
        if self.refresh_action.replace(action) == action { return; }
        if !available && gtk_window_get_focus(self.root) == self.refresh() {
            self.recover_focus(self.choose());
        }
        if available { self.label_refresh(if pending { PaneLabel::Retry } else { PaneLabel::SyncNow }); }
        gtk_widget_set_can_focus(self.refresh(), i32::from(available));
        gtk_widget_set_sensitive(self.refresh(), i32::from(available && !self.busy.get()));
        gtk_widget_set_visible(self.refresh(), i32::from(available));
    }

    unsafe fn label_refresh(&self, action: PaneLabel) {
        let label = caption(action);
        accessible_name(self.refresh(), label);
        gtk_widget_set_tooltip_text(self.refresh(), label.as_ptr());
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
        self.initiating_focus.set(self.focused_command(focus));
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
        self.restore_command_focus(self.initiating_focus.take());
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

#[derive(Clone, Copy, PartialEq, Eq)]
enum Picker { Maildir, Welcome, Switch }

enum Offer {
    Maildir(crate::store::MaildirPickerOrigin),
    Welcome(u64),
    Switch(u64, crate::store::AccountPickerOrigin),
}

// A modal Storage dialog owns the account it was opened for. Do not switch
// beneath it even if a click/response is emitted directly instead of by GTK.
unsafe fn mapped_modal(root: Widget) -> Widget {
    let head = gtk_window_list_toplevels();
    let mut current = head;
    let mut found = ptr::null_mut();
    while !current.is_null() {
        let window = (*current).data;
        if gtk_window_get_transient_for(window) == root && gtk_window_get_modal(window) != 0
            && gtk_widget_get_mapped(window) != 0 {
            found = window;
            break;
        }
        current = (*current).next;
    }
    g_list_free(head);
    found
}

unsafe fn can_pick_maildir(s: &Window) -> bool {
    // A queued button action (or a terminating native chooser) can still
    // deliver its signal after another modal has taken this window.
    s.account.maildir_offered.get() && !s.publishing.get() && s.account.accepts_input(s.account.choose())
        && s.app.try_borrow_mut().is_ok_and(|a| a.profile_missing || a.store.is_some())
}

unsafe fn can_open_file(s: &Window, button: Widget) -> bool {
    !s.publishing.get() && !s.drafts.has_live_editor() && s.account.accepts_input(button)
}

unsafe extern "C" fn choose(button: Widget, data: *mut c_void) {
    if button == (*data.cast::<Window>()).account.choose() { show_picker(data, Picker::Maildir); }
}
unsafe extern "C" fn open_file(button: Widget, data: *mut c_void) {
    let s = &*data.cast::<Window>();
    show_picker(data, if button == s.account.switch { Picker::Switch } else { Picker::Welcome });
}
unsafe fn show_picker(data: *mut c_void, kind: Picker) {
    let s = &*data.cast::<Window>();
    let a = &s.account;
    if !a.alive.load(Ordering::Acquire) || a.busy.get() || !a.dialog.get().is_null() { return; }
    let offer = match kind {
        Picker::Maildir if can_pick_maildir(s) => {
            let Some(origin) = s.app.borrow().maildir_picker_origin() else { return };
            Offer::Maildir(origin)
        }
        Picker::Maildir => return,
        _ if !can_open_file(s, if kind == Picker::Switch { a.switch } else { a.open }) => return,
        _ => {
            let Ok(app) = s.app.try_borrow_mut() else { return };
            match kind {
                Picker::Welcome if a.open_offered.get() && app.can_choose_initial_account() => Offer::Welcome(app.reader_generation),
                Picker::Switch if gtk_widget_get_mapped(a.switch) != 0 && gtk_widget_is_sensitive(a.switch) != 0
                    && !super::service_ui::changing_service(s.settings) => {
                    let Some(origin) = app.account_picker_origin() else {
                        let still_offered = app.account_switch_source().is_some();
                        drop(app); // The status label emits GTK notifications.
                        if still_offered { s.set_notice(crate::store::SOURCE_CHANGED); }
                        return;
                    };
                    Offer::Switch(app.reader_generation, origin)
                }
                _ => return,
            }
        }
    };
    let title = cstring(match kind {
        Picker::Maildir => "Choose a local Maildir folder",
        Picker::Welcome => crate::catalog::OPEN_ACCOUNT_FILE,
        Picker::Switch => crate::catalog::StockLabel::ChooseAccount.label(catalogs()),
    });
    let action = if kind == Picker::Maildir { 2 } else { 0 };
    // NULL buttons select the system Open/Cancel labels for the actual action.
    let d = gtk_file_chooser_native_new(title.as_ptr(), a.root, action, ptr::null(), ptr::null());
    a.chooser_visit.set(a.chooser_visit.get().wrapping_add(1));
    a.opening.set(Some(offer));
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
    let visit = s.account.chooser_visit.get();
    let offer = s.account.opening.take();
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
    if id != -3 || !s.account.alive.load(Ordering::Acquire) || s.account.busy.get()
        || s.account.chooser_visit.get() != visit || !s.account.dialog.get().is_null() { return; }
    let Some(offer) = offer else { return };
    if let Offer::Maildir(origin) = &offer {
        if !can_pick_maildir(s) { return; }
        // This folder selection belongs to its original account, even when a
        // replacement mirror happens to register the very same Maildir path.
        let admission = s.app.borrow().maildir_picker_current(origin);
        match admission {
            Ok(true) => {}
            Ok(false) => return,
            Err(e) => { s.set_notice(e); return; }
        }
        match path {
            Some(path) => start(s, Some(path)),
            None => s.set_notice("Choose a folder on the local filesystem."),
        }
        return;
    }
    let button = if matches!(offer, Offer::Switch(..)) { s.account.switch } else { s.account.open };
    if !can_open_file(s, button) { return; }
    let staged = {
        let Ok(current) = s.app.try_borrow_mut() else { return };
        match &offer {
            Offer::Welcome(g) if s.account.open_offered.get() && *g == current.reader_generation
                && current.can_choose_initial_account() => path.as_deref().ok_or_else(local_file_required)
                    .and_then(|path| current.open_existing_account(path)).map(Some),
            Offer::Switch(g, origin) if *g == current.reader_generation && !super::service_ui::changing_service(s.settings) =>
                path.as_deref().ok_or_else(local_file_required).and_then(|path| current.open_picked_account(origin, path)),
            _ => return,
        }
    };
    let mut next = match staged {
        Ok(Some(next)) => next,
        Ok(None) => return, // same file, including aliases; keep the live reader
        Err(error) => { s.set_notice(&error); return; }
    };
    s.prefs.restore_account(&mut next);
    let previous = if let Offer::Switch(_, origin) = &offer { Some(origin) } else { None };
    publish_chosen(s, next, previous);
}

unsafe fn publish_chosen(s: &Window, next: crate::App, previous: Option<&crate::store::AccountPickerOrigin>) {
    let focus = gtk_window_get_focus(s.account.root);
    let give_focus = focus.is_null() || focus == s.account.open
        || (previous.is_some() && (focus == s.account.switch || focus == s.settings));
    let result = s.refresh_prepared(|current, _| {
        // The selected file and its staged page can change while restoring
        // preferences, even on the first Open. Never bind a stale reader.
        if previous.is_some_and(|origin| !current.picker_origin_current(origin))
            || !next.account_switch_source().is_some_and(|target| next.switch_target_current(&target)) {
            return Err(crate::store::SOURCE_CHANGED.to_owned());
        }
        if previous.is_some() {
            s.async_reader.replace_profile(&next.profile)?;
        } else {
            s.async_reader.bind_first_profile(&next.profile)?;
        }
        *current = next;
        Ok(crate::FeedChange::OtherMailbox)
    });
    if let Err(error) = result { s.set_notice(&error); return; }
    // Publication can move focus synchronously, even without opening a dialog.
    if give_focus && s.account.alive.load(Ordering::Acquire) {
        let now = gtk_window_get_focus(s.account.root);
        if !now.is_null() && now != focus && gtk_widget_get_mapped(now) != 0 && gtk_widget_is_sensitive(now) != 0 {
            return;
        }
        let row = gtk_list_box_get_row_at_index(s.feed, 0);
        let choices = s.folders.chooser();
        if let Some(next) = [row, choices, s.account.refresh()].into_iter().find(|&w|
            !w.is_null() && gtk_widget_get_mapped(w) != 0 && gtk_widget_is_sensitive(w) != 0)
        { s.account.recover_focus(next); }
    }
}

fn local_file_required() -> String { "Choose a database on the local filesystem.".into() }

unsafe extern "C" fn refresh(button: Widget, data: *mut c_void) {
    let s = &*data.cast::<Window>();
    if button == s.account.refresh() { start(s, None); }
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
        s.account.finish();
        match &done.result {
            Ok(outcome) => {
                let more = matches!(outcome, sync::Outcome::MoreAvailable { .. });
                if matches!(outcome, sync::Outcome::NotConfigured) {
                    if !s.app.borrow().maildir_first_scan_pending() { s.account.label_refresh(PaneLabel::SyncNow); }
                    s.refresh_dates();
                    s.set_notice("Choose a local Maildir folder before refreshing.");
                } else {
                    s.refresh_loaded();
                    if !s.app.borrow().maildir_first_scan_pending() {
                        s.account.label_refresh(if more { PaneLabel::ContinueSync } else { PaneLabel::SyncNow });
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
                    s.refresh_loaded();
                } else if failure.maildir_registered && s.app.borrow().profile_missing {
                    s.refresh_loaded();
                    if s.app.borrow().maildir_first_scan_pending() && gtk_window_get_focus(s.account.root) == s.account.choose() {
                        s.account.recover_focus(s.account.refresh());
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
        // Directly emitted GTK signals must not turn an occupied, unopened
        // profile into a Maildir registration or even submit a worker request.
        if !can_pick_maildir(s) { return; }
        Request::Choose(path)
    } else {
        if !s.account.refresh_input_open()
            || s.app.try_borrow_mut().is_err() { return; }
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
                        s.account.begin(true);
                        let result = s.refresh_using(|a| a.reload_local_account(true));
                        s.account.finish();
                        if let Err(error) = result { s.set_notice(&error); }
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
