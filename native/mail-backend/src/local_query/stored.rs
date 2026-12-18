//! Bind-only SQL for local message lookup and flag writes. Column names and
//! numeric flag bits follow the shared durable-command schema.
use crate::pending_commands::Flag;
use alloc::{format, string::String};

pub(super) fn statement(kind: i32, source: &str, name: &str) -> Option<String> {
    let ids = || {
        let count = source.parse::<usize>().ok()?;
        (1..=500).contains(&count).then(|| format!("IN (?{})", ",?".repeat(count - 1)))
    };
    let column = || match Flag::from_name(name)? {
        Flag::Deleted if kind == 39 => Some("deleted"),
        Flag::Seen => Some("read"),
        Flag::Answered => Some("answered"),
        Flag::Flagged => Some("flagged"),
        Flag::Forwarded => Some("forwarded"),
        _ => None,
    };
    Some(match kind {
        30 => "SELECT uid FROM messages WHERE id=?".into(),
        31 => format!("SELECT id,uid FROM messages WHERE id {}", ids()?),
        32 | 33 => {
            let date = if kind == 33 { ",date" } else { "" };
            format!("SELECT uid{date} FROM messages WHERE empty=0 AND deleted=0 AND folder_id=? AND uid NOT LIKE ?")
        }
        34 => "SELECT 1 FROM messages WHERE folder_id=? AND uid=? LIMIT 1".into(),
        35 => "SELECT flags,(deleted IS 1)|((read IS 1)<<1)|((answered IS 1)<<2)|((flagged IS 1)<<3)|((forwarded IS 1)<<6) FROM messages WHERE folder_id=? AND uid=? ORDER BY id LIMIT 1".into(),
        36 => "SELECT MIN(date) FROM messages WHERE folder_id=?".into(),
        37 => "SELECT p.header FROM messages m LEFT JOIN message_parts p ON m.message_part_id=p.id WHERE m.folder_id=? AND m.uid=? ORDER BY m.id LIMIT 1".into(),
        38 => "UPDATE messages SET read=?,flagged=?,answered=?,forwarded=?,deleted=? WHERE id=? AND folder_id=? AND uid=? AND deleted=0".into(),
        39 => format!("UPDATE messages SET {}=? WHERE folder_id=? AND uid=?", column()?),
        40 => format!("UPDATE messages SET {}=? WHERE id {}", column()?, ids()?),
        41 => "SELECT flags FROM messages WHERE folder_id=? AND uid=? ORDER BY id LIMIT 1".into(),
        42 => "UPDATE messages SET flags=? WHERE folder_id=? AND uid=?".into(),
        _ => return None,
    })
}

fn token(value: &[u16]) -> Option<Flag> {
    let mut scratch = [0; 32];
    let bytes = scratch.get_mut(..value.len())?;
    for (byte, unit) in bytes.iter_mut().zip(value) { *byte = u8::try_from(*unit).ok()?; }
    Flag::from_name(core::str::from_utf8(bytes).ok()?)
}

/// Mode 0 is strict (sync), 1 tolerates unknown legacy display flags, 2 returns
/// a compact LocalDownloadFlags index; 3 is the envelope mutation plan with
/// dedicated columns authoritative over legacy duplicates. Unknown sync data must never be treated
/// as an empty set. Neither split strings nor per-flag collections are needed.
pub fn stored_flags(text: &[u16], mut mask: i32, mode: i32) -> Option<i32> {
    use Flag::*;
    const DEDICATED: i32 =
        (1 << Deleted as u32) | (1 << Seen as u32) | (1 << Answered as u32) |
        (1 << Flagged as u32) | (1 << Forwarded as u32);
    let columns = mask;
    if mode == 3 {
        if columns >> 16 != DEDICATED || columns & 0xffff & !DEDICATED != 0 { return None; }
        mask = 0;
    } else if !(0..=2).contains(&mode) || !(0..=0xffff).contains(&mask) {
        return None;
    }
    if !text.is_empty() {
        for part in text.split(|&unit| unit == 44) {
            match token(part) {
                Some(flag) => mask |= 1 << flag as u32,
                None if matches!(mode, 1 | 3) => (),
                None => return None,
            }
        }
    }
    if mode == 3 { return Some(columns | (mask & !DEDICATED)); }
    if mode != 2 { return Some(mask); }
    let downloaded = (1 << Flag::XDownloadedPartial as u32) | (1 << Flag::XDownloadedFull as u32);
    Some((mask & 1) | if mask & downloaded != 0 { 2 } else { 0 })
}

/// Keep the encounter order of old rows; append only genuinely new flags.
/// Embedded blanks/unknown names must not be normalized into a writable row.
pub fn change_flags(text: &str, name: &str, set: bool) -> Option<String> {
    let target = Flag::from_name(name)?;
    let mut out = String::new();
    let mut seen = 0u32;
    let mut append = |flag: Flag| {
        let bit = 1u32 << flag as u32;
        if seen & bit == 0 && (flag != target || set) {
            if !out.is_empty() { out.push(','); }
            out.push_str(flag.name());
        }
        seen |= bit;
    };
    if !text.is_empty() {
        for item in text.split(',') { append(Flag::from_name(item)?); }
    }
    append(target);
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn envelope_dedicated_values_win_without_clearing_unmentioned_custom_flags() {
        let raw = "bad,DELETED,SEEN,FLAGGED,ANSWERED,FORWARDED,X_DOWNLOADED_FULL,DRAFT";
        let raw: alloc::vec::Vec<_> = raw.encode_utf16().collect();
        assert_eq!(stored_flags(&raw, (79 << 16) | 4, 3), Some((79 << 16) | 4 | (1 << 10) | (1 << 4)));
        assert_eq!(stored_flags(&[], 79 << 16, 3), Some(79 << 16));
        assert!(stored_flags(&raw, 79, 3).is_none());
        assert!(stored_flags(&raw, (79 << 16) | (1 << 4), 3).is_none());
    }

    #[test]
    fn order_and_unknown_flags_are_not_lost() {
        assert_eq!(change_flags("X_SEND_FAILED,DRAFT,DRAFT", "RECENT", true).as_deref(), Some("X_SEND_FAILED,DRAFT,RECENT"));
        assert_eq!(change_flags("DRAFT", "DRAFT", false).as_deref(), Some(""));
        assert!(change_flags("DRAFT,UNKNOWN", "DRAFT", false).is_none());
    }

    #[test]
    fn fixed_keys_and_flag_columns_only() {
        for count in ["0", "501", "-1", "1 OR 1"] { assert!(statement(31, count, "").is_none()); }
        assert_eq!(statement(40, "500", "SEEN").unwrap().matches('?').count(), 501);
        assert!(statement(40, "1", "DELETED").is_none());
        assert!(statement(39, "", "read").is_none());
        assert!(statement(39, "", "DELETED").unwrap().contains("SET deleted=?"));
    }
}
