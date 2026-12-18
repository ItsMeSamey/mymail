//! Offline reader plans. Each mode admits only its own size profile; the
//! folder worker also verifies the exact row and leases bounded file bytes.
use crate::storage::schema::CAN_CHECK_PARENTS;
use alloc::{format, string::String};

const LIVE: &str = "m.folder_id=? AND m.uid=? AND (m.account_id IS NULL OR m.account_id=?)
 AND (f.account_id IS NULL OR f.account_id=?) AND coalesce(m.attachment_count,0)=0
 AND coalesce(m.deleted,0)=0 AND coalesce(m.empty,0)=0
 AND length(CAST(m.flags AS BLOB))<=1024 AND instr(','||m.flags||',',',X_DOWNLOADED_FULL,')>0
 AND (m.sender_list IS NULL OR length(CAST(m.sender_list AS BLOB))<=4096)
 AND NOT EXISTS (SELECT 1 FROM messages other WHERE other.folder_id=m.folder_id AND other.uid=m.uid AND other.id!=m.id)";
const COMPLETE: &str = " AND instr(','||m.flags||',',',X_DOWNLOADED_PARTIAL,')=0";
const NOT_DRAFT: &str = " AND instr(','||m.flags||',',',DRAFT,')=0";
const PERSISTENT: &str = " AND m.encryption_type IS NULL AND coalesce(m.preview_type,'')!='encrypted'
 AND instr(m.flags,'X_SUBJECT_DECRYPTED')=0 AND instr(m.flags,'X_DRAFT_OPENPGP_INLINE')=0
 AND f.type NOT IN ('drafts','outbox') AND NOT EXISTS (SELECT 1 FROM messages alias
 WHERE alias.message_part_id=m.message_part_id AND alias.id!=m.id)";

fn single(mode: &str, parents: &str) -> Option<String> {
    let (min, max, encoded, disk, complete, draft, guard) = match mode {
        "SINGLE" => (1, 131072, 131072, "", "", "", ""),
        "IDLE_HTML" => (1, 16384, 16384, "", COMPLETE, NOT_DRAFT, ""),
        "FOLDER_HTML" => (8192, 196608, 262144, " OR (p.data_location=2 AND p.data IS NULL)", COMPLETE, NOT_DRAFT, PERSISTENT),
        _ => return None,
    };
    Some(format!("SELECT m.id,m.sender_list,p.header,p.encoding,p.data,p.id,m.mime_type,hex(rev.revision),p.data_location
 FROM messages m JOIN folders f ON f.id=m.folder_id JOIN message_parts p ON p.id=m.message_part_id
 LEFT JOIN reader_body_revisions rev ON rev.root=p.id
 WHERE {LIVE} AND m.mime_type COLLATE NOCASE IN (?,?) AND p.mime_type=m.mime_type COLLATE NOCASE
 AND p.root=p.id AND p.parent=-1 AND p.id>0
 AND length(CAST(p.header AS BLOB)) BETWEEN 1 AND 32768
 AND length(CAST(p.encoding AS BLOB)) BETWEEN 1 AND 64
 AND p.decoded_body_size BETWEEN {min} AND {max}
 AND ((p.data_location=1 AND typeof(p.data)='blob' AND length(p.data) BETWEEN 1 AND {encoded}){disk})
 {complete}{draft}{guard}
 AND NOT EXISTS (SELECT 1 FROM message_parts member WHERE member.root=p.id AND member.id!=p.id)
 AND CASE WHEN {parents} THEN NOT EXISTS (SELECT 1 FROM message_parts child
 WHERE child.parent>0 AND child.parent=p.id) ELSE 0 END LIMIT 1"))
}

fn alternative(folder: bool, parents: &str) -> String {
    let limits = if folder {
        format!("((t.data_location=1 AND typeof(t.data)='blob' AND length(t.data) BETWEEN 1 AND 262144)
 OR (t.data_location=2 AND t.data IS NULL))
 AND ((h.data_location=1 AND typeof(h.data)='blob' AND length(h.data) BETWEEN 1 AND 262144)
 OR (h.data_location=2 AND h.data IS NULL))
 AND coalesce(length(t.data),0)+coalesce(length(h.data),0)<=262144
 AND h.decoded_body_size>=8192 AND t.decoded_body_size>0 AND t.decoded_body_size+h.decoded_body_size<=196608
 {NOT_DRAFT}{PERSISTENT}
 AND CASE WHEN {parents} THEN NOT EXISTS (SELECT 1 FROM message_parts child
 WHERE child.parent>0 AND child.parent IN (r.id,t.id,h.id) AND child.id NOT IN (t.id,h.id)) ELSE 0 END")
    } else {
        "t.data_location=1 AND h.data_location=1 AND typeof(t.data)='blob' AND typeof(h.data)='blob'
 AND length(t.data)>0 AND length(h.data)>0 AND length(t.data)+length(h.data)<=131072
 AND t.decoded_body_size>0 AND h.decoded_body_size>0 AND t.decoded_body_size+h.decoded_body_size<=131072".into()
    };
    format!("SELECT m.id,r.id,m.sender_list,r.header,r.boundary,t.header,t.encoding,t.data,h.header,h.encoding,h.data,
 hex(rev.revision),t.data_location,h.data_location,t.id,h.id FROM messages m
 JOIN folders f ON f.id=m.folder_id JOIN message_parts r ON r.id=m.message_part_id
 LEFT JOIN reader_body_revisions rev ON rev.root=r.id
 CROSS JOIN message_parts t ON t.root=r.id AND t.parent=r.id AND t.mime_type='text/plain' COLLATE NOCASE
 CROSS JOIN message_parts h ON h.root=r.id AND h.parent=r.id AND h.mime_type='text/html' COLLATE NOCASE
 WHERE {LIVE}{COMPLETE} AND m.mime_type='multipart/alternative' COLLATE NOCASE AND r.mime_type=m.mime_type COLLATE NOCASE
 AND r.root=r.id AND r.parent=-1 AND r.data_location=3 AND r.seq<t.seq AND t.seq<h.seq
 AND length(CAST(r.boundary AS BLOB)) BETWEEN 1 AND 70 AND {limits}
 AND length(CAST(t.encoding AS BLOB)) BETWEEN 1 AND 64 AND length(CAST(h.encoding AS BLOB)) BETWEEN 1 AND 64
 AND length(r.header)>0 AND length(t.header)>0 AND length(h.header)>0
 AND length(CAST(r.header AS BLOB))+length(CAST(t.header AS BLOB))+length(CAST(h.header AS BLOB))<=32768
 AND NOT EXISTS (SELECT 1 FROM message_parts x WHERE x.root=r.id LIMIT 1 OFFSET 3) LIMIT 1")
}

// One fixed, reusable statement. The host pads a short list with its last ID.
// Preserve the slash-terminated Java stamp, including nullable numeric fields.
const STAMPS: &str = "SELECT m.id,coalesce(m.message_part_id,'null')||'/'||hex(r.revision)||'/'||
 (instr(','||coalesce(m.flags,'')||',',',X_DOWNLOADED_FULL,')>0)||'/'||
 (instr(','||coalesce(m.flags,'')||',',',X_DOWNLOADED_PARTIAL,')>0)||'/'||
 (instr(','||coalesce(m.flags,'')||',',',DRAFT,')>0)||'/'||
 coalesce(m.empty,'null')||'/'||coalesce(m.deleted,'null')||'/'||
 (m.encryption_type IS NOT NULL)||'/'||coalesce(m.attachment_count,0)||'/'
 FROM messages m JOIN folders f ON f.id=m.folder_id
 LEFT JOIN reader_body_revisions r ON r.root=m.message_part_id WHERE m.folder_id=?
 AND (m.account_id IS NULL OR m.account_id=?) AND (f.account_id IS NULL OR f.account_id=?)
 AND m.id IN (?,?,?,?,?,?,?,?,?,?,?,?)";

pub(super) fn statement(key: &str) -> Option<String> {
    let parents = CAN_CHECK_PARENTS.to_str().ok()?;
    Some(match key {
        "STAMPS" => STAMPS.into(),
        "ALTERNATIVE" => alternative(false, parents),
        "FOLDER_ALTERNATIVE" => alternative(true, parents),
        _ => single(key, parents)?,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn projection_modes_have_distinct_file_and_byte_admission() {
        for key in ["SINGLE", "IDLE_HTML", "FOLDER_HTML", "ALTERNATIVE", "FOLDER_ALTERNATIVE"] {
            let sql = statement(key).unwrap();
            assert_eq!(sql.matches('?').count(), if key.ends_with("ALTERNATIVE") { 4 } else { 6 });
            assert_eq!(sql.contains("data_location=2"), key.starts_with("FOLDER_"));
            assert_eq!(sql.contains("X_DOWNLOADED_PARTIAL"), key != "SINGLE");
            assert!(sql.contains("other.uid=m.uid") && sql.contains("f.account_id=?"));
        }
        assert!(statement("IDLE_HTML").unwrap().contains("BETWEEN 1 AND 16384"));
        assert!(statement("FOLDER_HTML").unwrap().contains("BETWEEN 8192 AND 196608"));
        assert_eq!(STAMPS.matches('?').count(), 15);
    }
}
