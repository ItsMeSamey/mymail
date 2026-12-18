//! Explicit activation for the native message list and the current folder rail row.
use super::api::{last_error, GetClientRect, GetFocus, GetWindowLongPtrW, Hwnd, Rect, SendMessageW,
    SetWindowLongPtrW, GWLP_USERDATA, LB_GETCURSEL, WM_KEYDOWN, WM_NCDESTROY};
use std::sync::atomic::{AtomicIsize, Ordering};

pub(super) const ACTIVATE: u32 = 0x8040;
const LB_GETITEMRECT: u32 = 0x0198;
const VK_RETURN: usize = 0x0d;
const MESSAGES: usize = 1;
const FOLDERS: usize = 2;
type Subclass = unsafe extern "system" fn(Hwnd, u32, usize, isize, usize, usize) -> isize;

#[link(name = "comctl32")]
unsafe extern "system" {
    fn SetWindowSubclass(h: Hwnd, proc: Subclass, id: usize, data: usize) -> i32;
    fn RemoveWindowSubclass(h: Hwnd, proc: Subclass, id: usize) -> i32;
    fn DefSubclassProc(h: Hwnd, msg: u32, w: usize, l: isize) -> isize;
}
#[link(name = "user32")]
unsafe extern "system" {
    fn GetParent(h: Hwnd) -> Hwnd;
    fn PostMessageW(h: Hwnd, msg: u32, w: usize, l: isize) -> i32;
}

pub(super) fn attach(list: Hwnd) -> Result<(), String> {
    if unsafe { SetWindowSubclass(list, events, MESSAGES, 0) } == 0 {
        return Err(last_error("Attach message-list interaction"));
    }
    Ok(())
}
pub(super) fn attach_rail(list: Hwnd) -> Result<(), String> {
    if unsafe { SetWindowSubclass(list, events, FOLDERS, 0) } == 0 {
        return Err(last_error("Attach folder-list interaction"));
    }
    Ok(())
}

// The stock list's application data identifies the current feed interaction, including
// across HWND reuse. No message ID or Rust pointer travels in a queued activation.
pub(super) unsafe fn unbind(list: Hwnd) {
    SetWindowLongPtrW(list, GWLP_USERDATA, 0);
}

pub(super) unsafe fn bind(list: Hwnd) -> Result<(), String> {
    static NEXT: AtomicIsize = AtomicIsize::new(1);
    let generation = NEXT.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |n| n.checked_add(1))
        .map_err(|_| {
            unbind(list);
            "Reopen Mail to display more messages.".to_owned()
        })?;
    SetWindowLongPtrW(list, GWLP_USERDATA, generation);
    Ok(())
}

pub(super) unsafe fn is_current(list: Hwnd, index: usize, generation: isize) -> bool {
    generation != 0 && generation == GetWindowLongPtrW(list, GWLP_USERDATA)
        && usize::try_from(SendMessageW(list, LB_GETCURSEL, 0, 0)) == Ok(index)
}

// LB_GETCURSEL identifies the keyboard caret in this single-select list, but
// independent scrollbar browsing can leave that item completely offscreen.
pub(super) unsafe fn focused_row_bounds(list: Hwnd, index: usize) -> Option<(Rect, Rect)> {
    if GetFocus() != list || GetWindowLongPtrW(list, GWLP_USERDATA) == 0
        || usize::try_from(SendMessageW(list, LB_GETCURSEL, 0, 0)).ok() != Some(index) { return None; }
    let (mut row, mut client) = (Rect::default(), Rect::default());
    if GetClientRect(list, &mut client) == 0 || client.right <= client.left || client.bottom <= client.top
        || SendMessageW(list, LB_GETITEMRECT, index, (&mut row as *mut Rect) as isize) < 0
        || row.bottom <= row.top { return None; }
    Some((row, client))
}

unsafe fn selected_at(list: Hwnd, point: Option<isize>) -> Option<usize> {
    let index = usize::try_from(SendMessageW(list, LB_GETCURSEL, 0, 0)).ok()?;
    if let Some(p) = point {
        let (x, y) = (p as i16 as i32, (p >> 16) as i16 as i32);
        let contains = |r: &Rect| x >= r.left && x < r.right && y >= r.top && y < r.bottom;
        let mut rect = Rect::default();
        if GetClientRect(list, &mut rect) == 0 || !contains(&rect) { return None; }
        if SendMessageW(list, LB_GETITEMRECT, index, (&mut rect as *mut Rect) as isize) < 0
            || !contains(&rect) { return None; }
    }
    Some(index)
}
unsafe fn activate(list: Hwnd, generation: isize, point: Option<isize>) {
    if generation == 0 { return; }
    let Some(index) = selected_at(list, point) else { return };
    let parent = GetParent(list);
    if parent != 0 { PostMessageW(parent, ACTIVATE, index, generation); }
}

unsafe extern "system" fn events(list: Hwnd, msg: u32, w: usize, l: isize, id: usize, press: usize) -> isize {
    match msg {
        0x0201 | 0x0203 => { // WM_LBUTTONDOWN / WM_LBUTTONDBLCLK
            // A new folder is opened by the native selection change. Only a
            // first press on the already selected row is a separate reopen.
            let generation = if id == FOLDERS && (msg != 0x0201 || selected_at(list, Some(l)).is_none()) {
                0
            } else { GetWindowLongPtrW(list, GWLP_USERDATA) };
            SetWindowSubclass(list, events, id, generation as usize);
            DefSubclassProc(list, msg, w, l)
        }
        0x0202 => { // WM_LBUTTONUP: let the native control finish its selection/capture first.
            SetWindowSubclass(list, events, id, 0);
            let result = DefSubclassProc(list, msg, w, l);
            if press as isize == GetWindowLongPtrW(list, GWLP_USERDATA) {
                activate(list, press as isize, Some(l));
            }
            result
        }
        0x001f | 0x0215 => { // WM_CANCELMODE / WM_CAPTURECHANGED
            SetWindowSubclass(list, events, id, 0);
            DefSubclassProc(list, msg, w, l)
        }
        0x0087 if w == VK_RETURN && (id != FOLDERS || !super::modified_key()) => DefSubclassProc(list, msg, w, l) | 4,
        WM_KEYDOWN if w == VK_RETURN && (id != FOLDERS || (!super::modified_key() && super::api::GetFocus() == list)) => {
            if l & (1 << 30) == 0 { // Ignore native auto-repeat.
                activate(list, GetWindowLongPtrW(list, GWLP_USERDATA), None);
            }
            0
        }
        0x0102 if w == VK_RETURN && (id != FOLDERS || !super::modified_key()) => 0,
        WM_NCDESTROY => {
            RemoveWindowSubclass(list, events, id);
            DefSubclassProc(list, msg, w, l)
        }
        _ => DefSubclassProc(list, msg, w, l),
    }
}
