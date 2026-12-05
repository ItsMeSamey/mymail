//! A single system message font per window, borrowed by all of its text controls.
use super::api::{DeleteObject, Hwnd, SendMessageW, WM_SETFONT};
use std::mem::{offset_of, size_of};

#[repr(C)]
#[derive(Clone, Copy, Default, PartialEq, Eq)]
struct LogFont {
    height: i32,
    width: i32,
    escapement: i32,
    orientation: i32,
    weight: i32,
    style: [u8; 8],
    face: [u16; 32],
}

#[repr(C)]
#[derive(Default)]
struct NonClientMetrics {
    size: u32,
    frame_and_caption: [i32; 5],
    caption: LogFont,
    small_caption_size: [i32; 2],
    small_caption: LogFont,
    menu_size: [i32; 2],
    menu: LogFont,
    status: LogFont,
    message: LogFont,
    padded_border: i32,
}

const _: () = {
    assert!(size_of::<LogFont>() == 92);
    assert!(offset_of!(NonClientMetrics, message) == 408);
    assert!(size_of::<NonClientMetrics>() == 504);
};

#[cfg_attr(windows, link(name = "user32"))]
unsafe extern "system" {
    fn SystemParametersInfoForDpi(
        action: u32,
        size: u32,
        metrics: *mut NonClientMetrics,
        flags: u32,
        dpi: u32,
    ) -> i32;
}
#[cfg_attr(windows, link(name = "gdi32"))]
unsafe extern "system" {
    fn CreateFontIndirectW(font: *const LogFont) -> isize;
    fn GetObjectW(object: isize, bytes: i32, out: *mut std::ffi::c_void) -> i32;
}

/// Derive once per base font change. The caller owns the returned GDI font.
pub(super) fn bold_variant(base: isize) -> Option<isize> {
    let mut spec = LogFont::default();
    let bytes = size_of::<LogFont>() as i32;
    if base == 0 || unsafe { GetObjectW(base, bytes, (&mut spec as *mut LogFont).cast()) } != bytes
    {
        return None;
    }
    spec.weight = spec.weight.max(700);
    let handle = unsafe { CreateFontIndirectW(&spec) };
    (handle != 0).then_some(handle)
}

#[derive(Default)]
pub(super) struct MessageFont {
    handle: isize,
    spec: LogFont,
}

impl MessageFont {
    /// Supply the same live controls on each refresh. They are destroyed before
    /// the window drops this font. Keep their previous font on any GDI failure.
    pub(super) fn refresh(&mut self, dpi: u32, controls: &[Hwnd]) {
        let mut metrics = NonClientMetrics {
            size: size_of::<NonClientMetrics>() as u32,
            ..Default::default()
        };
        if unsafe { SystemParametersInfoForDpi(0x29, metrics.size, &mut metrics, 0, dpi.max(96)) }
            != 0
        {
            // The native message font includes text zoom and the requested DPI.
            // Pass it through unchanged; scaling its height here doubles zoom.
            self.replace(
                metrics.message,
                controls,
                |spec| unsafe { CreateFontIndirectW(spec) },
                |window, handle| unsafe {
                    SendMessageW(window, WM_SETFONT, handle as usize, 1);
                },
                |handle| unsafe {
                    DeleteObject(handle);
                },
            );
        }
    }

    fn replace(
        &mut self,
        spec: LogFont,
        controls: &[Hwnd],
        create: impl FnOnce(&LogFont) -> isize,
        mut apply: impl FnMut(Hwnd, isize),
        retire: impl FnOnce(isize),
    ) {
        if self.handle != 0 && self.spec == spec {
            return;
        }
        let new = create(&spec);
        if new == 0 {
            return;
        }
        for &window in controls {
            apply(window, new);
        }
        let old = std::mem::replace(&mut self.handle, new);
        self.spec = spec;
        if old != 0 {
            retire(old);
        }
    }
}

impl Drop for MessageFont {
    fn drop(&mut self) {
        if self.handle != 0 {
            unsafe {
                DeleteObject(self.handle);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    #[test]
    fn uses_os_zoom_once_and_retires_old_font_after_every_control_switches() {
        let events = RefCell::new(Vec::new());
        let mut font = MessageFont::default();
        for (height, handle) in [(-12, 11), (-27, 22), (-54, 33)] {
            font.replace(
                LogFont {
                    height,
                    ..Default::default()
                },
                &[1, 2],
                |spec| {
                    assert_eq!(spec.height, height);
                    handle
                },
                |window, font| {
                    events.borrow_mut().push((window, font));
                },
                |old| {
                    events.borrow_mut().push((0, old));
                },
            );
        }
        assert_eq!(
            events.into_inner(),
            [
                (1, 11),
                (2, 11),
                (1, 22),
                (2, 22),
                (0, 11),
                (1, 33),
                (2, 33),
                (0, 22)
            ]
        );
        font.handle = 0; // synthetic handles must not reach GDI
    }

    #[test]
    fn unchanged_metrics_and_allocation_failure_keep_live_font() {
        let mut font = MessageFont {
            handle: 19,
            spec: LogFont {
                height: -18,
                ..Default::default()
            },
        };
        let not_applied = |_, _| panic!("live font should not change");
        let not_retired = |_| panic!("live font should not be retired");
        font.replace(
            font.spec,
            &[1],
            |_| panic!("unneeded allocation"),
            not_applied,
            not_retired,
        );
        let new = LogFont {
            height: -32,
            ..font.spec
        };
        font.replace(new, &[1], |_| 0, not_applied, not_retired);
        assert_eq!((font.handle, font.spec.height), (19, -18));
        font.handle = 0;
    }
}
