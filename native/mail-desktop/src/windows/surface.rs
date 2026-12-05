//! Static GDI materials for Mail chrome, never a document overlay.
use super::{api::Rect, theme::{luminance, Theme}};
use smallthingz_native_ui::surface::{fill_grain, GRAIN_SEED};
use std::cell::Cell;

const SIDE: usize = 64;
const PAINT_ALPHA: u32 = 61; // same effective opacity (1..=4) as the GTK material
const DC_BRUSH: i32 = 18;

#[derive(Clone, Copy)]
pub(super) enum Role { Base, Selected, Unread }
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

// Win32 colors use 0x00BBGGRR. The 32bpp DIB uses 0x00RRGGBB.
fn dib_pixel(color: u32) -> u32 { color.swap_bytes() >> 8 }
fn blend(base: u32, tone: u32, alpha: u32) -> u32 {
    let channel = |shift: u32| {
        let c = (base >> shift) & 255;
        (c * (255 - alpha) + tone * alpha + 127) / 255
    };
    channel(0) | channel(8) << 8 | channel(16) << 16
}
fn contrast(a: f64, b: f64) -> f64 { (a.max(b) + 0.05) / (a.min(b) + 0.05) }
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
        // Both grain polarities have effective 0..4 alpha. Precompose each
        // permissible shade once. Don't push borderline accent text below AA,
        // or worsen a user-specified base that already fails AA.
        let ink_luma = luminance(ink);
        let floor = contrast(luminance(base), ink_luma).min(4.5);
        let mut colors = [dib_pixel(base); 9];
        for alpha in 1..=4 {
            for (index, tone) in [(4-alpha, 0), (4+alpha, 255)] {
                let mixed = blend(base, tone, alpha);
                if contrast(luminance(mixed), ink_luma) >= floor {
                    colors[index as usize] = dib_pixel(mixed);
                }
            }
        }
        fill_grain(&mut tile.pixels, GRAIN_SEED);
        for p in &mut tile.pixels {
            let a = (((*p >> 24) * PAINT_ALPHA + 127) / 255).min(4);
            *p = colors[(if *p & 255 == 0 { 4-a } else { 4+a }) as usize];
        }
        tile
    }
}

fn unread_background(t: &Theme) -> u32 {
    let mix = |s: u32| (((t.background >> s & 255) * 15 + (t.accent >> s & 255) + 8) >> 4) as u8;
    let m = [mix(0), mix(8), mix(16)];
    if !t.high_contrast && ((t.text == 0 && m.iter().all(|&c| c >= 118))
        || (t.text == 0xffffff && m.iter().all(|&c| c <= 118))) {
        u32::from_le_bytes([m[0],m[1],m[2],0])
    } else { t.background }
}

#[derive(Clone, Copy, Default)]
struct Stroke {
    handle: isize,
    color: u32,
    width: i32,
}

pub(super) struct Surfaces {
    theme: Theme,
    colors: [u32; 3],
    alias: [u8; 3],
    handles: [isize; 3],
    strokes: [Cell<Stroke>; 2],
}
impl Surfaces {
    pub(super) fn new(t: &Theme) -> Self {
        let colors = [t.background, t.accent, unread_background(t)];
        let inks = [t.text, t.accent_text, t.text];
        let mut handles = [0; 3];
        let mut alias = [0; 3];
        for i in 0..3 {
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
        Self { theme:*t, colors, alias, handles, strokes: Default::default() }
    }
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
