use crate::sync::{
    author_store, maildir::Entry, message::Parsed,
    sqlite::{Db, Stmt},
    Outcome,
};
use std::cmp::Ordering;

enum Change<'a> {
    Add(&'a Entry),
    Replace(i64, &'a Entry),
    Flags(i64, u8),
    Remove(i64),
}

// Finish the read cursor before changing the table it is scanning.
// Only the delta is retained; a no-op pass never reads a body or copies one.
fn differences<'a>(db: &Db, entries: &'a [Entry]) -> Result<Vec<Change<'a>>, String> {
    let rows = db.prepare(
        c"SELECT source_key,id,flags,modified,nanos,bytes
        FROM maildir_messages ORDER BY source_key",
    )?;
    let mut input = entries.iter().peekable();
    let mut changes = Vec::new();
    'rows: while rows.row()? {
        let id = rows.integer(1);
        while let Some(&entry) = input.peek() {
            match rows.key_order(0, entry.key())? {
                Ordering::Greater => {
                    changes.push(Change::Add(entry));
                    input.next();
                }
                Ordering::Less => break,
                Ordering::Equal => {
                    if entry.modified != rows.integer(3)
                        || i64::from(entry.modified_nanos) != rows.integer(4)
                        || Some(entry.bytes) != u64::try_from(rows.integer(5)).ok()
                    {
                        changes.push(Change::Replace(id, entry));
                    } else if i64::from(entry.flags) != rows.integer(2) {
                        changes.push(Change::Flags(id, entry.flags));
                    }
                    input.next();
                    continue 'rows;
                }
            }
        }
        changes.push(Change::Remove(id));
    }
    changes.extend(input.map(Change::Add));
    Ok(changes)
}

fn finish(stmt: &Stmt<'_>) -> Result<(), String> {
    if stmt.row()? {
        return Err("Unexpected result while updating the Mail mirror.".into());
    }
    stmt.reset()
}

fn metadata(stmt: &Stmt<'_>, entry: &Entry, version: i64, store_excerpt: bool) -> Result<super::read::Ingest, String> {
    let size = i64::try_from(entry.bytes).map_err(|_| "Maildir message is too large.")?;
    let ingest = super::read::parsed_with_reply(entry, version, store_excerpt)?;
    let message = &ingest.message;
    stmt.bind_int(1, i64::from(entry.flags))?;
    stmt.bind_int(2, entry.modified)?;
    stmt.bind_int(3, i64::from(entry.modified_nanos))?;
    stmt.bind_int(4, size)?;
    stmt.bind_text(5, &message.subject)?;
    match message.sender.as_deref() {
        Some(sender) => stmt.bind_text(6, sender)?,
        None => stmt.bind_null(6)?,
    }
    if version >= 9 {
        match message.attachment_presence {
            Some(present) => stmt.bind_int(8, i64::from(present))?,
            None => stmt.bind_null(8)?,
        }
    }
    Ok(ingest)
}

fn put_reply(stmt: &Stmt<'_>, id: i64, reply: Option<&super::read::ReplyRoute>, version: i64) -> Result<(), String> {
    stmt.bind_int(1, id)?;
    match reply {
        Some(route) => stmt.bind_text(2, &route.address)?,
        None => stmt.bind_null(2)?,
    }
    if version >= 8 {
        if let Some(target) = reply.and_then(|r| r.target.as_ref()) {
            let chain = target.references().unwrap_or_else(|| target.message_id().into());
            stmt.bind_text(3,&chain)?;
        } else { stmt.bind_null(3)?; }
    }
    if version >= 11 {
        if let Some(ms) = reply.and_then(|r| r.sent_ms) { stmt.bind_int(4, ms)?; } else { stmt.bind_null(4)?; }
    }
    if version >= 14 {
        if let Some(route) = reply.filter(|r| r.count > 1) { stmt.bind_int(5, route.count as i64)?; }
        else { stmt.bind_null(5)?; }
    }
    finish(stmt)
}

fn projected_body(message: Parsed) -> Option<(i64, String)> {
    // Body kind is compact on disk; MIME labels are exposed by the reader view.
    message.text.map(|s| (0, s)).or_else(|| message.html.map(|s| (1, s)))
}

fn write_body(q: &Stmt<'_>, id: i64, html: i64, body: &str, version: i64, recipients: Option<&[u8]>, forward: Option<&[u8]>) -> Result<(), String> {
    q.bind_int(1, id)?;
    q.bind_blob(2, body.as_bytes())?;
    q.bind_int(3, html)?;
    if version >= 12 {
        if let Some(fields) = recipients { q.bind_blob(4, fields)?; } else { q.bind_null(4)?; }
    }
    if version >= 13 {
        if let Some(fields) = forward { q.bind_blob(5, fields)?; } else { q.bind_null(5)?; }
    }
    finish(q)
}

fn write_excerpt(q: &Stmt<'_>, id: i64, excerpt: &str) -> Result<(), String> {
    q.bind_int(1, id)?;
    q.bind_text(2, excerpt)?;
    finish(q)
}

fn drop_excerpt(q: &Stmt<'_>, id: i64) -> Result<(), String> {
    q.bind_int(1, id)?;
    finish(q)
}

pub(super) fn synchronize(db: &Db, entries: &[Entry], version: i64) -> Result<Outcome, String> {
    let changes = differences(db, entries)?;
    let (mut added, mut updated, mut removed) = (0, 0, 0);
    if !changes.is_empty() {
        let mut has_previews = super::schema::has_inbox_previews(db)?;
        if !has_previews && changes.iter().any(|delta| matches!(delta,
            Change::Add(entry) | Change::Replace(_, entry) if entry.bytes <= super::read::WHOLE_MESSAGE)) {
            super::schema::initialize_inbox_previews(db)?;
            has_previews = true;
        }
        // Retire *all* stale assets first. Otherwise key order at the quota
        // boundary could strand space released by a later replacement/removal.
        for change in &changes {
            if let Change::Remove(id) | Change::Replace(id, _) = change {
                super::cids::remove(db, *id)?;
            }
        }
        // An automatic sync does not upgrade an older registered mirror.
        let attachments = version >= 9;
        let insert = db.prepare(if attachments {
            c"INSERT INTO maildir_messages(flags,modified,nanos,bytes,subject,sender,source_key,has_attachments)
                VALUES(?,?,?,?,?,?,?,?)"
        } else {
            c"INSERT INTO maildir_messages(flags,modified,nanos,bytes,subject,sender,source_key) VALUES(?,?,?,?,?,?,?)"
        })?;
        let replace = db.prepare(if attachments {
            c"UPDATE maildir_messages SET flags=?1,modified=?2,nanos=?3,bytes=?4,subject=?5,sender=?6,
                has_attachments=?8 WHERE id=?7"
        } else {
            c"UPDATE maildir_messages SET flags=?,modified=?,nanos=?,bytes=?,subject=?,sender=? WHERE id=?"
        })?;
        let flags = db.prepare(c"UPDATE maildir_messages SET flags=? WHERE id=?")?;
        let delete = db.prepare(c"DELETE FROM maildir_messages WHERE id=?")?;
        let put_body = db.prepare(if version >= 13 {
            c"INSERT OR REPLACE INTO maildir_bodies(id,body,html,recipient_headers,forward_headers) VALUES(?,?,?,?,?)"
        } else if version == 12 {
            c"INSERT OR REPLACE INTO maildir_bodies(id,body,html,recipient_headers) VALUES(?,?,?,?)"
        } else { c"INSERT OR REPLACE INTO maildir_bodies(id,body,html) VALUES(?,?,?)" })?;
        let drop_body = db.prepare(c"DELETE FROM maildir_bodies WHERE id=?")?;
        let put_preview = has_previews.then(|| db.prepare(c"INSERT INTO main.maildir_inbox_previews(id,excerpt) VALUES(?,?)
            ON CONFLICT(id) DO UPDATE SET excerpt=excluded.excerpt")).transpose()?;
        let drop_preview = has_previews.then(|| db.prepare(c"DELETE FROM main.maildir_inbox_previews WHERE id=?")).transpose()?;
        let route = db.prepare(if version >= 14 {
            c"INSERT INTO maildir_reply(id,address,thread,sent_ms,recipient_count) VALUES(?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET address=excluded.address,thread=excluded.thread,sent_ms=excluded.sent_ms,recipient_count=excluded.recipient_count"
        } else if version >= 11 {
            c"INSERT INTO maildir_reply(id,address,thread,sent_ms) VALUES(?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET address=excluded.address,thread=excluded.thread,sent_ms=excluded.sent_ms"
        } else if version >= 8 {
            c"INSERT INTO maildir_reply(id,address,thread) VALUES(?,?,?)
                ON CONFLICT(id) DO UPDATE SET address=excluded.address,thread=excluded.thread"
        } else { c"INSERT INTO maildir_reply(id,address) VALUES(?,?)
            ON CONFLICT(id) DO UPDATE SET address=excluded.address" })?;
        let drop_route = db.prepare(c"DELETE FROM maildir_reply WHERE id=?")?;
        for change in changes {
            match change {
                Change::Add(entry) => {
                    let super::read::Ingest { message, inbox_excerpt, reply, cids, recipients, forward } =
                        metadata(&insert, entry, version, has_previews)?;
                    insert.bind_blob(7, entry.key())?;
                    finish(&insert)?;
                    let id = author_store::last_inserted_id(db)?;
                    if let (Some(q), Some(excerpt)) = (&put_preview, inbox_excerpt.as_deref()) {
                        write_excerpt(q, id, excerpt)?;
                    }
                    put_reply(&route, id, reply.as_ref(), version)?;
                    author_store::insert(db, id, &message.authors)?;
                    super::cids::insert(db, id, &cids)?;
                    if let Some((html, body)) = projected_body(message) {
                        write_body(&put_body, id, html, &body, version, recipients.as_deref(), forward.as_deref())?;
                    }
                    added += 1;
                }
                Change::Replace(id, entry) => {
                    let super::read::Ingest { message, inbox_excerpt, reply, cids, recipients, forward } =
                        metadata(&replace, entry, version, has_previews)?;
                    replace.bind_int(7, id)?;
                    finish(&replace)?;
                    if let (Some(q), Some(excerpt)) = (&put_preview, inbox_excerpt.as_deref()) {
                        write_excerpt(q, id, excerpt)?;
                    } else if let Some(q) = &drop_preview {
                        drop_excerpt(q, id)?;
                    }
                    put_reply(&route, id, reply.as_ref(), version)?;
                    author_store::replace(db, id, &message.authors)?;
                    super::cids::insert(db, id, &cids)?;
                    if let Some((html, body)) = projected_body(message) {
                        write_body(&put_body, id, html, &body, version, recipients.as_deref(), forward.as_deref())?;
                    } else {
                        drop_body.bind_int(1, id)?;
                        finish(&drop_body)?;
                    }
                    updated += 1;
                }
                Change::Flags(id, value) => {
                    flags.bind_int(1, i64::from(value))?;
                    flags.bind_int(2, id)?;
                    finish(&flags)?;
                    updated += 1;
                }
                Change::Remove(id) => {
                    if let Some(q) = &drop_preview { drop_excerpt(q, id)?; }
                    drop_route.bind_int(1, id)?;
                    finish(&drop_route)?;
                    author_store::remove(db, id)?;
                    drop_body.bind_int(1, id)?;
                    finish(&drop_body)?;
                    delete.bind_int(1, id)?;
                    finish(&delete)?;
                    removed += 1;
                }
            }
        }
    }
    Ok(Outcome::Synced {
        added,
        updated,
        removed,
    })
}
