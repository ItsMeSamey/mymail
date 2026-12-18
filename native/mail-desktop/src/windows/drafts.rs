//! Owned modal dialogs for local, unsent drafts. Call outside the main View borrow.
mod disclosure;
#[cfg(test)]
mod failed_close_tests;
use super::{api::*, locale::{self, mnemonic}, theme::Theme};
use crate::catalog::StockLabel;
use crate::draft::{DraftSession, DraftSummary, DraftTarget, Drafts, Field, SaveKind};
use smallthingz_native_ui::{composer::RecipientEvent, mail::draft_labels::DraftLabel as L};
use std::{
    cell::{Cell, RefCell},
    ptr,
};

type Result<T> = std::result::Result<T, String>;

const INIT: u32 = 0x110; // WM_INITDIALOG
const OK: usize = 1;
const CANCEL: usize = 2;
const LIST: i32 = 100;
const NEW: usize = 101;
const OUTBOX: usize = 102;
const TO: i32 = 200;
const MORE: usize = 210;
const STATUS: i32 = 215;
const DISCARD: usize = 216;
const WS_DISABLED: u32 = 0x0800_0000;
const REPLY_TO: i32 = 205;
const REPLY_LABEL: i32 = 218;
const REPLY_MORE: usize = 219;
const RECEIPT: u32 = 220;
const FIELDS: [Field; 6] = [Field::To, Field::Cc, Field::Bcc, Field::Subject, Field::Body, Field::ReplyTo];

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxParamW(
        instance: isize,
        template: *const u16,
        owner: Hwnd,
        proc: WndProc,
        param: isize,
    ) -> isize;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn EnableWindow(window: Hwnd, enabled: i32) -> i32;
    fn GetSubMenu(menu: isize, position: i32) -> isize;
    fn MapDialogRect(dialog: Hwnd, rect: *mut Rect) -> i32;
}

// One ordered display-language snapshot for the complete native editor chrome.
#[derive(Clone, Copy)]
struct Labels {
    draft: [&'static str; L::ALL.len()],
    editor_title: &'static str,
    reply_to: &'static str,
    receipt: &'static str,
    expand: &'static str,
    rtl: bool,
}

impl Labels {
    fn current(title: StockLabel) -> Self {
        let ids = locale::preferred_ids();
        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
        Self::resolve(title, &ids)
    }

    fn resolve(title: StockLabel, ids: &[&str]) -> Self {
        Self { draft: L::ALL.map(|key| key.label(ids)), editor_title: title.label(ids),
            receipt: StockLabel::ReadReceipt.label(ids), reply_to: StockLabel::ComposerReplyTo.label(ids), expand: StockLabel::ExpandReplyTo.label(ids),
            rtl: super::prefs::rtl() }
    }

    fn get(&self, key: L) -> &'static str {
        self.draft[key.index()]
    }

    unsafe fn controls(&self, w: Hwnd, title: &str, items: &[(i32, L, char)]) {
        SetWindowTextW(w, wide(title).as_ptr());
        for &(id, key, shortcut) in items {
            caption(w, id, &mnemonic(self.get(key), shortcut));
        }
    }

    unsafe fn prompt(&self, w: Hwnd, message: L, title: L, flags: u32) -> i32 {
        MessageBoxW(w, wide(self.get(message)).as_ptr(), wide(self.get(title)).as_ptr(), flags)
    }
}

const CHOOSER: &[(i32, L, char)] = &[
    (104, L::ChooseDraft, 'd'),
    (NEW as i32, L::NewDraft, 'n'),
    (OK as i32, L::Resume, 'r'),
    (CANCEL as i32, L::Close, 'c'),
];
const EDITOR: &[(i32, L, char)] = &[
    (217, L::To, 't'),
    (MORE as i32, L::ToggleCcBcc, 'o'),
    (211, L::Cc, 'c'),
    (212, L::Bcc, 'b'),
    (213, L::Subject, 's'),
    (214, L::Message, 'm'),
    (DISCARD as i32, L::DiscardDraft, 'd'),
    (OK as i32, L::SaveAndClose, 'a'),
    (CANCEL as i32, L::Close, 'l'),
];

fn modal<T>(owner: Hwnd, id: u16, proc: WndProc, state: &T) -> Option<isize> {
    // DialogBoxParamW is synchronous. The callbacks only borrow this state,
    // which remains on the calling thread until all dialog children retire.
    let result = unsafe {
        DialogBoxParamW(
            GetModuleHandleW(ptr::null()),
            id as usize as _,
            owner,
            proc,
            state as *const T as isize,
        )
    };
    (result > 0).then_some(result)
}

unsafe fn state<'a, T>(w: Hwnd, msg: u32, param: isize) -> Option<&'a T> {
    if msg == INIT {
        SetWindowLongPtrW(w, GWLP_USERDATA, param);
    }
    (GetWindowLongPtrW(w, GWLP_USERDATA) as *const T).as_ref()
}

unsafe fn paint(w: Hwnd, msg: u32, wp: usize, colors: &Cell<Theme>) -> Option<isize> {
    if msg == INIT || Theme::is_change_message(msg) {
        if msg != INIT {
            colors.set(Theme::read());
        }
        colors.get().apply_title_bar(w);
        InvalidateRect(w, ptr::null(), 1);
    }
    super::dialog_brush(msg, wp, colors)
}

pub(super) fn compose(owner: Hwnd, profile: &DraftTarget, seed: Option<DraftSession>) -> Result<()> {
    let session = seed.unwrap_or_else(DraftSession::new);
    let labels = Labels::current(session.title());
    let store = profile.open().map_err(|_| labels.get(L::OpenFailed))?;
    editor(owner, &store, session, labels)
}

pub(super) fn drafts(owner: Hwnd, profile: &DraftTarget) -> Result<()> {
    let labels = Labels::current(StockLabel::ComposeTitle);
    let failed = labels.get(L::OpenFailed);
    let store = profile.open().map_err(|_| failed)?;
    let session = loop {
        let chooser = Chooser {
            labels: &labels,
            rows: store.list().map_err(|_| failed)?,
            colors: Cell::new(Theme::read()),
        };
        let result = modal(owner, 4100, choose, &chooser).ok_or(failed)?;
        match result {
            1 => return Ok(()),
            2 => break DraftSession::new(),
            3 => return Err(failed.into()),
            i => {
                let row = chooser.rows.get(((i - 4) / 2) as usize).ok_or(failed)?;
                if i & 1 == 0 { break store.resume_selection(row.key).map_err(|_| failed)?; }
                let action = row.queue.action(row.key).ok_or(failed)?;
                let prompt = format!("{}\n\n{}", action.prompt(), row.picker_title(120, labels.get(L::NoSubject)));
                // Native Yes/No, default No; no mutable dialog state across modal reentry.
                if unsafe { MessageBoxW(owner, wide(&prompt).as_ptr(), wide(action.label()).as_ptr(), 0x124) } == 6 {
                    store.offline_queue(action, true).map_err(|_| failed)?;
                }
            }
        }
    };
    let labels = Labels::current(session.title());
    editor(owner, &store, session, labels)
}

struct Chooser<'a> {
    labels: &'a Labels,
    rows: Vec<DraftSummary>,
    colors: Cell<Theme>,
}

unsafe fn chooser_actions(w: Hwnd, row: Option<&DraftSummary>) {
    let action = row.and_then(|r| r.queue.action(r.key));
    let name = action.map_or("Queue offline", |a| a.label());
    let named = caption(w, OUTBOX as i32, &mnemonic(name, 'q'));
    EnableWindow(GetDlgItem(w, OUTBOX as i32), i32::from(named && action.is_some()));
    EnableWindow(GetDlgItem(w, OK as i32), i32::from(row.is_some_and(|r| r.queue.editable())));
}

unsafe extern "system" fn choose(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    let Some(s) = state::<Chooser<'_>>(w, msg, lp) else { return 0 };
    if let Some(result) = paint(w, msg, wp, &s.colors) {
        return result;
    }
    let id = wp & 0xffff;
    match msg {
        INIT => {
            s.labels.controls(w, s.labels.get(L::LocalDrafts), CHOOSER);
            let list = GetDlgItem(w, LIST);
            for row in &s.rows {
                // Do not disclose Bcc or body in the list. A listbox item is
                // also its native accessibility name, not a custom-painted row.
                let mut label = row.picker_title(120, s.labels.get(L::NoSubject));
                if row.autosaved {
                    label.push_str(" — ");
                    label.push_str(s.labels.get(L::Autosaved));
                }
                if SendMessageW(list, LB_ADDSTRING, 0, wide(&label).as_ptr() as isize) < 0 {
                    EndDialog(w, 3);
                    return 1;
                }
            }
            if s.rows.is_empty() {
                caption(w, 104, s.labels.get(L::NoLocalDrafts));
                chooser_actions(w, None);
                SetFocus(GetDlgItem(w, NEW as i32));
                return 0;
            }
            SendMessageW(list, LB_SETCURSEL, 0, 0);
            chooser_actions(w, s.rows.first());
        }
        WM_CLOSE => {
            EndDialog(w, 1);
        }
        WM_COMMAND if id == CANCEL => {
            EndDialog(w, 1);
        }
        WM_COMMAND if id == NEW => {
            EndDialog(w, 2);
        }
        WM_COMMAND if id == LIST as usize && wp >> 16 == 1 => {
            let index = SendMessageW(GetDlgItem(w, LIST), LB_GETCURSEL, 0, 0);
            chooser_actions(w, s.rows.get(index as usize));
        }
        WM_COMMAND if id == OK || id == OUTBOX || (id == LIST as usize && wp >> 16 == 2) => {
            let i = SendMessageW(GetDlgItem(w, LIST), LB_GETCURSEL, 0, 0);
            if let Some(row) = s.rows.get(i as usize) {
                let queue = id == OUTBOX;
                if (queue && row.queue.action(row.key).is_none()) || (!queue && !row.queue.editable()) {
                    return 1;
                }
                if let Some(result) = i.checked_mul(2).and_then(|v| v.checked_add(if queue { 5 } else { 4 })) {
                    EndDialog(w, result);
                }
            }
        }
        _ => return 0,
    }
    1
}

struct Edit<'a> {
    labels: Cell<Labels>,
    status: Cell<Option<L>>,
    store: &'a Drafts,
    receipt_menu: Cell<isize>,
    session: RefCell<DraftSession>,
    colors: Cell<Theme>,
    changed: Cell<u8>,
    busy: Cell<bool>,
}

impl Edit<'_> {
    unsafe fn withdraw_receipt(&self, w: Hwnd, menu: isize) {
        self.receipt_menu.set(0); // Queued/synthetic commands lose authority before native calls.
        let bar = GetMenu(w);
        if menu != 0 && GetSubMenu(bar, 0) == menu {
            // This resource contains only the receipt popup. DeleteMenu retires its
            // submenu; the dialog manager still owns the bar. Don't close the editor.
            if DeleteMenu(bar, 0, 0x400) == 0 { // MF_BYPOSITION
                if DeleteMenu(menu, RECEIPT, 0) == 0 { EnableMenuItem(menu, RECEIPT, 3); }
                EnableMenuItem(bar, 0, 0x403);
            }
            super::view::DrawMenuBar(w);
        }
    }

    unsafe fn bind_receipt(&self, w: Hwnd, labels: Labels) {
        self.receipt_menu.set(0);
        let bar = GetMenu(w);
        let menu = GetSubMenu(bar, 0);
        if menu == 0 { return; }
        let mirror = labels.rtl != (GetWindowLongPtrW(w, -20) as u32 & 0x0040_0000 != 0);
        let order = if mirror { 0x2000 } else { 0 }; // MFT_RIGHTORDER
        let checked = self.session.borrow().fields().request_read_receipt;
        if super::view::menu_text_kind(bar, 0, 1, &mnemonic(labels.get(L::Message), 'g'),
                Some(if mirror { order | 0x4000 } else { 0 })) // MFT_RIGHTJUSTIFY
            && super::view::menu_text_kind(menu, RECEIPT, 0, &mnemonic(labels.receipt, 'r'), Some(order))
            && CheckMenuItem(menu, RECEIPT, if checked { 8 } else { 0 }) != u32::MAX {
            self.receipt_menu.set(menu);
            super::view::DrawMenuBar(w);
        } else {
            self.withdraw_receipt(w, menu);
        }
    }

    unsafe fn set_status(&self, w: Hwnd, status: Option<L>) {
        self.status.set(status);
        caption(w, STATUS, status.map_or("", |key| self.labels.get().get(key)));
    }

    unsafe fn relabel(&self, w: Hwnd, labels: Labels) {
        let prior = self.labels.replace(labels);
        labels.controls(w, labels.editor_title, EDITOR);
        self.bind_receipt(w, labels);
        reply_captions(w, labels, reply_shown(w));
        self.set_status(w, self.status.get());
        if label_width(&prior) != label_width(&labels) || prior.rtl != labels.rtl { recipients(w, self, false); }
    }
}

fn editor(owner: Hwnd, store: &Drafts, session: DraftSession, labels: Labels) -> Result<()> {
    if FIELDS.iter().any(|&field| session.fields().get(field).contains('\0')) {
        // Win32 EDIT cannot represent embedded NUL. Never silently truncate it.
        return Err(labels.get(L::CannotDisplay).into());
    }
    let edit = Edit {
        labels: Cell::new(labels),
        status: Cell::new(None),
        store,
        receipt_menu: Cell::new(0),
        session: RefCell::new(session),
        colors: Cell::new(Theme::read()),
        changed: Cell::new(0),
        busy: Cell::new(true),
    };
    match modal(owner, 4101, edit_proc, &edit) {
        Some(1) => Ok(()),
        Some(2) => Err(edit.labels.get().get(L::CannotDisplay).into()),
        _ => Err(edit.labels.get().get(L::OpenFailed).into()),
    }
}

unsafe fn caption(w: Hwnd, id: i32, value: &str) -> bool {
    SetWindowTextW(GetDlgItem(w, id), wide(value).as_ptr()) != 0
}

// The store holds length-delimited UTF-8; Win32 EDIT accepts NUL-terminated
// UTF-16. Confirm what was actually mounted before enabling edits/checkpoints.
unsafe fn load_field(control: Hwnd, text: &str) -> bool {
    if control == 0 || text.contains('\0') { return false; }
    let mut utf16 = wide(text);
    let n = utf16.len() - 1;
    if n > 0x7fff_fffe || SetWindowTextW(control, utf16.as_ptr()) == 0
        || SendMessageW(control, 0x0e, 0, 0) != n as isize { return false; } // WM_GETTEXTLENGTH
    // Reuse the SETTEXT buffer, even for a large body. This check is initial-load only.
    SendMessageW(control, 0x0d, utf16.len(), utf16.as_mut_ptr() as isize) == n as isize
        && utf16[..n].iter().copied().eq(text.encode_utf16())
}

unsafe fn place(w: Hwnd, id: i32, x: i32, y: i32, width: i32, height: i32) {
    let mut r = Rect { left: x, top: y, right: x + width, bottom: y + height };
    if MapDialogRect(w, &mut r) != 0 {
        MoveWindow(GetDlgItem(w, id), r.left, r.top, r.right - r.left, r.bottom - r.top, 1);
    }
}

const FIT_EDITOR: u32 = 0x8004; // deferred until the dialog manager has applied its DPI font/size

#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindowRect(w: Hwnd, r: *mut Rect) -> i32;
    fn PostMessageW(w: Hwnd, msg: u32, wp: usize, lp: isize) -> i32;
}

unsafe fn fit_editor(w: Hwnd) {
    if let Some(work) = monitor_work_area(w) { fit_work_area(w, work); }
}

// Fit the fixed 4101 template to this monitor (including an offset taskbar).
// Always start from its dialog-unit size so moving back restores both axes.
unsafe fn fit_work_area(w: Hwnd, work: Rect) {
    let (mut frame, mut client) = (Rect::default(), Rect::default());
    let mut ideal = Rect { right: 280, bottom: 208, ..Default::default() };
    if GetWindowRect(w, &mut frame) == 0 || GetClientRect(w, &mut client) == 0
        || MapDialogRect(w, &mut ideal) == 0 || work.right <= work.left || work.bottom <= work.top { return; }
    let old_width = frame.right - frame.left;
    let old_height = frame.bottom - frame.top;
    let width = (ideal.right + old_width - client.right).clamp(1, work.right - work.left);
    let height = (ideal.bottom + old_height - client.bottom).clamp(1, work.bottom - work.top);
    let x = frame.left.clamp(work.left, work.right - width);
    let y = frame.top.clamp(work.top, work.bottom - height);
    if x != frame.left || y != frame.top || width != old_width || height != old_height {
        SetWindowPos(w, 0, x, y, width, height, SWP_NOZORDER | SWP_NOACTIVATE);
    }
}

fn label_width(labels: &Labels) -> i32 {
    // Keep English compact. Long translated field names, including the
    // fallback shortcut suffix, get a wider column in dialog font units.
    if labels.reply_to != StockLabel::ComposerReplyTo.label(&[]) || [L::To, L::Cc, L::Bcc, L::Subject].iter().any(|&k| labels.get(k) != k.label(&[])) {
        88
    } else {
        36
    }
}

unsafe fn reply_shown(w: Hwnd) -> bool {
    GetWindowLongPtrW(GetDlgItem(w, REPLY_TO), -16) as u32 & WS_VISIBLE != 0
}

unsafe fn reply_captions(w: Hwnd, labels: Labels, shown: bool) {
    caption(w, REPLY_LABEL, &mnemonic(labels.reply_to, 'y'));
    caption(w, REPLY_MORE as i32, &mnemonic(if shown { labels.reply_to } else { labels.expand }, 'r'));
}

// An independent outbound header, never a recipient disclosure event or a From identity.
unsafe fn show_reply(w: Hwnd, labels: Labels, shown: bool) {
    let input = GetDlgItem(w, REPLY_TO);
    let button = GetDlgItem(w, REPLY_MORE as i32);
    SendMessageW(input, 0x00cf, usize::from(!shown), 0); // EM_SETREADONLY
    ShowWindow(input, if shown { SW_SHOW } else { SW_HIDE });
    EnableWindow(input, i32::from(shown));
    SendMessageW(button, 0xf1, usize::from(shown), 0); // BM_SETCHECK, native accessible toggle state
    EnableWindow(button, i32::from(SendMessageW(input, 0x0e, 0, 0) == 0));
    reply_captions(w, labels, shown);
}

// A locale-only relayout moves bounds; it must not change edit visibility,
// read-only state, selection, focus or an active composition.
unsafe fn recipients(w: Hwnd, e: &Edit<'_>, disclosure_changed: bool) {
    // Map the current client into template font units. This is a modal-frame dialog;
    // a DPI/size change must move the retained controls, never recreate the edits.
    let mut unit = Rect { right: 4, bottom: 8, ..Default::default() };
    let mut client = Rect::default();
    if MapDialogRect(w, &mut unit) == 0 || GetClientRect(w, &mut client) == 0
        || unit.right <= 0 || unit.bottom <= 0 { return; }
    let width = (client.right * 4 + unit.right / 2) / unit.right;
    let height = (client.bottom * 8 + unit.bottom / 2) / unit.bottom;
    let labels = e.labels.get();
    let mirror = labels.rtl != (GetWindowLongPtrW(w, -20) as u32 & 0x0040_0000 != 0);
    let at = |id, x: i32, y: i32, dx: i32, dy: i32| {
        let (x, y) = (x.clamp(0, width), y.clamp(0, height));
        let (dx, dy) = (dx.clamp(0, width-x), dy.clamp(0, height-y));
        place(w, id, if mirror { width-x-dx } else { x }, y, dx, dy);
    };
    let right = width - 7;
    let label_width = label_width(&labels).min((right / 3).max(0));
    let input_x = 10 + label_width;
    let shown = reply_shown(w);
    let (cc, bcc) = {
        let s = e.session.borrow();
        (s.recipient_fields().cc, s.recipient_fields().bcc)
    };
    let headers = 3 + i32::from(cc) + i32::from(bcc); // Reply-To, To, [Cc/Bcc], Subject
    let compact = height < 75 + headers * 18; // standard layout no longer fits a 14-DLU body
    let (top, bottom, buttons, status) = if compact {
        (3, height - 33, height - 18, height - 31)
    } else {
        (7, height - 41, height - 22, height - 37)
    };
    // In compact mode the Message label sits beside the same multiline EDIT. Clip
    // each row within its own slot only below the physical one-line-per-field limit.
    let step = if compact { ((bottom - top) / (headers + 1)).clamp(0, 15) } else { 18 };
    let edit_h = 14.min(step);
    let label_h = 11.min(edit_h);
    let label_dy = 3.min(edit_h-label_h);
    let to_y = top + step;
    at(REPLY_LABEL, 7, top + label_dy, label_width, label_h);
    at(REPLY_MORE as i32, if shown { right - 18 } else { input_x }, top, 18, edit_h);
    if shown { at(REPLY_TO, input_x, top, right - 22 - input_x, edit_h); }
    at(217, 7, to_y + label_dy, label_width, label_h);
    let mut y = to_y + step;
    for (visible, label, edit) in [(cc, 211, 201), (bcc, 212, 202)] {
        if disclosure_changed {
            SendMessageW(GetDlgItem(w, edit), 0x00cf, usize::from(!visible), 0); // EM_SETREADONLY
            for id in [label, edit] {
                let child = GetDlgItem(w, id);
                EnableWindow(child, i32::from(visible));
                ShowWindow(child, if visible { SW_SHOW } else { SW_HIDE });
            }
        }
        if visible {
            at(label, 7, y + label_dy, label_width, label_h);
            at(edit, input_x, y, right - input_x, edit_h);
            y += step;
        }
    }
    let all = cc && bcc;
    if disclosure_changed {
        EnableWindow(GetDlgItem(w, MORE as i32), i32::from(!all));
        ShowWindow(GetDlgItem(w, MORE as i32), if all { SW_HIDE } else { SW_SHOW });
    }
    at(TO, input_x, to_y, right - (if all { 0 } else { 22 }) - input_x, edit_h);
    at(MORE as i32, right - 18, to_y, 18, edit_h);
    at(213, 7, y + label_dy, label_width, label_h);
    at(203, input_x, y, right - input_x, edit_h);
    let body_y = y + if compact { step } else { 31 };
    let body_x = if compact { input_x } else { 7 };
    at(214, 7, if compact { body_y + label_dy } else { y + 19 },
        if compact { label_width } else { right - 7 }, label_h);
    at(204, body_x, body_y, right - body_x, bottom - body_y);
    at(STATUS, 7, status, right - 7, 10);
    let third = ((right - 17) / 3).max(0);
    let (save, close) = (62.min(third), 52.min(third));
    at(DISCARD as i32, 7, buttons, 58.min(third), 15);
    at(OK as i32, right - close - 5 - save, buttons, save, 15);
    at(CANCEL as i32, right - close, buttons, close, 15);
}

unsafe fn read_text(w: Hwnd, id: i32) -> Result<String> {
    native_text(GetDlgItem(w, id))
}

unsafe fn native_text(edit: Hwnd) -> Result<String> {
    if edit == 0 { return Err("Draft field unavailable.".into()); }
    let n = SendMessageW(edit, 0x0e, 0, 0); // WM_GETTEXTLENGTH
    let len = usize::try_from(n).map_err(|_| "Cannot read draft text.")?;
    let mut buf = vec![0; len + 1];
    let read = SendMessageW(edit, 0x0d, buf.len(), buf.as_mut_ptr() as isize);
    if read != n {
        return Err("Cannot read the complete draft text.".into());
    }
    String::from_utf16(&buf[..len]).map_err(|_| "Draft contains incomplete Unicode text.".into())
}

unsafe fn checkpoint(w: Hwnd, edit: &Edit<'_>, kind: SaveKind) -> Result<()> {
    for (i, field) in FIELDS.into_iter().enumerate() {
        let bit = 1 << i;
        if edit.changed.get() & bit == 0 {
            continue;
        }
        let mut text = read_text(w, TO + i as i32)?;
        if field == Field::Body && text.contains("\r\n") {
            text = text.replace("\r\n", "\n");
        }
        edit.session.borrow_mut().set(field, text);
        edit.changed.set(edit.changed.get() & !bit);
    }
    edit.store.persist(&mut edit.session.borrow_mut(), kind)
}

unsafe extern "system" fn edit_proc(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    let Some(e) = state::<Edit<'_>>(w, msg, lp) else { return 0 };
    if let Some(result) = paint(w, msg, wp, &e.colors) {
        return result;
    }
    if msg == 0x4e && matches!(wp, MORE | REPLY_MORE) && disclosure::draw(w, lp, e.colors.get().high_contrast) { // WM_NOTIFY
        SetWindowLongPtrW(w, 0, 4); // DWLP_MSGRESULT = CDRF_SKIPDEFAULT
        return 1;
    }
    let id = wp & 0xffff;
    let notification = wp >> 16;
    if msg == FIT_EDITOR {
        // A save/discard prompt can pump this message while edits are blocked.
        // Fit its owner without releasing the outer save/confirmation guard.
        if e.session.try_borrow().is_ok() {
            let busy = e.busy.replace(true);
            fit_editor(w);
            recipients(w, e, false);
            e.busy.set(busy);
        }
        return 1;
    }
    if matches!(msg, WM_DPICHANGED | 0x7e | 0x232) || (msg == WM_SETTINGCHANGE && wp == 0x2f) {
        // WM_DISPLAYCHANGE / WM_EXITSIZEMOVE / SPI_SETWORKAREA. A completed drag can
        // change work areas without changing DPI. Let DefDlgProc perform its normal PMv2
        // font and DPI transition first. No polling and no synthetic resize messages.
        PostMessageW(w, FIT_EDITOR, 0, 0);
    }
    if msg == WM_SETTINGCHANGE {
        let key = e.session.borrow().title();
        e.relabel(w, Labels::current(key));
        return 1;
    }
    if msg == INIT {
        let labels = e.labels.get();
        labels.controls(w, labels.editor_title, EDITOR);
        e.bind_receipt(w, labels);
        let s = e.session.borrow();
        for (i, field) in FIELDS.into_iter().enumerate() {
            let id = TO + i as i32;
            SendMessageW(GetDlgItem(w, id), 0xc5, 0x7fff_fffe, 0); // EM_SETLIMITTEXT
            let raw = s.fields().get(field);
            let win;
            let text = if field == Field::Body && raw.contains('\n') {
                win = raw.replace("\r\n", "\n").replace('\n', "\r\n");
                &win
            } else {
                raw
            };
            if !load_field(GetDlgItem(w, id), text) {
                EndDialog(w, 2);
                return 1;
            }
        }
        let focus = match s.focus() {
            Field::Subject => 203,
            Field::Body => 204,
            _ => TO,
        };
        let reply = !s.fields().get(Field::ReplyTo).is_empty();
        drop(s);
        fit_editor(w);
        show_reply(w, labels, reply);
        recipients(w, e, true);
        SetFocus(GetDlgItem(w, focus));
        if focus == 204 { SendMessageW(GetDlgItem(w, focus), 0xb1, 0, 0); }
        e.busy.set(false);
        return 0;
    }
    // Setting text, focus changes and message boxes synchronously reenter the
    // dialog callback. Do not borrow or issue another save while dispatching.
    if e.busy.replace(true) {
        return 0;
    }
    let mut ending = false;
    let is_field = (TO as usize..TO as usize + FIELDS.len()).contains(&id);
    let result = match msg {
        WM_SIZE => { recipients(w, e, false); 1 }
        WM_COMMAND if is_field && notification == 0x300 => {
            // EN_CHANGE
            if id == REPLY_TO as usize {
                let blank = SendMessageW(GetDlgItem(w, REPLY_TO), 0x0e, 0, 0) == 0;
                let button = GetDlgItem(w, REPLY_MORE as i32);
                if !blank && !reply_shown(w) {
                    show_reply(w, e.labels.get(), true);
                    recipients(w, e, false);
                } else if (GetWindowLongPtrW(button, -16) as u32 & WS_DISABLED == 0) != blank {
                    EnableWindow(button, i32::from(blank));
                }
            }
            let first = e.changed.get() == 0;
            e.changed.set(e.changed.get() | (1 << (id - 200)));
            if first {
                e.set_status(w, Some(L::UnsavedChanges));
            }
            1
        }
        WM_COMMAND if id == RECEIPT as usize && lp == 0 && notification == 0
            && GetWindowLongPtrW(w, -16) as u32 & WS_DISABLED == 0 => {
            // Menu activation has no child HWND; require the current enabled item.
            // Keep this as an unsent option, not a content edit or save request.
            let menu = e.receipt_menu.get();
            if menu != 0 && menu == GetSubMenu(GetMenu(w), 0) {
                let requested = e.session.borrow().fields().request_read_receipt;
                let flags = GetMenuState(menu, RECEIPT, 0);
                if flags == u32::MAX || (flags & 8 != 0) != requested {
                    e.withdraw_receipt(w, menu);
                } else if flags & 3 == 0 {
                    if CheckMenuItem(menu, RECEIPT, if requested { 0 } else { 8 }) != u32::MAX {
                        e.session.borrow_mut().set_request_read_receipt(!requested);
                    } else {
                        e.withdraw_receipt(w, menu);
                    }
                }
            }
            1
        }
        WM_COMMAND if id == REPLY_MORE && notification == 0 && lp != 0
            && lp == GetDlgItem(w, REPLY_MORE as i32)
            && SendMessageW(GetDlgItem(w, REPLY_TO), 0x0e, 0, 0) == 0 => {
            let open = !reply_shown(w);
            show_reply(w, e.labels.get(), open);
            recipients(w, e, false);
            SetFocus(if open { GetDlgItem(w, REPLY_TO) } else { lp });
            1
        }
        WM_COMMAND if id == MORE => {
            let target = {
                let mut s = e.session.borrow_mut();
                let target = if s.recipient_fields().cc { 202 } else { 201 };
                s.update_recipient_fields(RecipientEvent::Expand, false, false);
                target
            };
            recipients(w, e, true);
            SetFocus(GetDlgItem(w, target));
            1
        }
        WM_COMMAND if matches!(id, 203 | 204) && notification == 0x100 => { // EN_SETFOCUS
            // Pending text lives in the native edits even when a previous checkpoint failed.
            let has_text = |id| SendMessageW(GetDlgItem(w, id), 0x0e, 0, 0) != 0; // WM_GETTEXTLENGTH
            let (cc, bcc) = (has_text(201), has_text(202));
            let changed = e.session.borrow_mut().update_recipient_fields(RecipientEvent::Leave, cc, bcc);
            let hide_reply = reply_shown(w) && !has_text(REPLY_TO);
            if hide_reply { show_reply(w, e.labels.get(), false); }
            if changed || hide_reply {
                recipients(w, e, true);
            }
            1
        }
        WM_COMMAND if id == DISCARD => {
            // Default to No; Escape or dismissing the prompt keeps the draft.
            if e.labels.get().prompt(w, L::ConfirmDiscard, L::DiscardDraft, 0x124) == 6 {
                let result = e.store.discard(&mut e.session.borrow_mut(), true);
                match result {
                    Ok(()) => {
                        ending = true;
                        EndDialog(w, 1);
                    }
                    Err(_) => {
                        e.labels.get().prompt(w, L::DiscardFailed, L::DiscardDraft, 0x10);
                    }
                }
            }
            1
        }
        _ if msg == WM_CLOSE || (msg == WM_COMMAND && matches!(id, OK | CANCEL)) => {
            let explicit = msg == WM_COMMAND && id == OK;
            match checkpoint(w, e, if explicit { SaveKind::Explicit } else { SaveKind::Automatic }) {
                Ok(()) => {
                    ending = true;
                    EndDialog(w, 1);
                }
                Err(_) if !explicit => {
                    e.set_status(w, Some(L::RetrySave));
                    // MB_OKCANCEL | MB_ICONWARNING | MB_DEFBUTTON2. Only OK abandons
                    // this editor; the committed draft does not change.
                    if e.labels.get().prompt(w, L::ConfirmCloseWithoutSaving, L::SaveFailed, 0x131) == OK as i32 {
                        ending = true;
                        EndDialog(w, 1);
                    }
                }
                // A stale row belongs to its latest writer. Only an explicit
                // user decision may create a new row from this editor.
                Err(_) if e.changed.get() == 0 && e.session.borrow().key().is_some() => {
                    if e.labels.get().prompt(w, L::ConfirmSaveAsNew, L::SaveFailed, 0x134) == 6 {
                        let copied = e.store.save_copy(&mut e.session.borrow_mut());
                        match copied {
                            Ok(()) => {
                                ending = true;
                                EndDialog(w, 1);
                            }
                            Err(_) => {
                                e.labels.get().prompt(w, L::CopyFailed, L::SaveAsNew, 0x10);
                            }
                        }
                    }
                }
                Err(_) => {
                    e.labels.get().prompt(w, L::StorageUnavailable, L::SaveFailed, 0x10);
                }
            }
            1
        }
        _ if (msg == WM_COMMAND && is_field && notification == 0x200) // EN_KILLFOCUS
               || (msg == 6 && id == 0) =>
        {
            // WM_ACTIVATE / WA_INACTIVE
            if e.changed.get() != 0 || e.session.borrow().is_dirty() {
                match checkpoint(w, e, SaveKind::Automatic) {
                    Ok(()) if e.session.borrow().key().is_some() => {
                        e.set_status(w, Some(L::SavedLocally));
                    }
                    Ok(()) => {
                        e.set_status(w, None);
                    }
                    Err(_) => {
                        e.set_status(w, Some(L::RetrySave));
                    }
                }
            }
            1
        }
        _ => 0,
    };
    e.busy.set(ending);
    result
}

#[cfg(test)]
pub(super) use tests::control_pixels;

#[cfg(test)]
mod tests {
    use super::*;

    pub(in crate::windows) unsafe fn control_pixels(control: Hwnd, columns: i32) -> Vec<u32> {
        #[link(name = "user32")]
        unsafe extern "system" {
            fn GetDC(window: Hwnd) -> isize;
            fn ReleaseDC(window: Hwnd, dc: isize) -> i32;
        }
        #[link(name = "gdi32")]
        unsafe extern "system" {
            fn CreateCompatibleDC(dc: isize) -> isize;
            fn CreateCompatibleBitmap(dc: isize, width: i32, height: i32) -> isize;
            fn SelectObject(dc: isize, object: isize) -> isize;
            fn GetPixel(dc: isize, x: i32, y: i32) -> u32;
            fn DeleteDC(dc: isize) -> i32;
        }
        let mut area = Rect::default();
        assert_ne!(GetClientRect(control, &mut area), 0);
        let screen = GetDC(control);
        let dc = CreateCompatibleDC(screen);
        let bitmap = CreateCompatibleBitmap(screen, area.right, area.bottom);
        assert!(screen != 0 && dc != 0 && bitmap != 0);
        let old = SelectObject(dc, bitmap);
        SendMessageW(control, 0x318, dc as usize, 4 | 8); // WM_PRINTCLIENT, PRF_CLIENT | PRF_ERASEBKGND
        let mut pixels = Vec::new();
        for y in 0..area.bottom {
            for x in 0..columns.min(area.right) { pixels.push(GetPixel(dc, x, y)); }
        }
        SelectObject(dc, old);
        DeleteObject(bitmap);
        DeleteDC(dc);
        ReleaseDC(control, screen);
        pixels
    }

    // Simulate a detached/limited native edit accepting SETTEXT with only a
    // prefix (or an equal-length substitution). Drive the real INIT and never
    // wait for user input even if admission unexpectedly succeeds.
    unsafe extern "system" fn altered_load(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
        type Subclass = unsafe extern "system" fn(Hwnd, u32, usize, isize, usize, usize) -> isize;
        #[link(name = "comctl32")]
        unsafe extern "system" {
            fn SetWindowSubclass(h: Hwnd, proc: Subclass, id: usize, data: usize) -> i32;
            fn RemoveWindowSubclass(h: Hwnd, proc: Subclass, id: usize) -> i32;
            fn DefSubclassProc(h: Hwnd, msg: u32, wp: usize, lp: isize) -> isize;
        }
        unsafe extern "system" fn prefix(h: Hwnd, msg: u32, wp: usize, lp: isize, id: usize, _: usize) -> isize {
            if msg == 0x0c { // WM_SETTEXT
                RemoveWindowSubclass(h, prefix, id);
                return DefSubclassProc(h, msg, wp, wide("prefix").as_ptr() as isize);
            }
            DefSubclassProc(h, msg, wp, lp)
        }
        if msg == INIT {
            let e = &*(lp as *const Edit<'_>);
            if !e.session.borrow().fields().reply_to.contains('\0')
                && SetWindowSubclass(GetDlgItem(w, REPLY_TO), prefix, 1, 0) == 0 {
                EndDialog(w, 9);
                return 1;
            }
            let result = edit_proc(w, msg, wp, lp);
            if !e.busy.get() { EndDialog(w, 9); } // an erroneously admitted partial editor
            return result;
        }
        edit_proc(w, msg, wp, lp)
    }

    // Remove the actual optional command before INIT. The original editor
    // must still mount all fields and save them without trusting a stale action.
    unsafe extern "system" fn missing_receipt_save(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
        if msg == INIT { DeleteMenu(GetSubMenu(GetMenu(w), 0), RECEIPT, 0); }
        let result = edit_proc(w, msg, wp, lp);
        if msg == INIT {
            caption(w, TO + 3, "Still editable");
            PostMessageW(w, WM_COMMAND, RECEIPT as usize, 0);
            PostMessageW(GetDlgItem(w, OK as i32), 0xf5, 0, 0);
        }
        result
    }

    unsafe extern "system" fn uncheck_and_save(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
        let result = edit_proc(w, msg, wp, lp);
        if msg == INIT {
            PostMessageW(w, WM_COMMAND, RECEIPT as usize, 0);
            PostMessageW(GetDlgItem(w, OK as i32), 0xf5, 0, 0); // BM_CLICK: actual Save and close
        }
        result
    }

    #[test]
    fn native_recipient_edits_retain_partial_text_when_leaving_and_reopening() {
        use crate::tests::Fixture;
        use std::{env, process::Command};
        #[link(name = "user32")]
        unsafe extern "system" {
            fn CreateDialogParamW(instance: isize, template: *const u16, owner: Hwnd, proc: WndProc, param: isize) -> Hwnd;
            fn GetMenuStringW(menu: isize, id: u32, buf: *mut u16, capacity: i32, flags: u32) -> i32;
            fn GetMenuItemRect(w: Hwnd, menu: isize, position: u32, bounds: *mut Rect) -> i32;
        }
        const CHILD: &str = "SMALLTHINGS_TEST_WINDOWS_DRAFT_RECIPIENTS";
        let fixture = Fixture::new();
        if env::var_os(CHILD).is_none() {
            let module = module_path!().split_once("::").unwrap().1;
            let test = format!("{module}::native_recipient_edits_retain_partial_text_when_leaving_and_reopening");
            assert!(Command::new(env::current_exe().unwrap()).args(["--exact", &test])
                .env(CHILD, "1").env("LOCALAPPDATA", fixture.path().with_file_name("data")).status().unwrap().success());
            return;
        }
        fixture.populate();
        let store = Drafts::open(&fixture.path()).unwrap();
        let labels = Labels::current(StockLabel::ComposeTitle);
        let mut draft = DraftSession::new();
        draft.set(Field::Cc, "pending@".into());
        store.persist(&mut draft, SaveKind::Explicit).unwrap();
        let id = draft.key().unwrap().id;
        let edit = Edit { store: &store, labels: Cell::new(labels), status: Cell::new(None), receipt_menu: Cell::new(0), session: RefCell::new(DraftSession::new()),
            colors: Cell::new(Theme::read()), changed: Cell::new(0), busy: Cell::new(true) };
        unsafe {
            let mount = || CreateDialogParamW(GetModuleHandleW(ptr::null()), 4101usize as _, 0, edit_proc, ptr::from_ref(&edit) as isize);
            let receipt = |dialog| GetMenuState(GetSubMenu(GetMenu(dialog), 0), RECEIPT, 0) & 0xb;
            let empty = mount();
            assert_ne!(empty, 0);
            assert_eq!(receipt(empty), 0);
            SendMessageW(empty, WM_COMMAND, RECEIPT as usize, 0);
            assert_eq!(receipt(empty), 8);
            SendMessageW(empty, 6, 0, 0); // WA_INACTIVE
            assert!(!edit.session.borrow().is_dirty() && edit.session.borrow().key().is_none());
            DestroyWindow(empty);
            assert_eq!(store.list().unwrap().len(), 1); // only the seeded draft
            edit.session.replace(store.resume(id).unwrap());
            edit.busy.set(true);
            let w = mount();
            assert_ne!(w, 0);
            ShowWindow(w, SW_SHOW);
            let item = |id| GetDlgItem(w, id);
            let shown = |id| GetWindowLongPtrW(item(id), -16) as u32 & WS_VISIBLE != 0; // GWL_STYLE
            let readonly = |id| GetWindowLongPtrW(item(id), -16) & 0x800 != 0; // ES_READONLY
            assert!(shown(201) && !shown(202) && shown(MORE as i32));
            assert!(!readonly(201) && readonly(202));
            assert_eq!(read_text(w, 201).unwrap(), "pending@");
            let menu = GetSubMenu(GetMenu(w), 0);
            assert_ne!(menu, 0);
            assert_eq!(receipt(w), 0); // actual unchecked, enabled menu item
            let key = edit.session.borrow().key().unwrap();
            SendMessageW(w, WM_COMMAND, RECEIPT as usize, item(TO)); // not a menu invocation
            assert_eq!(receipt(w), 0);
            SendMessageW(w, WM_COMMAND, RECEIPT as usize, 0);
            assert_eq!(receipt(w), 8);
            assert!(edit.session.borrow().fields().request_read_receipt);
            assert!(!edit.session.borrow().is_dirty());
            SendMessageW(w, 6, 0, 0); // WA_INACTIVE: option alone doesn't autosave or advance the revision
            assert_eq!(store.resume(id).unwrap().key(), Some(key));
            assert!(!store.resume(id).unwrap().fields().request_read_receipt);
            let input = item(201);
            SetFocus(input);
            assert!(caption(w, 201, "still@unfinished"));
            SendMessageW(input, 0xb1, 2, 5); // EM_SETSEL
            let title = edit.session.borrow().title();
            for id in ["en", "ru", "fr", "de"] {
                let ids = [id];
                edit.relabel(w, Labels::resolve(title, &ids));
                assert_eq!(native_text(w).unwrap(), title.label(&ids));
                assert_eq!(GetSubMenu(GetMenu(w), 0), menu);
                assert_eq!(receipt(w), 8);
                let mut text = [0; 256];
                let len = GetMenuStringW(menu, RECEIPT, text.as_mut_ptr(), text.len() as i32, 0);
                assert_eq!(String::from_utf16(&text[..len as usize]).unwrap(), mnemonic(StockLabel::ReadReceipt.label(&ids), 'r'));
                assert_eq!(read_text(w, 213).unwrap(), mnemonic(L::Subject.label(&ids), 's'));
                assert_eq!(read_text(w, 217).unwrap(), mnemonic(L::To.label(&ids), 't'));
                assert_eq!(read_text(w, OK as i32).unwrap(), mnemonic(L::SaveAndClose.label(&ids), 'a'));
                assert_eq!(read_text(w, STATUS).unwrap(), L::UnsavedChanges.label(&ids));
                assert_eq!(GetFocus(), input);
                assert_eq!(item(201), input);
                assert_eq!(SendMessageW(input, 0xb0, 0, 0), (5 << 16) | 2); // EM_GETSEL
                assert_eq!(native_text(input).unwrap(), "still@unfinished");
                assert!(shown(201) && !readonly(201) && !shown(202) && readonly(202));
            }
            // Exercise the real broadcast path even if the host uses German.
            assert!(caption(w, 213, "fixture: stale field caption"));
            SendMessageW(w, WM_SETTINGCHANGE, 0, 0);
            assert_eq!(native_text(w).unwrap(), labels.editor_title);
            assert_eq!(read_text(w, 213).unwrap(), mnemonic(labels.get(L::Subject), 's'));
            assert_eq!(GetFocus(), input);
            assert!(caption(w, 201, "pending@"));
            let more = item(MORE as i32);
            let pixels = control_pixels(more, i32::MAX);
            assert!(pixels.windows(2).any(|pair| pair[0] != pair[1]));
            let name = read_text(w, MORE as i32).unwrap();
            assert_eq!(name, mnemonic(labels.get(L::ToggleCcBcc), 'o'));
            assert!(caption(w, MORE as i32, "WWWW"));
            assert_eq!(control_pixels(more, i32::MAX), pixels, "accessible caption leaked into the glyph");
            assert!(caption(w, MORE as i32, &name));
            SetFocus(item(TO));
            let mut alt_o = Msg { hwnd: GetFocus(), message: 0x106, w_param: b'o' as usize,
                l_param: 1 << 29, ..Default::default() }; // WM_SYSCHAR, Alt held
            assert_ne!(IsDialogMessageW(w, &mut alt_o), 0);
            assert_eq!(GetFocus(), item(202));
            assert!(shown(201) && shown(202) && !shown(MORE as i32));
            assert!(!readonly(201) && !readonly(202));
            assert!(caption(w, 202, "unfinished <bcc@"));
            SetFocus(item(201));
            assert!(shown(201) && shown(202));
            assert!(caption(w, 201, ""));
            SetFocus(item(204));
            assert_eq!(GetFocus(), item(204));
            assert!(!shown(201) && shown(202) && shown(MORE as i32));
            assert!(readonly(201) && !readonly(202));
            SetFocus(item(201));
            assert_eq!(GetFocus(), item(204));
            assert_eq!(read_text(w, 202).unwrap(), "unfinished <bcc@");

            let toggle = item(REPLY_MORE as i32);
            let reply = item(REPLY_TO);
            assert_eq!(GetWindowLongPtrW(toggle, -16) as u32 & (WS_TABSTOP | 0xf), WS_TABSTOP | 2); // BS_CHECKBOX
            let checked = || SendMessageW(toggle, 0xf0, 0, 0) != 0; // BM_GETCHECK
            assert!(!checked() && !shown(REPLY_TO) && readonly(REPLY_TO));
            assert_eq!(native_text(toggle).unwrap(), mnemonic(labels.expand, 'r'));
            let mut alt_r = Msg { hwnd: GetFocus(), message: 0x106, w_param: b'r' as usize,
                l_param: 1 << 29, ..Default::default() };
            assert_ne!(IsDialogMessageW(w, &mut alt_r), 0);
            assert!(checked() && shown(REPLY_TO) && !readonly(REPLY_TO));
            assert_eq!(GetFocus(), reply);
            SendMessageW(toggle, 0xf5, 0, 0); // explicit collapse while empty
            assert!(!checked() && !shown(REPLY_TO));
            assert_eq!(GetFocus(), toggle);
            SendMessageW(toggle, 0xf5, 0, 0);
            SetFocus(item(203)); // only a deliberate leave collapses a blank row
            assert!(!checked() && !shown(REPLY_TO) && GetFocus() == item(203));
            SendMessageW(toggle, 0xf5, 0, 0);
            assert!(caption(w, REPLY_TO, "  Desk <partial@  "));
            assert_ne!(GetWindowLongPtrW(toggle, -16) as u32 & WS_DISABLED, 0);
            SendMessageW(w, WM_COMMAND, REPLY_MORE, toggle); // stale collapse can't hide nonempty
            assert!(shown(REPLY_TO) && checked() && GetFocus() == reply);
            SendMessageW(reply, 0xb1, 3, 8);
            let bounds = |h| { let mut r = Rect::default(); assert_ne!(GetWindowRect(h, &mut r), 0); r };
            let full = bounds(w);
            let width = full.right - full.left;
            for (rtl, dx) in [(false, width*4/5), (true, width*4/5), (false, width)] {
                let mut current = Labels::resolve(title, &["fr"]);
                current.rtl = rtl;
                edit.relabel(w, current);
                assert_ne!(SetWindowPos(w, 0, 0, 0, dx, full.bottom-full.top, 0x16), 0); // no move/Z/focus
                let mut heading = Rect::default();
                assert_ne!(GetMenuItemRect(w, GetMenu(w), 0, &mut heading), 0);
                let frame = bounds(w);
                assert_eq!(heading.left + heading.right > frame.left + frame.right, rtl);
                assert_eq!(receipt(w), 8);
                let (label, input, arrow) = (bounds(item(REPLY_LABEL)), bounds(reply), bounds(toggle));
                assert!(input.right > input.left && input.bottom <= bounds(item(TO)).top);
                assert!(if rtl { arrow.right <= input.left && input.right <= label.left }
                        else { label.right <= input.left && input.right <= arrow.left });
                assert!(bounds(item(204)).bottom <= bounds(item(STATUS)).top);
                assert_eq!(native_text(item(REPLY_LABEL)).unwrap(), mnemonic(current.reply_to, 'y'));
                assert_eq!(GetFocus(), reply);
                assert_eq!(SendMessageW(reply, 0xb0, 0, 0), (8 << 16) | 3);
                assert_eq!(read_text(w, REPLY_TO).unwrap(), "  Desk <partial@  ");
            }
            // All header rows, an actual populated status and the native footer in a
            // monitor-height-constrained 4101. No WM_SIZE spoof or new editor/child.
            SendMessageW(more, 0xf5, 0, 0);
            assert!(shown(201) && shown(202));
            assert!(caption(w, 201, "copy@"));
            SetFocus(reply);
            SendMessageW(reply, 0xb1, 3, 8);
            edit.set_status(w, Some(L::RetrySave));
            let mut client = Rect::default();
            assert_ne!(GetClientRect(w, &mut client), 0);
            let extra = bounds(w).bottom - bounds(w).top - client.bottom;
            let units = |h| {
                let mut r = Rect { bottom: h, ..Default::default() };
                assert_ne!(MapDialogRect(w, &mut r), 0);
                r.bottom
            };
            for (dx, h) in [(width, 145), (width * 2 / 3, 120), (width, 208)] {
                let left = full.left + (width - dx) / 2;
                let work = Rect { left, right: left + dx, top: full.top, bottom: full.top + units(h) + extra };
                fit_work_area(w, work);
                let (outer, body) = (bounds(w), bounds(item(204)));
                assert_eq!((outer.left, outer.right), (work.left, work.right));
                assert!(outer.top >= work.top && outer.bottom <= work.bottom);
                for id in [REPLY_TO, TO, 201, 202, 203, 204, STATUS, DISCARD as i32, OK as i32, CANCEL as i32] {
                    let child = bounds(item(id));
                    assert!(outer.left <= child.left && child.left < child.right && child.right <= outer.right);
                }
                assert_eq!(item(REPLY_TO), reply);
                assert_eq!(read_text(w, REPLY_TO).unwrap(), "  Desk <partial@  ");
                let slots = [REPLY_TO, TO, 201, 202, 203, 204, STATUS, OK as i32].map(|id| bounds(item(id)));
                assert!(slots.windows(2).all(|pair| pair[0].bottom <= pair[1].top));
                assert!(slots[..6].iter().all(|r| r.bottom-r.top >= units(14)-1));
                assert!(slots[6].bottom-slots[6].top >= units(10)-1);
                for id in [DISCARD as i32, OK as i32, CANCEL as i32] {
                    let action = bounds(item(id));
                    assert!(action.top >= slots[6].bottom && action.bottom <= work.bottom);
                    assert!(action.bottom-action.top >= units(15)-1);
                }
                let label = bounds(item(214));
                if h < 165 { assert!(label.right <= body.left); }
                else { assert!(label.bottom <= body.top); }
                assert_eq!(read_text(w, STATUS).unwrap(), edit.labels.get().get(L::RetrySave));
                assert_eq!(GetFocus(), reply);
                assert_eq!(SendMessageW(reply, 0xb0, 0, 0), (8 << 16) | 3);
            }
            // A nested modal save prompt retains its action guard even while
            // display changes restore the owner's geometry.
            #[link(name = "user32")]
            unsafe extern "system" { fn PeekMessageW(msg: *mut Msg, w: Hwnd, first: u32, last: u32, remove: u32) -> i32; }
            let mut fit = Msg::default();
            while PeekMessageW(&mut fit, w, FIT_EDITOR, FIT_EDITOR, 1) != 0 {}
            edit.busy.set(true);
            MoveWindow(item(STATUS), 0, 0, 1, 1, 0);
            SendMessageW(w, 0x232, 0, 0); // WM_EXITSIZEMOVE: same-DPI monitor drag completed
            assert_ne!(PeekMessageW(&mut fit, w, FIT_EDITOR, FIT_EDITOR, 1), 0);
            DispatchMessageW(&fit);
            assert!(edit.busy.get());
            edit.busy.set(false);
            let status = bounds(item(STATUS));
            assert!(status.bottom-status.top >= units(10)-1);
            assert_eq!(GetFocus(), reply);
            assert!(caption(w, 201, ""));
            SetFocus(item(204)); // real focus-loss checkpoint
            assert!(shown(REPLY_TO) && checked());
            DestroyWindow(w);

            edit.session.replace(store.resume(id).unwrap());
            edit.busy.set(true);
            let reopened = mount();
            assert_ne!(reopened, 0);
            assert_eq!(receipt(reopened), 8); // the normal text checkpoint saved the checked option
            assert!(edit.session.borrow().fields().request_read_receipt);
            assert_ne!(DeleteMenu(GetSubMenu(GetMenu(reopened), 0), RECEIPT, 0), 0);
            SendMessageW(reopened, WM_SETTINGCHANGE, 0, 0); // failed relabel withdraws just the option
            assert_eq!(edit.receipt_menu.get(), 0);
            assert_eq!(GetSubMenu(GetMenu(reopened), 0), 0);
            SendMessageW(reopened, WM_COMMAND, RECEIPT as usize, 0);
            assert!(edit.session.borrow().fields().request_read_receipt);
            assert!(reply_shown(reopened));
            assert_eq!(read_text(reopened, REPLY_TO).unwrap(), "  Desk <partial@  ");
            assert_eq!(read_text(reopened, 202).unwrap(), "unfinished <bcc@");
            assert_eq!(read_text(reopened, TO).unwrap(), "");
            DestroyWindow(reopened);
            let saved = store.resume(id).unwrap();
            assert!(saved.fields().request_read_receipt); // the failed publication did not rewrite the stored option
            edit.session.replace(saved);
            edit.busy.set(true);
            assert_eq!(modal(0, 4101, uncheck_and_save, &edit), Some(1));
            assert!(!store.resume(id).unwrap().fields().request_read_receipt);

            let mut unavailable = DraftSession::new();
            unavailable.set(Field::Body, "Keep this original body".into());
            unavailable.set_request_read_receipt(true);
            edit.session.replace(unavailable);
            edit.busy.set(true);
            assert_eq!(modal(0, 4101, missing_receipt_save, &edit), Some(1));
            assert_eq!(edit.receipt_menu.get(), 0);
            let saved = store.resume(edit.session.borrow().key().unwrap().id).unwrap();
            assert_eq!(saved.fields().subject, "Still editable");
            assert_eq!(saved.fields().body, "Keep this original body");
            assert!(saved.fields().request_read_receipt);

            let mut refused = DraftSession::new();
            for value in ["prefix 📬 suffix", "prEfix", "prefix\0hidden"] {
                refused.set(Field::ReplyTo, value.into());
                store.persist(&mut refused, SaveKind::Explicit).unwrap();
                let key = refused.key().unwrap();
                edit.session.replace(store.resume(key.id).unwrap());
                edit.busy.set(true);
                assert_eq!(modal(0, 4101, altered_load, &edit), Some(2));
                let saved = store.resume(key.id).unwrap();
                assert_eq!(saved.key(), Some(key));
                assert_eq!(saved.fields().reply_to, value); // no load-time autosave or substitution
            }
        }
        let resumed = store.resume(id).unwrap();
        assert_eq!(resumed.fields().reply_to, "  Desk <partial@  ");
        assert_eq!(resumed.fields().cc, "");
        assert_eq!(resumed.fields().bcc, "unfinished <bcc@");
        assert!(!resumed.recipient_fields().cc && resumed.recipient_fields().bcc);
    }

    #[test]
    fn translated_dialog_shortcuts_remain_distinct_even_without_latin_letters() {
        for items in [CHOOSER, EDITOR] {
            let mut shortcuts = Vec::new();
            for &(_, key, ch) in items {
                assert!(!shortcuts.contains(&ch));
                shortcuts.push(ch);
                for lang in ["en", "fr", "ja", "ar"] {
                    let label = mnemonic(key.label(&[lang]), ch);
                    assert!(label.to_ascii_lowercase().contains(&format!("&{ch}")));
                }
            }
        }
        assert_eq!(mnemonic("A & B", 'x'), "A && B (&X)");
        assert_eq!(mnemonic("A & B", 'b'), "A && &B");
    }
}
