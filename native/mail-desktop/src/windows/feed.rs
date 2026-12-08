//! Explicit activation for a single-selection message list. Selection alone is
//! navigation (notably when using arrow keys), not a request to open the reader.
use super::api::{last_error, GetClientRect, GetWindowLongPtrW, Hwnd, Rect, SendMessageW,
    SetWindowLongPtrW, GWLP_USERDATA, LB_GETCURSEL, WM_KEYDOWN, WM_NCDESTROY};
use std::sync::atomic::{AtomicIsize, Ordering};

pub(super) const ACTIVATE: u32 = 0x8040;
const LB_GETITEMRECT: u32 = 0x0198;
const VK_RETURN: usize = 0x0d;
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
    if unsafe { SetWindowSubclass(list, events, 1, 0) } == 0 {
        return Err(last_error("Attach message-list interaction"));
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

unsafe fn activate(list: Hwnd, generation: isize, point: Option<isize>) {
    if generation == 0 { return; }
    let index = SendMessageW(list, LB_GETCURSEL, 0, 0);
    if index < 0 { return; }
    if let Some(p) = point {
        let (x, y) = (p as i16 as i32, (p >> 16) as i16 as i32);
        let contains = |r: &Rect| x >= r.left && x < r.right && y >= r.top && y < r.bottom;
        let mut rect = Rect::default();
        if GetClientRect(list, &mut rect) == 0 || !contains(&rect) { return; }
        if SendMessageW(list, LB_GETITEMRECT, index as usize, (&mut rect as *mut Rect) as isize) < 0
            || !contains(&rect) { return; }
    }
    let parent = GetParent(list);
    if parent != 0 { PostMessageW(parent, ACTIVATE, index as usize, generation); }
}

unsafe extern "system" fn events(list: Hwnd, msg: u32, w: usize, l: isize, id: usize, press: usize) -> isize {
    match msg {
        0x0201 | 0x0203 => { // WM_LBUTTONDOWN / WM_LBUTTONDBLCLK
            let generation = GetWindowLongPtrW(list, GWLP_USERDATA);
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
        0x0087 if w == VK_RETURN => DefSubclassProc(list, msg, w, l) | 4, // DLGC_WANTMESSAGE
        WM_KEYDOWN if w == VK_RETURN => {
            if l & (1 << 30) == 0 { // Ignore native auto-repeat.
                activate(list, GetWindowLongPtrW(list, GWLP_USERDATA), None);
            }
            0
        }
        0x0102 if w == VK_RETURN => 0, // the translated WM_CHAR must not beep or search
        WM_NCDESTROY => {
            RemoveWindowSubclass(list, events, id);
            DefSubclassProc(list, msg, w, l)
        }
        _ => DefSubclassProc(list, msg, w, l),
    }
}
