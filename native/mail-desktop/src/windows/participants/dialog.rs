//! Host the shared reader-details controls in a modal bound to this Mail window.
use smallthingz_native_ui::mail::windows::reader_details::{self, Controls};
use super::super::{
    api::*,
    fonts::MessageFont,
    prefs,
    surface::{Role, Surfaces},
    theme::Theme,
    SetDCBrushColor,
};
use std::{
    cell::{Cell, OnceCell, RefCell},
    ptr,
};

const INIT: u32 = 0x0110;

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
    controls: OnceCell<Controls>,
    font: RefCell<MessageFont>,
    failure: RefCell<Option<String>>,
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
        controls: OnceCell::new(),
        font: RefCell::default(),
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

unsafe fn style(w: Hwnd, s: &Dialog<'_>) {
    if let Some(controls) = s.controls.get() {
        let dpi = GetDpiForWindow(w).max(96);
        let children = controls.hwnds();
        if children[0] != 0 {
            if let Ok(mut font) = s.font.try_borrow_mut() {
                font.refresh(dpi, &children);
            }
            controls.refresh_metrics(dpi, prefs::text_scale(), prefs::rtl());
            controls.layout();
            for child in controls.hwnds().into_iter().filter(|&child| child != 0) {
                InvalidateRect(child, ptr::null(), 1);
            }
        }
    }
    s.colors.get().apply_title_bar(w);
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
            let mounted = match reader_details::mount(w, s.title, s.close, s.body, prefs::rtl()) {
                Ok(controls) => controls,
                Err(error) => {
                    *s.failure.borrow_mut() = Some(error);
                    EndDialog(w, 0);
                    return 1;
                }
            };
            // WM_INITDIALOG runs once. The children belong to the dialog manager.
            if let Err(duplicate) = s.controls.set(mounted) {
                duplicate.retire();
                EndDialog(w, 0);
                return 1;
            }
            reader_details::position(w, s.owner);
            style(w, s);
            if let Some(controls) = s.controls.get() { controls.focus_body(); }
            0 // We assigned focus explicitly.
        }
        WM_DESTROY => {
            // Unpublish accessibility while the child HWNDs are still valid.
            if let Some(controls) = s.controls.get() { controls.retire(); }
            0
        }
        WM_SIZE => {
            if let Some(controls) = s.controls.get() { controls.layout(); }
            1
        }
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
            // Leave the native button and any OS-owned child to their default theme.
            if msg != 0x0136 && !s.controls.get().is_some_and(|c| c.hwnds()[0] == lp) {
                return 0;
            }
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
