//! Static GDI materials for Mail chrome, never a document overlay.
use super::{api::Rect, theme::{fill_material_dib, Theme}};
use smallthingz_native_ui::{
    desktop_appearance::{PAINT_ALPHA, TILE_SIDE as SIDE},
    surface::{stui_v1_inspection_color, stui_v1_reader_page_ink},
};
use std::cell::Cell;

const DC_BRUSH: i32 = 18;

#[derive(Clone, Copy)]
pub(super) enum Role { Base, Selected, FeedPage, Unread }
#[repr(C)]
struct Header {
    size: u32, width: i32, height: i32, planes: u16, depth: u16, compression: u32,
    image_size: u32, x_ppm: i32, y_ppm: i32, used: u32, important: u32,
}
#[repr(C)]
struct Tile { header: Header, pixels: [u32; SIDE * SIDE] }
const _: () = assert!(std::mem::offset_of!(Tile, pixels) == 40);
#[cfg_attr(windows, link(name = "gdi32"))]
unsafe extern "system" {
    fn CreateDIBPatternBrushPt(dib: *const Tile, usage: u32) -> isize;
    fn CreateSolidBrush(color: u32) -> isize;
    fn CreatePen(style: i32, width: i32, color: u32) -> isize;
    fn DeleteObject(object: isize) -> i32;
    fn GetStockObject(index: i32) -> isize;
    fn SetDCBrushColor(dc: isize, color: u32) -> u32;
}
#[cfg_attr(windows, link(name = "user32"))]
unsafe extern "system" { fn FillRect(dc: isize, rect: *const Rect, brush: isize) -> i32; }

impl Tile {
    fn new(base: u32, ink: u32) -> Self {
        let mut tile = Self {
            header: Header {
                size: 40, width: SIDE as i32, height: -(SIDE as i32), planes: 1, depth: 32,
                compression: 0, image_size: (SIDE * SIDE * 4) as u32,
                x_ppm: 0, y_ppm: 0, used: 0, important: 0,
            },
            pixels: [0; SIDE * SIDE],
        };
        fill_material_dib(&mut tile.pixels, base, ink);
        tile
    }
}

#[derive(Clone, Copy, Default)]
struct Stroke {
    handle: isize,
    color: u32,
    width: i32,
}

pub(super) struct Surfaces {
    theme: Theme,
    colors: [u32; 4],
    inks: [u32; 4],
    alias: [u8; 4],
    handles: [isize; 4],
    strokes: [Cell<Stroke>; 2],
}
impl Surfaces {
    pub(super) fn new(t: &Theme) -> Self {
        // Existing shared material roles 6 (page) and 0 (surfaceContainerHigh)
        // are the light/dark stock Mail pair. Only the feed uses them.
        let feed_pair = |role| {
            if t.high_contrast { return (t.background, t.text); }
            let argb = stui_v1_inspection_color(u32::from(t.dark), role);
            let preferred = 0xff00_0000 | (t.text.swap_bytes() >> 8);
            let ink = stui_v1_reader_page_ink(argb, PAINT_ALPHA, preferred) as u32;
            (argb.swap_bytes() >> 8, ink.swap_bytes() >> 8) // ARGB to native COLORREF
        };
        let (page, page_ink) = feed_pair(6);
        let (raised, raised_ink) = feed_pair(0);
        let colors = [t.background, t.accent, page, raised];
        let inks = [t.text, t.accent_text, page_ink, raised_ink];
        let mut handles = [0; 4];
        let mut alias = [0; 4];
        for i in 0..colors.len() {
            if let Some(j) = (0..i).find(|&j| colors[i] == colors[j] && (t.high_contrast || inks[i] == inks[j])) {
                alias[i] = alias[j];
                continue;
            }
            alias[i] = i as u8;
            if !t.high_contrast {
                // BI_RGB + DIB_RGB_COLORS. The system owns the brush's pattern
                // data after this call; no borrowed pointer is retained.
                handles[i] = unsafe { CreateDIBPatternBrushPt(&Tile::new(colors[i], inks[i]), 0) };
            }
            if handles[i] == 0 { handles[i] = unsafe { CreateSolidBrush(colors[i]) }; }
        }
        Self { theme:*t, colors, inks, alias, handles, strokes: Default::default() }
    }
    pub(super) fn color(&self, role: Role) -> u32 { self.colors[role as usize] }
    pub(super) fn ink(&self, role: Role) -> u32 { self.inks[role as usize] }
    pub(super) fn retheme(&mut self, t: &Theme) {
        if self.theme != *t { *self = Self::new(t); }
    }
    /// Borrow a folder stroke for the synchronous draw only. The caller restores
    /// the original DC object before returning to Windows. Two slots prevent
    /// selected and unselected rows from invalidating one another.
    pub(super) fn folder_stroke(&self, selected: bool, width: i32, color: u32) -> isize {
        let slot = &self.strokes[usize::from(selected)];
        let old = slot.get();
        if old.width == width && old.color == color && old.handle != 0 {
            return old.handle;
        }
        let handle = unsafe { CreatePen(0, width, color) };
        if handle != 0 {
            slot.set(Stroke { handle, color, width });
            if old.handle != 0 { unsafe { DeleteObject(old.handle); } }
        }
        handle
    }

    /// Brush for WM_CTLCOLOR. Client-origin alignment is owned by GDI; never
    /// offset the pattern per list row or per invalidated rectangle.
    pub(super) fn brush(&self, dc: isize, role: Role) -> isize {
        let i = role as usize;
        let handle = self.handles[usize::from(self.alias[i])];
        if handle != 0 { return handle; }
        unsafe { SetDCBrushColor(dc, self.colors[i]); GetStockObject(DC_BRUSH) }
    }
    pub(super) fn fill(&self, dc: isize, rect: &Rect, role: Role) {
        let i = role as usize;
        let handle = self.handles[usize::from(self.alias[i])];
        if handle != 0 { unsafe { FillRect(dc, rect, handle); } } else {
            unsafe {
                let old = SetDCBrushColor(dc, self.colors[i]);
                FillRect(dc, rect, GetStockObject(DC_BRUSH));
                SetDCBrushColor(dc, old);
            }
        }
    }
}
impl Drop for Surfaces {
    fn drop(&mut self) {
        for slot in &self.strokes {
            let h = slot.get().handle;
            if h != 0 { unsafe { DeleteObject(h); } }
        }
        for h in self.handles { if h != 0 { unsafe { DeleteObject(h); } } }
    }
}

#[cfg(test)]
mod tests;
