//! Native folder search. The dialog pumps messages while open: release
//! the owner slot before entering it, and rebind the hit after it returns.
use super::{api::*, GetActiveWindow, Slot, Theme};
use crate::{reader_navigation::Target, store::search::{input, Search, CHANGED, INVALID}};
use std::{cell::{Cell, RefCell}, ptr, rc::Rc};
use ::windows::Win32::UI::WindowsAndMessaging::WM_INITDIALOG;

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxParamW(instance: isize, id: *const u16, owner: Hwnd, proc: WndProc, data: isize) -> isize;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
    fn EnableWindow(window: Hwnd, enabled: i32) -> i32;
    fn SetTimer(window: Hwnd, id: usize, millis: u32, callback: Option<unsafe extern "system" fn(Hwnd, u32, usize, u32)>) -> usize;
    fn KillTimer(window: Hwnd, id: usize) -> i32;
}

const DIALOG: usize = 4401;
const ENTRY: i32 = 411;
const LIST: i32 = 412;
const NOTE: i32 = 413;
const MORE: i32 = 414;
const OPEN: i32 = 415;
const WM_TIMER: u32 = 0x113;

// Posted Windows messages are delivered on the window's UI thread, even
// across component teardown. Never recycle a timer ID on that thread.
thread_local! { static LAST_SLICE: Cell<usize> = const { Cell::new(0) }; }

#[derive(Default)]
struct SliceTimer(Cell<Option<usize>>);

impl SliceTimer {
    fn arm(&self) -> Option<usize> {
        if self.0.get().is_some() { return None; }
        let id = LAST_SLICE.with(|last| {
            let id = last.get().checked_add(1)?;
            last.set(id);
            Some(id)
        })?;
        self.0.set(Some(id));
        Some(id)
    }

    fn accepts(&self, id: usize) -> bool { self.0.get() == Some(id) }

    fn retire(&self) -> Option<usize> { self.0.take() }
}

struct Form<'a> {
    slot: &'a Slot,
    owner: Hwnd,
    feed: Hwnd,
    handle: Rc<Cell<Hwnd>>,
    colors: Cell<Theme>,
    busy: Cell<bool>,
    edited: Cell<bool>,
    timer: SliceTimer,
    search: RefCell<Search>,
    chosen: Cell<Option<usize>>,
}

pub(super) unsafe fn run(slot: &Slot, owner: Hwnd, feed: Hwnd, handle: Rc<Cell<Hwnd>>, search: Search) {
    let form = Form { slot, owner, feed, handle, search: RefCell::new(search),
        colors: Cell::new(slot.palette.get()), busy: Cell::new(false), edited: Cell::new(false),
        timer: SliceTimer::default(), chosen: Cell::new(None) };
    let result = DialogBoxParamW(GetModuleHandleW(ptr::null()), DIALOG as _, owner, dialog, &form as *const _ as isize);
    // WM_DESTROY retires only this dialog, not a replacement on the same owner.
    if form.handle.get() != 0 || !form.attached() || result == 2 { return; }
    if result == 1 {
        if let Some(index) = form.chosen.get() {
            if let Ok(mut guard) = slot.view.try_borrow_mut() {
                if let Some(view) = guard.as_mut() {
                    if view.search_app(feed).is_some() && Rc::ptr_eq(&form.handle, &view.find_dialog)
                        && view.open_target(Target::Hit(&form.search.borrow(), index)) { return; }
                }
            }
        }
    }
    if form.attached() { MessageBoxW(owner, wide(CHANGED).as_ptr(), wide("Email").as_ptr(), 0x10); }
}

impl Form<'_> {
    unsafe fn attached(&self) -> bool {
        GetWindowLongPtrW(self.owner, GWLP_USERDATA) == self.slot as *const Slot as isize
    }

    unsafe fn current(&self, w: Hwnd) -> bool {
        self.handle.get() == w && self.attached()
            && GetWindowLongPtrW(w, GWLP_USERDATA) == self as *const Form<'_> as isize
    }

    unsafe fn stop_timer(&self, w: Hwnd) {
        if let Some(id) = self.timer.retire() { KillTimer(w, id); }
    }

    unsafe fn reset(&self, w: Hwnd) -> bool {
        if !self.current(w) { return false; }
        self.stop_timer(w);
        EnableWindow(GetDlgItem(w, OPEN), 0);
        if !self.current(w) { return false; }
        EnableWindow(GetDlgItem(w, MORE), 0);
        if !self.current(w) { return false; }
        SendMessageW(GetDlgItem(w, LIST), LB_RESETCONTENT, 0, 0);
        if !self.current(w) { return false; }
        SetWindowTextW(GetDlgItem(w, NOTE), wide("").as_ptr());
        self.current(w)
    }

    unsafe fn finish(&self, w: Hwnd) {
        if self.edited.replace(false) { self.reset(w); }
        self.edited.set(false);
        self.busy.set(false);
    }

    unsafe fn start(&self, w: Hwnd, more: bool) {
        let original = self.search.borrow().query_revision();
        if !self.reset(w) || self.search.borrow().query_revision() != original { return; }
        let mut buf = [0u16; input::EDIT_LIMIT + 1];
        let text = super::reader_find::query(GetDlgItem(w, ENTRY), &mut buf)
            .and_then(|units| String::from_utf16(units).ok());
        if !self.current(w) || self.search.borrow().query_revision() != original { return; }
        let valid = text.is_some_and(|text| self.search.borrow_mut().start(&text, more));
        if !valid {
            self.search.borrow_mut().clear();
            SetWindowTextW(GetDlgItem(w, NOTE), wide(INVALID).as_ptr());
            return;
        }
        let (revision, status) = {
            let search = self.search.borrow();
            (search.query_revision(), search.status())
        };
        SetWindowTextW(GetDlgItem(w, NOTE), wide(status).as_ptr());
        // WM_TIMER has lower priority than input. Never post a self-sustaining
        // chain ahead of a pending edit, redraw, Cancel or window close.
        if !self.current(w) || self.search.borrow().query_revision() != revision { return; }
        let Some(id) = self.timer.arm() else { EndDialog(w, -1); return; };
        if SetTimer(w, id, 10, None) == 0 {
            self.stop_timer(w);
            EndDialog(w, -1);
        }
    }

    unsafe fn step(&self, w: Hwnd) -> Option<()> {
        if !self.search.borrow().scanning() {
            self.stop_timer(w);
            return Some(());
        }
        {
            let guard = self.slot.view.try_borrow().ok()?;
            let view = guard.as_ref()?;
            if !Rc::ptr_eq(&self.handle, &view.find_dialog) { return None; }
            if self.search.borrow_mut().step(view.search_app(self.feed)?)? { return Some(()); }
        }
        self.stop_timer(w);
        let list = GetDlgItem(w, LIST);
        let results = self.search.borrow().results()?;
        let current = || self.current(w) && self.search.borrow().owns(&results);
        for (index, label) in results.labels().enumerate() {
            if !current() { return Some(()); }
            let inserted = SendMessageW(list, LB_ADDSTRING, 0, wide(label).as_ptr() as isize);
            if !current() { return Some(()); }
            if inserted != index as isize { return None; }
        }
        if results.labels().len() != 0 {
            let selected = SendMessageW(list, LB_SETCURSEL, 0, 0);
            if !current() { return Some(()); }
            if selected != 0 { return None; }
            EnableWindow(GetDlgItem(w, OPEN), 1);
        }
        if !current() { return Some(()); }
        EnableWindow(GetDlgItem(w, MORE), i32::from(results.more()));
        if current() { SetWindowTextW(GetDlgItem(w, NOTE), wide(results.status()).as_ptr()); }
        Some(())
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
        form.stop_timer(w);
        if form.handle.get() == w { form.handle.set(0); }
        SetWindowLongPtrW(w, GWLP_USERDATA, 0);
        return 0;
    }
    if form.handle.get() != w { return 0; }
    if let Some(result) = super::reader_find::appearance(w, msg, wp, &form.handle, &form.colors) { return result; }
    if msg == WM_INITDIALOG {
        form.busy.set(true);
        SendMessageW(GetDlgItem(w, ENTRY), 0xc5, input::EDIT_LIMIT, 0);
        form.reset(w);
        form.finish(w);
        return 1;
    }
    if msg == WM_CLOSE || (msg == WM_COMMAND && wp == 2) {
        form.stop_timer(w);
        super::reader_find::retire(&form.handle);
        return 1;
    }
    let id = (wp & 0xffff) as i32;
    let event = wp >> 16;
    if msg == WM_COMMAND && id == ENTRY && event == 0x300 && lp != 0
        && lp == GetDlgItem(w, ENTRY) && form.current(w) {
        // An edit is authoritative even inside synchronous listbox/AT work.
        // Delay touching the controls until that native stack has unwound.
        form.search.borrow_mut().clear();
        form.stop_timer(w);
        form.edited.set(true);
        if !form.busy.replace(true) { form.finish(w); }
        return 1;
    }
    if !(msg == WM_COMMAND || msg == WM_TIMER && form.timer.accepts(wp)) || form.busy.replace(true) { return 0; }
    if !form.attached() {
        EndDialog(w, 2);
        return 1;
    }
    if msg == WM_TIMER {
        if form.step(w).is_none() && form.current(w) {
            form.stop_timer(w);
            EndDialog(w, -1);
        }
    } else if GetActiveWindow() == w && (lp == GetDlgItem(w, id) || (id == 1 && lp == 0)) {
        let list = GetDlgItem(w, LIST);
        if (id == OPEN && event == 0) || (id == LIST && event == 2) || (wp == 1 && GetFocus() == list) {
            let index = SendMessageW(list, LB_GETCURSEL, 0, 0) as usize;
            if form.current(w) && form.search.borrow().has_hit(index) {
                form.chosen.set(Some(index));
                EndDialog(w, 1);
            }
        } else if event == 0 && (id == 1 || (id == MORE && form.search.borrow().more())) {
            form.start(w, id == MORE);
        }
    }
    form.finish(w);
    1
}


#[cfg(test)]
mod tests {
    use super::SliceTimer;

    #[test]
    fn retired_timer_ticks_cannot_advance_a_new_query_or_reopened_dialog() {
        let first = SliceTimer::default();
        let old = first.arm().unwrap();
        assert!(first.accepts(old));
        assert_eq!(first.arm(), None);
        assert_eq!(first.retire(), Some(old));
        assert!(!first.accepts(old));

        let new = first.arm().unwrap();
        assert!(first.accepts(new));
        assert!(!first.accepts(old));
        assert_eq!(first.retire(), Some(new));

        let reopened = SliceTimer::default();
        let fresh = reopened.arm().unwrap();
        assert!(!reopened.accepts(old));
        assert!(!reopened.accepts(new));
        assert!(reopened.accepts(fresh));
    }
}
