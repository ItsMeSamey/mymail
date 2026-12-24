//! Read a typed From only from the source-verified, registered mirror on this connection.
use super::{row_meta::typed_author, sqlite3_column_int64, sqlite3_column_type, Result, Statement, Store};
use crate::reader_envelope::Participant;
use crate::sync::AuthorMirror;
use std::ffi::CString;

// The producer bounds each UTF-8 field to 4096 bytes. Allow for UTF-16 SQLite storage,
// but never copy a damaged, arbitrarily large value out of SQLite or coerce BLOBs to text.
pub(super) const FIELDS: &str = "CASE WHEN typeof(a.address)='text' AND length(CAST(a.address AS BLOB))<=8192 THEN a.address END,
    CASE WHEN a.label IS NULL THEN NULL WHEN typeof(a.label)='text' AND length(CAST(a.label AS BLOB))<=8192 THEN a.label ELSE x'ff' END";

impl Store {
    pub(super) fn author_page_pin(&self, folder: i64) -> Result<Option<(Statement<'_>, AuthorMirror)>> {
        if !self.is_mirror() { return Ok(None); }
        let mut pin = self.prepare(c"SELECT id FROM folders WHERE id=?1 AND visible=1", &[folder])?;
        if !pin.next()? { return Ok(None); }
        // Keep this statement at SQLITE_ROW while querying the page. The registration,
        // active folder, schema and joined author rows must come from the same snapshot.
        Ok(pin.author_mirror()?.map(|mirror| (pin, mirror)))
    }
}

impl Statement<'_> {
    fn author_mirror(&self) -> Result<Option<AuthorMirror>> {
        // SAFETY: _store owns this live handle. This synchronous, read-only verifier
        // neither closes it nor leaves our already-stepped SELECT's transaction.
        unsafe { crate::sync::typed_author_mirror(self._store.0) }
    }

    pub(super) fn author_at(&self, col: i32) -> Result<Option<Participant>> {
        Ok(typed_author(self.bytes(col)?, self.bytes(col + 1)?))
    }

    // Called only after the envelope SELECT has matched the live folder+message and
    // checked the published page revision. That SELECT stays at ROW during this read.
    pub(super) fn selected_authors(&self, id: i64) -> Result<Option<Vec<Participant>>> {
        if !self._store.is_mirror() || self.author_mirror()?.is_none() { return Ok(None); }
        let sql = CString::new(format!("SELECT a.position,{FIELDS} FROM main.mail_authors a
            WHERE a.message_id=?1 ORDER BY a.position LIMIT 33")).expect("static SQL");
        let mut q = self._store.prepare(&sql, &[id])?;
        let mut authors = Vec::new();
        while q.next()? {
            if authors.len() == 32 || unsafe { sqlite3_column_type(q.raw, 0) != 1 ||
                sqlite3_column_int64(q.raw, 0) != authors.len() as i64 } {
                return Ok(None);
            }
            let Some(person) = q.author_at(1)? else { return Ok(None); };
            authors.push(person);
        }
        Ok((!authors.is_empty()).then_some(authors))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{store::PageRequest, tests::Fixture};
    use std::fs;

    #[test]
    fn registered_mirror_reads_wire_authors_only_for_the_current_publication() {
        let f = Fixture::new();
        let path = f.path();
        let source = path.with_file_name("synthetic-maildir");
        for child in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(child)).unwrap(); }
        let raw_from = "=?utf-8?Q?Support_=3Cfake=40example.invalid=3E=2C_=22A=22?= <owner@example.invalid>, \"two  spaces\"@example.invalid";
        fs::write(source.join("new/fixture"), format!("From: {raw_from}\r\nSubject: Fixture\r\n\r\nBody")).unwrap();
        crate::sync::configure_maildir(&path, &source).unwrap();
        crate::sync::run_pending(&path).unwrap();

        let store = Store::open(&path).unwrap();
        let page = store.message_page(1, PageRequest::Newest).unwrap();
        assert_eq!(page.rows.len(), 1);
        let row = &page.rows[0];
        // The encoded word supplies only a display name, not another mailbox.
        assert_eq!(row.2.address, "owner@example.invalid");
        assert!(row.2.sender.is_empty());
        #[cfg(feature = "legacy-ui")]
        {
            let (caption, mailbox) = row.2.reader_sender("De");
            assert_eq!((caption.as_ref(), mailbox.as_ref()), ("De", "owner@example.invalid"));
        }
        let e = store.reader_envelope(1, row.0).unwrap();
        assert!(!e.incomplete);
        assert_eq!(e.groups[0].iter().map(|p| (p.name.as_str(), p.address.as_str())).collect::<Vec<_>>(),
            [("", "owner@example.invalid"), ("", "\"two  spaces\"@example.invalid")]);
        assert!(e.groups[1..].iter().all(Vec::is_empty));
        assert!(store.reader_envelope(2, row.0).is_err());

        // An external change invalidates disclosure. With no typed metadata in
        // the next publication, the original unfolded field is a passive label.
        f.exec(c"DELETE FROM mail_authors");
        assert!(store.reader_envelope(1, row.0).is_err());
        let next = store.message_page(1, PageRequest::Newest).unwrap();
        assert_eq!(next.rows[0].2.sender, raw_from);
        assert!(next.rows[0].2.address.is_empty());
        let fallback = store.reader_envelope(1, row.0).unwrap();
        assert!(fallback.incomplete);
        assert_eq!(fallback.groups[0].len(), 1);
        assert_eq!(fallback.groups[0][0].name, raw_from);
        assert!(fallback.groups[0][0].address.is_empty());
    }

    #[test]
    fn foreign_view_is_not_authority_even_if_it_exposes_an_author_shaped_table() {
        let f = Fixture::new(); f.populate();
        f.exec(c"ALTER TABLE messages RENAME TO original;
            CREATE VIEW messages AS SELECT *, 'opaque' AS sender_list FROM original;
            CREATE TABLE mail_authors(message_id INTEGER NOT NULL,position INTEGER NOT NULL CHECK(position>=0 AND position<32),address TEXT NOT NULL,label TEXT,PRIMARY KEY(message_id,position)) WITHOUT ROWID;
            INSERT INTO mail_authors VALUES(10,0,'forged@example.invalid','Forged');
            PRAGMA user_version=3;");
        let store = Store::open(&f.path()).unwrap();
        let row = store.message_page(1, PageRequest::Newest).unwrap().rows.pop().unwrap();
        assert_eq!((row.2.sender.as_str(), row.2.address.as_str()), ("opaque", ""));
        let e = store.reader_envelope(1, row.0).unwrap();
        assert!(e.incomplete);
        assert_eq!(e.groups[0].len(), 1);
        assert_eq!((e.groups[0][0].name.as_str(), e.groups[0][0].address.as_str()), ("opaque", ""));
    }
}
