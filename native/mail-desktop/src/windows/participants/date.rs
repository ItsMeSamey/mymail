//! Reader placement for the selected row's already localized display date.
use crate::windows::api::{
    last_error, wide, CreateWindowExW, GetModuleHandleW, Hwnd, Rect, SendMessageW, SetWindowTextW,
    WS_CHILD,
};
use smallthingz_native_ui::mail::adaptive_layout::Rect as Area;
use std::ptr;

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct Size {
    width: i32,
    height: i32,
}

#[cfg_attr(windows, link(name = "user32"))]
unsafe extern "system" {
    fn GetDC(hwnd: Hwnd) -> isize;
    fn ReleaseDC(hwnd: Hwnd, dc: isize) -> i32;
    fn DrawTextW(dc: isize, text: *const u16, n: i32, bounds: *mut Rect, flags: u32) -> i32;
}
#[cfg_attr(windows, link(name = "gdi32"))]
unsafe extern "system" {
    fn SelectObject(dc: isize, object: isize) -> isize;
    fn GetTextExtentPoint32W(dc: isize, text: *const u16, n: i32, size: *mut Size) -> i32;
}

// Both participant lines use the exact font installed on their STATIC.
pub(super) fn with_text_dc<T>(hwnd: Hwnd, f: impl FnOnce(isize) -> T) -> Option<T> {
    unsafe {
        let dc = GetDC(hwnd);
        if dc == 0 { return None; }
        let font = SendMessageW(hwnd, 0x31, 0, 0); // WM_GETFONT
        let old = if font != 0 { SelectObject(dc, font) } else { 0 };
        let result = f(dc);
        if old != 0 && old != -1 { SelectObject(dc, old); }
        ReleaseDC(hwnd, dc);
        Some(result)
    }
}

pub(super) fn text_width(dc: isize, text: &[u16]) -> Option<i32> {
    let len = i32::try_from(text.len()).ok()?;
    let mut size = Size::default();
    (unsafe { GetTextExtentPoint32W(dc, text.as_ptr(), len, &mut size) } != 0).then_some(size.width)
}

pub(in crate::windows) struct Areas {
    pub sender: Area,
    pub address: Area,
    pub date: Area,
    pub body: Area,
}
pub(in crate::windows) struct Date {
    hwnd: Hwnd,
    text: Vec<u16>, // terminated for the STATIC; omit the terminator for GDI metrics
    size: Size,
    wrap: Option<(i32, i32)>, // width -> requested height; invalidated on font/date change
}

impl Date {
    pub(in crate::windows) fn new(root: Hwnd, id: u16) -> Result<Self, String> {
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                wide("STATIC").as_ptr(),
                ptr::null(),
                WS_CHILD | 0x80 | 0x2000,
                0,
                0,
                1,
                1,
                root,
                id as isize,
                GetModuleHandleW(ptr::null()),
                ptr::null_mut(),
            )
        }; // SS_NOPREFIX | SS_EDITCONTROL: winding dates may wrap; '&' is literal.
        if hwnd == 0 {
            return Err(last_error("Create message date"));
        }
        Ok(Self {
            hwnd,
            text: vec![0],
            size: Size::default(),
            wrap: None,
        })
    }

    pub(in crate::windows) fn hwnd(&self) -> Hwnd {
        self.hwnd
    }

    pub(in crate::windows) fn set(&mut self, date: &[u16]) -> bool {
        if self.text.strip_suffix(&[0]) == Some(date) {
            return false;
        }
        self.text.clear();
        self.text.extend_from_slice(date);
        self.text.push(0);
        unsafe { SetWindowTextW(self.hwnd, self.text.as_ptr()) };
        self.remeasure();
        true
    }

    fn with_font<T>(&self, f: impl FnOnce(isize, *const u16, i32) -> T) -> Option<T> {
        let length = i32::try_from(self.text.len() - 1).ok().filter(|&n| n > 0)?;
        with_text_dc(self.hwnd, |dc| f(dc, self.text.as_ptr(), length))
    }

    pub(in crate::windows) fn remeasure(&mut self) {
        self.wrap = None;
        self.size = self
            .with_font(|dc, s, n| {
                let mut size = Size::default();
                if unsafe { GetTextExtentPoint32W(dc, s, n, &mut size) } == 0 {
                    Size::default()
                } else {
                    size
                }
            })
            .unwrap_or_default();
    }

    pub(in crate::windows) fn layout(
        &mut self,
        area: Area,
        row: i32,
        sender_lines: u8,
        scale: f32,
        rtl: bool,
    ) -> Areas {
        let wrapped = if area.width <= 0 || self.size.width <= area.width {
            self.size.height
        } else if let Some((width, height)) = self.wrap.filter(|(w, _)| *w == area.width) {
            debug_assert_eq!(width, area.width);
            height
        } else {
            let h = self
                .with_font(|dc, s, n| {
                    let mut bounds = Rect {
                        right: area.width,
                        ..Rect::default()
                    };
                    // Match STATIC line breaks using the selected native font.
                    let h =
                        unsafe { DrawTextW(dc, s, n, &mut bounds, 0x400 | 0x10 | 0x800 | 0x2000) };
                    if bounds.right > area.width {
                        0
                    } else {
                        h
                    }
                })
                .unwrap_or(0);
            self.wrap = Some((area.width, h));
            h
        };
        let inline = sender_lines > 0
            && self.size.width > 0
            && crate::reader_envelope::inline_date(
                area.width,
                self.size.width,
                self.size.height as f32,
                scale,
            );
        arrange(
            area,
            row,
            sender_lines,
            self.size,
            wrapped,
            inline,
            (8.0 * scale).round() as i32,
            rtl,
        )
    }
}

// Date and sender share one line when the portable header policy permits it.
// Otherwise consume one full wrapped line group only if it fits (never clip text).
fn arrange(
    area: Area,
    row: i32,
    sender_lines: u8,
    size: Size,
    wrapped: i32,
    inline: bool,
    gap: i32,
    rtl: bool,
) -> Areas {
    let mut a = Areas {
        sender: Area::default(),
        address: Area::default(),
        date: Area::default(),
        body: area,
    };
    if area.width <= 0 || area.height <= 0 {
        return a;
    }
    let height = if sender_lines > 0 { row.clamp(0, area.height) } else { 0 };
    if sender_lines > 0 {
        a.sender = Area { height, ..area };
    }
    let mut used = height;
    if sender_lines == 2 {
        let height = row.clamp(0, area.height - used);
        a.address = Area { y: area.y + used, height, ..area };
        used += height;
    }
    if size.width > 0 && size.height > 0 {
        if inline && size.height <= height && size.width.saturating_add(gap) < area.width {
            let offset = size.width + gap;
            let y = area.y + (height - size.height) / 2;
            let x = if rtl {
                area.x
            } else {
                area.x + area.width - size.width
            };
            a.date = Area {
                x,
                y,
                width: size.width,
                height: size.height,
            };
            a.sender.width -= offset;
            if rtl {
                a.sender.x += offset;
            }
        } else if wrapped > 0 && wrapped <= area.height - used {
            let line = wrapped.max(row).min(area.height - used);
            a.date = Area {
                y: area.y + used + (line - wrapped) / 2,
                height: wrapped,
                ..area
            };
            used += line;
        }
    }
    a.body.y += used;
    a.body.height -= used;
    a
}

#[cfg(test)]
mod tests {
    use super::*;
    fn area(width: i32, height: i32) -> Area {
        Area {
            x: 5,
            y: 7,
            width,
            height,
        }
    }
    #[test]
    fn inline_geometry_mirrors_and_keeps_body_full_width() {
        for rtl in [false, true] {
            let d = arrange(
                area(340, 160),
                32,
                1,
                Size {
                    width: 83,
                    height: 19,
                },
                19,
                true,
                8,
                rtl,
            );
            assert_eq!((d.sender.width, d.date.width, d.date.height), (249, 83, 19));
            if rtl {
                assert_eq!(d.date.x + 83 + 8, d.sender.x);
            } else {
                assert_eq!(d.sender.x + 249 + 8, d.date.x);
            }
            assert_eq!(
                d.body,
                Area {
                    x: 5,
                    y: 39,
                    width: 340,
                    height: 128
                }
            );
        }
    }
    #[test]
    fn narrow_dates_wrap_without_stealing_sender_or_overlapping_body() {
        let size = Size {
            width: 226,
            height: 16,
        };
        for sender in [false, true] {
            let d = arrange(area(94, 160), 26, u8::from(sender), size, 64, false, 8, false);
            assert_eq!(
                d.date,
                Area {
                    x: 5,
                    y: if sender { 33 } else { 7 },
                    width: 94,
                    height: 64
                }
            );
            assert_eq!(d.date.y + 64, d.body.y);
            assert_eq!(d.body.y + d.body.height, 167);
        }
        let d = arrange(area(94, 45), 26, 1, size, 64, false, 8, false);
        assert_eq!(d.date, Area::default()); // Don't mount a cut-off date.
        assert_eq!(d.body.height, 19);
        for rtl in [false, true] {
            let d = arrange(area(94, 160), 26, 2, size, 64, false, 8, rtl);
            assert_eq!(d.address, Area { x: 5, y: 33, width: 94, height: 26 });
            assert_eq!(d.date.y, d.address.y + d.address.height);
            assert_eq!(d.body.y, d.date.y + d.date.height);
        }
    }
    #[test]
    fn missing_date_takes_no_vertical_space() {
        let d = arrange(
            area(260, 100),
            30,
            0,
            Size::default(),
            0,
            false,
            8,
            false,
        );
        assert_eq!(d.date, Area::default());
        assert_eq!(d.body, area(260, 100));
    }
}
