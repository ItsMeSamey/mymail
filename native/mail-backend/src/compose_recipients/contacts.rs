//! Ordered, four-bit effects for the recipient chooser. Android remains
//! responsible for scoped picker grants, contact cursors and text collation.
const SUPPLIED: i32 = 1;
const PICKED: i32 = 2;
const LOOKUP: i32 = 3;
const NICKNAMES: i32 = 4;
const MATCHES: i32 = 5;
const RANK: i32 = 6;
const HINTS: i32 = 7;
const STATUS: i32 = 8;
const FREQUENT: i32 = 9;

pub fn lookup(source: i32, contacts: bool, provider: bool) -> i32 {
    let status = if provider { STATUS } else { 0 };
    match source {
        0 => SUPPLIED | status << 4,
        1 => PICKED | status << 4, // only the URI returned by the picker
        2 if contacts => LOOKUP | status << 4,
        3 => {
            let hints = if provider { HINTS | STATUS << 4 } else { 0 };
            if contacts { NICKNAMES | MATCHES << 4 | RANK << 8 | hints << 12 } else { hints }
        }
        4 if contacts => FREQUENT,
        _ => 0,
    }
}

/// Only the first address returned by this pick can be inserted. A stale
/// lookup must publish neither a recipient nor a no-address error.
pub fn picked<T>(current: bool, rows: impl IntoIterator<Item = T>) -> Result<Option<T>, super::RecipientError> {
    if !current { return Ok(None); }
    rows.into_iter().next().map(Some).ok_or(super::RecipientError::ContactNoAddress)
}

/// One scratch word per suggestion. Full signed counts, starred first,
/// then source position for stability. Retain null-last platform ordering
/// for names by sorting only equal-rank runs on the host. No text crosses.
pub fn rank(rows: &mut [i64]) {
    use core::cmp::Reverse;
    rows.sort_unstable_by_key(|&row| (
        row & (1 << 31) == 0, Reverse((row >> 32) as i32), row & 0x7fff_ffff,
    ));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn focus_and_delivery_do_not_retarget_an_admitted_pick() {
        use super::super::RecipientField::{To, Cc, Bcc};
        assert_eq!(Cc.after_rows(true, false), Cc);
        assert_eq!(Bcc.after_rows(true, false), To);
        assert_eq!(Bcc.after_rows(false, true), Bcc);
        assert_eq!(Cc.after_rows(false, true), To);
        assert_eq!(To.after_rows(false, false), To);
        assert_eq!(picked(true, [2, 3]), Ok(Some(2)));
        assert_eq!(picked(true, 0..0), Err(super::super::RecipientError::ContactNoAddress));
        assert_eq!(picked(false, 0..0), Ok(None));
        assert_eq!(picked(false, 0..2), Ok(None));
    }

    #[test]
    fn grants_and_contact_visibility_are_independent() {
        assert_eq!(lookup(1, false, true), 0x82);
        assert_eq!(lookup(2, false, true), 0);
        assert_eq!(lookup(3, false, true), 0x87);
        assert_eq!(lookup(3, true, false), 0x654);
        assert_eq!(lookup(3, true, true), 0x87654);
        assert_eq!(lookup(4, false, false), 0);
        assert_eq!(lookup(4, true, true), 9);
    }

    #[test]
    fn ties_keep_cursor_order_without_signed_subtraction_overflow() {
        let mut rows = [i64::MIN, 1, 2, (i32::MAX as i64) << 32 | 3, (1 << 31) | 4];
        rank(&mut rows);
        assert_eq!(rows.map(|row| row & 0x7fff_ffff), [4, 3, 1, 2, 0]);
    }
}
