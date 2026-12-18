use super::*;
use super::super::theme::luminance;
fn dib_pixel(color: u32) -> u32 { color.swap_bytes() >> 8 }
fn contrast(a: f64, b: f64) -> f64 { (a.max(b) + 0.05) / (a.min(b) + 0.05) }

#[test]
fn dib_encodes_the_shared_tile_top_down_in_bgr_bytes() {
    let mut grain = [0; SIDE * SIDE];
    use smallthingz_native_ui::surface::{fill_grain, GRAIN_SEED};
    fill_grain(&mut grain, GRAIN_SEED);
    let tile = Tile::new(0xaaccdd, 0); // COLORREF: red DD, green CC, blue AA
    let h = tile.header;
    assert_eq!((h.size, h.width, h.height, h.planes, h.depth, h.compression, h.image_size),
        (40, 64, -64, 1, 32, 0, 16384));
    for (grain, p) in grain.into_iter().zip(tile.pixels) {
        let a = ((grain >> 24) * 61 + 127) / 255;
        let channel = |base: u32| ((base * (255 - a) + (grain & 255) * a + 127) / 255) as u8;
        assert_eq!(p.to_le_bytes(), [channel(0xaa), channel(0xcc), channel(0xdd), 0]);
    }
}

#[test]
fn texture_never_takes_a_borderline_ink_pair_below_the_original_floor() {
    for (base, ink) in [(0x757575, 0), (0x767676, 0xffffff), (0x606060, 0), (0x747044, 0)] {
        let floor = contrast(luminance(base), luminance(ink)).min(4.5);
        let px = Tile::new(base, ink).pixels;
        assert!(px.contains(&dib_pixel(base)));
        assert!(px.iter().any(|&p| p != dib_pixel(base)), "expected visible grain");
        for p in px { assert!(contrast(luminance(dib_pixel(p)), luminance(ink)) >= floor); }
    }
}

fn palette() -> Theme {
    Theme { dark: false, high_contrast: false, background: 0xffffff, text: 0, accent: 0xffffff, accent_text: 0 }
}

#[test]
fn feed_material_uses_native_ink_when_legible_and_preserves_high_contrast_verbatim() {
    let mut t = Theme { text: 0x050315, ..palette() }; // non-neutral COLORREF, not ARGB
    let mut surfaces = Surfaces::new(&t);
    for role in [Role::FeedPage, Role::Unread] { assert_eq!(surfaces.ink(role), t.text); }
    assert_eq!((surfaces.color(Role::FeedPage), surfaces.color(Role::Unread)), (0xf6f6f6, 0xfcfcfc));
    t.text = 0xeeeeee; // Too light against the normal light material.
    surfaces.retheme(&t);
    for role in [Role::FeedPage, Role::Unread] { assert_eq!(surfaces.ink(role), 0); }
    t.high_contrast = true;
    surfaces.retheme(&t);
    for role in [Role::FeedPage, Role::Unread] {
        assert_eq!((surfaces.color(role), surfaces.ink(role)), (t.background, t.text));
    }
}

// The host fixture supplies Rust implementations of only the GDI calls used
// by this module. Do not substitute them in the Windows test executable.
#[cfg(not(windows))]
mod gdi_contract {
    use super::*;
    use std::cell::RefCell;

    #[derive(Default)]
    struct Calls { patterns: usize, solids: Vec<u32>, pens: Vec<(i32, u32)>, deleted: Vec<isize>, fills: Vec<isize>, stock: u32, fail: bool }
    thread_local! { static GDI: RefCell<Calls> = RefCell::new(Calls::default()); }
    #[export_name = "CreateDIBPatternBrushPt"]
    extern "system" fn pattern(_: *const Tile, _: u32) -> isize {
        GDI.with_borrow_mut(|g| { g.patterns += 1; if g.fail {0} else {g.patterns as isize + 50} })
    }
    #[export_name = "CreateSolidBrush"]
    extern "system" fn solid(color: u32) -> isize {
        GDI.with_borrow_mut(|g| { g.solids.push(color); if g.fail {0} else {g.solids.len() as isize + 100} })
    }
    #[export_name = "CreatePen"]
    extern "system" fn pen(_: i32, width: i32, color: u32) -> isize {
        GDI.with_borrow_mut(|g| {
            g.pens.push((width, color));
            if g.fail { 0 } else { 200 + g.pens.len() as isize }
        })
    }
    #[export_name = "DeleteObject"]
    extern "system" fn delete(h: isize) -> i32 { GDI.with_borrow_mut(|g| g.deleted.push(h)); 1 }
    #[export_name = "GetStockObject"]
    extern "system" fn stock(_: i32) -> isize { 18 }
    #[export_name = "SetDCBrushColor"]
    extern "system" fn set_color(_: isize, c: u32) -> u32 { GDI.with_borrow_mut(|g| std::mem::replace(&mut g.stock, c)) }
    #[export_name = "FillRect"]
    extern "system" fn fill(_: isize, _: *const Rect, h: isize) -> i32 { GDI.with_borrow_mut(|g| g.fills.push(h)); 1 }

    #[test]
    fn brushes_are_shared_between_equal_roles_and_replaced_only_on_theme_change() {
        GDI.with_borrow_mut(|g| *g = Calls::default());
        let mut t = palette();
        let mut surfaces = Surfaces::new(&t);
        for (role, brush) in [(Role::Base,51), (Role::Selected,51), (Role::FeedPage,52), (Role::Unread,53)] {
            surfaces.fill(1, &Rect::default(), role);
            assert_eq!(surfaces.brush(1, role), brush);
        }
        surfaces.retheme(&t);
        t.high_contrast = true;
        t.accent = 0x004466;
        surfaces.retheme(&t);
        GDI.with_borrow(|g| {
            assert_eq!(g.patterns, 3);
            assert_eq!(g.fills, [51, 51, 52, 53]);
            assert_eq!(g.solids, [t.background, t.accent]);
            assert_eq!(g.deleted, [51, 52, 53]);
        });
        assert_eq!(surfaces.brush(1, Role::Unread), surfaces.brush(1, Role::Base));
        drop(surfaces);
        GDI.with_borrow(|g| assert_eq!(g.deleted, [51, 52, 53, 101, 102]));
    }

    #[test]
    fn strokes_cache_independently_and_release_resources_across_replacement_and_failure() {
        GDI.with_borrow_mut(|g| *g = Calls::default());
        let t = palette();
        let mut surfaces = Surfaces::new(&t);
        for _ in 0..100 {
            assert_eq!(surfaces.folder_stroke(false, 2, 0x202020), 201);
            assert_eq!(surfaces.folder_stroke(true, 2, 0xffffff), 202);
        }
        GDI.with_borrow_mut(|g| g.fail = true);
        assert_eq!(surfaces.folder_stroke(false, 3, 0x202020), 0);
        assert_eq!(surfaces.folder_stroke(false, 2, 0x202020), 201);
        GDI.with_borrow_mut(|g| g.fail = false);
        assert_eq!(surfaces.folder_stroke(false, 3, 0x202020), 204);
        assert_eq!(surfaces.folder_stroke(false, 3, 0xaabbcc), 205);
        surfaces.retheme(&Theme { high_contrast: true, ..t });
        assert_eq!(surfaces.folder_stroke(false, 3, 0xaabbcc), 206);
        drop(surfaces);
        GDI.with_borrow(|g| {
            assert_eq!(g.pens.len(), 6);
            let mut retired: Vec<_> = g.deleted.iter().copied().filter(|h| *h > 200).collect();
            retired.sort_unstable();
            assert_eq!(retired, [201, 202, 204, 205, 206]);
        });
    }

    #[test]
    fn failed_brush_allocation_falls_back_without_disposing_the_stock_brush() {
        GDI.with_borrow_mut(|g| *g = Calls { fail: true, stock: 0x123456, ..Default::default() });
        let surfaces = Surfaces::new(&palette());
        surfaces.fill(1, &Rect::default(), Role::Base);
        drop(surfaces);
        GDI.with_borrow(|g| {
            assert_eq!(g.fills, [18]);
            assert_eq!(g.stock, 0x123456);
            assert!(g.deleted.is_empty());
        });
    }
}

#[cfg(windows)]
#[test]
fn actual_gdi_brush_preserves_tile_origin_across_separate_row_fills() {
    use std::{ffi::c_void, ptr};
    #[link(name = "gdi32")]
    unsafe extern "system" {
        fn CreateCompatibleDC(dc: isize) -> isize;
        fn CreateDIBSection(dc: isize, h: *const Header, usage: u32, bits: *mut *mut c_void, section: isize, offset: u32) -> isize;
        fn SelectObject(dc: isize, object: isize) -> isize;
        fn DeleteDC(dc: isize) -> i32;
        fn GdiFlush() -> i32;
    }
    struct Target { dc: isize, bitmap: isize, previous: isize }
    impl Drop for Target {
        fn drop(&mut self) {
            unsafe {
                if self.previous != 0 && self.previous != -1 { SelectObject(self.dc, self.previous); }
                if self.bitmap != 0 { DeleteObject(self.bitmap); }
                if self.dc != 0 { DeleteDC(self.dc); }
            }
        }
    }
    let header = Header { size: 40, width: 80, height: -80, planes: 1, depth: 32, compression: 0,
        image_size: 80 * 80 * 4, x_ppm: 0, y_ppm: 0, used: 0, important: 0 };
    let mut bits = ptr::null_mut();
    let mut t = Target { dc: unsafe { CreateCompatibleDC(0) }, bitmap: 0, previous: 0 };
    assert_ne!(t.dc, 0);
    t.bitmap = unsafe { CreateDIBSection(t.dc, &header, 0, &mut bits, 0, 0) };
    assert!(t.bitmap != 0 && !bits.is_null());
    t.previous = unsafe { SelectObject(t.dc, t.bitmap) };
    assert!(t.previous != 0 && t.previous != -1);
    let surface = Surfaces::new(&palette());
    let rect = |top, bottom| Rect { left: 0, top, right: 80, bottom };
    surface.fill(t.dc, &rect(0, 80), Role::Base);
    assert_ne!(unsafe { GdiFlush() }, 0);
    let full = unsafe { std::slice::from_raw_parts(bits.cast::<u32>(), 80 * 80) }.to_vec();
    assert!(full.iter().any(|p| p != &full[0]), "solid fallback is not a pattern");
    unsafe { ptr::write_bytes(bits.cast::<u32>(), 0, full.len()); }
    surface.fill(t.dc, &rect(0, 39), Role::Base);
    surface.fill(t.dc, &rect(39, 80), Role::Base);
    assert_ne!(unsafe { GdiFlush() }, 0);
    assert_eq!(full, unsafe { std::slice::from_raw_parts(bits.cast::<u32>(), full.len()) });
}
