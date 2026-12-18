//! Shared legacy/modern folder projection, revision-safe metadata and
//! checkpoint plans. Command selectors are an allow-list, never SQL inputs.
use crate::thread_store::setup::OUTBOX;
use alloc::{format, string::String};

pub(super) const FIELDS: &str = "f.id,f.name,f.type,f.server_id,f.local_only,f.top_group,f.sync_enabled,f.visible,f.notifications_enabled,f.push_enabled,f.visible_limit,f.more_messages,f.last_updated";
const SNAPSHOT: &str = "SELECT r.revision,CASE WHEN f.local_only=0 THEN 5 ELSE 2 END,
 f.visible,f.top_group,f.sync_enabled,f.push_enabled,f.notifications_enabled
 FROM folders f JOIN folder_setting_revisions r ON r.folder_id=f.id WHERE f.id=?";

fn setting(key: &str) -> Option<&'static str> {
    Some(match key {
        "VISIBLE" => "visible", "IN_TOP_GROUP" => "top_group", "SYNC" => "sync_enabled",
        "PUSH" => "push_enabled", "NOTIFICATIONS" => "notifications_enabled",
        _ => return None,
    })
}

pub(super) fn statement(key: &str, admission: bool) -> Option<String> {
    if admission {
        let local = if matches!(key, "VISIBLE" | "IN_TOP_GROUP") { "" } else { " AND local_only=0" };
        return Some(format!("UPDATE folders SET {}=? WHERE id=?{local} AND EXISTS(
 SELECT 1 FROM folder_setting_revisions r WHERE r.folder_id=folders.id AND r.revision=?)", setting(key)?));
    }
    Some(match key {
        "BY_ID" | "BY_SERVER" | "ALL" | "REMOTE" | "NAMESPACES" => {
            let filter = match key {
                "BY_ID" => " WHERE f.id=?",
                "BY_SERVER" => " WHERE f.server_id=? ORDER BY f.id LIMIT 1",
                "ALL" => " ORDER BY f.id",
                "REMOTE" => " WHERE f.local_only=0 ORDER BY f.id",
                _ => " ORDER BY f.name",
            };
            format!("SELECT {FIELDS},f.status FROM folders f{filter}")
        }
        // Remote catalog validation still sees malformed disabled rows. Project
        // membership rather than filtering them away. Preserve getInt's low
        // 32 bits and defer any non-integer legacy coercion to the same cursor.
        "REMOTE_PUSH" => "SELECT f.id,f.name,CASE WHEN f.type COLLATE BINARY='outbox' THEN 'regular' ELSE f.type END,
 f.server_id,CASE WHEN typeof(f.push_enabled)='integer' THEN (f.push_enabled & 4294967295)=1 ELSE f.push_enabled END
 FROM folders f WHERE f.local_only=0 ORDER BY f.id".into(),
        "INBOX_FACTS" => "SELECT id,local_only,last_updated,more_messages,type FROM folders WHERE id=?".into(),
        "ID" => "SELECT id FROM folders WHERE server_id=? ORDER BY id LIMIT 1".into(),
        "SERVER" => "SELECT server_id FROM folders WHERE id=?".into(),
        "EXISTS" => "SELECT 1 FROM folders WHERE id=? AND id>0".into(),
        "HAS_PUSH" => "SELECT 1 FROM folders WHERE push_enabled=1 LIMIT 1".into(),
        "HAS_PENDING" => format!("SELECT 1 FROM messages WHERE folder_id=({OUTBOX}) AND empty=0 AND deleted=0 LIMIT 1"),
        "CREATE" => "INSERT OR IGNORE INTO folders(name,visible_limit,top_group,sync_enabled,push_enabled,visible,notifications_enabled,server_id,local_only,type,account_id) VALUES(?,?,?,?,?,?,?,?,0,?,?)".into(),
        "CHANGE" => "UPDATE folders SET name=?,type=? WHERE server_id=? AND local_only=0 AND type!='outbox'
 AND NOT EXISTS(SELECT 1 FROM folders other WHERE other.server_id=folders.server_id AND other.local_only=0 AND other.id<>folders.id)".into(),
        "SETTINGS" => "UPDATE folders SET top_group=?,sync_enabled=?,visible=?,notifications_enabled=?,push_enabled=? WHERE id=?".into(),
        // A partial edit is one statement, not five independently visible
        // updates. NULL means untouched (including legacy NULL columns).
        "PATCH" => "UPDATE folders SET top_group=coalesce(?,top_group),
 sync_enabled=coalesce(?,sync_enabled),visible=coalesce(?,visible),
 notifications_enabled=coalesce(?,notifications_enabled),push_enabled=coalesce(?,push_enabled)
 WHERE id=? AND (account_id IS NULL OR account_id=?)".into(),
        "SNAPSHOT" => SNAPSHOT.into(),
        "RESET_LIMITS" => "UPDATE folders SET visible_limit=?,more_messages='unknown'".into(),
        "NO_PUSH" => "UPDATE folders SET push_enabled=0".into(),
        "CHECKPOINT" => "UPDATE folders SET last_updated=?,status=? WHERE id=?".into(),
        "STATUS" => "UPDATE folders SET status=? WHERE id=?".into(),
        "MORE" => "UPDATE folders SET more_messages=? WHERE id=?".into(),
        "LIMIT" => "UPDATE folders SET visible_limit=? WHERE id=?".into(),
        "NAME" => "UPDATE folders SET name=? WHERE id=?".into(),
        "TYPE" => "UPDATE folders SET type=? WHERE id=?".into(),
        "ACCOUNT_TEXT" => "SELECT value_text FROM account_extra_values WHERE name=?".into(),
        "ACCOUNT_NUMBER" => "SELECT value_integer FROM account_extra_values WHERE name=?".into(),
        "SET_ACCOUNT_TEXT" => "INSERT OR REPLACE INTO account_extra_values(name,value_text) VALUES(?,?)".into(),
        "SET_ACCOUNT_NUMBER" => "INSERT OR REPLACE INTO account_extra_values(name,value_integer) VALUES(?,?)".into(),
        "FOLDER_TEXT" => "SELECT value_text FROM folder_extra_values WHERE name=? AND folder_id=?".into(),
        "FOLDER_NUMBER" => "SELECT value_integer FROM folder_extra_values WHERE name=? AND folder_id=?".into(),
        "SET_FOLDER_TEXT" => "INSERT OR REPLACE INTO folder_extra_values(folder_id,name,value_text) VALUES(?,?,?)".into(),
        "SET_FOLDER_NUMBER" => "INSERT OR REPLACE INTO folder_extra_values(folder_id,name,value_integer) VALUES(?,?,?)".into(),
        other => format!("UPDATE folders SET {}=? WHERE id=?", setting(other)?),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remote_push_preserves_disabled_row_validation_and_local_only_boundary() {
        let sql = statement("REMOTE_PUSH", false).unwrap();
        assert!(sql.contains("f.type COLLATE BINARY='outbox' THEN 'regular' ELSE f.type END"));
        assert!(sql.contains("THEN (f.push_enabled & 4294967295)=1 ELSE f.push_enabled END"));
        assert!(sql.ends_with("WHERE f.local_only=0 ORDER BY f.id"));
        assert!(statement("REMOTE_PUSH", true).is_none());
    }

    #[test]
    fn inbox_facts_read_only_the_selected_folder() {
        assert_eq!(
            statement("INBOX_FACTS", false).as_deref(),
            Some("SELECT id,local_only,last_updated,more_messages,type FROM folders WHERE id=?"),
        );
        assert!(statement("INBOX_FACTS", true).is_none());
    }

    #[test]
    fn only_checked_toggle_keys_are_admitted() {
        for key in ["VISIBLE", "IN_TOP_GROUP", "SYNC", "PUSH", "NOTIFICATIONS"] {
            let sql = statement(key, true).unwrap();
            assert!(sql.contains("r.folder_id=folders.id AND r.revision=?"));
            assert_eq!(sql.contains("local_only=0"), !matches!(key, "VISIBLE" | "IN_TOP_GROUP"));
        }
        assert!(statement("TYPE", true).is_none());
        assert!(statement("visible OR 1", false).is_none());
        let patch = statement("PATCH", false).unwrap();
        assert_eq!(patch.matches("coalesce(").count(), 5);
        assert_eq!(patch.matches('?').count(), 7);
        assert!(patch.ends_with("WHERE id=? AND (account_id IS NULL OR account_id=?)"));
        assert!(statement("PATCH", true).is_none());
        assert_eq!(statement("CREATE", false).unwrap().matches('?').count(), 10);
    }
}
