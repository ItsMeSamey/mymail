//! Accessible, keyboard-navigable native list of folder icons. Windows owns the
//! item names; painting only replaces the visual representation, not the list.
mod tooltips;
use super::{api::*, theme::Theme};
use smallthingz_native_ui::mail::adaptive_layout::Rect as Bounds;
use smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph;
use std::{cell::Cell, ptr};

const LB_SETITEMDATA: u32 = 0x19a;
const LB_SETITEMHEIGHT: u32 = 0x1a0;
const WM_SETREDRAW: u32 = 0xb;

pub(super) struct Rail {
    window: Hwnd,
    row_height: Cell<i32>,
}

impl Rail {
    pub(super) fn new(parent: Hwnd, id: u16, label: &str) -> Result<Self, String> {
        let window = unsafe {
            CreateWindowExW(
                0,
                wide("LISTBOX").as_ptr(),
                wide(label).as_ptr(),
                WS_CHILD | WS_TABSTOP | WS_VSCROLL | LBS_NOTIFY | LBS_NOINTEGRALHEIGHT
                    | 0x10 /* LBS_OWNERDRAWFIXED */ | 0x40, /* LBS_HASSTRINGS */
                0,
                0,
                0,
                0,
                parent,
                id as isize,
                GetModuleHandleW(ptr::null()),
                ptr::null_mut(),
            )
        };
        if window == 0 {
            return Err(last_error("Create folder list"));
        }
        if let Err(error) = tooltips::install(window) {
            unsafe {
                DestroyWindow(window);
            }
            return Err(error);
        }
        Ok(Self { window, row_height: Cell::new(0) })
    }

    pub(super) fn hwnd(&self) -> Hwnd {
        self.window
    }

    pub(super) fn set_folders(
        &self,
        rows: &[(i64, String)],
        selected: Option<i64>,
    ) -> Result<(), String> {
        let send =
            |message, wparam, lparam| unsafe { SendMessageW(self.window, message, wparam, lparam) };
        // WM_SETREDRAW(TRUE) makes a hidden control visible, so skip it if hidden.
        let visible = unsafe { IsWindowVisible(self.window) } != 0;
        if visible {
            send(WM_SETREDRAW, 0, 0);
        }
        send(LB_RESETCONTENT, 0, 0);
        let mut result = Ok(());
        for (id, name) in rows {
            let index = send(LB_ADDSTRING, 0, wide(name).as_ptr() as isize);
            if index < 0 || send(LB_SETITEMDATA, index as usize, MailFolderGlyph::from_display_name(name) as isize) < 0 {
                send(LB_RESETCONTENT, 0, 0);
                result = Err("Couldn't populate the folder list".into());
                break;
            }
            if Some(*id) == selected {
                send(LB_SETCURSEL, index as usize, 0);
            }
        }
        if visible {
            send(WM_SETREDRAW, 1, 0);
            unsafe {
                InvalidateRect(self.window, ptr::null(), 1);
            }
        }
        result
    }

    pub(super) fn selected(&self) -> Option<usize> {
        usize::try_from(unsafe { SendMessageW(self.window, LB_GETCURSEL, 0, 0) }).ok()
    }

    pub(super) fn place(&self, r: Bounds) {
        unsafe {
            if r.width <= 0 || r.height <= 0 {
                ShowWindow(self.window, SW_HIDE);
                return;
            }
            let dpi = GetDpiForWindow(self.window);
            let height = if dpi == 0 { 44 } else { ((44 * dpi + 48) / 96) as i32 };
            if self.row_height.replace(height) != height {
                SendMessageW(self.window, LB_SETITEMHEIGHT, 0, height as isize);
            }
            MoveWindow(self.window, r.x, r.y, r.width, r.height, 1);
            ShowWindow(self.window, 8); // SW_SHOWNA: never steal keyboard focus.
        }
    }
}

#[repr(C)]
struct DrawItem {
    ctl_type: u32,
    ctl_id: u32,
    item_id: u32,
    action: u32,
    state: u32,
    window: Hwnd,
    dc: isize,
    rect: Rect,
    data: usize,
}
#[repr(C)]
struct MeasureItem {
    ctl_type: u32,
    ctl_id: u32,
    item_id: u32,
    width: u32,
    height: u32,
    data: usize,
}

#[link(name = "user32")]
unsafe extern "system" {
    fn IsWindowVisible(window: Hwnd) -> i32;
    fn FillRect(dc: isize, rect: *const Rect, brush: isize) -> i32;
    fn DrawFocusRect(dc: isize, rect: *const Rect) -> i32;
    fn GetSysColor(index: i32) -> u32;
}
#[link(name = "gdi32")]
unsafe extern "system" {
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
    fn CreatePen(style: i32, width: i32, color: u32) -> isize;
    fn SelectObject(dc: isize, obj: isize) -> isize;
    fn Polyline(dc: isize, points: *const Point, count: i32) -> i32;
}

// WM_MEASUREITEM may be sent before the list's HWND exists.
pub(super) unsafe fn measure_item(lparam: isize, id: u16) -> bool {
    let Some(item) = (unsafe { (lparam as *mut MeasureItem).as_mut() }) else { return false };
    if item.ctl_type != 2 || item.ctl_id != u32::from(id) {
        return false;
    }
    item.height = 44;
    true
}

// Called by the parent only from WM_DRAWITEM with the original LPARAM.
pub(super) unsafe fn draw_item(lparam: isize, id: u16, theme: Option<&Theme>) -> bool {
    let Some(item) = (unsafe { (lparam as *const DrawItem).as_ref() }) else { return false };
    if item.ctl_type != 2 || item.ctl_id != u32::from(id) {
        return false;
    }
    let selected = item.state & 1 != 0;
    let (bg, fg) = match (theme, selected) {
        (Some(t), true) => (t.accent, t.accent_text),
        (Some(t), false) => (t.background, t.text),
        (None, true) => unsafe { (GetSysColor(13), GetSysColor(14)) },
        (None, false) => unsafe { (GetSysColor(5), GetSysColor(8)) },
    };
    unsafe {
        let prev = SetDCBrushColor(item.dc, bg);
        FillRect(item.dc, &item.rect, GetStockObject(18));
        SetDCBrushColor(item.dc, prev);
        if item.item_id != u32::MAX {
            paint_icon(item, fg);
        }
        if item.state & 0x10 != 0 && item.state & 0x200 == 0 {
            DrawFocusRect(item.dc, &item.rect);
        }
    }
    true
}

unsafe fn paint_icon(item: &DrawItem, color: u32) {
    let r = &item.rect;
    let height = r.bottom - r.top;
    let grid = i32::from(MailFolderGlyph::GRID);
    let side = (height / 2).min(r.right - r.left - 2);
    if side <= 2 {
        return;
    }
    let start_x = r.left + (r.right - r.left - side) / 2;
    let start_y = r.top + (height - side) / 2;
    unsafe {
        let pen = CreatePen(0, ((side + 6) / 12).max(1), color);
        if pen == 0 {
            return;
        }
        let previous = SelectObject(item.dc, pen);
        if previous != 0 && previous != -1 {
            let mut buffer = [Point::default(); MailFolderGlyph::MAX_STROKE_POINTS];
            for path in MailFolderGlyph::from_tag(item.data).strokes() {
                let pts = &mut buffer[..path.len()];
                for (point, &(x, y)) in pts.iter_mut().zip(path.iter()) {
                    point.x = start_x + (i32::from(x) * side + grid / 2) / grid;
                    point.y = start_y + (i32::from(y) * side + grid / 2) / grid;
                }
                Polyline(item.dc, pts.as_ptr(), pts.len() as i32);
            }
            SelectObject(item.dc, previous);
        }
        DeleteObject(pen);
    }
}
