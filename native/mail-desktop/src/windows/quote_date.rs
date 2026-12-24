//! Windows 10 1903+ supplies unversioned ICU C entry points in system icu.dll.
//! Older hosts use native numeric date + short time for the feed and undated quote captions.
// Subject collation also needs system ICU in the windowless Qt helper.
const LOAD_LIBRARY_SEARCH_SYSTEM32: u32 = 0x0800;
#[link(name = "ole32")]
unsafe extern "system" {
    fn CoInitializeEx(reserved: *mut std::ffi::c_void, flags: u32) -> i32;
    fn CoUninitialize();
}
use crate::quote_date::{Api, FullDate, HourCycle, PatternApi};
use std::{ffi::{c_char, CStr}, mem};

type FarProc = unsafe extern "system" fn() -> isize;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn LoadLibraryExW(name: *const u16, file: isize, flags: u32) -> isize;
    fn GetSystemDirectoryW(buffer: *mut u16, size: u32) -> u32;
    fn GetProcAddress(module: isize, name: *const c_char) -> Option<FarProc>;
    fn FreeLibrary(module: isize) -> i32;
}

// Keep the date formatters' COM ownership. S_FALSE still owns one reference;
// RPC_E_CHANGED_MODE means the caller already owns another model.
struct Apartment(bool);
impl Drop for Apartment {
    fn drop(&mut self) { if self.0 { unsafe { CoUninitialize(); } } }
}
#[repr(C)]
struct DynamicZone {
    bias: i32, standard_name: [u16; 32], standard_date: [u16; 8], standard_bias: i32,
    daylight_name: [u16; 32], daylight_date: [u16; 8], daylight_bias: i32,
    key: [u16; 128], daylight_disabled: u8,
}
const _: () = assert!(mem::size_of::<DynamicZone>() == 432);

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GetDynamicTimeZoneInformation(current: *mut DynamicZone) -> u32;
    fn GetUserGeoID(class: i32) -> i32;
    fn GetGeoInfoW(id: i32, field: i32, output: *mut u16, size: i32, lang: u16) -> i32;
}
pub(crate) struct IcuLibrary(isize);
impl Drop for IcuLibrary {
    fn drop(&mut self) { unsafe { FreeLibrary(self.0); } }
}

struct Module { library: IcuLibrary, _apartment: Apartment }

fn system_path() -> Option<Vec<u16>> {
    let mut path = vec![0u16; 260];
    let system_dir = |buf: &mut [u16]| unsafe {
        GetSystemDirectoryW(buf.as_mut_ptr(), buf.len() as u32) as usize
    };
    let mut len = system_dir(&mut path);
    if len > path.len() {
        path.resize(len, 0); // Required size includes NUL on insufficient buffer.
        len = system_dir(&mut path);
    }
    if len == 0 || len >= path.len() { return None; }
    path.truncate(len);
    if path.last() != Some(&92) { path.push(92); }
    path.extend("icu.dll\0".encode_utf16());
    Some(path)
}

pub(crate) type SimpleCaseMap = unsafe extern "C" fn(i32) -> i32;

impl IcuLibrary {
    fn load(path: &[u16]) -> Option<Self> {
        // Load precisely the OS file, not a same-named app-local module.
        let module = unsafe { LoadLibraryExW(path.as_ptr(), 0, LOAD_LIBRARY_SEARCH_SYSTEM32) };
        (module != 0).then(|| Self(module))
    }

    unsafe fn proc(&self, name: &CStr) -> Option<FarProc> {
        GetProcAddress(self.0, name.as_ptr())
    }

    pub(crate) fn case_mapping() -> Option<(Self, SimpleCaseMap, SimpleCaseMap)> {
        // The combined system icu.dll has no COM initialization requirement.
        let library = Self::load(&system_path()?)?;
        unsafe {
            // ICU's UChar32 -> UChar32 exports use the C calling convention.
            let upper = mem::transmute::<FarProc, SimpleCaseMap>(library.proc(c"u_toupper")?);
            let lower = mem::transmute::<FarProc, SimpleCaseMap>(library.proc(c"u_tolower")?);
            Some((library, upper, lower))
        }
    }
}

impl Module {
    fn system_icu() -> Option<Self> {
        let path = system_path()?;
        let hr = unsafe { CoInitializeEx(std::ptr::null_mut(), 6) };
        if hr < 0 && hr != 0x80010106u32 as i32 { return None; }
        let apartment = Apartment(hr >= 0);
        Some(Self { library: IcuLibrary::load(&path)?, _apartment: apartment })
    }

    unsafe fn proc(&self, name: &CStr) -> Option<FarProc> {
        self.library.proc(name)
    }

    unsafe fn date_api(&self) -> Option<Api> {
        // ICU C exports are __cdecl even on 32-bit; GetProcAddress returns FARPROC.
        Some(Api {
            open: mem::transmute(self.proc(c"udat_open")?),
            format: mem::transmute(self.proc(c"udat_format")?),
            close: mem::transmute(self.proc(c"udat_close")?),
        })
    }
}

pub(super) struct Full(FullDate<Module>);

impl Full {
    pub(super) fn new(locale: &CStr, clock_24: Option<bool>) -> Option<Self> {
        if locale.to_bytes().is_empty() { return None; }
        let module = Module::system_icu()?;
        let cycle = match clock_24 { Some(true) => HourCycle::H24, Some(false) => HourCycle::H12, None => HourCycle::Locale };
        unsafe {
            // Map the actual Windows OS zone, not ICU's cached process default.
            // An unnamed/custom zone or disabled daylight transitions needs NLS.
            let mut native: DynamicZone = mem::zeroed();
            if GetDynamicTimeZoneInformation(&mut native) == u32::MAX || native.daylight_disabled != 0 { return None; }
            let n = native.key.iter().position(|&c| c == 0)?;
            if n == 0 { return None; }
            let mut geo = [0u16; 4];
            let id = GetUserGeoID(16); // GEOCLASS_NATION; GEO_ISO2 disambiguates e.g. US/CA.
            let region = (id != -1 && GetGeoInfoW(id, 4, geo.as_mut_ptr(), 4, 0) == 3
                && geo[..2].iter().all(|c| (65..=90).contains(c))).then(|| [geo[0] as u8, geo[1] as u8, 0]);
            let map: unsafe extern "C" fn(*const u16, i32, *const c_char, *mut u16, i32, *mut i32) -> i32 =
                mem::transmute(module.proc(c"ucal_getTimeZoneIDForWindowsID")?);
            let mut zone = [0u16; 128];
            let mut status = 0;
            let n = map(native.key.as_ptr(), n as i32, region.as_ref().map_or(std::ptr::null(), |s| s.as_ptr().cast()),
                zone.as_mut_ptr(), zone.len() as i32, &mut status);
            if status > 0 || !(1..zone.len() as i32).contains(&n) { return None; }
            Self::with_zone(module, locale, &zone[..n as usize], cycle)
        }
    }

    fn with_zone(module: Module, locale: &CStr, zone: &[u16], cycle: HourCycle) -> Option<Self> {
        unsafe {
            let api = module.date_api()?;
            let patterns = PatternApi {
                open: mem::transmute(module.proc(c"udatpg_open")?),
                best: mem::transmute(module.proc(c"udatpg_getBestPattern")?),
                close: mem::transmute(module.proc(c"udatpg_close")?),
                canonical_zone: mem::transmute(module.proc(c"ucal_getCanonicalTimeZoneID")?),
            };
            api.inbox_full(patterns, locale, zone, cycle, module).map(Self)
        }
    }

    pub(super) fn append(&mut self, ms: i64, out: &mut Vec<u16>) -> Option<()> {
        self.0.append_utf16(ms, out)
    }
}

pub(super) fn format(ms: i64) -> Option<String> {
    let module = Module::system_icu()?;
    unsafe { module.date_api()?.long_local(ms) } // Unchanged LONG/LONG quote attribution.
}

#[cfg(test)]
mod tests {
    use super::*;

    fn installed() -> bool {
        use std::{ffi::OsString, os::windows::ffi::OsStringExt, path::PathBuf};
        let path = system_path().expect("Windows system directory");
        PathBuf::from(OsString::from_wide(path.strip_suffix(&[0]).unwrap())).is_file()
    }

    #[test]
    fn installed_full_formatter_binds_the_stock_patterns_clock_and_explicit_zone() {
        if !installed() { return; } // older hosts retain NLS
        let moment = 1_600_545_600_000; // 2020-09-19 20:00 UTC
        let text = |zone: &str, cycle| {
            let module = Module::system_icu().expect("system ICU");
            let mut full = Full::with_zone(module, c"en-US", &zone.encode_utf16().collect::<Vec<_>>(), cycle)
                .expect("stock system ICU pattern APIs");
            let mut packed = Vec::new();
            full.append(moment, &mut packed).unwrap();
            let end = packed.len();
            full.append(moment + 1_000, &mut packed).unwrap();
            assert_eq!(packed[..end], packed[end..]);
            String::from_utf16(&packed[..end]).unwrap()
        };
        let evening = text("Etc/UTC", HourCycle::H12);
        assert!(evening.contains("9/19/2020") && evening.contains("8:00") && evening.contains("PM"));
        let next_day = text("Asia/Tokyo", HourCycle::H24);
        assert!(next_day.contains("9/20/2020") && next_day.contains("5:00") && !next_day.contains("AM"));
    }

    #[test]
    fn installed_system_formatter_distinguishes_seconds_without_a_mandatory_import() {
        if !installed() {
            assert!(format(0).is_none(), "No private ICU fallback");
            return;
        }
        // LONG time includes seconds in any supported regional locale. This is
        // not the one-minute precision of Mail's feed dates.
        let first = format(1_600_545_600_000).expect("Windows system ICU");
        let later = format(1_600_545_601_000).expect("Windows system ICU");
        assert!(!first.is_empty() && !later.is_empty() && first != later);
    }
}
