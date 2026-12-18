//! ASCII server announcements only; keep message text and socket ownership
//! outside the parser. No locale-dependent matches or substring mechanisms.
use alloc::vec::Vec;

/// Exclusive end offsets into the original line, omitting ASCII right padding.
/// Preserve the server's spelling for all parameters.
pub fn ehlo(line: &[u8]) -> Option<Vec<i32>> {
    let end = line.iter().rposition(|&b| b != b' ')? + 1;
    if end > i32::MAX as usize || !line[0].is_ascii_alphanumeric() { return None; }
    let mut ends = Vec::new();
    for (i, &b) in line[..end].iter().enumerate() {
        if b == b' ' {
            if line[i - 1] == b' ' { return None; }
            ends.push(i as i32);
        } else if !b.is_ascii_graphic() || (ends.is_empty() && !b.is_ascii_alphanumeric() && b != b'-') {
            return None;
        }
    }
    ends.push(end as i32);
    Some(ends)
}

/// Union per-line CAPA bits only within a single POP3 capability response.
pub fn capa(line: &[u8]) -> u8 {
    const CRAM: u8 = 1;
    const PLAIN: u8 = 2;
    const STLS: u8 = 4;
    const TOP: u8 = 8;
    const UIDL: u8 = 16;
    const EXTERNAL: u8 = 32;
    if line.eq_ignore_ascii_case(b"STLS") { return STLS; }
    if line.eq_ignore_ascii_case(b"TOP") { return TOP; }
    if line.eq_ignore_ascii_case(b"UIDL") { return UIDL; }
    let mut fields = line.split(|&b| b == b' ');
    if !fields.next().is_some_and(|k| k.eq_ignore_ascii_case(b"SASL")) { return 0; }
    let mut mask = 0;
    for value in fields {
        if value.eq_ignore_ascii_case(b"CRAM-MD5") { mask |= CRAM; }
        if value.eq_ignore_ascii_case(b"PLAIN") { mask |= PLAIN; }
        if value.eq_ignore_ascii_case(b"EXTERNAL") { mask |= EXTERNAL; }
    }
    mask
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ehlo_accepts_only_right_padding_and_complete_parameters() {
        assert_eq!(ehlo(b"AuTh PLAIN LOGIN   ").unwrap(), [4, 10, 16]);
        assert_eq!(ehlo(b"8BITMIME ").unwrap(), [8]);
        for line in ["", "  ", " SIZE", "-KEY", "A_B", "AUTH=PLAIN", "AUTH  LOGIN", "AUTH\tPLAIN"] {
            assert!(ehlo(line.as_bytes()).is_none());
        }
    }

    #[test]
    fn pop3_announcements_use_complete_tokens() {
        assert_eq!(capa(b"stls") | capa(b"Top") | capa(b"uidl"), 28);
        assert_eq!(capa(b"sasl Plain  CRAM-MD5 EXTERNAL"), 35);
        assert_eq!(capa(b"SASL PLAIN-CLIENTTOKEN"), 0);
        assert_eq!(capa(b"SASLX PLAIN"), 0);
    }
}
