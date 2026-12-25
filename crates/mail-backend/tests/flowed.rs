// Use the same native entry that Android binds and the desktop reader calls.
extern crate mail_backend as _;
use std::{ffi::c_void, slice};

unsafe extern "C" {
    fn mail_deflow_v1(input: *const u16, length: usize, del_sp: bool, context: *mut c_void,
        finish: extern "C" fn(*mut c_void, *const u16, usize)) -> bool;
}

fn deflow(input: &[u16], del_sp: bool) -> Vec<u16> {
    extern "C" fn finish(context: *mut c_void, data: *const u16, len: usize) {
        // The result is borrowed from the backend for this synchronous callback only.
        unsafe { *context.cast::<Option<Vec<u16>>>() = Some(slice::from_raw_parts(data, len).to_vec()) }
    }
    let mut result: Option<Vec<u16>> = None;
    assert!(unsafe { mail_deflow_v1(input.as_ptr(), input.len(), del_sp, (&raw mut result).cast(), finish) });
    result.expect("successful reconstruction must supply the body")
}

#[test]
fn android_plain_reader_vectors() {
    let cases = include_str!("../../../android/app/src/test/resources/mime/flowed.tsv");
    assert!(!cases.is_empty());
    for line in cases.lines() {
        let mut fields = line.split('\t');
        let case = fields.next().unwrap();
        let del_sp: bool = fields.next().unwrap().parse().unwrap();
        let decode = |s: &str| s.replace("\\r\\n", "\r\n").encode_utf16().collect::<Vec<_>>();
        let wire = decode(fields.next().unwrap());
        let expected = decode(fields.next().unwrap());
        assert!(fields.next().is_none(), "{case}");
        assert_eq!(deflow(&wire, del_sp), expected, "{case}");
    }
}

#[test]
fn joining_preserves_utf16_units_including_surrogates_and_nul() {
    let input = [0xd800, 32, 13, 10, 0xdc00, 0, 0xdfff];
    assert_eq!(deflow(&input, true), [0xd800, 0xdc00, 0, 0xdfff]);
    assert_eq!(deflow(&input, false), [0xd800, 32, 0xdc00, 0, 0xdfff]);
    assert!(deflow(&[], false).is_empty());
}
