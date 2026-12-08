//! Look up the selected inbound row only on command disclosure or activation.
use super::{Result, Store};
use crate::reply::{Attribution, Source};

impl Store {
    /// Only quote the text the user actually saw. A retained worker can outlive
    /// a replaced profile path with a matching row id, sender, and subject.
    pub(crate) fn confirmed_reply_text<'a>(&self, folder: i64, id: i64, displayed: &'a str) -> Option<&'a str> {
        use crate::store::ReaderKind;
        self.check_page_version().ok()?;
        let kind = self.read_body(folder, id, |part| {
            let kind = part.kind;
            Ok((crate::reader::project(part)?.text == displayed).then_some(kind))
        }).ok()??;
        // Validate the complete projection, including any signature that won't
        // appear in the draft. A changed suffix must not authorize a stale row.
        self.check_page_version().ok()?;
        Some(match kind {
            ReaderKind::Plain | ReaderKind::Flowed { .. } => mail_backend::compose_quote::plain_reply_text(displayed),
            ReaderKind::Html => displayed,
        })
    }

    pub(crate) fn direct_reply(&self, folder: i64, id: i64, published: bool) -> Result<Option<Source>> {
        Ok(self.reply_evidence(folder, id, published, false)?.map(|(route, _)| route))
    }

    pub(crate) fn reply_evidence(&self, folder: i64, id: i64, published: bool, quote: bool)
        -> Result<Option<(Source, Option<Attribution>)>> {
        // A filed message still has its original routing headers. Use the role
        // published by this mailbox, not the folder's (possibly translated) name.
        // Outgoing roles need identity-aware routing; never treat those as incoming.
        let (_schema, mut row) = self.prepare_folder_query(
            "SELECT m.subject FROM main.messages m JOIN classified f
            ON f.id=m.folder_id WHERE f.id=?1 AND m.id=?2
            AND f.role IN ('inbox','regular','archive','spam','trash')
            AND m.deleted=0 AND m.empty=0 AND m.encryption_type IS NULL
            AND (m.subject IS NULL OR (typeof(m.subject)='text' AND length(CAST(m.subject AS BLOB))<=4096))",
            &[folder, id])?;
        if !row.next()? { return Ok(None); }
        // Keep this row at SQLITE_ROW: scope, authority, headers, and revision
        // must all describe the same publication even if sync runs concurrently.
        if published { self.check_page_version()?; }
        use crate::sync::MirrorReply;
        let source_kind = if self.is_mirror() {
            // SAFETY: row still pins our own live Store at SQLITE_ROW.
            let Some(kind) = (unsafe { crate::sync::mirror_reply(self.0)? }) else { return Ok(None); };
            Some(kind)
        } else { None };
        let sql = match source_kind {
            Some(MirrorReply::IngestedMaildir { version:11 }) => c"SELECT address,thread,CASE typeof(sent_ms) WHEN 'integer' THEN sent_ms END
                FROM main.maildir_reply WHERE id=?1 AND typeof(address)='text' AND length(CAST(address AS BLOB)) BETWEEN 1 AND 8192
                AND (thread IS NULL OR (typeof(thread)='text' AND length(CAST(thread AS BLOB)) BETWEEN 1 AND 65536))",
            Some(MirrorReply::IngestedMaildir { version:8..=10 }) => c"SELECT address,thread FROM main.maildir_reply
                WHERE id=?1 AND typeof(address)='text' AND length(CAST(address AS BLOB)) BETWEEN 1 AND 8192
                AND (thread IS NULL OR (typeof(thread)='text' AND length(CAST(thread AS BLOB)) BETWEEN 1 AND 65536))",
            Some(MirrorReply::IngestedMaildir { .. }) => c"SELECT address FROM main.maildir_reply
                WHERE id=?1 AND typeof(address)='text' AND length(CAST(address AS BLOB)) BETWEEN 1 AND 8192",
            Some(MirrorReply::OriginalImap) => c"SELECT substr(i.raw,1,65536) FROM main.imap_messages i
                JOIN main.remote r ON r.active=i.epoch WHERE r.id=1 AND i.id=?1 AND i.complete=1 AND typeof(i.raw)='blob'",
            None => c"SELECT p.header FROM main.messages m JOIN main.message_parts p ON p.id=m.message_part_id
                WHERE m.id=?1 AND p.root=p.id AND p.parent=-1 AND typeof(p.header)='blob'
                AND length(p.header) BETWEEN 1 AND 65536",
        };
        let mut source = self.prepare(sql, &[id])?;
        if !source.next()? { return Ok(None); }
        let bytes = source.bytes(0)?;
        let target = match source_kind {
            Some(MirrorReply::IngestedMaildir { version }) => {
                let Some(to) = crate::sync::cached_reply(bytes) else { return Ok(None); };
                // An unchanged older publication has an address only. Do not consult a later file.
                let saved = if version >= 8 { source.bytes(1)? } else { &[] };
                let parent = if !saved.is_empty() {
                    let Ok(chain) = std::str::from_utf8(saved) else { return Ok(None); };
                    let Some(target) = mail_backend::draft::ReplyTarget::from_ingested_chain(chain)
                        else { return Ok(None); };
                    Some(target)
                } else { None };
                Some((to, parent))
            }
            Some(MirrorReply::OriginalImap) => crate::sync::draft_reply(bytes, true),
            None => crate::sync::draft_reply(bytes, false),
        };
        let Some((recipient, parent)) = target else { return Ok(None); };
        let subject = row.string(0)?;
        if subject.chars().any(|c| c.is_control() || matches!(c,'\u{2028}'|'\u{2029}')) { return Ok(None); }
        // Attribution is optional, unlike routing. Keep the original row, source and
        // active IMAP epoch pinned while selecting the matching authors on activation.
        let attribution = if quote {
            let sent_ms = if matches!(source_kind, Some(MirrorReply::IngestedMaildir { version:11 })) {
                unsafe { (super::sqlite3_column_type(source.raw, 2) == 1).then(|| super::sqlite3_column_int64(source.raw, 2)) }
            } else { None };
            self.quote_origin(&row, folder, id, source_kind, bytes, sent_ms).ok().flatten()
        } else { None };
        Ok(Some((Source { recipient, subject, parent }, attribution)))
    }

    fn quote_origin(&self, row: &super::Statement<'_>, folder: i64, id: i64, kind: Option<crate::sync::MirrorReply>, bytes: &[u8], sent_ms: Option<i64>)
        -> Result<Option<Attribution>> {
        use crate::sync::{HeaderBlock, MirrorReply, original_reply_people};
        let people = match kind {
            Some(MirrorReply::IngestedMaildir { .. }) => row.selected_authors(id)?.map(|authors| (authors, sent_ms)),
            Some(MirrorReply::OriginalImap) if unsafe { crate::sync::owns_imap_header_source(self.0)? } =>
                original_reply_people(HeaderBlock::MessagePrefix(bytes)),
            Some(MirrorReply::OriginalImap) => None,
            None => {
                // LocalMessage.populateFromGetMessageCursor sets From to the first packed
                // author only. A malformed nonempty tuple cannot promote another author.
                if self.2 & 1 != 0 {
                    let mut q = self.prepare(c"SELECT CASE WHEN sender_list IS NULL THEN ''
                        WHEN typeof(sender_list)='text' AND length(CAST(sender_list AS BLOB))<=?3 THEN sender_list
                        ELSE x'ff' END FROM main.messages WHERE folder_id=?1 AND id=?2", &[folder,id,super::store_headers::MAX_FIELD as i64])?;
                    if !q.next()? { return Ok(None); }
                    let packed = q.bytes(0)?;
                    if !packed.is_empty() {
                        return Ok(super::row_meta::typed_first_packed(packed).map(|p| Attribution { authors: p.quote_address(), sent_ms: None }));
                    }
                }
                original_reply_people(HeaderBlock::StoredFields(bytes))
            }
        };
        Ok(people.and_then(|(people, sent_ms)| {
            let mut people = people.into_iter();
            let mut authors = people.next()?.quote_address();
            for author in people { authors.push_str(", "); authors.push_str(&author.quote_address()); }
            Some(Attribution { authors, sent_ms })
        }))
    }
}
