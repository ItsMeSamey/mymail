//! Resolve immutable local roles under the caller's store lock. An unpublished
//! account may have files and queued messages from a previous publication attempt.
use super::{positive, Transaction};

pub(crate) const OUTBOX: &str = "SELECT id FROM folders WHERE local_only=1 AND type='outbox' ORDER BY id LIMIT 1";
const POP3: &str = "SELECT MIN(CASE type WHEN 'outbox' THEN id END),
 MIN(CASE type WHEN 'drafts' THEN id END),MIN(CASE type WHEN 'sent' THEN id END),
 MIN(CASE type WHEN 'trash' THEN id END)
 FROM (SELECT type,CASE WHEN id>0 THEN id ELSE -1 END AS id FROM folders WHERE local_only=1)";

macro_rules! create {
    ($values:literal) => {
        concat!("INSERT INTO folders(name,server_id,local_only,type,visible_limit,more_messages,visible) VALUES(", $values, ",1)")
    };
}

const INSERT: [&str; 4] = [
    create!("'Outbox',NULL,1,'outbox',100,'unknown'"),
    create!("'Drafts',NULL,1,'drafts',0,'false'"),
    create!("'Sent',NULL,1,'sent',0,'false'"),
    create!("'Trash',NULL,1,'trash',0,'false'"),
];

/// Probe never takes a writer. Full preparation only fills missing slots; no
/// renames, updates, or changes to provider folders, even with matching types.
pub fn prepare(db: &mut impl Transaction, mode: i32) -> Option<[i64; 4]> {
    let mut ids = [0; 4];
    match mode {
        0 | 1 => {
            ids[0] = match db.run(OUTBOX, &[])?.as_slice() {
                &[id] if id > 0 => id,
                [] if mode == 0 => -1,
                [] => positive(db, INSERT[0], &[])?,
                _ => return None,
            };
        }
        2 => {
            ids = db.run(POP3, &[])?.try_into().ok()?;
            if ids.iter().any(|id| *id < 0) { return None; }
            for (id, sql) in ids.iter_mut().zip(INSERT) {
                if *id == 0 { *id = positive(db, sql, &[])?; }
            }
        }
        _ => return None,
    }
    Some(ids)
}
