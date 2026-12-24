//! Decode stored envelope fields for reader details and outgoing-list correspondents.
use super::{list_title, row_meta::packed_participant, Result, Statement, Store};
use crate::reader_envelope::{Envelope, Participant};
use crate::sync::{disclose_envelope, HeaderBlock};
use std::ffi::CString;

pub(super) const MAX_FIELD: usize = 16 * 1024;
const MAX_PEOPLE: usize = 128;
// The projected list columns call From "sender_list" and have no separate RFC Sender.
const COLUMNS: [&str; 6] = ["sender_list", "", "reply_to_list", "to_list", "cc_list", "bcc_list"];

impl Store {
    /// On-demand only. The caller verifies its mounted reader visit and held
    /// file. Never substitute the list envelope or the Maildir header subsets.
    pub(crate) fn stored_reader_headers(&self, folder: i64, id: i64) -> Result<Option<String>> {
        let result = {
            // Keep the catalog, selected row and bytes in one SQLite snapshot.
            let mut pin = self.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1", &[])?;
            let present = pin.next()?;
            self.check_page_version()?;
            if present && folder > 0 && id > 0 { self.selected_header_text(folder, id) } else { Ok(None) }
        };
        // A concurrent commit must not turn a stale read into a current action.
        self.check_page_version()?;
        result
    }

    fn selected_header_text(&self, folder: i64, id: i64) -> Result<Option<String>> {
        let stored = !self.is_mirror();
        let sql = if stored {
            let (_shape, origin) = self.page_shape()?;
            if origin != super::DateSource::Account || !self.has_physical_reader_headers()? { return Ok(None); }
            let mut pointer = self.prepare(c"SELECT 1 FROM pragma_table_info('messages','main')
                WHERE name='message_part_id' COLLATE NOCASE", &[])?;
            if !pointer.next()? { return Ok(None); }
            match self.thread_relation()?.1 {
                super::ThreadRelation::Physical => {
                    let mut member = self.prepare(c"SELECT 1 FROM main.threads WHERE message_id=?1 LIMIT 1", &[id])?;
                    if !member.next()? { return Ok(None); }
                }
                super::ThreadRelation::Incompatible => return Ok(None),
                super::ThreadRelation::Absent => {}
            }
            // Android's writeHeaderTo block can be empty or lack a terminating
            // blank line. It describes the stored root, not necessarily all
            // fields on the server. Reject an ambiguously shared root.
            c"SELECT p.header FROM main.messages m JOIN main.folders f ON f.id=m.folder_id
                JOIN main.message_parts p ON p.id=m.message_part_id AND p.root=p.id AND p.parent=-1
                WHERE f.visible=1 AND m.folder_id=?1 AND m.id=?2 AND m.deleted=0 AND m.empty=0
                AND typeof(m.message_part_id)='integer' AND typeof(p.header)='blob' AND length(p.header)<=65536
                AND NOT EXISTS(SELECT 1 FROM main.messages other WHERE other.message_part_id=p.id LIMIT 1 OFFSET 1)"
        } else {
            if folder != 1 || !unsafe { crate::sync::owns_selected_body_cache(self.0)? } { return Ok(None); }
            // The verified cache schema owns the active view and its local
            // override table. Never read past the prefix budget into Rust;
            // display(..., false) requires the actual header/body separator.
            c"SELECT substr(i.raw,1,65536) FROM main.imap_messages i JOIN main.remote r ON r.active=i.epoch
                LEFT JOIN main.imap_flag_overrides o ON o.id=i.id
                WHERE r.id=?1 AND i.id=?2 AND typeof(r.active)='integer' AND typeof(i.epoch)='integer'
                AND EXISTS(SELECT 1 FROM main.messages m WHERE m.folder_id=?1 AND m.id=?2 AND m.deleted=0 AND m.empty=0)
                AND i.epoch BETWEEN 1 AND 4294967295 AND typeof(i.uid)='integer' AND i.uid BETWEEN 1 AND 4294967295
                AND typeof(coalesce(o.flags,i.flags))='integer' AND coalesce(o.flags,i.flags) BETWEEN 0 AND 63
                AND (coalesce(o.flags,i.flags) & 8)=0 AND typeof(i.complete)='integer' AND i.complete=1
                AND typeof(i.raw)='blob' AND length(i.raw) BETWEEN 1 AND 1048576"
        };
        let mut row = self.prepare(sql, &[folder, id])?;
        if !row.next()? { return Ok(None); }
        let text = crate::reader_headers::display(row.bytes(0)?, stored);
        Ok(if row.next()? { None } else { text })
    }

    /// Called with the visible selected body root still pinning its SQLite snapshot.
    pub(super) fn selected_recipients(&self, folder: i64, id: i64) -> Option<crate::reader_envelope::CompactRecipients> {
        let mut out = Envelope::default();
        if self.is_mirror() {
            self.disclose_mirror_headers(folder, id, 0b11_1000, MAX_PEOPLE, &mut out).ok()?;
        } else {
            let (_pin, origin) = self.page_shape().ok()?;
            if origin != super::DateSource::Account { return None; }
            // table_info excludes generated columns. Only original physical fields
            // can attest a complete count, even on extensible account schemas.
            let mut shape = self.prepare(c"SELECT 1 FROM main.sqlite_master WHERE type='table'
                AND name='messages' COLLATE NOCASE AND lower(sql) LIKE 'create table %'
                AND (SELECT count(*) FROM pragma_table_info('messages','main')
                    WHERE name COLLATE NOCASE IN ('to_list','cc_list','bcc_list'))=3", &[]).ok()?;
            if !shape.next().ok()? { return None; }
            // Never transfer an oversized field or interpret a BLOB as text.
            let mut q = self.prepare(c"SELECT
                CASE WHEN typeof(to_list)='text' AND length(CAST(to_list AS BLOB))<=16384 THEN to_list WHEN to_list IS NOT NULL THEN x'ff' END,
                CASE WHEN typeof(cc_list)='text' AND length(CAST(cc_list AS BLOB))<=16384 THEN cc_list WHEN cc_list IS NOT NULL THEN x'ff' END,
                CASE WHEN typeof(bcc_list)='text' AND length(CAST(bcc_list AS BLOB))<=16384 THEN bcc_list WHEN bcc_list IS NOT NULL THEN x'ff' END
                FROM main.messages WHERE folder_id=?1 AND id=?2", &[folder,id]).ok()?;
            if !q.next().ok()? { return None; }
            let mut remaining = MAX_PEOPLE;
            for (column, group) in out.groups[3..].iter_mut().enumerate() {
                if !read_group(q.bytes(column as i32).ok()?, false, group, &mut remaining) { return None; }
            }
        }
        crate::reader_envelope::CompactRecipients::from_envelope(out)
    }

    pub(crate) fn reader_envelope(&self, folder: i64, id: i64) -> Result<Envelope> {
        let mut available = 0u8;
        let mut has_root_id = false;
        {
            let mut schema = self.prepare(c"PRAGMA table_info(messages)", &[])?;
            while schema.next()? {
                let name = schema.bytes(1)?;
                has_root_id |= name.eq_ignore_ascii_case(b"message_part_id");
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
        // Android reads Details from the original header block, including
        // absent roles. Use cached list columns only when that block is unavailable.
        if has_root_id && !self.is_mirror() && q.disclose_stored_headers(folder, id, &mut out)? {
            return Ok(out);
        }
        let first = if let Some(authors) = q.selected_authors(id)? {
            out.groups[0] = authors;
            1
        } else { 0 };
        let mut remaining = MAX_PEOPLE - out.groups[0].len();
        for (i, group) in out.groups.iter_mut().enumerate().skip(first) {
            let data = q.bytes(i as i32)?;
            if !data.is_empty() { out.incomplete |= !read_group(data, self.is_mirror(), group, &mut remaining); }
        }
        if self.is_mirror() {
            self.disclose_mirror_headers(folder, id, !available & 0b11_1110, remaining, &mut out)?;
        }
        Ok(out)
    }
}

impl Statement<'_> {
    fn disclose_stored_headers(&self, folder: i64, id: i64, out: &mut Envelope) -> Result<bool> {
        // Older offline profiles can contain the list columns alone. Keep those
        // details available even when the original MIME headers weren't retained.
        let mut shape = self._store.prepare(c"SELECT 1 FROM main.sqlite_master
            WHERE name='message_parts' COLLATE NOCASE AND type='table'
            AND (SELECT count(*) FROM pragma_table_info('message_parts','main')
                WHERE name COLLATE NOCASE IN ('id','root','parent','header'))=4", &[])?;
        if !shape.next()? { return Ok(false); }
        let mut root = self._store.prepare(c"SELECT CASE WHEN typeof(p.header)='blob' AND length(p.header)<=65536
                THEN p.header ELSE x'ff' END FROM main.messages m JOIN main.message_parts p ON p.id=m.message_part_id
            WHERE m.folder_id=?1 AND m.id=?2 AND p.root=p.id AND p.parent=-1 AND p.header IS NOT NULL",
            &[folder, id])?;
        if !root.next()? { return Ok(false); }
        Ok(disclose_envelope(HeaderBlock::StoredFields(root.bytes(0)?), 0b11_1111, MAX_PEOPLE, out))
    }
}

impl Store {
    pub(super) fn has_physical_reader_headers(&self) -> Result<bool> {
        let mut shape = self.prepare(c"SELECT 1 WHERE
            (SELECT count(*) FROM main.sqlite_master WHERE name COLLATE NOCASE IN ('messages','message_parts','folders')
                AND type='table' AND lower(sql) LIKE 'create table %')=3
            AND (SELECT count(*) FROM pragma_table_info('message_parts','main')
                WHERE name COLLATE NOCASE IN ('id','root','parent','header'))=4", &[])?;
        shape.next()
    }

    /// The caller pins the selected visible row and verifies the IMAP registration first.
    fn imap_header_prefix(&self, folder: i64, id: i64) -> Result<Statement<'_>> {
        self.prepare(c"SELECT substr(i.raw,1,65536) FROM main.imap_messages i
            JOIN main.remote r ON r.active=i.epoch
            WHERE r.id=?1 AND r.active>0 AND i.id=?2 AND i.complete=1
                AND typeof(i.raw)='blob' AND length(i.raw)<=1048576", &[folder,id])
    }

    /// Resolve a label only at selection, and only when the feed prefix could be clipped.
    /// No recipient, compose action or successful body decode is required to read its title.
    pub(crate) fn longer_heading(&self, folder: i64, id: i64, prefix: &str,
        source: &crate::sync::RefreshSource) -> Option<String> {
        use crate::sync::RefreshSource;
        let mut row = self.prepare(c"SELECT CASE WHEN typeof(m.subject)='text'
            AND length(CAST(m.subject AS BLOB))<=131072 THEN m.subject END
            FROM main.messages m JOIN main.folders f ON m.folder_id=f.id
            WHERE f.visible=1 AND f.id=?1 AND m.id=?2 AND m.deleted=0 AND m.empty=0
            AND m.encryption_type IS NULL", &[folder, id]).ok()?;
        if !row.next().ok()? { return None; }
        self.check_page_version().ok()?;
        let heading = match source {
            RefreshSource::LocalAccount => {
                let text = std::str::from_utf8(row.bytes(0).ok()?).ok()?;
                if text.len() > mail_backend::mime_structure::MAX_HEADERS { return None; }
                text.to_owned()
            }
            RefreshSource::Maildir(_) => self.retained_maildir_subject(folder, id)??,
            RefreshSource::Imap { .. } if folder == 1 && id > 0
                && unsafe { crate::sync::owns_imap_header_source(self.0) }.ok()? => {
                let mut wire = self.imap_header_prefix(folder, id).ok()?;
                if !wire.next().ok()? { return None; }
                let raw = mail_backend::mime_structure::Root::prefix(wire.bytes(0).ok()?)?.fields.subject?;
                crate::sync::reader_subject(raw)?
            }
            _ => return None,
        };
        // A replacement or incompatible original must not donate an unrelated suffix.
        if heading.len() <= prefix.len() || !heading.starts_with(prefix) { return None; }
        if let std::borrow::Cow::Owned(inline) = super::row_meta::single_line_subject(&heading) {
            Some(inline)
        } else { Some(heading) }
    }

    fn disclose_mirror_headers(&self, folder: i64, id: i64, missing: u8, remaining: usize,
        out: &mut Envelope) -> Result<()> {
        // The selected visible row remains at SQLITE_ROW, pinning its revision, active epoch,
        // registration and physical payload table during this read-only disclosure.
        if folder != 1 || id <= 0 { return Ok(()); }
        if !unsafe { crate::sync::owns_imap_header_source(self.0)? } {
            let wanted = missing & 0b11_1000;
            if wanted == 0 || !unsafe { crate::sync::owns_maildir_recipient_cache(self.0)? } {
                return Ok(());
            }
            let mut q = self.prepare(c"SELECT recipient_headers FROM main.maildir_bodies
                WHERE id=?1 AND typeof(recipient_headers)='blob'
                AND length(recipient_headers) BETWEEN 1 AND 65536", &[id])?;
            if q.next()? {
                // This projection only attests To/Cc/Bcc. A missing Date or
                // Reply-To in it says nothing about the original message.
                let mut projected = Envelope::default();
                if disclose_envelope(HeaderBlock::MessagePrefix(q.bytes(0)?), wanted, remaining, &mut projected)
                    && !projected.incomplete {
                    for (role, group) in projected.groups.into_iter().enumerate().skip(3) {
                        if wanted & (1 << role) != 0 { out.groups[role] = group; }
                    }
                } else { out.incomplete = true; }
            }
            return Ok(());
        }
        let mut wire = self.imap_header_prefix(folder, id)?;
        if wire.next()? {
            disclose_envelope(HeaderBlock::MessagePrefix(wire.bytes(0)?), missing, remaining, out);
        }
        Ok(())
    }
}

/// Only a complete packed To group may replace From in an outgoing folder's row.
pub(super) fn inbox_recipients(data: &[u8]) -> Option<Box<[Participant]>> {
    if data.is_empty() { return Some(Box::default()); }
    let mut people = Vec::new();
    let mut remaining = MAX_PEOPLE;
    if !read_group(data, false, &mut people, &mut remaining) || people.is_empty() { return None; }
    Some(people.into_boxed_slice())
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
    for pair in mail_backend::message_domain::packed_address::records(data) {
        if *remaining == 0 { return false; }
        if pair.is_empty() { complete = false; continue; }
        let (name, address) = packed_participant(pair);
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
    fn show_headers_uses_only_the_unambiguous_visible_physical_root() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD flags TEXT;
            UPDATE messages SET flags='X_DOWNLOADED_PARTIAL' WHERE id=10;
            UPDATE message_parts SET header=CAST('X-Local: yes' || char(13,10) AS BLOB) WHERE id=20;
            INSERT INTO message_parts(id,root,parent,header) VALUES
                (21,20,20,CAST('X-Child: secret' AS BLOB)), (22,22,-1,x''),
                (23,23,-1,'X-Text: unsupported'), (24,24,-1,zeroblob(65537)),
                (25,25,-1,CAST('X-Shared: no' AS BLOB)), (26,26,-1,x'');
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id) VALUES
                (12,1,'child',0,0,1,21),(13,1,'empty headers',0,0,1,22),
                (14,1,'text',0,0,1,23),(15,1,'over limit',0,0,1,24),
                (16,1,'shared',0,0,1,25),(17,2,'other owner',0,0,1,25),
                (18,1,'empty placeholder',0,1,1,26),(19,1,'not in threads',0,0,1,27);
            INSERT INTO message_parts(id,root,parent,header) VALUES(27,27,-1,x'');
            CREATE TABLE threads(id INTEGER PRIMARY KEY,message_id INTEGER);
            INSERT INTO threads(message_id) SELECT id FROM messages WHERE id<>19");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        assert_eq!(store.stored_reader_headers(1,10).unwrap().as_deref(), Some("X-Local: yes"));
        assert_eq!(store.stored_reader_headers(1,13).unwrap().as_deref(), Some(""));
        for (folder,id) in [(2,10),(1,12),(1,14),(1,15),(1,16),(2,17),(1,18),(1,19)] {
            assert_eq!(store.stored_reader_headers(folder,id).unwrap(), None);
        }
        f.exec(c"UPDATE folders SET visible=0 WHERE id=1");
        assert!(store.stored_reader_headers(1,10).is_err());
        let store = Store::open(&f.path()).unwrap();
        store.message_page(2, crate::store::PageRequest::Newest).unwrap();
        assert_eq!(store.stored_reader_headers(1,10).unwrap(), None);
    }

    #[test]
    fn show_headers_requires_a_complete_active_imap_original_with_a_bounded_separator() {
        let f = Fixture::new();
        crate::sync::configure_imap(&f.path(), "fixture.invalid", 993, "reader", "INBOX").unwrap();
        f.exec(c"UPDATE remote SET active=7,epoch=7,through_uid=6;
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html) VALUES
              (10,7,1,0,'complete',CAST('X-Root: yes'||char(13,10,13,10)||'X-Body: no' AS BLOB),1,0),
              (11,6,1,0,'old',CAST('X-Old: no'||char(10,10) AS BLOB),1,0),
              (12,7,2,0,'partial',CAST('X-Partial: no'||char(10,10) AS BLOB),0,0),
              (13,7,3,0,'not terminated',CAST('X-Cut: no'||char(13,10) AS BLOB),1,0),
              (14,7,4,0,'late separator',CAST('X-Long: '||printf('%065536d',0)||char(10,10) AS BLOB),1,0),
              (15,7,5,0,'deleted',CAST('X-Deleted: no'||char(10,10) AS BLOB),1,0),
              (16,7,6,0,'empty headers',CAST(char(13,10)||'X-Body: still no' AS BLOB),1,0);
            INSERT INTO imap_flag_overrides VALUES(15,8);
            INSERT INTO imap_dates SELECT id,NULL FROM imap_messages");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        assert_eq!(store.stored_reader_headers(1,10).unwrap().as_deref(), Some("X-Root: yes"));
        assert_eq!(store.stored_reader_headers(1,16).unwrap().as_deref(), Some(""));
        for (folder,id) in [(2,10),(1,11),(1,12),(1,13),(1,14),(1,15)] {
            assert_eq!(store.stored_reader_headers(folder,id).unwrap(), None);
        }
    }

    #[test]
    fn offline_details_use_the_selected_android_root_before_list_projections() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN to_list TEXT;
            UPDATE messages SET to_list='packed@example.invalid' WHERE id=10;
            UPDATE message_parts SET header=CAST(replace('From: Author <author@example.invalid>
Sender: Agent <agent@example.invalid>, second@example.invalid
Reply-To: Replies <replies@example.invalid>
Reply-To: later@example.invalid
To: other@example.invalid
Cc: one@example.invalid,
 two@example.invalid
Bcc: blind@example.invalid
',char(10),char(13,10)) AS BLOB) WHERE id=20;
            INSERT INTO message_parts(id,root,parent,header) VALUES(42,20,20,CAST('Sender: child@example.invalid
' AS BLOB))");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let details = store.reader_envelope(1, 10).unwrap();
        assert!(!details.incomplete);
        let addresses = details.groups.each_ref().map(|g| g.iter().map(|p| p.address.as_str()).collect::<Vec<_>>());
        assert_eq!(addresses, [vec!["author@example.invalid"], vec!["agent@example.invalid"],
            vec!["replies@example.invalid"], vec!["other@example.invalid"],
            vec!["one@example.invalid", "two@example.invalid"], vec!["blind@example.invalid"]]);
        assert_eq!(details.groups[0][0].name, "Author");
        assert_eq!(details.groups[1][0].name, "Agent");
        assert!(store.reader_envelope(2, 10).is_err());
        f.exec(c"UPDATE messages SET message_part_id=42 WHERE id=10");
        assert!(store.reader_envelope(1, 10).is_err());
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let child = store.reader_envelope(1, 10).unwrap();
        assert!(child.groups[1].is_empty());
        assert_eq!(child.groups[3][0].address, "packed@example.invalid");
    }

    #[test]
    fn empty_missing_and_invalid_original_recipients_do_not_resurrect_cached_addresses() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN cc_list TEXT;
            ALTER TABLE messages ADD COLUMN bcc_list TEXT;
            UPDATE messages SET cc_list='cc@example.invalid',bcc_list='old@example.invalid' WHERE id=10;
            UPDATE message_parts SET header=CAST('Bcc: '||char(13,10) AS BLOB) WHERE id=20");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let details = store.reader_envelope(1, 10).unwrap();
        assert!(!details.incomplete);
        assert!(details.groups[4].is_empty() && details.groups[5].is_empty());
        f.exec(c"UPDATE message_parts SET header=CAST('Bcc: bad <' || char(13,10) AS BLOB) WHERE id=20");
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let malformed = store.reader_envelope(1, 10).unwrap();
        assert!(malformed.incomplete && malformed.groups[5].is_empty());
        assert!(malformed.groups[4].is_empty());
    }

    #[test]
    fn details_date_uses_the_first_original_field_even_when_the_inbox_timestamp_differs() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('Date: Fri, 21 Nov 1997 09:55:06 -0600' || char(13,10) ||
            'Date: Wed, 31 Dec 1969 19:00 EST' || char(13,10) AS BLOB) WHERE id=20");
        let store = Store::open(&f.path()).unwrap();
        let read = || {
            store.message_page(1, crate::store::PageRequest::Newest).unwrap();
            store.reader_envelope(1, 10).unwrap()
        };
        let original = read();
        assert_eq!(original.details_date(|ms| Some(ms.to_string())).as_deref(), Some("880127706000"));
        assert_eq!(original.details_date(|_| None).as_deref(), Some("Fri, 21 Nov 1997 09:55:06 -0600"));
        f.exec(c"UPDATE message_parts SET header=CAST('Date: not a date' || char(13,10) AS BLOB) WHERE id=20");
        assert_eq!(read().details_date(|_| panic!("invalid Date was parsed")).as_deref(), Some("not a date"));
        f.exec(c"UPDATE message_parts SET header=CAST('Subject: No original date' || char(13,10) AS BLOB) WHERE id=20");
        assert_eq!(read().details_date(|_| None).as_deref(), Some("—"));
        f.exec(c"UPDATE message_parts SET header=NULL WHERE id=20");
        assert_eq!(read().details_date(|_| None), None);
    }

    #[test]
    fn offline_header_failure_preserves_packed_details_and_older_schemas() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
            UPDATE messages SET sender_list='packed@example.invalid' WHERE id=10");
        let store = Store::open(&f.path()).unwrap();
        for sql in [
            c"UPDATE message_parts SET header=zeroblob(65537)",
            c"UPDATE message_parts SET header='Sender: wrong-type@example.invalid'",
            c"UPDATE message_parts SET header=CAST('Sender: truncated@example.invalid' AS BLOB)",
        ] {
            f.exec(sql);
            store.message_page(1, crate::store::PageRequest::Newest).unwrap();
            let details = store.reader_envelope(1, 10).unwrap();
            assert!(details.incomplete && details.groups[1].is_empty());
            assert_eq!(details.groups[0][0].address, "packed@example.invalid");
        }
        f.exec(c"ALTER TABLE message_parts RENAME TO old_parts");
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let details = store.reader_envelope(1, 10).unwrap();
        assert!(!details.incomplete && details.groups[1].is_empty());
        assert_eq!(details.groups[0][0].address, "packed@example.invalid");
    }

    #[cfg(unix)]
    #[test]
    fn details_from_an_old_window_cannot_follow_a_replaced_offline_profile() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('Sender: original@example.invalid
' AS BLOB)");
        let mut app = crate::App::open(&f.path());
        app.select_message(10);
        let drawn = app.reader_header_key().unwrap();
        assert_eq!(app.reader_details(drawn).unwrap().groups[1][0].address, "original@example.invalid");
        std::fs::rename(f.path(), f.path().with_extension("old")).unwrap();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('Sender: replacement@example.invalid
' AS BLOB)");
        assert!(app.reader_details(drawn).is_err());
        app.reload();
        app.select_message(10);
        assert!(app.reader_details(drawn).is_err());
        assert_eq!(app.reader_details(app.reader_header_key().unwrap()).unwrap().groups[1][0].address,
            "replacement@example.invalid");
    }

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
        #[cfg(feature = "legacy-ui")]
        {
            let (name, mailbox) = page.rows[0].2.reader_sender("De");
            assert_eq!((name.as_ref(), mailbox.as_ref()), ("Author", "author@example.invalid"));
        }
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

    #[cfg(feature = "legacy-ui")]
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
        #[cfg(feature = "legacy-ui")]
        {
            let (name, mailbox) = page.rows[0].2.reader_sender("De");
            assert_eq!((name.as_ref(), mailbox.as_ref()), (DISPLAY, ""));
        }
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
    fn discloses_only_the_published_complete_imap_rows_original_recipients() {
        let f = Fixture::new();
        crate::sync::configure_imap(&f.path(), "fixture.invalid", 993, "reader", "INBOX").unwrap();
        f.exec(c"UPDATE remote SET active=7,epoch=7,through_uid=8;
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,sender,raw,complete,html)
            VALUES(10,7,1,0,'Selected','Source authors:;',CAST('From: Source authors:;
Date: Fri, 21 Nov 1997
 09:55:06 -0600
Date: ignored repeated field
Sender: Agent <agent@example.invalid>
Reply-To: Replies <reply@example.invalid>
To: One <one@example.invalid>, Two <two@example.invalid>
Cc: copy@example.invalid
Bcc: blind@example.invalid

To: body-only@example.invalid' AS BLOB),1,0);
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,sender,raw,complete,html)
            SELECT 11,7,2,0,'Typed','Typed From <from@example.invalid>',
                CAST(replace(CAST(raw AS TEXT),'Source authors:;','Typed From <from@example.invalid>') AS BLOB),1,0
                FROM imap_messages WHERE id=10;
            INSERT INTO mail_authors VALUES(11,0,'from@example.invalid','Typed From');
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html)
            SELECT 12,7,3,0,'Header only',raw,0,0 FROM imap_messages WHERE id=10 UNION ALL
            SELECT 13,7,4,0,'Wrong storage type',CAST(raw AS TEXT),1,0 FROM imap_messages WHERE id=10 UNION ALL
            SELECT 14,6,1,0,'Retired epoch',raw,1,0 FROM imap_messages WHERE id=10 UNION ALL
            SELECT 15,7,5,8,'Deleted',raw,1,0 FROM imap_messages WHERE id=10 UNION ALL
            SELECT 16,7,6,0,'Oversized header',CAST('To: forged@example.invalid'||char(10)||
                'X-Pad: '||printf('%065536d',0)||char(10,10) AS BLOB),1,0 UNION ALL
            SELECT 17,7,7,0,'Beyond complete-message limit',CAST('To: forged@example.invalid'||char(10,10)||
                zeroblob(1048576) AS BLOB),1,0;
            WITH RECURSIVE n(x) AS (VALUES(0) UNION ALL SELECT x+1 FROM n WHERE x<31),
                lists(authors,full_group,last_group) AS (SELECT group_concat('author'||x||'@example.invalid'),
                    group_concat(x||'@example.invalid'),group_concat(CASE WHEN x<31 THEN x||'@example.invalid' END) FROM n)
            INSERT INTO imap_messages(id,epoch,uid,flags,subject,raw,complete,html)
                SELECT 18,7,8,0,'Large envelope',CAST('From: '||authors||char(10)||'Sender: agent@example.invalid'||char(10)||
                    'Reply-To: '||full_group||char(10)||'To: '||full_group||char(10)||
                    'Cc: '||full_group||char(10)||'Bcc: '||last_group||char(10,10) AS BLOB),1,0 FROM lists;
            WITH RECURSIVE n(x) AS (VALUES(0) UNION ALL SELECT x+1 FROM n WHERE x<31)
                INSERT INTO mail_authors SELECT 18,x,'author'||x||'@example.invalid',NULL FROM n;
            INSERT INTO imap_dates SELECT id,NULL FROM imap_messages;");
        let store = Store::open(&f.path()).unwrap();
        store.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let envelope = store.reader_envelope(1, 10).unwrap();
        assert!(envelope.incomplete);
        assert_eq!(envelope.groups[0][0].name, "Source authors:;");
        assert!(envelope.groups[0][0].address.is_empty());
        let typed = store.reader_envelope(1, 11).unwrap();
        assert!(!typed.incomplete);
        assert_eq!(typed.details_date(|ms| Some(ms.to_string())).as_deref(), Some("880127706000"));
        assert_eq!(typed.groups[0][0].address, "from@example.invalid");
        assert_eq!(typed.groups[1..], envelope.groups[1..]);
        let addresses = |i: usize| typed.groups[i].iter().map(|p| p.address.as_str()).collect::<Vec<_>>();
        assert_eq!(addresses(1), ["agent@example.invalid"]);
        assert_eq!(addresses(2), ["reply@example.invalid"]);
        assert_eq!(addresses(3), ["one@example.invalid","two@example.invalid"]);
        assert_eq!(addresses(4), ["copy@example.invalid"]);
        assert_eq!(addresses(5), ["blind@example.invalid"]);
        for id in [12,13,16,17] {
            let e = store.reader_envelope(1, id).unwrap();
            assert!(e.groups.iter().all(Vec::is_empty));
            assert_eq!(e.incomplete, id == 16);
            assert_eq!(e.date_header, None);
        }
        let limited = store.reader_envelope(1, 18).unwrap();
        assert!(limited.incomplete);
        assert_eq!(limited.groups.each_ref().map(Vec::len), [32,1,32,32,0,31]);
        assert_eq!(limited.date_header.as_deref(), Some(""));
        assert!(store.reader_envelope(1, 14).is_err());
        assert!(store.reader_envelope(1, 15).is_err());
        assert!(store.reader_envelope(2, 10).is_err());
        f.exec(c"UPDATE imap_messages SET raw=CAST('To: changed@example.invalid'||char(10,10) AS BLOB) WHERE id=11");
        assert!(store.reader_envelope(1, 11).is_err());
        // Keep the same active folder, IDs, projected views and payload, but replace the registration.
        f.exec(c"PRAGMA legacy_alter_table=ON; ALTER TABLE remote RENAME TO saved_registration;
            CREATE VIEW remote AS SELECT * FROM saved_registration");
        let next = Store::open(&f.path()).unwrap();
        next.message_page(1, crate::store::PageRequest::Newest).unwrap();
        let unverified = next.reader_envelope(1, 11).unwrap();
        assert_eq!(unverified.groups[0][0].address, "from@example.invalid");
        assert!(unverified.groups[1..].iter().all(Vec::is_empty));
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
