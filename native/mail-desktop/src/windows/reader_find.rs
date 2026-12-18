//! Native Find in the mounted Unicode RichEdit. DialogBox pumps messages:
//! never hold a slot borrow across it, never reuse a result after publication.
use super::{api::*, GetActiveWindow, GetKeyState, Slot, Theme};
use crate::{reader_navigation::{FindPass, FindRevision, FindVisit}, store::search::input};
use std::{cell::Cell, ptr, rc::Rc};
use ::windows::Win32::UI::WindowsAndMessaging::WM_INITDIALOG;

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxParamW(instance: isize, id: *const u16, owner: Hwnd, proc: WndProc, data: isize) -> isize;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
    fn GetWindowRect(window: Hwnd, rect: *mut Rect) -> i32;
}

const FIND: usize = 4400;
const ENTRY: i32 = 401;
const PREVIOUS: usize = 402;
const NOTE: i32 = 403;
const NEXT: usize = 1;

// Both native search dialogs can paint synchronously during result publication.
// Never borrow the reader, folder scan or owner view from a color message.
pub(super) unsafe fn appearance(w: Hwnd, msg: u32, wp: usize, handle: &Cell<Hwnd>,
    colors: &Cell<Theme>) -> Option<isize> {
    use ::windows::Win32::{Foundation::HWND, Graphics::Gdi::{
        RedrawWindow, RDW_ALLCHILDREN, RDW_ERASE, RDW_INVALIDATE,
    }};
    if msg == WM_INITDIALOG || Theme::is_change_message(msg) {
        let next = Theme::read();
        if handle.get() != w { return Some(0); }
        colors.set(next);
        next.apply_title_bar(w);
        if handle.get() != w { return Some(0); }
        if msg != WM_INITDIALOG {
            // Queue a normal repaint, including edit/status/list children. Never
            // force a nested WM_PAINT or restart a search to apply new colors.
            let _ = RedrawWindow(Some(HWND(w as *mut _)), None, None,
                RDW_INVALIDATE | RDW_ERASE | RDW_ALLCHILDREN);
        }
    }
    super::dialog_brush(msg, wp, colors)
}

// Use the caller's buffer for both native dialogs. Leave space for the
// overflow sentinel and a terminator, but never hand either to a matcher.
pub(super) unsafe fn query(entry: Hwnd, text: &mut [u16; input::EDIT_LIMIT + 1]) -> Option<&[u16]> {
    if entry == 0 { return None; }
    let n = usize::try_from(SendMessageW(entry, 0xe, 0, 0)).ok()?; // WM_GETTEXTLENGTH
    if !(1..=input::MAX_UNITS).contains(&n)
        || SendMessageW(entry, 0xd, text.len(), text.as_mut_ptr() as isize) != n as isize
        || text[n] != 0 { return None; }
    Some(&text[..n])
}

struct Form<'a> {
    slot: &'a Slot,
    owner: Hwnd,
    body: Hwnd,
    visit: FindVisit,
    handle: Rc<Cell<Hwnd>>,
    colors: Cell<Theme>,
    busy: Cell<bool>,
    revision: FindRevision,
}

pub(super) unsafe fn retire(handle: &Cell<Hwnd>) {
    let w = handle.replace(0);
    if w != 0 { EndDialog(w, 2); }
}

pub(super) unsafe fn dispatch(slot: &Slot, owner: Hwnd, msg: &Msg) -> bool {
    if msg.message != WM_KEYDOWN || msg.w_param != 0x46 || GetKeyState(0x11) >= 0
        || [0x10, 0x12, 0x5b, 0x5c].iter().any(|&key| GetKeyState(key) < 0)
        || GetFocus() != msg.hwnd || GetCapture() != 0 || slot.picking_source.get()
        || slot.link_popup.get() || super::ime_open(msg.hwnd) { return false; }
    let form = {
        let Ok(guard) = slot.view.try_borrow() else { return false };
        let Some(view) = guard.as_ref() else { return false };
        if !view.shortcut_input_offered(msg.hwnd) || view.find_dialog.get() != 0 { return false; }
        if let Some(app) = view.search_app(msg.hwnd) {
            if msg.l_param & (1 << 30) != 0 { return true; }
            let handle = view.find_dialog.clone();
            let search = crate::store::search::Search::capture(app);
            drop(guard);
            if let Some(search) = search {
                super::folder_search::run(slot, owner, msg.hwnd, handle, search);
            } else {
                MessageBoxW(owner, wide(crate::store::search::CHANGED).as_ptr(), wide("Email").as_ptr(), 0x10);
            }
            return true;
        }
        let Some(visit) = view.find_visit(msg.hwnd) else { return false };
        Form { slot, owner, body: msg.hwnd, visit, handle: view.find_dialog.clone(),
            colors: Cell::new(slot.palette.get()), busy: Cell::new(false), revision: FindRevision::default() }
    };
    if msg.l_param & (1 << 30) != 0 { return true; }
    let result = DialogBoxParamW(GetModuleHandleW(ptr::null()), FIND as _, owner, dialog, &form as *const _ as isize);
    form.handle.set(0);
    if result == -1 && form.current() {
        MessageBoxW(owner, wide("Cannot open Find.").as_ptr(), wide("Email").as_ptr(), 0x10);
    }
    true
}

#[repr(C)]
#[derive(Default, Clone, Copy)]
struct Range { start: i32, end: i32 }
#[repr(C)]
struct FindText { range: Range, text: *const u16, found: Range }

impl Form<'_> {
    unsafe fn current(&self) -> bool {
        GetWindowLongPtrW(self.owner, GWLP_USERDATA) == self.slot as *const Slot as isize
            && self.slot.view.try_borrow().ok().and_then(|view| view.as_ref()?.find_visit(self.body))
                .as_ref() == Some(&self.visit)
    }

    fn owns(&self, w: Hwnd, id: u64) -> bool {
        self.handle.get() == w && self.revision.owns(id)
    }

    unsafe fn search(&self, w: Hwnd, back: bool, id: u64) -> &'static str {
        let mut text = [0u16; input::EDIT_LIMIT + 1];
        if !query(GetDlgItem(w, ENTRY), &mut text).is_some_and(input::valid_wide) {
            return "Enter 1 to 256 characters.";
        }
        if !self.owns(w, id) { return ""; }
        let h = self.body;
        let mut active = Range::default();
        SendMessageW(h, 0x434, 0, (&raw mut active) as isize); // EM_EXGETSEL
        if !self.owns(w, id) { return ""; }
        let query = [2u32 | 8, 1200]; // GTL_PRECISE | GTL_NUMCHARS, native positions.
        let len = SendMessageW(h, 0x45f, query.as_ptr() as usize, 0);
        let Ok(len) = i32::try_from(len) else { return "Cannot read message."; };
        if active.start < 0 || active.end > len || active.end < active.start { return "Cannot read message."; }
        for pass in FindPass::plan(active.start != active.end) {
            let bounds = if pass == FindPass::Selection { (active.start, active.end) } else { (0, len) };
            let start = pass.origin(back, bounds);
            let mut find = FindText {
                range: Range { start, end: if back { 0 } else { -1 } },
                text: text.as_ptr(), found: Range::default(),
            };
            if !self.owns(w, id) { return ""; }
            // EM_FINDTEXTEXW, FR_DOWN for forward, native case-insensitive matching.
            if SendMessageW(h, 0x47c, usize::from(!back), (&raw mut find) as isize) < 0 { continue; }
            let Range { start, end } = find.found;
            if start < 0 || end <= start || end > len || !self.owns(w, id) || !self.current() || !self.owns(w, id) {
                return "Message changed.";
            }
            SendMessageW(h, 0x437, 0, (&raw const find.found) as isize); // EM_EXSETSEL
            if !self.owns(w, id) || !self.current() || !self.owns(w, id) { return ""; }
            SendMessageW(h, 0x43f, 0, 0); // EM_HIDESELECTION(FALSE) while dialog holds focus.
            if !self.owns(w, id) { return ""; }
            SendMessageW(h, 0xb7, 0, 0); // EM_SCROLLCARET
            return if pass == FindPass::Wrapped { "Wrapped" } else { "" };
        }
        "No match"
    }
}

unsafe extern "system" fn dialog(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    if msg == WM_INITDIALOG {
        SetWindowLongPtrW(w, GWLP_USERDATA, lp);
        let form = &*(lp as *const Form<'_>);
        form.handle.set(w);
    }
    let Some(form) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Form<'_>).as_ref() else { return 0 };
    if msg == WM_DESTROY {
        if form.handle.get() == w { form.handle.set(0); }
        SetWindowLongPtrW(w, GWLP_USERDATA, 0);
        return 0;
    }
    if form.handle.get() != w { return 0; }
    if let Some(result) = appearance(w, msg, wp, &form.handle, &form.colors) { return result; }
    if msg == WM_INITDIALOG {
        SendMessageW(GetDlgItem(w, ENTRY), 0xc5, input::EDIT_LIMIT, 0); // EM_SETLIMITTEXT
        let mut area = Rect::default();
        let mut rect = Rect::default();
        if GetWindowRect(form.owner, &mut area) != 0 && GetWindowRect(w, &mut rect) != 0 {
            if let Some(work) = monitor_work_area(form.owner) {
                let x = (area.right - (rect.right - rect.left)).min(work.right - (rect.right - rect.left)).max(work.left);
                let y = area.top.min(work.bottom - (rect.bottom - rect.top)).max(work.top);
                SetWindowPos(w, 0, x, y, 0, 0, 1 | 4 | 16);
            }
        }
        return 1;
    }
    if msg == WM_CLOSE || (msg == WM_COMMAND && wp == 2) {
        retire(&form.handle);
        return 1;
    }
    if msg != WM_COMMAND { return 0; }
    if wp & 0xffff == ENTRY as usize && wp >> 16 == 0x300 {
        form.revision.advance();
        SetWindowTextW(GetDlgItem(w, NOTE), wide("").as_ptr());
        return 1;
    }
    if !matches!(wp, NEXT | PREVIOUS) || (lp != 0 && lp != GetDlgItem(w, wp as i32))
        || GetActiveWindow() != w || form.busy.replace(true) { return 0; }
    if !form.current() { retire(&form.handle); return 1; }
    let id = form.revision.advance();
    let note = form.search(w, wp == PREVIOUS, id);
    if form.owns(w, id) { SetWindowTextW(GetDlgItem(w, NOTE), wide(note).as_ptr()); }
    form.busy.set(false);
    1
}
