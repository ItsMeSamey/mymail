//! Modified UTF-7 mailbox names (RFC 3501 section 5.1.3).
use alloc::vec::Vec;
use core::{ffi::c_void, mem::size_of, slice};

const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+,";
const AMP: u16 = b'&' as u16;

#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Status {
    Written = 0,
    Unchanged = 1,
    Malformed = 2,
    TooLarge = 3,
}

fn direct(unit: u16) -> bool {
    (0x20..=0x7e).contains(&unit) && unit != AMP
}

fn output(capacity: usize) -> Result<Vec<u16>, Status> {
    let mut units = Vec::new();
    units.try_reserve_exact(capacity).map_err(|_| Status::TooLarge)?;
    Ok(units)
}

fn encode(input: &[u16]) -> Result<Vec<u16>, Status> {
    let first = input.iter().position(|&u| !direct(u)).ok_or(Status::Unchanged)?;
    let mut result = output(input.len())?;
    result.extend_from_slice(&input[..first]);
    let mut units = input[first..].iter().copied().peekable();
    while let Some(unit) = units.next() {
        // Enough for entering or leaving a shift and the unit's three sextets.
        result.try_reserve(5).map_err(|_| Status::TooLarge)?;
        if direct(unit) {
            result.push(unit);
        } else if unit == AMP {
            result.extend_from_slice(&[AMP, b'-' as u16]);
        } else {
            result.push(AMP);
            let mut pending = 0u32;
            let mut bits = 0;
            let mut current = unit;
            loop {
                pending = (pending << 16) | u32::from(current);
                bits += 16;
                while bits >= 6 {
                    bits -= 6;
                    result.push(ALPHABET[((pending >> bits) & 63) as usize] as u16);
                }
                match units.next_if(|&u| !direct(u)) {
                    Some(next) => {
                        current = next;
                        result.try_reserve(5).map_err(|_| Status::TooLarge)?;
                    }
                    None => {
                        if bits != 0 {
                            result.push(ALPHABET[((pending << (6 - bits)) & 63) as usize] as u16);
                        }
                        result.push(b'-' as u16);
                        break;
                    }
                }
            }
        }
    }
    Ok(result)
}

fn sextet(byte: u8) -> Result<u32, Status> {
    let value = match byte {
        b'A'..=b'Z' => byte - b'A',
        b'a'..=b'z' => byte - b'a' + 26,
        b'0'..=b'9' => byte - b'0' + 52,
        b'+' => 62,
        b',' => 63,
        _ => return Err(Status::Malformed),
    };
    Ok(u32::from(value))
}

fn decode(input: &[u16]) -> Result<Vec<u16>, Status> {
    let first = input.iter().position(|&u| u == AMP || u > 0x7f).ok_or(Status::Unchanged)?;
    let mut result = output(input.len())?;
    result.extend_from_slice(&input[..first]);
    // The former US-ASCII input conversion replaces one non-ASCII scalar,
    // or one unpaired surrogate, with a question mark.
    let mut bytes = char::decode_utf16(input[first..].iter().copied())
        .map(|c| c.ok().filter(char::is_ascii).map_or(b'?', |c| c as u8));
    let mut previous_shift = false;
    while let Some(byte) = bytes.next() {
        if byte != b'&' {
            result.push(u16::from(byte));
            previous_shift = false;
            continue;
        }
        if previous_shift {
            return Err(Status::Malformed);
        }
        let mut byte = bytes.next().ok_or(Status::Malformed)?;
        if byte == b'-' {
            result.push(AMP);
            continue;
        }
        let mut pending = 0u32;
        let mut bits = 0;
        while byte != b'-' {
            pending = (pending << 6) | sextet(byte)?;
            bits += 6;
            if bits >= 16 {
                bits -= 16;
                result.push((pending >> bits) as u16);
            }
            byte = bytes.next().ok_or(Status::Malformed)?;
        }
        if bits >= 6 || pending & ((1 << bits) - 1) != 0 {
            return Err(Status::Malformed);
        }
        previous_shift = true;
    }
    Ok(result)
}

/// For Rust clients, only return a replacement when a conversion was made.
pub fn convert(name: &str, encode_name: bool) -> Option<alloc::string::String> {
    let units: Vec<_> = name.encode_utf16().collect();
    let result = if encode_name { encode(&units) } else { decode(&units) };
    alloc::string::String::from_utf16(&result.ok()?).ok()
}

/// # Safety
/// `name` supplies `count` UTF-16 units. The callback synchronously copies the result.
#[no_mangle]
pub unsafe extern "C" fn mail_imap_folder_name_v1(
    name: *const u16,
    count: usize,
    encode_name: bool,
    context: *mut c_void,
    receive: unsafe extern "C" fn(*mut c_void, *const u16, i32),
) -> i32 {
    if name.is_null() || count > isize::MAX as usize / size_of::<u16>() {
        return Status::TooLarge as i32;
    }
    let name = unsafe { slice::from_raw_parts(name, count) };
    let result = if encode_name { encode(name) } else { decode(name) };
    match result {
        Ok(units) => match i32::try_from(units.len()) {
            Ok(len) => {
                unsafe { receive(context, units.as_ptr(), len) };
                Status::Written as i32
            }
            Err(_) => Status::TooLarge as i32,
        },
        Err(status) => status as i32,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn units(text: &str) -> Vec<u16> {
        text.encode_utf16().collect()
    }

    #[test]
    fn mixed_direct_and_shifted_names() {
        for (plain, wire) in [
            ("Übergrößenträger", "&ANw-bergr&APYA3w-entr&AOQ-ger"),
            ("~peter/mail/台北/日本語", "~peter/mail/&U,BTFw-/&ZeVnLIqe-"),
            ("A&B", "A&-B"),
        ] {
            assert_eq!(encode(&units(plain)), Ok(units(wire)));
            assert_eq!(decode(&units(wire)), Ok(units(plain)));
        }
        let opaque = [0xd800, AMP, 0xdc04];
        let wire = encode(&opaque).unwrap();
        assert_eq!(decode(&wire).unwrap(), opaque);
    }

    #[test]
    fn rejects_unterminated_shifts_and_incomplete_units() {
        for wire in ["&", "&A-", "&AB-", "&ABCD-", "&AAA-&AAA-", "&/-"] {
            assert_eq!(decode(&units(wire)), Err(Status::Malformed));
        }
        assert_eq!(decode(&units("raw💌")), Ok(units("raw?")));
    }
}
