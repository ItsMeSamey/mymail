//! Encode one small shared material tile for GTK's cached CSS background.
use smallthingz_native_ui::surface::{fill_grain, GRAIN_SEED};
use std::ffi::{c_char, c_int, c_uint, c_void};
use std::fs::File;
use std::io::Write;
use std::os::fd::{AsRawFd, FromRawFd};
use std::ptr;

type Object = *mut c_void;
const SIDE: usize = 64;
// A repeated desktop-window texture should not compete with glyphs on large
// flat panes. Share this paint opacity with the contrast calculation.
pub(super) const PAINT_ALPHA: u8 = 61; // 24% of an 8-bit paint layer

#[link(name = "libgdk_pixbuf-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gdk_pixbuf_new_from_data(
        data: *const u8, colorspace: c_int, alpha: c_int, bps: c_int,
        width: c_int, height: c_int, stride: c_int,
        destroy: Option<unsafe extern "C" fn(*mut u8, Object)>, arg: Object,
    ) -> Object;
    fn gdk_pixbuf_save_to_bufferv(
        pixbuf: Object, bytes: *mut *mut c_char, len: *mut usize, format: *const c_char,
        keys: *mut *mut c_char, values: *mut *mut c_char, error: *mut Object,
    ) -> c_int;
}
#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_free(ptr: Object);
}
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" { fn g_object_unref(obj: Object); }
unsafe extern "C" {
    fn memfd_create(name: *const c_char, flags: c_uint) -> c_int;
    fn fcntl(fd: c_int, operation: c_int, ...) -> c_int;
}

// From the Linux userspace ABI (linux/{memfd,fcntl}.h).
const MFD_CLOEXEC_ALLOW_SEALING: c_uint = 0x1 | 0x2;
const F_ADD_SEALS: c_int = 1024 + 9;
const IMMUTABLE: c_int = 0x1 | 0x2 | 0x4 | 0x8; // seal, shrink, grow, write

fn tile() -> [u32; SIDE * SIDE] {
    let mut px = [0; SIDE * SIDE];
    fill_grain(&mut px, GRAIN_SEED);
    for p in &mut px {
        // Shared surface pixels are ARGB; GdkPixbuf requires bytewise RGBA on all CPUs.
        let alpha = ((*p >> 24) * u32::from(PAINT_ALPHA) + 127) / 255;
        *p = ((*p << 8) | alpha).to_be();
    }
    px
}

pub(super) struct Grain(File);
impl Grain {
    pub(super) fn new() -> Option<Self> {
        let pixels = tile();
        let mut bytes = ptr::null_mut();
        let mut size = 0;
        unsafe {
            let fd = memfd_create(c"mail-grain".as_ptr(), MFD_CLOEXEC_ALLOW_SEALING);
            if fd < 0 { return None; }
            let mut file = File::from_raw_fd(fd);
            // Synchronous borrowed pixels: release the pixbuf before our array drops.
            let pixbuf = gdk_pixbuf_new_from_data(pixels.as_ptr().cast(), 0, 1, 8, SIDE as c_int,
                SIDE as c_int, (SIDE * 4) as c_int, None, ptr::null_mut());
            if pixbuf.is_null() { return None; }
            let ok = gdk_pixbuf_save_to_bufferv(pixbuf, &mut bytes, &mut size, c"png".as_ptr(),
                ptr::null_mut(), ptr::null_mut(), ptr::null_mut());
            g_object_unref(pixbuf);
            if ok == 0 || bytes.is_null() { return None; }
            let write = file.write_all(std::slice::from_raw_parts(bytes.cast(), size));
            g_free(bytes.cast());
            write.ok()?;
            if fcntl(fd, F_ADD_SEALS, IMMUTABLE) < 0 { return None; }
            Some(Self(file))
        }
    }

    pub(super) fn css_url(&self) -> String {
        // GTK3's generic GIO URL loader does not implement data:. Reopens this
        // sealed anonymous file at offset zero even after delayed CSS resolution.
        format!("url(\"file:///proc/self/fd/{}\")", self.0.as_raw_fd())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn grain_preserves_shared_rgba_and_encodes_a_bounded_png() {
        let px = tile();
        assert!(px.iter().all(|p| {
            let [r, g, b, a] = p.to_ne_bytes();
            r == g && g == b && matches!(r, 0 | 255) && (1..=4).contains(&a)
        }));
        assert!(px.iter().any(|p| p.to_ne_bytes()[0] == 255));
        assert!(px.iter().any(|p| p.to_ne_bytes()[0] == 0));
        // All three channels coincide, so this bounds luminance modulation on
        // the light/dark neutral reader surfaces as well as stored PNG alpha.
        for base in [0i32, 14, 246, 252] {
            let visible = |p: &u32| {
                let [paint, _, _, a] = p.to_ne_bytes().map(i32::from);
                (base * (255 - a) + paint * a + 127) / 255
            };
            let min = px.iter().map(visible).min().unwrap();
            let max = px.iter().map(visible).max().unwrap();
            assert!(max > min && max - min <= 4, "grain range {min}..{max} on {base}");
        }
        let mut image = Grain::new().expect("GTK3's PNG codec and anonymous file");
        let path = format!("/proc/self/fd/{}", image.0.as_raw_fd());
        assert_eq!(image.css_url(), format!("url(\"file://{path}\")"));
        let png = std::fs::read(&path).unwrap();
        assert_eq!(&png[..8], b"\x89PNG\r\n\x1a\n");
        assert!(png.len() < 16_384);
        assert_eq!(&png[16..24], &[0, 0, 0, 64, 0, 0, 0, 64]);
        assert!(image.0.write_all(b"x").is_err());
    }
}
