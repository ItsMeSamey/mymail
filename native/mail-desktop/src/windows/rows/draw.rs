//! The native list owns names, focus, scrolling and selection; only its rows are painted.
use crate::{row_status_icon::{self as icons, Segment}, store::RowStatus};
use super::super::{
    api::*,
    fonts::bold_variant,
    surface::{Role, Surfaces},
};
#[cfg(all(test, windows))]
use super::super::theme::Theme;
use smallthingz_native_ui::mail::inbox_row::{Surface, ATTACHMENT, BOLD, FILLED_STAR};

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
    fn BeginPath(dc: isize) -> i32;
    fn EndPath(dc: isize) -> i32;
    fn FillPath(dc: isize) -> i32;
    fn AbortPath(dc: isize) -> i32;
    fn PolyDraw(dc: isize, points: *const Point, types: *const u8, count: i32) -> i32;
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
        row: super::PaintRow<'_>,
        surfaces: &Surfaces,
    ) {
        let saved = unsafe { SaveDC(dc) };
        if saved == 0 {
            return;
        }
        let unread = row.plan & BOLD != 0;
        // The native LISTBOX owns the current highlight. Below it the SDK's
        // surface field, not text weight, chooses raised unread vs page.
        let role = if state & 1 != 0 { Role::Selected }
            else if row.plan & 7 == Surface::Unread as u32 { Role::Unread }
            else { Role::FeedPage };
        let fg = surfaces.ink(role);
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
            row.plan,
        );
        unsafe {
            if layout.star.is_some() || layout.attachment.is_some() || layout.status.is_some() {
                SetDCBrushColor(dc, fg);
                SelectObject(dc, GetStockObject(18)); // DC_BRUSH
            }
            if let Some((role, r)) = layout.status {
                paint_icon_path(dc, r, icons::path(role), rtl);
            }
            if let Some(r) = layout.attachment {
                paint_path(dc, r, icons::ATTACHMENT, icons::ATTACHMENT_VIEWPORT, false);
            }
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
                SelectObject(dc, GetStockObject(8)); // NULL_PEN
                Polygon(dc, points.as_ptr(), points.len() as i32);
            }
            if let Some(r) = layout.date {
                text(dc, row.date, r, rtl, true);
            }
            text(dc, row.headline, layout.subject, rtl, false);
            if let Some(mut r) = layout.summary.filter(|r| r.right > r.left) {
                // Keep joined text in one GDI paragraph for bidi reordering, fallback fonts
                // and wrapping. Only a lead-only summary takes the unread header weight.
                if row.lead_units < row.summary.len() && self.base != 0 {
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

// Android status/actions use sixths of a 960-unit viewport.
pub(in crate::windows) fn paint_icon_path(dc: isize, rect: Rect, path: &[Segment], mirror: bool) {
    paint_path(dc, rect, path, icons::VIEWPORT, mirror);
}

const GDI_POINTS: usize = {
    let mut points = 0;
    let mut i = 0;
    while i < icons::ATTACHMENT.len() {
        points += match icons::ATTACHMENT[i] {
            Segment::Move(..) | Segment::Line(..) => 1,
            Segment::Cubic(..) => 3,
            Segment::Close => 0,
        };
        i += 1;
    }
    if points > icons::MAX_PATH_POINTS { points } else { icons::MAX_PATH_POINTS }
};

fn paint_path(dc: isize, rect: Rect, path: &[Segment], viewport: i32, mirror: bool) {
    let mut points = [Point::default(); GDI_POINTS];
    let mut types = [0; GDI_POINTS];
    let used = project(rect, path, viewport, mirror, &mut points, &mut types);
    if used > 0 { fill_path(dc, &points[..used], &types[..used]); }
}

fn project(rect: Rect, path: &[Segment], viewport: i32, mirror: bool,
    points: &mut [Point; GDI_POINTS], types: &mut [u8; GDI_POINTS]) -> usize {
    let size = rect.right - rect.left;
    let scale = |n| (i32::from(n) * size + viewport / 2) / viewport;
    let mut used = 0;
    for &segment in path {
        let mut add = |kind, x, y| {
            points[used] = Point {
                x: if mirror { rect.right - scale(x) } else { rect.left + scale(x) },
                y: rect.top + scale(y),
            };
            types[used] = kind;
            used += 1;
        };
        match segment {
            Segment::Move(x,y) => add(6, x,y), // PT_MOVETO
            Segment::Line(x,y) => add(2, x,y), // PT_LINETO
            Segment::Cubic(a,b,c,d,x,y) => { add(4,a,b); add(4,c,d); add(4,x,y); }
            Segment::Close => match types[..used].last_mut() {
                Some(last) if *last == 2 || *last == 4 => *last |= 1, // PT_CLOSEFIGURE
                _ => return 0, // no drawable open figure
            },
        }
    }
    used
}

fn fill_path(dc: isize, points: &[Point], types: &[u8]) {
    unsafe {
        if BeginPath(dc) != 0 && (PolyDraw(dc, points.as_ptr(), types.as_ptr(), points.len() as i32) == 0
            || EndPath(dc) == 0 || FillPath(dc) == 0) {
            AbortPath(dc);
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
    attachment: Option<Rect>,
    status: Option<(RowStatus, Rect)>,
}

fn boxes(row: Rect, dpi: u32, line: i32, rtl: bool, summary_lines: i32, date: i32, plan: u32) -> Boxes {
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
    let header_end = if show_date { trailing - time - gap } else { trailing };
    let clip = px(24, dpi).min(line).min(h);
    let show_clip = plan & ATTACHMENT != 0 && clip >= 12 && header_end - pad - clip - gap >= line * 2;
    let subject_end = if show_clip { header_end - clip - gap } else { header_end };
    let status_size = px(18, dpi).min(line).min(h);
    let status_gap = px(2, dpi);
    let status = RowStatus::from_plan(plan);
    // Retain the existing text/date/attachment priority on narrow windows.
    let show_status = status != RowStatus::None && status_size >= 12
        && subject_end - pad - status_size - status_gap >= line * 2;
    let icon = px(14, dpi).min(line);
    let show_star = plan & FILLED_STAR != 0 && icon > 0 && h >= 2 * line && content >= icon + gap + line * 2;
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
            if show_status { pad + status_size + status_gap } else { pad },
            subject_end,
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
        status: show_status.then(|| {
            let top = title_y + (title_h - status_size) / 2;
            (status, place(pad, pad + status_size, top, top + status_size))
        }),
        attachment: show_clip.then(|| {
            let top = title_y + (title_h - clip) / 2;
            place(header_end - clip, header_end, top, top + clip)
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
        let a = boxes(row(100), 96, 20, false, 2, 55, FILLED_STAR);
        assert!(a.summary.is_some() && a.date.is_none());
        let b = boxes(row(12), 96, 20, false, 0, 160, FILLED_STAR | ATTACHMENT);
        assert!(b.star.is_none() && b.attachment.is_none() && b.date.is_none() && b.subject.right > b.subject.left);
        assert_eq!(b.subject.top + b.subject.bottom, 80);
    }

    #[test]
    fn extracted_attachment_preserves_every_gdi_point_and_close_flag() {
        // Golden streams from the original PolyDraw table at constrained sizes
        // and 24dp at 96, 120, 144, 192 and 288 DPI. No second path is stored.
        let mut points = [Point::default(); GDI_POINTS];
        let mut types = [0u8; GDI_POINTS];
        for (side, golden) in [
            (12,0x39c620b02622a7ac), (20,0xad52c9d0ccff63aa), (24,0x80995a3f244497cd),
            (30,0x65ce9eed3b424da1), (36,0x7e2469d73d969934), (48,0xec614f09f2c6480f),
            (72,0xc68ff53bd4368131),
        ] {
            let area = Rect { left: 5, top: 10, right: 5+side, bottom: 10+side };
            let n = project(area, icons::ATTACHMENT, icons::ATTACHMENT_VIEWPORT, false, &mut points, &mut types);
            assert_eq!(n,47);
            assert_eq!((types[0],types[n-1]),(6,3));
            let mut signature = 0xcbf29ce484222325u64;
            for (p,&kind) in points[..n].iter().zip(&types[..n]) {
                for word in [u64::from(kind),p.x as u64,p.y as u64] {
                    signature = (signature ^ word).wrapping_mul(0x100000001b3);
                }
            }
            assert_eq!(signature,golden,"{side}px");
        }
        assert_eq!(project(row(24), &[Segment::Close], icons::VIEWPORT, false, &mut points, &mut types),0);
    }

    #[test]
    fn paperclip_uses_header_space_without_displacing_date_star_or_summary() {
        for (width, expected_clip) in [(240, true), (141, false)] {
            let normal = boxes(row(width), 96, 20, false, 1, 55, FILLED_STAR);
            let attached = boxes(row(width), 96, 20, false, 1, 55, FILLED_STAR | ATTACHMENT);
            assert!(normal.attachment.is_none());
            assert_eq!(attached.attachment.is_some(), expected_clip);
            assert_eq!(normal.date.unwrap().left, attached.date.unwrap().left);
            assert_eq!(normal.star.unwrap().left, attached.star.unwrap().left);
            assert_eq!(normal.summary.unwrap().right, attached.summary.unwrap().right);
            assert_eq!(normal.subject.right > attached.subject.right, expected_clip);
        }
        // With no date or summary the icon is still meaningful. Input flags and
        // unrelated output flags must not accidentally paint a paperclip.
        for (plan, visible) in [(ATTACHMENT, true), (super::super::sdk::ATTACHMENTS, false), (BOLD, false)] {
            let b = boxes(row(240), 96, 20, false, 0, 0, plan);
            assert_eq!(b.attachment.is_some(), visible);
            assert!(b.summary.is_none() && b.date.is_none() && b.star.is_none());
        }
    }

    #[test]
    fn leading_status_preserves_trailing_metadata_and_summary_at_constrained_widths() {
        for (width, visible) in [(320, true), (158, false)] {
            let plain = boxes(row(width), 96, 20, false, 1, 55, FILLED_STAR | ATTACHMENT);
            assert!(plain.status.is_none());
            assert_eq!(plain.subject.left, row(width).left + 10);
            for (code, role) in [(1, RowStatus::Answered), (2, RowStatus::Forwarded), (3, RowStatus::Both)] {
                let b = boxes(row(width), 96, 20, false, 1, 55, FILLED_STAR | ATTACHMENT | (code << 3));
                assert_eq!(b.status.map(|(s, _)| s), visible.then_some(role));
                if let Some((_, r)) = b.status { assert!(r.right < b.subject.left); }
                assert_eq!(b.subject.left - plain.subject.left, if visible { 20 } else { 0 });
                assert_eq!(b.subject.right, plain.subject.right);
                assert_eq!(b.date.unwrap().left, plain.date.unwrap().left);
                assert_eq!(b.attachment.unwrap().left, plain.attachment.unwrap().left);
                assert_eq!(b.star.unwrap().left, plain.star.unwrap().left);
                assert_eq!(b.summary.unwrap().left, plain.summary.unwrap().left);
            }
        }
    }

    #[cfg(windows)]
    #[test]
    fn owner_draw_paints_distinct_status_and_clip_contours_and_clears_them_on_reuse() {
        #[link(name = "gdi32")]
        unsafe extern "system" {
            fn CreateCompatibleDC(reference: isize) -> isize;
            fn CreateBitmap(w: i32, h: i32, planes: u32, bits: u32, data: *const u8) -> isize;
            fn DeleteDC(dc: isize) -> i32;
            fn GetPixel(dc: isize, x: i32, y: i32) -> u32;
        }
        let theme = Theme { dark: false, high_contrast: true, background: 0xffffff,
            text: 0x090909, accent: 0x804000, accent_text: 0xfeffff };
        let surfaces = Surfaces::new(&theme);
        let painter = Painter { dpi: 192, line: 48, ..Painter::default() };
        let area = Rect { left: 0, top: 0, right: 260, bottom: 64 };
        let dc = unsafe { CreateCompatibleDC(0) };
        assert_ne!(dc, 0);
        let bmp = unsafe { CreateBitmap(260, 64, 1, 32, std::ptr::null()) };
        assert_ne!(bmp, 0);
        let old = unsafe { SelectObject(dc, bmp) };
        assert_ne!(old, 0);
        let mut captures = Vec::new();
        let mut statuses = Vec::new();
        for rtl in [false, true] {
            let clip = boxes(area, 192, 48, rtl, 0, 0, ATTACHMENT).attachment.unwrap();
            for (state, plan) in [(0, ATTACHMENT), (1, ATTACHMENT), (1, 0)] {
                painter.paint(dc, area, state, rtl, super::super::PaintRow {
                    plan, ..Default::default()
                }, &surfaces);
                let pixels = [14, 18, 20, 24, 27, 30, 33].map(|y|
                    unsafe { GetPixel(dc, clip.left + 24, clip.top + y) });
                captures.push((state, plan, pixels));
            }
            // Known ink probes on the reply stem, forward stem and lower compare
            // arrow respectively. RTL mirrors the drawable itself as well as its slot.
            let (_, slot) = boxes(area, 192, 48, rtl, 0, 0, 1 << 3).status.unwrap();
            for (state, code) in [(0, 1), (0, 2), (1, 3), (1, 0)] {
                painter.paint(dc, area, state, rtl, super::super::PaintRow {
                    plan: code << 3, ..Default::default()
                }, &surfaces);
                let pixels = [(30,25), (4,25), (8,22)].map(|(x,y)| unsafe {
                    GetPixel(dc, if rtl { slot.right - 1 - x } else { slot.left + x }, slot.top + y)
                });
                statuses.push((state, code, pixels));
            }
        }
        unsafe { SelectObject(dc, old); DeleteObject(bmp); DeleteDC(dc); }
        for (state, code, pixels) in statuses {
            let (ink, bg) = if state == 1 { (theme.accent_text, theme.accent) } else { (theme.text, theme.background) };
            let expected = [1,2,3].map(|value| if code == value { ink } else { bg });
            assert_eq!(pixels, expected, "wrong status silhouette for code {code}");
        }
        for (state, plan, pixels) in captures {
            let (ink, bg) = if state == 1 { (theme.accent_text, theme.accent) } else { (theme.text, theme.background) };
            assert_eq!(pixels, if plan == 0 { [bg; 7] } else { [ink, bg, ink, bg, ink, bg, ink] });
        }
    }

    #[test]
    fn native_height_limit_at_large_text_sizes_only_draws_complete_summary_lines() {
        let area = Rect { left: 0, top: 0, right: 600, bottom: 255 };
        for (requested, font_height, lines) in [(2,84,2), (2,100,1), (2,160,0),
            (6,32,6), (6,42,5), (6,84,2), (6,160,0)] {
            let b = boxes(area, 192, font_height, false, requested, 0, FILLED_STAR | ATTACHMENT);
            assert_eq!(b.subject.bottom - b.subject.top, font_height);
            assert_eq!(b.summary.map_or(0, |r| r.bottom - r.top), lines * font_height);
        }
    }
    #[test]
    fn bounds_stay_disjoint_and_mirror_at_multiple_scales() {
        for w in (0..700).step_by(7) {
            for dpi in [96, 144, 288] {
                let r = row(w);
                let a = boxes(r, dpi, 18, false, 2, 67, FILLED_STAR | ATTACHMENT | (3 << 3));
                let b = boxes(r, dpi, 18, true, 2, 67, FILLED_STAR | ATTACHMENT | (3 << 3));
                for (t, u) in [
                    (Some(a.subject), Some(b.subject)),
                    (a.summary, b.summary),
                    (a.date, b.date),
                    (a.star, b.star),
                    (a.attachment, b.attachment),
                    (a.status.map(|s| s.1), b.status.map(|s| s.1)),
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
                if let Some(clip) = a.attachment {
                    assert!(a.subject.right < clip.left);
                    assert!(a.subject.top <= clip.top && clip.bottom <= a.subject.bottom);
                    if let Some(d) = a.date { assert!(clip.right < d.left); }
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
