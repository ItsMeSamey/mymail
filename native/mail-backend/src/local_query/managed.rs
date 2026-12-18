//! Offline-copy inventory. The read-only projections need neither reviews nor
//! writer-only extensions. SQL never consumes a caller-provided path or key.
use alloc::{format, string::String, vec::Vec};

const ATTACHMENT: &str = "(instr(lower(CAST(p.header AS TEXT)), 'content-disposition: attachment') > 0
OR instr(lower(CAST(p.header AS TEXT)), 'filename=') > 0)";

pub(super) fn statement(key: &str) -> Option<String> {
    let review = |suffix: &str| format!("SELECT p.id,m.id,p.root,m.folder_id,m.uid,substr(p.display_name,1,160),substr(m.subject,1,160),
    substr(f.name,1,160),m.internal_date,p.mime_type,p.data_location,length(p.data),
    e.value_integer,p.server_extra,
    ((m.account_id IS NULL OR m.account_id=?1) AND (f.account_id IS NULL OR f.account_id=?1)
     AND typeof(e.value_integer)='integer' AND e.value_integer BETWEEN 1 AND 4294967295
     AND m.empty=0 AND m.deleted=0 AND f.local_only=0 AND f.type IN ('regular','inbox','sent','archive','spam','trash')
     AND instr(',' || upper(COALESCE(m.flags,'')) || ',', ',DRAFT,')=0
     AND instr(',' || upper(COALESCE(m.flags,'')) || ',', ',X_DRAFT_OPENPGP_INLINE,')=0
     AND instr(upper(COALESCE(m.flags,'')), 'X_SEND_')=0
     AND instr(upper(COALESCE(m.flags,'')), 'X_REMOTE_COPY_STARTED')=0
     AND instr(upper(COALESCE(m.flags,'')), 'X_MIGRATED_FROM_V50')=0
     AND instr(upper(COALESCE(m.flags,'')), 'X_SUBJECT_DECRYPTED')=0
     AND (p.server_extra IS NULL OR NOT EXISTS (SELECT 1 FROM message_parts sibling
          WHERE sibling.root=p.root AND sibling.id!=p.id AND sibling.server_extra=p.server_extra))
     AND length(f.server_id)>0 AND m.encryption_type IS NULL AND COALESCE(m.preview_type,'') != 'encrypted'
     AND NOT EXISTS (SELECT 1 FROM messages alias WHERE alias.folder_id=m.folder_id AND alias.uid=m.uid AND alias.id!=m.id)
     AND NOT EXISTS (SELECT 1 FROM messages alias WHERE alias.message_part_id=p.root AND alias.id!=m.id)
     AND NOT EXISTS (SELECT 1 FROM pending_commands)
     AND NOT EXISTS (SELECT 1 FROM outbox_state o WHERE o.message_id=m.id)
     AND NOT EXISTS (SELECT 1 FROM compose_actions a WHERE a.state IN ('prepared','queued')
         AND (a.draft_id=m.id OR a.queued_message_id=m.id))
     AND NOT EXISTS (SELECT 1 FROM message_parts s WHERE s.root=p.root AND
         (instr(lower(CAST(s.header AS TEXT)), 'x-k9mail-identity:') > 0 OR lower(s.mime_type) IN ('multipart/encrypted','multipart/signed') OR lower(s.mime_type) LIKE '%pgp%'
          OR lower(s.mime_type) LIKE '%pkcs7%'))), r.revision,
    {ATTACHMENT}, f.server_id
FROM message_parts p JOIN messages m ON m.message_part_id=p.root JOIN folders f ON f.id=m.folder_id
LEFT JOIN folder_extra_values e ON e.folder_id=f.id AND e.name='imapUidValidity'
LEFT JOIN storage_part_reviews r ON r.part_id=p.id
WHERE p.data_location IN (1,2) AND NOT EXISTS (SELECT 1 FROM messages earlier WHERE earlier.message_part_id=p.root AND earlier.id<m.id){suffix}");
    Some(match key {
        "DISK" => format!("SELECT p.id, p.mime_type, substr(p.display_name,1,160),
    CASE WHEN substr(p.mime_type,1,5) = 'text/' COLLATE NOCASE THEN {ATTACHMENT} ELSE 0 END
FROM message_parts p WHERE p.data_location = 2"),
        "MEASURE" => format!("SELECT p.id, 0, p.root, 0, NULL, substr(p.display_name,1,160), NULL, NULL, 0,
    p.mime_type,p.data_location,length(p.data), 0, NULL, 0, NULL, {ATTACHMENT}, NULL
FROM (SELECT DISTINCT m.message_part_id AS root FROM messages m JOIN folders f ON f.id=m.folder_id) owners
JOIN message_parts p ON p.root=owners.root WHERE p.data_location IN (1,2)"),
        "VISIT" => review(""),
        "BY_ID" => review(" AND p.id=?2 LIMIT 1"),
        "BATCH" => review(" AND p.id>?2 ORDER BY p.id LIMIT ?3"),
        "REVIEW" => "INSERT INTO storage_part_reviews(part_id,revision) VALUES(?,?)".into(),
        "START" => "CREATE TABLE IF NOT EXISTS storage_cache_retirements(part_id INTEGER PRIMARY KEY, identity TEXT NOT NULL)".into(),
        "RETIRE" => "INSERT OR REPLACE INTO storage_cache_retirements VALUES (?,?)".into(),
        // The platform verifies the account, revision, precise file identity
        // and current consent before invoking this last compare-and-set.
        "DETACH" => "UPDATE message_parts SET data_location=0,data=NULL WHERE id=? AND root=? AND data_location=?
 AND EXISTS (SELECT 1 FROM storage_part_reviews r WHERE r.part_id=message_parts.id AND r.revision=?)
 AND EXISTS (SELECT 1 FROM messages m WHERE m.id=? AND m.message_part_id=message_parts.root
 AND m.folder_id=? AND m.uid=? AND m.deleted=0 AND m.empty=0)".into(),
        "FLAGS" => "SELECT flags FROM messages WHERE id=?".into(),
        "UNINDEX" => "DELETE FROM messages_fulltext WHERE docid=?".into(),
        "UPDATE_FLAGS" => "UPDATE messages SET flags=? WHERE id=? AND message_part_id=?".into(),
        "HAS_PENDING" => "SELECT 1 FROM sqlite_master WHERE type='table' AND name='storage_cache_retirements'".into(),
        "PENDING" => "SELECT part_id FROM storage_cache_retirements ORDER BY part_id LIMIT 40".into(),
        "FILE" => "SELECT r.identity,p.data_location FROM storage_cache_retirements r
 LEFT JOIN message_parts p ON p.id=r.part_id WHERE r.part_id=?".into(),
        "FINISH" => "DELETE FROM storage_cache_retirements WHERE part_id=? AND identity=?".into(),
        _ => return None,
    })
}

/// Compact into a caller-reserved buffer; do not normalize unknown, duplicate
/// or non-ASCII legacy flags. Omit empty fields as the original writer did.
pub fn strip_download(input: &[u16], output: &mut Vec<u16>) {
    for part in input.split(|&unit| unit == u16::from(b',')) {
        if part.is_empty() || part.iter().copied().eq("X_DOWNLOADED_FULL".encode_utf16())
            || part.iter().copied().eq("X_DOWNLOADED_PARTIAL".encode_utf16()) { continue; }
        if !output.is_empty() { output.push(u16::from(b',')); }
        output.extend_from_slice(part);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_review_queries_require_a_store_identity() {
        for key in ["VISIT", "BY_ID", "BATCH"] {
            let sql = statement(key).unwrap();
            assert!(sql.contains("f.account_id=?1") && sql.contains("m.account_id=?1"));
            for guard in ["compose_actions", "pending_commands", "outbox_state", "storage_part_reviews"] {
                assert!(sql.contains(guard));
            }
        }
        for key in ["DISK", "MEASURE"] {
            let sql = statement(key).unwrap();
            assert!(!sql.contains("storage_part_reviews") && !sql.contains("subject"));
        }
        assert!(statement("BATCH WHERE 1").is_none());
    }
}
