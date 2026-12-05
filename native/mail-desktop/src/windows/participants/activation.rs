//! Real push buttons keep the native accessible action and caption. Only their
//! paint changes: the reader header shows text on its own surface, not a card.
use crate::windows::{
    api::*, surface::{Role, Surfaces}, theme::Theme,
};
use std::ptr;

type Subclass = unsafe extern "system" fn(Hwnd, u32, usize, isize, usize, usize) -> isize;
#[link(name = "comctl32")]
unsafe extern "system" {
    fn SetWindowSubclass(h: Hwnd, proc: Subclass, id: usize, data: usize) -> i32;
    fn DefSubclassProc(h: Hwnd, msg: u32, w: usize, l: isize) -> isize;
    fn RemoveWindowSubclass(h: Hwnd, proc: Subclass, id: usize) -> i32;
}
#[link(name = "user32")]
unsafe extern "system" {
    fn GetWindowTextW(h: Hwnd, out: *mut u16, size: i32) -> i32;
    fn GetWindowTextLengthW(h: Hwnd) -> i32;
    fn DrawTextW(dc: isize, text: *const u16, len: i32, area: *mut Rect, flags: u32) -> i32;
    fn DrawFocusRect(dc: isize, area: *const Rect) -> i32;
    fn SetCursor(cursor: isize) -> isize;
}
#[link(name = "gdi32")]
unsafe extern "system" {
    fn SelectObject(dc: isize, item: isize) -> isize;
}

pub(crate) unsafe fn create(root: Hwnd, id: u16) -> Result<Hwnd, String> {
    let button = CreateWindowExW(0, wide("BUTTON").as_ptr(), wide("").as_ptr(),
        WS_CHILD | WS_TABSTOP | 0xb /* BS_OWNERDRAW */, 0, 0, 1, 1, root, id as isize,
        GetModuleHandleW(ptr::null()), ptr::null_mut());
    if button == 0 { return Err(last_error("Create message header button")); }
    if SetWindowSubclass(button, input, 1, 0) == 0 {
        let error = last_error("Attach message header input");
        DestroyWindow(button);
        return Err(error);
    }
    Ok(button)
}

unsafe extern "system" fn input(h: Hwnd, msg: u32, w: usize, l: isize, id: usize, _: usize) -> isize {
    const RETURN: usize = 13;
    match (msg, w) {
        // IsDialogMessage must deliver Enter to this button, not the dialog default.
        (0x87, RETURN) => DefSubclassProc(h, msg, w, l) | 4, // DLGC_WANTMESSAGE
        (WM_KEYDOWN, RETURN) => {
            if l & (1 << 30) == 0 { SendMessageW(h, 0xf5, 0, 0); } // BM_CLICK, once per press.
            0
        }
        (0x101 | 0x102, RETURN) => 0, // WM_KEYUP / WM_CHAR: no duplicate action or bell.
        (0x20, _) if l as u16 == 1 => { // WM_SETCURSOR / HTCLIENT
            SetCursor(LoadCursorW(0, 32649usize as *const u16)); // IDC_HAND
            1
        }
        (WM_NCDESTROY, _) => {
            RemoveWindowSubclass(h, input, id);
            DefSubclassProc(h, msg, w, l)
        }
        _ => DefSubclassProc(h, msg, w, l), // Native Space, mouse, accessibility and focus.
    }
}

#[repr(C)]
struct DrawItem {
    kind: u32, id: u32, index: u32, action: u32, state: u32,
    button: Hwnd, dc: isize, rect: Rect, data: usize,
}

// The system owns the full accessible caption. Keep ordinary paints allocation-
// free; an exceptionally long header needs no more than the store's bounded text.
unsafe fn paint_caption(button: Hwnd, dc: isize, area: &mut Rect, rtl: bool) {
    const INLINE: usize = 256;
    let length = GetWindowTextLengthW(button).clamp(0, 8192) as usize;
    if length == 0 { return; }
    let mut short = [0u16; INLINE];
    let mut long;
    let buf = if length < INLINE { &mut short[..] } else {
        long = vec![0; length + 1]; long.as_mut_slice()
    };
    let mut n = GetWindowTextW(button, buf.as_mut_ptr(), buf.len() as i32).max(0) as usize;
    // Avoid a broken surrogate when a caption was capped or changed during paint.
    if n > 0 && (0xd800..=0xdbff).contains(&buf[n - 1]) { n -= 1; }
    let flags = 4 | 0x20 | 0x800 | 0x8000; // VCENTER | SINGLELINE | NOPREFIX | END_ELLIPSIS.
    DrawTextW(dc, buf.as_ptr(), n as i32, area, flags | if rtl { 2 | 0x20000 } else { 0 });
}

pub(crate) unsafe fn draw_item(l: isize, id: u16,
                              theme: &Theme, surfaces: &Surfaces, rtl: bool) -> bool {
    let Some(item) = (l as *const DrawItem).as_ref() else { return false; };
    if item.kind != 4 || item.id != u32::from(id) {
        return false;
    }
    let pressed = item.state & 1 != 0; // ODS_SELECTED
    surfaces.fill(item.dc, &item.rect, if pressed { Role::Selected } else { Role::Base });
    let dpi = GetDpiForWindow(item.button).max(96);
    let pad = ((dpi as u64 * 4 + 48) / 96) as i32;
    let mut area = item.rect;
    area.left = area.left.saturating_add(pad).min(area.right);
    area.right = area.right.saturating_sub(pad).max(area.left);
    let font = SendMessageW(item.button, 0x31, 0, 0); // WM_GETFONT
    let prev_font = if font != 0 { SelectObject(item.dc, font) } else { 0 };
    let old_mode = SetBkMode(item.dc, 1);
    let old_fg = SetTextColor(item.dc, if pressed { theme.accent_text } else { theme.text });
    paint_caption(item.button, item.dc, &mut area, rtl);
    if item.state & (0x10 | 0x200) == 0x10 { DrawFocusRect(item.dc, &item.rect); }
    SetTextColor(item.dc, old_fg);
    SetBkMode(item.dc, old_mode);
    if prev_font != 0 && prev_font != -1 { SelectObject(item.dc, prev_font); }
    true
}
