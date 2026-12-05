//! The LISTBOX retains real names for Narrator and handles navigation itself.
//! Its item data contains only the optional swatch, never a Rust pointer.
use super::super::{
    api::*,
    surface::{Role, Surfaces},
    theme::Theme,
};
use crate::storage::Row;

const ODT_LISTBOX: u32 = 2;
const LB_GETTEXT: u32 = 0x189;
const LB_GETTEXTLEN: u32 = 0x18a;
const LB_SETITEMDATA: u32 = 0x19a;
const LB_SETITEMHEIGHT: u32 = 0x1a0;

#[repr(C)]
struct MeasureItem {
    kind: u32,
    id: u32,
    index: u32,
    width: u32,
    height: u32,
    data: usize,
}
#[repr(C)]
struct DrawItem {
    kind: u32,
    id: u32,
    index: u32,
    action: u32,
    state: u32,
    list: Hwnd,
    dc: isize,
    rect: Rect,
    data: usize,
}
#[repr(C)]
#[derive(Default)]
struct Extent {
    x: i32,
    y: i32,
}

#[cfg_attr(windows, link(name = "user32"))]
unsafe extern "system" {
    fn GetDC(window: Hwnd) -> isize;
    fn ReleaseDC(window: Hwnd, dc: isize) -> i32;
    fn DrawTextW(dc: isize, text: *const u16, n: i32, rect: *mut Rect, flags: u32) -> i32;
    fn DrawFocusRect(dc: isize, rect: *const Rect) -> i32;
    fn FillRect(dc: isize, rect: *const Rect, brush: isize) -> i32;
}
#[cfg_attr(windows, link(name = "gdi32"))]
unsafe extern "system" {
    fn SaveDC(dc: isize) -> i32;
    fn RestoreDC(dc: isize, saved: i32) -> i32;
    fn SelectObject(dc: isize, object: isize) -> isize;
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
    fn GetTextExtentPoint32W(dc: isize, text: *const u16, n: i32, size: *mut Extent) -> i32;
}

fn dp(value: i32, dpi: u32) -> i32 {
    (value * i32::try_from(dpi.clamp(96, 960)).unwrap_or(96) + 48) / 96
}
fn font(list: Hwnd) -> isize {
    let actual = unsafe { SendMessageW(list, 0x31, 0, 0) };
    if actual != 0 {
        actual
    } else {
        unsafe { GetStockObject(DEFAULT_GUI_FONT) }
    }
}
fn name(label: &str, value: &str) -> String {
    if value.is_empty() {
        label.into()
    } else if label.is_empty() {
        value.into()
    } else {
        format!("{label}: {value}")
    }
}
fn marker(argb: Option<u32>) -> usize {
    argb.map_or(0, |argb| ((argb & 0x00ff_ffff) + 1) as usize)
}
fn marker_color(data: usize) -> Option<u32> {
    // ARGB input -> GDI COLORREF. Zero is "unmeasured", never "black".
    let rgb = u32::try_from(data.checked_sub(1)?).ok()?;
    (rgb <= 0xffffff).then_some((rgb & 0xff00) | ((rgb & 255) << 16) | ((rgb >> 16) & 255))
}
pub(super) unsafe fn populate(list: Hwnd, rows: &[Row]) -> Result<(), String> {
    let selected = SendMessageW(list, LB_GETCURSEL, 0, 0);
    SendMessageW(list, LB_RESETCONTENT, 0, 0);
    for row in rows {
        let text = wide(&name(row.label, &row.value));
        let index = SendMessageW(list, LB_ADDSTRING, 0, text.as_ptr() as isize);
        if index < 0
            || SendMessageW(
                list,
                LB_SETITEMDATA,
                index as usize,
                marker(row.argb) as isize,
            ) < 0
        {
            SendMessageW(list, LB_RESETCONTENT, 0, 0);
            return Err("Unable to show storage usage.".into());
        }
    }
    if !rows.is_empty() {
        let index = usize::try_from(selected).unwrap_or(0).min(rows.len() - 1);
        SendMessageW(list, LB_SETCURSEL, index, 0);
    }
    Ok(())
}

pub(super) unsafe fn measure(lp: isize, id: u16) -> bool {
    let Some(m) = (lp as *mut MeasureItem).as_mut() else {
        return false;
    };
    if (m.kind, m.id) != (ODT_LISTBOX, u32::from(id)) {
        return false;
    }
    m.height = 28; // creation, before the list exists: size() installs the actual metric.
    true
}
pub(super) unsafe fn size(list: Hwnd) {
    let dpi = GetDpiForWindow(list);
    let mut extent = Extent::default();
    let dc = GetDC(list);
    if dc != 0 {
        let saved = SaveDC(dc);
        if saved != 0 {
            SelectObject(dc, font(list));
            GetTextExtentPoint32W(dc, [0x4d].as_ptr(), 1, &mut extent);
            RestoreDC(dc, saved);
        }
        ReleaseDC(list, dc);
    }
    SendMessageW(
        list,
        LB_SETITEMHEIGHT,
        0,
        (extent.y + dp(8, dpi)).clamp(dp(24, dpi), 255) as isize,
    );
}
fn boxes(r: Rect, dpi: u32, rtl: bool) -> (Option<Rect>, Rect) {
    let pad = dp(7, dpi);
    let width = r.right - r.left;
    let height = r.bottom - r.top;
    let side = dp(10, dpi).min(height.saturating_sub(2)).max(0);
    let mut text = r;
    let indent = if side > 0 && width >= 2 * pad + side + dp(32, dpi) {
        side + pad
    } else {
        0
    };
    text.left = (r.left + pad + if rtl { 0 } else { indent }).min(r.right);
    text.right = (r.right - pad - if rtl { indent } else { 0 }).max(text.left);
    let x = if rtl {
        r.right - pad - side
    } else {
        r.left + pad
    };
    let y = r.top + (height - side) / 2;
    (
        (indent != 0).then_some(Rect {
            left: x,
            top: y,
            right: x + side,
            bottom: y + side,
        }),
        text,
    )
}
pub(super) unsafe fn draw(
    lp: isize,
    id: u16,
    theme: &Theme,
    surfaces: &Surfaces,
    rtl: bool,
) -> bool {
    let Some(m) = (lp as *const DrawItem).as_ref() else {
        return false;
    };
    if (m.kind, m.id) != (ODT_LISTBOX, u32::from(id)) {
        return false;
    }
    let saved = SaveDC(m.dc);
    if saved == 0 {
        return true;
    }
    let selected = m.state & 1 != 0;
    let (role, fg) = if selected {
        (Role::Selected, theme.accent_text)
    } else {
        (Role::Base, theme.text)
    };
    surfaces.fill(m.dc, &m.rect, role);
    if m.index != u32::MAX {
        let (mark, mut text_rect) = boxes(m.rect, GetDpiForWindow(m.list), rtl);
        if let (Some(r), Some(color)) = (mark, marker_color(m.data)) {
            // The ink outline remains visible when the swatch and selection coincide.
            let brush = GetStockObject(18);
            SetDCBrushColor(m.dc, fg);
            FillRect(m.dc, &r, brush);
            let inset = Rect {
                left: r.left + 1,
                top: r.top + 1,
                right: r.right - 1,
                bottom: r.bottom - 1,
            };
            SetDCBrushColor(m.dc, if theme.high_contrast { fg } else { color });
            FillRect(m.dc, &inset, brush);
        }
        let len = SendMessageW(m.list, LB_GETTEXTLEN, m.index as usize, 0);
        if let Ok(len) = usize::try_from(len) {
            let mut short = [0u16; 192];
            let mut long;
            let text = if len < short.len() {
                &mut short[..=len]
            } else {
                long = vec![0u16; len + 1];
                &mut long[..]
            };
            let copied = SendMessageW(
                m.list,
                LB_GETTEXT,
                m.index as usize,
                text.as_mut_ptr() as isize,
            );
            if let Ok(copied) = i32::try_from(copied) {
                if copied > 0 && (copied as usize) <= len {
                    SelectObject(m.dc, font(m.list));
                    SetBkMode(m.dc, 1);
                    SetTextColor(m.dc, fg);
                    // No mnemonic interpretation in actual account/file text.
                    DrawTextW(
                        m.dc,
                        text.as_ptr(),
                        copied,
                        &mut text_rect,
                        0x20 | 4 | 0x800 | 0x8000 | if rtl { 2 | 0x20000 } else { 0 },
                    );
                }
            }
        }
    }
    if m.state & 0x10 != 0 && m.state & 0x200 == 0 {
        DrawFocusRect(m.dc, &m.rect);
    }
    RestoreDC(m.dc, saved);
    true
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn native_names_preserve_measured_and_unavailable_without_duplication() {
        assert_eq!(name("Journal", "0 bytes"), "Journal: 0 bytes");
        assert_eq!(
            name("Database", "Could not measure"),
            "Database: Could not measure"
        );
        assert_eq!(name("Database", ""), "Database");
    }
    #[test]
    fn marker_presence_is_independent_of_color() {
        assert_eq!(marker_color(marker(None)), None);
        for (argb, color) in [
            (0xff000000, 0),
            (0xffffffff, 0xffffff),
            (0xff285bb1, 0xb15b28),
            (0xffb15d00, 0x005db1),
        ] {
            assert_eq!(marker_color(marker(Some(argb))), Some(color));
        }
    }
    #[test]
    fn rtl_mirrors_the_swatch_and_keeps_text_first_on_tiny_rows() {
        let rect = Rect {
            left: 9,
            top: 5,
            right: 211,
            bottom: 35,
        };
        let (a, x) = boxes(rect, 144, false);
        let (b, y) = boxes(rect, 144, true);
        let (a, b) = (a.unwrap(), b.unwrap());
        assert_eq!(a.left - rect.left, rect.right - b.right);
        assert!(x.left > a.right && y.right < b.left);
        let (marker, r) = boxes(
            Rect {
                right: 16,
                bottom: 30,
                ..Rect::default()
            },
            192,
            false,
        );
        assert!(marker.is_none() && r.right >= r.left);
    }
}
