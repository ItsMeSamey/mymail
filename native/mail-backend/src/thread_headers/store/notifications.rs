//! New-mail rows and new-message flags share the caller's one write transaction.
//! Values come from the account's locked notification snapshot. A slot and
//! timestamp witness the current notification, not a historical UID generation.
use super::{Arg::{Header, Number}, Transaction};

const OWNER: &str = "SELECT m.id,
 (f.id IS NOT NULL AND (m.account_id IS NULL OR m.account_id=?1)
  AND (f.account_id IS NULL OR f.account_id=?1)),m.empty=0 AND m.deleted=0,
 n.message_id,n.notification_id IS NOT NULL,n.notification_id,n.timestamp
 FROM messages m LEFT JOIN folders f ON f.id=m.folder_id
 LEFT JOIN notifications n ON n.message_id=m.id
 WHERE m.folder_id=?2 AND m.uid=?3 LIMIT 2";
const CLEAR: &str = "DELETE FROM notifications WHERE message_id IN (
 SELECT m.id FROM notifications n JOIN messages m ON m.id=n.message_id
 JOIN folders f ON f.id=m.folder_id WHERE (m.account_id IS NULL OR m.account_id=?1)
 AND (f.account_id IS NULL OR f.account_id=?1))";
const CLEAR_FLAGS: &str = "UPDATE messages SET new_message=0 WHERE new_message=1
 AND (account_id IS NULL OR account_id=?1) AND folder_id IN
 (SELECT id FROM folders WHERE account_id IS NULL OR account_id=?1)";

#[derive(Clone, Copy)]
pub enum Change {
    Add(i32),
    Remove(Option<i32>),
    Demote(i32),
    Promote(i32),
    Clear,
    ClearFlags,
    Discard,
}

/// Probe just the candidates that could fill a vacant slot, in the active writer.
/// A missing notification or a witnessed inactive tombstone must not be promoted.
/// Do not conflate a different owner, slot, timestamp or duplicate UID with deletion.
pub fn stale(
    db: &mut impl Transaction, account: &[u16], folder: i64, uid: &[u16], stamp: i64,
) -> Option<bool> {
    if account.is_empty() || folder <= 0 || uid.is_empty() { return None; }
    let rows = db.run(OWNER, &[Header(account), Number(folder), Header(uid)])?;
    match rows.as_slice() {
        [] | [_, 1, _, 0, _, _, _] => Some(true),
        &[id, 1, live, stored, 0, _, timestamp] if id > 0 && id == stored && timestamp == stamp => Some(live == 0),
        _ => None,
    }
}

/// None means reject and roll back the entire batch. Some(true) requests
/// one list refresh after the host has committed all operations.
pub fn apply(
    db: &mut impl Transaction, account: &[u16], change: Change,
    folder: i64, uid: &[u16], stamp: i64, update_flags: bool,
) -> Option<bool> {
    if account.is_empty() { return None; }
    if matches!(change, Change::Clear | Change::ClearFlags) {
        if matches!(change, Change::Clear) {
            db.run(CLEAR, &[Header(account)])?;
        }
        if update_flags || matches!(change, Change::ClearFlags) {
            db.run(CLEAR_FLAGS, &[Header(account)])?;
            return Some(true);
        }
        return Some(false);
    }
    if folder <= 0 || uid.is_empty() { return None; }
    if let Change::Add(slot) | Change::Promote(slot) = change {
        if !db.run("SELECT 1 FROM notifications WHERE notification_id=?", &[Number(slot.into())])?.is_empty() {
            return None;
        }
    }
    let rows = db.run(OWNER, &[Header(account), Number(folder), Header(uid)])?;
    // Cascade deletion can beat a user dismissal. Do not clear a replacement
    // message's flag, or cancel a slot already owned by a different row.
    if matches!(change, Change::Discard) && (rows.is_empty() || matches!(rows.as_slice(), [_, 1, _, 0, _, _, _])) {
        return Some(false);
    }
    if let Change::Remove(slot) = change {
        if rows.is_empty() || matches!(rows.as_slice(), [_, 1, _, 0, _, _, _]) {
            if let Some(slot) = slot {
                if !db.run("SELECT 1 FROM notifications WHERE notification_id=?", &[Number(slot.into())])?.is_empty() {
                    return None;
                }
            }
            return Some(false);
        }
    }
    let &[id, 1, live, stored, assigned, slot, timestamp] = rows.as_slice() else { return None };
    if id <= 0 { return None; }
    let current = (assigned != 0).then_some(i32::try_from(slot).ok()?);
    if stored != 0 && (stored != id || timestamp != stamp) { return None; }
    let flag = match change {
        Change::Add(new_id) if live == 1 && stored == 0 => {
            let saved = db.run("INSERT INTO notifications(message_id,notification_id,timestamp) VALUES(?,?,?)",
                &[Number(id), Number(new_id.into()), Number(stamp)])?;
            if saved.as_slice() != [id] { return None; }
            true
        }
        Change::Discard if live == 0 && stored == id && current.is_none() => {
            let changed = db.run("DELETE FROM notifications WHERE message_id=?", &[Number(id)])?;
            return (changed == [1]).then_some(false);
        }
        Change::Remove(expected) if stored == id && expected == current => {
            if db.run("DELETE FROM notifications WHERE message_id=?", &[Number(id)])? != [1] { return None; }
            false
        }
        Change::Demote(expected) if stored == id && current == Some(expected) => {
            let changed = db.run("UPDATE notifications SET notification_id=NULL WHERE message_id=?", &[Number(id)])?;
            return (changed == [1]).then_some(false);
        }
        Change::Promote(new_id) if live == 1 && stored == id && current.is_none() => {
            let changed = db.run("UPDATE notifications SET notification_id=? WHERE message_id=?",
                &[Number(new_id.into()), Number(id)])?;
            return (changed == [1]).then_some(false);
        }
        _ => return None,
    };
    if update_flags && db.run("UPDATE messages SET new_message=? WHERE id=?", &[Number(flag as i64), Number(id)])? != [1] {
        return None;
    }
    Some(update_flags)
}
