//! Transaction-local transfers. Keep envelope text and MIME BLOBs inside
//! SQLite; the platform binds IDs and copies only external attachment files.
use alloc::{collections::BTreeMap, format, string::String};

/// Read source ID, source parent ID and legacy storage kind. In place, emit
/// source ID, resolved destination parent and a signed destination instruction:
/// positive copies an on-disk file after the row insert, negative inserts only.
/// A rejected plan has no effects. The host owns the existing writer snapshot.
pub fn plan_copy_parts(root: i64, first: i64, rows: &mut [[i64; 3]]) -> Option<()> {
    if root <= 0 || first <= root || rows.first()?[0] != root { return None; }
    first.checked_add(i64::try_from(rows.len() - 1).ok()?)?;
    const ON_DISK: i64 = 2;
    if rows.len() == 1 {
        rows[0][1] = -1;
        rows[0][2] = if rows[0][2] == ON_DISK { first } else { -first };
        return Some(());
    }
    let mut ids = BTreeMap::<i64, i64>::new();
    for (i, [source, parent, action]) in rows.iter_mut().enumerate() {
        if *source <= 0 || *source >= first { return None; }
        *parent = if i == 0 { -1 } else { *ids.get(&*parent)? };
        let destination = first + i as i64;
        if ids.insert(*source, destination).is_some() { return None; }
        *action = if *action == ON_DISK { destination } else { -destination };
    }
    Some(())
}

const HEADER: &str = "subject,flags,sender_list,to_list,cc_list,bcc_list,reply_to_list,message_id,preview_type,preview,mime_type,encryption_type";
const NUMERIC: &str = "date,attachment_count,internal_date,normalized_subject_hash,read,flagged,answered,forwarded,deleted,empty";
const PART: &str = "type,seq,mime_type,decoded_body_size,display_name,header,encoding,charset,data_location,data,preamble,epilogue,boundary,content_id,server_extra";
const CLEAR: &str = "subject=NULL,date=NULL,flags=NULL,sender_list=NULL,to_list=NULL,cc_list=NULL,bcc_list=NULL,reply_to_list=NULL,attachment_count=NULL,internal_date=NULL,preview_type='none',preview=NULL,mime_type=NULL,normalized_subject_hash=NULL,message_part_id=NULL,encryption_type=NULL";

pub(super) fn statement(kind: i32) -> Option<String> {
    Some(match kind {
        18..=21 => {
            let copy = kind >= 20;
            let columns = format!("folder_id,uid,account_id,message_part_id,{HEADER},{NUMERIC}");
            // Preserve legacy cursor numeric defaults on copy; a move keeps SQL NULLs.
            let values = if copy {
                "coalesce(date,0),coalesce(attachment_count,0),coalesce(internal_date,0),coalesce(normalized_subject_hash,0),coalesce(read,0),coalesce(flagged,0),coalesce(answered,0),coalesce(forwarded,0),coalesce(deleted,0),coalesce(empty,0)"
            } else {
                "date,attachment_count,internal_date,normalized_subject_hash,read,flagged,answered,forwarded,0,0"
            };
            let source = format!("SELECT ?1,?2,?3,coalesce(?4,message_part_id),{HEADER},{values} FROM messages WHERE id=?5");
            if kind % 2 == 0 {
                format!("INSERT INTO messages({columns}) {source}")
            } else {
                format!("UPDATE messages SET ({columns})=({source}) WHERE id=?6 AND folder_id=?1 AND empty=1 AND id<>?5 AND EXISTS(SELECT 1 FROM messages WHERE id=?5)")
            }
        }
        22 => format!("UPDATE messages SET deleted=1,empty=0,read=1,flagged=NULL,answered=NULL,forwarded=NULL,{CLEAR} WHERE id=?"),
        23 => format!("UPDATE messages SET deleted=0,empty=1,{CLEAR} WHERE id=?"),
        24 => "UPDATE messages_fulltext SET docid=? WHERE docid=?".into(),
        25 => "INSERT OR REPLACE INTO messages_fulltext(docid,fulltext) SELECT ?,fulltext FROM messages_fulltext WHERE docid=?".into(),
        26 => "SELECT p.id,p.parent,p.data_location,p.root FROM messages m JOIN message_parts p ON p.root=m.message_part_id WHERE m.id=? ORDER BY p.seq,p.id".into(),
        27 => format!("INSERT INTO message_parts(id,root,parent,{PART}) SELECT ?1,?2,?3,{PART} FROM message_parts WHERE id=?4 AND root=?5"),
        50 => concat!(
            "\n",
            "SELECT messages.message_id, message_parts.header \n",
            "FROM messages \n",
            "LEFT JOIN message_parts ON (messages.message_part_id = message_parts.id) \n",
            "WHERE messages.id = ?\n",
            "            ",
        ).into(),
        _ => return None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sparse_nested_parts_keep_disk_provenance_and_order() {
        let mut rows = [[19,-1,0],[50,19,1],[24,50,2],[43,19,2]];
        assert_eq!(plan_copy_parts(19, 900, &mut rows), Some(()));
        assert_eq!(rows, [[19,-1,-900],[50,900,-901],[24,901,902],[43,900,903]]);
    }

    #[test]
    fn only_the_exact_legacy_disk_marker_adds_a_copy_obligation() {
        for (kind, instruction) in [(0, -i64::MAX), (1, -i64::MAX), (2, i64::MAX), (i64::MIN, -i64::MAX)] {
            let mut rows = [[13, i64::MAX, kind]];
            assert_eq!(plan_copy_parts(13, i64::MAX, &mut rows), Some(()));
            assert_eq!(rows, [[13, -1, instruction]]);
        }
    }

    #[test]
    fn malformed_parts_cannot_authorize_a_partial_copy() {
        assert_eq!(plan_copy_parts(1, 8, &mut []), None);
        for mut rows in [
            [[1,-1,0],[2,7,1]], [[1,-1,0],[1,1,1]],
            [[1,-1,0],[8,1,1]], [[2,-1,0],[1,2,1]],
        ] {
            assert_eq!(plan_copy_parts(1, 8, &mut rows), None);
        }
        assert_eq!(plan_copy_parts(1, i64::MAX, &mut [[1,-1,1],[2,1,1]]), None);
    }

    #[test]
    fn placeholder_guards_and_tombstones_are_distinct() {
        for kind in [19, 21] {
            let sql = statement(kind).unwrap();
            assert!(sql.contains("folder_id=?1 AND empty=1 AND id<>?5"));
            assert!(sql.contains("EXISTS(SELECT 1 FROM messages WHERE id=?5)"));
        }
        assert!(statement(22).unwrap().contains("read=1,flagged=NULL"));
        assert!(!statement(23).unwrap().contains("flagged="));
        assert!(!statement(26).unwrap().contains("p.data,"));
    }
}
