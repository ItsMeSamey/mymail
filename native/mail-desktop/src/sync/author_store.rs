//! Typed From authors come only from a validated source header, never by
//! splitting a previously displayed label. The caller owns the transaction.
use super::{imap_mirror, message::Author, sqlite::Db, store};
use std::ffi::{c_void, CStr};

const TABLE: &CStr = c"CREATE TABLE mail_authors(message_id INTEGER NOT NULL,position INTEGER NOT NULL CHECK(position>=0 AND position<32),address TEXT NOT NULL,label TEXT,PRIMARY KEY(message_id,position)) WITHOUT ROWID";

pub(super) fn initialize(db: &Db) -> Result<(), String> { db.exec(TABLE) }

pub(super) fn last_inserted_id(db: &Db) -> Result<i64, String> {
    db.last_inserted_id()
}

pub(super) fn remove(db: &Db, id: i64) -> Result<(), String> {
    let q = db.prepare(c"DELETE FROM mail_authors WHERE message_id=?")?;
    q.bind_int(1, id)?;
    q.row()?;
    Ok(())
}

pub(super) fn replace(db: &Db, id: i64, authors: &[Author]) -> Result<(), String> {
    remove(db, id)?;
    insert(db, id, authors)
}

pub(super) fn insert(db: &Db, id: i64, authors: &[Author]) -> Result<(), String> {
    if id <= 0 || authors.len() > 32 { return Err("Invalid message author list.".into()); }
    if authors.is_empty() { return Ok(()); }
    let q = db.prepare(c"INSERT INTO mail_authors(message_id,position,address,label) VALUES(?,?,?,?)")?;
    for (position, author) in authors.iter().enumerate() {
        q.bind_int(1, id)?;
        q.bind_int(2, position as i64)?;
        q.bind_text(3, &author.address)?;
        match &author.label {
            Some(name) => q.bind_text(4, name)?,
            None => q.bind_null(4)?,
        }
        q.row()?;
        q.reset()?;
    }
    Ok(())
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum AuthorMirror { Maildir { attachments: bool }, Imap }

/// `handle` is the reader's own connection inside its folder-scoped read
/// transaction. This only inspects the main database; it cannot migrate, open
/// a different path or manufacture author records.
///
/// # Safety
/// The live handle belongs to the caller; it must not be closed or concurrently
/// operated on during this synchronous inspection.
pub(crate) unsafe fn typed_author_mirror(handle: *mut c_void) -> Result<Option<AuthorMirror>, String> {
    unsafe { Db::with_borrowed(handle, recognizes) }
}

fn recognizes(db: &Db) -> Result<Option<AuthorMirror>, String> {
    let mirror = if let Some(version) = store::verified_author_version(db)? {
        AuthorMirror::Maildir { attachments: version == 9 }
    } else if imap_mirror::owns_author_schema(db)? {
        AuthorMirror::Imap
    } else {
        return Ok(None);
    };
    Ok(matches_table(db)?.then_some(mirror))
}

pub(super) fn matches_table(db: &Db) -> Result<bool, String> {
    let q = db.prepare(c"SELECT sql FROM main.sqlite_master WHERE type='table' AND name='mail_authors'")?;
    Ok(q.row()? && q.key_order(0, TABLE.to_bytes())?.is_eq())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sync::integration_tests::Fixture;

    #[test]
    fn author_shaped_foreign_table_is_not_source_identity() {
        let f = Fixture::new();
        let path = f.0.join("foreign.db");
        std::fs::File::create_new(&path).unwrap();
        let db = Db::open(&path).unwrap();
        initialize(&db).unwrap();
        db.exec(c"PRAGMA user_version=3").unwrap();
        assert_eq!(recognizes(&db).unwrap(), None);
    }

    #[test]
    fn unrecognized_author_table_disables_enrichment_only() {
        let f = Fixture::new();
        let path = f.0.join("managed.db");
        let src = f.0.join("maildir");
        for leaf in ["new", "cur", "tmp"] { std::fs::create_dir_all(src.join(leaf)).unwrap(); }
        crate::sync::configure_maildir(&path, &src).unwrap();
        let db = Db::open(&path).unwrap();
        assert_eq!(recognizes(&db).unwrap(), Some(AuthorMirror::Maildir { attachments: true }));
        db.exec(c"DROP TABLE mail_authors").unwrap();
        assert_eq!(recognizes(&db).unwrap(), None);
        db.exec(c"CREATE TABLE mail_authors(address TEXT)").unwrap();
        assert_eq!(recognizes(&db).unwrap(), None);
    }
}
