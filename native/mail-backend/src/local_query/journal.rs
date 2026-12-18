//! Queue and message writes. Only fixed operation names enter the planner.
//! Row IDs, revisions, command bodies and folder names stay bound on Android.
use crate::pending_commands::Flag;
use alloc::string::String;
use core::fmt::Write;

pub(super) fn statement(key: &str) -> Option<String> {
    Some(match key {
        "ALL" => "SELECT id,command,data FROM pending_commands ORDER BY id ASC",
        "FIRST" => "SELECT id,command,data FROM pending_commands ORDER BY id ASC LIMIT ?",
        "NEXT" => "SELECT id,command,data FROM pending_commands WHERE id>? ORDER BY id ASC LIMIT ?",
        "SUCCESSORS" => "SELECT id,data FROM pending_commands WHERE id>? AND command=? ORDER BY id",
        "ONE" => "SELECT command,data FROM pending_commands WHERE id=?",
        "ENQUEUE" => "INSERT INTO pending_commands(command,data) VALUES(?,?)",
        "REPLACE" => "UPDATE pending_commands SET data=? WHERE id=? AND command=?",
        "BIND_REVIEW" => "UPDATE pending_commands SET data=? WHERE id=? AND command=? AND data=?",
        "DISCARD" => "DELETE FROM pending_commands WHERE id=? AND command=? AND data=?",
        "REMOVE" => "DELETE FROM pending_commands WHERE id=?",
        "CLEAR" => "DELETE FROM pending_commands",
        "MARK" => "INSERT INTO account_extra_values(name,value_text) VALUES(?,?)",
        "FORGET" => "DELETE FROM account_extra_values WHERE name=?",
        "READ_EMPTY_REVIEW" => "SELECT value_text FROM account_extra_values WHERE name='heldEmptyReview/'||?1",
        "MARK_EMPTY_REVIEW" => "INSERT INTO account_extra_values(name,value_text) VALUES('heldEmptyReview/'||?1,?2)",
        "FORGET_EMPTY_REVIEW" => "DELETE FROM account_extra_values WHERE name='heldEmptyReview/'||?1",
        "CLEAR_EMPTY_REVIEWS" => "DELETE FROM account_extra_values WHERE name GLOB 'heldEmptyReview/*'",
        "TARGETS" => "SELECT display.server_id,target.server_id FROM folders display
 LEFT JOIN folders target ON target.id=?2 WHERE display.id=?1",
        "UNREAD" => "SELECT 1 FROM messages WHERE id=? AND empty=0 AND read=0",
        "CHANGE_UID" => "UPDATE messages SET uid=? WHERE id=?",
        "SUPERSEDE" => "UPDATE messages SET deleted=1 WHERE id=?",
        "LOCAL_ROWS" => "SELECT id,message_part_id,uid FROM messages WHERE folder_id=? AND substr(uid,1,length(?))=?",
        "DELETED_ROWS" => "SELECT id,message_part_id,uid FROM messages WHERE folder_id=? AND empty=0 AND deleted=1",
        "OPTIMIZE" => "INSERT INTO messages_fulltext(messages_fulltext) VALUES('optimize')",
        // The old cursor used LIKE to select rows, then performed two ordered,
        // case-sensitive replacements. Do not use LIKE as a replacement or touch server IDs.
        "REPAIR_GMAIL_LABEL" => "UPDATE folders SET name=replace(replace(name,'[Gmail]/',''),'[Google Mail]/','')
 WHERE name LIKE '%[Gmail]/%' OR name LIKE '%[Google Mail]/%'",
        // Zero is an overflow marker, never a valid next ID. Include IDs from
        // the uncommitted rollback image when selecting new numeric file names.
        "NEXT_PART_ID" => "SELECT CASE WHEN id=9223372036854775807 THEN 0 ELSE id+1 END
 FROM (SELECT max(coalesce(max(id),0),?1) AS id FROM message_parts)",
        "PART_ID_IN_USE" => "SELECT EXISTS(SELECT 1 FROM message_parts WHERE id=?)",
        "FLAGS" => return flag_write(),
        _ => return None,
    }.into())
}

// One cached statement, one EnumSet mask and one ID. DELETED is owned by
// detachment, not by this write. The remaining extra flags use declaration
// order, the same representation as Message.getFlags()'s EnumSet.
fn flag_write() -> Option<String> {
    use Flag::*;
    let mut sql = String::from("UPDATE messages SET ");
    for (column, flag) in [("read", Seen), ("flagged", Flagged), ("answered", Answered), ("forwarded", Forwarded)] {
        write!(sql, "{column}=((?1>>{})&1),", flag as u32).ok()?;
    }
    let extras = [Draft, Recent, XDestroyed, XSendFailed, XSendInProgress, XDownloadedFull,
        XDownloadedPartial, XRemoteCopyStarted, XMigratedFromV50, XDraftOpenpgpInline, XSubjectDecrypted];
    let mask = extras.iter().fold(0u32, |bits, &flag| bits | (1 << flag as u32));
    write!(sql, "flags=CASE WHEN (?1&{mask})=0 THEN '' ELSE rtrim(''").ok()?;
    for flag in extras {
        write!(sql, "||CASE WHEN (?1&{})!=0 THEN '{},' ELSE '' END", 1u32 << flag as u32, flag.name()).ok()?;
    }
    sql.push_str(",',') END WHERE id=?2");
    Some(sql)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lifetime_statements_only_mutate_the_intended_fields() {
        let repair = statement("REPAIR_GMAIL_LABEL").unwrap();
        assert!(repair.starts_with("UPDATE folders SET name="));
        assert!(!repair.contains("server_id"));
        assert_eq!(repair.matches("replace(").count(), 2);
        let allocation = statement("NEXT_PART_ID").unwrap();
        assert!(allocation.contains("WHEN id=9223372036854775807 THEN 0 ELSE id+1"));
        assert!(allocation.contains("max(coalesce(max(id),0),?1)"));
        assert!(statement("REPAIR_GMAIL_LABEL OR 1").is_none());
    }

    #[test]
    fn review_and_replay_have_different_predicates() {
        assert!(statement("DISCARD").unwrap().ends_with("WHERE id=? AND command=? AND data=?"));
        assert!(statement("BIND_REVIEW").unwrap().ends_with("WHERE id=? AND command=? AND data=?"));
        assert!(statement("REPLACE").unwrap().ends_with("WHERE id=? AND command=?"));
        assert!(statement("REMOVE").unwrap().ends_with("WHERE id=?"));
        assert!(statement("NEXT").unwrap().ends_with("WHERE id>? ORDER BY id ASC LIMIT ?"));
        assert!(statement("REMOVE; DELETE").is_none());
    }

    #[test]
    fn message_flag_columns_exclude_deleted_and_keep_legacy_order() {
        let sql = statement("FLAGS").unwrap();
        assert!(!sql.contains("deleted="));
        assert!(!sql.contains("'DELETED,"));
        assert!(sql.contains("read=((?1>>1)&1),flagged=((?1>>3)&1),answered=((?1>>2)&1),forwarded=((?1>>6)&1)"));
        assert!(sql.find("'DRAFT,") < sql.find("'RECENT,"));
        assert!(sql.ends_with("WHERE id=?2"));
    }
}
