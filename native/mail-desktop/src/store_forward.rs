//! Forward evidence is paired with the successful plain reader document, under
//! the same physical message/root snapshot. The body is never read a second time.
use super::{sqlite3_column_type, DateSource, QuoteHeaders, ReaderKind, ReaderPart, Store};
use mail_backend::draft::{ReplyId, ReplyTarget};
use std::borrow::Cow;
use crate::body_decode::{strict_euc_kr, LegacyCharset, Utf32};
use crate::reader_envelope::{CompactRecipients, Envelope};
use crate::sync::{disclose_envelope, HeaderBlock};

pub(crate) struct ForwardSource {
    pub(crate) headers: QuoteHeaders,
    pub(crate) thread: Option<ReplyTarget>,
}

#[derive(Default)]
pub(crate) struct SelectedMetadata {
    pub(crate) recipients: Option<CompactRecipients>,
    pub(crate) forward: Option<ForwardSource>,
}

fn direct_encoding(value: &str) -> bool {
    value.is_empty() || ["7bit", "8bit", "binary"].iter().any(|e| value.eq_ignore_ascii_case(e))
}

enum HeaderSource<'a> { Account(Option<&'a str>), Wire, Retained }

struct Original {
    envelope: Envelope,
    thread: Option<ReplyTarget>,
    sent_ms: Option<i64>,
    subject: Option<String>,
}

// Missing Content-Type or charset defaults to ASCII, not an inferred encoding.
fn plain_format(fields: &mail_backend::mime_structure::Fields) -> Option<(Cow<'_, str>, ReaderKind)> {
    let Some(value) = fields.media.as_deref() else { return Some((Cow::Borrowed(""), ReaderKind::Plain)); };
    let (charset, flowed) = mail_backend::mime_structure::framing::forward_plain_format(value)?;
    Some((charset, flowed.map_or(ReaderKind::Plain, |del_sp| ReaderKind::Flowed { del_sp })))
}

// Mirrors store already reconstructed text. A flowed account root is still in
// wire form. Use the same reader transform once; no second unstuffing on reopen.
fn flowed_body(text: &str, del_sp: bool) -> Option<Cow<'_, str>> {
    let body = crate::flowed::checked(text, del_sp)?;
    // A soft join can reveal a marker, or unstuffing can expose a leading BOM
    // that a second UTF-8 decode would strip. Neither is an exact Forward.
    (!body.starts_with('\u{feff}') && !body.contains("-----BEGIN PGP ")).then_some(body)
}

// Keep the exact original field lines and space for the terminating CRLF.
fn retain_field(out: &mut Vec<u8>, line: &[u8]) -> Option<()> {
    if line.len() > 65534usize.checked_sub(out.len())? { return None; }
    out.extend_from_slice(line);
    Some(())
}

fn original_headers(raw: &[u8], fields: &mail_backend::mime_structure::Fields, encoding: &str,
    source: HeaderSource<'_>, missing: [bool; 3], mut retain: Option<&mut Vec<u8>>) -> Option<Original> {
    use mail_backend::mime_structure::framing;
    if !raw.ends_with(b"\n") { return None; }
    // Android stores header fields without the terminating empty line.
    // Repeated fallback address fields are ambiguous for a complete forward.
    let mut seen = 0u8;
    let mut fallback_headers = Vec::new();
    let mut lines = raw.split_inclusive(|&b| b == b'\n').peekable();
    let mut message_id = None;
    let mut sent_ms = None;
    let mut subject = None;
    let mut sender = None;
    let mut duplicate_sender = false;
    let mut empty_from = false;
    let mut offset = 0;
    while let Some(line) = lines.next() {
        let start = offset;
        offset += line.len();
        let first = line.strip_suffix(b"\n")?;
        let first = first.strip_suffix(b"\r").unwrap_or(first);
        if first.is_empty() {
            if offset != raw.len() { return None; }
            break;
        }
        let colon = first.iter().position(|&b| b == b':')?;
        let name = &first[..colon];
        if name.is_empty() || !name.iter().all(u8::is_ascii_graphic) { return None; }
        while let Some(next) = lines.next_if(|l| l.starts_with(b" ") || l.starts_with(b"\t")) {
            offset += next.len();
        }
        let field = &raw[start + colon + 1..offset];
        // Permit only physical line endings and RFC field whitespace. Neither
        // leading controls nor malformed header names may disappear on trim.
        if field.split_inclusive(|&b| b == b'\n').any(|l| {
            let l = l.strip_suffix(b"\n").unwrap_or(l);
            l.strip_suffix(b"\r").unwrap_or(l).iter().any(|b| b.is_ascii_control() && *b != b'\t')
        }) { return None; }
        if retain.is_some() || matches!(source, HeaderSource::Retained) {
            let quoted = [b"From".as_slice(), b"To", b"Cc", b"Date", b"Subject", b"Message-ID"]
                .iter().any(|key| name.eq_ignore_ascii_case(key));
            if quoted {
                if let Some(out) = retain.as_deref_mut() {
                    retain_field(out, &raw[start..offset])?;
                }
            } else if matches!(source, HeaderSource::Retained) && !name.eq_ignore_ascii_case(b"Sender") { return None; }
        }
        if missing[0] && name.eq_ignore_ascii_case(b"Sender") {
            duplicate_sender |= sender.replace((&raw[start..offset], field)).is_some();
        }
        if name.eq_ignore_ascii_case(b"Message-ID") {
            if message_id.is_some() { return None; }
            let value = std::str::from_utf8(field.trim_ascii()).ok()?;
            if value.len() > 4096 { return None; }
            let id = forward_id(value)?;
            if matches!(source, HeaderSource::Account(expected) if expected != Some(id.message_id())) { return None; }
            message_id = Some(id);
        } else if !matches!(source, HeaderSource::Account(_)) && name.eq_ignore_ascii_case(b"Date") {
            if sent_ms.is_some() { return None; }
            sent_ms = Some(crate::sync::date_header_millis(field.trim_ascii())?);
        } else if !matches!(source, HeaderSource::Account(_)) && name.eq_ignore_ascii_case(b"Subject") {
            if subject.is_some() || field.len() > mail_backend::mime_structure::MAX_FROM { return None; }
            // RawField trims the complete value; MimeUtility.unfold then deletes
            // CR/LF only. WSP on either side of an interior fold is meaningful.
            let value = mail_backend::mime_structure::unfolded_subject(field)?;
            subject = Some(crate::sync::forward_subject(value)?);
        }
        if let Some(i) = [b"From".as_slice(), b"To", b"Cc"].iter()
            .position(|role| name.eq_ignore_ascii_case(role)).filter(|&i| missing[i]) {
            if seen & (1 << i) != 0 { return None; }
            seen |= 1 << i;
            if i == 0 && field.trim_ascii().is_empty() { empty_from = true; }
            else { fallback_headers.extend_from_slice(&raw[start..offset]); }
        }
    }
    // MimeMessage.getFrom() falls back to Sender, never to Reply-To. Parse the
    // whole selected field as an author; the details pane truncates Sender lists.
    let use_sender = missing[0] && (seen & 1 == 0 || empty_from) && sender.is_some();
    if let Some((line, value)) = sender {
        if use_sender {
            if duplicate_sender { return None; }
            fallback_headers.extend_from_slice(b"From:");
            fallback_headers.extend_from_slice(value);
            if let Some(out) = retain { retain_field(out, line)?; }
        } else if matches!(source, HeaderSource::Retained) {
            return None; // The cache writer never retains an unused Sender beside From.
        }
    }
    if let Some(value) = fields.disposition.as_deref() {
        let d = framing::disposition(value)?;
        if !d.kind.eq_ignore_ascii_case("inline") || d.named { return None; }
    }
    if let Some(value) = fields.encoding.as_deref() {
        if value.is_empty() || !encoding.eq_ignore_ascii_case(value) { return None; }
    } else if !direct_encoding(encoding) {
        // The original must actually declare the encoded transfer stored by the importer.
        return None;
    }
    let mut envelope = Envelope::default();
    let groups = (1 << 0) | (1 << 3) | (1 << 4);
    if !disclose_envelope(HeaderBlock::StoredFields(&fallback_headers), groups, 128, &mut envelope) || envelope.incomplete {
        return None;
    }
    if (use_sender && envelope.groups[0].len() != 1) || (seen & 1 != 0 && envelope.groups[0].is_empty()) { return None; }
    // The mailbox parser distinguishes a semicolon inside a quoted display
    // name from a group delimiter. Android removes quotes from a local part
    // containing a semicolon; do not claim an exact quote for that address.
    if envelope.groups[0].iter().any(|person| person.address.contains(';')) { return None; }
    // A parsed To/Cc address-list can legitimately contain only empty groups.
    // Mail omits that quote line; disclose_envelope already rejected invalid lists.
    for person in [&envelope.groups[0], &envelope.groups[3], &envelope.groups[4]].into_iter().flatten() {
        if person.address.is_empty() || [&person.address, &person.name].iter().any(|s|
            s.chars().any(|c| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}'))) { return None; }
    }
    Some(Original { envelope, thread: message_id, sent_ms, subject })
}

fn forward_id(value: &str) -> Option<ReplyTarget> {
    // Forward references the original, never its ancestors. The optional
    // References header has a tighter limit than the original identifier.
    Some(ReplyTarget::direct(ReplyId::from_message_id(value)?, ""))
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum PlainCharset { Ascii, Utf8, Utf16(&'static str), Utf32(Utf32), Latin1, Windows1252, EucKr, EucJp, Iso2022Jp, Legacy(LegacyCharset) }
impl PlainCharset {
    fn parse(label: &str) -> Option<Self> {
        Some(if label.is_empty() || label.eq_ignore_ascii_case("us-ascii") || label.eq_ignore_ascii_case("ascii") { Self::Ascii }
            else if label.eq_ignore_ascii_case("utf-8") { Self::Utf8 }
            else if let Some(label) = ["utf-16", "utf-16be", "utf-16le"].into_iter().find(|s| label.eq_ignore_ascii_case(s)) {
                Self::Utf16(label)
            } else if let Some(codec) = Utf32::declared(label) { Self::Utf32(codec) }
            else if label.eq_ignore_ascii_case("iso-8859-1") || label.eq_ignore_ascii_case("latin1") { Self::Latin1 }
            else if label.eq_ignore_ascii_case("windows-1252") || label.eq_ignore_ascii_case("cp1252") { Self::Windows1252 }
            else if label.eq_ignore_ascii_case("iso-2022-jp") { Self::Iso2022Jp }
            else if label.eq_ignore_ascii_case("euc-jp") { Self::EucJp }
            else if label.eq_ignore_ascii_case("euc-kr") { Self::EucKr }
            else if label.eq_ignore_ascii_case("windows-1251") || label.eq_ignore_ascii_case("cp1251") {
                Self::Legacy(LegacyCharset::Windows(encoding_rs::WINDOWS_1251))
            }
            else if label.eq_ignore_ascii_case("koi8-r") { Self::Legacy(LegacyCharset::Table(encoding_rs::KOI8_R)) }
            // Only labels verified against Mail, not every alias in the Web tables.
            else { Self::Legacy(crate::body_decode::legacy_display_encoding(label)?) })
    }
}

fn lossless_plain<'a>(bytes: &'a [u8], charset: PlainCharset, encoding: &str) -> Option<Cow<'a, str>> {
    if !direct_encoding(encoding) { return None; }
    if let Some((bom, _)) = encoding_rs::Encoding::for_bom(bytes) {
        // UTF-32 validates its full four-byte units below, including a possible FF FE 00 00 mark.
        if !matches!(charset, PlainCharset::Utf32(_)) && (charset != PlainCharset::Utf16("utf-16") || bom == encoding_rs::UTF_8) { return None; }
    }
    let ascii = bytes.is_ascii();
    if (encoding.is_empty() || encoding.eq_ignore_ascii_case("7bit"))
        && (!ascii || matches!(charset, PlainCharset::Utf16(_) | PlainCharset::Utf32(_))) { return None; }
    let text = match charset {
        PlainCharset::Ascii if !ascii => return None,
        PlainCharset::Utf8 | PlainCharset::Ascii => Cow::Borrowed(std::str::from_utf8(bytes).ok()?),
        // C1 bytes are controls in Latin-1, even if the Web table displays punctuation.
        PlainCharset::Latin1 if bytes.iter().any(|b| (0x80..=0x9f).contains(b)) => return None,
        PlainCharset::Windows1252 | PlainCharset::Latin1 =>
            encoding_rs::WINDOWS_1252.decode_without_bom_handling_and_without_replacement(bytes)?,
        PlainCharset::Utf16(label) => crate::body_decode::strict_utf16(label, bytes)?,
        PlainCharset::Utf32(codec) => Cow::Owned(codec.text(bytes)?),
        PlainCharset::Iso2022Jp => crate::body_decode::strict_iso2022_jp(bytes)?,
        PlainCharset::EucJp => crate::body_decode::strict_euc_jp(bytes)?,
        PlainCharset::EucKr => strict_euc_kr(bytes)?,
        PlainCharset::Legacy(codec) => codec.decode(bytes)?,
    };
    // Test decoded characters, not the octets of a wide character. Stock only normalizes CRLF.
    if text.starts_with('\u{feff}') || text.ends_with('\r') || text.as_bytes().windows(2).any(|w| w[0] == b'\r' && w[1] != b'\n')
        || text.chars().any(|c| c.is_control() && !matches!(c,'\t'|'\r'|'\n')) || text.contains("-----BEGIN PGP ") { return None; }
    Some(text)
}

// Only accept complete, unambiguous transfers for which the stock decoder
// and the selected plain reader agree. Ordinary unencoded messages stay borrowed.
fn original_transfer<'a>(wire: &'a [u8], encoding: &str) -> Option<Cow<'a, [u8]>> {
    use crate::body_decode::{base64, quoted_printable, Base64Padding, QuotedMode};
    if direct_encoding(encoding) {
        return Some(Cow::Borrowed(wire));
    }
    if !wire.is_ascii() { return None; }
    if encoding.eq_ignore_ascii_case("base64") {
        Some(Cow::Owned(base64(wire, Base64Padding::Required).ok()?))
    } else if encoding.eq_ignore_ascii_case("quoted-printable") {
        // Literal trailing whitespace can be transport padding. Escaped
        // whitespace, including a signature separator, remains unambiguous.
        if wire.split(|&b| b == b'\n').any(|line| {
            let line = line.strip_suffix(b"\r").unwrap_or(line);
            matches!(line.last(), Some(b' ' | b'\t'))
        }) { return None; }
        quoted_printable(wire, QuotedMode::WireBody)
    } else { None }
}

impl ForwardSource {
    /// The active cache has provided a complete original and the exact bytes
    /// handed to this selected plain reader, from one pinned SQLite snapshot.
    pub(super) fn imap(raw: &[u8], selected: &[u8]) -> Option<Self> {
        Self::complete_wire(raw, selected, None)
    }

    pub(crate) fn maildir_headers(raw: &[u8], selected: &[u8]) -> Option<Vec<u8>> {
        let mut retained = Vec::new();
        Self::complete_wire(raw, selected, Some(&mut retained))?;
        retained.extend_from_slice(b"\r\n");
        Some(retained)
    }

    fn complete_wire(raw: &[u8], selected: &[u8], retain: Option<&mut Vec<u8>>) -> Option<Self> {
        let (fields, body) = mail_backend::mime_structure::part_headers(raw, false)?;
        let encoding = fields.encoding.as_deref().unwrap_or("7bit");
        let (declared, kind) = plain_format(&fields)?;
        let charset = PlainCharset::parse(&declared)?;
        let bytes = original_transfer(body, encoding)?;
        let text = lossless_plain(&bytes, charset, if direct_encoding(encoding) { encoding } else { "8bit" })?;
        if let ReaderKind::Flowed { del_sp } = kind {
            if flowed_body(&text, del_sp)?.as_bytes() != selected { return None; }
        } else if text.as_bytes() != selected { return None; }
        let header = &raw[..raw.len() - body.len()];
        let original = original_headers(header, &fields, encoding, HeaderSource::Wire, [true;3], retain)?;
        Some(Self::from_original(original))
    }

    fn from_original(original: Original) -> Self {
        let [from, _, _, to, cc, _] = original.envelope.groups;
        Self { headers: QuoteHeaders { from_to_cc: [from,to,cc], sent_ms: original.sent_ms, subject: original.subject }, thread: original.thread }
    }
}

impl Store {
    fn retained_maildir_original(&self, folder: i64, id: i64) -> Option<Original> {
        if folder != 1 || id <= 0 || !unsafe { crate::sync::owns_maildir_forward_cache(self.0).ok()? } { return None; }
        // The selected root and this row share the same pinned reader snapshot.
        // v13 clears this evidence when existing body content or identity changes.
        let mut q = self.prepare(c"SELECT b.forward_headers FROM main.maildir_bodies b
            JOIN main.maildir_messages m USING(id) WHERE b.id=?1
            AND typeof(b.html)='integer' AND b.html=0 AND typeof(b.body)='blob'
            AND typeof(b.forward_headers)='blob' AND length(b.forward_headers) BETWEEN 2 AND 65536
            AND typeof(m.flags)='integer' AND m.flags BETWEEN 0 AND 63 AND (m.flags & 24)=0
            AND typeof(m.has_attachments)='integer' AND m.has_attachments=0", &[id]).ok()?;
        if !q.next().ok()? { return None; }
        let raw = q.bytes(0).ok()?;
        if !(raw == b"\r\n" || raw.ends_with(b"\n\r\n")) { return None; }
        original_headers(raw, &Default::default(), "", HeaderSource::Retained, [true;3], None)
    }

    /// Outer None means no verified original; inner None is a genuinely absent field.
    pub(super) fn retained_maildir_subject(&self, folder: i64, id: i64) -> Option<Option<String>> {
        Some(self.retained_maildir_original(folder, id)?.subject)
    }

    pub(super) fn maildir_forward(&self, folder: i64, id: i64, selected: &[u8]) -> Option<ForwardSource> {
        let _ = lossless_plain(selected, PlainCharset::Utf8, "8bit")?;
        self.retained_maildir_original(folder, id).map(ForwardSource::from_original)
    }

    pub(super) fn selected_forward(&self, folder: i64, id: i64, root: i64, part: &mut ReaderPart) -> Option<ForwardSource> {
        let charset = part.charset.as_str();
        let encoding = part.encoding.as_str();
        let decoded = original_transfer(&part.bytes, encoding)?;
        let transformed = !direct_encoding(encoding);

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
                AND (m.subject IS NULL OR (typeof(m.subject)='text' AND length(CAST(m.subject AS BLOB))<=?6))
                AND (m.message_id IS NULL OR (typeof(m.message_id)='text' AND length(CAST(m.message_id AS BLOB))<=4096))
                AND (p.charset IS NULL OR (typeof(p.charset)='text' AND length(CAST(p.charset AS BLOB))<=128))
                AND (p.encoding IS NULL OR (typeof(p.encoding)='text' AND length(CAST(p.encoding AS BLOB))<=128))
                AND typeof(p.decoded_body_size)='integer' AND p.decoded_body_size=?5
                AND typeof(p.header)='blob' AND length(p.header) BETWEEN 1 AND 65536
                AND p.data_location=1 AND typeof(p.data)='blob' AND length(p.data)=?4
                AND (p.display_name IS NULL OR p.display_name='')", &[folder,id,root,part.bytes.len() as i64,decoded.len() as i64,super::SUBJECT_SQL_PREFILTER]).ok()?;
        if !q.next().ok()? { return None; }
        let subject = Some(q.compose_subject().ok()??);
        let stored_charset = q.string(3).ok()?;
        let stored_encoding = q.string(4).ok()?;
        if !stored_charset.is_empty() && !stored_charset.eq_ignore_ascii_case(charset) { return None; }
        if !stored_encoding.eq_ignore_ascii_case(encoding) { return None; }
        let value = std::str::from_utf8(q.bytes(2).ok()?).ok()?;
        let message_id = if value.is_empty() { None } else { Some(forward_id(value)?) };
        if unsafe { sqlite3_column_type(q.raw, 5) } != 1 { return None; }
        let sent_ms = Some(unsafe { super::sqlite3_column_int64(q.raw, 5) });
        use super::store_reply::PackedGroup;
        let packed = self.packed_quote_groups(folder, id).ok()??;
        let missing = packed.each_ref().map(|g| match g {
            PackedGroup::Missing => true, PackedGroup::Addresses(people) => people.is_empty(), PackedGroup::Invalid => false,
        });
        let raw = q.bytes(1).ok()?;
        let mut prefix = raw.to_vec();
        prefix.extend_from_slice(b"\r\n");
        let (fields, rest) = mail_backend::mime_structure::part_headers(&prefix, false)?;
        // A cache may call an unlabelled direct part "8bit". On the wire an
        // absent transfer header defaults to 7bit, just as in complete_wire.
        if !rest.trim_ascii().is_empty() || (fields.encoding.is_none() && !part.bytes.is_ascii()) { return None; }
        let (declared, kind) = plain_format(&fields)?;
        if kind != part.kind { return None; }
        let charset_kind = PlainCharset::parse(charset)?;
        if matches!(charset_kind, PlainCharset::Utf16(_)) && (declared.is_empty() || fields.encoding.is_none()) { return None; }
        if declared.is_empty() {
            // All ISO-2022-JP shift sequences are 7-bit. A cache label alone
            // cannot reinterpret the original message's implicit US-ASCII.
            if !decoded.is_ascii() || charset_kind == PlainCharset::Iso2022Jp { return None; }
        } else if PlainCharset::parse(&declared)? != charset_kind { return None; }
        let original = original_headers(raw, &fields, encoding, HeaderSource::Account(message_id.as_ref().map(ReplyTarget::message_id)), missing, None)?;
        // Do not newly admit a long index-only ID: the complete original
        // field must corroborate it when References cannot carry it.
        if original.thread.is_none() && message_id.as_ref().is_some_and(|id| id.ancestors().is_none()) { return None; }
        let [from, _, _, to, cc, _] = original.envelope.groups;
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
        let text = lossless_plain(&decoded, charset_kind, if transformed { "8bit" } else { encoding })?;
        // Publish the exact bytes that proved this Forward to the renderer. Do
        // not alter the part on refusal: its normal tolerant reader still runs.
        let reconstructed = match kind {
            ReaderKind::Flowed { del_sp } => match flowed_body(&text, del_sp)? {
                Cow::Owned(body) => Some(body),
                Cow::Borrowed(_) => None,
            },
            _ => None,
        };
        part.kind = ReaderKind::Plain; // Any required deflow succeeded above.
        if let Cow::Owned(utf8) = reconstructed.map_or(text, Cow::Owned) {
            // Only hand off transcoded bytes after verifying the complete original root.
            part.bytes = utf8.into_bytes();
            part.charset = "utf-8".into();
            part.encoding.clear();
        } else if transformed {
            if let Cow::Owned(plain) = decoded { part.bytes = plain; }
            part.encoding.clear();
        }
        Some(ForwardSource { headers: QuoteHeaders { from_to_cc, sent_ms, subject }, thread: message_id })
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
    fn wire_sender_fallback_retains_only_the_field_used_as_author() {
        let parse = |v: &str| ForwardSource::imap(v.as_bytes(), b"Body");
        let raw = "Sender: Agent\r\n <agent@example.invalid>\r\nFrom:\r\nBcc: hidden@example.invalid\r\n\r\nBody";
        let source = parse(raw).unwrap();
        let author = &source.headers.from_to_cc[0][0];
        assert_eq!((author.name.as_str(), author.address.as_str()), ("Agent", "agent@example.invalid"));
        let retained = ForwardSource::maildir_headers(raw.as_bytes(), b"Body").unwrap();
        assert_eq!(retained.as_slice(), b"From:\r\nSender: Agent\r\n <agent@example.invalid>\r\n\r\n");
        let original = original_headers(&retained, &Default::default(), "", HeaderSource::Retained, [true;3], None).unwrap();
        assert_eq!(original.envelope.groups[0][0], *author);

        let from = b"Sender: other@example.invalid\r\nFrom: Author <from@example.invalid>\r\n\r\nBody";
        assert_eq!(ForwardSource::maildir_headers(from, b"Body").unwrap().as_slice(), b"From: Author <from@example.invalid>\r\n\r\n");
        for sender in ["a@example.invalid, b@example.invalid", "a@example.invalid\r\nSender: b@example.invalid", ""] {
            assert!(parse(&format!("Sender: {sender}\r\n\r\nBody")).is_none());
        }
        assert!(parse("From: broken <\r\nSender: agent@example.invalid\r\n\r\nBody").is_none());
    }

    #[test]
    fn imap_forward_keeps_missing_and_empty_fields_and_declines_uncertain_wire_content() {
        for (raw, subject) in [
            (b"\r\nBody".as_slice(), None), (b"Subject:\r\n\r\nBody", Some("")),
        ] {
            let source = ForwardSource::imap(raw,b"Body").unwrap();
            assert_eq!(source.headers.subject.as_deref(),subject);
            assert!(source.headers.sent_ms.is_none() && source.thread.is_none());
        }
        let subject = ForwardSource::imap(b"Subject: Hello =?UTF-8?Q?caf=C3?=  \r\n   =?UTF-8?Q?=A9?=  end\r\n\r\nBody", b"Body").unwrap().headers.subject;
        assert_eq!(subject.as_deref(),Some("Hello café  end"));
        for raw in [
            b"Date: damaged utc date\r\n\r\nBody".as_slice(),
            b"Date: Thu, 1 Jan 1970 00:00:00 +0000\r\nDate: Thu, 1 Jan 1970 00:00:00 +0000\r\n\r\nBody",
            b"Subject: a\r\nSubject: b\r\n\r\nBody",
            b"Subject: =?UTF-8?Q?=C3?=\r\n =?UTF-8?Q?=FF?=\r\n\r\nBody",
            b"Content-Type : text/html\r\n\r\nBody",
            b"Message-ID : <invented@example.invalid>\r\n\r\nBody",
            b"X-Invalid Name: x\r\n\r\nBody",
            b"Undelimited\r\n\r\nBody",
            b"Subject: \x0c\r\n\r\nBody",
            b"Message-ID: invalid\r\n\r\nBody",
            b"Content-Type: multipart/signed; boundary=x\r\n\r\nBody",
            b"Content-Type: text/plain; format=flowed; format=fixed\r\n\r\nBody",
            b"Content-Disposition: attachment; filename=a.txt\r\n\r\nBody",
            b"Content-Type: text/html\r\n\r\nBody",
            b"Content-Transfer-Encoding: quoted-printable\r\n\r\nBody=XX",
        ] { assert!(ForwardSource::imap(raw,b"Body").is_none()); }
        assert!(ForwardSource::imap(b"\r\nBody",b"Cached body").is_none());
        assert!(ForwardSource::imap(b"\r\nA\rB",b"A\rB").is_none());
        assert!(ForwardSource::imap(b"\r\n-----BEGIN PGP SIGNED MESSAGE-----",b"-----BEGIN PGP SIGNED MESSAGE-----").is_none());
    }

    #[test]
    fn flowed_admission_requires_one_unambiguous_format_and_exact_unstuffed_body() {
        let accepts = |params: &str, body: &str, selected: &str| {
            let raw = format!("Content-Type: text/plain; {params}\r\n\r\n{body}");
            ForwardSource::imap(raw.as_bytes(), selected.as_bytes()).is_some()
        };
        assert!(accepts("DelSp=\"YES\"; Charset=UTF-8; FORMAT=\"flowed\"", " two \r\nwords", "twowords"));
        assert!(accepts("Format=flowed", " two \r\nwords", "two words"));
        assert!(accepts(r#"charset="UT\F-8"; format="fl\owed"; delsp="y\es""#, " two \r\nwords", "twowords"));
        assert!(accepts(r#"FORMAT="fi\xed""#, " two \r\nwords", " two \r\nwords"));
        assert!(!accepts("format=fixed", " two \r\nwords", "two words"));
        for params in ["delsp=yes", "format=flowed; delsp=maybe", "format=flowed; format=flowed",
            "format=fixed; delsp=no", "format=unknown", "format=fixed; FORMAT=fixed",
            "format*=UTF-8''flowed", "format=flowed; delsp=yes; DELSP=no", "format=flowed; x-note=yes"] {
            assert!(!accepts(params, "Body", "Body"));
        }
        assert!(!accepts("format=flowed;delsp=yes", "-----BEGI \r\nN PGP MESSAGE-----", "-----BEGIN PGP MESSAGE-----"));
    }

    #[test]
    fn encoded_wire_requires_exact_decoded_plain_text_in_both_caches() {
        for (cte, wire) in [("BASE64", "Y2Fm\r\nw6k="), ("Quoted-Printable", "ca=\r\nf=C3=A9")] {
            let raw = format!("Subject: Report\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: {cte}\r\n\r\n{wire}");
            let selected = "café".as_bytes();
            assert_eq!(ForwardSource::imap(raw.as_bytes(), selected).unwrap().headers.subject.as_deref(), Some("Report"));
            assert_eq!(ForwardSource::maildir_headers(raw.as_bytes(), selected).unwrap().as_slice(), b"Subject: Report\r\n\r\n");
            assert!(ForwardSource::imap(raw.as_bytes(), wire.as_bytes()).is_none());
            assert!(ForwardSource::maildir_headers(raw.as_bytes(), b"other").is_none());
        }
        for (media, cte, wire, selected) in [
            ("text/plain", "base64", "Y2Fmw6k=", "café"),
            ("text/plain", "base64", "QQ", "A"),
            ("text/plain", "quoted-printable", "=ZZ", "=ZZ"),
            ("text/plain", "quoted-printable", "x \r\ny", "x \r\ny"),
            ("text/plain", "base64", "DQA=", "\r\0"),
            ("text/plain; format=flowed", "quoted-printable", "=41=20\r\nB", "A \r\nB"),
        ] {
            let raw = format!("Content-Type: {media}\r\nContent-Transfer-Encoding: {cte}\r\n\r\n{wire}");
            assert!(ForwardSource::imap(raw.as_bytes(), selected.as_bytes()).is_none());
        }
    }

    #[test]
    fn stateful_japanese_forward_uses_the_complete_wire_and_the_selected_body() {
        let word = "=?ISO-2022-JP?Q?=1B$BF|K=5C=1B(B?=";
        let header = format!("Subject: {word}\r\nContent-Type: text/plain; charset=iSo-2022-Jp\r\n");
        let selected = "a日本b¥‾c".as_bytes();
        for (cte, wire) in [("7bit", "a\x1b$BF|K\\\x1b(Bb\x1b(J\\~\x1b(Bc"),
                            ("quoted-printable", "a=1B$BF|K=5C=1B(Bb=1B(J=5C~=1B(Bc")] {
            let raw = format!("{header}Content-Transfer-Encoding: {cte}\r\n\r\n{wire}");
            assert_eq!(ForwardSource::imap(raw.as_bytes(), selected).unwrap().headers.subject.as_deref(), Some("日本"));
            assert!(ForwardSource::maildir_headers(raw.as_bytes(), selected).is_some());
            assert!(ForwardSource::imap(raw.as_bytes(), b"a wrong preview").is_none());
        }
        let cs = PlainCharset::parse("iso-2022-jp").unwrap();
        for bad in [b"\x1b$BF|".as_slice(), b"\x1b$BF\x1b(B", b"\x1b$B!A\x1b(B", b"\x1b$B-!\x1b(B",
                    b"\x1b$B\xa1!\x1b(B", b"\x1b$B!!\r\n\x1b(B", b"\x1b(J~\n\x1b(B", b"\x0e!",
                    b"\x1b(I!\x1b(B", b"\x1b(J\x1b(B", b"\x1b$"] {
            assert!(lossless_plain(bad, cs, "8bit").is_none(), "{bad:?}");
        }
        for bad in ["=?ISO-2022-JP?Q?=1B$B!A=1B(B?=", "=?ISO-2022-JP?Q?=1B$BF|?="] {
            let raw = format!("Subject: {bad}\r\nContent-Type: text/plain\r\n\r\nbody");
            assert!(ForwardSource::imap(raw.as_bytes(), b"body").is_none());
        }
        assert!(PlainCharset::parse("iso-2022-jp-2").is_none());
    }

    #[test]
    fn wide_plain_text_requires_an_exact_decoded_body_and_agreeing_byte_order() {
        let wide = PlainCharset::parse("UTF-16").unwrap();
        assert_eq!(lossless_plain(b"\xff\xfeA\0", wide, "binary").as_deref(), Some("A"));
        assert_eq!(lossless_plain(b"\xfe\xff\0A", wide, "binary").as_deref(), Some("A"));
        for (label, bytes, cte) in [
            ("utf-16", b"\0A".as_slice(), "7bit"), ("utf-16", b"\0A", ""),
            ("utf-16", b"\0A\0\r\0B", "8bit"), ("utf-16", b"\xd8\x00", "8bit"),
            ("utf-16", b"\0", "8bit"), ("utf-16", b"\0A\0\0", "8bit"),
            ("utf-16be", b"\xff\xfeA\0", "binary"), ("utf-16le", b"\xff\xfeA\0", "binary"),
            ("utf-16", b"\xfe\xff\xfe\xff\0A", "binary"), ("utf-16", b"\xef\xbb\xbfA", "binary"),
        ] {
            assert!(lossless_plain(bytes, PlainCharset::parse(label).unwrap(), cte).is_none());
        }
        let original = b"Content-Type: text/plain; charset=utf-16\r\nContent-Transfer-Encoding: base64\r\n\r\n//5BAD7Y7d3lZQ==";
        assert!(ForwardSource::imap(original, "A🧭日".as_bytes()).is_some());
        assert!(ForwardSource::imap(original, "A�日".as_bytes()).is_none());
    }

    #[test]
    fn utf32_forward_does_not_reinterpret_ambiguous_or_incomplete_originals() {
        let le = PlainCharset::parse("utf-32le").unwrap();
        let auto = PlainCharset::parse("utf-32").unwrap();
        assert!(lossless_plain(b"A\0\0\0", le, "7bit").is_none());
        for bytes in [b"\xff\xfe\0\0A\0\0\0".as_slice(), b"\0\0\xfe\xff\0\0\0A", b"A\0\0"] {
            assert!(lossless_plain(bytes, le, "binary").is_none());
        }
        assert!(lossless_plain(b"\0\0\xd8\0", auto, "binary").is_none());
        assert!(lossless_plain(b"\0\0\0A\0\0\0\0", auto, "binary").is_none());
    }

    #[test]
    fn korean_forward_does_not_admit_web_extensions_or_fall_back_to_a_partial_message() {
        assert_eq!(strict_euc_kr(b"A\xbc\xad\xbf\xef.").as_deref(), Some("A서울."));
        for bytes in [b"\x81A".as_slice(), b"\xb0A", b"\xa2\xe8", b"ok\xc7", b"\xfe\xff"] {
            assert!(strict_euc_kr(bytes).is_none());
        }
        let raw = b"Content-Type: text/plain; charset=EUC-KR\r\nContent-Transfer-Encoding: base64\r\n\r\ngUE=";
        assert!(ForwardSource::imap(raw, "갂".as_bytes()).is_none()); // 81 41 is CP949, not EUC-KR
        assert!(ForwardSource::maildir_headers(raw, "갂".as_bytes()).is_none());
    }

    #[test]
    fn forward_requires_the_same_decoded_unicode_as_the_cached_reader() {
        for (label, encoded, selected) in [
            ("windows-1252", "Prix=3A =80", "Prix: €"),
            ("CP1252", "caf=E9", "café"),
            ("cP1251", "=CF=F0=E8=E2=E5=F2", "Привет"),
            ("ISO-8859-1", "Cr=E8me", "Crème"),
            ("latin1", "=A3", "£"),
            ("ISO-8859-2", "=F8", "ř"),
            ("ISO-8859-3", "=A1al=20Maltija", "Ħal Maltija"),
            ("ISO-8859-4", "V=BAstule", "Vēstule"),
            ("ISO-8859-5", "=BF=D8=E1=EC=DC=DE", "Письмо"),
            ("ISO-8859-6", "=C8=D1=EA=CF", "بريد"),
            ("ISO-8859-7", "=C3=F1=DC=EC=EC=E1", "Γράμμα"),
            ("ISO-8859-8", "=E3=E5=E0=F8", "דואר"),
            ("ISO-8859-9", "=DDleti", "İleti"),
            ("ISO-8859-10", "=AF", "Ŋ"),
            ("ISO-8859-13", "=DEinut=EB", "Žinutė"),
            ("ISO-8859-14", "=A1", "Ḃ"),
            ("ISO-8859-15", "=A4", "€"),
            ("KOI8-U", "=AE=BE", "╝╬"),
            ("eUC-Jp", "=C6=FC=CB=DC=B8=EC=8E=B6", "日本語ｶ"),
            ("KOI8-R", "=F0=CF=DE=D4=C1", "Почта"),
            ("WiNdOwS-1251", "=CF=E8=F1=FC=EC=EE =88", "Письмо €"),
            ("windows-1256", "=D1=D3=C7=E1=C9=20=81=D3=CA", "رسالة پست"),
            ("macintosh", "R=8Esum=8E=20=81ngstr=9Am", "Résumé Ångström"),
        ] {
            let raw = format!("Content-Type: text/plain; charset=\"{label}\"\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n{encoded}");
            assert!(ForwardSource::imap(raw.as_bytes(),selected.as_bytes()).is_some());
            assert!(ForwardSource::maildir_headers(raw.as_bytes(),selected.as_bytes()).is_some());
            assert!(ForwardSource::imap(raw.as_bytes(),encoded.as_bytes()).is_none());
            assert!(ForwardSource::imap(raw.as_bytes(),"wrong preview".as_bytes()).is_none());
        }
        for (label, bytes) in [("ISO-8859-3", b"\xa5"), ("ISO-8859-9", b"\x80"), ("windows-1251", b"\x98"), ("cp1251", b"\x98")] {
            assert!(lossless_plain(bytes, PlainCharset::parse(label).unwrap(), "8bit").is_none());
        }
        assert!(PlainCharset::parse("x-mac-roman").is_none());
        for byte in 0x80..=0x9f {
            assert!(lossless_plain(&[byte], PlainCharset::Latin1, "8bit").is_none());
            let printable = !matches!(byte, 0x81|0x8d|0x8f|0x90|0x9d);
            assert_eq!(lossless_plain(&[byte], PlainCharset::Windows1252, "8bit").is_some(), printable);
        }
        for bom in [b"\xef\xbb\xbf".as_slice(), b"\xff\xfe", b"\xfe\xff"] {
            assert!(lossless_plain(bom, PlainCharset::Windows1252, "8bit").is_none());
        }
        assert!(lossless_plain(b"\xe9", PlainCharset::Latin1, "7bit").is_none());
    }

    #[test]
    fn only_the_complete_unambiguous_selected_plain_root_carries_forward_metadata() {
        let f = plain_fixture();
        let store = Store::open(&f.path()).unwrap();
        let read = || store.read_body_with_metadata(1,10,|| Ok(()),crate::reader::project).unwrap();
        let forward = read().1.forward.unwrap();
        assert_eq!(forward.thread.as_ref().map(ReplyTarget::message_id), Some("<own@example.invalid>"));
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
        assert!(read().1.forward.unwrap().thread.is_none());
        f.exec(c"UPDATE messages SET message_id='<own@example.invalid>'");
        for sql in [
            c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; format=unknown'||char(13,10) AS BLOB)",
            c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; format=flowed; delsp=unknown'||char(13,10) AS BLOB)",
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
        assert!(read().1.forward.is_none()); // Unlabelled transfer still means 7bit on the wire.
        f.exec(c"UPDATE message_parts SET header=CAST('Content-Type: text/plain; charset=UTF-8'||char(13,10)||
            'Content-Transfer-Encoding: 8bit'||char(13,10) AS BLOB)");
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
        assert_eq!(source().unwrap().headers.from_to_cc[0][0].address, "lone@example.invalid");
        f.exec(c"UPDATE message_parts SET header=CAST('From: a@example.invalid'||char(13,10) AS BLOB)");
        f.exec(c"UPDATE messages SET to_list=CAST('bad@example.invalid' AS BLOB)");
        assert!(source().is_none());
        f.exec(c"UPDATE messages SET to_list='ok@example.invalid,'||char(1)||'broken <'");
        assert!(source().is_none());
        f.exec(c"UPDATE messages SET to_list=NULL,date=X'01'");
        assert!(source().is_none());
    }
}
