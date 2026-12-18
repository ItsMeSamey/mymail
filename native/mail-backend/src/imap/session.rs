//! Extension discovery and mailbox naming. Nothing here touches authentication,
//! TLS policy, account identities, connection generation, or the socket.
use super::{commands::Error, replies::Shape};
use alloc::vec::Vec;

pub const STATUS: [&str; 5] = ["OK", "NO", "BAD", "BYE", "PREAUTH"];
const VERBS: &str = "CAPABILITY NOOP LOGOUT STARTTLS AUTHENTICATE LOGIN SELECT EXAMINE LIST LSUB STATUS APPEND SEARCH FETCH STORE COPY MOVE UID IDLE DONE CLOSE EXPUNGE CREATE DELETE RENAME SUBSCRIBE UNSUBSCRIBE NAMESPACE ENABLE COMPRESS ID";

/// Return a closed dictionary once, never a substring of a server message.
pub fn diagnostics() -> Result<Vec<u16>, Error> {
    let mut out = Vec::new();
    out.try_reserve_exact(VERBS.len() + 32).map_err(|_| Error::Capacity)?;
    for status in STATUS {
        out.extend(status.encode_utf16());
        out.push(32);
    }
    out.extend(VERBS.encode_utf16());
    Ok(out)
}

fn trim(mut s: &[u16]) -> &[u16] {
    while s.first().is_some_and(|&unit| unit <= 32) { s = &s[1..]; }
    while s.last().is_some_and(|&unit| unit <= 32) { s = &s[..s.len()-1]; }
    s
}

/// Preserve the distinction between an empty configured prefix and an
/// absent one: a nonempty delimiter alone never creates a namespace.
pub fn prefix(parts: &[u16], split: i32) -> Result<Option<Vec<u16>>, Error> {
    let (base, suffix) = parts.split_at_checked(split as usize).ok_or(Error::Invalid)?;
    let (base, suffix) = (trim(base), trim(suffix));
    if base.is_empty() && !suffix.is_empty() { return Ok(None); }
    let mut out = Vec::new();
    out.try_reserve_exact(base.len() + suffix.len()).map_err(|_| Error::Capacity)?;
    out.extend_from_slice(base);
    if !base.ends_with(suffix) { out.extend_from_slice(suffix); }
    Ok(Some(out))
}

/// Only the first two control words and four shape facts, up to 32 rows
/// per call. Never send status text, mailbox names or FETCH contents here.
pub fn controls(mut packet: &[u16], count: i32) -> Result<Vec<u16>, Error> {
    if !(1..=32).contains(&count) { return Err(Error::Invalid); }
    let mut out = Vec::new();
    out.try_reserve_exact(count as usize).map_err(|_| Error::Capacity)?;
    for _ in 0..count {
        let (&facts, rest) = packet.split_first().ok_or(Error::Invalid)?;
        let a = usize::from(facts & 15);
        let b = usize::from((facts >> 4) & 15);
        let (head, rest) = rest.split_at_checked(a).ok_or(Error::Invalid)?;
        let (key, rest) = rest.split_at_checked(b).ok_or(Error::Invalid)?;
        packet = rest;
        let shape = Shape {
            head, key, tagged: facts & 256 != 0,
            length: if facts & 512 == 0 { 0 } else { 4 },
            children: i32::from((facts >> 10) & 3) - 1,
            third: i32::from(facts >> 12) - 2,
            value: 0,
        };
        // Low byte = control action, plus LIST/LSUB/delimiter recognition.
        out.push((shape.inspect() & 0x1cff) as u16);
    }
    if !packet.is_empty() { return Err(Error::Invalid); }
    Ok(out)
}

/// Every question is evaluated in sequence against fresh settings. A
/// compression failure, for example, can close the socket before ID.
fn effect(phase: i32, first: bool, second: bool) -> u16 {
    match (phase, first, second) {
        (10, false, _) | (11, false, _) => 1, // missing initial/post-auth capabilities
        (12, false, _) => 2, // explicit CAPABILITY did not return a usable row
        (13, true, true) => 3, // COMPRESS
        (14, true, true) => 4, // ID
        (15, true, _) => 5, // ENABLE
        (16, false, true) => 6, // NAMESPACE
        (16, false, false) => 7, // empty prefix
        (17, false, _) => 8, // LIST "" ""
        (10..=17, _, _) => 0,
        _ => u16::MAX,
    }
}

/// Closed truth table, independent of the account. Read settings lazily on
/// the host, with no native transition call in the connection hot path.
pub fn actions() -> Result<Vec<u16>, Error> {
    let mut table = Vec::new();
    table.try_reserve_exact(32).map_err(|_| Error::Capacity)?;
    for phase in 10..=17 {
        for flags in 0..4 { table.push(effect(phase, flags & 1 != 0, flags & 2 != 0)); }
    }
    Ok(table)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{string::String, vec};

    #[test]
    fn only_trim_control_space_and_keep_exact_delimiter() {
        fn join(a: &str, b: &str) -> Option<String> {
            let data: Vec<_> = a.encode_utf16().chain(b.encode_utf16()).collect();
            prefix(&data, a.encode_utf16().count() as i32).unwrap()
                .map(|v| String::from_utf16(&v).unwrap())
        }
        assert_eq!(join("", ""), Some(String::new()));
        assert_eq!(join("  ", "/"), None);
        assert_eq!(join("\t📁. ", " .").as_deref(), Some("📁."));
        assert_eq!(join(" A\u{a0}", ".. ").as_deref(), Some("A\u{a0}.."));
        assert_eq!(prefix(&[0xd800, 1, 46], 2), Ok(Some(vec![0xd800, 46])));
    }

    #[test]
    fn control_windows_preserve_codes_and_incomplete_rows() {
        let mut rows = vec![2 | (10 << 4) | 256 | (2 << 10)];
        rows.extend("okCapability".encode_utf16());
        rows.push(4 | 512 | (1 << 10) | (3 << 12));
        rows.extend("LIST".encode_utf16());
        rows.push(4);
        rows.extend("Lsub".encode_utf16());
        assert_eq!(controls(&rows, 3), Ok(vec![5, 0xc01, 0x1000]));
        assert_eq!(controls(&rows[..rows.len()-1], 3), Err(Error::Invalid));
        assert_eq!(controls(&rows, 2), Err(Error::Invalid));
        assert_eq!(controls(&rows, 33), Err(Error::Invalid));
    }

    #[test]
    fn no_cross_phase_fallback() {
        let table = actions().unwrap();
        assert_eq!(table.len(), 32);
        assert_eq!(&table[24..28], &[7, 0, 6, 0]);
        assert_eq!(effect(10, false, false), 1);
        assert_eq!(effect(11, true, false), 0);
        assert_eq!(effect(12, false, true), 2);
        assert_eq!(effect(13, false, true), 0);
        assert_eq!(effect(14, true, false), 0);
        assert_eq!(effect(15, true, false), 5);
        assert_eq!(effect(16, true, true), 0);
        assert_eq!(effect(16, false, false), 7);
        assert_eq!(effect(17, false, true), 8);
    }
}
