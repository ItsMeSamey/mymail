//! Fixed IMAP field vocabulary. Never combine caller-supplied text with
//! command syntax here: the host separately supplies selected names and IDs.
use core::ffi::CStr;
use core::fmt::{self, Write};

pub const CAPACITY: usize = 384;
const FLAGS: [&str; 6] = [r"\Deleted", r"\Seen", r"\Answered", r"\Flagged", r"\Draft", "$Forwarded"];

/// Return the one-based host flag slot, or zero for unsupported keywords.
/// Draft is a message flag, never a permanent folder permission.
pub fn read_flag(word: &[u16], permanent: bool) -> i32 {
    for (slot, name) in FLAGS.iter().enumerate() {
        if word.len() != name.len() || (permanent && slot == 4) { continue; }
        let matches = word.iter().zip(name.bytes()).all(|(&unit, expected)| match unit {
            0..=127 => (unit as u8).eq_ignore_ascii_case(&expected),
            0x017f => expected.eq_ignore_ascii_case(&b'S'),
            _ => false,
        });
        if matches { return slot as i32 + 1; }
    }
    0
}

struct Ascii<'a> {
    data: &'a mut [u8; CAPACITY],
    used: usize,
}

impl Write for Ascii<'_> {
    fn write_str(&mut self, text: &str) -> fmt::Result {
        let end = self.used + text.len();
        if end >= self.data.len() { return Err(fmt::Error); }
        self.data[self.used..end].copy_from_slice(text.as_bytes());
        self.used = end;
        Ok(())
    }
}

fn fetch(out: &mut Ascii<'_>, items: u32, maximum: i32) -> fmt::Result {
    if items & !31 != 0 { return Err(fmt::Error); }
    out.write_str("UID")?;
    if items & 1 != 0 { out.write_str(" FLAGS")?; }
    if items & 2 != 0 {
        out.write_str(concat!(
            " INTERNALDATE RFC822.SIZE BODY.PEEK[HEADER.FIELDS (date subject from content-type to cc bcc ",
            "reply-to message-id references in-reply-to list-post list-unsubscribe sender ",
            "X-K9mail-Identity Chat-Version)]",
        ))?;
    }
    if items & 4 != 0 { out.write_str(" BODYSTRUCTURE")?; }
    if items & 8 != 0 && maximum > 0 { write!(out, " BODY.PEEK[]<0.{maximum}>")?; }
    if items & 16 != 0 || (items & 8 != 0 && maximum <= 0) { out.write_str(" BODY.PEEK[]")?; }
    Ok(())
}

/// Three-bit IDs share SEARCH order. RECENT is not writable; 7 represents
/// the optional forwarded keyword. Preserve input order, including ties.
fn flags(out: &mut Ascii<'_>, mode: i32, mut bits: u32, forwarded: bool) -> fmt::Result {
    if mode >= 4 { out.write_str("UID STORE 1:* ")?; }
    if mode != 1 {
        out.write_str(if mode & 1 == 0 { "+FLAGS.SILENT (" } else { "-FLAGS.SILENT (" })?;
    }
    let mut first = true;
    while bits != 0 {
        let id = bits & 7;
        bits >>= 3;
        let name = match id {
            1..=5 => FLAGS[(id - 1) as usize],
            7 if forwarded => FLAGS[5],
            6 | 7 => continue,
            _ => return Err(fmt::Error),
        };
        if !first { out.write_char(' ')?; }
        first = false;
        out.write_str(name)?;
    }
    if mode != 1 { out.write_char(')')?; }
    Ok(())
}

/// Returns an ASCII string backed by the caller's stack, including on the
/// ordinary per-message fetch path. No heap buffers or JNI borrows.
pub fn fields(mode: i32, bits: u32, option: i32, buffer: &mut [u8; CAPACITY]) -> Option<&CStr> {
    let mut out = Ascii { data: buffer, used: 0 };
    match mode {
        0 => fetch(&mut out, bits, option).ok()?,
        1..=5 => flags(&mut out, mode, bits, option != 0).ok()?,
        6 => {
            for (index, name) in FLAGS.iter().enumerate() {
                if index != 0 { out.write_char(' ').ok()?; }
                out.write_str(name).ok()?;
            }
        }
        _ => return None,
    }
    let end = out.used;
    buffer[end] = 0;
    CStr::from_bytes_with_nul(&buffer[..=end]).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fetch_preserves_profile_order_and_coalesces_full_bodies() {
        let mut out = [0; CAPACITY];
        let build = |items, max, buf: &mut [u8; CAPACITY]| {
            fields(0, items, max, buf).unwrap().to_bytes().to_vec()
        };
        assert_eq!(build(0, 0, &mut out), b"UID");
        assert_eq!(build(5, 0, &mut out), b"UID FLAGS BODYSTRUCTURE");
        assert_eq!(build(24, -1, &mut out), b"UID BODY.PEEK[]");
        assert_eq!(build(8, 4096, &mut out), b"UID BODY.PEEK[]<0.4096>");
        let all = build(31, i32::MAX, &mut out);
        assert!(all.starts_with(b"UID FLAGS INTERNALDATE RFC822.SIZE BODY.PEEK[HEADER.FIELDS (date "));
        assert!(all.ends_with(b"X-K9mail-Identity Chat-Version)] BODYSTRUCTURE BODY.PEEK[]<0.2147483647> BODY.PEEK[]"));
        assert!(fields(0, 32, 0, &mut out).is_none());
    }

    #[test]
    fn store_uses_only_supported_flags_in_requested_order() {
        let mut out = [0; CAPACITY];
        let bits = 2 | (7 << 3) | (6 << 6) | (1 << 9);
        assert_eq!(fields(1, bits, 0, &mut out).unwrap().to_bytes(), br"\Seen \Deleted");
        assert_eq!(fields(2, bits, 1, &mut out).unwrap().to_bytes(), br"+FLAGS.SILENT (\Seen $Forwarded \Deleted)");
        assert_eq!(fields(5, 4, 0, &mut out).unwrap().to_bytes(), br"UID STORE 1:* -FLAGS.SILENT (\Flagged)");
        assert_eq!(fields(4, 0, 0, &mut out).unwrap().to_bytes(), b"UID STORE 1:* +FLAGS.SILENT ()");
        assert!(fields(1, 8, 0, &mut out).is_none());
    }
}
