//! Mailbox commands for an already negotiated connection. The caller supplies
//! wire names (never display labels), localized date formatting and socket I/O.
//! No process-wide state, no account handles, and no authentication data.
use alloc::vec::Vec;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Error { Invalid, Capacity }

struct Line(Vec<u16>);
impl Line {
    fn append(&mut self, ascii: &str) { self.0.extend(ascii.encode_utf16()); }

    fn mailbox(&mut self, wire: &[u16], wildcard: bool) {
        self.0.push(34);
        for &unit in wire {
            if matches!(unit, 34 | 92) { self.0.push(92); }
            self.0.push(unit);
        }
        if wildcard { self.0.push(42); }
        self.0.push(34);
    }
}

// Stable native folder roles, not Android ordinal values.
fn use_attribute(role: i32) -> Result<&'static str, Error> {
    Ok(match role {
        0 | 1 | 7 => "",
        2 => r" (USE (\Archive))",
        3 => r" (USE (\Drafts))",
        4 => r" (USE (\Sent))",
        5 => r" (USE (\Junk))",
        6 => r" (USE (\Trash))",
        _ => return Err(Error::Invalid),
    })
}

/// None is the sole end-of-pagination receipt; invalid input is not an
/// empty result. Never pre-build an unbounded set of search windows.
pub fn command(kind: i32, a: i32, b: i32, text: &[u16]) -> Result<Option<Vec<u16>>, Error> {
    match kind {
        7..=11 => return search(kind, a, b, text),
        12 => return super::session::diagnostics().map(Some),
        13 => return super::session::prefix(text, a),
        14 => return super::session::controls(text, a).map(Some),
        15 => return super::session::actions().map(Some),
        16 => return super::acknowledgement::table().map(Some),
        _ => {}
    }
    let mut out = Line(Vec::new());
    let extra = if (0..=6).contains(&kind) {
        text.iter().filter(|&&unit| matches!(unit, 34 | 92)).count()
    } else { 0 };
    let capacity = text.len().checked_add(extra).and_then(|v| v.checked_add(96)).ok_or(Error::Capacity)?;
    out.0.try_reserve_exact(capacity).map_err(|_| Error::Capacity)?;
    match kind {
        0..=6 => {
            let verb = match kind {
                0 => "",
                1 => "SELECT ",
                2 => "EXAMINE ",
                3 => "STATUS ",
                4 => "CREATE ",
                5 => "LIST \"\" ",
                _ => "LSUB \"\" ",
            };
            out.append(verb);
            out.mailbox(text, kind >= 5);
            match kind {
                3 => out.append(" (UIDVALIDITY)"),
                4 if b != 0 => out.append(use_attribute(a)?),
                5 if b != 0 => out.append(" RETURN (SPECIAL-USE)"),
                _ => {}
            }
        }
        _ => return Err(Error::Invalid),
    }
    Ok(Some(out.0))
}

// The selected connection owns tags, IDLE and the receive buffer. Only pass
// typed, literal-free searches through the codec at this boundary.
fn search(kind: i32, a: i32, b: i32, text: &[u16]) -> Result<Option<Vec<u16>>, Error> {
    use alloc::{boxed::Box, string::String, vec};
    use io_imap::{
        codec::{encode::Encoder, CommandCodec},
        types::{command::{Command, CommandBody}, search::SearchKey},
    };

    let range = match kind {
        7 | 8 => "1:*".parse().map_err(|_| Error::Invalid)?,
        9 => "*:*".parse().map_err(|_| Error::Invalid)?,
        10 if a >= 1 && b >= a => (a as u32..=b as u32).try_into().map_err(|_| Error::Invalid)?,
        11 if b >= 0 => {
            let end = i64::from(a) - 1 - 500 * i64::from(b);
            if end <= 0 { return Ok(None); }
            let start = (end - 499).max(1);
            (start as u32..=end as u32).try_into().map_err(|_| Error::Invalid)?
        }
        _ => return Err(Error::Invalid),
    };
    let mut keys = vec![SearchKey::SequenceSet(range)];
    match kind {
        7 => keys.push(SearchKey::Unseen),
        8 => keys.push(SearchKey::Flagged),
        10 | 11 if !text.is_empty() => {
            if text.len() != 11 { return Err(Error::Invalid); }
            let value = String::from_utf16(text).map_err(|_| Error::Invalid)?;
            let date = chrono::NaiveDate::parse_from_str(&value, "%d-%b-%Y")
                .map_err(|_| Error::Invalid)?;
            keys.push(SearchKey::Since(date.try_into().map_err(|_| Error::Invalid)?));
        }
        _ => {}
    }
    if kind != 9 {
        keys.push(SearchKey::Not(Box::new(SearchKey::Deleted)));
    }
    let body = CommandBody::Search {
        charset: None,
        criteria: keys.try_into().map_err(|_| Error::Invalid)?,
        uid: matches!(kind, 9 | 10),
    };
    let command = Command::new("M", body).map_err(|_| Error::Invalid)?;
    let wire = CommandCodec::new().encode(&command).dump();
    let body = wire.strip_prefix(b"M ").and_then(|v| v.strip_suffix(b"\r\n"))
        .ok_or(Error::Invalid)?;
    Ok(Some(body.iter().copied().map(u16::from).collect()))
}

/// Transfer and expunge effects. Keep the omitted COPYUID case separate from
/// negative evidence: only an absent or complete assignment may delete sources.
/// Invalid phase/facts never authorize a write.
pub fn effect(phase: i32, primary: bool, secondary: bool) -> i32 {
    match (phase, primary, secondary) {
        (0, true, false) => 1,  // Native MOVE supported
        (0, false, false) => 2, // COPY, then inspect its receipt
        (1, false, false) | (1, true, true) => 3, // omitted or complete COPYUID
        (2, true, _) => 4,     // UIDPLUS: only the submitted UID set
        (2, false, true) => 5, // Explicit full-expunge fallback
        (3, mark, uid_plus) => super::copy_uid::plan(mark, uid_plus),
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::string::String;

    fn line(op: i32, a: i32, b: i32, text: &str) -> Option<String> {
        let units = text.encode_utf16().collect::<Vec<_>>();
        command(op, a, b, &units).unwrap().map(|s| String::from_utf16(&s).unwrap())
    }

    #[test]
    fn move_fallback_never_deletes_on_partial_evidence_or_widens_uid_expunge() {
        assert_eq!(effect(0, true, false), 1);
        assert_eq!(effect(0, false, false), 2);
        assert_eq!(effect(0, true, true), 0);
        assert_eq!(effect(1, true, false), 0);
        assert_eq!(effect(1, false, false), 3);
        assert_eq!(effect(1, false, true), 0);
        assert_eq!(effect(1, true, true), 3);
        assert_eq!(effect(2, false, false), 0);
        assert_eq!(effect(2, false, true), 5);
        assert_eq!(effect(2, true, true), 4);
        assert_eq!(effect(2, true, false), 4);
        assert_eq!(effect(3, true, true), 0x531);
        assert_eq!(effect(4, true, true), 0);
    }

    #[test]
    fn quoted_names_special_roles_and_subscriptions() {
        assert_eq!(line(1, 0, 0, "a\"b\\c").as_deref(), Some(r#"SELECT "a\"b\\c""#));
        assert_eq!(line(2, 0, 0, "&-").as_deref(), Some(r#"EXAMINE "&-""#));
        assert_eq!(line(3, 0, 0, "x").as_deref(), Some(r#"STATUS "x" (UIDVALIDITY)"#));
        assert_eq!(line(4, 5, 1, "x").as_deref(), Some(r#"CREATE "x" (USE (\Junk))"#));
        for (role, special) in [(1, 1), (0, 1), (7, 1), (5, 0)] {
            assert_eq!(line(4, role, special, "x").as_deref(), Some(r#"CREATE "x""#));
        }
        assert_eq!(line(5, 0, 1, "A/").as_deref(), Some(r#"LIST "" "A/*" RETURN (SPECIAL-USE)"#));
        assert_eq!(line(6, 0, 1, "").as_deref(), Some(r#"LSUB "" "*""#));
        assert_eq!(command(0, 0, 0, &[0xd800, 34]).unwrap().unwrap(), [34, 0xd800, 92, 34, 34]);
    }

    #[test]
    fn searches_validate_dates_and_keep_count_and_uid_semantics() {
        assert_eq!(line(7, 0, 0, "").as_deref(), Some("SEARCH 1:* UNSEEN NOT DELETED"));
        assert_eq!(line(8, 0, 0, "").as_deref(), Some("SEARCH 1:* FLAGGED NOT DELETED"));
        assert_eq!(line(9, 0, 0, "").as_deref(), Some("UID SEARCH *:*"));
        assert_eq!(line(11, i32::MIN, 0, ""), None);
        for date in ["31-Feb-2016", "01-Jan-2025\r\nB LOGOUT"] {
            let units = date.encode_utf16().collect::<Vec<_>>();
            assert_eq!(command(10, 1, 2, &units), Err(Error::Invalid));
        }
    }

    #[test]
    fn probes_are_lazy_descending_nonoverlapping_and_share_the_date() {
        assert_eq!(line(10, 1, 9, "06-Feb-2016").as_deref(), Some("UID SEARCH 1:9 SINCE 06-Feb-2016 NOT DELETED"));
        assert_eq!(line(11, 600, 0, "").as_deref(), Some("SEARCH 100:599 NOT DELETED"));
        assert_eq!(line(11, 600, 1, "").as_deref(), Some("SEARCH 1:99 NOT DELETED"));
        assert_eq!(line(11, 600, 2, ""), None);
        assert_eq!(line(11, 1, 0, ""), None);
        assert_eq!(line(11, 501, 0, "").as_deref(), Some("SEARCH 1:500 NOT DELETED"));
        assert_eq!(line(11, 502, 1, "").as_deref(), Some("SEARCH 1:1 NOT DELETED"));
        assert_eq!(command(10, 0, 9, &[]), Err(Error::Invalid));
        assert_eq!(command(10, 9, 1, &[]), Err(Error::Invalid));
    }
}
