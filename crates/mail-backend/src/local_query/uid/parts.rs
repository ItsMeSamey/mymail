//! Stored MIME projection. Only fetch a body from the exact envelope owner;
//! ATTACHMENT and PAYLOAD resolve the current unique owner of a legacy
//! account/part URI, not the historical identity of an old grant. Foreground
//! restore is not an admission fallback for any bounded warm-up query.
use alloc::{format, string::String};

// ?1 = current account. A legacy NULL owner is confined to this account DB.
// Reject aliases before exposing bytes or authorizing section replacement.
const OWNER: &str = "FROM message_parts p
 JOIN message_parts r ON r.id = p.root AND r.root = r.id AND r.parent = -1
 JOIN messages m ON m.message_part_id = r.id
 JOIN folders f ON f.id = m.folder_id
 WHERE p.id > 0 AND r.id > 0 AND m.empty = 0 AND m.deleted = 0
 AND (m.account_id IS NULL OR m.account_id = ?1)
 AND (f.account_id IS NULL OR f.account_id = ?1)
 AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.message_part_id = r.id AND other.id != m.id)";
const ENVELOPE: &str = "m.id = ?2 AND f.id = ?3 AND m.uid = ?4 AND r.id = ?5";
// Older rows can predate the triggers. The empty token matches only an
// absent revision, never a malformed token or a subsequent insertion.
const REVISION: &str = "CASE WHEN NOT EXISTS (SELECT 1 FROM reader_body_revisions WHERE root = r.id)
 THEN '' ELSE (SELECT hex(revision) FROM reader_body_revisions WHERE root = r.id
 AND typeof(revision) = 'blob' AND length(revision) = 16) END";

pub(super) fn statement(key: &str) -> Option<String> {
    Some(match key {
        // The root header is already in the envelope. Never bring a stale BLOB
        // into the CursorWindow for a managed file, missing or nested body.
        "RESTORE" => format!("SELECT p.id, p.parent, p.server_extra,
 CASE WHEN p.id != r.id THEN p.header END, p.decoded_body_size,
 CASE WHEN substr(p.mime_type, 1, 10) = 'multipart/' COLLATE NOCASE THEN p.mime_type END,
 p.data_location, p.encoding, CASE WHEN p.data_location = 1 THEN p.data END,
 p.preamble, p.epilogue, p.boundary {OWNER} AND {ENVELOPE} ORDER BY p.seq, p.id"),
        // Keep both rows on a collision: the caller must reject ambiguity even
        // when the first row already has a file and would otherwise be a no-op.
        "SECTION" => format!("SELECT p.id, p.data_location, p.data IS NOT NULL
 {OWNER} AND {ENVELOPE} AND p.server_extra = ?6 LIMIT 2"),
        "ATTACHMENT" => format!("SELECT p.display_name, p.decoded_body_size, p.mime_type
 {OWNER} AND p.id = ?2"),
        // Missing data is not an empty attachment. Preserve zero-length BLOBs.
        "PAYLOAD" => format!("SELECT p.id, p.root, p.data_location, p.encoding,
 CASE WHEN p.data_location = 1 THEN p.data END, m.id, m.folder_id, m.uid, {REVISION}
 {OWNER} AND p.id = ?2 AND (p.data_location IN (2, 3)
 OR (p.data_location = 1 AND p.data IS NOT NULL))"),
        "PIN_FILE" => format!("SELECT 1 {OWNER} AND {ENVELOPE}
 AND {REVISION} = ?6 AND p.id = ?7 AND p.data_location = 2"),
        // One writer, first cache wins. Never reconstruct the entire flag set
        // from a display snapshot: it may be stale or omit unknown tokens.
        "CACHE_SUBJECT" => format!("UPDATE messages SET subject = ?10,
 flags = CASE WHEN coalesce(flags, '') = '' THEN 'X_SUBJECT_DECRYPTED'
 ELSE flags || ',X_SUBJECT_DECRYPTED' END
 WHERE id = ?2 AND coalesce(subject, '') = ?8 AND message_id IS ?9
 AND instr(',' || coalesce(flags, '') || ',', ',X_SUBJECT_DECRYPTED,') = 0
 AND coalesce((SELECT value_integer FROM folder_extra_values
 WHERE folder_id = ?3 AND name = 'imapUidValidity'), 0) = ?7
 AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.folder_id = ?3 AND other.uid = ?4 AND other.id != ?2)
 AND EXISTS (SELECT 1 {OWNER} AND {ENVELOPE} AND p.id = r.id AND {REVISION} = ?6)"),
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_part_path_requires_one_live_owner() {
        for key in ["RESTORE", "SECTION", "ATTACHMENT", "PAYLOAD", "PIN_FILE"] {
            let query = statement(key).unwrap();
            assert!(query.contains(OWNER));
            assert_eq!(query.contains(ENVELOPE), matches!(key, "RESTORE" | "SECTION" | "PIN_FILE"));
            assert_eq!(query.contains(REVISION), matches!(key, "PAYLOAD" | "PIN_FILE"));
            assert_eq!(query.contains("THEN p.data END"), matches!(key, "RESTORE" | "PAYLOAD"));
        }
        assert!(statement("SECTION").unwrap().ends_with("p.server_extra = ?6 LIMIT 2"));
        assert!(statement("RESTORE").unwrap().contains("p.id != r.id THEN p.header END"));
        let cache = statement("CACHE_SUBJECT").unwrap();
        for guard in [OWNER, ENVELOPE, REVISION, "imapUidValidity", "message_id IS ?9", "flags || ',X_SUBJECT_DECRYPTED'"] {
            assert!(cache.contains(guard));
        }
    }
}
