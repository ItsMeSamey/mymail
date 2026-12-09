//! Select a direct recipient from the original bounded root headers, never
//! from display text. Keep routing fields distinct from encoded display words.
use super::{message_sender::{authors, mailboxes, Author, MAX_MAILBOXES}, WordField, MAX_FROM, MAX_HEADERS};
use mail_backend::draft::{ReplyId, ReplyTarget};
use std::{borrow::Cow, ops::Range};

#[derive(Default)]
struct FieldSpan {
    bytes: Option<Range<usize>>,
    repeated: bool,
}

impl FieldSpan {
    fn begin(&mut self, bytes: Range<usize>) {
        // Android MimeMessage.getMessageId() reads the first field. Keep that
        // span; List-Post also needs to know whether another one was present.
        if self.bytes.is_none() { self.bytes = Some(bytes); } else { self.repeated = true; }
    }

    fn extend(&mut self, start: usize, end: usize) {
        if let Some(range) = self.bytes.as_mut().filter(|r| r.end == start) { range.end = end; }
    }

    fn unfolded<'a>(self, header: &'a [u8]) -> Option<Cow<'a, str>> {
        let value = std::str::from_utf8(&header[self.bytes?]).ok()?.strip_suffix('\n')?;
        let value = value.strip_suffix('\r').unwrap_or(value);
        // Preserve leading WSP on every continuation.
        Some(if value.contains('\n') { Cow::Owned(value.lines().collect()) } else { Cow::Borrowed(value) })
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Purpose { Address, Announcement, MaildirImport, Draft }

/// Keep the original mailbox count, including duplicates. A quoted local part
/// can contain a comma, so the count cannot be inferred from separators.
fn reply_addresses(people: Vec<Author>, purpose: Purpose) -> Option<(String, usize)> {
    let count = people.len();
    let mut people = people.into_iter();
    let mut to = people.next()?.address;
    for person in people {
        if purpose != Purpose::Draft { return None; }
        to.push_str(", ");
        to.push_str(&person.address);
    }
    Some((to, count))
}

/// A list that explicitly disallows posting has no list reply target.
/// Field and continuation lines have already passed header syntax checks.
fn posting_disabled(value: &[u8]) -> bool {
    let value = value.trim_ascii_start();
    let Some((token, tail)) = value.split_at_checked(2) else { return false };
    token.eq_ignore_ascii_case(b"NO") && comments_only(tail)
}

fn comments_only(tail: &[u8]) -> bool {
    // Android recognizes angle-bracketed list URLs even inside a comment.
    if tail.contains(&b'<') { return false }
    let mut depth = 0usize;
    let mut bytes = tail.iter().copied();
    while let Some(byte) = bytes.next() {
        match byte {
            b'(' => depth += 1,
            b')' if depth > 0 => depth -= 1,
            b'\\' if depth > 0 => { bytes.next(); }
            _ if depth == 0 && !byte.is_ascii_whitespace() => return false,
            _ => {}
        }
    }
    depth == 0
}

/// Extract a single posting mailbox, not a compose command. In particular the
/// URI's subject, body, Cc/Bcc and thread fields never belong to the reply.
fn list_recipient(field: &[u8]) -> Option<String> {
    let field = field.trim_ascii();
    if field.len() > MAX_FROM { return None; }
    let mut rest = field;
    let mut posting = None;
    loop {
        let value = rest.strip_prefix(b"<")?;
        let close = value.iter().position(|&b| b == b'>')?;
        let uri = std::str::from_utf8(&value[..close]).ok()?;
        if uri.contains(|c: char| c == '<' || c.is_whitespace() || c.is_control()) { return None; }
        if uri.starts_with("mailto:") {
            if posting.replace(uri).is_some() { return None; }
        } else {
            // A web alternative is inert. Never return it, fetch it, or interpret
            // anything in its path/query as a posting address.
            let (scheme, url) = uri.split_once("://")?;
            let authority = url.split(['/', '?', '#']).next()?;
            if !(scheme.eq_ignore_ascii_case("http") || scheme.eq_ignore_ascii_case("https"))
                || authority.is_empty() || url.contains('\\') { return None; }
        }
        let tail = value[close + 1..].trim_ascii_start();
        if let Some(next) = tail.strip_prefix(b",") {
            rest = next.trim_ascii_start();
        } else if comments_only(tail) {
            break;
        } else {
            return None;
        }
    }
    let fields = mail_backend::draft::mailto::parse(posting?).ok()?;
    cached_reply(fields.to.as_bytes())
}

pub(crate) fn direct_reply(header: &[u8], whole_message: bool) -> Option<String> {
    select_reply(header, whole_message, Purpose::Address).map(|(address, _, _)| address)
}

pub(in crate::sync) fn announcement_reply(header: &[u8]) -> Option<String> {
    select_reply(header, true, Purpose::Announcement).map(|(address, _, _)| address)
}

pub(crate) fn draft_reply(header: &[u8], whole_message: bool) -> Option<(String, Option<ReplyTarget>)> {
    select_reply(header, whole_message, Purpose::Draft).map(|(address, target, _)| (address, target))
}

/// Older mirrors can persist only a single addr-spec. Never truncate a list for them.
pub(crate) fn maildir_import_reply(header: &[u8], ordered: bool) -> Option<(String, Option<ReplyTarget>, usize)> {
    select_reply(header, true, if ordered { Purpose::Draft } else { Purpose::MaildirImport })
        .filter(|(address, _, _)| address.len() <= MAX_FROM)
}

fn select_reply(header: &[u8], whole_message: bool, purpose: Purpose) -> Option<(String, Option<ReplyTarget>, usize)> {
    let threaded = matches!(purpose, Purpose::Draft | Purpose::MaildirImport);
    let mut fields: [Option<String>; 2] = [None, None]; // From, Reply-To
    let mut list_post = FieldSpan::default();
    let mut earlier_posts = Vec::new();
    let mut sender = FieldSpan::default();
    let mut message_id = FieldSpan::default();
    let mut references = Vec::new();
    let mut in_references = false;
    let mut offset = 0;
    let mut slot = None;
    let mut seen = false;
    let mut terminated = false;
    for line in header.get(..header.len().min(MAX_HEADERS))?.split_inclusive(|&b| b == b'\n') {
        let start = offset;
        offset += line.len();
        let line = line.strip_suffix(b"\n")?;
        let line = line.strip_suffix(b"\r").unwrap_or(line);
        if line.is_empty() {
            terminated = true;
            break;
        }
        if line.iter().any(|&b| (b < 32 && b != b'\t') || b == 127) { return None; }
        let value = if line.starts_with(b" ") || line.starts_with(b"\t") {
            if !seen { return None }
            list_post.extend(start, offset);
            if threaded {
                message_id.extend(start, offset);
                sender.extend(start, offset);
            }
            line
        } else {
            seen = true;
            let colon = line.iter().position(|&b| b == b':')?;
            let name = &line[..colon];
            if name.is_empty() || !name.iter().all(u8::is_ascii_graphic) { return None }
            slot = [b"From".as_slice(), b"Reply-To"].iter().position(|s| name.eq_ignore_ascii_case(s));
            if let Some(i) = slot {
                if fields[i].replace(String::new()).is_some() { return None }
            }
            in_references = threaded && name.eq_ignore_ascii_case(b"References");
            if in_references && !references.is_empty() { references.push(b' '); }
            if name.eq_ignore_ascii_case(b"List-Post") {
                // Android takes one posting address per field, in wire order. Only a new
                // draft or a list-capable import can represent more than one mailbox.
                if purpose == Purpose::Draft {
                    if let Some(previous) = list_post.bytes.take() {
                        if earlier_posts.len() < MAX_MAILBOXES { earlier_posts.push(previous); }
                    }
                }
                list_post.begin(start + colon + 1..offset);
            } else if threaded && name.eq_ignore_ascii_case(b"Message-ID") {
                message_id.begin(start + colon + 1..offset);
            } else if threaded && name.eq_ignore_ascii_case(b"Sender") {
                sender.begin(start + colon + 1..offset);
            }
            &line[colon+1..]
        };
        if in_references { references.extend_from_slice(value); }
        if let Some(i) = slot {
            let field = fields[i].as_mut()?;
            if field.len().checked_add(value.len())? > MAX_FROM { return None }
            field.push_str(std::str::from_utf8(value).ok()?);
        }
    }
    // IMAP supplies a prefix of the full RFC822 message; a missing blank line
    // could hide a later Reply-To. Android stores only serialized header lines.
    if !terminated && (whole_message || header.len() > MAX_HEADERS) { return None }
    let from = match fields[0].as_deref() {
        Some(value) if !value.trim_matches([' ', '\t']).is_empty() => authors(value)?,
        // MimeMessage.getFrom() uses Sender only for absent/empty From. Never
        // promote a malformed From, a second sender, or a historical repair.
        // An absent author is not itself a destination. A complete original may
        // still name its reply desk or list explicitly; never infer To/Cc/Bcc.
        _ if threaded && sender.bytes.is_none() => Vec::new(),
        _ if threaded && !sender.repeated && sender.bytes.as_ref()?.len() <= MAX_FROM => {
            let people = authors(&sender.unfolded(header)?)?;
            if people.len() != 1 { return None; }
            people
        }
        _ => return None,
    };
    // A verified Reply-To is unambiguous even for multiple authors.
    let people = match &fields[1] {
        Some(_) if purpose == Purpose::Announcement => return None,
        // MimeMessage flattens a Reply-To address-list, unlike a From mailbox-list.
        // A well-formed empty group selects nobody; an invalid list aborts the reply.
        Some(raw) => mailboxes(raw, WordField::Author, threaded)?,
        None => Vec::new(),
    };
    let (address, count) = if !people.is_empty() {
        reply_addresses(people, purpose)?
    } else if !earlier_posts.is_empty() {
        // Every field must independently name one mailbox; never publish a partial list.
        if earlier_posts.len() == MAX_MAILBOXES { return None; } // The last field is separate.
        let count = earlier_posts.len() + 1;
        let mut fields = earlier_posts.into_iter().chain(list_post.bytes);
        let mut recipients = list_recipient(&header[fields.next()?])?;
        for span in fields {
            let address = list_recipient(&header[span])?;
            if recipients.len() + 2 + address.len() > MAX_FROM { return None; }
            recipients.push_str(", ");
            recipients.push_str(&address);
        }
        (recipients, count)
    } else {
        if list_post.repeated { return None; }
        match list_post.bytes.map(|span| &header[span]) {
            // The old address-only Maildir repair must not invent a new stored
            // destination based on a later file.
            Some(field) if !posting_disabled(field) => {
                if !threaded { return None; }
                (list_recipient(field)?, 1)
            }
            None if purpose == Purpose::Announcement => return None,
            _ => reply_addresses(from, purpose)?,
        }
    };
    let target = message_id.unfolded(header).and_then(|value| ReplyId::from_message_id(&value)).map(|id| ReplyTarget::direct(id,
        std::str::from_utf8(&references).unwrap_or("")));
    Some((address, target, count))
}

/// A stored route is one already-selected addr-spec, not another header or
/// presentation label. Do not widen it to a display name, list, or prefix.
pub(crate) fn cached_reply(value: &[u8]) -> Option<String> {
    cached_recipients(value, 1)
}

/// A list requires a count captured at import, not a guess about legacy text.
pub(crate) fn cached_recipients(value: &[u8], count: i64) -> Option<String> {
    let count = usize::try_from(count).ok()?;
    if !(1..=MAX_MAILBOXES).contains(&count) || value.len() > MAX_FROM
        || value.iter().any(|b| b.is_ascii_control()) { return None; }
    let raw = std::str::from_utf8(value).ok()?;
    let people = authors(raw)?;
    if people.len() != count { return None; }
    let (address, _) = reply_addresses(people, Purpose::Draft)?;
    (address == raw).then_some(address)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_one_no_posting_field_allows_author_fallback() {
        for (field, allows_author) in [
            ("NO", true),
            ("\r\n\tno (posting not allowed on this list)", true),
            ("NO (nested (note) and escaped \\))", true),
            ("", false), ("N O", false), ("NOPE", false), ("NO (unfinished", false),
            ("NO (see <mailto:other@example.invalid>)", false),
            ("NO\r\n <mailto:list@example.invalid>", false),
            ("NO\r\nList-Post: <mailto:list@example.invalid>", false),
            ("<mailto:list@example.invalid>\r\nList-Post: NO", false),
            ("NO\r\nList-Post: NO", false),
        ] {
            let from = "From: a@example.invalid\r\n";
            let header = format!("{from}List-Post: {field}\r\n");
            let expected = allows_author.then_some("a@example.invalid");
            assert_eq!(direct_reply(header.as_bytes(), false).as_deref(), expected, "{field}");
            let full = format!("{header}Reply-To: desk@example.invalid\r\n\r\n");
            assert_eq!(direct_reply(full.as_bytes(), true).as_deref(), Some("desk@example.invalid"));
        }
        assert!(direct_reply(b"List-Post: NO\r\nFrom: a@a.invalid,b@a.invalid\r\n", false).is_none());
    }

    #[test]
    fn draft_parent_uses_only_one_valid_root_field_and_never_guesses_from_the_body() {
        for (lines, want) in [
            ("", None), ("Message-ID: <root@id>\r\n", Some("<root@id>")),
            ("mEsSaGe-ID: (ignore <wrong@id>)\n\t<a.b.c@[mail]> (end)\n", Some("<a.b.c@[mail]>")),
            ("Message-ID: <a@b> <c@d>\r\n", None),
            ("Message-ID: <a@b>\r\nMessage-Id: <second@id>\r\n comment\r\n", Some("<a@b>")),
            ("Message-ID: not-an-id\r\nMessage-Id: <later@id>\r\n", None),
            ("Message-ID: <a@b>\r\n more\r\n", None),
            ("References: <ancestor@id>\r\nIn-Reply-To: <other@id>\r\n", None),
        ] {
            let fields = format!("From: me@example.invalid\r\n{lines}Reply-To: desk@example.invalid\r\n");
            let raw = format!("{fields}\r\nMessage-ID: <body@id>\r\n");
            for (bytes, whole) in [(fields.as_bytes(), false), (raw.as_bytes(), true)] {
                let (to, parent) = draft_reply(bytes, whole).unwrap();
                assert_eq!(to, "desk@example.invalid");
                assert_eq!(parent.as_ref().map(ReplyTarget::message_id), want);
            }
            assert!(draft_reply(fields.as_bytes(), true).is_none());
        }
        let (_, id) = draft_reply(b"From: a@b.example\r\nMessage-ID: \xff\r\n\r\n", true).unwrap();
        assert!(id.is_none());
    }

    #[test]
    fn draft_ancestry_uses_all_and_only_root_references_in_wire_order() {
        let fields = b"From: a@b.invalid\r\nReferences: (not <fake@id>)<root@id>\r\nSubject: test\nMessage-ID: <parent@id>\nrEfErEnCeS: <second@id>\n\t<third@id>\r\nIn-Reply-To: <wrong@id>\r\n";
        let wire = [fields.as_slice(), b"\r\nReferences: <body@id>\r\n"].concat();
        for (input, whole) in [(fields.as_slice(),false),(wire.as_slice(),true)] {
            let (to,target) = draft_reply(input,whole).unwrap();
            assert_eq!(to,"a@b.invalid");
            assert_eq!(target.unwrap().references().as_deref(),Some("<root@id> <second@id> <third@id> <parent@id>"));
        }
        for bad in [b"<valid@id> broken".as_slice(),b"<first@ok>\xff"] {
            let fields = [b"From: a@b.invalid\nMessage-ID: <p@id>\nReferences: ".as_slice(),bad,b"\n\n"].concat();
            assert_eq!(draft_reply(&fields,true).unwrap().1.unwrap().references().as_deref(),Some("<p@id>"));
        }
    }

    #[test]
    fn a_single_list_route_supplies_only_the_recipient_of_a_new_reply() {
        for (field, want) in [
            ("<mailto:group@example.invalid>", Some("group@example.invalid")),
            ("\r\n\t<mailto:group%2Bdev%40example.invalid>", Some("group+dev@example.invalid")),
            ("<mailto:group@example.invalid?subject=Other&bcc=secret%40example.invalid&body=New&in-reply-to=%3Cwrong%40id%3E>", Some("group@example.invalid")),
            ("<mailto:?to=group%40example.invalid>", Some("group@example.invalid")),
            ("NO", Some("writer@example.invalid")),
            ("<https://example.invalid/>", None),
            ("<mailto:a@example.invalid>, <mailto:b@example.invalid>", None),
            ("<https://lists.example.invalid/post>, <mailto:group%2Bdev%40example.invalid>", Some("group+dev@example.invalid")),
            ("<mailto:group@example.invalid>,\r\n <https://example.invalid/a,b?q=mailto:other>", Some("group@example.invalid")),
            ("<http://a.invalid>, <mailto:group@example.invalid>, <HTTPS://b.invalid> (moderated)", Some("group@example.invalid")),
            ("<mailto:group@example.invalid> (postings are (usually) moderated)", Some("group@example.invalid")),
            ("<mailto:a@example.invalid>, <https://b.invalid>, <mailto:b@example.invalid>", None),
            ("<mailto:a@example.invalid> (see <mailto:b@example.invalid>)", None),
            ("<mailto:a@example.invalid> (unfinished", None),
            ("<https://a.invalid> <mailto:a@example.invalid>", None),
            ("<https://a.invalid>, <mailto:a@example.invalid>,", None),
            ("<https://a.invalid>junk, <mailto:a@example.invalid>", None),
            ("<https:///no-host>, <mailto:a@example.invalid>", None),
            ("<https://a.invalid/<mailto:b@b.invalid>>, <mailto:a@example.invalid>", None),
            ("<other:ignored>, <mailto:a@example.invalid>", None),
            ("<https://a.invalid>, <mailto:a@\r\n b.invalid>", None),
            ("<mailto:a@example.invalid?to=b%40example.invalid>", None),
            ("<mailto:a%0Ab@example.invalid>", None),
            ("<mailto:opaque%zz@example.invalid>", None),
            ("NO\r\nList-Post: <mailto:b@example.invalid>", None),
        ] {
            let headers = format!("From: writer@example.invalid\r\nList-Post: {field}\r\nMessage-ID: <true@original>\r\n");
            let wire = format!("{headers}\r\nList-Post: <mailto:fake@body.invalid>\r\n");
            for (source, whole) in [(headers.as_bytes(), false), (wire.as_bytes(), true)] {
                let draft = draft_reply(source, whole);
                assert_eq!(draft.as_ref().map(|(to, _)| to.as_str()), want, "{field}");
                if field != "NO" {
                    assert_eq!(direct_reply(source, whole), None, "old address repair: {field}");
                }
                if let Some((_, target)) = draft {
                    assert_eq!(target.unwrap().message_id(), "<true@original>");
                }
            }
        }
    }

    #[test]
    fn repeated_post_fields_seed_an_ordered_draft_only_from_the_complete_original() {
        let raw = "From: writer@example.invalid\r\nList-Post: <mailto:one@example.invalid>\r\nList-Post: <https://list.invalid/two>,\r\n <mailto:two%2Blist%40example.invalid?bcc=blind%40example.invalid>\r\nList-Post: <mailto:one@example.invalid>\r\nMessage-ID: <parent@id>\r\n";
        let full = format!("{raw}\r\nList-Post: <mailto:body@example.invalid>\r\n");
        for (source, whole) in [(raw.as_bytes(), false), (full.as_bytes(), true)] {
            let (to, target) = draft_reply(source, whole).unwrap();
            assert_eq!(to, "one@example.invalid, two+list@example.invalid, one@example.invalid");
            assert_eq!(target.unwrap().message_id(), "<parent@id>");
            assert!(direct_reply(source, whole).is_none());
        }
        assert!(maildir_import_reply(full.as_bytes(), false).is_none());
        assert!(draft_reply(raw.as_bytes(), true).is_none()); // Partial IMAP header.
        for bad in ["NO", "<https://list.invalid>", "<mailto:a@example.invalid>, <mailto:b@example.invalid>"] {
            let mixed = raw.replace("<mailto:one@example.invalid>", bad);
            assert!(draft_reply(mixed.as_bytes(), false).is_none());
            let explicit = format!("Reply-To: alternate@example.invalid\r\n{mixed}");
            assert_eq!(draft_reply(explicit.as_bytes(), false).unwrap().0, "alternate@example.invalid");
        }
    }

    #[test]
    fn a_repeated_list_cannot_exceed_the_original_header_mailbox_budget() {
        let mut raw = String::from("From: poster@example.invalid\r\n");
        let field = "List-Post: <mailto:a@example.invalid>\r\n";
        raw.push_str(&field.repeat(MAX_MAILBOXES));
        assert_eq!(draft_reply(raw.as_bytes(), false).unwrap().0.split(", ").count(), MAX_MAILBOXES);
        raw.push_str(field);
        assert!(draft_reply(raw.as_bytes(), false).is_none());
        raw.push_str("Reply-To: primary@example.invalid\r\n");
        assert_eq!(draft_reply(raw.as_bytes(), false).unwrap().0, "primary@example.invalid");
    }

    #[test]
    fn sender_recovery_requires_one_verified_original_and_never_upgrades_a_cached_route() {
        for (fields, want) in [
            ("Sender: a@example.invalid\r\n", Some("a@example.invalid")),
            ("Sender: a@example.invalid\r\nSender: a@example.invalid\r\n", None),
            ("Sender: a@example.invalid, b@example.invalid\r\n", None),
            ("Sender: broken <\r\n", None),
            ("From:\r\nFrom:\r\nSender: a@example.invalid\r\n", None),
            ("", None),
        ] {
            let head = format!("{fields}List-Post: NO\r\n");
            let full = format!("{head}\r\nSender: body@example.invalid\r\n");
            for (source, whole) in [(head.as_bytes(), false), (full.as_bytes(), true)] {
                assert_eq!(draft_reply(source, whole).map(|(to, _)| to).as_deref(), want);
                assert_eq!(direct_reply(source, whole), None);
            }
            assert_eq!(announcement_reply(full.as_bytes()), None);
        }
    }

    #[test]
    fn authorless_original_uses_only_an_explicit_reply_destination() {
        for from in ["", "From: \r\n \t\r\n"] {
            for (field, expected) in [
                ("Reply-To: Replies <desk@example.invalid>\r\n", Some("desk@example.invalid")),
                ("List-Post: <mailto:list@example.invalid>\r\n", Some("list@example.invalid")),
                ("List-Post: NO\r\n", None), ("", None),
            ] {
                let head = format!("{from}{field}To: inbox@example.invalid\r\nBcc: hidden@example.invalid\r\n");
                let full = format!("{head}\r\nReply-To: body@example.invalid\r\n");
                for (source, whole) in [(head.as_bytes(), false), (full.as_bytes(), true)] {
                    assert_eq!(draft_reply(source, whole).map(|r| r.0).as_deref(), expected);
                    assert_eq!(direct_reply(source, whole), None);
                }
                assert_eq!(maildir_import_reply(full.as_bytes(), false).map(|r| r.0).as_deref(), expected);
                assert_eq!(announcement_reply(full.as_bytes()), None);
            }
        }
        for bad in ["From: invalid <\r\n", "From:\r\nFrom:\r\n", "Sender: invalid <\r\n",
                    "Sender: a@b.invalid\r\nSender: c@d.invalid\r\n"] {
            assert!(draft_reply(format!("{bad}Reply-To: desk@example.invalid\r\n").as_bytes(), false).is_none());
        }
    }

    #[test]
    fn original_reply_to_is_an_ordered_list_but_legacy_mirrors_remain_one_address() {
        let field = "From: author@example.invalid\r\nMessage-ID: <parent@id>\r\nReply-To: ";
        let list = "\"West, desk\" <\"a,b\"@example.invalid>,\r\n second@example.invalid, second@example.invalid";
        let raw = format!("{field}{list}\r\nBcc: blind@example.invalid\r\n");
        for (header, whole) in [(raw.clone(), false), (format!("{raw}\r\nReply-To: body@invalid"), true)] {
            let (to, parent) = draft_reply(header.as_bytes(), whole).unwrap();
            assert_eq!(to, "\"a,b\"@example.invalid, second@example.invalid, second@example.invalid");
            assert_eq!(parent.unwrap().message_id(), "<parent@id>");
            assert!(direct_reply(header.as_bytes(), whole).is_none());
            assert!(maildir_import_reply(header.as_bytes(), false).is_none());
        }
        for bad in ["", "a@b.invalid,", "a@b.invalid, broken <", "broken, a@b.invalid",
                    "a@b.invalid\r\nReply-To: b@c.invalid"] {
            assert!(draft_reply(format!("{field}{bad}\r\n\r\n").as_bytes(), true).is_none());
        }
    }

    #[test]
    fn only_complete_originals_can_select_group_members_or_skip_empty_groups() {
        for (reply, expected) in [
            ("Solo: first@example.invalid;", Some("first@example.invalid")),
            ("Nobody:;, Also empty:;", Some("writer@example.invalid")),
            ("Team: ok@example.invalid, broken <;", None),
            ("Missing end: ok@example.invalid", None),
            ("Team: ok@example.invalid; stray", None),
        ] {
            let header = format!("From: writer@example.invalid\r\nReply-To: {reply}\r\n\r\n");
            assert_eq!(draft_reply(header.as_bytes(), true).map(|r| r.0).as_deref(), expected);
            assert!(direct_reply(header.as_bytes(), true).is_none());
            assert!(announcement_reply(header.as_bytes()).is_none());
            assert!(cached_reply(reply.as_bytes()).is_none());
        }
    }

    #[test]
    fn stored_route_must_remain_an_exact_single_addr_spec() {
        assert_eq!(cached_reply(br#""a  b"@example.invalid"#).as_deref(), Some(r#""a  b"@example.invalid"#));
        for text in ["Other <a@example.invalid>", "a@example.invalid, b@example.invalid",
            " a@example.invalid", "a@example.invalid\r\nBcc: b@example.invalid", ""] {
            assert!(cached_reply(text.as_bytes()).is_none());
        }
    }
    #[test]
    fn only_canonical_lists_with_the_ingested_count_can_be_reopened() {
        let to = r#""a, b"@example.invalid, xy@example.invalid, xy@example.invalid"#;
        let raw = format!("Reply-To: {to}\r\n\r\n");
        let (selected, _, count) = maildir_import_reply(raw.as_bytes(), true).unwrap();
        assert_eq!((selected.as_str(), count), (to, 3));
        assert_eq!(cached_recipients(selected.as_bytes(), count as i64).as_deref(), Some(to));
        for count in [-1, 0, 1, 2, 4, i64::MAX] {
            assert!(cached_recipients(to.as_bytes(), count).is_none());
        }
        for raw in ["a@b.invalid,b@b.invalid", "a@b.invalid, <b@b.invalid>",
            "a@b.invalid, Group: b@b.invalid;", "A <a@b.invalid>, b@b.invalid",
            "a@b.invalid, b@b.invalid\r\nBcc: hidden@b.invalid"] {
            assert!(cached_recipients(raw.as_bytes(), 2).is_none());
        }
    }

    #[test]
    fn multiple_authors_require_an_explicit_unambiguous_reply_to() {
        let authors = "From: a@a.invalid, b@b.invalid\r\nSender: a@a.invalid\r\n";
        assert!(direct_reply(format!("{authors}\r\n").as_bytes(), true).is_none());
        assert_eq!(direct_reply(format!("{authors}Reply-To: team@a.invalid\r\n\r\n").as_bytes(), true).as_deref(), Some("team@a.invalid"));
    }
    #[test]
    fn never_falls_back_from_malformed_or_unresolved_routing() {
        for tail in ["Reply-To: two@a.invalid, two@b.invalid\r\n","Reply-To: bad\r\n",
            "List-Post: <mailto:list@example.invalid>\r\n", "Reply-To: ok@a.invalid\r\nReply-To: bad\r\n",
            "Reply-To : bad\r\n", "broken\r\n"] {
            let header = format!("From: source@a.invalid\r\n{tail}\r\n");
            assert!(direct_reply(header.as_bytes(), true).is_none());
        }
        let raw = b"From: A <author@example.invalid>\r\nReply-To:\r\n Reply <reply@example.invalid>\r\nBcc: blind@example.invalid\r\n\r\nFrom: fake@else.invalid";
        assert_eq!(direct_reply(raw, true).as_deref(), Some("reply@example.invalid"));
        assert_eq!(direct_reply(b"From: a@a.invalid\r\n", false).as_deref(), Some("a@a.invalid"));
        assert!(direct_reply(b"From: a@a.invalid\r\n", true).is_none());
    }
}
