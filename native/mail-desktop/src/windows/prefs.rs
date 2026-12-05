//! Per-user presentation preferences. Widths are stored in logical pixels,
//! independent of the display DPI and current window size.
use smallthingz_native_ui::mail::adaptive_layout::PaneState;
use std::ffi::c_void;
use std::ptr;

type HKey = *mut c_void;
const HKCU: HKey = -2_147_483_647isize as HKey;
const PRESENTATION: &str = r"Software\SmallThingz\Mail\Presentation";
const WIDTHS: &str = "PaneWidths";
const REG_BINARY: u32 = 3;
const RRF_RT_REG_BINARY: u32 = 0x08;
const RRF_RT_REG_DWORD: u32 = 0x10;

#[link(name = "advapi32")]
extern "system" {
    fn RegGetValueW(
        key: HKey, subkey: *const u16, name: *const u16, flags: u32,
        kind: *mut u32, data: *mut c_void, size: *mut u32,
    ) -> i32;
    fn RegSetKeyValueW(
        key: HKey, subkey: *const u16, name: *const u16, kind: u32,
        data: *const c_void, size: u32,
    ) -> i32;
}

#[link(name = "kernel32")]
extern "system" {
    fn GetUserDefaultUILanguage() -> u16;
    fn GetLocaleInfoW(locale: u32, field: u32, out: *mut u16, capacity: i32) -> i32;
}

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(Some(0)).collect()
}

fn read<const N: usize>(subkey: &str, name: &str, flags: u32) -> Option<[u8; N]> {
    let mut value = [0; N];
    let mut size = N as u32;
    let rc = unsafe {
        RegGetValueW(HKCU, wide(subkey).as_ptr(), wide(name).as_ptr(), flags, ptr::null_mut(),
            value.as_mut_ptr().cast(), &mut size)
    };
    (rc == 0 && size as usize == N).then_some(value)
}

pub(super) fn load(state: &mut PaneState) {
    if let Some(data) = read::<8>(PRESENTATION, WIDTHS, RRF_RT_REG_BINARY) {
        let [a, b, c, d, e, f, g, h] = data;
        state.restore_widths(f32::from_le_bytes([a, b, c, d]), f32::from_le_bytes([e, f, g, h]));
    }
}

pub(super) fn save(state: &PaneState) {
    let (folders, feed) = state.remembered_widths();
    let mut data = [0; 8];
    data[..4].copy_from_slice(&folders.to_le_bytes());
    data[4..].copy_from_slice(&feed.to_le_bytes());
    // One registry value publishes both widths together. A read-only profile
    // still keeps the user's chosen dimensions for this window's lifetime.
    unsafe {
        RegSetKeyValueW(HKCU, wide(PRESENTATION).as_ptr(), wide(WIDTHS).as_ptr(), REG_BINARY,
            data.as_ptr().cast(), data.len() as u32);
    }
}

pub(super) fn text_scale() -> f32 {
    let percent = read::<4>(r"Software\Microsoft\Accessibility", "TextScaleFactor", RRF_RT_REG_DWORD)
        .map(u32::from_le_bytes).unwrap_or(100);
    percent.clamp(100, 225) as f32 / 100.0
}

pub(super) fn rtl() -> bool {
    const LOCALE_IREADINGLAYOUT: u32 = 0x70;
    const LOCALE_RETURN_NUMBER: u32 = 0x2000_0000;
    let mut direction = 0u32;
    let received = unsafe {
        GetLocaleInfoW(u32::from(GetUserDefaultUILanguage()),
            LOCALE_IREADINGLAYOUT | LOCALE_RETURN_NUMBER,
            (&mut direction as *mut u32).cast(), 2)
    };
    received == 2 && direction == 1
}
