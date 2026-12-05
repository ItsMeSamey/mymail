//! System antialiased drawing for the shared storage ring's physical-pixel plan.
use super::super::{api::Rect, theme::Theme};
use crate::storage::RowKind;
use smallthingz_native_ui::{
    footer::Rect as BoxPx, mail::storage::StorageRing, ring::{RingBounds, RingPaint},
    surface::{fill_grain, GRAIN_SEED},
};
use std::{ffi::c_void, ptr};
type Obj = *mut c_void;
const PIXEL: i32 = 2;
const SIDE: usize = 32;
const GRAIN: u8 = 61;

#[repr(C)]
struct Startup { version: u32, debug: Obj, no_thread: i32, no_codecs: i32 }

#[cfg_attr(windows, link(name = "gdiplus"))]
unsafe extern "system" {
    fn GdiplusStartup(token: *mut usize, input: *const Startup, output: Obj) -> i32;
    fn GdiplusShutdown(token: usize);
    fn GdipCreateFromHDC(dc: isize, graphics: *mut Obj) -> i32;
    fn GdipDeleteGraphics(graphics: Obj) -> i32;
    fn GdipSetPageUnit(graphics: Obj, unit: i32) -> i32;
    fn GdipSetSmoothingMode(graphics: Obj, mode: i32) -> i32;
    fn GdipCreatePen1(argb: u32, width: f32, unit: i32, pen: *mut Obj) -> i32;
    fn GdipCreatePen2(brush: Obj, width: f32, unit: i32, pen: *mut Obj) -> i32;
    fn GdipSetPenWidth(pen: Obj, width: f32) -> i32;
    fn GdipSetPenColor(pen: Obj, argb: u32) -> i32;
    fn GdipDeletePen(pen: Obj) -> i32;
    fn GdipDrawEllipse(graphics: Obj, pen: Obj, x: f32, y: f32, w: f32, h: f32) -> i32;
    fn GdipDrawArc(graphics: Obj, pen: Obj, x: f32, y: f32, w: f32, h: f32, start: f32, sweep: f32) -> i32;
    fn GdipDrawLine(graphics: Obj, pen: Obj, x1: f32, y1: f32, x2: f32, y2: f32) -> i32;
    fn GdipCreateBitmapFromScan0(width: i32, height: i32, stride: i32, format: i32, pixels: *mut u8, image: *mut Obj) -> i32;
    fn GdipCreateTexture(image: Obj, wrap: i32, brush: *mut Obj) -> i32;
    fn GdipDeleteBrush(brush: Obj) -> i32;
    fn GdipDisposeImage(image: Obj) -> i32;
}

fn argb(colorref: u32) -> u32 { 0xff00_0000 | (colorref.swap_bytes() >> 8) }

fn content(r: Rect) -> Option<BoxPx> {
    let width = u32::try_from(r.right.checked_sub(r.left)?).ok()?;
    let height = u32::try_from(r.bottom.checked_sub(r.top)?).ok()?;
    if width == 0 || height == 0 { return None }
    Some(BoxPx { x: r.left.try_into().ok()?, y: r.top.try_into().ok()?, width, height })
}

fn stroke(b: RingBounds) -> (f32, f32, f32, f32) {
    let diameter = b.outer_radius + b.inner_radius;
    ((b.center_x - diameter * 0.5) as f32, (b.center_y - diameter * 0.5) as f32,
        diameter as f32, (b.outer_radius - b.inner_radius) as f32)
}

struct Texture {
    pen: Obj, brush: Obj, image: Obj,
    // GDI+ borrows scan0. Keep both buffer and image until the last consumer retires.
    pixels: Box<[u32; SIDE * SIDE]>,
}
impl Texture {
    fn new() -> Option<Self> {
        let mut t = Self { pen: ptr::null_mut(), brush: ptr::null_mut(), image: ptr::null_mut(),
            pixels: Box::new([0; SIDE * SIDE]) };
        fill_grain(t.pixels.as_mut_slice(), GRAIN_SEED);
        for c in t.pixels.iter_mut() {
            let alpha = ((*c >> 24) * u32::from(GRAIN) + 127) / 255;
            *c = alpha << 24 | (*c & 0x00ff_ffff);
        }
        unsafe {
            // PixelFormat32bppARGB: straight alpha, native little-endian BGRA.
            if GdipCreateBitmapFromScan0(SIDE as i32, SIDE as i32, 4 * SIDE as i32, 0x26200a,
                t.pixels.as_mut_ptr().cast(), &mut t.image) != 0 ||
                GdipCreateTexture(t.image, 0, &mut t.brush) != 0 ||
                GdipCreatePen2(t.brush, 1.0, PIXEL, &mut t.pen) != 0 { return None }
        }
        Some(t)
    }
}
impl Drop for Texture {
    fn drop(&mut self) { unsafe {
        if !self.pen.is_null() { GdipDeletePen(self.pen); }
        if !self.brush.is_null() { GdipDeleteBrush(self.brush); }
        if !self.image.is_null() { GdipDisposeImage(self.image); }
    }}
}

pub(super) struct Painter { token: usize, pen: Obj, grain: Option<Texture> }
impl Painter {
    pub(super) fn new() -> Self {
        let mut result = Self { token: 0, pen: ptr::null_mut(), grain: None };
        let input = Startup { version: 1, debug: ptr::null_mut(), no_thread: 0, no_codecs: 1 };
        let mut token = 0;
        if unsafe { GdiplusStartup(&mut token, &input, ptr::null_mut()) } == 0 {
            result.token = token;
            unsafe { GdipCreatePen1(0xff00_0000, 1.0, PIXEL, &mut result.pen); }
        }
        result
    }
    /// Returns the bounds for SDK hit testing in the same DC's coordinate system.
    pub(super) fn draw(&mut self, dc: isize, rect: Rect, chart: &StorageRing<RowKind>, theme: &Theme, dpi: u32)
            -> Option<RingBounds> {
        let box_px = content(rect)?;
        if dc == 0 || self.pen.is_null() { return None }
        let mut g = ptr::null_mut();
        if unsafe { GdipCreateFromHDC(dc, &mut g) } != 0 { return None }
        let scale = if dpi == 0 { 1. } else { dpi as f32 / 96. };
        let ink = argb(theme.text);
        let grain = if theme.high_contrast { 0 } else { GRAIN };
        let mut ok = unsafe { GdipSetPageUnit(g, PIXEL) == 0 && GdipSetSmoothingMode(g, 4) == 0 };
        let mut painted = false;
        let bounds = chart.paint(box_px, scale, ink, grain, |d| unsafe {
            let (x,y,diam,width) = stroke(d.bounds);
            let (pen, arc) = match d.paint {
                RingPaint::Grain { .. } => {
                    if self.grain.is_none() { self.grain = Texture::new(); }
                    let Some(t) = &self.grain else { return }; // decoration is optional
                    (t.pen, None)
                }
                RingPaint::Oval { argb } => {
                    painted = true;
                    ok &= GdipSetPenColor(self.pen, if theme.high_contrast { ink } else { argb }) == 0;
                    (self.pen, None)
                }
                RingPaint::Arc { argb, start_degrees, sweep_degrees, .. } => {
                    painted = true;
                    ok &= GdipSetPenColor(self.pen, if theme.high_contrast { ink } else { argb }) == 0;
                    (self.pen, (sweep_degrees < 360.).then_some((start_degrees, sweep_degrees)))
                }
            };
            ok &= GdipSetPenWidth(pen, width) == 0;
            ok &= match arc {
                Some((start,sweep)) => GdipDrawArc(g,pen,x,y,diam,diam,start,sweep),
                None => GdipDrawEllipse(g,pen,x,y,diam,diam)
            } == 0;
        });
        if theme.high_contrast {
            // User-chosen foreground/background only. Boundaries mark the
            // original SDK intervals without inventing minimum-sized wedges.
            unsafe {
                ok &= GdipSetPenColor(self.pen, argb(theme.background)) == 0;
                ok &= GdipSetPenWidth(self.pen, scale.max(1.)) == 0;
            }
            chart.paint(box_px, scale, ink, 0, |d| {
                if let RingPaint::Arc { start_degrees, sweep_degrees, .. } = d.paint {
                    let b=d.bounds;
                    if sweep_degrees >= 360. || f64::from(sweep_degrees).to_radians()
                        * b.inner_radius <= f64::from(scale.max(1.)) { return }
                    let (s,c)=f64::from(start_degrees).to_radians().sin_cos();
                    unsafe { ok &= GdipDrawLine(g,self.pen,(b.center_x+c*b.inner_radius) as f32,
                        (b.center_y+s*b.inner_radius) as f32,(b.center_x+c*b.outer_radius) as f32,
                        (b.center_y+s*b.outer_radius) as f32) == 0; }
                }
            });
        }
        unsafe { GdipDeleteGraphics(g); }
        bounds.filter(|_| ok && painted)
    }
}
impl Drop for Painter {
    fn drop(&mut self) {
        drop(self.grain.take());
        unsafe {
            if !self.pen.is_null() { GdipDeletePen(self.pen); }
            if self.token != 0 { GdiplusShutdown(self.token); }
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn exact_centerline_and_width_span_shared_annulus() {
        let b = RingBounds { center_x: 140., center_y: 80., outer_radius: 64., inner_radius: 40. };
        assert_eq!(stroke(b), (88., 28., 104., 24.));
        assert_eq!(argb(0x00c09020), 0xff2090c0);
    }
    #[cfg(windows)]
    #[test]
    fn offscreen_gdiplus_draws_real_shares_and_leaves_hole_unpainted() {
        use smallthingz_native_ui::ring::Segment;
        #[link(name = "gdi32")]
        unsafe extern "system" {
            fn CreateCompatibleDC(reference: isize) -> isize;
            fn CreateBitmap(w: i32, h: i32, planes: u32, bits: u32, data: *const u8) -> isize;
            fn SelectObject(dc: isize, object: isize) -> isize;
            fn GetPixel(dc: isize, x: i32, y: i32) -> u32;
            fn DeleteObject(object: isize) -> i32;
            fn DeleteDC(dc: isize) -> i32;
        }
        struct Canvas { dc: isize, bmp: isize, previous: isize }
        impl Drop for Canvas { fn drop(&mut self) { unsafe {
            if self.previous != 0 { SelectObject(self.dc, self.previous); }
            if self.bmp != 0 { DeleteObject(self.bmp); }
            if self.dc != 0 { DeleteDC(self.dc); }
        }}}
        let clear = [0_u8; 160 * 160 * 4];
        let mut c = Canvas { dc: unsafe { CreateCompatibleDC(0) }, bmp: 0, previous: 0 };
        assert_ne!(c.dc, 0);
        c.bmp = unsafe { CreateBitmap(160, 160, 1, 32, clear.as_ptr()) };
        assert_ne!(c.bmp, 0);
        c.previous = unsafe { SelectObject(c.dc, c.bmp) };
        assert_ne!(c.previous, 0);
        let mut ring = StorageRing::default();
        ring.bind(18, &[
            Segment { id: RowKind::Database, weight: 4, argb: 0xffdd2200 },
            Segment { id: RowKind::Wal, weight: 4, argb: 0xff0022dd },
        ]);
        let theme = Theme { dark: true, high_contrast: false, background: 0, text: 0xffffff,
            accent: 0xffffff, accent_text: 0 };
        let mut painter = Painter::new();
        painter.draw(c.dc, Rect { left: 0, top: 0, right: 160, bottom: 160 }, &ring, &theme, 96).unwrap();
        let at = |x,y| unsafe { GetPixel(c.dc,x,y) };
        assert_eq!(at(80,80), 0, "ring center is not a segment");
        assert_eq!(at(4,4), 0, "outside the annulus stays untouched");
        let right = at(130,80); let left = at(30,80);
        assert!((right & 255) > 190 && ((right >> 16) & 255) < 20, "right half: {right:x}");
        assert!((left & 255) < 20 && ((left >> 16) & 255) > 190, "left half: {left:x}");
    }
    #[test]
    fn zero_and_overflow_rectangles_do_not_paint() {
        assert!(content(Rect { left: 3, top: 0, right: 3, bottom: 5 }).is_none());
        assert!(content(Rect { left: i32::MIN, top: 0, right: i32::MAX, bottom: 1 }).is_none());
    }
}
