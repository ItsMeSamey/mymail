//! Synchronous borrowed UTF-16 view of the portable mailbox parser.
use crate::mailbox::{self, Config, Encoding, Error};
use core::{ffi::c_void, slice};

type Finish = extern "C" fn(*mut c_void, *const u16, usize, *const u16, usize, *const u16, usize, u32);
fn deliver(context: *mut c_void, finish: Finish, local: &[u16], domain: &[u16], encoding: Encoding) {
    finish(context, local.as_ptr(), local.len(), domain.as_ptr(), domain.len(),
           encoding.encoded.as_ptr(), encoding.encoded.len(), encoding.warnings);
}

// JNI lengths and positions are nonnegative signed 32-bit values.
fn status(result: Result<(), (Error, usize)>) -> u64 {
    result.err().map_or(0, |(error, position)| (u64::from(error as u32) << 32) | position as u64)
}

fn config(flags: u32) -> Config {
    Config {
        check_local_length: flags & 1 != 0,
        check_total_length: flags & 2 != 0,
        allow_quoted: flags & 4 != 0,
        allow_required_quotes: flags & 8 != 0,
        allow_empty: flags & 16 != 0,
    }
}

/// Unescaped local parts and their canonical forms are spans of the input.
/// Return the mailbox separator and warnings for zero-callback projection.
#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_scan_v1(input: *const u16, len: usize, flags: u32) -> u64 {
    let input = unsafe { slice::from_raw_parts(input, len) };
    match mailbox::parse(input, config(flags), |_, domain, encoding| {
        let at = input.len() - domain.len() - 1;
        (u64::from(encoding.warnings) << 32) | at as u64
    }) {
        Ok(result) => result,
        Err(error) => (1 << 63) | status(Err(error)),
    }
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_parse_v1(
    input: *const u16, len: usize, flags: u32, ctx: *mut c_void, finish: Finish,
) -> u64 {
    let input = unsafe { slice::from_raw_parts(input, len) };
    status(mailbox::parse(input, config(flags), |local, domain, encoding| deliver(ctx, finish, local, domain, encoding)))
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_encode_v1(
    local: *const u16, len: usize, domain_len: usize, ctx: *mut c_void, finish: Finish,
) -> u64 {
    let local = unsafe { slice::from_raw_parts(local, len) };
    status(mailbox::encode(local, domain_len).map(|encoding| deliver(ctx, finish, local, &[], encoding)))
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_domain_v1(input: *const u16, len: usize) -> u64 {
    status(mailbox::domain(unsafe { slice::from_raw_parts(input, len) }))
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_identity_v1(input: *const u16, len: usize) -> bool {
    mailbox::valid_identity(unsafe { slice::from_raw_parts(input, len) })
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_account_v1(input: *const u16, len: usize) -> u32 {
    mailbox::account(unsafe { slice::from_raw_parts(input, len) }) as u32
}

#[no_mangle]
pub unsafe extern "C" fn mail_mailbox_recipient_v1(input: *const u16, len: usize) -> u32 {
    mailbox::recipient(unsafe { slice::from_raw_parts(input, len) }) as u32
}
