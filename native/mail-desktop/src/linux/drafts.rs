//! A modal, local-only editor. Only the GTK thread accesses widgets. A single
//! worker owns the database; GTK collects changed fields once per save, never
//! the entire text buffer on each keystroke.
use super::{captions::catalogs, gtk::*};
use crate::draft::{DraftKey, DraftTarget, DraftSession, DraftSummary, Drafts, Field, SaveKind, QueueAction, QueueState};
use smallthingz_native_ui::composer::{self, RecipientEvent, RecipientFields};
use smallthingz_native_ui::mail::draft_labels::DraftLabel as L;
use std::{
    cell::{Cell, RefCell},
    ffi::{c_char, c_void, CStr, CString},
    ptr,
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc, OnceLock,
    },
};

unsafe extern "C" {
    fn gtk_accel_group_new() -> Widget;
    fn gtk_window_add_accel_group(root: Widget, group: Widget);
    fn gtk_accel_group_connect(group: Widget, key: u32, mods: u32, flags: u32, closure: Widget);
    fn g_cclosure_new(callback: unsafe extern "C" fn(Widget, Widget, u32, u32, Widget) -> i32, data: Widget,
        notify: Option<unsafe extern "C" fn(Widget, Widget)>) -> Widget;
    fn g_object_unref(object: Widget);
    #[cfg(test)]
    fn gtk_button_clicked(button: Widget);
    fn gtk_combo_box_text_remove_all(combo: Widget);
    fn gtk_combo_box_text_get_active_text(combo: Widget) -> *mut c_char;
    fn gtk_widget_set_size_request(widget: Widget, width: i32, height: i32);
    fn gtk_cell_layout_get_cells(layout: Widget) -> *mut ListNode;
    fn g_object_set(object: Widget, property: *const c_char, ...);
    fn gtk_window_set_transient_for(window: Widget, parent: Widget);
    fn gtk_window_set_modal(window: Widget, modal: i32);
    fn gtk_window_present(window: Widget);
    fn gtk_window_present_with_time(window: Widget, timestamp: u32);
    fn gtk_window_is_active(window: Widget) -> i32;
    fn gtk_accelerator_get_default_mod_mask() -> u32;
    fn gdk_event_get_keyval(event: Widget, keyval: *mut u32) -> i32;
    fn gdk_event_get_state(event: Widget, state: *mut u32) -> i32;
    fn gtk_expander_new(label: *const c_char) -> Widget;
    fn gtk_expander_get_expanded(expander: Widget) -> i32;
    fn gtk_expander_set_expanded(expander: Widget, expanded: i32);
    fn gtk_container_check_resize(container: Widget);
    fn gtk_entry_new() -> Widget;
    fn gtk_entry_grab_focus_without_selecting(entry: Widget);
    fn gtk_entry_get_max_length(entry: Widget) -> i32;
    fn gtk_entry_get_text(entry: Widget) -> *const c_char;
    fn gtk_entry_set_text(entry: Widget, text: *const c_char);
    fn gtk_editable_select_region(entry: Widget, start: i32, end: i32);
    fn gtk_editable_set_editable(entry: Widget, editable: i32);
    fn gtk_text_view_new() -> Widget;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_view_set_wrap_mode(view: Widget, wrap: i32);
    fn gtk_text_view_set_accepts_tab(view: Widget, accepts: i32);
    fn gtk_text_buffer_set_text(buffer: Widget, text: *const c_char, len: i32);
    fn gtk_flow_box_new() -> Widget;
    fn gtk_flow_box_set_selection_mode(flow: Widget, mode: i32);
    fn gtk_flow_box_set_min_children_per_line(flow: Widget, count: u32);
    fn gtk_flow_box_set_max_children_per_line(flow: Widget, count: u32);
    fn gtk_flow_box_set_column_spacing(flow: Widget, spacing: u32);
    fn gtk_flow_box_set_row_spacing(flow: Widget, spacing: u32);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn gtk_widget_get_visible(widget: Widget) -> i32;
    fn gtk_widget_is_sensitive(widget: Widget) -> i32;
    fn gtk_widget_set_can_focus(widget: Widget, can_focus: i32);
    fn gtk_button_set_label(button: Widget, label: *const c_char);
    fn gtk_button_new_with_mnemonic(text: *const c_char) -> Widget;
    fn gtk_button_new() -> Widget;
    fn gtk_button_set_image(button: Widget, image: Widget);
    fn gtk_button_set_always_show_image(button: Widget, show: i32);
    fn gtk_icon_theme_get_default() -> Widget;
    fn gtk_icon_theme_has_icon(theme: Widget, name: *const c_char) -> i32;
    fn gtk_arrow_new(direction: i32, shadow: i32) -> Widget;
    fn gtk_window_add_mnemonic(window: Widget, keyval: u32, target: Widget);
    fn gtk_window_remove_mnemonic(window: Widget, keyval: u32, target: Widget);
    fn g_free(p: *mut c_void);
    fn g_idle_add(callback: unsafe extern "C" fn(Widget) -> i32, data: Widget) -> u32;
}

// A crash can lose edits since the last completed write. Focus changes and
// normal close checkpoint shorter bursts; uninterrupted typing requests a
// checkpoint after this many GTK changes, independent of wall-clock time.
const EDIT_BATCH: u8 = 32;
const REPLY_TO: usize = 5;
const ENTRIES: [usize; 5] = [0, 1, 2, 3, REPLY_TO];
const FIELDS: [Field; 6] = [
    Field::To,
    Field::Cc,
    Field::Bcc,
    Field::Subject,
    Field::Body,
    Field::ReplyTo,
];

// These controls use the stock GtkEntryBuffer. Its 16-bit byte capacity
// includes the terminating NUL; GtkEntry's optional smaller limit counts characters.
fn entry_accepts(text: &str, max_chars: i32) -> bool {
    text.len() < usize::from(u16::MAX)
        && (max_chars <= 0 || text.len() <= max_chars as usize || text.chars().nth(max_chars as usize).is_none())
}

unsafe fn entry_selection(entry: Widget) -> (i32, i32) {
    let (mut anchor, mut cursor) = (0i32, 0i32);
    g_object_get(entry, c"selection-bound".as_ptr(), &mut anchor as *mut i32,
        c"cursor-position".as_ptr(), &mut cursor as *mut i32, ptr::null::<c_char>());
    (anchor, cursor)
}

fn label(key: L) -> &'static CStr {
    static LABELS: [OnceLock<CString>; L::ALL.len()] = [const { OnceLock::new() }; L::ALL.len()];
    LABELS[key.index()].get_or_init(|| cstring(key.label(catalogs())))
}

fn mnemonic(key: L, shortcut: char, more: bool) -> CString {
    super::captions::mnemonic(key.label(catalogs()), shortcut, more)
}

pub(super) const COMPOSE_ICON: &CStr = c"mail-message-new-symbolic";
fn compose_caption() -> &'static CStr { label(L::Compose) }

#[derive(Clone, Copy, PartialEq, Eq)]
enum EditorTransition { Idle, Presenting, Closing }

pub(super) struct Controls {
    root: Widget,
    compose: Widget,
    feed_action: Cell<bool>,
    account: super::AccountRef,
    editor: RefCell<Option<Box<Editor>>>,
    transition: Cell<EditorTransition>,
}

impl Controls {
    pub(super) unsafe fn new(root: Widget, bar: Widget, account: super::AccountRef) -> Self {
        let compose = gtk_button_new();
        gtk_button_set_image(compose, super::inbox_row::compose_icon());
        gtk_button_set_always_show_image(compose, 1);
        gtk_widget_show_all(compose);
        gtk_widget_set_no_show_all(compose, 1);
        gtk_widget_set_can_focus(compose, 0);
        gtk_widget_set_sensitive(compose, 0);
        gtk_widget_set_visible(compose, 0);
        accessible_name(compose, compose_caption());
        gtk_widget_set_tooltip_text(compose, compose_caption().as_ptr());
        gtk_box_pack_start(bar, compose, 0, 0, 0);
        Self {
            root,
            compose,
            feed_action: Cell::new(false),
            account,
            editor: RefCell::new(None),
            transition: Cell::new(EditorTransition::Idle),
        }
    }

    /// Let layout transfer focus to a newly mapped destination only when the
    /// disappearing action owned it.
    pub(super) unsafe fn bind_feed(&self, offered: bool) -> bool {
        if self.feed_action.replace(offered) == offered { return false; }
        let withdrawing = !offered && gtk_window_get_focus(self.root) == self.compose;
        gtk_widget_set_can_focus(self.compose, i32::from(offered));
        gtk_widget_set_sensitive(self.compose, i32::from(offered));
        gtk_widget_set_visible(self.compose, i32::from(offered));
        withdrawing
    }

    pub(super) unsafe fn compose_from_shortcut(&self) -> bool {
        if gtk_widget_get_mapped(self.root) == 0 || gtk_widget_is_sensitive(self.root) == 0
            || !window_accepts_input(self.root, None) { return false; }
        open_editor(self, None)
    }

    /// Install only after the host Window has reached its final boxed address.
    pub(super) unsafe fn connect(&self) {
        let data = ptr::from_ref(self).cast_mut().cast();
        let accelerators = gtk_accel_group_new();
        // Ctrl+N is a window command, not a synthetic click on a hidden button.
        let command = g_cclosure_new(new_message, data, None);
        gtk_accel_group_connect(accelerators, u32::from(b'n'), 4, 1, command);
        gtk_window_add_accel_group(self.root, accelerators);
        g_object_unref(accelerators); // The window owns the group and its closure.
        connect(self.compose, c"clicked", compose as *const (), data);
        connect(self.root, c"delete-event", parent_close as *const (), data);
    }

    #[cfg(test)]
    pub(super) fn feed_button(&self) -> Widget { self.compose }

    #[cfg(test)]
    pub(super) unsafe fn save_subject_for_test(&self, subject: &CStr) {
        let (entry, save, alive) = {
            let slot = self.editor.borrow();
            let e = slot.as_ref().expect("Compose opened its editor");
            assert!(e.alive.load(Ordering::Acquire));
            (e.inputs[3], e.save, Arc::clone(&e.alive))
        };
        gtk_entry_set_text(entry, subject.as_ptr());
        let current = self.editor.borrow().as_ref().is_some_and(|e| Arc::ptr_eq(&e.alive, &alive) && e.save == save);
        assert!(current && alive.load(Ordering::Acquire), "subject change retired the draft editor");
        assert_ne!(gtk_widget_get_mapped(save), 0);
        gtk_button_clicked(save);
    }

    pub(super) fn has_live_editor(&self) -> bool {
        self.transition.get() != EditorTransition::Idle || self.editor.try_borrow()
            .map_or(true, |slot| slot.as_ref().is_some_and(|e| e.alive.load(Ordering::Acquire)))
    }

    unsafe fn present_existing(&self) -> bool {
        let window = self.editor.borrow().as_ref().filter(|e| e.alive.load(Ordering::Acquire)).map(|e| e.window);
        if let Some(window) = window { gtk_window_present(window); }
        window.is_some()
    }

    // Mapping, resizing and moving focus all emit synchronous GTK signals. Reserve
    // the original editor slot before the first one, without borrowing it across GTK.
    unsafe fn presenting(&self, f: impl FnOnce() -> bool) -> bool {
        if self.transition.get() != EditorTransition::Idle { return false; }
        self.transition.set(EditorTransition::Presenting);
        let result = f();
        let cancelled = self.transition.get() == EditorTransition::Closing;
        if cancelled { self.destroy_editor(); }
        self.transition.set(EditorTransition::Idle);
        result && !cancelled
    }

    unsafe fn destroy_editor(&self) {
        let editor = self.editor.borrow_mut().take();
        if let Some(e) = editor.filter(|e| e.alive.load(Ordering::Acquire)) {
            gtk_widget_destroy(e.window);
        }
    }

    pub(super) unsafe fn close(&self) {
        if self.transition.replace(EditorTransition::Closing) == EditorTransition::Idle {
            self.destroy_editor();
            self.transition.set(EditorTransition::Idle);
        }
    }
}

unsafe extern "C" fn parent_close(_: Widget, _: Widget, data: Widget) -> i32 {
    let host = &*data.cast::<Controls>();
    i32::from(host.transition.get() != EditorTransition::Idle || host.presenting(|| host.present_existing()))
}

unsafe extern "C" fn new_message(_: Widget, owner: Widget, _: u32, _: u32, data: Widget) -> i32 {
    let host = &*data.cast::<Controls>();
    i32::from(owner == host.root && host.compose_from_shortcut())
}

unsafe extern "C" fn compose(button: Widget, data: Widget) {
    let host = &*data.cast::<Controls>();
    if button == host.compose && host.feed_action.get() && gtk_widget_get_mapped(button) != 0
        && gtk_widget_is_sensitive(button) != 0 && window_accepts_input(host.root, Some(button))
        && host.account.upgrade().is_some_and(|a| a.try_borrow().is_ok_and(|a| a.offers_feed_compose())) {
        open_editor(host, None);
    }
}

pub(super) unsafe fn open_editor(host: &Controls, seed: Option<DraftSession>) -> bool {
    open_editor_at(host, seed, None)
}

pub(super) unsafe fn open_link_editor(host: &Controls, seed: DraftSession, time: u32) -> bool {
    open_editor_at(host, Some(seed), Some(time))
}

unsafe fn open_editor_at(host: &Controls, seed: Option<DraftSession>, time: Option<u32>) -> bool {
    host.presenting(|| mount_editor(host, seed, time))
}

unsafe fn mount_editor(host: &Controls, seed: Option<DraftSession>, time: Option<u32>) -> bool {
    if host.present_existing() { return false; }
    let profile = {
        let Some(owner) = host.account.upgrade() else { return false };
        let Ok(account) = owner.try_borrow() else { return false };
        account.draft_target()
    };
    let (tx, rx) = mpsc::sync_channel(1);
    let Some((editor, focus)) = Editor::new(host.root, tx, seed.unwrap_or_else(DraftSession::new))
        else { return false };
    let alive = Arc::clone(&editor.alive);
    let current = || host.transition.get() == EditorTransition::Presenting && alive.load(Ordering::Acquire);
    let window = editor.window;
    let target = ptr::from_ref(&*editor) as usize;
    let worker_alive = Arc::clone(&alive);
    if std::thread::Builder::new()
        .name("draft-storage".into())
        .spawn(move || worker(profile, rx, target, worker_alive))
        .is_err()
    {
        editor.note(label(L::StorageUnavailable));
    }
    if current() { gtk_widget_show_all(window); }
    if current() { editor.page(Page::Edit); }
    if current() { editor.focus_shown(focus); }
    if !current() {
        if alive.load(Ordering::Acquire) { gtk_widget_destroy(window); }
        return false;
    }
    *host.editor.borrow_mut() = Some(editor);
    // GtkPopover can finish unmapping after the initiating GDK event. Transfer
    // focus with that gesture's timestamp, not a fresh one.
    if let Some(time) = time.filter(|_| current()) { gtk_window_present_with_time(window, time); }
    current()
}

#[derive(Clone, Copy, PartialEq)]
enum Page {
    Edit,
    Choose,
    Confirm,
    Hold(QueueAction),
}
#[derive(Clone, Copy, PartialEq)]
enum Op {
    Auto,
    Save,
    Copy,
    List,
    Resume(DraftKey),
    Queue(QueueAction),
    Discard,
}
struct Job {
    op: Op,
    session: DraftSession,
}

enum StorageResult {
    Written,
    Rows(Vec<DraftSummary>),
    Candidate(DraftSession),
}

impl Job {
    fn run(&mut self, db: &Drafts) -> Result<StorageResult, String> {
        match self.op {
            Op::List => return db.list().map(StorageResult::Rows),
            Op::Resume(key) => return db.resume_selection(key).map(StorageResult::Candidate),
            Op::Queue(action) => {
                db.offline_queue(action, true)?;
                return db.list().map(StorageResult::Rows);
            }
            Op::Discard => db.discard(&mut self.session, true)?,
            Op::Auto => db.persist(&mut self.session, SaveKind::Automatic)?,
            Op::Copy => db.save_copy(&mut self.session)?,
            Op::Save => db.persist(&mut self.session, SaveKind::Explicit)?,
        }
        Ok(StorageResult::Written)
    }
}

struct Done {
    target: usize,
    alive: Arc<AtomicBool>,
    job: Job,
    result: Result<StorageResult, String>,
}

fn worker(profile: DraftTarget, rx: mpsc::Receiver<Job>, target: usize, alive: Arc<AtomicBool>) {
    let mut db = None;
    for mut job in rx {
        let result = (|| {
            if db.is_none() {
                db = Some(profile.open()?);
            }
            job.run(db.as_ref().unwrap())
        })();
        let done = Box::new(Some(Done {
            job,
            result,
            target,
            alive: alive.clone(),
        }));
        unsafe {
            super::g_idle_add_full(0, finished, Box::into_raw(done).cast(), Some(free_done));
        }
    }
}

unsafe extern "C" fn free_done(p: Widget) {
    drop(Box::from_raw(p.cast::<Option<Done>>()));
}
unsafe extern "C" fn finished(p: Widget) -> i32 {
    let done = (&mut *p.cast::<Option<Done>>()).take().unwrap();
    // This test and widget destruction run on the same GTK main context. A new
    // editor gets a distinct liveness token even if the allocator reuses its address.
    if done.alive.load(Ordering::Acquire) {
        let e = &*(done.target as *const Editor);
        e.complete(done.job, done.result);
    }
    0
}

struct Editor {
    window: Widget,
    form: Widget,
    chooser: Widget,
    confirm: Widget,
    queue: Widget,
    hold: Widget,
    hold_prompt: Widget,
    approve: Widget,
    reject: Widget,
    status: Widget,
    inputs: [Widget; FIELDS.len()],
    reply_to_disclosure: Widget,
    more_recipients: Widget,
    receipt: Widget,
    receipt_checked: Cell<bool>, // last accepted value while the worker owns the session
    receipt_focus: Cell<bool>,
    buffer: Widget,
    list: Widget,
    browse: Widget,
    open: Widget,
    save: Widget,
    discard: Widget,
    keep: Widget,
    yes: Widget,
    back: Widget,
    prompt: Widget,
    copy: Widget,
    abandon: Widget,
    rows: RefCell<Vec<(DraftKey, QueueState)>>,
    session: RefCell<Option<DraftSession>>,
    tx: RefCell<Option<mpsc::SyncSender<Job>>>,
    alive: Arc<AtomicBool>,
    screen: Cell<Page>,
    edits: Cell<u8>,
    pending_idle: Cell<u32>,
    edit_count: Cell<u8>,
    binding: Cell<bool>,
    closing: Cell<bool>,
    leaving: Cell<bool>,
    failed: Cell<Option<Op>>,
}

unsafe fn button(key: L, shortcut: char, more: bool) -> Widget {
    let b = gtk_button_new_with_mnemonic(mnemonic(key, shortcut, more).as_ptr());
    accessible_name(b, label(key));
    b
}

unsafe fn recipient_expander(window: Widget) -> Widget {
    let button = gtk_button_new();
    let name = c"pan-down-symbolic";
    let image = if gtk_icon_theme_has_icon(gtk_icon_theme_get_default(), name.as_ptr()) != 0 {
        gtk_image_new_from_icon_name(name.as_ptr(), 4) // GTK_ICON_SIZE_BUTTON
    } else {
        gtk_arrow_new(1, 0) // GTK_ARROW_DOWN, GTK_SHADOW_NONE
    };
    gtk_button_set_image(button, image);
    gtk_button_set_always_show_image(button, 1);
    accessible_name(button, label(L::ToggleCcBcc));
    gtk_widget_set_tooltip_text(button, label(L::ToggleCcBcc).as_ptr());
    gtk_window_add_mnemonic(window, u32::from(b'o'), button);
    button
}

// Measure complete native buttons, then reflow their rows at the available
// width. Do not shrink labels or infer capacity from a fixed pixel threshold.
unsafe fn action_row(parent: Widget, buttons: &[Widget]) {
    let row = gtk_flow_box_new();
    gtk_flow_box_set_selection_mode(row, 0);
    gtk_flow_box_set_min_children_per_line(row, 1);
    gtk_flow_box_set_max_children_per_line(row, buttons.len() as u32);
    gtk_flow_box_set_column_spacing(row, 4);
    gtk_flow_box_set_row_spacing(row, 4);
    for &b in buttons {
        gtk_container_add(row, b);
        // The generated GtkFlowBoxChild is layout only, not a second tab stop.
        gtk_widget_set_can_focus(gtk_widget_get_parent(b), 0);
    }
    gtk_box_pack_start(parent, row, 0, 1, 0);
}

impl Editor {
    unsafe fn new(root: Widget, tx: mpsc::SyncSender<Job>, session: DraftSession) -> Option<(Box<Self>, Widget)> {
        let window = gtk_window_new(0);
        gtk_widget_set_name(window, c"smallthingz-mail".as_ptr());
        gtk_window_set_transient_for(window, root);
        gtk_window_set_modal(window, 1);
        gtk_window_set_default_size(window, 540, 450);
        let content = gtk_box_new(1, 8);
        super::margins(content, 12, 12);
        // One vertical viewport around the existing pages and recovery actions.
        // The body keeps its own text view, caret and scroll adjustment.
        gtk_container_add(window, super::scroll(content));
        let form = gtk_box_new(1, 6);
        let chooser = gtk_box_new(1, 8);
        let confirm = gtk_box_new(1, 8);
        let hold = gtk_box_new(1, 8);
        for child in [form, chooser, confirm, hold] {
            gtk_box_pack_start(content, child, 1, 1, 0);
        }
        let browse = button(L::LocalDrafts, 'd', true);
        let save = button(L::SaveAndClose, 's', false);
        let discard = button(L::DiscardDraft, 'c', true);
        action_row(form, &[browse, save, discard]);
        let inputs = [
            gtk_entry_new(),
            gtk_entry_new(),
            gtk_entry_new(),
            gtk_entry_new(),
            gtk_text_view_new(),
            gtk_entry_new(),
        ];
        // Android places the optional outbound Reply-To before To. Use one
        // labelled native disclosure; its entry shares the line when revealed.
        let reply_to_label = cstring(crate::catalog::StockLabel::ComposerReplyTo.label(catalogs()));
        let reply_to_disclosure = gtk_expander_new(reply_to_label.as_ptr());
        let reply_to = inputs[REPLY_TO];
        accessible_name(reply_to, &reply_to_label);
        let (disclosure_ax, field_ax) = (gtk_widget_get_accessible(reply_to_disclosure), gtk_widget_get_accessible(reply_to));
        atk_object_add_relationship(disclosure_ax, atk_relation_type_for_name(c"controller-for".as_ptr()), field_ax);
        atk_object_add_relationship(field_ax, atk_relation_type_for_name(c"controlled-by".as_ptr()), disclosure_ax);
        gtk_widget_set_no_show_all(reply_to, 1);
        let reply_row = gtk_box_new(0, 8);
        gtk_box_pack_start(reply_row, reply_to_disclosure, 0, 0, 0);
        gtk_box_pack_start(reply_row, reply_to, 1, 1, 0);
        gtk_box_pack_start(form, reply_row, 0, 1, 0);
        let more_recipients = recipient_expander(window);
        gtk_widget_show_all(more_recipients);
        gtk_widget_set_no_show_all(more_recipients, 1);
        for ((input, key), shortcut) in inputs[..REPLY_TO]
            .iter().copied()
            .zip([L::To, L::Cc, L::Bcc, L::Subject, L::Message])
            .zip(['t', 'c', 'b', 'u', 'm'])
        {
            accessible_name(input, label(key));
            let label = gtk_label_new_with_mnemonic(mnemonic(key, shortcut, false).as_ptr());
            gtk_label_set_mnemonic_widget(label, input);
            gtk_label_set_xalign(label, 0.);
            if input == inputs[4] {
                gtk_text_view_set_wrap_mode(input, 3);
                gtk_text_view_set_accepts_tab(input, 0);
                gtk_box_pack_start(form, label, 0, 1, 0);
                gtk_box_pack_start(form, super::scroll(input), 1, 1, 0);
            } else {
                let row = gtk_box_new(0, 8);
                gtk_widget_set_size_request(label, 58, -1);
                gtk_box_pack_start(row, label, 0, 1, 0);
                gtk_box_pack_start(row, input, 1, 1, 0);
                if input == inputs[0] {
                    gtk_box_pack_start(row, more_recipients, 0, 0, 0);
                } else if input == inputs[1] || input == inputs[2] {
                    // Keep the label and entry ready; the recipient projection owns row visibility.
                    gtk_widget_show_all(row);
                    gtk_widget_set_no_show_all(row, 1);
                    gtk_editable_set_editable(input, 0);
                    gtk_widget_set_sensitive(row, 0);
                    gtk_widget_set_visible(row, 0);
                }
                gtk_box_pack_start(form, row, 0, 1, 0);
            }
        }
        let receipt_name = cstring(crate::catalog::StockLabel::ReadReceipt.label(catalogs()));
        let receipt = gtk_check_button_new_with_label(receipt_name.as_ptr());
        let caption = gtk_bin_get_child(receipt);
        gtk_label_set_line_wrap(caption, 1);
        gtk_label_set_line_wrap_mode(caption, 2); // PANGO_WRAP_WORD_CHAR
        gtk_box_pack_start(form, receipt, 0, 1, 0);
        let buffer = gtk_text_view_get_buffer(inputs[4]);
        let list = gtk_combo_box_text_new();
        accessible_name(list, label(L::LocalDrafts));
        let cells = gtk_cell_layout_get_cells(list);
        if !cells.is_null() {
            // GtkComboBoxText's sole renderer is GtkCellRendererText.
            g_object_set(
                (*cells).data,
                c"ellipsize".as_ptr(),
                3_i32,
                c"max-width-chars".as_ptr(),
                36_i32,
                ptr::null::<c_char>(),
            );
            g_list_free(cells);
        }
        gtk_box_pack_start(chooser, list, 0, 1, 0);
        let open = button(L::Resume, 'o', false);
        let back = button(L::Back, 'b', false);
        let queue = gtk_button_new_with_mnemonic(c"_Queue offline".as_ptr());
        action_row(chooser, &[open, queue, back]);
        let hold_prompt = gtk_label_new(ptr::null());
        gtk_label_set_line_wrap(hold_prompt, 1);
        gtk_label_set_line_wrap_mode(hold_prompt, 2); // PANGO_WRAP_WORD_CHAR
        gtk_box_pack_start(hold, hold_prompt, 0, 1, 0);
        let reject = button(L::Back, 'b', false);
        let approve = gtk_button_new_with_mnemonic(c"_Queue offline".as_ptr());
        action_row(hold, &[reject, approve]);
        let prompt = gtk_label_new(ptr::null());
        gtk_label_set_line_wrap(prompt, 1);
        gtk_box_pack_start(confirm, prompt, 0, 1, 0);
        let keep = button(L::KeepEditing, 'k', false);
        let yes = button(L::DiscardDraft, 'c', false);
        action_row(confirm, &[keep, yes]);
        let status = gtk_label_new(ptr::null());
        gtk_label_set_line_wrap(status, 1);
        gtk_label_set_xalign(status, 0.);
        gtk_box_pack_start(content, status, 0, 1, 0);
        let copy = button(L::SaveAsNew, 'n', false);
        gtk_box_pack_start(content, copy, 0, 0, 0);
        let abandon = button(L::CloseWithoutSaving, 'h', true);
        gtk_box_pack_start(content, abandon, 0, 0, 0);
        for command in [copy, abandon] {
            // These full-width recovery captions can otherwise force the dialog
            // wider than a compact window at the user's text scale.
            let caption = gtk_bin_get_child(command);
            gtk_label_set_line_wrap(caption, 1);
            gtk_label_set_line_wrap_mode(caption, 2); // PANGO_WRAP_WORD_CHAR
        }
        let e = Box::new(Self {
            window,
            form,
            chooser,
            confirm,
            queue, hold, hold_prompt, approve, reject,
            status,
            inputs,
            reply_to_disclosure,
            more_recipients,
            receipt,
            receipt_checked: Cell::new(false),
            receipt_focus: Cell::new(false),
            buffer,
            list,
            browse,
            open,
            save,
            discard,
            keep,
            yes,
            back,
            prompt,
            copy,
            abandon,
            rows: RefCell::new(vec![]),
            session: RefCell::new(None),
            tx: RefCell::new(Some(tx)),
            alive: Arc::new(true.into()),
            screen: Cell::new(Page::Edit),
            edits: Cell::new(0),
            pending_idle: Cell::new(0),
            edit_count: Cell::new(0),
            binding: Cell::new(false),
            closing: Cell::new(false),
            leaving: Cell::new(false),
            failed: Cell::new(None),
        });
        let data = ptr::from_ref(&*e).cast_mut().cast();
        connect(list, c"changed", selection_changed as *const (), data);
        for w in [browse, save, discard, open, back, keep, yes, copy, abandon, more_recipients, queue, approve, reject] {
            connect(w, c"clicked", clicked as *const (), data);
        }
        connect(receipt, c"toggled", receipt_toggled as *const (), data);
        connect(reply_to_disclosure, c"notify::expanded", reply_to_toggled as *const (), data);
        for w in [inputs[0], inputs[1], inputs[2], inputs[3], buffer, reply_to] {
            connect(w, c"changed", changed as *const (), data);
        }
        for w in inputs {
            connect(w, c"focus-out-event", field_left as *const (), data);
        }
        connect(window, c"notify::is-active", activation as *const (), data);
        g_signal_connect_data(
            window, c"set-focus".as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(recipient_focus as *const ()),
            data, None, 1, // G_CONNECT_AFTER the native focus change
        );
        // Let focused children, input methods and GTK's window bindings consume keys first.
        g_signal_connect_data(
            window, c"key-press-event".as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(subpage_key as *const ()),
            data, None, 1, // G_CONNECT_AFTER
        );
        connect(window, c"delete-event", editor_close as *const (), data);
        connect(window, c"destroy", destroyed as *const (), data);
        if !e.bind(&session, None) {
            gtk_widget_destroy(window);
            return None;
        }
        let focus = e.initial_input(&session);
        *e.session.borrow_mut() = Some(session);
        Some((e, focus))
    }

    fn initial_input(&self, session: &DraftSession) -> Widget {
        let field = session.focus();
        self.inputs[FIELDS.iter().position(|&f| f == field).unwrap_or(0)]
    }

    unsafe fn focus_shown(&self, target: Widget) {
        // A shrunk page can leave the viewport's old range in effect until
        // allocation. Let native focus scrolling use the newly shown geometry.
        gtk_container_check_resize(self.window);
        if self.alive.load(Ordering::Acquire) && gtk_widget_get_mapped(target) != 0 {
            gtk_widget_grab_focus(target);
        }
    }

    unsafe fn show_reply_to(&self, show: bool) {
        let was_binding = self.binding.replace(true);
        gtk_expander_set_expanded(self.reply_to_disclosure, i32::from(show));
        let field = self.inputs[REPLY_TO];
        gtk_editable_set_editable(field, i32::from(show));
        gtk_widget_set_sensitive(field, i32::from(show));
        gtk_widget_set_visible(field, i32::from(show));
        self.binding.set(was_binding);
    }

    unsafe fn show_recipient_fields(&self, fields: &RecipientFields, focus: Option<Widget>) {
        for (input, show) in [(self.inputs[1], fields.cc), (self.inputs[2], fields.bcc)] {
            let row = gtk_widget_get_parent(input);
            gtk_editable_set_editable(input, i32::from(show));
            gtk_widget_set_sensitive(row, i32::from(show));
            gtk_widget_set_visible(row, i32::from(show));
        }
        let more = i32::from(!fields.cc || !fields.bcc);
        gtk_widget_set_sensitive(self.more_recipients, more);
        gtk_widget_set_visible(self.more_recipients, more);
        if let Some(input) = focus { self.focus_shown(input); }
    }

    unsafe fn recipient_event(&self, event: RecipientEvent) {
        // The GTK entries remain editable while the storage worker owns a draft snapshot.
        let [cc, bcc] = [self.inputs[1], self.inputs[2]];
        let cc_visible = gtk_widget_get_visible(gtk_widget_get_parent(cc)) != 0;
        let bcc_visible = gtk_widget_get_visible(gtk_widget_get_parent(bcc)) != 0;
        let fields = composer::recipient_fields(event, cc_visible, bcc_visible,
            *gtk_entry_get_text(cc) != 0, *gtk_entry_get_text(bcc) != 0);
        if fields.cc == cc_visible && fields.bcc == bcc_visible { return; }
        let focus = matches!(event, RecipientEvent::Expand).then_some(if cc_visible { bcc } else { cc });
        self.show_recipient_fields(&fields, focus);
    }

    unsafe fn note(&self, msg: &CStr) {
        gtk_label_set_text(self.status, msg.as_ptr());
    }
    unsafe fn page(&self, page: Page) {
        self.screen.set(page);
        for (widget, visible) in [
            (self.form, page == Page::Edit),
            (self.chooser, page == Page::Choose),
            (self.confirm, page == Page::Confirm),
            (self.hold, matches!(page, Page::Hold(_))),
        ] {
            gtk_widget_set_visible(widget, i32::from(visible));
        }
        self.controls();
    }

    // A committed edit can arrive after List or Resume took its snapshot. Never
    // load a saved key on top of those native fields. Leave the edit mask for
    // the ordinary checkpoint/save path, without rebuilding the editor.
    unsafe fn keep_late_edit(&self) {
        let edits = self.edits.get();
        let focused = gtk_window_get_focus(self.window);
        self.page(Page::Edit);
        self.note(label(L::UnsavedChanges));
        if self.closing.get() || (self.inputs.contains(&focused) && gtk_window_get_focus(self.window) == focused) {
            return;
        }
        gtk_container_check_resize(self.window);
        if !self.alive.load(Ordering::Acquire) { return; }
        let target = self.inputs.iter().copied().enumerate().find(|(i, w)|
            edits & (1u8 << *i) != 0 && gtk_widget_get_mapped(*w) != 0 && gtk_widget_is_sensitive(*w) != 0
        ).map_or(self.inputs[4], |(_, w)| w);
        if window_accepts_input(self.window, Some(target)) {
            if target == self.inputs[4] { gtk_widget_grab_focus(target); }
            else { gtk_entry_grab_focus_without_selecting(target); }
        }
    }

    unsafe fn cancel_chooser(&self) {
        // Resume already in flight belongs to the worker; do not abandon its result.
        if self.screen.get() != Page::Choose || self.session.borrow().is_none() { return; }
        if self.edits.get() != 0 { self.keep_late_edit(); return; }
        self.page(Page::Edit);
        self.focus_shown(self.browse);
    }

    unsafe fn cancel_confirmation(&self) {
        // A confirmed deletion already belongs to the storage worker.
        if self.session.borrow().is_none() { return; }
        let origin = if self.leaving.get() { self.abandon } else { self.discard };
        self.page(Page::Edit);
        self.focus_shown(origin);
        self.checkpoint();
    }

    unsafe fn selection(&self) -> Option<(DraftKey, QueueState)> {
        let index = gtk_combo_box_get_active(self.list);
        self.rows.borrow().get(index as usize).copied()
    }

    unsafe fn chooser_actions(&self) {
        let selected = self.selection();
        let action = selected.and_then(|(key, state)| state.action(key));
        gtk_widget_set_sensitive(self.open, i32::from(selected.is_some_and(|(_, state)| state.editable())));
        gtk_widget_set_visible(self.queue, i32::from(action.is_some()));
        if let Some(action) = action {
            let name = cstring(action.label());
            gtk_button_set_label(self.queue, name.as_ptr());
            accessible_name(self.queue, &name);
        }
    }

    unsafe fn reject_hold(&self) {
        if self.session.borrow().is_none() { return; }
        if self.edits.get() != 0 { self.keep_late_edit(); return; }
        self.page(Page::Choose);
        self.focus_shown(self.queue);
    }

    unsafe fn controls(&self) {
        let session = self.session.borrow();
        let ready = session.is_some();
        let fresh = session
            .as_ref()
            .is_some_and(|s| !s.is_dirty() && s.key().is_none() && s.fields().is_empty())
            && self.edits.get() == 0;
        let keyed = session.as_ref().is_some_and(|s| s.key().is_some());
        drop(session);
        let saving_failed = matches!(self.failed.get(), Some(Op::Save | Op::Copy | Op::Auto));
        gtk_widget_set_sensitive(self.receipt, i32::from(ready && !saving_failed
            && !self.closing.get() && self.screen.get() == Page::Edit));
        gtk_widget_set_sensitive(self.form, i32::from(!self.closing.get()));
        gtk_widget_set_sensitive(self.save, i32::from(ready && !fresh));
        gtk_widget_set_sensitive(self.discard, i32::from(ready && !fresh));
        gtk_widget_set_sensitive(self.browse, i32::from(fresh));
        gtk_widget_set_sensitive(self.chooser, i32::from(ready));
        gtk_widget_set_sensitive(self.hold, i32::from(ready));
        if self.screen.get() == Page::Choose { self.chooser_actions(); }
        gtk_widget_set_sensitive(self.confirm, i32::from(ready));
        gtk_widget_set_visible(
            self.copy,
            i32::from(
                self.screen.get() == Page::Edit
                    && saving_failed
                    && keyed,
            ),
        );
        gtk_widget_set_visible(
            self.abandon,
            i32::from(ready && self.failed.get().is_some() && self.screen.get() == Page::Edit),
        );
    }
    unsafe fn cancel_idle(&self) {
        let id = self.pending_idle.replace(0);
        if id != 0 {
            super::g_source_remove(id);
        }
    }
    unsafe fn checkpoint(&self) {
        if self.edits.get() == 0
            || self.screen.get() != Page::Edit
            || !self.alive.load(Ordering::Acquire)
        {
            return;
        }
        // Retain the request if an earlier snapshot is still being written.
        self.edit_count.set(EDIT_BATCH);
        if self.pending_idle.get() == 0 && self.session.borrow().is_some() {
            self.pending_idle
                .set(g_idle_add(autosave, ptr::from_ref(self).cast_mut().cast()));
        }
    }

    unsafe fn capture(&self, session: &mut DraftSession) {
        self.edit_count.set(0);
        let edits = self.edits.replace(0);
        for (i, field) in FIELDS
            .into_iter()
            .enumerate()
            .filter(|(i, _)| edits & (1 << i) != 0)
        {
            let value = if field == Field::Body {
                let mut ptr: *mut c_char = ptr::null_mut();
                g_object_get(
                    self.buffer,
                    c"text".as_ptr(),
                    &mut ptr,
                    ptr::null::<c_char>(),
                );
                let value = CStr::from_ptr(ptr).to_string_lossy().into_owned();
                g_free(ptr.cast());
                value
            } else {
                CStr::from_ptr(gtk_entry_get_text(self.inputs[i]))
                    .to_string_lossy()
                    .into_owned()
            };
            session.set(field, value);
        }
    }

    unsafe fn request(&self, op: Op) {
        if matches!(op, Op::Resume(_) | Op::Queue(_)) && self.edits.get() != 0 {
            self.keep_late_edit();
            return;
        }
        self.cancel_idle();
        let Some(mut session) = self.session.borrow_mut().take() else {
            return;
        };
        self.capture(&mut session);
        session.reset_empty_unsaved();
        if op == Op::Auto && !session.is_dirty() {
            self.note(if session.key().is_some() {
                label(L::SavedLocally)
            } else {
                c""
            });
            *self.session.borrow_mut() = Some(session);
            if self.closing.get() {
                gtk_widget_destroy(self.window);
            } else {
                self.controls();
            }
            return;
        }
        let job = Job { op, session };
        self.receipt_focus.set(op == Op::Auto && !self.closing.get()
            && gtk_window_get_focus(self.window) == self.receipt);
        self.controls();
        if op == Op::List {
            gtk_widget_set_sensitive(self.form, 0);
        }
        let result = self.tx.borrow().as_ref().unwrap().try_send(job);
        if let Err(err) = result {
            let job = match err {
                mpsc::TrySendError::Full(j) | mpsc::TrySendError::Disconnected(j) => j,
            };
            self.complete(job, Err(String::new()));
        }
    }

    unsafe fn bind(&self, session: &DraftSession, previous: Option<&DraftSession>) -> bool {
        let fields = session.fields();
        let Ok(body_len) = i32::try_from(fields.body.len()) else { return false };
        if FIELDS.iter().any(|&f| fields.get(f).contains('\0')) { return false; }
        // Do not briefly expose a different draft to entry observers before
        // discovering that a later field cannot fit. Keep the round-trip check
        // below for changes made by native signal handlers during publication.
        if ENTRIES.into_iter().any(|i| !entry_accepts(fields.get(FIELDS[i]), gtk_entry_get_max_length(self.inputs[i]))) {
            return false;
        }

        // GTK can truncate a stored entry. Until every entry round-trips,
        // leave the body (including its caret), recipient rows and title alone.
        self.binding.set(true);
        // A changed handler on any entry can also edit another entry. Snapshot
        // all selections before the first signal, and validate the group after the last.
        let old_entries = previous.map(|old| (old.fields(), ENTRIES.map(|i| entry_selection(self.inputs[i]))));
        let matches = |i: usize, text: &str| {
            CStr::from_ptr(gtk_entry_get_text(self.inputs[i])).to_bytes() == text.as_bytes()
        };
        let accepted = ENTRIES.into_iter().all(|i| {
            let text = fields.get(FIELDS[i]);
            gtk_entry_set_text(self.inputs[i], cstring(text).as_ptr());
            matches(i, text)
        }) && ENTRIES.into_iter().all(|i| matches(i, fields.get(FIELDS[i])));
        if !accepted {
            if let Some((old, selections)) = old_entries {
                for i in ENTRIES {
                    let text = old.get(FIELDS[i]);
                    if !matches(i, text) {
                        gtk_entry_set_text(self.inputs[i], cstring(text).as_ptr());
                    }
                }
                for (i, (anchor, cursor)) in ENTRIES.into_iter().zip(selections) {
                    gtk_editable_select_region(self.inputs[i], anchor, cursor);
                }
            }
            self.binding.set(false);
            return false;
        }
        let data = if body_len == 0 { c"".as_ptr() } else { fields.body.as_ptr().cast() };
        gtk_text_buffer_set_text(self.buffer, data, body_len);
        gtk_window_set_title(self.window, cstring(session.title().label(catalogs())).as_ptr());
        self.receipt_checked.set(fields.request_read_receipt);
        gtk_toggle_button_set_active(self.receipt, i32::from(fields.request_read_receipt));
        self.show_reply_to(!fields.reply_to.is_empty());
        self.show_recipient_fields(session.recipient_fields(), None);
        super::reader_text::start_cursor(self.buffer);
        self.binding.set(false);
        true
    }

    unsafe fn complete(&self, job: Job, result: Result<StorageResult, String>) {
        let Job { op, mut session } = job;
        // A closing write disabled the form and removed GTK keyboard focus. Only
        // restore it for that transition; a background save must not move a caret.
        let retry_focus = result.is_err()
            && self.closing.get()
            && self.screen.get() == Page::Edit
            && matches!(op, Op::Save | Op::Copy | Op::Auto);
        let edited_while_choosing = matches!(op, Op::List | Op::Resume(_) | Op::Queue(_)) && self.edits.get() != 0;
        if edited_while_choosing { self.keep_late_edit(); }
        match result {
            Ok(_) if edited_while_choosing => self.failed.set(None),
            Err(_) => {
                self.closing.set(false);
                self.failed.set(Some(op));
                if matches!(op, Op::Discard | Op::Queue(_)) {
                    self.page(Page::Edit);
                }
                self.note(match op {
                    Op::List | Op::Resume(_) => label(L::OpenFailed),
                    Op::Queue(_) => c"Reopen local drafts to check the offline hold.",
                    Op::Discard => label(L::DiscardFailed),
                    Op::Copy => label(L::CopyFailed),
                    Op::Auto | Op::Save => label(L::RetrySave),
                });
            }
            Ok(output) => {
                self.failed.set(None);
                match output {
                    StorageResult::Rows(rows) => {
                        gtk_combo_box_text_remove_all(self.list);
                        let mut keys = Vec::with_capacity(rows.len());
                        for row in rows {
                            let mut label = row.picker_title(64, L::NoSubject.label(catalogs()));
                            if row.autosaved {
                                label.push_str(" (");
                                label.push_str(L::Autosaved.label(catalogs()));
                                label.push(')');
                            }
                            gtk_combo_box_text_append_text(self.list, cstring(&label).as_ptr());
                            keys.push((row.key, row.queue));
                        }
                        let empty = keys.is_empty();
                        *self.rows.borrow_mut() = keys;
                        if !empty {
                            gtk_combo_box_set_active(self.list, 0);
                        }
                        self.page(Page::Choose);
                        self.note(if empty {
                            label(L::NoLocalDrafts)
                        } else {
                            label(L::ChooseDraft)
                        });
                    }
                    StorageResult::Candidate(candidate) => {
                        if self.bind(&candidate, Some(&session)) {
                            session = candidate;
                            self.page(Page::Edit);
                            self.focus_shown(self.initial_input(&session));
                            self.note(label(L::LocalDraft));
                        } else {
                            self.note(label(L::CannotDisplay));
                        }
                    }
                    StorageResult::Written if op != Op::Auto => {
                        gtk_widget_destroy(self.window);
                        return;
                    }
                    StorageResult::Written => self.note(if self.edits.get() == 0 {
                        label(L::SavedLocally)
                    } else {
                        label(L::UnsavedChanges)
                    }),
                }
            }
        }
        *self.session.borrow_mut() = Some(session);
        self.controls();
        if self.receipt_focus.replace(false) && self.failed.get().is_none()
            && !self.closing.get() && self.screen.get() == Page::Edit
            && gtk_window_get_focus(self.window).is_null()
        {
            self.focus_shown(self.receipt);
        }
        if retry_focus {
            let retry = if op == Op::Copy { self.copy } else { self.save };
            self.focus_shown(retry);
        }
        if self.closing.get() {
            self.request(Op::Auto);
        } else if self.edit_count.get() >= EDIT_BATCH && self.failed.get().is_none() {
            self.checkpoint();
        } else if self.screen.get() == Page::Choose
            && (matches!(op, Op::List | Op::Queue(_)) || (matches!(op, Op::Resume(_)) && self.failed.get().is_none()))
        {
            // GtkComboBoxText delegates focus to its internal toggle. Land on
            // the real action for the selected row; Shift+Tab reaches the picker.
            let target = if self.selection().is_some_and(|(_, state)| state.editable()) {
                self.open
            } else if self.selection().is_some_and(|(key, state)| state.action(key).is_some()) {
                self.queue
            } else {
                self.back
            };
            self.focus_shown(target);
        }
    }
}

unsafe extern "C" fn selection_changed(_: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if e.screen.get() == Page::Choose { e.chooser_actions(); }
}

unsafe extern "C" fn subpage_key(window: Widget, event: Widget, data: Widget) -> i32 {
    let e = &*data.cast::<Editor>();
    let page = e.screen.get();
    if page == Page::Edit { return 0; }
    let grab = window_grab(window);
    let (mut key, mut state) = (0, 0);
    if (!grab.is_null() && grab != window)
        || gdk_event_get_keyval(event, &mut key) == 0 || key != 0xff1b
        || gdk_event_get_state(event, &mut state) == 0
        || state & (gtk_accelerator_get_default_mod_mask() | 0x1f00) != 0
    {
        return 0;
    }
    match page {
        Page::Choose => e.cancel_chooser(),
        Page::Confirm => e.cancel_confirmation(),
        Page::Hold(_) => e.reject_hold(),
        Page::Edit => return 0,
    }
    1
}

unsafe extern "C" fn editor_close(_: Widget, _: Widget, data: Widget) -> i32 {
    let e = &*data.cast::<Editor>();
    if matches!(e.screen.get(), Page::Hold(_)) {
        e.reject_hold();
        return 1;
    }
    if e.screen.get() == Page::Confirm {
        e.cancel_confirmation();
        return 1;
    }
    e.closing.set(true);
    if e.session.borrow().is_some() {
        e.request(Op::Auto);
    } else {
        e.controls();
    }
    1
}
unsafe extern "C" fn destroyed(_: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    gtk_window_remove_mnemonic(e.window, u32::from(b'o'), e.more_recipients);
    e.alive.store(false, Ordering::Release);
    e.cancel_idle();
    e.tx.borrow_mut().take();
    e.session.borrow_mut().take();
}
unsafe extern "C" fn changed(w: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if e.binding.get() || !e.alive.load(Ordering::Acquire) {
        return;
    }
    let i = e.inputs.iter().position(|p| *p == w).unwrap_or(4);
    if e.edits.replace(e.edits.get() | 1 << i) == 0 {
        e.note(label(L::UnsavedChanges));
        e.controls();
    }
    e.edit_count.set(e.edit_count.get().saturating_add(1));
    if e.edit_count.get() >= EDIT_BATCH {
        e.checkpoint();
    }
}
unsafe extern "C" fn field_left(_: Widget, _: Widget, data: Widget) -> i32 {
    (&*data.cast::<Editor>()).checkpoint();
    0
}
unsafe extern "C" fn activation(window: Widget, _: Widget, data: Widget) {
    if gtk_window_is_active(window) == 0 {
        (&*data.cast::<Editor>()).checkpoint();
    }
}
unsafe extern "C" fn receipt_toggled(button: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if e.binding.get() || !e.alive.load(Ordering::Acquire) { return; }
    let checked = gtk_toggle_button_get_active(button) != 0;
    if checked == e.receipt_checked.get() { return; }
    if e.screen.get() == Page::Edit && gtk_widget_get_mapped(button) != 0
        && gtk_widget_is_sensitive(button) != 0 && !e.closing.get()
        && !matches!(e.failed.get(), Some(Op::Auto | Op::Save | Op::Copy))
    {
        if let Ok(mut current) = e.session.try_borrow_mut() {
            if let Some(session) = current.as_mut() {
                // The next message snapshot changes, not the text edit or autosave counter.
                session.set_request_read_receipt(checked);
                e.receipt_checked.set(checked);
                return;
            }
        }
    }
    // Ignore late/native activations during a write, confirmation or conflict.
    gtk_toggle_button_set_active(button, i32::from(e.receipt_checked.get()));
}
unsafe extern "C" fn reply_to_toggled(disclosure: Widget, _: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if e.binding.get() || !e.alive.load(Ordering::Acquire) { return; }
    let field = e.inputs[REPLY_TO];
    let show = gtk_expander_get_expanded(disclosure) != 0;
    let was_shown = gtk_widget_get_visible(field) != 0;
    if show == was_shown { return; }
    // No hidden AT edit, silent deletion, or folding away partial input.
    if e.screen.get() != Page::Edit || gtk_widget_get_mapped(disclosure) == 0
        || gtk_widget_is_sensitive(disclosure) == 0 || (!show && *gtk_entry_get_text(field) != 0) {
        e.show_reply_to(was_shown);
        return;
    }
    let was_focused = gtk_window_get_focus(e.window) == field;
    e.show_reply_to(show);
    if show { e.focus_shown(field); }
    else if was_focused && gtk_window_get_focus(e.window).is_null() { e.focus_shown(disclosure); }
}

unsafe extern "C" fn recipient_focus(window: Widget, focus: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if e.screen.get() == Page::Edit && !e.binding.get() && gtk_window_get_focus(window) == focus
        && (focus == e.inputs[3] || focus == e.inputs[4])
    {
        e.recipient_event(RecipientEvent::Leave);
        if gtk_expander_get_expanded(e.reply_to_disclosure) != 0 && *gtk_entry_get_text(e.inputs[REPLY_TO]) == 0 {
            e.show_reply_to(false);
        }
    }
}
unsafe extern "C" fn autosave(data: Widget) -> i32 {
    let e = &*data.cast::<Editor>();
    e.pending_idle.set(0);
    // GTK can move focus on button press, before emitting clicked on release.
    // Don't disable the very command the user is activating for a background save.
    if gtk_window_is_active(e.window) == 0
        || ![e.save, e.copy, e.discard, e.abandon].contains(&gtk_window_get_focus(e.window))
    {
        e.request(Op::Auto);
    }
    0
}
unsafe extern "C" fn clicked(w: Widget, data: Widget) {
    let e = &*data.cast::<Editor>();
    if w == e.more_recipients {
        if e.screen.get() == Page::Edit && gtk_widget_get_visible(w) != 0 && gtk_widget_is_sensitive(w) != 0 {
            e.recipient_event(RecipientEvent::Expand);
        }
        return;
    }
    if e.session.borrow().is_none() {
        return;
    }
    let page = e.screen.get();
    if w == e.browse && page == Page::Edit {
        if e.edits.get() == 0
            && e.session
                .borrow()
                .as_ref()
                .is_some_and(|s| !s.is_dirty() && s.key().is_none() && s.fields().is_empty())
        {
            e.request(Op::List);
        }
    } else if w == e.save && page == Page::Edit {
        e.closing.set(true);
        e.request(Op::Save);
    } else if w == e.copy
        && page == Page::Edit
        && matches!(e.failed.get(), Some(Op::Save | Op::Copy | Op::Auto))
        && e.session
            .borrow()
            .as_ref()
            .is_some_and(|s| s.key().is_some())
    {
        e.closing.set(true);
        e.request(Op::Copy);
    } else if w == e.open && page == Page::Choose {
        if let Some((key, state)) = e.selection() {
            if state.editable() { e.request(Op::Resume(key)); }
        }
    } else if w == e.queue && page == Page::Choose {
        if e.edits.get() != 0 { e.keep_late_edit(); return; }
        if let Some(action) = e.selection().and_then(|(key, state)| state.action(key)) {
            let title = gtk_combo_box_text_get_active_text(e.list);
            if title.is_null() { return; }
            let prompt = format!("{}\n\n{}", action.prompt(), CStr::from_ptr(title).to_string_lossy());
            g_free(title.cast());
            gtk_label_set_text(e.hold_prompt, cstring(&prompt).as_ptr());
            let name = cstring(action.label());
            gtk_button_set_label(e.approve, name.as_ptr());
            accessible_name(e.approve, &name);
            e.page(Page::Hold(action));
            e.focus_shown(e.reject);
        }
    } else if let Page::Hold(action) = page {
        if w == e.reject {
            e.reject_hold();
        } else if w == e.approve {
            if e.selection().and_then(|(key, state)| state.action(key)) == Some(action) {
                e.request(Op::Queue(action));
            } else {
                e.reject_hold();
            }
        }
    } else if (w == e.discard || w == e.abandon) && page == Page::Edit {
        e.cancel_idle();
        e.leaving.set(w == e.abandon);
        let action = if e.leaving.get() {
            L::CloseWithoutSaving
        } else {
            L::DiscardDraft
        };
        gtk_button_set_label(e.yes, mnemonic(action, 'c', false).as_ptr());
        accessible_name(e.yes, label(action));
        gtk_label_set_text(
            e.prompt,
            if e.leaving.get() {
                label(L::ConfirmCloseWithoutSaving)
            } else {
                label(L::ConfirmDiscard)
            }
            .as_ptr(),
        );
        e.page(Page::Confirm);
        e.focus_shown(e.keep);
    } else if page == Page::Confirm && w == e.yes {
        if e.leaving.get()
            || e.session
                .borrow()
                .as_ref()
                .is_some_and(|s| s.key().is_none())
        {
            gtk_widget_destroy(e.window);
        } else {
            e.request(Op::Discard);
        }
    } else if page == Page::Confirm && w == e.keep {
        e.cancel_confirmation();
    } else if page == Page::Choose && w == e.back {
        e.cancel_chooser();
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn receipt_is_a_per_draft_option_not_an_autosave_edit() {
    use crate::{catalog::StockLabel, tests::Fixture};
    unsafe extern "C" {
        fn atk_action_do_action(object: Widget, index: i32) -> i32;
        fn atk_object_get_name(object: Widget) -> *const c_char;
    }
    let fixture = Fixture::new();
    if !super::reader_back::private_child(concat!(module_path!(), "::receipt_is_a_per_draft_option_not_an_autosave_edit"), &fixture) { return; }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let (tx, rx) = mpsc::sync_channel(1);
        let (editor, _) = Editor::new(root, tx, DraftSession::new()).unwrap();
        gtk_widget_show_all(root);
        gtk_widget_show_all(editor.window);
        editor.page(Page::Edit);
        let receipt = editor.receipt;
        let ax = gtk_widget_get_accessible(receipt);
        assert_eq!(CStr::from_ptr(atk_object_get_name(ax)).to_bytes(), StockLabel::ReadReceipt.label(catalogs()).as_bytes());
        assert_eq!(gtk_toggle_button_get_active(receipt), 0);
        editor.focus_shown(receipt);
        assert_ne!(atk_action_do_action(ax, 0), 0);
        assert_eq!(gtk_window_get_focus(editor.window), receipt);
        assert_ne!(gtk_toggle_button_get_active(receipt), 0);
        assert_eq!((editor.edits.get(), editor.pending_idle.get()), (0, 0));
        assert_eq!(gtk_widget_is_sensitive(editor.save), 0);
        editor.request(Op::Auto); // No text to checkpoint.
        assert!(rx.try_recv().is_err());
        gtk_entry_set_text(editor.inputs[3], c"Receipt fixture".as_ptr());
        editor.focus_shown(editor.inputs[3]);
        let db = Drafts::open(&fixture.path()).unwrap();
        editor.request(Op::Auto);
        let mut job = rx.try_recv().unwrap();
        assert!(job.session.fields().request_read_receipt);
        assert_eq!(gtk_widget_is_sensitive(receipt), 0);
        gtk_toggle_button_set_active(receipt, 0); // A late activation cannot edit the dispatched snapshot.
        assert_ne!(gtk_toggle_button_get_active(receipt), 0);
        let result = job.run(&db);
        let key = job.session.key().unwrap();
        editor.complete(job, result);
        assert_eq!(gtk_window_get_focus(editor.window), editor.inputs[3]);
        assert!(db.resume(key.id).unwrap().fields().request_read_receipt);
        gtk_button_clicked(receipt);
        assert_eq!(gtk_toggle_button_get_active(receipt), 0);
        assert!(!editor.session.borrow().as_ref().unwrap().is_dirty());
        editor.request(Op::Auto);
        assert!(rx.try_recv().is_err());
        assert_eq!(db.resume(key.id).unwrap().key(), Some(key));
        gtk_button_clicked(editor.save);
        let job = rx.try_recv().unwrap();
        assert!(job.op == Op::Save && !job.session.fields().request_read_receipt);
        editor.complete(job, Err("fixture conflict".into()));
        assert_eq!(gtk_widget_is_sensitive(receipt), 0);
        gtk_toggle_button_set_active(receipt, 1);
        assert_eq!(gtk_toggle_button_get_active(receipt), 0);
        gtk_button_clicked(editor.save);
        let mut retry = rx.try_recv().unwrap();
        let result = retry.run(&db);
        assert!(result.is_ok());
        editor.complete(retry, result);
        assert!(!db.resume(key.id).unwrap().fields().request_read_receipt);
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
fn check_resumed_body_caret(profile: &std::path::Path) {
    use crate::draft::{DraftFields, DraftKey, Revision};
    unsafe extern "C" {
        fn gtk_text_buffer_insert_at_cursor(buffer: Widget, text: *const c_char, len: i32);
        fn gtk_text_buffer_get_has_selection(buffer: Widget) -> i32;
        fn gtk_entry_set_max_length(entry: Widget, limit: i32);
    }
    static TO_CHANGED: AtomicBool = AtomicBool::new(false);
    unsafe extern "C" fn changed(_: Widget, _: Widget) { TO_CHANGED.store(true, Ordering::Relaxed); }
    unsafe extern "C" fn cross_edit(subject: Widget, data: Widget) {
        if CStr::from_ptr(gtk_entry_get_text(subject)) == c"Cross field" {
            let editor = &*data.cast::<Editor>();
            gtk_entry_set_text(editor.inputs[0], c"other@example.invalid".as_ptr());
            gtk_entry_set_text(editor.inputs[REPLY_TO], c"also-changed@example.invalid".as_ptr());
        }
    }
    unsafe fn caret(buffer: Widget) -> i32 {
        let mut offset: i32 = -1;
        g_object_get(buffer, c"cursor-position".as_ptr(), &mut offset, ptr::null::<c_char>());
        offset
    }
    unsafe {
        let root = gtk_window_new(0);
        let (tx, rx) = mpsc::sync_channel(1);
        // Use the real private store and the same job dispatch as the worker.
        // No extra GTK worker or timer is needed to order the completions.
        let db = Drafts::open(profile).unwrap();
        let mut bad = DraftSession::unsaved(DraftFields {
            to: "must-not-leak@example.invalid".into(), cc: "é".repeat(70_000), subject: "Oversized Cc".into(),
            body: "Rejected body".into(), request_read_receipt: true, ..DraftFields::default()
        });
        let mut bad_reply_to = DraftSession::unsaved(DraftFields {
            to: "rejected@example.invalid".into(), subject: "Must be rolled back".into(),
            reply_to: "界".repeat(70_000), ..DraftFields::default()
        });
        let mut good = DraftSession::unsaved(DraftFields {
            to: "one@example.invalid".into(), subject: "Re: Notes".into(), body: "Draft text\n> Older text".into(),
            request_read_receipt: true, ..DraftFields::default()
        });
        let mut cross = DraftSession::unsaved(DraftFields {
            to: "candidate@example.invalid".into(), subject: "Cross field".into(),
            body: "Not accepted".into(), ..DraftFields::default()
        });
        db.persist(&mut cross, SaveKind::Explicit).unwrap();
        db.persist(&mut bad, SaveKind::Explicit).unwrap();
        db.persist(&mut bad_reply_to, SaveKind::Explicit).unwrap();
        db.persist(&mut good, SaveKind::Explicit).unwrap();
        let bad_id = bad.key().unwrap().id;
        let id = good.key().unwrap().id;
        let (editor, _) = Editor::new(root, tx, DraftSession::reply(DraftFields {
            to: "clear-me@example.invalid".into(), ..DraftFields::default()
        })).unwrap();
        gtk_widget_show_all(root);
        gtk_widget_show_all(editor.window);
        editor.page(Page::Edit);
        gtk_entry_set_text(editor.inputs[0], c"".as_ptr());
        editor.request(Op::Auto);
        assert!(rx.try_recv().is_err()); // Normalized empty Reply, no stored identity.
        assert_editor_title(&editor, crate::catalog::StockLabel::ReplyTitle);
        let finish = || {
            let mut job = rx.try_recv().unwrap();
            let result = job.run(&db);
            editor.complete(job, result);
        };
        gtk_button_clicked(editor.browse);
        finish();
        // A bare Escape and Back are the same non-destructive navigation. Preserve
        // the editor, its disclosure state and its owning control, not a new To caret.
        super::reader_back::emit_key(editor.window, 0xff1b, 4);
        assert!(editor.screen.get() == Page::Choose);
        super::reader_back::emit_key(editor.window, 0xff1b, 0);
        assert!(editor.screen.get() == Page::Edit);
        assert_eq!(gtk_window_get_focus(editor.window), editor.browse);
        assert!(rx.try_recv().is_err());
        gtk_button_clicked(editor.browse);
        finish();
        gtk_button_clicked(editor.back);
        assert_eq!(gtk_window_get_focus(editor.window), editor.browse);
        gtk_button_clicked(editor.browse);
        finish();
        let open = |id| {
            let index = editor.rows.borrow().iter().position(|(row, _)| row.id == id).unwrap() as i32;
            gtk_combo_box_set_active(editor.list, index);
            gtk_button_clicked(editor.open);
            finish();
        };
        TO_CHANGED.store(false, Ordering::Relaxed);
        connect(editor.inputs[0], c"changed", changed as *const (), ptr::null_mut());
        open(bad_id); // A too-large Cc must not transiently publish the candidate To.
        assert!(!TO_CHANGED.load(Ordering::Relaxed));
        assert_eq!(gtk_toggle_button_get_active(editor.receipt), 0); // Did not adopt the rejected option.
        assert!(editor.screen.get() == Page::Choose);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(editor.status)), label(L::CannotDisplay));
        assert_eq!(gtk_window_get_focus(editor.window), editor.open);
        assert_editor_title(&editor, crate::catalog::StockLabel::ReplyTitle);
        {
            let live = editor.session.borrow();
            let live = live.as_ref().unwrap();
            assert!(live.fields().is_empty() && live.key().is_none() && !live.is_dirty());
        }
        assert!(editor.inputs[..4].iter().all(|&w| CStr::from_ptr(gtk_entry_get_text(w)).to_bytes().is_empty()));
        let mut body: *mut c_char = ptr::null_mut();
        g_object_get(editor.buffer, c"text".as_ptr(), &mut body, ptr::null::<c_char>());
        assert!(!body.is_null() && *body == 0);
        g_free(body.cast());
        assert_eq!(editor.edits.get(), 0);
        assert_eq!(db.resume(bad_id).unwrap().fields().cc, bad.fields().cc);
        open(bad_reply_to.key().unwrap().id); // The last single-line field is also checked before publication.
        assert!(!TO_CHANGED.load(Ordering::Relaxed));
        assert!(editor.screen.get() == Page::Choose);
        assert_editor_title(&editor, crate::catalog::StockLabel::ReplyTitle);
        assert_eq!(gtk_expander_get_expanded(editor.reply_to_disclosure), 0);
        assert!(ENTRIES.into_iter().all(|i| *gtk_entry_get_text(editor.inputs[i]) == 0));
        assert_eq!(editor.edits.get(), 0);
        assert_eq!(db.resume(bad_reply_to.key().unwrap().id).unwrap().fields().reply_to, bad_reply_to.fields().reply_to);
        gtk_entry_set_max_length(editor.inputs[3], 2);
        open(id); // This otherwise valid draft exceeds a shorter native Subject limit.
        assert!(editor.screen.get() == Page::Choose);
        assert!(!TO_CHANGED.load(Ordering::Relaxed));
        gtk_entry_set_max_length(editor.inputs[3], 0);
        // Resume through the live chooser. A Subject observer overwrites the
        // already-accepted To; do not adopt the candidate key, body or title.
        connect(editor.inputs[3], c"changed", cross_edit as *const (), ptr::from_ref(&*editor).cast_mut().cast());
        open(cross.key().unwrap().id);
        assert!(editor.screen.get() == Page::Choose);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(editor.status)), label(L::CannotDisplay));
        assert!(editor.session.borrow().as_ref().is_some_and(|s| s.key().is_none() && s.fields().is_empty()));
        assert!(ENTRIES.into_iter().all(|i| *gtk_entry_get_text(editor.inputs[i]) == 0));
        assert_editor_title(&editor, crate::catalog::StockLabel::ReplyTitle);
        assert_eq!(gtk_window_get_focus(editor.window), editor.open);
        assert_eq!(editor.edits.get(), 0);
        assert_eq!(caret(editor.buffer), 0);
        TO_CHANGED.store(false, Ordering::Relaxed);
        open(id);
        assert!(TO_CHANGED.load(Ordering::Relaxed));
        assert_ne!(gtk_toggle_button_get_active(editor.receipt), 0);
        assert_eq!(editor.edits.get(), 0); // Programmatic rebinding is not a content edit.
        assert_editor_title(&editor, crate::catalog::StockLabel::ComposeTitle);
        assert_eq!(gtk_window_get_focus(editor.window), editor.inputs[4]);
        assert_eq!(caret(editor.buffer), 0);
        assert_eq!(gtk_text_buffer_get_has_selection(editor.buffer), 0);
        gtk_text_buffer_insert_at_cursor(editor.buffer, c"Hi ".as_ptr(), -1);
        editor.request(Op::Auto);
        let mut save = rx.try_recv().unwrap();
        assert_eq!(save.session.fields().body, "Hi Draft text\n> Older text");
        assert!(save.session.mark_saved(DraftKey { id, revision: Revision(2) }));
        gtk_text_buffer_insert_at_cursor(editor.buffer, c"é".as_ptr(), -1);
        editor.complete(save, Ok(StorageResult::Written));
        assert_eq!(caret(editor.buffer), 4);
        editor.request(Op::Auto);
        let next = rx.try_recv().unwrap();
        assert_eq!(next.session.fields().body, "Hi éDraft text\n> Older text");
        gtk_widget_destroy(editor.window);
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
unsafe fn assert_editor_title(editor: &Editor, expected: crate::catalog::StockLabel) {
    unsafe extern "C" {
        fn gtk_window_get_title(window: Widget) -> *const c_char;
        fn atk_object_get_name(object: Widget) -> *const c_char;
    }
    let expected = expected.label(catalogs()).as_bytes();
    for ptr in [gtk_window_get_title(editor.window), atk_object_get_name(gtk_widget_get_accessible(editor.window))] {
        assert!(!ptr.is_null());
        assert_eq!(CStr::from_ptr(ptr).to_bytes(), expected);
    }
}

/// Hold the *accessible*, not the widget, exactly as an assistive client can.
#[cfg(test)]
struct HeldAction(Widget);
#[cfg(test)]
impl HeldAction {
    unsafe fn new(button: Widget) -> Self {
        unsafe extern "C" { fn g_object_ref(object: Widget) -> Widget; }
        Self(g_object_ref(gtk_widget_get_accessible(button)))
    }
    unsafe fn invoke(&self) -> bool {
        unsafe extern "C" { fn atk_action_do_action(object: Widget, index: i32) -> i32; }
        atk_action_do_action(self.0, 0) != 0
    }
}
#[cfg(test)]
impl Drop for HeldAction {
    fn drop(&mut self) {
        unsafe extern "C" { fn g_object_unref(object: Widget); }
        unsafe { g_object_unref(self.0); }
    }
}
#[cfg(test)]
unsafe fn await_action(mut current: impl FnMut() -> Widget) -> Widget {
    use std::time::{Duration, Instant};
    unsafe extern "C" { fn g_main_context_iteration(context: Widget, block: i32) -> i32; }
    let deadline = Instant::now() + Duration::from_secs(5);
    loop {
        let button = current();
        if !button.is_null() && gtk_widget_get_mapped(button) != 0 { return button; }
        assert!(Instant::now() < deadline, "no authenticated reader action published");
        if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn retained_reply_accessible_cannot_reply_to_another_recipient() {
    use super::{async_reader::AsyncReader, reader_back, Window};
    use crate::{reply::QuoteStyle, tests::Fixture, App};
    unsafe extern "C" { fn atk_object_get_name(object: Widget) -> *const c_char; }
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::retained_reply_accessible_cannot_reply_to_another_recipient"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"UPDATE message_parts SET header=CAST('From: A <a@example.invalid>' || char(13,10)
        || 'Reply-To: first@example.invalid' || char(13,10) AS BLOB) WHERE id=20;
        INSERT INTO messages VALUES(12,1,'Second subject',0,0,1000,21,NULL);
        INSERT INTO message_parts VALUES(21,21,-1,'text/plain',NULL,'8bit','utf-8',1,CAST('Second.' AS BLOB),0,
          CAST('From: B <b@example.invalid>' || char(13,10) || 'Reply-To: second@example.invalid' || char(13,10) AS BLOB),NULL)");
    let source = fixture.path();
    let bytes = std::fs::read(&source).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 640);
        let mut w = Box::new(Window::new(App::open(&source), root, AsyncReader::new(&source).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.details.connect(data);
        super::settings_choice::connect_quote(&w, data);
        w.async_reader.connect(data).unwrap();
        super::gtk::connect(w.column, c"size-allocate", super::allocated as *const (), data);
        w.present(root);
        assert!(w.open_row(0));
        let first = await_action(|| w.details.reply_button());
        let a = HeldAction::new(first);
        gtk_widget_grab_focus(first);
        w.details.update(&w.app.borrow());
        assert_eq!(gtk_window_get_focus(root), first);
        assert_eq!(gtk_widget_get_accessible(w.details.reply_button()), a.0);
        let label = smallthingz_native_ui::reader_actions::direct_reply::label(catalogs());
        assert_eq!(CStr::from_ptr(atk_object_get_name(a.0)).to_str().unwrap(), label);

        assert!(w.open_row(1));
        assert!(w.details.reply_button().is_null() && !a.invoke());
        let b = HeldAction::new(await_action(|| w.details.reply_button()));
        assert_ne!(a.0, b.0);
        assert_eq!(CStr::from_ptr(atk_object_get_name(b.0)).to_str().unwrap(), label);
        assert!(!a.invoke() && w.drafts.editor.borrow().is_none());
        let visit = w.app.borrow().drawn_reply_visit().unwrap();
        let row = gtk_list_box_get_selected_row(w.feed);
        super::service_ui::open_settings_without_service(&w);
        super::settings_choice::choose_quote(&w, Some(QuoteStyle::Prefix), QuoteStyle::Header);
        let pref = super::pane_prefs::PanePrefs::quote_key(&w.app.borrow()).unwrap();
        assert_eq!(w.prefs.effective_quote(&pref), (QuoteStyle::Header, None));
        let dir = std::path::PathBuf::from(std::env::var_os("XDG_CONFIG_HOME").unwrap()).join("app.smallthings.email");
        let lock = std::fs::File::open(dir).unwrap();
        crate::linux_platform::try_exclusive(&lock).unwrap();
        super::settings_choice::choose_quote(&w, Some(QuoteStyle::Header), QuoteStyle::Prefix);
        assert_eq!(w.prefs.effective_quote(&pref), (QuoteStyle::Header, None));
        assert!(CStr::from_ptr(gtk_label_get_text(w.status)).to_bytes().starts_with(b"Could not save presentation setting:"));
        assert_eq!(gtk_window_get_focus(root), w.inbox_settings.quoting.button);
        drop(lock);
        gtk_toggle_button_set_active(w.settings, 0);
        assert_eq!(w.app.borrow().drawn_reply_visit(), Some(visit));
        assert_eq!(gtk_list_box_get_selected_row(w.feed), row);
        assert!(!a.invoke() && w.drafts.editor.borrow().is_none());
        assert!(b.invoke());
        {
            let editors = w.drafts.editor.borrow();
            let editor = editors.as_ref().expect("fresh accessible Reply opens the existing editor");
            assert_editor_title(editor, crate::catalog::StockLabel::ReplyTitle);
            assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[0])), c"second@example.invalid");
            let session = editor.session.borrow();
            let fields = session.as_ref().unwrap().fields();
            assert_eq!(fields.subject, "Re: Second subject");
            assert!(fields.body.contains(crate::catalog::StockLabel::QuoteSeparator.label(catalogs())));
            assert!(fields.body.ends_with("\n\nSecond."));
            assert!(!fields.body.contains(">Second."));
        }
        w.drafts.close();
        assert_eq!(std::fs::read(&source).unwrap(), bytes);
        assert!(!crate::app_data_dir().unwrap().join("drafts/local.sqlite3").exists());
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { super::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn reader_reply_character_opens_the_rendered_message_as_an_unsaved_draft() {
    use super::{async_reader::AsyncReader, reader_back, Window};
    use crate::{tests::Fixture, App};
    use std::time::{Duration, Instant};
    unsafe extern "C" {
        fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        fn g_signal_emit_by_name(widget: Widget, name: *const c_char, ...);
    }
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::reader_reply_character_opens_the_rendered_message_as_an_unsaved_draft"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"UPDATE message_parts SET header=CAST('From: Source <source@example.invalid>' || char(13,10) ||
        'Reply-To: West <\"west,desk\"@example.invalid>, Other <other@example.invalid>, other@example.invalid' || char(13,10) ||
        'Cc: hidden-copy@example.invalid' || char(13,10) || 'Bcc: blind@example.invalid' || char(13,10) ||
        'Date: Tue, 8 Dec 2026 07:00:00 +0000' || char(13,10) ||
        'References: <root@thread>'||char(13,10)||'Message-ID: <original@gtk>' || char(13,10) AS BLOB);
        INSERT INTO messages VALUES(12,1,'Browsed only',0,0,1000,NULL,NULL);");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1200, 640);
        let profile = fixture.path();
        let mut window = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        reader_back::connect(root, data);
        window.async_reader.connect(data).unwrap();
        super::gtk::connect(window.column, c"size-allocate", super::allocated as *const (), data);
        window.present(root);
        assert!(window.open_row(0));
        let reply = || reader_back::emit_key(root, u32::from(b'r'), 0);
        gtk_widget_grab_focus(window.reader);
        reply();
        assert!(window.drafts.editor.borrow().is_none()); // No delivered reply offer yet.
        let await_reply = || {
            let deadline = Instant::now() + Duration::from_secs(5);
            while window.app.borrow().drawn_reply().is_none() {
                assert!(Instant::now() < deadline, "reader did not publish Reply");
                if g_main_context_iteration(ptr::null_mut(), 0) == 0 {
                    std::thread::sleep(Duration::from_millis(2));
                }
            }
        };
        await_reply();
        let browsed = gtk_list_box_get_row_at_index(window.feed, 1);
        gtk_widget_grab_focus(browsed);
        gtk_list_box_select_row(window.feed, browsed);
        reply();
        assert!(window.drafts.editor.borrow().is_none());
        gtk_widget_grab_focus(window.reader);
        reader_back::emit_key(root, u32::from(b'r'), 4);
        reader_back::emit_key(root, u32::from(b'R'), 0);
        g_signal_emit_by_name(window.reader, c"select-all".as_ptr(), 1i32);
        reply();
        assert!(window.drafts.editor.borrow().is_none());
        g_signal_emit_by_name(window.reader, c"select-all".as_ptr(), 0i32);
        reply();
        {
            let editors = window.drafts.editor.borrow();
            let editor = editors.as_ref().unwrap();
            assert_editor_title(editor, crate::catalog::StockLabel::ReplyTitle);
            assert_eq!(gtk_window_get_focus(editor.window), editor.inputs[4]);
            assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[0])), c"\"west,desk\"@example.invalid, other@example.invalid, other@example.invalid");
            for &input in &editor.inputs[1..=2] {
                assert_eq!(CStr::from_ptr(gtk_entry_get_text(input)), c"");
            }
            let session = editor.session.borrow();
            let session = session.as_ref().unwrap();
            assert!(session.key().is_none());
            // The received Reply-To routes the draft's To; it is not our outgoing Reply-To.
            assert!(session.fields().reply_to.is_empty());
            assert_eq!(gtk_widget_get_mapped(editor.inputs[REPLY_TO]), 0);
            assert_eq!(session.fields().subject, "Re: Fixture subject");
            assert_eq!(session.fields().in_reply_to.as_ref().unwrap().message_id(), "<original@gtk>");
            assert_eq!(session.fields().in_reply_to.as_ref().unwrap().references().as_deref(), Some("<root@thread> <original@gtk>"));
            let attribution = crate::reply_attribution::caption(catalogs(), "Source <source@example.invalid>", None).unwrap();
            let expected = format!("\n\n{attribution}\n>Fixture body.");
            assert_eq!(session.fields().body, expected);
            let mut body: *mut c_char = ptr::null_mut();
            g_object_get(editor.buffer, c"text".as_ptr(), &mut body, ptr::null::<c_char>());
            assert!(!body.is_null());
            let displayed = CStr::from_ptr(body).to_bytes() == expected.as_bytes();
            g_free(body.cast());
            assert!(displayed, "editor must show the original From, not the Reply-To or either timestamp");
            let mut caret = -1i32;
            g_object_get(editor.buffer, c"cursor-position".as_ptr(), &mut caret, ptr::null::<c_char>());
            assert_eq!(caret, 0);
        }
        assert_eq!(gtk_list_box_get_selected_row(window.feed), browsed);
        window.drafts.close();
        let wide = window.viewport.get().unwrap();
        window.viewport.set(Some(super::Viewport { width: 320, ..wide }));
        window.layout();
        gtk_widget_grab_focus(window.back);
        reply();
        assert!(window.drafts.editor.borrow().is_some());
        window.drafts.close();
        gtk_widget_grab_focus(window.back);
        assert_eq!(gtk_window_get_focus(root), window.back);
        fixture.exec(c"UPDATE messages SET subject='New header' WHERE id=10");
        reply();
        assert!(window.drafts.editor.borrow().is_none());
        // Follow the filed message through the real folder chooser. The stale
        // Inbox shortcut above must not be reused for the new reader visit.
        fixture.exec(c"UPDATE folders SET type='archive' WHERE id=2;
            UPDATE messages SET folder_id=2 WHERE id=10");
        window.refresh_loaded();
        let archive = window.app.borrow().folders.iter().position(|f| f.id == 2).unwrap();
        window.choose_folder(archive as i32, true);
        assert!(window.open_row(0));
        await_reply();
        gtk_widget_grab_focus(window.reader);
        reply();
        {
            let editors = window.drafts.editor.borrow();
            let editor = editors.as_ref().expect("filed Reply did not open Compose");
            let session = editor.session.borrow();
            let fields = session.as_ref().unwrap().fields();
            assert_eq!((&*fields.to, &*fields.subject), (r#""west,desk"@example.invalid, other@example.invalid, other@example.invalid"#, "Re: New header"));
            assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<original@gtk>");
        }
        window.drafts.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { super::g_source_remove(pending); }
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn compose_key_on_a_focused_inbox_row_opens_a_blank_draft() {
    use super::{async_reader::AsyncReader, reader_back, Window};
    use crate::{tests::Fixture, App};

    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::compose_key_on_a_focused_inbox_row_opens_a_blank_draft"), &fixture) { return; }
    fixture.populate();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&fixture.path()), root, AsyncReader::new(&fixture.path()).unwrap()));
        reader_back::connect(root, ptr::from_mut(&mut *window).cast());
        window.drafts.connect();
        window.present(root);
        let row = gtk_list_box_get_row_at_index(window.feed, 0);
        assert!(!row.is_null());
        gtk_list_box_select_row(window.feed, row);
        gtk_widget_grab_focus(row);
        reader_back::emit_key(root, u32::from(b'C'), 1);
        assert!(window.drafts.editor.borrow().is_none());
        reader_back::emit_key(root, u32::from(b'c'), 0);
        {
            let current = window.drafts.editor.borrow();
            let editor = current.as_ref().unwrap();
            assert_eq!(gtk_window_get_focus(editor.window), editor.inputs[0]);
            assert!(editor.session.borrow().as_ref().unwrap().fields().is_empty());
            assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[0])).to_bytes(), b"");
            assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[3])).to_bytes(), b"");
        }
        assert_eq!(gtk_list_box_get_selected_row(window.feed), row);
        window.drafts.close();
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn cancelling_a_draft_confirmation_keeps_the_editor_and_its_origin() {
    use super::reader_back::emit_key;
    use crate::tests::Fixture;
    use std::{cell::Ref, env, process::Command, time::{Duration, Instant}};
    unsafe extern "C" {
        fn gtk_accel_groups_activate(root: Widget, key: u32, mods: u32) -> i32;
        fn gtk_button_get_image(button: Widget) -> Widget;
        fn gtk_button_get_label(button: Widget) -> *const c_char;
        fn gtk_widget_get_tooltip_text(widget: Widget) -> *mut c_char;
        fn atk_object_get_name(object: Widget) -> *const c_char;
        fn gtk_window_mnemonic_activate(window: Widget, keyval: u32, modifiers: u32) -> i32;
        fn gtk_window_close(window: Widget);
        fn gtk_window_resize(window: Widget, width: i32, height: i32);
        fn gtk_widget_get_allocated_height(widget: Widget) -> i32;
        fn gtk_widget_translate_coordinates(from: Widget, to: Widget, x: i32, y: i32, dx: *mut i32, dy: *mut i32) -> i32;
        fn gtk_scrolled_window_get_vadjustment(widget: Widget) -> Widget;
        fn gtk_adjustment_get_value(adjustment: Widget) -> f64;
        fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
        fn atk_action_do_action(action: Widget, index: i32) -> i32;
        fn atk_component_grab_focus(component: Widget) -> i32;
        fn atk_editable_text_set_text_contents(edit: Widget, contents: *const c_char);
    }
    fn wait_for(ready: impl Fn() -> bool) {
        let deadline = Instant::now() + Duration::from_secs(5);
        while !ready() {
            assert!(Instant::now() < deadline, "draft editor did not finish its transition");
            if unsafe { g_main_context_iteration(ptr::null_mut(), 0) } == 0 {
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    }
    unsafe fn assert_in_view(editor: &Editor, focused: Widget) {
        assert_eq!(gtk_window_get_focus(editor.window), focused);
        let (mut x, mut y) = (0, 0);
        assert_ne!(gtk_widget_translate_coordinates(focused, editor.window, 0, 0, &mut x, &mut y), 0);
        assert!(y >= 0 && y + gtk_widget_get_allocated_height(focused) <= gtk_widget_get_allocated_height(editor.window),
            "focused control is outside the compact editor");
    }
    fn current(host: &Controls) -> Ref<'_, Editor> {
        Ref::map(host.editor.borrow(), |e| e.as_deref().unwrap())
    }
    unsafe fn reopen(host: &Controls) {
        gtk_button_clicked(host.compose);
        let e = current(host);
        gtk_button_clicked(e.browse);
        wait_for(|| e.screen.get() == Page::Choose);
        gtk_button_clicked(e.open);
        wait_for(|| e.screen.get() == Page::Edit);
    }
    unsafe fn assert_recipients(e: &Editor, cc: bool, bcc: bool) {
        for (control, visible) in [(e.inputs[1], cc), (e.inputs[2], bcc), (e.more_recipients, !cc || !bcc)] {
            assert_eq!(gtk_widget_get_mapped(control) != 0, visible);
            assert_eq!(gtk_widget_is_sensitive(control) != 0, visible);
        }
    }
    unsafe extern "C" fn consume_key(_: Widget, _: Widget, data: Widget) -> i32 {
        i32::from((&*data.cast::<Cell<bool>>()).get())
    }

    const CHILD: &str = "SMALLTHINGS_DRAFT_CONFIRMATION_TEST_CHILD";
    let fixture = Fixture::new();
    if env::var_os(CHILD).is_none() {
        let module = module_path!().split_once("::").unwrap().1;
        let name = format!("{module}::cancelling_a_draft_confirmation_keeps_the_editor_and_its_origin");
        assert!(Command::new(env::current_exe().unwrap()).args(["--exact", "--ignored", &name])
            .env(CHILD, "1").env("XDG_DATA_HOME", fixture.path().with_file_name("data"))
            .env("XDG_CONFIG_HOME", fixture.path().with_file_name("config"))
            .env("XDG_CACHE_HOME", fixture.path().with_file_name("cache"))
            .env("DBUS_SESSION_BUS_ADDRESS", "unix:path=/dev/null")
            .env("GSETTINGS_BACKEND", "memory").env("NO_AT_BRIDGE", "1").status().unwrap().success());
        return;
    }
    fixture.populate();
    let profile = fixture.path();
    let before = std::fs::read(&profile).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        check_resumed_body_caret(&fixture.path().with_file_name("resume-check.db"));
        chooser_late_edits::check(&fixture.path().with_file_name("late-edits.db"));
        let root = gtk_window_new(0);
        let bar = gtk_box_new(0, 0);
        gtk_container_add(root, bar);
        let app = std::rc::Rc::new(RefCell::new(crate::App::open(&profile)));
        let host = Controls::new(root, bar, std::rc::Rc::downgrade(&app));
        host.connect();
        host.bind_feed(true);
        gtk_widget_show_all(root);
        assert_eq!(gtk_accel_groups_activate(root, u32::from(b'n'), 0), 0);
        assert_ne!(gtk_accel_groups_activate(root, u32::from(b'n'), 4), 0);
        let e = current(&host);
        let to = c"\"West, team\" <one@example.invalid>, two@example.invalid";
        assert_recipients(&e, false, false);
        let disclosure = e.reply_to_disclosure;
        let field = e.inputs[REPLY_TO];
        let action = gtk_widget_get_accessible(disclosure);
        let reply_ax = gtk_widget_get_accessible(field);
        let caption = crate::catalog::StockLabel::ComposerReplyTo.label(catalogs());
        assert_eq!(CStr::from_ptr(atk_object_get_name(action)).to_str().unwrap(), caption);
        assert_eq!(CStr::from_ptr(atk_object_get_name(reply_ax)).to_str().unwrap(), caption);
        assert_eq!(gtk_widget_get_mapped(field), 0);
        atk_editable_text_set_text_contents(reply_ax, c"hidden@invalid".as_ptr());
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(field)), c"");
        assert_ne!(atk_action_do_action(action, 0), 0);
        wait_for(|| gtk_window_get_focus(e.window) == field);
        gtk_widget_grab_focus(e.inputs[3]);
        assert_eq!(gtk_widget_get_mapped(field), 0); // blank deliberate transition
        assert_ne!(atk_action_do_action(action, 0), 0);
        wait_for(|| gtk_window_get_focus(e.window) == field);
        let partial_reply = c"Équipe <unfinished@";
        gtk_entry_set_text(field, partial_reply.as_ptr());
        gtk_expander_set_expanded(disclosure, 0);
        assert_ne!(gtk_expander_get_expanded(disclosure), 0);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(field)), partial_reply);
        let more = e.more_recipients;
        assert!(!gtk_button_get_image(more).is_null());
        let visible_label = gtk_button_get_label(more);
        assert!(visible_label.is_null() || *visible_label == 0);
        let accessible = atk_object_get_name(gtk_widget_get_accessible(more));
        assert!(!accessible.is_null());
        assert_eq!(CStr::from_ptr(accessible), label(L::ToggleCcBcc));
        let tip = gtk_widget_get_tooltip_text(more);
        assert!(!tip.is_null());
        assert_eq!(CStr::from_ptr(tip), label(L::ToggleCcBcc));
        g_free(tip.cast());
        assert_ne!(gtk_window_mnemonic_activate(e.window, u32::from(b'o'), 8), 0); // GDK_MOD1_MASK
        wait_for(|| gtk_window_get_focus(e.window) == e.inputs[1]);
        assert_recipients(&e, true, true);
        assert_eq!(gtk_window_get_focus(e.window), e.inputs[1]);
        gtk_entry_set_text(e.inputs[1], c"pending@".as_ptr());
        gtk_widget_grab_focus(e.inputs[2]);
        assert_recipients(&e, true, true);
        gtk_widget_grab_focus(e.inputs[3]);
        assert_recipients(&e, true, false);
        let hidden_bcc = gtk_widget_get_accessible(e.inputs[2]);
        atk_component_grab_focus(hidden_bcc);
        atk_editable_text_set_text_contents(hidden_bcc, c"unseen@example.invalid".as_ptr());
        assert_eq!(gtk_window_get_focus(e.window), e.inputs[3]);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[2])), c"");
        gtk_entry_set_text(e.inputs[0], to.as_ptr());
        gtk_entry_set_text(e.inputs[3], c"Unsent fixture".as_ptr());
        gtk_button_clicked(e.discard);
        assert_eq!(gtk_window_get_focus(e.window), e.keep);
        let consumed = Cell::new(true);
        connect(e.keep, c"key-press-event", consume_key as *const (), ptr::from_ref(&consumed).cast_mut().cast());
        emit_key(e.window, 0xff1b, 0);
        assert!(e.screen.get() == Page::Confirm);
        consumed.set(false);
        emit_key(e.window, 0xff1b, 4); // Ctrl+Escape
        assert!(e.screen.get() == Page::Confirm);
        emit_key(e.window, 0xff1b, 0);
        assert!(e.screen.get() == Page::Edit);
        assert_eq!(gtk_window_get_focus(e.window), e.discard);
        gtk_button_clicked(e.discard);
        gtk_button_clicked(e.keep);
        assert_eq!(gtk_window_get_focus(e.window), e.discard);
        assert_recipients(&e, true, false);
        gtk_button_clicked(e.discard);
        gtk_window_close(e.window);
        wait_for(|| e.screen.get() == Page::Edit);
        assert_eq!(gtk_window_get_focus(e.window), e.discard);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[3])), c"Unsent fixture");
        gtk_button_clicked(e.save);
        wait_for(|| !e.alive.load(Ordering::Acquire));
        drop(e);

        let db = Drafts::open(&profile).unwrap();
        let rows = db.list().unwrap();
        assert_eq!(rows.len(), 1);
        assert!(!rows[0].autosaved);
        let id = rows[0].key.id;
        reopen(&host);
        let e = current(&host);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[0])), to);
        assert_ne!(gtk_widget_get_mapped(e.inputs[REPLY_TO]), 0);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[REPLY_TO])), partial_reply);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[1])), c"pending@");
        assert_recipients(&e, true, false);
        assert_eq!(gtk_window_get_focus(e.window), e.inputs[4]);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[3])), c"Unsent fixture");
        gtk_button_clicked(e.more_recipients);
        assert_eq!(gtk_window_get_focus(e.window), e.inputs[2]);
        gtk_entry_set_text(e.inputs[1], c"".as_ptr());
        gtk_entry_set_text(e.inputs[2], c"unfinished <bcc@".as_ptr());
        gtk_widget_grab_focus(e.inputs[4]);
        assert_recipients(&e, false, true);
        gtk_entry_set_text(e.inputs[3], c"Window checkpoint".as_ptr());
        gtk_window_close(e.window);
        wait_for(|| !e.alive.load(Ordering::Acquire));
        drop(e);
        let mut other = db.resume(id).unwrap();
        assert!(other.was_autosaved());
        assert_eq!(other.fields().subject, "Window checkpoint");
        assert_eq!(other.fields().reply_to, partial_reply.to_str().unwrap());
        assert_eq!(other.fields().cc, "");
        assert_eq!(other.fields().bcc, "unfinished <bcc@");

        reopen(&host);
        let e = current(&host);
        assert_recipients(&e, false, true);
        gtk_window_resize(e.window, 400, 260);
        wait_for(|| gtk_widget_get_allocated_height(e.window) <= 260);
        let body_buffer = gtk_text_view_get_buffer(e.inputs[4]);
        other.set(Field::Subject, "Separately saved".into());
        db.persist(&mut other, SaveKind::Explicit).unwrap();
        gtk_entry_set_text(e.inputs[3], c"Unsaved conflict".as_ptr());
        gtk_button_clicked(e.save);
        wait_for(|| e.failed.get() == Some(Op::Save));
        gtk_button_clicked(e.abandon);
        assert_in_view(&e, e.keep);
        emit_key(e.window, 0xff1b, 0);
        assert_in_view(&e, e.abandon);
        let adjustment = gtk_scrolled_window_get_vadjustment(gtk_bin_get_child(e.window));
        assert!(gtk_adjustment_get_value(adjustment) > 0.);
        assert_eq!(gtk_text_view_get_buffer(e.inputs[4]), body_buffer);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[REPLY_TO])), partial_reply);
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(e.inputs[3])), c"Unsaved conflict");
        gtk_button_clicked(e.abandon);
        gtk_button_clicked(e.yes);
        assert!(!e.alive.load(Ordering::Acquire));
        assert_eq!(db.resume(id).unwrap().fields().subject, "Separately saved");
        drop(e);

        reopen(&host);
        let e = current(&host);
        gtk_button_clicked(e.discard);
        gtk_button_clicked(e.yes);
        emit_key(e.window, 0xff1b, 0);
        assert!(e.screen.get() == Page::Confirm && e.session.borrow().is_none());
        wait_for(|| !e.alive.load(Ordering::Acquire));
        assert!(db.list().unwrap().is_empty());
        drop(e);
        gtk_widget_destroy(root);
    }
    assert_eq!(std::fs::read(&profile).unwrap(), before);
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn mailto_launch_binds_one_unsent_editor_with_visible_copy_recipients() {
    use super::{async_reader::AsyncReader, reader_back, Window};
    use crate::{arguments, tests::Fixture, Action, App};

    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::mailto_launch_binds_one_unsent_editor_with_visible_copy_recipients"), &fixture) { return; }
    let uri = "mailto:one+tag@example.invalid?cc=c@example.invalid&bcc=b@example.invalid&subject=Re%3A%20fixture&body=line1%0D%0Aline2&in-reply-to=%3Ca.b.c%40domain%3E";
    let (_, Action::Compose(fields)) = arguments([uri.into()].into_iter()).unwrap() else { panic!("expected compose") };
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let profile = fixture.path();
        let window = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        window.drafts.connect();
        window.present_launch(root, Some(DraftSession::unsaved(fields)));
        {
            let editor = window.drafts.editor.borrow();
            let editor = editor.as_ref().unwrap();
            assert_ne!(gtk_widget_get_mapped(editor.window), 0);
            assert_editor_title(editor, crate::catalog::StockLabel::ComposeTitle);
            for (idx, value) in ["one+tag@example.invalid", "c@example.invalid", "b@example.invalid", "Re: fixture"].into_iter().enumerate() {
                assert_ne!(gtk_widget_get_mapped(editor.inputs[idx]), 0);
                assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[idx])).to_bytes(), value.as_bytes());
            }
            let session = editor.session.borrow();
            let session = session.as_ref().unwrap();
            assert_eq!(session.fields().body, "line1\nline2");
            assert_eq!(session.fields().in_reply_to.as_ref().unwrap().message_id(), "<a.b.c@domain>");
            assert_eq!(gtk_window_get_focus(editor.window), editor.inputs[4]);
            assert!(!session.is_dirty() && session.key().is_none());
        }
        window.drafts.close();
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
pub(super) unsafe fn mounted_sender_fixture(fixture: &crate::tests::Fixture) -> (Widget, Box<super::Window>) {
    use super::{async_reader::AsyncReader, Window};
    use crate::App;
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        UPDATE messages SET sender_list='first@example.invalid;'||char(1)||'First' WHERE id=10;
        UPDATE message_parts SET header=CAST('From: First <first@example.invalid>'||char(13,10)||
            'Reply-To: other@example.invalid'||char(13,10)||'Message-ID: <thread@example.invalid>'||char(13,10) AS BLOB);
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,sender_list) VALUES(12,1,'Next',0,0,1000,'next@example.invalid')");
    assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
    let profile = fixture.path();
    let root = gtk_window_new(0);
    gtk_window_set_default_size(root, 1200, 640);
    let mut window = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
    let data = ptr::from_mut(&mut *window).cast();
    window.details.connect(data);
    window.present(root);
    assert!(window.open_row(0));
    (root, window)
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn sender_context_menu_opens_a_new_draft_to_from_and_retires_stale_items() {
    use super::reader_back;
    use crate::{draft::DraftFields, tests::Fixture};
    unsafe extern "C" {
        fn gtk_menu_button_get_popup(button: Widget) -> Widget;
        fn gtk_menu_shell_select_first(menu: Widget, sensitive: i32);
        fn gtk_menu_shell_get_selected_item(menu: Widget) -> Widget;
        fn gtk_menu_shell_activate_item(menu: Widget, item: Widget, hide: i32);
        fn g_signal_handler_disconnect(object: Widget, handler: std::ffi::c_ulong);
        fn gtk_menu_item_activate(item: Widget);
        fn gtk_menu_item_get_label(item: Widget) -> *const c_char;
        fn gtk_image_menu_item_get_image(item: Widget) -> Widget;
        fn atk_object_get_name(object: Widget) -> *const c_char;
        fn g_object_ref(object: Widget) -> Widget;
        fn g_signal_emit_by_name(widget: Widget, signal: *const c_char, ...);
    }
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::sender_context_menu_opens_a_new_draft_to_from_and_retires_stale_items"), &fixture) { return; }
    unsafe {
        let (root, window) = mounted_sender_fixture(&fixture);
        let button = window.details.sender_button();
        gtk_widget_grab_focus(button);
        assert_eq!(gtk_window_get_focus(root), button);
        assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(button))), c"First, first@example.invalid");
        let menu = gtk_menu_button_get_popup(button);
        let open = |context_key: bool| {
            if context_key {
                let mut handled = 0i32;
                g_signal_emit_by_name(button, c"popup-menu".as_ptr(), &mut handled);
                assert_ne!(handled, 0); // Menu key / Shift+F10 signal.
            } else {
                gtk_button_clicked(button);
            }
            assert_ne!(gtk_widget_get_mapped(menu), 0);
            gtk_menu_shell_select_first(menu, 1);
            let item = gtk_menu_shell_get_selected_item(menu);
            assert!(!item.is_null());
            let caption = crate::catalog::StockLabel::ComposeMessageTo.label(catalogs()).as_bytes();
            assert_eq!(CStr::from_ptr(gtk_menu_item_get_label(item)).to_bytes(), caption);
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(item))).to_bytes(), caption);
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(window.drafts.compose))), compose_caption());
            assert_ne!(gtk_widget_get_mapped(gtk_image_menu_item_get_image(item)), 0);
            item
        };
        // GTK uses the same native menu-shell activation for Return.
        let interrupted = open(true);
        let dialog = gtk_window_new(0);
        gtk_window_set_transient_for(dialog, root);
        gtk_window_set_modal(dialog, 1);
        unsafe extern "C" fn reveal(_: Widget, dialog: Widget) { gtk_widget_show_all(dialog); }
        let handler = g_signal_connect_data(menu, c"deactivate".as_ptr(),
            std::mem::transmute::<*const (), unsafe extern "C" fn()>(reveal as *const ()), dialog, None, 0);
        gtk_menu_shell_activate_item(menu, interrupted, 1);
        assert_ne!(gtk_widget_get_mapped(dialog), 0);
        assert!(window.drafts.editor.borrow().is_none());
        g_signal_handler_disconnect(menu, handler);
        gtk_widget_destroy(dialog);
        gtk_widget_grab_focus(button);
        let first = open(true);
        gtk_menu_shell_activate_item(menu, first, 1);
        {
            let editors = window.drafts.editor.borrow();
            let editor = editors.as_ref().unwrap();
            assert_eq!(CStr::from_ptr(gtk_entry_get_text(editor.inputs[0])), c"first@example.invalid");
            let session = editor.session.borrow();
            let session = session.as_ref().unwrap();
            assert!(session.key().is_none() && !session.is_dirty());
            assert_eq!(session.fields(), &DraftFields { to: "first@example.invalid".into(), ..Default::default() });
        }
        window.drafts.close();
        let retired = g_object_ref(open(false));
        assert!(window.open_row(1));
        assert_eq!(gtk_widget_get_mapped(menu), 0);
        gtk_menu_item_activate(retired);
        g_object_unref(retired);
        assert!(window.drafts.editor.borrow().is_none());
        assert!(window.open_row(0));
        let stale = open(true);
        fixture.exec(c"UPDATE messages SET subject='Changed' WHERE id=10");
        gtk_menu_shell_activate_item(menu, stale, 1);
        assert!(window.drafts.editor.borrow().is_none());
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { super::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires private Xvfb: GDK_BACKEND=x11 and MAIL_GTK_CLIPBOARD_TEST_DISPLAY=$DISPLAY"]
fn selected_sender_copy_writes_only_the_private_clipboard_and_never_opens_an_editor() {
    use super::reader_back;
    use crate::{catalog::sender_copy_label, reader_envelope::SenderCopy, tests::Fixture};
    unsafe extern "C" {
        fn gtk_menu_button_get_popup(button: Widget) -> Widget;
        fn gtk_menu_shell_cancel(menu: Widget);
        fn gtk_menu_shell_activate_item(menu: Widget, item: Widget, hide: i32);
        fn gtk_menu_item_activate(item: Widget);
        fn gtk_widget_get_display(widget: Widget) -> Widget;
        fn gdk_display_get_name(display: Widget) -> *const c_char;
        fn gtk_widget_get_clipboard(widget: Widget, selection: Widget) -> Widget;
        fn gdk_atom_intern_static_string(name: *const c_char) -> Widget;
        fn gtk_clipboard_set_text(clipboard: Widget, text: *const c_char, len: i32);
        fn gtk_clipboard_wait_for_text(clipboard: Widget) -> *mut c_char;
        fn atk_object_get_name(object: Widget) -> *const c_char;
        fn g_object_ref(object: Widget) -> Widget;
    }
    unsafe extern "C" fn collect(item: Widget, data: Widget) {
        (*data.cast::<Vec<Widget>>()).push(item);
    }
    unsafe fn check(clipboard: Widget, expected: &CStr) {
        let value = gtk_clipboard_wait_for_text(clipboard);
        assert!(!value.is_null());
        let matches = CStr::from_ptr(value) == expected;
        g_free(value.cast());
        assert!(matches, "unexpected fixture clipboard text");
    }

    let fixture = Fixture::new();
    let display = std::env::var_os("DISPLAY").expect("requires a private Xvfb display");
    assert_eq!(std::env::var("GDK_BACKEND").as_deref(), Ok("x11"));
    assert_eq!(std::env::var_os("MAIL_GTK_CLIPBOARD_TEST_DISPLAY").as_ref(), Some(&display));
    if !reader_back::private_child(concat!(module_path!(), "::selected_sender_copy_writes_only_the_private_clipboard_and_never_opens_an_editor"), &fixture) { return; }
    unsafe {
        let (root, window) = mounted_sender_fixture(&fixture);
        let key = window.app.borrow().reader_header_key();
        let button = window.details.sender_button();
        let menu = gtk_menu_button_get_popup(button);
        let chosen_display = CStr::from_ptr(gdk_display_get_name(gtk_widget_get_display(button)));
        assert_eq!(chosen_display.to_bytes(), display.as_encoded_bytes());
        let clipboard = gtk_widget_get_clipboard(button, gdk_atom_intern_static_string(c"CLIPBOARD".as_ptr()));
        let primary = gtk_widget_get_clipboard(button, gdk_atom_intern_static_string(c"PRIMARY".as_ptr()));
        gtk_clipboard_set_text(clipboard, c"fixture sentinel".as_ptr(), -1);
        gtk_clipboard_set_text(primary, c"private primary".as_ptr(), -1);
        let open = || {
            gtk_button_clicked(button);
            assert_ne!(gtk_widget_get_mapped(menu), 0);
            let mut items: Vec<Widget> = Vec::new();
            gtk_container_foreach(menu, collect, ptr::from_mut(&mut items).cast());
            items
        };
        let cancelled = g_object_ref(open()[1]);
        gtk_menu_shell_cancel(menu);
        assert_eq!(gtk_widget_get_mapped(menu), 0);
        gtk_menu_item_activate(cancelled);
        check(clipboard, c"fixture sentinel");
        for (index, action, text) in [
            (1, SenderCopy::Address, c"first@example.invalid"),
            (2, SenderCopy::NameAndAddress, c"First <first@example.invalid>"),
        ] {
            let items = open();
            assert_eq!(items.len(), 3);
            if index == 1 {
                gtk_menu_item_activate(cancelled); // Even after reopening on the same row.
                check(clipboard, c"fixture sentinel");
            }
            let name = CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(items[index])));
            assert_eq!(name.to_bytes(), sender_copy_label(action, catalogs()).as_bytes());
            gtk_menu_shell_activate_item(menu, items[index], 1);
            check(clipboard, text);
            check(primary, c"private primary");
            assert_eq!(window.app.borrow().reader_header_key(), key);
            assert!(window.drafts.editor.borrow().is_none());
        }
        g_object_unref(cancelled);
        let retired = g_object_ref(open()[2]);
        assert!(window.open_row(1));
        gtk_menu_item_activate(retired);
        g_object_unref(retired);
        check(clipboard, c"First <first@example.invalid>");
        let bare = open();
        assert_eq!(bare.len(), 2); // A localized From heading isn't a personal name.
        fixture.exec(c"UPDATE messages SET subject='Newer publication' WHERE id=12");
        gtk_menu_shell_activate_item(menu, bare[1], 1);
        check(clipboard, c"First <first@example.invalid>");
        assert!(window.drafts.editor.borrow().is_none());
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { super::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

#[cfg(test)]
mod chooser_late_edits;
#[cfg(test)]
mod compose_feed_tests;

#[cfg(test)]
mod forward_tests;

#[cfg(test)]
mod reader_mailto_tests;
