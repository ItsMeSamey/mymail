//! Per-user presentation preferences. Widths are stored in logical pixels,
//! independent of the display DPI and current window size.
use smallthingz_native_ui::mail::adaptive_layout::{Divider, PaneState};
use crate::{calendar::InboxDateFormat, store::{InboxSort, PreviewLines}};
use std::ffi::c_void;
use std::ptr;

type HKey = *mut c_void;
const HKCU: HKey = -2_147_483_647isize as HKey;
const PRESENTATION: &str = r"Software\SmallThingz\Mail\Presentation";
const WIDTHS: &str = "PaneWidths";
const REG_BINARY: u32 = 3;
const REG_DWORD: u32 = 4;
const SHOW_NAMES: &str = "ShowCorrespondentNames";
const SENDER_FIRST: &str = "SenderAboveSubject";
const PREVIEW_LINES: &str = "PreviewLines";
const DATE_FORMAT: &str = "DateTimeFormat";
const RRF_RT_REG_BINARY: u32 = 0x08;
const RRF_RT_REG_DWORD: u32 = 0x10;

#[link(name = "advapi32")]
extern "system" {
    fn RegGetValueW(
        key: HKey, subkey: *const u16, name: *const u16, flags: u32,
        kind: *mut u32, data: *mut c_void, size: *mut u32,
    ) -> i32;
    fn RegDeleteKeyValueW(key: HKey, subkey: *const u16, name: *const u16) -> i32;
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
    read_value(subkey, name, flags).ok().flatten()
}

fn read_value<const N: usize>(subkey: &str, name: &str, flags: u32) -> std::io::Result<Option<[u8; N]>> {
    let mut value = [0; N];
    let mut size = N as u32;
    let rc = unsafe {
        RegGetValueW(HKCU, wide(subkey).as_ptr(), wide(name).as_ptr(), flags, ptr::null_mut(),
            value.as_mut_ptr().cast(), &mut size)
    };
    match rc {
        0 if size as usize == N => Ok(Some(value)),
        0 => Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "Unexpected preference size.")),
        2 | 3 => Ok(None), // value/key or path not found
        _ => Err(std::io::Error::from_raw_os_error(rc)),
    }
}

pub(super) fn load(state: &mut PaneState) {
    presentation_key(|key| {
        // Retain the old pair as a read-only fallback for each unmigrated divider.
        if let Some([a,b,c,d,e,f,g,h]) = read::<8>(key, WIDTHS, RRF_RT_REG_BINARY) {
            state.restore_widths(f32::from_le_bytes([a,b,c,d]), f32::from_le_bytes([e,f,g,h]));
        }
        let load = |divider, fallback| read::<4>(key, width_key(divider), RRF_RT_REG_DWORD)
            .map(f32::from_le_bytes).filter(|n| n.is_finite() && *n > 0.).unwrap_or(fallback);
        let (folders, feed) = state.remembered_widths();
        state.restore_widths(load(Divider::Folders, folders), load(Divider::Feed, feed));
    });
}

fn width_key(divider: Divider) -> &'static str {
    match divider { Divider::Folders => "FolderPaneWidth", Divider::Feed => "FeedPaneWidth" }
}

pub(super) fn width(state: &PaneState, divider: Divider) -> f32 {
    let (folders, feed) = state.remembered_widths();
    match divider { Divider::Folders => folders, Divider::Feed => feed }
}

pub(super) fn save_width(divider: Divider, width: f32) {
    // No read/modify/write of a pair: another window/process owns its own commit.
    // As before, an unwritable preference doesn't roll back the local layout.
    let _ = write_dword(width_key(divider), width.to_bits());
}

// List presentation is a user preference, not a fact about this mailbox.
fn presentation_key<T>(f: impl FnOnce(&str) -> T) -> T {
    #[cfg(not(test))]
    { f(PRESENTATION) }
    #[cfg(test)]
    { test_key::KEY.with(|key| f(&key.0)) }
}

pub(super) fn sender_first() -> bool {
    presentation_key(|key| read::<4>(key, SENDER_FIRST, RRF_RT_REG_DWORD)) == Some(1u32.to_le_bytes())
}

pub(super) fn save_sender_first(enabled: bool) -> Result<(), String> {
    write_dword(SENDER_FIRST, u32::from(enabled))
}

pub(super) fn show_correspondent_names() -> bool {
    match read_index(SHOW_NAMES) {
        Some(0) => false,
        Some(1) => true,
        _ => crate::store::InboxAppearance::default().show_correspondent_names,
    }
}

pub(super) fn save_correspondent_names(enabled: bool) -> Result<(), String> {
    write_dword(SHOW_NAMES, u32::from(enabled))
}

pub(super) fn preview_lines() -> PreviewLines {
    read_index(PREVIEW_LINES).and_then(PreviewLines::new).unwrap_or_default()
}

fn read_index(name: &str) -> Option<u8> {
    presentation_key(|key| read::<4>(key, name, RRF_RT_REG_DWORD))
        .map(u32::from_le_bytes).and_then(|n| u8::try_from(n).ok())
}

// Length-delimited, opaque account/folder identity. Never store a translated caption.
const FOLDER_TOKEN_LIMIT: usize = 8288;
pub(super) fn startup_folder(name: &str) -> Result<Option<String>, String> {
    let mut units = vec![0u16; FOLDER_TOKEN_LIMIT + 1];
    let mut size = (2 * units.len()) as u32;
    let rc = presentation_key(|key| unsafe {
        RegGetValueW(HKCU, wide(key).as_ptr(), wide(name).as_ptr(), 2, ptr::null_mut(),
            units.as_mut_ptr().cast(), &mut size) // RRF_RT_REG_SZ
    });
    match rc {
        2 | 3 => Ok(None),
        0 if size >= 2 && size % 2 == 0 && size as usize / 2 <= units.len() => {
            let n = size as usize / 2 - 1;
            if units[n] == 0 && !units[..n].contains(&0) {
                if let Ok(token) = String::from_utf16(&units[..n]) { return Ok(Some(token)); }
            }
            Err("Invalid stored folder preference.".into())
        }
        0 => Err("Invalid stored folder preference size.".into()),
        rc => Err(format!("Unable to read the folder preference: {}", std::io::Error::from_raw_os_error(rc))),
    }
}

pub(super) fn save_startup_folder(name: &str, token: Option<&str>) -> Result<(), String> {
    let rc = if let Some(token) = token {
        if token.len() > FOLDER_TOKEN_LIMIT || !token.is_ascii() || token.contains('\0') {
            return Err("Invalid folder preference.".into());
        }
        let units = wide(token);
        presentation_key(|key| unsafe {
            RegSetKeyValueW(HKCU, wide(key).as_ptr(), wide(name).as_ptr(), 1, // REG_SZ
                units.as_ptr().cast(), (2 * units.len()) as u32)
        })
    } else {
        presentation_key(|key| unsafe { RegDeleteKeyValueW(HKCU, wide(key).as_ptr(), wide(name).as_ptr()) })
    };
    if rc == 0 || (token.is_none() && matches!(rc, 2 | 3)) { Ok(()) }
    else { Err(format!("Unable to save the folder preference: {}", std::io::Error::from_raw_os_error(rc))) }
}

// Value name is the shared canonical *account* key, never a global order.
pub(super) fn inbox_sort(name: &str) -> Result<InboxSort, String> {
    let value = presentation_key(|key| read_value::<4>(key, name, RRF_RT_REG_DWORD))
        .map_err(|e| format!("Unable to read the message order: {e}"))?;
    match value.map(u32::from_le_bytes) {
        None => Ok(InboxSort::default()),
        Some(raw) => u16::try_from(raw).ok().and_then(InboxSort::decode)
            .ok_or_else(|| "Unrecognized message order preference.".to_owned()),
    }
}

#[cfg(test)]
pub(super) fn fixture_legacy_widths(folders: f32, feed: f32) {
    let data = [folders.to_le_bytes(), feed.to_le_bytes()].concat();
    presentation_key(|key| assert_eq!(unsafe {
        RegSetKeyValueW(HKCU, wide(key).as_ptr(), wide(WIDTHS).as_ptr(), REG_BINARY,
            data.as_ptr().cast(), data.len() as u32)
    }, 0));
}

#[cfg(test)]
pub(super) fn fixture_invalid_dword(name: &str) { write_dword(name, u32::MAX).unwrap(); }

pub(super) fn save_inbox_sort(name: &str, sort: InboxSort) -> Result<(), String> {
    // One DWORD publishes the field and every remembered direction. 0/1 remain legacy Date.
    write_dword(name, u32::from(sort.encode()))
}

#[derive(Clone,Copy,PartialEq,Eq)]
pub(super) struct QuoteValue(Option<u32>); // absence and malformed DWORDs are distinct menu offers
impl QuoteValue {
    pub(super) fn style(self) -> Result<crate::reply::QuoteStyle,String> {
        match self.0 {
            None => Ok(crate::reply::QuoteStyle::default()),
            Some(raw) => crate::reply::QuoteStyle::from_index(raw)
                .ok_or_else(|| "Unrecognized reply quoting style preference.".to_owned()),
        }
    }
}
pub(super) fn quote_value(name:&str) -> Result<QuoteValue,String> {
    presentation_key(|key| read_value::<4>(key,name,RRF_RT_REG_DWORD))
        .map(|raw| QuoteValue(raw.map(u32::from_le_bytes)))
        .map_err(|e| format!("Unable to read the reply quoting style: {e}"))
}
#[cfg(test)]
pub(super) fn quote_style(name:&str) -> Result<crate::reply::QuoteStyle,String> { quote_value(name)?.style() }
pub(super) fn save_quote_style(name: &str, style: crate::reply::QuoteStyle) -> Result<(),String> {
    write_dword(name,style as u32)
}

pub(super) fn date_format() -> InboxDateFormat {
    read_index(DATE_FORMAT).and_then(InboxDateFormat::from_index).unwrap_or_default()
}

pub(super) fn save_date_format(mode: InboxDateFormat) -> Result<(), String> {
    write_dword(DATE_FORMAT, u32::from(mode.index()))
}

pub(super) fn save_preview_lines(lines: PreviewLines) -> Result<(), String> {
    write_dword(PREVIEW_LINES, u32::from(lines.get()))
}

fn write_dword(name: &str, value: u32) -> Result<(), String> {
    let rc = presentation_key(|key| unsafe {
        RegSetKeyValueW(HKCU, wide(key).as_ptr(), wide(name).as_ptr(), REG_DWORD,
            (&value as *const u32).cast(), 4)
    });
    if rc == 0 { Ok(()) } else {
        Err(format!("Unable to save the message list preference: {}", std::io::Error::from_raw_os_error(rc)))
    }
}

// HWND fixtures exercise the same registry APIs without inheriting or modifying
// an installed user's choice. Reopening a window on the same thread reads it back.
#[cfg(test)]
mod test_key {
    use super::*;
    #[link(name = "advapi32")]
    extern "system" { fn RegDeleteKeyW(key: HKey, subkey: *const u16) -> i32; }
    pub(super) struct Key(pub(super) String);
    impl Drop for Key {
        fn drop(&mut self) { unsafe { RegDeleteKeyW(HKCU, wide(&self.0).as_ptr()); } }
    }
    thread_local! {
        pub(super) static KEY: Key = Key(format!(r"Software\SmallThingz.Mail.UiTest.{}.{:?}.{}",
            std::process::id(), std::thread::current().id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
    }
}

#[cfg(test)]
#[test]
fn malformed_preview_counts_do_not_wrap_or_discard_the_independent_order() {
    save_sender_first(true).unwrap();
    write_dword(DATE_FORMAT, 3).unwrap();
    assert_eq!(date_format(), InboxDateFormat::Contextual);
    for invalid in [7, 256, 262, u32::MAX] {
        write_dword(PREVIEW_LINES, invalid).unwrap();
        write_dword(DATE_FORMAT, invalid).unwrap();
        write_dword(SHOW_NAMES, invalid).unwrap();
        assert!(show_correspondent_names()); // malformed values cannot disable this default-on option
        assert_eq!(date_format(), InboxDateFormat::Contextual);
        assert_eq!(preview_lines().get(), 2);
        assert!(sender_first());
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
