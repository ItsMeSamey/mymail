//! Shared leaf removal and empty-parent pruning. The caller supplies the
//! existing writer transaction and the file-retirement strategy. The accepted
//! Outbox path remains the only caller allowed to discard bytes immediately.
use super::{Arg::{Header, Number}, Transaction};
use alloc::format;

pub enum Target<'a> {
    Server(&'a [u16]),
    Local { id: i64, part: i64, uid: Option<&'a [u16]>, deleted_only: bool },
}

const FACTS: &str = "SELECT m.id,coalesce(m.message_part_id,0),
 EXISTS(SELECT 1 FROM threads t JOIN threads c ON c.parent=t.id WHERE t.message_id=m.id),
 (SELECT p.id FROM threads t JOIN threads parent ON parent.id=t.parent
 JOIN messages p ON p.id=parent.message_id WHERE t.message_id=m.id AND p.folder_id=m.folder_id
 AND p.empty=1 AND coalesce(p.message_part_id,0)=0 ORDER BY t.id LIMIT 1)
 FROM messages m WHERE m.folder_id=?1 AND ";
const DISK: &str = "SELECT id FROM message_parts WHERE root=? AND data_location=2 AND id>? ORDER BY id LIMIT 128";
const KEEP: &str = "INSERT OR REPLACE INTO messages(id,folder_id,deleted,message_id,empty) SELECT id,folder_id,0,message_id,1 FROM messages WHERE id=? AND folder_id=?";
const DELETE: &str = "DELETE FROM messages WHERE id=? AND folder_id=?";

pub(super) fn retire_files(
    db: &mut impl Transaction, root: i64, retire: impl FnMut(i64) -> Option<()>,
) -> Option<()> {
    retire_pages(db, DISK, root, retire)
}

fn retire_pages(
    db: &mut impl Transaction, sql: &str, scope: i64, mut retire: impl FnMut(i64) -> Option<()>,
) -> Option<()> {
    let mut after = 0;
    loop {
        let files = db.run(sql, &[Number(scope), Number(after)])?;
        if files.len() > 128 { return None; }
        for &part in &files {
            if part <= after { return None; }
            retire(part)?;
            after = part;
        }
        if files.len() < 128 { break; }
    }
    Some(())
}

// A folder clear can span many thousands of messages. Read only disk IDs
// in bounded pages instead of opening a cursor for every message root.
const FOLDER_DISK: &str = "SELECT p.id FROM messages m JOIN message_parts p ON p.root=m.message_part_id
 WHERE m.folder_id=?1 AND p.id>?2 AND p.data_location=2 ORDER BY p.id LIMIT 128";
const UNSAFE_FOLDER: &str = "SELECT 1 FROM messages m WHERE m.folder_id=?1 AND (
 EXISTS(SELECT 1 FROM outbox_state o WHERE o.message_id=m.id) OR
 (m.message_part_id>0 AND EXISTS(SELECT 1 FROM messages a WHERE a.message_part_id=m.message_part_id
 AND a.id!=m.id))) LIMIT 1";

/// Refresh removes only one unambiguous remote mapping. Cache clears retain
/// the folder and require its server identity to match under this writer.
pub fn folder_contents(
    db: &mut impl Transaction, folder: Option<i64>, server: Option<&[u16]>,
    retire: impl FnMut(i64) -> Option<()>,
) -> Option<bool> {
    let selected = match (folder, server) {
        (None, Some(key)) if !key.is_empty() => db.run(
            "SELECT id FROM folders WHERE server_id=? AND local_only=0 AND type!='outbox' LIMIT 2", &[Header(key)])?,
        (Some(id), Some(key)) => db.run(
            "SELECT id FROM folders WHERE id=? AND server_id=? AND type!='outbox'", &[Number(id), Header(key)])?,
        (Some(id), None) => db.run(
            "SELECT id FROM folders WHERE id=? AND server_id IS NULL AND type!='outbox'", &[Number(id)])?,
        _ => return None,
    };
    if selected.is_empty() { return Some(false); }
    let [id]: [i64; 1] = selected.try_into().ok()?;
    let key = [Number(id)];
    if id <= 0 || !db.run(UNSAFE_FOLDER, &key)?.is_empty() { return None; }
    retire_pages(db, FOLDER_DISK, id, retire)?;
    let changed = if folder.is_none() {
        // The schema's folder and message triggers remove dependent rows.
        db.run("DELETE FROM folders WHERE id=? AND local_only=0", &key)?
    } else {
        db.run("DELETE FROM messages WHERE folder_id=?", &key)?;
        db.run("DELETE FROM folder_extra_values WHERE folder_id=?", &key)?;
        db.run("UPDATE folders SET last_updated=NULL,more_messages='unknown',visible_limit=0 WHERE id=?", &key)?
    };
    if changed != [1] || !db.run("SELECT 1 FROM messages WHERE folder_id=? LIMIT 1", &key)?.is_empty() {
        return None;
    }
    Some(true)
}

/// Retain the server UID and thread. A stale local object must not sever
/// another revision's body or publish a file retirement on its behalf.
pub fn detach(
    db: &mut impl Transaction, folder: i64, id: i64, part: i64, uid: Option<&[u16]>,
    deleted: bool, retire: impl FnMut(i64) -> Option<()>,
) -> Option<bool> {
    if id <= 0 || folder <= 0 || part < 0 { return None; }
    let mut args = [Number(id), Number(folder), Number(part), Number(0)];
    let (guard, count) = if let Some(uid) = uid {
        args[3] = Header(uid);
        ("uid=?4", 4)
    } else { ("uid IS NULL", 3) };
    let clear = if deleted {
        "deleted=1,read=0,flagged=0,answered=0,forwarded=0,preview_type='none',subject=NULL,
 sender_list=NULL,date=NULL,to_list=NULL,cc_list=NULL,bcc_list=NULL,preview=NULL,reply_to_list=NULL,
 flags=NULL,attachment_count=NULL,internal_date=NULL,mime_type=NULL,encryption_type=NULL,"
    } else { "" };
    let sql = format!("UPDATE messages SET {clear}message_part_id=NULL
 WHERE id=?1 AND folder_id=?2 AND coalesce(message_part_id,0)=CAST(?3 AS INTEGER) AND {guard}
 AND NOT EXISTS(SELECT 1 FROM messages a WHERE a.message_part_id=?3 AND a.message_part_id>0 AND a.id<>?1)");
    match db.run(&sql, &args[..count])?.as_slice() {
        [0] => return Some(false),
        [1] => (),
        _ => return None,
    }
    if part != 0 {
        retire_files(db, part, retire)?;
        db.run("DELETE FROM message_parts WHERE root=?", &[Number(part)])?;
    }
    if deleted { db.run("DELETE FROM messages_fulltext WHERE docid=?", &[Number(id)])?; }
    Some(true)
}

pub fn prune(
    db: &mut impl Transaction, folder: i64, target: Target<'_>, retire: impl FnMut(i64) -> Option<()>,
) -> Option<bool> {
    let local = matches!(target, Target::Local { .. });
    let row = match target {
        Target::Server(uid) => db.run(&format!("{FACTS}m.uid=?2 ORDER BY m.id LIMIT 1"), &[Number(folder), Header(uid)])?,
        Target::Local { id, part, uid, deleted_only } => {
            if id <= 0 || part < 0 { return None; }
            let mut args = [Number(folder), Number(id), Number(part), Number(0)];
            let (guard, count) = if let Some(uid) = uid {
                args[3] = Header(uid);
                ("m.uid=?4", 4)
            } else { ("m.uid IS NULL", 3) };
            let deleted = if deleted_only { " AND m.empty=0 AND m.deleted=1" } else { "" };
            db.run(&format!("{FACTS}m.id=?2 AND coalesce(m.message_part_id,0)=CAST(?3 AS INTEGER) AND {guard}{deleted}"), &args[..count])?
        }
    };
    if row.is_empty() { return Some(false); }
    let [id, root, children, mut parent]: [i64; 4] = row.try_into().ok()?;
    if id <= 0 || root < 0 || !(0..=1).contains(&children) { return None; }
    if root != 0 { retire_files(db, root, retire)?; }
    if children == 1 {
        if root != 0 { db.run("DELETE FROM message_parts WHERE root=?", &[Number(root)])?; }
        db.run("DELETE FROM messages_fulltext WHERE docid=?", &[Number(id)])?;
        if local {
            // Local expunge releases UID, Outbox state and notification identity.
            if db.run(KEEP, &[Number(id), Number(folder)])? != [id] { return None; }
        } else {
            // Sync retains the UID and flags of the empty thread node.
            let sql = crate::local_query::plan(23, "", "")?.sql;
            if db.run(&sql, &[Number(id)])? != [1] { return None; }
        }
        return Some(true);
    }
    // The existing delete_message trigger removes the MIME rows, FTS entry
    // and thread row. Check siblings only after it ran, inside the same write.
    if db.run(DELETE, &[Number(id), Number(folder)])? != [1] { return None; }
    if parent > 0 {
        let next = format!("{FACTS}m.id=?2 AND m.empty=1 AND coalesce(m.message_part_id,0)=0");
        while parent > 0 {
            let facts = db.run(&next, &[Number(folder), Number(parent)])?;
            if facts.is_empty() { break; }
            let [current, 0, siblings, ancestor] = facts.as_slice() else { return None };
            if *current != parent || *siblings != 0 { break; }
            if db.run(DELETE, &[Number(parent), Number(folder)])? != [1] { return None; }
            parent = *ancestor;
        }
    }
    Some(true)
}
