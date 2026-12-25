//! Reconstruct format=flowed body text directly from Java UTF-16 code units.
use alloc::vec::Vec;
use core::{ffi::c_void, slice};

const SPACE: u16 = 32;
const QUOTE: u16 = 62;
const CR: u16 = 13;
const LF: u16 = 10;
const SIGNATURE: &[u16] = &[45, 45, SPACE];

fn reconstruct(mut input: &[u16], del_sp: bool, mut emit: impl FnMut(&[u16])) {
    let mut previous_depth = 0;
    let mut continued = false;
    while !input.is_empty() {
        let end = input.iter().position(|&unit| unit == LF);
        let line = &input[..end.unwrap_or(input.len())];
        input = end.map_or(&[][..], |i| &input[i + 1..]);
        let line = line.strip_suffix(&[CR]).unwrap_or(line);
        let depth = line.iter().take_while(|&&unit| unit == QUOTE).count();
        let body = &line[depth..];
        let body = body.strip_prefix(&[SPACE]).unwrap_or(body);
        let signature = body == SIGNATURE;

        if continued && (depth != previous_depth || signature) {
            emit(&[CR, LF]);
            continued = false;
        }
        if !continued && depth > 0 {
            emit(&line[..depth]);
            emit(&[SPACE]);
        }
        continued = !signature && body.last() == Some(&SPACE);
        if continued && del_sp {
            emit(&body[..body.len() - 1]);
        } else {
            emit(body);
        }
        if !continued && end.is_some() {
            emit(&[CR, LF]);
        }
        previous_depth = depth;
    }
}

/// Safe Rust entry point sharing the exact UTF-16 reconstruction implementation.
pub(crate) fn deflow(input: &str, del_sp: bool) -> alloc::string::String {
    let input: Vec<u16> = input.encode_utf16().collect();
    let mut output = Vec::new();
    reconstruct(&input, del_sp, |part| output.extend_from_slice(part));
    alloc::string::String::from_utf16_lossy(&output)
}

// Two linear passes bound scratch space even for heavily quoted continuations.
// The callback consumes the borrowed result before the vector is dropped.
#[no_mangle]
pub unsafe extern "C" fn mail_deflow_v1(
    input: *const u16,
    length: usize,
    del_sp: bool,
    context: *mut c_void,
    finish: extern "C" fn(*mut c_void, *const u16, usize),
) -> bool {
    let input = unsafe { slice::from_raw_parts(input, length) };
    let Some(output) = deflow_units(input, del_sp) else { return false; };
    finish(context, output.as_ptr(), output.len());
    true
}

pub fn deflow_units(input: &[u16], del_sp: bool) -> Option<Vec<u16>> {
    let mut units = 0usize;
    reconstruct(input, del_sp, |part| units = units.saturating_add(part.len()));
    let mut output = Vec::new();
    if units > i32::MAX as usize || output.try_reserve_exact(units).is_err() {
        return None;
    }
    reconstruct(input, del_sp, |part| output.extend_from_slice(part));
    Some(output)
}
