//! GLib handles the local time zone and localized names. POSIX LC_TIME supplies field order.
use super::Widget;
use crate::calendar::{Day, Label};
use std::ffi::{c_char, CStr, CString};
use std::ptr;

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_free(ptr: Widget);
    fn g_get_real_time() -> i64;
    fn g_date_time_new_from_unix_local(seconds: i64) -> Widget;
    fn g_date_time_get_ymd(date: Widget, year: *mut i32, month: *mut i32, day: *mut i32);
    fn g_date_time_format(date: Widget, pattern: *const c_char) -> *mut c_char;
    fn g_date_time_unref(date: Widget);
    fn g_locale_to_utf8(s: *const c_char, len: isize, read: *mut usize, written: *mut usize,
        error: *mut Widget) -> *mut c_char;
}

struct Local(Widget);
impl Drop for Local { fn drop(&mut self) { unsafe { g_date_time_unref(self.0) }; } }
impl Local {
    fn at(seconds: i64) -> Option<Self> {
        let date = unsafe { g_date_time_new_from_unix_local(seconds) };
        (!date.is_null()).then(|| Self(date))
    }
    fn day(&self) -> Option<Day> {
        let (mut y, mut m, mut d) = (0, 0, 0);
        unsafe { g_date_time_get_ymd(self.0, &mut y, &mut m, &mut d) };
        Day::new(y.into(), m as usize, d.into())
    }
    fn format<T>(&self, pattern: &CStr, read: impl FnOnce(&CStr) -> T) -> Option<T> {
        unsafe {
            let text = g_date_time_format(self.0, pattern.as_ptr());
            if text.is_null() { return None; }
            let value = read(CStr::from_ptr(text));
            g_free(text.cast());
            Some(value)
        }
    }
}

pub(super) fn detail(ms: i64) -> Option<String> {
    Local::at(ms.div_euclid(1000))?.format(c"%c", |date| date.to_str().ok().map(str::to_owned))?
}

pub(super) fn full(ms: i64) -> Option<CString> {
    Local::at(ms.div_euclid(1000))?.format(c"%x", CStr::to_owned)
}

fn locale_pattern(item: libc::nl_item) -> String {
    unsafe {
        let bytes = libc::nl_langinfo(item);
        if bytes.is_null() { return String::new(); }
        if let Ok(pattern) = CStr::from_ptr(bytes).to_str() { return pattern.to_owned(); }
        let text = g_locale_to_utf8(bytes, -1, ptr::null_mut(), ptr::null_mut(), ptr::null_mut());
        if text.is_null() { return String::new(); }
        let result = CStr::from_ptr(text).to_string_lossy().into_owned();
        g_free(text.cast());
        result
    }
}

// A locale's format consists of directives (with optional padding/era/digit modifiers)
// and the following literal. Preserve the locale's order, separators and unit suffixes.
struct Field<'a> { code: char, token: &'a str, after: &'a str }

fn fields(pattern: &str) -> impl Iterator<Item = Field<'_>> {
    pattern.split('%').skip(1).filter_map(|part| {
        let pos = part.find(|c: char| !"-_0^#EO".contains(c))?;
        let code = part[pos..].chars().next()?;
        if !code.is_ascii_alphabetic() { return None; }
        Some(Field { code, token: &part[..pos + 1], after: &part[pos + 1..] })
    })
}

fn month_day(pattern: &str) -> String {
    let mut fields = fields(pattern).filter(|f| "mbBhed".contains(f.code));
    let (Some(a), Some(b)) = (fields.next(), fields.next()) else { return "%x".into() };
    let month_first = "mbBh".contains(a.code);
    let (month, day) = if month_first { (&a, &b) } else { (&b, &a) };
    let named_unit = |s: &str| s.chars().any(char::is_alphabetic);
    let month_token = if month.code == 'm' && named_unit(month.after) {
        if month.token.contains('O') { "%-Om" } else { "%-m" }
    } else { "%b" };
    let day_token = if day.token.contains('O') { "%-Od" } else { "%-d" };
    let join = if named_unit(a.after) || ("bBh".contains(month.code) && !a.after.is_empty()) {
        a.after
    } else { " " };
    let suffix = if named_unit(b.after) { b.after.trim_end() } else { "" };
    let (first, second) = if month_first { (month_token, day_token) } else { (day_token, month_token) };
    format!("{first}{join}{second}{suffix}")
}

fn numeric_date(pattern: &str) -> String {
    let mut result = String::new();
    let mut parts = fields(pattern).filter(|f| "ymYbBhed".contains(f.code)).peekable();
    let has_name = fields(pattern).any(|f| "bBh".contains(f.code));
    while let Some(f) = parts.next() {
        result.push('%');
        if f.token.contains('E') && matches!(f.code, 'y' | 'Y') {
            result.push('E');
            result.push(f.code);
        } else {
            if f.token.contains('O') { result.push('O'); }
            result.push(match f.code { 'd' | 'e' => 'd', 'y' | 'Y' => 'Y', _ => 'm' });
        }
        if parts.peek().is_some() {
            result.push_str(if has_name { "/" } else { f.after });
        } else if !has_name && f.after.chars().any(char::is_alphabetic) {
            result.push_str(f.after.trim_end());
        }
    }
    if result.is_empty() { "%x".into() } else { result }
}

fn short_time(pattern: &str, ampm: &str) -> String {
    let expanded = pattern.replace("%r", ampm).replace("%T", "%H:%M:%S").replace("%R", "%H:%M");
    let mut result = String::new();
    for f in fields(&expanded).filter(|f| "HkIlMpP".contains(f.code)) {
        if !result.is_empty() && matches!(f.code, 'p' | 'P') { result.push(' '); }
        result.push('%');
        let token = match f.code {
            'I' | 'l' if f.token.contains('O') => "-OI",
            'I' | 'l' => "-I",
            _ => f.token,
        };
        result.push_str(token);
        if f.code != 'M' || f.after.chars().any(char::is_alphabetic) {
            result.push_str(f.after.trim_end_matches(|c: char| c.is_whitespace() && f.code == 'M'));
        }
    }
    if result.is_empty() { "%R".into() } else { result.trim_end().into() }
}

pub(in crate::linux) struct Dates { today: Option<Day>, time: CString, month_day: CString, numeric: CString }
impl Dates {
    pub(in crate::linux) fn now() -> Self { Self::at(unsafe { g_get_real_time() }.div_euclid(1_000_000)) }
    pub(super) fn at(seconds: i64) -> Self {
        let date = locale_pattern(libc::D_FMT).replace("%F", "%Y-%m-%d").replace("%D", "%m/%d/%y");
        let time = short_time(&locale_pattern(libc::T_FMT), &locale_pattern(libc::T_FMT_AMPM));
        Self {
            today: Local::at(seconds).and_then(|d| d.day()),
            time: CString::new(time).unwrap(),
            month_day: CString::new(month_day(&date)).unwrap(),
            numeric: CString::new(numeric_date(&date)).unwrap(),
        }
    }
    pub(super) fn with<T>(&self, ms: i64, read: impl FnOnce(&CStr) -> T) -> Option<T> {
        let date = Local::at(ms.div_euclid(1000))?;
        let style = self.today.and_then(|now| date.day().map(|d| d.label(now))).unwrap_or(Label::FullDate);
        date.format(match style {
            Label::Time => &self.time, Label::Weekday => c"%a",
            Label::MonthDay => &self.month_day, Label::FullDate => &self.numeric,
        }, read)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_york_midnight_dst_and_new_year_change_only_the_contextual_label() {
        use std::{env, process::Command};
        const CHILD: &str = "MAIL_CONTEXTUAL_DATE_TEST";
        if env::var_os(CHILD).is_none() {
            let module = module_path!().split_once("::").unwrap().1;
            let test = format!("{module}::new_york_midnight_dst_and_new_year_change_only_the_contextual_label");
            assert!(Command::new(env::current_exe().unwrap()).args(["--exact", &test])
                .env(CHILD, "1").env("TZ", "America/New_York").env("LC_ALL", "C").status().unwrap().success());
            return;
        }
        let render = |now, stamp| Dates::at(now).with(stamp * 1000, CStr::to_owned).unwrap();
        // March 10 23:59, then March 11 00:01 following the spring DST transition.
        assert_eq!(render(1_710_129_540, 1_710_129_540).as_c_str(), c"23:59");
        assert_eq!(render(1_710_129_660, 1_710_129_540).as_c_str(), c"Sun");
        assert_eq!(render(1_710_129_660, 1_709_614_740).as_c_str(), c"Mar 4");
        assert_eq!(render(1_710_129_660, 1_709_614_800).as_c_str(), c"Tue");
        // The fall-back hour makes the elapsed time exceed six 24-hour days.
        assert_eq!(render(1_730_779_200, 1_730_176_200).as_c_str(), c"Tue");
        assert_eq!(render(1_735_838_400, 1_735_279_200).as_c_str(), c"Fri");
        assert_eq!(render(1_735_838_400, 1_735_257_600).as_c_str(), c"12/26/2024");
        assert_eq!(render(1_735_838_400, 1_735_924_860).as_c_str(), c"Jan 3");
        assert_eq!(full(1_710_129_540_000).unwrap().as_c_str(), c"03/10/24");
    }

    #[test]
    fn native_field_order_units_era_and_alt_digits_survive_the_compact_patterns() {
        assert_eq!(month_day("%m/%d/%Y"), "%b %-d");
        assert_eq!(month_day("%d/%m/%y"), "%-d %b");
        assert_eq!(month_day("%Y年%m月%d日 %A"), "%-m月%-d日");
        assert_eq!(numeric_date("%A, %B %d, %Y"), "%m/%d/%Y");
        assert_eq!(numeric_date("%d %b, %Y"), "%d/%m/%Y");
        assert_eq!(numeric_date("%Y年%m月%d日 %A"), "%Y年%m月%d日");
        assert_eq!(numeric_date("%d/%m/%Ey"), "%d/%m/%Ey");
        assert_eq!(numeric_date("%Oy/%Om/%Od"), "%OY/%Om/%Od");
        assert_eq!(short_time("%r", "%I:%M:%S %p"), "%-I:%M %p");
        assert_eq!(short_time("%OI:%OM:%OS %p", ""), "%-OI:%OM %p");
        assert_eq!(short_time("%H時%M分%S秒", ""), "%H時%M分");
        assert_eq!(short_time("%p %I시 %M분 %S초", ""), "%p %-I시 %M분");
        assert_eq!(short_time("%T", ""), "%H:%M");
    }
}

#[cfg(test)]
#[test]
fn details_preserve_local_time_within_the_same_day() {
    assert_ne!(detail(880124106000).unwrap(), detail(880127706000).unwrap());
    assert!(detail(i64::MAX).is_none());
}
