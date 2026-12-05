//! Native window colors, sampled on creation and on Windows theme broadcasts.
//! Color fields use Win32 COLORREF byte order.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Theme {
    pub dark: bool,
    pub high_contrast: bool,
    pub background: u32,
    pub text: u32,
    pub accent: u32,
    pub accent_text: u32,
}

impl Theme {
    pub fn is_change_message(message: u32) -> bool {
        // WM_SYSCOLORCHANGE, WM_SETTINGCHANGE, WM_THEMECHANGED,
        // WM_DWMCOMPOSITIONCHANGED and WM_DWMCOLORIZATIONCOLORCHANGED.
        matches!(message, 0x0015 | 0x001a | 0x031a | 0x031e | 0x0320)
    }

    fn from_colors(background: u32, text: u32, accent: u32, selected_text: Option<u32>) -> Self {
        Self {
            dark: luminance(background) < luminance(text),
            high_contrast: selected_text.is_some(),
            background, text, accent,
            accent_text: selected_text.unwrap_or_else(|| {
                let l = luminance(accent) + 0.05;
                if l / 0.05 >= 1.05 / l { 0 } else { 0xffffff }
            }),
        }
    }
}

fn colorref(r: u8, g: u8, b: u8) -> u32 {
    u32::from(r) | u32::from(g) << 8 | u32::from(b) << 16
}

fn dwm_colorref(argb: u32) -> u32 {
    let [_, r, g, b] = argb.to_be_bytes();
    colorref(r, g, b)
}

pub(super) fn luminance(color: u32) -> f64 {
    let linear = |component: u8| {
        let v = f64::from(component) / 255.0;
        if v <= 0.04045 { v / 12.92 } else { ((v + 0.055) / 1.055).powf(2.4) }
    };
    let [r, g, b, _] = color.to_le_bytes();
    0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
}

#[cfg(target_os = "windows")]
mod os {
    use super::*;
    use std::{ffi::c_void, mem::size_of, ptr::{null_mut, NonNull}};

    type Object = *mut c_void;
    #[repr(C)]
    struct Color { a: u8, r: u8, g: u8, b: u8 }
    #[repr(C)]
    struct Guid { data1: u32, data2: u16, data3: u16, data4: [u8; 8] }
    const IID_UI_SETTINGS_3: Guid = Guid {
        data1: 0x03021be4, data2: 0x5254, data3: 0x4781,
        data4: [0x81, 0x94, 0x51, 0x68, 0xf7, 0xd0, 0x6d, 0x7b],
    };
    #[repr(C)]
    struct UnknownVtable {
        query_interface: unsafe extern "system" fn(Object, *const Guid, *mut Object) -> i32,
        add_ref: unsafe extern "system" fn(Object) -> u32,
        release: unsafe extern "system" fn(Object) -> u32,
    }
    // IUISettings3.GetColorValue follows six inherited IInspectable methods.
    #[repr(C)]
    struct SettingsVtable {
        unknown: UnknownVtable,
        inspectable: [*const c_void; 3],
        get_color: unsafe extern "system" fn(Object, i32, *mut Color) -> i32,
    }
    #[repr(C)]
    struct HighContrast { size: u32, flags: u32, scheme: *mut u16 }

    #[link(name = "combase.dll", kind = "raw-dylib", modifiers = "+verbatim")]
    unsafe extern "system" {
        fn RoInitialize(mode: i32) -> i32;
        fn RoUninitialize();
        fn WindowsCreateString(source: *const u16, length: u32, value: *mut Object) -> i32;
        fn WindowsDeleteString(value: Object) -> i32;
        fn RoActivateInstance(class: Object, result: *mut Object) -> i32;
    }
    #[link(name = "user32.dll", kind = "raw-dylib", modifiers = "+verbatim")]
    unsafe extern "system" {
        fn GetSysColor(index: i32) -> u32;
        fn SystemParametersInfoW(action: u32, size: u32, output: *mut HighContrast, flags: u32) -> i32;
    }
    #[link(name = "dwmapi.dll", kind = "raw-dylib", modifiers = "+verbatim")]
    unsafe extern "system" {
        fn DwmGetColorizationColor(argb: *mut u32, opaque: *mut i32) -> i32;
        fn DwmSetWindowAttribute(window: isize, attr: u32, value: *const i32, size: u32) -> i32;
    }

    struct ComRef(NonNull<c_void>);
    impl ComRef {
        fn base(&self) -> &UnknownVtable {
            unsafe { &**self.0.as_ptr().cast::<*const UnknownVtable>() }
        }
    }
    impl Drop for ComRef {
        fn drop(&mut self) { unsafe { (self.base().release)(self.0.as_ptr()); } }
    }

    // UISettings yields the app palette; DWM tint belongs to window chrome,
    // and is only used if WinRT activation fails.
    fn app_colors() -> Option<[u32; 3]> {
        struct Apartment(bool);
        impl Drop for Apartment {
            fn drop(&mut self) { if self.0 { unsafe { RoUninitialize(); } } }
        }
        let status = unsafe { RoInitialize(0) }; // RO_INIT_SINGLETHREADED
        // Apartment already initialized in another mode remains usable.
        if status < 0 && status != 0x80010106u32 as i32 { return None; }
        let _apartment = Apartment(status >= 0);
        const CLASS: &[u8] = b"Windows.UI.ViewManagement.UISettings";
        let class: [u16; CLASS.len()] = std::array::from_fn(|i| u16::from(CLASS[i]));
        let mut name = null_mut();
        if unsafe { WindowsCreateString(class.as_ptr(), class.len() as u32, &mut name) } < 0 {
            return None;
        }
        let mut raw = null_mut();
        let hr = unsafe { RoActivateInstance(name, &mut raw) };
        unsafe { WindowsDeleteString(name); }
        if hr < 0 { return None; }
        let instance = ComRef(NonNull::new(raw)?);
        let mut raw = null_mut();
        if unsafe {
            (instance.base().query_interface)(instance.0.as_ptr(), &IID_UI_SETTINGS_3, &mut raw)
        } < 0 { return None; }
        let settings = ComRef(NonNull::new(raw)?);
        let v = unsafe { &**settings.0.as_ptr().cast::<*const SettingsVtable>() };
        let mut colors = [0; 3];
        for (dest, kind) in colors.iter_mut().zip([0, 1, 5]) { // Background, Foreground, Accent
            let mut c = Color { a: 0, r: 0, g: 0, b: 0 };
            if unsafe { (v.get_color)(settings.0.as_ptr(), kind, &mut c) } < 0 { return None; }
            *dest = colorref(c.r, c.g, c.b);
        }
        Some(colors)
    }

    const _: () = {
        assert!(size_of::<Color>() == 4);
        assert!(size_of::<Guid>() == 16);
        assert!(std::mem::offset_of!(SettingsVtable, get_color) == 6 * size_of::<Object>());
        assert!(size_of::<HighContrast>() == 8 + size_of::<Object>());
    };

    impl Theme {
        pub fn read() -> Self {
            let size = size_of::<HighContrast>() as u32;
            let mut hc = HighContrast { size, flags: 0, scheme: null_mut() };
            let high = unsafe { SystemParametersInfoW(0x0042, size, &mut hc, 0) } != 0 && hc.flags & 1 != 0;
            let system = |index| unsafe { GetSysColor(index) };
            if high {
                // COLOR_WINDOW, COLOR_WINDOWTEXT, COLOR_HIGHLIGHT, COLOR_HIGHLIGHTTEXT
                return Self::from_colors(system(5), system(8), system(13), Some(system(14)));
            }
            let [background, text, accent] = app_colors().unwrap_or_else(|| {
                let mut argb = 0;
                let mut opaque = 0;
                let accent = if unsafe { DwmGetColorizationColor(&mut argb, &mut opaque) } >= 0 {
                    dwm_colorref(argb)
                } else { system(13) };
                [system(5), system(8), accent]
            });
            Self::from_colors(background, text, accent, None)
        }

        pub fn apply_title_bar(&self, window: isize) {
            let dark = i32::from(self.dark && !self.high_contrast);
            // Older Windows versions that do not support the documented
            // DWMWA_USE_IMMERSIVE_DARK_MODE attribute retain system defaults.
            unsafe { DwmSetWindowAttribute(window, 20, &dark, size_of::<i32>() as u32); }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn winrt_and_dwm_channels_match_win32_colorref() {
        assert_eq!(colorref(0xfe, 0x7f, 0x20), 0x00207ffe);
        assert_eq!(dwm_colorref(0x24fe7f20), 0x00207ffe);
    }
    #[test]
    fn high_contrast_retains_user_colors_verbatim() {
        let p = Theme::from_colors(0x200000, 0xf0ffde, 0xffccaa, Some(0x102020));
        assert!(p.dark && p.high_contrast);
        assert_eq!((p.background, p.text, p.accent, p.accent_text), (0x200000, 0xf0ffde, 0xffccaa, 0x102020));
        assert!(!Theme::from_colors(0xffffff, 0x000000, 0xffffff, None).dark);
    }
    #[test]
    fn accent_foreground_meets_normal_text_contrast() {
        for r in (0..=255).step_by(11) { for g in (0..=255).step_by(7) { for b in (0..=255).step_by(13) {
            let accent = colorref(r,g,b);
            let theme = Theme::from_colors(0xffffff, 0, accent, None);
            let a = luminance(accent) + 0.05;
            let f = luminance(theme.accent_text) + 0.05;
            assert!(a.max(f) / a.min(f) >= 4.5, "{accent:#x}");
        }}}
    }
    #[test]
    fn native_broadcasts_only_not_paint_or_size() {
        for message in [0x15,0x1a,0x31a,0x31e,0x320] { assert!(Theme::is_change_message(message)); }
        for message in [0x05,0x0f,0x14] { assert!(!Theme::is_change_message(message)); }
    }
}
