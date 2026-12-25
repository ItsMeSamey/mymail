//! Persist one envelope and its body, graph and index on the existing writer.
//! The platform binds large text directly to SQLite and stages file changes
//! with its outer transaction. Never publish a row or retire a file on error.
use super::{Arg::{Header, Number}, Transaction};
use alloc::{format, string::String};

pub enum Source<'a> {
    Server(&'a [u16]),
    Local(i64),
    // Caller already checked page membership and account/epoch in this write.
    Search,
    // Caller bound the live UID, root and draft revision before entering.
    Download { id: i64, part: i64 },
}

#[derive(Clone, Copy)]
#[repr(i32)]
pub enum Write { Insert, Fill, Replace, Download, Index }

pub fn statement(kind: i32) -> Option<String> {
    const COLUMNS: &str = "deleted,empty,folder_id,uid,message_part_id,date,internal_date,subject,flags,sender_list,to_list,cc_list,bcc_list,reply_to_list,attachment_count,message_id,mime_type,encryption_type,preview_type,preview,account_id";
    const DATA: &str = "?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19";
    const FLAGS: &str = "read,flagged,answered,forwarded";
    let full = format!("{COLUMNS},{FLAGS}");
    let args = format!("0,0,?1,?2,{DATA}");
    Some(match kind {
        0 => format!("INSERT INTO messages({full}) VALUES({args},?20,?21,?22,?23)"),
        1 | 2 => {
            // Local revision writes keep the existing (possibly remote) UID.
            let selector = if kind == 1 { "empty=1" } else { "(?2 IS NULL OR uid=?2)" };
            format!("UPDATE messages SET ({full})=(0,0,?1,coalesce(?2,uid),{DATA},?20,?21,?22,?23) WHERE id=?24 AND folder_id=?1 AND {selector}")
        }
        // Don't name the four flag columns: even assigning read=read would
        // fire new_message_reset and destroy in-flight notification state.
        3 => format!("UPDATE messages SET ({COLUMNS})=({args}) WHERE id=?20 AND folder_id=?1 AND uid=?2 AND deleted=0 AND empty=0 AND message_part_id=?21"),
        4 => "INSERT OR REPLACE INTO messages_fulltext(docid,fulltext) VALUES(?,?)".into(),
        _ => return None,
    })
}

const SERVER: &str = "SELECT id,coalesce(message_part_id,0) FROM messages WHERE folder_id=? AND uid=? ORDER BY id LIMIT 1";
const LOCAL: &str = "SELECT id,coalesce(message_part_id,0) FROM messages WHERE folder_id=? AND id=? AND uid IS NOT NULL";

pub fn persist(
    db: &mut impl Transaction, folder: i64, source: Source<'_>,
    headers: (Option<&[u16]>, &[u16], &[u16]), indexed: bool,
    retire: impl FnMut(i64) -> Option<()>, mut write: impl FnMut(Write, i64) -> Option<i64>,
) -> Option<i64> {
    let (existing, part, edit) = match source {
        Source::Server(uid) => match db.run(SERVER, &[Number(folder), Header(uid)])?.as_slice() {
            [] => (0, 0, Write::Insert),
            &[id, part] if id > 0 => (id, part, Write::Replace),
            _ => return None,
        },
        Source::Local(id) if id > 0 => {
            let [row, part]: [i64; 2] = db.run(LOCAL, &[Number(folder), Number(id)])?.try_into().ok()?;
            if row != id { return None; }
            (id, part, Write::Replace)
        }
        Source::Download { id, part } if id > 0 && part > 0 => (id, part, Write::Download),
        Source::Search => (0, 0, Write::Insert),
        _ => return None,
    };
    let (id, replaced) = if existing == 0 {
        let [thread, placeholder, root, parent] =
            super::reconcile(db, folder, headers.0, headers.1, headers.2)?;
        let op = if placeholder == 0 { Write::Insert } else { Write::Fill };
        let id = write(op, placeholder)?;
        if id <= 0 || (placeholder != 0 && placeholder != id) { return None; }
        if thread == 0 { super::insert(db, id, root, parent)?; }
        (id, placeholder != 0)
    } else {
        if part < 0 { return None; }
        if part != 0 {
            super::prune::retire_files(db, part, retire)?;
            db.run("DELETE FROM message_parts WHERE root=?", &[Number(part)])?;
        }
        if write(edit, existing)? != existing { return None; }
        (existing, true)
    };
    if indexed {
        if write(Write::Index, id)? != id { return None; }
    } else if replaced {
        // A new opaque or encrypted body must not leave an old plaintext hit.
        db.run("DELETE FROM messages_fulltext WHERE docid=?", &[Number(id)])?;
    }
    Some(id)
}
