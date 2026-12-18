//! Reproduce CursorWindow.getLong for stored values before Android narrows to Int.
use super::{sqlite3_create_function_v2, sqlite3_value_bytes, sqlite3_value_text, Handle, Result, UTF8_DIRECTONLY};
use std::ffi::c_int;
use std::{ptr, slice};

const INTEGER: c_int = 1;
const REAL: c_int = 2;
const TEXT: c_int = 3;
const NULL: c_int = 5;

#[cfg_attr(target_os = "linux", link(name = "libsqlite3.so.0", kind = "dylib", modifiers = "+verbatim"))]
#[cfg_attr(target_os = "windows", link(name = "winsqlite3", kind = "raw-dylib"))]
unsafe extern "C" {
    fn sqlite3_value_type(value: Handle) -> c_int;
    fn sqlite3_value_int64(value: Handle) -> i64;
    fn sqlite3_value_double(value: Handle) -> f64;
    fn sqlite3_result_int64(context: Handle, value: i64);
    fn sqlite3_result_error_nomem(context: Handle);
}

pub(super) fn register(db: Handle) -> Result<()> {
    const DETERMINISTIC: c_int = 0x800;
    let rc = unsafe { sqlite3_create_function_v2(db, c"mail_cursor_long".as_ptr(), 1,
        UTF8_DIRECTONLY | DETERMINISTIC, ptr::null_mut(), cursor_long, None, None, None) };
    if rc == 0 { Ok(()) } else { Err("Unable to initialize stored message number conversion.".into()) }
}

unsafe extern "C" fn cursor_long(context: Handle, _: c_int, argv: *mut Handle) {
    // SQLite supplies one protected argument. Dispatch on its type before coercion.
    let value = unsafe { *argv };
    let result = match unsafe { sqlite3_value_type(value) } {
        NULL => Some(0),
        INTEGER => Some(unsafe { sqlite3_value_int64(value) }),
        REAL => real_long(unsafe { sqlite3_value_double(value) }),
        TEXT => {
            let text = unsafe { sqlite3_value_text(value) };
            if text.is_null() {
                unsafe { sqlite3_result_error_nomem(context) };
                return;
            }
            // This is already UTF-8, so getting its byte count uses the same representation.
            let length = unsafe { sqlite3_value_bytes(value) };
            let text = unsafe { slice::from_raw_parts(text, length as usize) };
            Some(text_long(text))
        }
        _ => None,
    };
    // An unsupported input leaves SQL NULL. A stored SQL NULL returns integer zero.
    if let Some(result) = result {
        unsafe { sqlite3_result_int64(context, result) };
    }
}

fn real_long(value: f64) -> Option<i64> {
    const END: f64 = 9_223_372_036_854_775_808.0;
    (-END..END).contains(&value).then(|| value as i64)
}

fn text_long(text: &[u8]) -> i64 {
    let start = text.iter().position(|&byte| !matches!(byte, b' ' | b'\t'..=b'\r')).unwrap_or(text.len());
    let (negative, digits) = match &text[start..] {
        [b'-', digits @ ..] => (true, digits),
        [b'+', digits @ ..] => (false, digits),
        digits => (false, digits),
    };
    let (base, digits) = match digits {
        [b'0', b'x' | b'X', hex, ..] if hex.is_ascii_hexdigit() => (16, &digits[2..]),
        [b'0', ..] => (8, digits),
        _ => (10, digits),
    };

    // AOSP uses strtoll with base 0 and no end pointer. Accumulating negatively
    // represents INT64_MIN exactly and permits either sign of saturation.
    let mut result = 0i64;
    for &byte in digits {
        let digit = i64::from(match byte {
            b'0'..=b'9' => byte - b'0',
            b'a'..=b'f' => byte - b'a' + 10,
            b'A'..=b'F' => byte - b'A' + 10,
            _ => break,
        });
        if digit >= base { break; }
        result = result.saturating_mul(base).saturating_sub(digit);
        if result == i64::MIN { break; }
    }
    if negative { result } else { result.saturating_neg() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{store::{sqlite3_column_int64, sqlite3_column_type, Store}, tests::Fixture};

    #[test]
    fn store_cursor_long_matches_typed_android_vectors() {
        let fixture = Fixture::new();
        fixture.populate();
        // Pin the oracle's INTEGER type for NulDecimal across affinity versions.
        fixture.exec(c"CREATE TABLE cursor_values(id INTEGER PRIMARY KEY, name TEXT, value INTEGER);
            INSERT INTO cursor_values(name, value) VALUES
                ('Null',NULL),('NormalPositive',3),('intOverflow',2147483648),('negativeWrap',-4294967295),
                ('textDecimalCanonical','000123'),('hex','0x100000001z'),('octal','   +077x'),
                ('badOctal','08x'),('textBad','word'),('overflowText','999999999999999999999x'),
                ('underflowText','-999999999999999999999x'),
                ('NulDecimal',CAST('27'||char(0)||'after' AS INTEGER)),
                ('NulHex','0x1b'||char(0)||'after'),('NulHead',char(0)||'3'),
                ('realPositive',1.75),('realZero',-0.75),('realWrap',4294967297.25),
                ('badReal',1.0e200),('emptyBlob',X''),('asciiBlob',X'31')");
        let store = Store::open(&fixture.path()).unwrap();
        let mut rows = store.prepare(c"SELECT name,typeof(value),mail_cursor_long(value) FROM cursor_values ORDER BY id", &[]).unwrap();
        for (name, kind, expected) in [
            ("Null","null",Some(0)), ("NormalPositive","integer",Some(3)),
            ("intOverflow","integer",Some(2147483648)), ("negativeWrap","integer",Some(-4294967295)),
            ("textDecimalCanonical","integer",Some(123)), ("hex","text",Some(4294967297)),
            ("octal","text",Some(63)), ("badOctal","text",Some(0)), ("textBad","text",Some(0)),
            ("overflowText","text",Some(i64::MAX)), ("underflowText","text",Some(i64::MIN)),
            ("NulDecimal","integer",Some(27)), ("NulHex","text",Some(27)), ("NulHead","text",Some(0)),
            ("realPositive","real",Some(1)), ("realZero","real",Some(0)), ("realWrap","real",Some(4294967297)),
            ("badReal","real",None), ("emptyBlob","blob",None), ("asciiBlob","blob",None),
        ] {
            assert!(rows.next().unwrap(), "{name}");
            assert_eq!(rows.bytes(0).unwrap(), name.as_bytes());
            assert_eq!(rows.bytes(1).unwrap(), kind.as_bytes(), "{name}");
            let result_type = unsafe { sqlite3_column_type(rows.raw, 2) };
            match expected {
                Some(n) => {
                    assert_eq!(result_type, INTEGER, "{name}");
                    assert_eq!(unsafe { sqlite3_column_int64(rows.raw, 2) }, n, "{name}");
                }
                None => assert_eq!(result_type, NULL, "{name}"),
            }
        }
        assert!(!rows.next().unwrap());
    }

    #[test]
    fn cursor_long_sign_prefix_and_real_endpoints_are_exact() {
        for (text, expected) in [
            (&b"\x0b\x0c-0X8000000000000000"[..], i64::MIN),
            (&b" +9223372036854775808"[..], i64::MAX),
            (&b"  -017x"[..], -15),
            (&b"12\0f"[..], 12),
            (&b"0xZ"[..], 0),
            (&b"0b11"[..], 0),
            (&b"- 3"[..], 0),
            (&b""[..], 0),
        ] {
            assert_eq!(text_long(text), expected, "{text:?}");
        }
        assert_eq!(real_long(9_223_372_036_854_774_784.0), Some(i64::MAX - 1023));
        assert_eq!(real_long(-9_223_372_036_854_775_808.0), Some(i64::MIN));
        assert_eq!(real_long(9_223_372_036_854_775_808.0), None);
        assert_eq!(real_long(-9_223_372_036_854_777_856.0), None);
        assert_eq!(real_long(f64::NAN), None);
        assert_eq!(real_long(f64::INFINITY), None);
    }
}
