//! The native list owns names, focus, scrolling and selection; only its rows are painted.
use super::super::{
    api::*,
    fonts::bold_variant,
    surface::{Role, Surfaces},
    theme::Theme,
};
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
    summary_lines: i32,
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
        self.set_item_height(list);
    }
    pub(super) fn set_summary_lines(&mut self, list: Hwnd, lines: i32) {
        if self.summary_lines != lines {
            self.summary_lines = lines;
            self.set_item_height(list);
        }
    }
    fn set_item_height(&self, list: Hwnd) {
        // The native listbox allows at most 255 physical pixels per row.
        let height = ((1 + self.summary_lines.max(1)) * self.line + px(12, self.dpi))
            .max(px(48, self.dpi)).min(255);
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
        rtl: bool,
        theme: &Theme,
        row: super::PaintRow<'_>,
        surfaces: &Surfaces,
    ) {
        let saved = unsafe { SaveDC(dc) };
        if saved == 0 {
            return;
        }
        let unread = row.plan & BOLD != 0;
        let (role, fg) = if state & 1 != 0 {
            (Role::Selected, theme.accent_text)
        } else if unread {
            (Role::Unread, theme.text)
        } else {
            (Role::Base, theme.text)
        };
        surfaces.fill(dc, &rect, role);
        unsafe {
            SetBkMode(dc, 1); // TRANSPARENT
            SetTextColor(dc, fg);
            let header_font = if unread && self.bold != 0 { self.bold } else { self.base };
            if header_font != 0 {
                SelectObject(dc, header_font);
            }
        }
        let mut extent = Size::default();
        if !row.date.is_empty() {
            unsafe {
                GetTextExtentPoint32W(
                    dc,
                    row.date.as_ptr(),
                    row.date.len().min(i32::MAX as usize) as i32,
                    &mut extent,
                );
            }
        }
        let layout = boxes(
            rect,
            self.dpi,
            self.line.max(1),
            rtl,
            if row.summary.is_empty() { 0 } else { row.lines },
            extent.cx,
            row.plan & FILLED_STAR != 0,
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
            if let Some(r) = layout.date {
                text(dc, row.date, r, rtl, true);
            }
            text(dc, row.subject, layout.subject, rtl, false);
            if let Some(mut r) = layout.summary.filter(|r| r.right > r.left) {
                // Keep joined text in one GDI paragraph for bidi reordering, fallback fonts
                // and wrapping. Only a sender-only summary takes the unread header weight.
                if row.sender_units < row.summary.len() && self.base != 0 {
                    SelectObject(dc, self.base);
                }
                let flags = 0x10 | 0x2000 | 0x800 | 0x8000; // WORDBREAK, EDITCONTROL, NOPREFIX, END_ELLIPSIS
                DrawTextW(
                    dc,
                    row.summary.as_ptr(),
                    row.summary.len().min(i32::MAX as usize) as i32,
                    &mut r,
                    flags | if rtl { 0x20000 | 2 } else { 0 },
                );
            }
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
struct Boxes {
    subject: Rect,
    summary: Option<Rect>,
    date: Option<Rect>,
    star: Option<Rect>,
}

fn boxes(row: Rect, dpi: u32, line: i32, rtl: bool, summary_lines: i32, date: i32, star: bool) -> Boxes {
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
    let show_date = time > 0 && content - time - gap >= line * 3;
    let icon = px(14, dpi).min(line);
    let show_star = star && icon > 0 && h >= 2 * line && content >= icon + gap + line * 2;
    let lines = summary_lines.max(i32::from(show_star)).min((h / line - 1).max(0));
    let vgap = if lines > 0 {
        px(2, dpi).min(h - (1 + lines) * line)
    } else {
        0
    };
    let title_h = line.min(h);
    let title_y = (h - title_h - lines * line - vgap) / 2;
    let meta = title_y + title_h + vgap;
    Boxes {
        subject: place(
            pad,
            if show_date {
                trailing - time - gap
            } else {
                trailing
            },
            title_y,
            title_y + title_h,
        ),
        summary: (summary_lines > 0 && lines > 0).then(|| {
            place(
                pad,
                if show_star {
                    trailing - icon - gap
                } else {
                    trailing
                },
                meta,
                meta + lines * line,
            )
        }),
        date: show_date.then(|| place(trailing - time, trailing, title_y, title_y + title_h)),
        star: show_star.then(|| {
            let y = meta + (line - icon) / 2;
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
        let a = boxes(row(100), 96, 20, false, 2, 55, true);
        assert!(a.summary.is_some() && a.date.is_none());
        let b = boxes(row(12), 96, 20, false, 0, 160, true);
        assert!(b.star.is_none() && b.date.is_none() && b.subject.right > b.subject.left);
        assert_eq!(b.subject.top + b.subject.bottom, 80);
    }

    #[test]
    fn native_height_limit_at_large_text_sizes_only_draws_complete_summary_lines() {
        let area = Rect { left: 0, top: 0, right: 600, bottom: 255 };
        for (font_height, lines) in [(84, 2), (100, 1), (160, 0)] {
            let b = boxes(area, 192, font_height, false, 2, 0, true);
            assert_eq!(b.subject.bottom - b.subject.top, font_height);
            assert_eq!(b.summary.map_or(0, |r| r.bottom - r.top), lines * font_height);
        }
    }
    #[test]
    fn bounds_stay_disjoint_and_mirror_at_multiple_scales() {
        for w in (0..700).step_by(7) {
            for dpi in [96, 144, 288] {
                let r = row(w);
                let a = boxes(r, dpi, 18, false, 2, 67, true);
                let b = boxes(r, dpi, 18, true, 2, 67, true);
                for (t, u) in [
                    (Some(a.subject), Some(b.subject)),
                    (a.summary, b.summary),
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
                if let Some(d) = a.date {
                    assert!(a.subject.right <= d.left);
                    assert_eq!(a.subject.top, d.top);
                }
                if let (Some(s), Some(i)) = (a.summary, a.star) {
                    assert!(s.right <= i.left && s.top <= i.top && i.bottom <= s.bottom);
                }
                if let Some(s) = a.summary {
                    assert!(a.subject.bottom <= s.top);
                    assert_eq!(s.bottom - s.top, 2 * 18);
                }
            }
        }
    }
}
