//! Folder-scoped UID lookups. All identity values are bound by Android in the open database scope.
use super::ENVELOPE;
use alloc::{format, string::String};
use core::fmt::Write;

mod reader;

// The sample and reread must admit exactly the same immutable inline roots.
// Stored DataLocation: 1 = IN_DATABASE, 3 = CHILD_PART_CONTAINS_DATA.
const INLINE: &str = "message_parts.id > 0 AND message_parts.root = message_parts.id
 AND messages.deleted = 0 AND messages.empty = 0
 AND (messages.account_id IS NULL OR messages.account_id = ?)
 AND EXISTS (SELECT 1 FROM folders f WHERE f.id = messages.folder_id AND (f.account_id IS NULL OR f.account_id = ?))
 AND NOT EXISTS (SELECT 1 FROM messages duplicate WHERE duplicate.folder_id = messages.folder_id
 AND duplicate.uid = messages.uid AND duplicate.id != messages.id)
 AND coalesce(messages.attachment_count, 0) = 0
 AND length(CAST(messages.flags AS BLOB)) <= 1024 AND instr(',' || messages.flags || ',', ',X_DOWNLOADED_FULL,') > 0
 AND (messages.sender_list IS NULL OR length(CAST(messages.sender_list AS BLOB)) <= 4096)
 AND message_parts.parent = -1 AND message_parts.mime_type = messages.mime_type COLLATE NOCASE
 AND ((messages.mime_type COLLATE NOCASE IN ('text/html', 'text/plain') AND message_parts.data_location = 1
 AND length(CAST(message_parts.header AS BLOB)) BETWEEN 1 AND 32768
 AND length(CAST(message_parts.encoding AS BLOB)) BETWEEN 1 AND 64
 AND message_parts.decoded_body_size BETWEEN 1 AND 131072
 AND typeof(message_parts.data) = 'blob' AND length(message_parts.data) BETWEEN 1 AND 131072
 AND NOT EXISTS (SELECT 1 FROM message_parts child WHERE child.root = message_parts.id AND child.id != message_parts.id))
 OR (messages.mime_type = 'multipart/alternative' COLLATE NOCASE
 AND instr(',' || messages.flags || ',', ',X_DOWNLOADED_PARTIAL,') = 0 AND message_parts.data_location = 3
 AND length(CAST(message_parts.boundary AS BLOB)) BETWEEN 1 AND 70
 AND NOT EXISTS (SELECT 1 FROM message_parts child WHERE child.root = message_parts.id LIMIT 1 OFFSET 3)
 AND EXISTS (SELECT 1 FROM message_parts t JOIN message_parts h ON h.root = t.root
 WHERE t.root = message_parts.id AND t.parent = message_parts.id AND h.parent = message_parts.id
 AND t.mime_type = 'text/plain' COLLATE NOCASE AND h.mime_type = 'text/html' COLLATE NOCASE
 AND message_parts.seq < t.seq AND t.seq < h.seq AND t.data_location = 1 AND h.data_location = 1
 AND typeof(t.data) = 'blob' AND typeof(h.data) = 'blob'
 AND length(t.data) > 0 AND length(h.data) > 0 AND length(t.data) + length(h.data) <= 131072
 AND t.decoded_body_size > 0 AND h.decoded_body_size > 0 AND t.decoded_body_size + h.decoded_body_size <= 131072
 AND length(CAST(t.encoding AS BLOB)) BETWEEN 1 AND 64 AND length(CAST(h.encoding AS BLOB)) BETWEEN 1 AND 64
 AND length(message_parts.header) > 0 AND length(t.header) > 0 AND length(h.header) > 0
 AND length(CAST(message_parts.header AS BLOB)) + length(CAST(t.header AS BLOB)) + length(CAST(h.header AS BLOB)) <= 32768)))";
const REVISION: &str = "LEFT JOIN reader_body_revisions reader_revision ON reader_revision.root = message_parts.id ";

mod parts;

pub(super) fn statement(key: &str) -> Option<String> {
    if !matches!(key, "SAMPLE" | "ENVELOPE" | "NEIGHBOR") {
        return Some(match key {
            "UID" => "SELECT uid FROM messages WHERE id = ? AND folder_id = ?".into(),
            "RESTORE" | "SECTION" | "ATTACHMENT" | "PAYLOAD" | "PIN_FILE" | "CACHE_SUBJECT" => return parts::statement(key),
            "VERIFY" => format!("SELECT messages.sender_list, hex(reader_revision.revision) FROM messages
 JOIN message_parts ON message_parts.id = messages.message_part_id {REVISION}WHERE {INLINE}
 AND messages.folder_id = ? AND messages.uid = ? AND messages.id = ? AND message_parts.id = ?"),
            "HEADER" | "PART" => {
                let part = if key == "HEADER" { "IS NULL" } else { "= ?" };
                format!("SELECT 1 FROM messages m JOIN folders f ON m.folder_id = f.id
 WHERE m.id = ? AND m.uid = ? AND f.id = ? AND coalesce(m.deleted, 0) = 0 AND coalesce(m.empty, 0) = 0
 AND (m.account_id IS NULL OR m.account_id = ?) AND (f.account_id IS NULL OR f.account_id = ?)
 AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.uid = m.uid AND other.folder_id = m.folder_id AND other.id != m.id)
 AND m.message_part_id {part}")
            }
            _ => return reader::statement(key),
        });
    }

    let mut sql = format!("SELECT {ENVELOPE}");
    let join = match key {
        "SAMPLE" | "ENVELOPE" => {
            if key == "SAMPLE" {
                write!(sql, ", CASE WHEN {INLINE} THEN hex(reader_revision.revision) END AS reader_body_revision ").ok()?;
            }
            sql.push_str(", CASE WHEN message_parts.id > 0 THEN CASE
 WHEN reader_revision.root IS NULL THEN ''
 WHEN typeof(reader_revision.revision) = 'blob' AND length(reader_revision.revision) = 16
 THEN hex(reader_revision.revision) END END AS subject_revision");
            REVISION
        }
        "NEIGHBOR" => "",
        _ => return None,
    };
    // This is the original uncollapsed thread join, not the batch envelope join.
    write!(sql, " FROM messages LEFT JOIN message_parts ON (message_parts.id = messages.message_part_id)
 {join}LEFT JOIN threads ON (threads.message_id = messages.id) WHERE uid = ? AND folder_id = ?").ok()?;
    if key == "NEIGHBOR" {
        sql.push_str(" AND messages.id = ? AND messages.deleted = 0 AND messages.empty = 0
 AND (messages.account_id IS NULL OR messages.account_id = ?)
 AND EXISTS(SELECT 1 FROM folders f WHERE f.id = messages.folder_id AND (f.account_id IS NULL OR f.account_id = ?))");
        for (field, limit) in [
            ("header", 32768), ("subject", 4096), ("sender_list", 4096),
            ("to_list", 8192), ("cc_list", 8192), ("bcc_list", 8192),
            ("reply_to_list", 4096), ("preview", 8192), ("flags", 1024), ("uid", 4096),
            ("messages.message_id", 4096), ("messages.mime_type", 256), ("preview_type", 128),
        ] {
            write!(sql, " AND coalesce(length(CAST({field} AS BLOB)), 0) <= {limit}").ok()?;
        }
    }
    Some(sql)
}
