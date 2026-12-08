//! Decode stored envelope fields for reader details and outgoing-list correspondents.
use super::{list_title, row_meta::{inbox_name, packed_participant}, Result, Store};
use crate::reader_envelope::{Envelope, Participant};
use std::ffi::CString;

pub(super) const MAX_FIELD: usize = 16 * 1024;
const MAX_PEOPLE: usize = 128;
// Android and both mirrors call the From list "sender_list". None stores a separate RFC Sender.
const COLUMNS: [&str; 6] = ["sender_list", "", "reply_to_list", "to_list", "cc_list", "bcc_list"];

impl Store {
    pub(crate) fn reader_envelope(&self, folder: i64, id: i64) -> Result<Envelope> {
        let mut available = 0u8;
        {
            let mut schema = self.prepare(c"PRAGMA table_info(messages)", &[])?;
            while schema.next()? {
                let name = schema.bytes(1)?;
                if let Some(i) = COLUMNS.iter().position(|c| !c.is_empty() && name.eq_ignore_ascii_case(c.as_bytes())) {
                    available |= 1 << i;
                }
            }
        }
        let mut sql = String::from("SELECT ");
        for (i, column) in COLUMNS.iter().enumerate() {
            if i != 0 { sql.push(','); }
            if available & (1 << i) == 0 {
                sql.push_str("NULL");
            } else {
                // Do not use a partial address or let SQLite substr(TEXT) silently end at NUL.
                // Invalid UTF-8 is a private sentinel; no oversized value reaches the host.
                use std::fmt::Write;
                write!(sql, "CASE WHEN length(CAST(m.{column} AS BLOB))>{MAX_FIELD} THEN x'ff' ELSE m.{column} END").unwrap();
            }
        }
        sql.push_str(" FROM messages m WHERE m.id=?2 AND m.folder_id=?1 AND m.deleted=0 AND m.empty=0
            AND EXISTS(SELECT 1 FROM folders WHERE id=?1 AND visible=1)");
        let sql = CString::new(sql).expect("column names are static");
        let mut q = self.prepare(&sql, &[folder, id])?;
        if !q.next()? { return Err("Message details are no longer available.".into()); }
        self.check_page_version()?;
        let mut out = Envelope::default();
        let first = if let Some(authors) = q.selected_authors(id)? {
            out.groups[0] = authors;
            1
        } else { 0 };
        let mut remaining = MAX_PEOPLE - out.groups[0].len();
        for (i, group) in out.groups.iter_mut().enumerate().skip(first) {
            let data = q.bytes(i as i32)?;
            if !data.is_empty() { out.incomplete |= !read_group(data, self.is_mirror(), group, &mut remaining); }
        }
        Ok(out)
    }
}

/// Only a complete packed To group may replace From in an outgoing folder's row.
pub(super) fn inbox_recipients(data: &[u8]) -> Option<Box<str>> {
    if data.is_empty() { return None; }
    let mut people = Vec::new();
    let mut remaining = MAX_PEOPLE;
    if !read_group(data, false, &mut people, &mut remaining) || people.is_empty() { return None; }
    let mut text = String::new();
    for person in people {
        if !text.is_empty() { text.push(','); }
        text.push_str(&inbox_name(&person.name, &person.address));
    }
    Some(text.into_boxed_str())
}

fn read_group(data: &[u8], mirror: bool, group: &mut Vec<Participant>, remaining: &mut usize) -> bool {
    if data.len() > MAX_FIELD || data.contains(&0) { return false; }
    let Ok(value) = std::str::from_utf8(data) else { return false; };
    if value.trim().is_empty() { return true; }
    if *remaining == 0 { return false; }
    if mirror {
        // The stored punctuation may have originated inside an encoded display name.
        group.push(Participant { name: list_title(data), address: String::new() });
        *remaining -= 1;
        return false;
    }
    let mut complete = true;
    for pair in value.split(",\x01") {
        if *remaining == 0 { return false; }
        if pair.is_empty() { complete = false; continue; }
        let (name, address) = packed_participant(pair.as_bytes());
        if address.is_empty() { complete = false; }
        if name.is_empty() && address.is_empty() { continue; }
        group.push(Participant { name, address });
        *remaining -= 1;
    }
    complete
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn expands_only_the_selected_visible_row_and_groups_stored_addresses_once() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
            ALTER TABLE messages ADD COLUMN to_list TEXT;
            ALTER TABLE messages ADD COLUMN cc_list TEXT;
            ALTER TABLE messages ADD COLUMN bcc_list TEXT;
            ALTER TABLE messages ADD COLUMN reply_to_list TEXT;
            UPDATE messages SET sender_list='author@example.invalid;'||char(1)||'Author,'||char(1)||'second@example.invalid',
            reply_to_list='reply@example.invalid',to_list='one@example.invalid,'||char(1)||'two@example.invalid;'||char(1)||'Two',
            cc_list='cc@example.invalid', bcc_list='blind@example.invalid' WHERE id=10;");
        let store = Store::open(&f.path()).unwrap();
        let page = store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let (name, mailbox) = page.rows[0].2.reader_sender("De");
        assert_eq!((name.as_ref(), mailbox.as_ref()), ("Author", "author@example.invalid"));
        let e = store.reader_envelope(1, 10).unwrap();
        assert!(!e.incomplete);
        assert!(e.groups[1].is_empty());
        assert_eq!(e.groups[0][0].name, "Author");
        assert_eq!(e.groups[0][0].address, "author@example.invalid");
        assert_eq!(e.groups[0][1].address, "second@example.invalid");
        assert_eq!(e.groups[2][0].address, "reply@example.invalid");
        assert_eq!(e.groups[3].iter().map(|p| (p.name.as_str(), p.address.as_str())).collect::<Vec<_>>(),
            [("", "one@example.invalid"), ("Two", "two@example.invalid")]);
        assert_eq!(e.groups[4][0].address, "cc@example.invalid");
        assert_eq!(e.groups[5][0].address, "blind@example.invalid");
        assert!(store.reader_envelope(2, 10).is_err());
        assert!(store.reader_envelope(1, 11).is_err());
        f.exec(c"UPDATE folders SET visible=0 WHERE id=1");
        assert!(store.reader_envelope(1, 10).is_err());
    }

    #[test]
    fn reader_sender_uses_the_admitted_mailbox_for_case_variant_names() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
            UPDATE messages SET sender_list='isk@example.invalid;'||char(1)||'İſK@EXAMPLE.INVALID' WHERE id=10;
            INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list) VALUES
            (12,1,'EAI',0,0,'änne@example.invalid;'||char(1)||'Änne@EXAMPLE.INVALID')");
        let page = Store::open(&f.path()).unwrap().message_page(1, crate::store::PageRequest::Newest).unwrap();
        let (heading, mailbox) = page.rows.iter().find(|r| r.0 == 10).unwrap().2.reader_sender("De");
        assert_eq!((heading.as_ref(), mailbox.as_ref()), ("De", "isk@example.invalid"));
        let (passive, mailbox) = page.rows.iter().find(|r| r.0 == 12).unwrap().2.reader_sender("De");
        assert!(passive.contains("änne@example.invalid") && mailbox.is_empty());
    }

    #[test]
    fn mirror_preserves_the_source_without_inventing_mailbox_boundaries() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages RENAME TO source_rows;
            CREATE VIEW messages AS SELECT * FROM source_rows");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        assert!(store.reader_envelope(1, 10).unwrap().groups.iter().all(Vec::is_empty));
        drop(store);
        f.exec(c"ALTER TABLE source_rows ADD COLUMN sender_list TEXT;
            UPDATE source_rows SET sender_list='Support <fake@example.invalid>, Author <a@example.invalid>' WHERE id=10");
        let store = Store::open(&f.path()).unwrap();
        let page = store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        const DISPLAY: &str = "Support <fake@example.invalid>, Author <a@example.invalid>";
        let (name, mailbox) = page.rows[0].2.reader_sender("De");
        assert_eq!((name.as_ref(), mailbox.as_ref()), (DISPLAY, ""));
        let e = store.reader_envelope(1, 10).unwrap();
        assert!(e.incomplete);
        assert_eq!(e.groups[0].len(), 1);
        assert_eq!(e.groups[0][0].name, DISPLAY);
        assert!(e.groups[0][0].address.is_empty());
        assert!(e.groups[1..].iter().all(Vec::is_empty));
    }

    #[test]
    fn oversized_and_embedded_nul_headers_are_never_an_apparent_complete_address() {
        let f = Fixture::new(); f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN to_list TEXT;
            ALTER TABLE messages ADD COLUMN cc_list TEXT;
            UPDATE messages SET to_list='false@example.invalid'||char(0)||'suffix',cc_list=zeroblob(17000) WHERE id=10");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let envelope = store.reader_envelope(1, 10).unwrap();
        assert!(envelope.incomplete);
        assert!(envelope.groups.iter().all(Vec::is_empty));
    }

    #[test]
    fn limits_do_not_turn_partial_addresses_into_mailboxes() {
        let mut group = Vec::new();
        let mut left = 1;
        assert!(!read_group(b"a@example.invalid,\x01b@example.invalid", false, &mut group, &mut left));
        assert_eq!(group.len(), 1);
        assert_eq!(group[0].address, "a@example.invalid");
        assert!(!read_group(&vec![b'x'; MAX_FIELD + 1], false, &mut group, &mut left));
        assert_eq!(group.len(), 1);
    }
}
