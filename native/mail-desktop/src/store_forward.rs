//! Forward evidence is paired with the successful plain reader document, under
//! the same physical message/root snapshot. The body is never read a second time.
use super::{sqlite3_column_type, DateSource, QuoteHeaders, Store};
use crate::reader_envelope::{CompactRecipients, Envelope};
use crate::sync::{disclose_envelope, HeaderBlock};

pub(crate) struct ForwardSource {
    pub(crate) headers: QuoteHeaders,
    pub(crate) message_id: Option<String>,
}

#[derive(Default)]
pub(crate) struct SelectedMetadata {
    pub(crate) recipients: Option<CompactRecipients>,
    pub(crate) forward: Option<ForwardSource>,
}

fn direct_encoding(value: &str) -> bool {
    value.is_empty() || ["7bit", "8bit", "binary"].iter().any(|e| value.eq_ignore_ascii_case(e))
}

fn original_headers(raw: &[u8], charset: &str, encoding: &str, own_id: Option<&str>, missing: [bool; 3], ascii: bool) -> Option<Envelope> {
    use mail_backend::mime_structure::{framing, part_headers};
    if !raw.ends_with(b"\n") { return None; }
    // Android stores header fields without the terminating empty line.
    // Repeated fallback address fields are ambiguous for a complete forward.
    let mut seen = 0u8;
    let mut fallback_headers = Vec::new();
    let mut lines = raw.split_inclusive(|&b| b == b'\n').peekable();
    let mut seen_id = false;
    let mut has_sender = false;
    let mut offset = 0;
    while let Some(line) = lines.next() {
        let start = offset;
        offset += line.len();
        let Some(colon) = line.iter().position(|&b| b == b':') else { continue; };
        let name = &line[..colon];
        has_sender |= name.eq_ignore_ascii_case(b"Sender");
        if name.eq_ignore_ascii_case(b"Message-ID") {
            if seen_id { return None; }
            seen_id = true;
            while let Some(next) = lines.next_if(|l| l.starts_with(b" ") || l.starts_with(b"\t")) {
                offset += next.len();
            }
            let value = std::str::from_utf8(raw[start + colon + 1..offset].trim_ascii()).ok()?;
            if value.len() > 4096 || Some(mail_backend::draft::ReplyId::from_message_id(value)?.as_str()) != own_id { return None; }
        }
        if let Some(i) = [b"From".as_slice(), b"To", b"Cc"].iter()
            .position(|role| name.eq_ignore_ascii_case(role)).filter(|&i| missing[i]) {
            if seen & (1 << i) != 0 { return None; }
            seen |= 1 << i;
            while let Some(next) = lines.next_if(|l| l.starts_with(b" ") || l.starts_with(b"\t")) {
                offset += next.len();
            }
            // A fallback header cannot flatten a group into an ordinary address list.
            if raw[start + colon + 1..offset].contains(&b';') { return None; }
            fallback_headers.extend_from_slice(&raw[start..offset]);
        }
    }
    // MimeMessage can use Sender when From is absent. Do not quote a
    // sender-only original until that fallback can be reproduced in full.
    if missing[0] && seen & 1 == 0 && has_sender { return None; }
    let mut prefix = raw.to_vec();
    prefix.extend_from_slice(b"\r\n");
    let (fields, rest) = part_headers(&prefix, false)?;
    if !rest.trim_ascii().is_empty() { return None; }
    if let Some(value) = fields.media.as_deref() {
        let ct = framing::content_type(value)?;
        // The forward subset accepts only an optional single charset parameter.
        // Other parameters can change the body representation (notably format=flowed).
        let mut params = value.split(';').skip(1);
        if let Some(param) = params.next() {
            if !param.split_once('=')?.0.trim().eq_ignore_ascii_case("charset") || params.next().is_some() { return None; }
        }
        if !ct.kind.eq_ignore_ascii_case("text/plain") || ct.named || ct.boundary.is_some()
            || ct.charset.as_deref().is_some_and(|label| !label.eq_ignore_ascii_case(charset)) { return None; }
        if !ascii && !ct.charset.as_deref().is_some_and(|s| s.eq_ignore_ascii_case("utf-8")) { return None; }
    } else if !ascii { return None; }
    if let Some(value) = fields.disposition.as_deref() {
        let d = framing::disposition(value)?;
        if !d.kind.eq_ignore_ascii_case("inline") || d.named { return None; }
    }
    if let Some(value) = fields.encoding.as_deref() {
        if value.is_empty() || !direct_encoding(value) || !encoding.eq_ignore_ascii_case(value) { return None; }
    }
    let mut envelope = Envelope::default();
    let groups = (1 << 0) | (1 << 3) | (1 << 4);
    if !disclose_envelope(HeaderBlock::StoredFields(&fallback_headers), groups, 128, &mut envelope) || envelope.incomplete {
        return None;
    }
    for (bit, group) in [&envelope.groups[0], &envelope.groups[3], &envelope.groups[4]].into_iter().enumerate() {
        if seen & (1 << bit) != 0 && group.is_empty() { return None; }
        for person in group {
            if person.address.is_empty() || [&person.address, &person.name].iter().any(|s|
                s.chars().any(|c| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}'))) { return None; }
        }
    }
    Some(envelope)
}

impl Store {
    pub(super) fn selected_forward(&self, folder: i64, id: i64, root: i64, charset: &str, encoding: &str,
        bytes: &[u8]) -> Option<ForwardSource> {
        // This initial subset proves a lossless DB-backed plain text projection.
        // BOM replacement, guessed charsets, file-backed leaves and transfer
        // reconstruction require separate correspondence with the original.
        if !direct_encoding(encoding) || bytes.starts_with(&[0xef,0xbb,0xbf]) { return None; }
        // The reader displays bare CR as LF, whereas the stock unsent editor
        // normalizes only CRLF. Do not forward a different body than the original.
        if bytes.ends_with(b"\r") || bytes.windows(2).any(|w| w[0] == b'\r' && w[1] != b'\n') { return None; }
        let text = std::str::from_utf8(bytes).ok()?;
        let ascii_label = charset.is_empty() || charset.eq_ignore_ascii_case("us-ascii") || charset.eq_ignore_ascii_case("ascii");
        if !charset.eq_ignore_ascii_case("utf-8") && !(ascii_label && text.is_ascii()) { return None; }
        if text.chars().any(|c| c.is_control() && !matches!(c,'\t'|'\r'|'\n')) || text.contains("-----BEGIN PGP ") { return None; }

        let (_pin, origin) = self.page_shape().ok()?;
        if origin != DateSource::Account || !self.has_physical_reader_headers().ok()? { return None; }
        let mut ordinary = self.prepare(c"SELECT 1 WHERE
            (SELECT count(*) FROM pragma_table_info('messages','main') WHERE name COLLATE NOCASE
                IN ('id','folder_id','subject','flags','attachment_count','mime_type','message_id','message_part_id','deleted','empty','encryption_type'))=11
            AND (SELECT count(*) FROM pragma_table_info('message_parts','main') WHERE name COLLATE NOCASE
                IN ('id','root','parent','mime_type','decoded_body_size','display_name','header','data_location','data','charset','encoding'))=11", &[]).ok()?;
        if !ordinary.next().ok()? { return None; }
        let mut q = self.prepare(c"SELECT m.subject,p.header,m.message_id,p.charset,p.encoding,mail_cursor_long(m.date)
            FROM main.messages m JOIN main.message_parts p ON m.message_part_id=p.id
            WHERE m.folder_id=?1 AND m.id=?2 AND p.id=?3 AND p.root=p.id AND p.parent=-1
                AND m.empty=0 AND m.deleted=0 AND m.encryption_type IS NULL
                AND m.mime_type='text/plain' COLLATE NOCASE AND p.mime_type='text/plain' COLLATE NOCASE
                AND typeof(m.attachment_count)='integer' AND m.attachment_count=0
                AND typeof(m.flags)='text' AND length(CAST(m.flags AS BLOB))<=4096
                AND instr(m.flags,char(0))=0 AND m.flags NOT GLOB '*[^A-Z_0-9,]*'
                AND instr(','||m.flags||',',',X_DOWNLOADED_FULL,')>0
                AND instr(','||m.flags||',',',X_DOWNLOADED_PARTIAL,')=0
                AND instr(','||m.flags||',',',DRAFT,')=0
                AND instr(','||m.flags||',',',DELETED,')=0
                AND (m.subject IS NULL OR (typeof(m.subject)='text' AND length(CAST(m.subject AS BLOB))<=4096))
                AND (m.message_id IS NULL OR (typeof(m.message_id)='text' AND length(CAST(m.message_id AS BLOB))<=4096))
                AND (p.charset IS NULL OR (typeof(p.charset)='text' AND length(CAST(p.charset AS BLOB))<=128))
                AND (p.encoding IS NULL OR (typeof(p.encoding)='text' AND length(CAST(p.encoding AS BLOB))<=128))
                AND typeof(p.decoded_body_size)='integer' AND p.decoded_body_size=?4
                AND typeof(p.header)='blob' AND length(p.header) BETWEEN 1 AND 65536
                AND p.data_location=1 AND typeof(p.data)='blob' AND length(p.data)=?4
                AND (p.display_name IS NULL OR p.display_name='')", &[folder,id,root,bytes.len() as i64]).ok()?;
        if !q.next().ok()? { return None; }
        let subject = Some(q.string(0).ok()?);
        if subject.as_deref().is_some_and(|s| s.chars().any(|c| c.is_control() || matches!(c,'\u{2028}'|'\u{2029}'))) { return None; }
        let stored_charset = q.string(3).ok()?;
        let stored_encoding = q.string(4).ok()?;
        if !stored_charset.is_empty() && !stored_charset.eq_ignore_ascii_case(charset) { return None; }
        if !stored_encoding.eq_ignore_ascii_case(encoding) { return None; }
        if (encoding.is_empty() || encoding.eq_ignore_ascii_case("7bit")) && !bytes.is_ascii() { return None; }
        let value = std::str::from_utf8(q.bytes(2).ok()?).ok()?;
        let message_id = if value.is_empty() { None } else {
            use mail_backend::draft::{ReplyId, ReplyTarget};
            let target = ReplyTarget::direct(ReplyId::from_message_id(value)?, "");
            if target.references()?.as_ref() != target.message_id() { return None; }
            Some(target.message_id().to_owned())
        };
        if unsafe { sqlite3_column_type(q.raw, 5) } != 1 { return None; }
        let sent_ms = Some(unsafe { super::sqlite3_column_int64(q.raw, 5) });
        use super::store_reply::PackedGroup;
        let packed = self.packed_quote_groups(folder, id).ok()??;
        let missing = packed.each_ref().map(|g| match g {
            PackedGroup::Missing => true, PackedGroup::Addresses(people) => people.is_empty(), PackedGroup::Invalid => false,
        });
        let envelope = original_headers(q.bytes(1).ok()?, charset, encoding, message_id.as_deref(), missing, text.is_ascii())?;
        let [from, _, _, to, cc, _] = envelope.groups;
        let mut from_to_cc = [from,to,cc];
        for (group, source) in from_to_cc.iter_mut().zip(packed) {
            match source {
                PackedGroup::Missing => (),
                PackedGroup::Invalid => return None,
                PackedGroup::Addresses(people) if !people.is_empty() => *group = people,
                PackedGroup::Addresses(_) => (),
            }
            if group.iter().any(|p| p.address.chars().any(char::is_control)) { return None; }
        }
        Some(ForwardSource { headers: QuoteHeaders { from_to_cc, sent_ms, subject }, message_id })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    fn plain_fixture() -> Fixture {
        let f = Fixture::new(); f.populate();
        f.exec(c"ALTER TABLE messages ADD flags TEXT DEFAULT 'SEEN,X_DOWNLOADED_FULL';
            ALTER TABLE messages ADD attachment_count INTEGER DEFAULT 0;
            ALTER TABLE messages ADD mime_type TEXT DEFAULT 'text/plain';
            ALTER TABLE messages ADD message_id TEXT DEFAULT '<own@example.invalid>';
            ALTER TABLE message_parts ADD decoded_body_size INTEGER;
            UPDATE message_parts SET decoded_body_size=length(data),header=CAST(
                'From: A <a@example.invalid>'||char(13,10)||'To: b@example.invalid'||char(13,10)||
                'Bcc: hidden@example.invalid'||char(13,10)||'References: <ancestor@example.invalid>'||char(13,10) AS BLOB)");
        f
    }

    #[test]
    fn only_the_complete_unambiguous_selected_plain_root_carries_forward_metadata() {
        let f = plain_fixture();
        let store = Store::open(&f.path()).unwrap();
        let read = || store.read_body_with_metadata(1,10,|| Ok(()),crate::reader::project).unwrap();
        let forward = read().1.forward.unwrap();
        assert_eq!(forward.message_id.as_deref(), Some("<own@example.invalid>"));
        assert_eq!(forward.headers.from_to_cc.map(|v| v.len()), [1,1,0]);
        assert_eq!(forward.headers.sent_ms, Some(1700000000));
        for sql in [
            c"UPDATE messages SET message_id='bad stray'",
            c"UPDATE messages SET message_id=CAST('<blob@example.invalid>' AS BLOB)",
            c"UPDATE messages SET message_id='<'||hex(zeroblob(510))||'@example.invalid>'",
            c"UPDATE messages SET message_id='<'||hex(zeroblob(2050))||'@example.invalid>'",
        ] {
            f.exec(sql);
            assert!(read().1.forward.is_none());
        }
        f.exec(c"UPDATE messages SET message_id=NULL");
        assert!(read().1.forward.unwrap().message_id.is_none());
        f.exec(c"UPDATE messages SET message_id='<own@example.invalid>'");
        for sql in [
            c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; format=unknown'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; format=flowed'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; charset=us-ascii'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Content-Transfer-Encoding: 7bit'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Content-Transfer-Encoding: base64'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Message-ID: <different@example.invalid>'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('To: Empty:;'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('To: a@example.invalid, Team:'||char(13,10)||' b@example.invalid;'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Cc: valid@example.invalid, broken <'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('From: A'||char(1)||'B <a@example.invalid>'||char(13,10) AS BLOB)",
        ] {
            f.exec(sql);
            assert!(read().1.forward.is_none());
        }
        f.exec(c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; charset=utf-8'||char(13,10) AS BLOB)");
        assert!(read().1.forward.is_some());
        f.exec(c"UPDATE messages SET flags='X_DOWNLOADED_PARTIAL,X_DOWNLOADED_FULL'");
        assert!(read().1.forward.is_none());
        f.exec(c"UPDATE messages SET flags='X_DOWNLOADED_FULL',attachment_count=1");
        assert!(read().1.forward.is_none());
        f.exec(c"UPDATE messages SET attachment_count=0; UPDATE message_parts SET decoded_body_size=0");
        assert!(read().1.forward.is_none());
        f.exec(c"UPDATE message_parts SET decoded_body_size=length(data);
            INSERT INTO message_parts(id,root,parent,seq,mime_type,data_location,data)
                VALUES(21,20,20,1,'application/pdf',1,X'41')");
        let (scene, metadata) = read();
        assert_eq!(scene.text, "Fixture body.");
        assert!(metadata.forward.is_none());
        f.exec(c"DELETE FROM message_parts WHERE id=21;
            UPDATE message_parts SET data=CAST('-----BEGIN PGP SIGNED MESSAGE-----' AS BLOB);
            UPDATE message_parts SET decoded_body_size=length(data)");
        assert!(read().1.forward.is_none());
    }

    #[test]
    fn non_ascii_plain_forward_requires_declared_utf8_on_the_original() {
        let f = plain_fixture();
        let store = Store::open(&f.path()).unwrap();
        f.exec(c"UPDATE message_parts SET data=X'C3A9',decoded_body_size=2,charset='utf-8',encoding='8bit'");
        let read = || store.read_body_with_metadata(1,10,|| Ok(()),crate::reader::project).unwrap();
        let (body, meta) = read();
        assert_eq!(body.text,"é");
        assert!(meta.forward.is_none());
        f.exec(c"UPDATE message_parts SET header=CAST('Content-Type: text/plain'||char(13,10) AS BLOB)");
        assert!(read().1.forward.is_none());
        f.exec(c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; charset=UTF-8'||char(13,10) AS BLOB)");
        assert!(read().1.forward.is_some());
    }

    #[test]
    fn account_fields_override_original_headers_and_invalid_packed_fields_refuse_forward() {
        let f = plain_fixture();
        f.exec(c"ALTER TABLE messages ADD sender_list TEXT;
            ALTER TABLE messages ADD cc_list TEXT;
            UPDATE messages SET sender_list='first@example.invalid,'||char(1)||'second@example.invalid',
                cc_list=NULL,subject=NULL,date='0x10tail';
            UPDATE message_parts SET header=CAST('From: Stripped Raw:;'||char(13,10)||
                'Date: Thu, 1 Jan 1970 00:00:00 +0000'||char(13,10)||
                'To: raw@example.invalid'||char(13,10)||'Cc: rawcc@example.invalid'||char(13,10) AS BLOB)");
        let store = Store::open(&f.path()).unwrap();
        let source = || store.read_body_with_metadata(1,10,|| Ok(()),crate::reader::project).unwrap().1.forward;
        let headers = source().unwrap().headers;
        assert_eq!((headers.subject.as_deref(), headers.sent_ms), (Some(""), Some(16)));
        assert_eq!(headers.from_to_cc[0].len(),1);
        assert_eq!(headers.from_to_cc[0][0].address,"first@example.invalid");
        assert_eq!(headers.from_to_cc[1][0].address,"raw@example.invalid");
        assert_eq!(headers.from_to_cc[2][0].address,"rawcc@example.invalid");
        f.exec(c"ALTER TABLE messages ADD to_list TEXT;
            UPDATE messages SET to_list='one@example.invalid,'||char(1)||'two@example.invalid',date=NULL");
        let headers = source().unwrap().headers;
        assert_eq!(headers.sent_ms,Some(0));
        assert_eq!(headers.from_to_cc[1].iter().map(|p| p.address.as_str()).collect::<Vec<_>>(),
            ["one@example.invalid","two@example.invalid"]);
        f.exec(c"UPDATE messages SET sender_list='',to_list=NULL;
            UPDATE message_parts SET header=CAST('From: a@example.invalid, b@example.invalid'||char(13,10)||
                'To: raw@example.invalid'||char(13,10) AS BLOB)");
        let headers = source().unwrap().headers;
        assert_eq!(headers.from_to_cc[0].iter().map(|p| p.address.as_str()).collect::<Vec<_>>(),
            ["a@example.invalid","b@example.invalid"]);
        assert_eq!(headers.from_to_cc[1][0].address,"raw@example.invalid");
        f.exec(c"UPDATE message_parts SET header=CAST('Sender: lone@example.invalid'||char(13,10) AS BLOB)");
        assert!(source().is_none());
        f.exec(c"UPDATE message_parts SET header=CAST('From: a@example.invalid'||char(13,10) AS BLOB)");
        f.exec(c"UPDATE messages SET to_list=CAST('bad@example.invalid' AS BLOB)");
        assert!(source().is_none());
        f.exec(c"UPDATE messages SET to_list='ok@example.invalid,'||char(1)||'broken <'");
        assert!(source().is_none());
        f.exec(c"UPDATE messages SET to_list=NULL,date=X'01'");
        assert!(source().is_none());
    }
}
