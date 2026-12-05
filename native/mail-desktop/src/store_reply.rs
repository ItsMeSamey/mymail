//! Look up the selected inbound row only on command disclosure or activation.
use super::{Result, Store};

impl Store {
    /// Only quote the text the user actually saw. A retained worker can outlive
    /// a replaced profile path with a matching row id, sender, and subject.
    pub(crate) fn confirms_quote(&self, folder: i64, id: i64, displayed: &str) -> bool {
        self.check_page_version().is_ok()
            && self.read_scene(folder, id).is_ok_and(|doc| doc.text == displayed)
            && self.check_page_version().is_ok()
    }

    pub(crate) fn direct_reply(&self, folder: i64, id: i64, published: bool) -> Result<Option<(String, String)>> {
        let mut row = self.prepare(c"SELECT m.subject FROM main.messages m JOIN main.folders f
            ON f.id=m.folder_id WHERE f.id=?1 AND m.id=?2 AND f.visible=1 AND lower(f.type)='inbox'
            AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL
            AND (m.subject IS NULL OR (typeof(m.subject)='text' AND length(CAST(m.subject AS BLOB))<=4096))",
            &[folder, id])?;
        if !row.next()? { return Ok(None); }
        // Keep this row at SQLITE_ROW: scope, authority, headers, and revision
        // must all describe the same publication even if sync runs concurrently.
        if published { self.check_page_version()?; }
        let mirror = self.is_mirror();
        let sql = if mirror {
            if !unsafe { crate::sync::owns_reply_raw(self.0)? } { return Ok(None); }
            c"SELECT substr(i.raw,1,65536) FROM main.imap_messages i JOIN main.remote r
                ON r.active=i.epoch WHERE r.id=1 AND i.id=?1 AND i.complete=1 AND typeof(i.raw)='blob'"
        } else {
            c"SELECT p.header FROM main.messages m JOIN main.message_parts p ON p.id=m.message_part_id
                WHERE m.id=?1 AND p.root=p.id AND p.parent=-1 AND typeof(p.header)='blob'
                AND length(p.header) BETWEEN 1 AND 65536"
        };
        let mut source = self.prepare(sql, &[id])?;
        if !source.next()? { return Ok(None); }
        let Some(to) = crate::sync::direct_reply(source.bytes(0)?, mirror) else { return Ok(None); };
        let subject = row.string(0)?;
        if subject.chars().any(|c| c.is_control() || matches!(c,'\u{2028}'|'\u{2029}')) { return Ok(None); }
        Ok(Some((to, subject)))
    }
}
