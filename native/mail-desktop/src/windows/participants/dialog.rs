//! Owned Windows dialog for reading and copying headers. Addresses are plain text.
#[path = "dialog/name.rs"]
mod name;
use super::super::{
    api::*,
    fonts::MessageFont,
    prefs,
    surface::{Role, Surfaces},
    theme::Theme,
    SetDCBrushColor,
};
use std::{
    cell::{Cell, RefCell},
    ptr,
};

const INIT: u32 = 0x0110;
const DETAILS: i32 = 10;
const CLOSE: i32 = 1; // IDOK; Escape sends IDCANCEL.

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxIndirectParamW(
        instance: isize,
        template: *const u16,
        owner: Hwnd,
        proc: WndProc,
        param: isize,
    ) -> isize;
    fn GetPropW(window: Hwnd, name: *const u16) -> Hwnd;
    fn SetPropW(window: Hwnd, name: *const u16, value: Hwnd) -> i32;
    fn RemovePropW(window: Hwnd, name: *const u16) -> Hwnd;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn MonitorFromWindow(window: Hwnd, flags: u32) -> isize;
    fn GetMonitorInfoW(monitor: isize, info: *mut MonitorInfo) -> i32;
    fn GetWindowRect(window: Hwnd, rect: *mut Rect) -> i32;
}

#[repr(C)]
struct MonitorInfo {
    size: u32,
    bounds: Rect,
    work: Rect,
    flags: u32,
}

// A standard DWORD-aligned DLGTEMPLATE, followed by empty menu, class and
// title. Controls and translated text are created on WM_INITDIALOG.
#[repr(align(4))]
struct Template([u16; 12]);
const TEMPLATE: Template = Template([0x0880, 0x80cc, 0, 0, 0, 0, 0, 248, 150, 0, 0, 0]);

struct Dialog<'a> {
    owner: Hwnd,
    title: &'a str,
    close: &'a str,
    body: &'a str,
    surfaces: &'a RefCell<Surfaces>,
    colors: Cell<Theme>,
    metrics: Cell<Metrics>,
    font: RefCell<MessageFont>,
    accessible: Cell<Option<name::Name>>,
    failure: RefCell<Option<String>>,
}

// The stock multiline EDIT expects CRLF. Do not reparse the envelope or
// double existing CRLF pairs. Display NUL safely instead of truncating the rest.
fn text(value: &str) -> Vec<u16> {
    let mut out = Vec::with_capacity(value.len().saturating_add(1));
    let mut prev = 0;
    for ch in value.encode_utf16() {
        if ch == 10 && prev != 13 {
            out.push(13);
        }
        out.push(if ch == 0 { 0xfffd } else { ch });
        prev = ch;
    }
    out.push(0);
    out
}

/// Called after releasing the main view borrow. The native dialog manager
/// owns the modal loop, owner disable/enable and focus restoration.
pub(super) fn show(
    owner: Hwnd,
    title: &str,
    close: &str,
    body: &str,
    surfaces: &RefCell<Surfaces>,
) -> Result<(), String> {
    let state = Dialog {
        owner,
        title,
        close,
        body,
        surfaces,
        colors: Cell::new(Theme::read()),
        metrics: Cell::default(),
        font: RefCell::default(),
        accessible: Cell::default(),
        failure: RefCell::default(),
    };
    let result = unsafe {
        DialogBoxIndirectParamW(
            GetModuleHandleW(ptr::null()),
            TEMPLATE.0.as_ptr(),
            owner,
            dialog_proc,
            &state as *const _ as isize,
        )
    };
    if let Some(error) = state.failure.into_inner() {
        return Err(error);
    }
    if result != 1 {
        return Err(last_error("Display message details"));
    }
    Ok(())
}

const PROP: &str = "SmallThingz.Mail.MessageDetails.Dialog";

/// Invalidate just the modal created for this owner if its message changed.
pub(super) fn close_if_showing(owner: Hwnd) {
    unsafe {
        let dialog = GetPropW(owner, wide(PROP).as_ptr());
        if dialog != 0 {
            EndDialog(dialog, 1);
        }
    }
}

fn px(dips: i32, dpi: u32) -> i32 {
    (i64::from(dips) * i64::from(dpi) / 96) as i32
}

unsafe fn position(w: Hwnd, owner: Hwnd) {
    let mut info = MonitorInfo {
        size: size_of::<MonitorInfo>() as u32,
        bounds: Rect::default(),
        work: Rect::default(),
        flags: 0,
    };
    if GetMonitorInfoW(MonitorFromWindow(owner, 2), &mut info) == 0 {
        return;
    }
    let mut anchor = Rect::default();
    if GetWindowRect(owner, &mut anchor) == 0 {
        anchor = info.work;
    }
    let dpi = GetDpiForWindow(owner).max(96);
    let r = info.work;
    let width = px(460, dpi).min(r.right - r.left);
    let height = px(320, dpi).min(r.bottom - r.top);
    if width <= 0 || height <= 0 {
        return;
    }
    let x = (anchor.left + (anchor.right - anchor.left - width) / 2).clamp(r.left, r.right - width);
    let y =
        (anchor.top + (anchor.bottom - anchor.top - height) / 2).clamp(r.top, r.bottom - height);
    SetWindowPos(w, 0, x, y, width, height, SWP_NOZORDER | SWP_NOACTIVATE);
}

unsafe fn controls(w: Hwnd) -> [Hwnd; 2] {
    [GetDlgItem(w, DETAILS), GetDlgItem(w, CLOSE)]
}

#[derive(Clone, Copy, Default)]
struct Metrics {
    pad: i32,
    button_w: i32,
    button_h: i32,
    rtl: bool,
}

unsafe fn layout(w: Hwnd, s: &Dialog<'_>) {
    let mut r = Rect::default();
    if GetClientRect(w, &mut r) == 0 {
        return;
    }
    let [edit, button] = controls(w);
    if edit == 0 || button == 0 {
        return;
    }
    let m = s.metrics.get();
    let pad = m.pad.min(r.right / 4).min(r.bottom / 4);
    let width = r.right - 2 * pad;
    let bw = m.button_w.min(width);
    let bh = m.button_h.min(r.bottom - 2 * pad);
    let side = if m.rtl { pad } else { r.right - pad - bw };
    MoveWindow(edit, pad, pad, width, (r.bottom - 3 * pad - bh).max(0), 1);
    MoveWindow(button, side, r.bottom - pad - bh, bw, bh, 1);
}

unsafe fn style(w: Hwnd, s: &Dialog<'_>) {
    let children = controls(w);
    if children.iter().all(|h| *h != 0) {
        if let Ok(mut font) = s.font.try_borrow_mut() {
            font.refresh(GetDpiForWindow(w).max(96), &children);
        }
        let dpi = GetDpiForWindow(w).max(96);
        let pad = px(10, dpi);
        let mut ideal = Point::default();
        SendMessageW(children[1], 0x1601, 0, &mut ideal as *mut Point as isize); // BCM_GETIDEALSIZE
        s.metrics.set(Metrics {
            pad,
            button_w: ideal.x.saturating_add(pad).max(px(80, dpi)),
            button_h: ideal
                .y
                .max(px((28.0 * prefs::text_scale()).ceil() as i32, dpi)),
            rtl: prefs::rtl(),
        });
        for h in children {
            InvalidateRect(h, ptr::null(), 1);
        }
    }
    s.colors.get().apply_title_bar(w);
    layout(w, s);
    InvalidateRect(w, ptr::null(), 1);
}

unsafe extern "system" fn dialog_proc(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    if msg == INIT {
        SetWindowLongPtrW(w, GWLP_USERDATA, lp);
    }
    let Some(s) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Dialog<'_>).as_ref() else {
        return 0;
    };
    match msg {
        INIT => {
            let property = wide(PROP);
            if GetPropW(s.owner, property.as_ptr()) != 0 || SetPropW(s.owner, property.as_ptr(), w) == 0 {
                *s.failure.borrow_mut() = Some("Cannot attach message details to the Mail window.".into());
                EndDialog(w, 0);
                return 1;
            }
            SetWindowTextW(w, wide(s.title).as_ptr());
            let module = GetModuleHandleW(ptr::null());
            let edit = CreateWindowExW(if prefs::rtl() {0x2000 /* WS_EX_RTLREADING */} else {0},
                wide("EDIT").as_ptr(), ptr::null(), WS_CHILD | WS_VISIBLE | WS_TABSTOP | WS_VSCROLL | ES_MULTILINE | ES_AUTOVSCROLL | ES_READONLY,
                0, 0, 1, 1, w, DETAILS as isize, module, ptr::null_mut());
            let button = CreateWindowExW(0, wide("BUTTON").as_ptr(), wide(s.close).as_ptr(),
                WS_CHILD | WS_VISIBLE | WS_TABSTOP | 1, // BS_DEFPUSHBUTTON
                0, 0, 1, 1, w, CLOSE as isize, module, ptr::null_mut());
            if edit == 0 || button == 0 || SetWindowTextW(edit, text(s.body).as_ptr()) == 0 {
                *s.failure.borrow_mut() = Some(last_error("Populate message details"));
                EndDialog(w, 0);
                return 1;
            }
            s.accessible.set(name::Name::attach(edit, &wide(s.title)));
            position(w, s.owner);
            style(w, s);
            SetFocus(edit);
            SendMessageW(edit, 0x00b1, 0, 0); // EM_SETSEL: caret at start.
            0 // Return FALSE because focus was set explicitly.
        }
        WM_DESTROY => { s.accessible.take(); 0 }
        WM_SIZE => { layout(w, s); 1 }
        WM_DPICHANGED => {
            if let Some(r) = (lp as *const Rect).as_ref() {
                SetWindowPos(w, 0, r.left, r.top, r.right-r.left, r.bottom-r.top, SWP_NOZORDER | SWP_NOACTIVATE);
            }
            style(w, s);
            1
        }
        m if Theme::is_change_message(m) => {
            let colors = Theme::read();
            if let Ok(mut surface) = s.surfaces.try_borrow_mut() { surface.retheme(&colors); }
            s.colors.set(colors);
            style(w, s); 0
        }
        WM_CTLCOLOREDIT | WM_CTLCOLORSTATIC | 0x0136 /* WM_CTLCOLORDLG */ => {
            let colors = s.colors.get();
            let dc = wp as isize;
            SetTextColor(dc, colors.text);
            SetBkColor(dc, colors.background);
            if msg == 0x0136 && !colors.high_contrast {
                if let Ok(surface) = s.surfaces.try_borrow() {
                    return surface.brush(dc, Role::Base);
                }
            }
            SetDCBrushColor(dc, colors.background);
            GetStockObject(18) // The DC_BRUSH is stock, never released by us.
        }
        WM_COMMAND if wp >> 16 == 0 && matches!(wp as u16, 1 | 2) => { EndDialog(w, 1); 1 }
        WM_CLOSE => { EndDialog(w, 1); 1 }
        WM_NCDESTROY => {
            let property = wide(PROP);
            if GetPropW(s.owner, property.as_ptr()) == w { RemovePropW(s.owner, property.as_ptr()); }
            SetWindowLongPtrW(w, GWLP_USERDATA, 0);
            0
        }
        _ => 0
    }
}

#[cfg(test)]
mod tests {
    use super::text;
    #[test]
    fn edit_keeps_headers_selectable_without_extra_cr_or_early_termination() {
        let result = text("From: A\r\nTo: 東京\0Z\nCc: B");
        assert_eq!(
            String::from_utf16(&result[..result.len() - 1]).unwrap(),
            "From: A\r\nTo: 東京�Z\r\nCc: B"
        );
        assert_eq!(result.last(), Some(&0));
    }
}
