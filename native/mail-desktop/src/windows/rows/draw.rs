//! The native list owns names, focus, scrolling and selection; only its rows are painted.
use super::super::{api::*, fonts::bold_variant, theme::Theme};
use smallthingz_native_ui::mail::inbox_row::{BOLD, FILLED_STAR};

#[repr(C)]
#[derive(Default)]
struct Size {
    cx: i32,
    cy: i32,
}

#[cfg_attr(windows, link(name = "user32"))]
unsafe extern "system" {
    fn GetDC(hwnd: Hwnd) -> isize;
    fn ReleaseDC(hwnd: Hwnd, dc: isize) -> i32;
    fn FillRect(dc: isize, rect: *const Rect, brush: isize) -> i32;
    fn DrawFocusRect(dc: isize, rect: *const Rect) -> i32;
    fn DrawTextW(dc: isize, text: *const u16, len: i32, rect: *mut Rect, flags: u32) -> i32;
}
#[cfg_attr(windows, link(name = "gdi32"))]
unsafe extern "system" {
    fn SaveDC(dc: isize) -> i32;
    fn RestoreDC(dc: isize, saved: i32) -> i32;
    fn SelectObject(dc: isize, object: isize) -> isize;
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
    fn Polygon(dc: isize, points: *const Point, count: i32) -> i32;
    fn GetTextExtentPoint32W(dc: isize, text: *const u16, len: i32, size: *mut Size) -> i32;
}
#[derive(Default)]
pub(super) struct Painter {
    base: isize,
    bold: isize,
    dpi: u32,
    line: i32,
}
fn px(dp: i32, dpi: u32) -> i32 {
    ((dp as i64 * i64::from(dpi.clamp(96, 960)) + 48) / 96) as i32
}
impl Painter {
    /// The list's borrowed font already includes Windows text zoom and DPI.
    pub(super) fn refresh(&mut self, list: Hwnd, dpi: u32) {
        let dpi = dpi.max(96);
        let h = unsafe { SendMessageW(list, 0x31, 0, 0) }; // WM_GETFONT
        let font = if h != 0 {
            h
        } else {
            unsafe { GetStockObject(DEFAULT_GUI_FONT) }
        };
        if self.base == font && self.dpi == dpi && self.line != 0 {
            return;
        }
        let mut extent = Size::default();
        unsafe {
            let dc = GetDC(list);
            if dc != 0 {
                let saved = SaveDC(dc);
                if saved != 0 {
                    SelectObject(dc, font);
                    GetTextExtentPoint32W(dc, [0x4d].as_ptr(), 1, &mut extent);
                    RestoreDC(dc, saved);
                }
                ReleaseDC(list, dc);
            }
        }
        if self.base != font {
            if self.bold != 0 {
                unsafe {
                    DeleteObject(self.bold);
                }
            }
            self.bold = bold_variant(font).unwrap_or(0);
            self.base = font;
        }
        self.line = if extent.cy > 0 {
            extent.cy.min(255)
        } else {
            px(18, dpi)
        };
        self.dpi = dpi;
        // The native listbox allows at most 255 physical pixels per row.
        let height = (2 * self.line + px(12, dpi)).max(px(48, dpi)).min(255);
        unsafe {
            SendMessageW(list, 0x1a0, 0, height as isize);
        }
    }
    /// Slices exclude NUL. No heap or GDI object creation per paint.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn paint(
        &self,
        dc: isize,
        rect: Rect,
        state: u32,
        plan: u32,
        rtl: bool,
        theme: &Theme,
        subject: &[u16],
        sender: &[u16],
        date: &[u16],
    ) {
        let saved = unsafe { SaveDC(dc) };
        if saved == 0 {
            return;
        }
        let unread = plan & BOLD != 0;
        let (bg, fg) = if state & 1 != 0 {
            (theme.accent, theme.accent_text)
        } else {
            (
                if unread {
                    unread_background(theme)
                } else {
                    theme.background
                },
                theme.text,
            )
        };
        unsafe {
            SetDCBrushColor(dc, bg);
            FillRect(dc, &rect, GetStockObject(18)); // DC_BRUSH
            SetBkMode(dc, 1); // TRANSPARENT
            SetTextColor(dc, fg);
            if self.base != 0 {
                SelectObject(dc, self.base);
            }
        }
        let mut extent = Size::default();
        if !date.is_empty() {
            unsafe {
                GetTextExtentPoint32W(
                    dc,
                    date.as_ptr(),
                    date.len().min(i32::MAX as usize) as i32,
                    &mut extent,
                );
            }
        }
        let layout = boxes(
            rect,
            self.dpi,
            self.line.max(1),
            rtl,
            !sender.is_empty(),
            extent.cx,
            plan & FILLED_STAR != 0,
        );
        unsafe {
            if let Some(r) = layout.star {
                let size = r.right - r.left;
                let points = [
                    (12, 1),
                    (15, 8),
                    (23, 9),
                    (17, 15),
                    (19, 23),
                    (12, 19),
                    (5, 23),
                    (7, 15),
                    (1, 9),
                    (9, 8),
                ]
                .map(|(i, j)| Point {
                    x: r.left + (i * size + 12) / 24,
                    y: r.top + (j * size + 12) / 24,
                });
                SetDCBrushColor(dc, fg);
                SelectObject(dc, GetStockObject(18)); // stock brush & NULL_PEN
                SelectObject(dc, GetStockObject(8));
                Polygon(dc, points.as_ptr(), points.len() as i32);
            }
            if let Some(r) = layout.sender {
                text(dc, sender, r, rtl, false);
            }
            if let Some(r) = layout.date {
                text(dc, date, r, rtl, true);
            }
            if unread && self.bold != 0 {
                SelectObject(dc, self.bold);
            }
            text(dc, subject, layout.subject, rtl, false);
            if state & 0x10 != 0 && state & 0x200 == 0 {
                DrawFocusRect(dc, &rect);
            }
            RestoreDC(dc, saved);
        }
    }
}
impl Drop for Painter {
    fn drop(&mut self) {
        if self.bold != 0 {
            unsafe {
                DeleteObject(self.bold);
            }
        }
    }
}

unsafe fn text(dc: isize, value: &[u16], mut r: Rect, rtl: bool, trailing: bool) {
    if value.is_empty() || r.right <= r.left || r.bottom <= r.top {
        return;
    }
    let mut flags = 0x20 | 0x800 | 0x8000 | 4; // SINGLELINE, NOPREFIX, END_ELLIPSIS, VCENTER
    if rtl {
        flags |= 0x20000;
    } // RTLREADING
    if trailing != rtl {
        flags |= 2;
    } // RIGHT
    unsafe {
        DrawTextW(
            dc,
            value.as_ptr(),
            value.len().min(i32::MAX as usize) as i32,
            &mut r,
            flags,
        );
    }
}
// Only tint black/white ink palettes where the resulting contrast is at least 4.5:1.
// Arbitrary high-contrast foreground/background pairs pass through unchanged.
fn unread_background(t: &Theme) -> u32 {
    if t.high_contrast {
        return t.background;
    }
    let [r, g, b, _] = t.background.to_le_bytes();
    let [a, c, d, _] = t.accent.to_le_bytes();
    let mix = |u, v| ((u16::from(u) * 15 + u16::from(v) + 8) >> 4) as u8;
    let m = [mix(r, a), mix(g, c), mix(b, d)];
    if (t.text == 0 && m.iter().all(|&c| c >= 118))
        || (t.text == 0xffffff && m.iter().all(|&c| c <= 118))
    {
        u32::from_le_bytes([m[0], m[1], m[2], 0])
    } else {
        t.background
    }
}
struct Boxes {
    subject: Rect,
    sender: Option<Rect>,
    date: Option<Rect>,
    star: Option<Rect>,
}

fn boxes(row: Rect, dpi: u32, line: i32, rtl: bool, sender: bool, date: i32, star: bool) -> Boxes {
    let w = (row.right - row.left).max(0);
    let h = (row.bottom - row.top).max(0);
    let pad = px(10, dpi).min(w / 8);
    let gap = px(6, dpi);
    let trailing = w - pad;
    let content = trailing - pad;
    // Work in logical coordinates, then mirror every rectangle once for RTL.
    let place = |start: i32, end: i32, top: i32, bottom: i32| {
        let (a, b) = if rtl {
            (w - end, w - start)
        } else {
            (start, end)
        };
        Rect {
            left: row.left + a,
            right: row.left + b,
            top: row.top + top,
            bottom: row.top + bottom,
        }
    };
    let time = date.max(0);
    let show_date = time > 0 && time <= content && (!sender || content - time - gap >= line * 3);
    let second = (sender || show_date) && h >= 2 * line;
    let vgap = if second {
        px(2, dpi).min(h - 2 * line)
    } else {
        0
    };
    let title_h = line.min(h);
    let title_y = (h - if second { 2 * line + vgap } else { title_h }) / 2;
    let meta = title_y + title_h + vgap;
    let icon = px(14, dpi).min(title_h);
    let show_star = star && icon > 0 && content >= icon + gap + line * 2;
    Boxes {
        subject: place(
            pad,
            if show_star {
                trailing - icon - gap
            } else {
                trailing
            },
            title_y,
            title_y + title_h,
        ),
        sender: (sender && second).then(|| {
            place(
                pad,
                if show_date {
                    trailing - time - gap
                } else {
                    trailing
                },
                meta,
                meta + line,
            )
        }),
        date: (show_date && second).then(|| place(trailing - time, trailing, meta, meta + line)),
        star: show_star.then(|| {
            let y = title_y + (title_h - icon) / 2;
            place(trailing - icon, trailing, y, y + icon)
        }),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    fn row(w: i32) -> Rect {
        Rect {
            left: 5,
            top: 10,
            right: 5 + w,
            bottom: 70,
        }
    }
    #[test]
    fn compact_width_prioritizes_subject_and_sender_over_date() {
        let a = boxes(row(100), 96, 20, false, true, 55, true);
        assert!(a.sender.is_some() && a.date.is_none());
        let b = boxes(row(12), 96, 20, false, false, 160, true);
        assert!(b.star.is_none() && b.date.is_none() && b.subject.right > b.subject.left);
        assert_eq!(b.subject.top + b.subject.bottom, 80);
    }
    #[test]
    fn bounds_stay_disjoint_and_mirror_at_multiple_scales() {
        for w in (0..700).step_by(7) {
            for dpi in [96, 144, 288] {
                let r = row(w);
                let a = boxes(r, dpi, 18, false, true, 67, true);
                let b = boxes(r, dpi, 18, true, true, 67, true);
                for (t, u) in [
                    (Some(a.subject), Some(b.subject)),
                    (a.sender, b.sender),
                    (a.date, b.date),
                    (a.star, b.star),
                ] {
                    assert_eq!(t.is_some(), u.is_some());
                    if let (Some(t), Some(u)) = (t, u) {
                        assert!(
                            r.left <= t.left
                                && t.left <= t.right
                                && t.right <= r.right
                                && r.top <= t.top
                                && t.bottom <= r.bottom
                        );
                        assert_eq!(t.left + u.right, r.left + r.right);
                    }
                }
                if let (Some(s), Some(d)) = (a.sender, a.date) {
                    assert!(s.right <= d.left);
                }
                if let Some(i) = a.star {
                    assert!(a.subject.right <= i.left);
                }
                if let Some(s) = a.sender {
                    assert!(a.subject.bottom <= s.top);
                }
            }
        }
    }
}
