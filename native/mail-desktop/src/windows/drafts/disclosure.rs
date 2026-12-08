//! The standard push button retains its accessible caption, mnemonic and dialog keyboard handling.
use super::{GetDlgItem, MORE, REPLY_MORE};
use crate::windows::api::*;
use std::ptr;

#[repr(C)]
struct Header { from: Hwnd, id: usize, code: i32 }
#[repr(C)]
struct CustomDraw {
    header: Header, stage: u32, dc: isize, area: Rect, item: usize, state: u32, param: isize,
}

#[link(name = "uxtheme")]
unsafe extern "system" {
    fn OpenThemeData(window: Hwnd, class: *const u16) -> isize;
    fn IsThemeBackgroundPartiallyTransparent(theme: isize, part: i32, state: i32) -> i32;
    fn DrawThemeParentBackground(window: Hwnd, dc: isize, area: &Rect) -> i32;
    fn DrawThemeBackground(theme: isize, dc: isize, part: i32, state: i32, area: &Rect, clip: *const Rect) -> i32;
    fn CloseThemeData(theme: isize) -> i32;
}
#[link(name = "user32")]
unsafe extern "system" {
    fn DrawFrameControl(dc: isize, area: &mut Rect, kind: u32, state: u32) -> i32;
    fn DrawFocusRect(dc: isize, area: &Rect) -> i32;
}

pub(super) unsafe fn draw(dialog: Hwnd, notification: isize, high_contrast: bool) -> bool {
    let Some(header) = (notification as *const Header).as_ref() else { return false };
    if header.code != -12 || !matches!(header.id, MORE | REPLY_MORE) || header.from != GetDlgItem(dialog, header.id as i32) {
        return false; // NM_CUSTOMDRAW from this button only.
    }
    let item = &*(notification as *const CustomDraw);
    if item.stage != 1 { return false; } // CDDS_PREPAINT
    let pressed = item.state & 1 != 0;
    let disabled = item.state & 4 != 0;
    let hot = item.state & 0x40 != 0;
    let mut area = item.area; // The native button supplies its current physical-pixel bounds.
    let up = header.id == REPLY_MORE && SendMessageW(header.from, 0xf0, 0, 0) == 1; // BM_GETCHECK
    // SCROLLBAR/SBP_ARROWBTN states 1..4 are up normal/hot/pressed/disabled.
    let scroll = (*b"SCROLLBAR\0").map(u16::from);
    let combo = (*b"COMBOBOX\0").map(u16::from);
    let class = if up { &scroll[..] } else { &combo[..] };
    let theme = if high_contrast { 0 } else { OpenThemeData(header.from, class.as_ptr()) };
    let themed = if theme != 0 {
        let state = if disabled { 4 } else if pressed { 3 } else if hot { 2 } else { 1 };
        if IsThemeBackgroundPartiallyTransparent(theme, 1, state) != 0 {
            DrawThemeParentBackground(header.from, item.dc, &area);
        }
        let result = DrawThemeBackground(theme, item.dc, 1, state, &area, ptr::null()); // CP_DROPDOWNBUTTON
        CloseThemeData(theme);
        result >= 0
    } else { false };
    if !themed {
        let arrow = if up { 0 } else { 5 }; // DFCS_SCROLLUP / DFCS_SCROLLCOMBOBOX
        let flags = arrow | (u32::from(disabled) << 8) | (u32::from(pressed) << 9) | (u32::from(hot) << 12);
        if DrawFrameControl(item.dc, &mut area, 3, flags) == 0 { return false; } // DFC_SCROLL, DFCS_SCROLLCOMBOBOX
    }
    if item.state & 0x10 != 0 && SendMessageW(header.from, 0x129, 0, 0) & 1 == 0 { // WM_QUERYUISTATE
        let inset = ((GetDpiForWindow(header.from).max(96) + 24) / 48) as i32;
        let focus = Rect { left: area.left + inset, top: area.top + inset,
                           right: area.right - inset, bottom: area.bottom - inset };
        DrawFocusRect(item.dc, &focus);
    }
    true
}
