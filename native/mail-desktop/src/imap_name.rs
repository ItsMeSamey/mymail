//! Use the same Rust mailbox codec as Android, without changing its pinned ABI.
use std::ffi::c_void;

unsafe extern "C" {
    fn mail_imap_folder_name_v1(name: *const u16, len: usize, encode: bool, ctx: *mut c_void,
        receive: unsafe extern "C" fn(*mut c_void, *const u16, i32)) -> i32;
}

fn convert(name: &str, encode: bool) -> Option<String> {
    unsafe extern "C" fn receive(ctx: *mut c_void, ptr: *const u16, len: i32) {
        // The codec lends this exact slice synchronously and retains neither pointer.
        let units = unsafe { std::slice::from_raw_parts(ptr, len as usize) };
        unsafe { *ctx.cast::<Option<String>>() = String::from_utf16(units).ok(); }
    }
    let input: Vec<_> = name.encode_utf16().collect();
    let mut text: Option<String> = None;
    let status = unsafe { mail_imap_folder_name_v1(input.as_ptr(), input.len(), encode,
        (&raw mut text).cast(), receive) };
    if status == 0 { text } else { None }
}

/// ASCII registrations already denote wire names. Never double-encode an old
/// spelling. A non-ASCII name is a logical name for the legacy IMAP session.
pub(crate) fn registration(name: &str) -> Result<String, &'static str> {
    const INVALID: &str = "Invalid IMAP mailbox name.";
    const LIMIT: usize = 4096; // Registered wire bytes, not Unicode characters.
    if name.is_empty() || name.len() > 3 * LIMIT || name.chars().any(char::is_control) { return Err(INVALID); }
    if name.is_ascii() {
        return (name.len() <= LIMIT).then(|| name.to_owned()).ok_or(INVALID);
    }
    convert(name, true).filter(|wire| wire.len() <= LIMIT).ok_or(INVALID)
}

/// Native form inputs are always logical names, even when entirely ASCII.
/// "A&B" is not an already encoded wire token. Leave the CLI convention intact.
pub(crate) fn logical_name(name: &str) -> Result<String, &'static str> {
    const INVALID: &str = "Enter a valid mailbox name.";
    if name.len() > 3 * 4096 || name.trim().is_empty()
        || name.contains(|ch: char| ch.is_control() || matches!(ch, '\u{2028}' | '\u{2029}')) {
        return Err(INVALID);
    }
    // The shared codec reports Unchanged (no callback) for plain ASCII.
    if name.is_ascii() && !name.contains('&') { return registration(name); }
    convert(name, true).filter(|wire| wire.len() <= 4096).ok_or(INVALID)
}

/// Display only. Fall back to the wire name instead of presenting lossy UTF-16
/// or inserting a line separator or a control character into a native label.
pub(crate) fn display(wire: &str) -> Option<String> {
    if !wire.as_bytes().contains(&b'&') || !wire.bytes().all(|b| (32..127).contains(&b)) { return None; }
    convert(wire, false).filter(|s| !s.trim().is_empty() && !s.contains(|c: char|
        c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn typed_and_preencoded_names_have_one_wire_identity() {
        for (name, wire) in [("R&D/台北", "R&-D/&U,BTFw-"), ("日本語/📬", "&ZeVnLIqe-/&2D3c7A-")] {
            assert_eq!(registration(name).unwrap(), wire);
            assert_eq!(registration(wire).unwrap(), wire);
            assert_eq!(display(wire).as_deref(), Some(name));
        }
        assert_eq!(logical_name("INBOX").unwrap(), "INBOX");
        assert_eq!(logical_name("A&B").unwrap(), "A&-B");
        assert!(logical_name(&"x".repeat(4097)).is_err());
        assert_eq!(registration("plain & literal").unwrap(), "plain & literal");
        assert_eq!(display("A&-B").as_deref(), Some("A&B"));
        for wire in ["Inbox", "A&", "&2AA-", "&AAA-", "&ICg-", "raw 台北"] {
            assert_eq!(display(wire), None);
        }
        assert!(registration(&"x".repeat(4096)).is_ok());
        assert!(registration(&"x".repeat(4097)).is_err());
        assert!(registration(&"台".repeat(1600)).is_err());
        assert!(registration("台北\nnext").is_err());
    }
}
