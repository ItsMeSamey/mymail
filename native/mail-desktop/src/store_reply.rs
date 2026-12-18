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
            AND (m.subject IS NULL OR (typeof(m.subject)='text' AND length(CAST(m.subject AS BLOB))<=?3))",
            &[folder, id, super::SUBJECT_SQL_PREFILTER])?;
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
            Some(MirrorReply::IngestedMaildir { version:14 }) => c"SELECT address,thread,CASE typeof(sent_ms) WHEN 'integer' THEN sent_ms END,coalesce(recipient_count,1)
                FROM main.maildir_reply WHERE id=?1 AND typeof(address)='text' AND length(CAST(address AS BLOB)) BETWEEN 1 AND 8192
                AND (recipient_count IS NULL OR (typeof(recipient_count)='integer' AND recipient_count>=2))
                AND (thread IS NULL OR (typeof(thread)='text' AND length(CAST(thread AS BLOB)) BETWEEN 1 AND 65536))",
            Some(MirrorReply::IngestedMaildir { version:11..=13 }) => c"SELECT address,thread,CASE typeof(sent_ms) WHEN 'integer' THEN sent_ms END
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
                let count = if version == 14 { unsafe { super::sqlite3_column_int64(source.raw, 3) } } else { 1 };
                let Some(to) = crate::sync::cached_recipients(bytes, count) else { return Ok(None); };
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
        let Some(indexed) = row.compose_subject()? else { return Ok(None); };
        // An imported row is a bounded Inbox label, not necessarily the
        // original editable subject. Both sources below belong to this pinned row.
        let original_imap = matches!(source_kind, Some(MirrorReply::OriginalImap))
            && unsafe { crate::sync::owns_imap_header_source(self.0) }.unwrap_or(false);
        let original_subject = if original_imap {
            mail_backend::mime_structure::Root::prefix(bytes).and_then(|root| match root.fields.subject {
                Some(raw) => crate::sync::forward_subject(raw).map(Some),
                None => Some(None), // A complete header with no Subject, not a truncated prefix.
            })
        } else if matches!(source_kind, Some(MirrorReply::IngestedMaildir { version: 13..=14 })) {
            self.retained_maildir_subject(folder, id)
        } else { None };
        // An unsupported or damaged wire field is not newly authorized: keep
        // the prior, independently admitted local route and index behavior.
        let subject = match original_subject {
            Some(wire) => wire,
            None if unsafe { super::sqlite3_column_type(row.raw, 0) } == 5
                && self.page_shape()?.1 != super::DateSource::Account => None,
            None => Some(indexed),
        };
        // Attribution is optional, unlike routing. Keep the original row, source and
        // active IMAP epoch pinned while selecting the matching authors on activation.
        let attribution = if quote {
            let sent_ms = if matches!(source_kind, Some(MirrorReply::IngestedMaildir { version:11..=14 })) {
                unsafe { (super::sqlite3_column_type(source.raw, 2) == 1).then(|| super::sqlite3_column_int64(source.raw, 2)) }
            } else { None };
            self.quote_origin(&row, folder, id, source_kind, bytes, sent_ms, original_imap).ok().flatten()
        } else { None };
        Ok(Some((Source { recipient, subject, parent }, attribution)))
    }

    fn quote_origin(&self, row: &super::Statement<'_>, folder: i64, id: i64, kind: Option<crate::sync::MirrorReply>, bytes: &[u8], sent_ms: Option<i64>, original_imap: bool)
        -> Result<Option<Attribution>> {
        use crate::sync::{HeaderBlock, MirrorReply, original_reply_people};
        let people = match kind {
            Some(MirrorReply::IngestedMaildir { .. }) => row.selected_authors(id)?.map(|authors| (authors, sent_ms)),
            Some(MirrorReply::OriginalImap) if original_imap =>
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
            for author in people { authors.push_str(", "); author.append_quote_address(&mut authors); }
            Some(Attribution { authors, sent_ms })
        }))
    }
}

pub(crate) struct QuoteHeaders {
    pub(crate) from_to_cc: [Vec<crate::reader_envelope::Participant>; 3],
    pub(crate) sent_ms: Option<i64>,
    pub(crate) subject: Option<String>,
}

impl Store {
    pub(crate) fn header_quote_fields(&self, folder: i64, id: i64, envelope: crate::reader_envelope::Envelope, subject: Option<String>)
        -> Result<Option<QuoteHeaders>> {
        use crate::sync::MirrorReply;
        let (_pin, origin) = self.page_shape()?;
        let physical = origin == super::DateSource::Account;
        // The caller supplies the subject from the revalidated Reply offer, not
        // a second projection of the Inbox label. Keep this row pinned for the
        // remaining envelope fields and reject any intervening publication.
        let mut row = self.prepare(c"SELECT CASE WHEN ?3=0 THEN NULL WHEN date IS NULL THEN 0 ELSE mail_cursor_long(date) END
            FROM main.messages WHERE folder_id=?1 AND id=?2 AND empty=0 AND deleted=0", &[folder,id,i64::from(physical)])?;
        if !row.next()? { return Ok(None); }
        self.check_page_version()?;
        let [from,_,_,to,cc,_] = envelope.groups;
        // Details marks incomplete disclosure globally. Never quote a partial address group.
        let mut groups = if envelope.incomplete { Default::default() } else { [from,to,cc] };
        let sent_ms = if self.is_mirror() {
            match unsafe { crate::sync::mirror_reply(self.0)? } {
                Some(MirrorReply::IngestedMaildir { version:11..=14 }) => {
                    let mut stored=self.prepare(c"SELECT sent_ms FROM main.maildir_reply WHERE id=?1 AND typeof(sent_ms)='integer'", &[id])?;
                    stored.next()?.then(||unsafe { super::sqlite3_column_int64(stored.raw,0) })
                }
                Some(MirrorReply::IngestedMaildir { .. }) => None,
                Some(MirrorReply::OriginalImap) => envelope.date_header.as_deref().and_then(|s| crate::sync::date_header_millis(s.as_bytes())),
                None => return Ok(None),
            }
        } else if !physical {
            // Direct Reply already verified the selected root header and displayed body.
            // A compatible export need not own Android's packed columns or sent-date projection.
            // Some("") means the original block was available but had no Date field;
            // None means the envelope could contain fallback list columns instead.
            if let Some(header) = envelope.date_header.as_deref().filter(|_| !envelope.incomplete) {
                crate::sync::date_header_millis(header.as_bytes())
            } else {
                groups = Default::default();
                None
            }
        } else {
            // LocalMessage uses the first stored From and the original packed To/Cc lists.
            // Stripped exports may only have complete original MIME headers available.
            let Some(packed) = self.packed_quote_groups(folder,id)? else { return Ok(None); };
            for (group, source) in groups.iter_mut().zip(packed) {
                match source {
                    PackedGroup::Missing => (),
                    PackedGroup::Invalid => group.clear(),
                    PackedGroup::Addresses(people) => *group = people,
                }
            }
            (unsafe { super::sqlite3_column_type(row.raw,0) } == 1).then(||unsafe { super::sqlite3_column_int64(row.raw,0) })
        };
        Ok(Some(QuoteHeaders {from_to_cc:groups,sent_ms,subject}))
    }

    /// Distinguish an absent column from a present empty or unusable field.
    pub(super) fn packed_quote_groups(&self, folder: i64, id: i64) -> Result<Option<[PackedGroup; 3]>> {
        let mut shape=self.prepare(c"SELECT max(name='sender_list' COLLATE NOCASE),max(name='to_list' COLLATE NOCASE),
            max(name='cc_list' COLLATE NOCASE) FROM pragma_table_info('messages','main')", &[])?;
        if !shape.next()? { return Ok(None); }
        let mut sql = String::from("SELECT ");
        for (i, col) in ["sender_list","to_list","cc_list"].iter().enumerate() {
            if i != 0 { sql.push(','); }
            if unsafe { super::sqlite3_column_int64(shape.raw,i as i32) } == 1 {
                use std::fmt::Write;
                write!(sql, "CASE WHEN {col} IS NULL THEN '' WHEN typeof({col})='text'
                    AND length(CAST({col} AS BLOB))<={} THEN {col} ELSE x'ff' END", super::store_headers::MAX_FIELD).unwrap();
            } else { sql.push_str("NULL"); }
        }
        sql.push_str(" FROM main.messages WHERE folder_id=?1 AND id=?2");
        let sql = std::ffi::CString::new(sql).expect("static column names");
        let mut packed=self.prepare(&sql,&[folder,id])?;
        if !packed.next()? { return Ok(None); }
        let mut result = [PackedGroup::Missing, PackedGroup::Missing, PackedGroup::Missing];
        for (i, group) in result.iter_mut().enumerate() {
            if unsafe { super::sqlite3_column_type(packed.raw,i as i32) } != 5 {
                *group = match quote_packed(packed.bytes(i as i32)?, i == 0) {
                    Some(people) => PackedGroup::Addresses(people),
                    None => PackedGroup::Invalid,
                };
            }
        }
        Ok(Some(result))
    }
}

pub(super) enum PackedGroup {
    Missing,
    Invalid,
    Addresses(Vec<crate::reader_envelope::Participant>),
}

fn quote_packed(data: &[u8], first_only: bool) -> Option<Vec<crate::reader_envelope::Participant>> {
    if data.is_empty() { return Some(Vec::new()); }
    let mut people=Vec::new();
    std::str::from_utf8(data).ok()?;
    for pair in mail_backend::message_domain::packed_address::records(data) {
        if people.len()==128 { return None; }
        // Keep the same mailbox validation and name policy as the verified sender shown in the reader.
        people.push(super::row_meta::typed_first_packed(pair)?);
        if first_only { break; }
    }
    Some(people)
}
