//! Plans for the legacy SQLite message schema. No input other than a checked
//! enum, boolean or batch length is interpolated. All row IDs remain bindings.
use alloc::{format, string::String};
use super::Flag;

pub const MARK_ALL_READ: &str =
    "UPDATE messages SET read = 1 WHERE folder_id = ? AND empty = 0 AND deleted = 0 AND read = 0";

/// Apply and gather remote evidence under one transaction, using exactly the
/// same predicate. Threads omit deleted children; individual selections retain
/// the historical empty-only filter. The generation is sampled with the UID.
pub fn batch(name: &str, threads: bool, set: bool, count: i32) -> Option<[String; 2]> {
    if !(1..=500).contains(&count) { return None; }
    let column = match Flag::from_name(name)? {
        Flag::Seen => "read",
        Flag::Flagged => "flagged",
        Flag::Answered => "answered",
        Flag::Forwarded => "forwarded",
        _ => return None,
    };
    let marks = format!("?{}", ",?".repeat((count - 1) as usize));
    let selection = if threads {
        format!("empty = 0 AND deleted = 0 AND id IN (SELECT message_id FROM threads WHERE root IN ({marks}))")
    } else {
        format!("empty = 0 AND id IN ({marks})")
    };
    Some([
        format!("UPDATE messages SET {column} = {} WHERE {selection}", u8::from(set)),
        format!("SELECT uid, folder_id, (SELECT value_integer FROM folder_extra_values WHERE folder_id = messages.folder_id AND name = 'imapUidValidity') FROM messages WHERE {selection}"),
    ])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_supported_columns_and_bounded_batches() {
        for size in [-1, 0, 501, i32::MAX] { assert!(batch("SEEN", true, false, size).is_none()); }
        for name in ["", "DELETED", "DRAFT", "read", "UNKNOWN"] { assert!(batch(name, false, true, 1).is_none()); }
        for name in ["SEEN", "FLAGGED", "ANSWERED", "FORWARDED"] {
            for threaded in [true, false] {
                let [write, evidence] = batch(name, threaded, true, 500).unwrap();
                assert_eq!(write.matches('?').count(), 500);
                assert_eq!(evidence.matches('?').count(), 500);
                assert_eq!(write.contains("deleted = 0"), threaded);
                assert_eq!(write.contains("FROM threads"), threaded);
                assert!(evidence.ends_with(write.split_once(" WHERE ").unwrap().1));
            }
        }
    }
}
