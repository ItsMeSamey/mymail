//! Read-only incremental fetch on an authenticated, TLS-verified IMAP stream.
//! The session owner sets I/O deadlines. Commit checkpoint and messages atomically.
use std::io::{self, BufRead, BufReader, Read, Write};
#[path = "imap_reconcile.rs"]
pub mod reconcile;
#[path = "imap_seek.rs"]
mod seek;

#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub struct Checkpoint {
    pub uid_validity: u32,
    pub through_uid: u32,
}
#[derive(Debug)]
pub struct Message {
    pub uid: u32,
    pub flags: u8,
    pub body: Vec<u8>,
    pub body_complete: bool,
    pub date_ms: Option<i64>,
}
#[derive(Debug)]
pub struct Page {
    pub uid_validity: u32,
    pub through_uid: u32,
    pub caught_up: bool,
    pub messages: Vec<Message>,
}
fn invalid() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "Invalid IMAP response")
}
fn number(s: &[u8]) -> io::Result<u32> {
    if s.is_empty() || !s.iter().all(u8::is_ascii_digit) {
        return Err(invalid());
    }
    std::str::from_utf8(s)
        .map_err(|_| invalid())?
        .parse()
        .map_err(|_| invalid())
}
fn trim(mut s: &[u8]) -> &[u8] {
    while s.first() == Some(&b' ') {
        s = &s[1..];
    }
    s
}
fn word<'a>(s: &mut &'a [u8]) -> &'a [u8] {
    let rest = trim(s);
    let end = rest
        .iter()
        .position(|c| matches!(c, b' ' | b'(' | b')'))
        .unwrap_or(rest.len());
    *s = &rest[end..];
    &rest[..end]
}
fn consume(s: &mut &[u8], c: u8) -> io::Result<()> {
    *s = trim(s).strip_prefix(&[c]).ok_or_else(invalid)?;
    Ok(())
}
const BODY_LIMIT: usize = 1024 * 1024;
// One extra byte distinguishes a complete exact-limit body from a partial response.
const PROBE_LIMIT: usize = BODY_LIMIT + 1;
const HEADER_LIMIT: usize = 64 * 1024;
struct Wire<'a, S> {
    reader: &'a mut BufReader<S>,
    lines_left: u16,
    text_left: usize,
    body_left: usize,
}
impl<S: Read + Write> Wire<'_, S> {
    fn line(&mut self) -> io::Result<Vec<u8>> {
        self.lines_left = self.lines_left.checked_sub(1).ok_or_else(invalid)?;
        let mut line = Vec::new();
        loop {
            let bytes = self.reader.fill_buf()?;
            if bytes.is_empty() {
                return Err(io::ErrorKind::UnexpectedEof.into());
            }
            let lf = bytes.iter().position(|c| *c == b'\n');
            let take = lf.map_or(bytes.len(), |n| n + 1);
            if take > 65536 - line.len() {
                return Err(invalid());
            }
            self.text_left = self.text_left.checked_sub(take).ok_or_else(invalid)?;
            line.extend_from_slice(&bytes[..take]);
            self.reader.consume(take);
            if lf.is_some() {
                if !line.ends_with(b"\r\n") {
                    return Err(invalid());
                }
                line.truncate(line.len() - 2);
                return Ok(line);
            }
        }
    }
    fn literal(&mut self, len: usize) -> io::Result<(Vec<u8>, bool)> {
        if len > PROBE_LIMIT || len > self.body_left { return Err(invalid()); }
        self.body_left -= len;
        if len <= BODY_LIMIT {
            let mut bytes = vec![0; len];
            self.reader.read_exact(&mut bytes)?;
            return Ok((bytes, true));
        }

        // The extra probe octet already proves a partial fetch. Keep only the
        // header window and drain exactly the rest of this literal, leaving any
        // read-ahead for its closing syntax and subsequent records untouched.
        let mut prefix = vec![0; HEADER_LIMIT];
        self.reader.read_exact(&mut prefix)?;
        let mut remaining = len - prefix.len();
        while remaining != 0 {
            let available = match self.reader.fill_buf() {
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                other => other?,
            };
            if available.is_empty() { return Err(io::ErrorKind::UnexpectedEof.into()); }
            let take = remaining.min(available.len());
            self.reader.consume(take);
            remaining -= take;
        }
        Ok((header_only(&prefix), false))
    }
}
fn status(line: &[u8], tag: &[u8]) -> io::Result<bool> {
    let mut s = line;
    let first = word(&mut s);
    let second = word(&mut s);
    use mail_backend::imap::acknowledgement::{completion, Completion};
    match completion(first != b"*", first == tag, second.eq_ignore_ascii_case(b"OK")) {
        Completion::Accepted => Ok(true),
        Completion::Rejected => Err(io::Error::other("IMAP command refused")),
        Completion::Untagged if !second.eq_ignore_ascii_case(b"BYE") => Ok(false),
        _ => Err(invalid()),
    }
}
#[test]
fn desktop_completion_is_exact_and_does_not_ignore_foreign_tags_or_bye() {
    assert!(status(b"M2 oK selected", b"M2").unwrap());
    assert!(!status(b"* 1 EXISTS", b"M2").unwrap());
    assert_eq!(status(b"M2 NO refused", b"M2").unwrap_err().to_string(), "IMAP command refused");
    for line in [b"m2 OK".as_slice(), b"M3 OK", b"* BYE closing"] {
        assert_eq!(status(line, b"M2").unwrap_err().kind(), io::ErrorKind::InvalidData);
    }
}

fn response_code(line: &[u8], epoch: &mut Option<u32>, next: &mut Option<u32>) -> io::Result<()> {
    let mut s = line;
    word(&mut s);
    if !word(&mut s).eq_ignore_ascii_case(b"OK") {
        return Ok(());
    }
    let Some(s) = trim(s).strip_prefix(b"[") else {
        return Ok(());
    };
    let end = s.iter().position(|c| *c == b']').ok_or_else(invalid)?;
    let mut code = &s[..end];
    let name = word(&mut code);
    if name.eq_ignore_ascii_case(b"UIDNOTSTICKY") {
        return Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "Mailbox has no persistent UIDs",
        ));
    }
    let slot = if name.eq_ignore_ascii_case(b"UIDVALIDITY") {
        epoch
    } else if name.eq_ignore_ascii_case(b"UIDNEXT") {
        next
    } else {
        return Ok(());
    };
    let n = number(word(&mut code))?;
    if n == 0 || !trim(code).is_empty() || slot.is_some_and(|old| old != n) {
        return Err(invalid());
    }
    *slot = Some(n);
    Ok(())
}

fn read_flags(s: &mut &[u8]) -> io::Result<u8> {
    use super::maildir::{DRAFT, FLAGGED, PASSED, REPLIED, SEEN, TRASHED};
    consume(s, b'(')?;
    let mut result = 0;
    loop {
        if trim(s).starts_with(b")") {
            consume(s, b')')?;
            return Ok(result);
        }
        let f = word(s);
        if f.is_empty() {
            return Err(invalid());
        }
        for (name, mask) in [
            (b"\\Seen".as_slice(), SEEN),
            (b"\\Answered", REPLIED),
            (b"\\Flagged", FLAGGED),
            (b"\\Draft", DRAFT),
            (b"\\Deleted", TRASHED),
            (b"$Forwarded", PASSED),
        ] {
            if f.eq_ignore_ascii_case(name) {
                result |= mask;
            }
        }
    }
}
fn quoted(s: &mut &[u8]) -> io::Result<Vec<u8>> {
    consume(s, b'"')?;
    let mut value = Vec::new();
    let mut chars = s.iter();
    while let Some(&c) = chars.next() {
        match c {
            b'"' => {
                *s = chars.as_slice();
                return Ok(value);
            }
            b'\\' => value.push(
                *chars
                    .next()
                    .filter(|c| matches!(c, b'"' | b'\\'))
                    .ok_or_else(invalid)?,
            ),
            _ => value.push(c),
        }
    }
    Err(invalid())
}
struct Record {
    seq: u32,
    uid: Option<u32>,
    flags: Option<u8>,
    message: Option<Message>,
}
fn record<S: Read + Write>(wire: &mut Wire<S>, line: &[u8]) -> io::Result<Option<Record>> {
    let mut s = line;
    word(&mut s);
    let seq = word(&mut s);
    if !word(&mut s).eq_ignore_ascii_case(b"FETCH") {
        return Ok(None);
    }
    let seq = number(seq)?;
    if seq == 0 {
        return Err(invalid());
    }
    consume(&mut s, b'(')?;
    let mut uid = None;
    let mut flags = None;
    let mut body = None;
    let mut internal_date = None;
    let mut continuation: Vec<u8>;
    loop {
        if trim(s).starts_with(b")") {
            consume(&mut s, b')')?;
            if !trim(s).is_empty() {
                return Err(invalid());
            }
            break;
        }
        let field = word(&mut s);
        if field.eq_ignore_ascii_case(b"UID") && uid.is_none() {
            uid = Some(number(word(&mut s))?);
        } else if field.eq_ignore_ascii_case(b"FLAGS") && flags.is_none() {
            flags = Some(read_flags(&mut s)?);
        } else if field.eq_ignore_ascii_case(b"INTERNALDATE") && internal_date.is_none() {
            internal_date = Some(super::message_date::internal_date_ms(&quoted(&mut s)?));
        } else if (field.eq_ignore_ascii_case(b"BODY[]<0>")
            || field.eq_ignore_ascii_case(b"BODY[]"))
            && body.is_none()
        {
            if trim(s).starts_with(b"\"") {
                let bytes = quoted(&mut s)?;
                wire.body_left = wire
                    .body_left
                    .checked_sub(bytes.len())
                    .ok_or_else(invalid)?;
                body = Some((bytes, true));
            } else {
                let n = trim(s)
                    .strip_prefix(b"{")
                    .and_then(|v| v.strip_suffix(b"}"))
                    .ok_or_else(invalid)?;
                body = Some(wire.literal(number(n)? as usize)?);
                continuation = wire.line()?;
                s = &continuation;
            }
        } else if field.eq_ignore_ascii_case(b"MODSEQ") {
            consume(&mut s, b'(')?;
            let n = word(&mut s);
            if n.is_empty() || !n.iter().all(u8::is_ascii_digit) {
                return Err(invalid());
            }
            consume(&mut s, b')')?;
        } else {
            return Err(invalid());
        }
    }
    if uid == Some(0) {
        return Err(invalid());
    }
    let message = match body {
        Some((body, body_complete)) => {
            Some(Message {
                uid: uid.ok_or_else(invalid)?,
                flags: flags.ok_or_else(invalid)?,
                date_ms: super::message_date::header_date_ms(&body).or(internal_date.flatten()),
                body,
                body_complete,
            })
        }
        None => None,
    };
    Ok(Some(Record {
        seq,
        uid,
        flags,
        message,
    }))
}

// Retain a bounded header, never the start of a body. A header block itself
// exceeding the bound is unavailable rather than potentially exposed as body text.
fn header_only(bytes: &[u8]) -> Vec<u8> {
    let header = &bytes[..bytes.len().min(HEADER_LIMIT)];
    if header.starts_with(b"\r\n") {
        return b"\r\n".to_vec();
    }
    if header.starts_with(b"\n") {
        return b"\n".to_vec();
    }
    for (i, b) in header.iter().enumerate() {
        if *b != b'\n' {
            continue;
        }
        if header[i + 1..].starts_with(b"\r\n") {
            return header[..i + 3].to_vec();
        }
        if header[i + 1..].starts_with(b"\n") {
            return header[..i + 2].to_vec();
        }
    }
    Vec::new()
}

#[test]
fn probe_drain_consumes_only_the_declared_literal_and_never_accepts_a_short_read() {
    let mut bytes = b"Subject: synthetic\r\n\r\n".to_vec();
    bytes.resize(PROBE_LIMIT, 33);
    bytes.extend_from_slice(b")\r\n");
    for truncate in [true, false] {
        let mut input = bytes.clone();
        if truncate { input.truncate(PROBE_LIMIT - 1); }
        let mut reader = BufReader::with_capacity(509, io::Cursor::new(input));
        let mut wire = Wire { reader: &mut reader, lines_left: 1, text_left: 8, body_left: PROBE_LIMIT };
        let literal = wire.literal(PROBE_LIMIT);
        if truncate {
            assert_eq!(literal.unwrap_err().kind(), io::ErrorKind::UnexpectedEof);
        } else {
            assert_eq!(literal.unwrap(), (b"Subject: synthetic\r\n\r\n".to_vec(), false));
            assert_eq!(wire.line().unwrap(), b")");
        }
        assert_eq!(wire.body_left, 0);
    }
}

struct Selected {
    epoch: u32,
    next: u32,
    exists: Option<u32>,
}
fn examine<S: Read + Write>(
    wire: &mut Wire<'_, S>,
    mailbox: &str,
    tag: &str,
) -> io::Result<Selected> {
    if mailbox.is_empty() || mailbox.len() > 4096 || mailbox.chars().any(char::is_control) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "Invalid IMAP wire mailbox name",
        ));
    }
    let send = wire.reader.get_mut();
    let escaped = mailbox.replace('\\', "\\\\").replace('"', "\\\"");
    write!(send, "{tag} EXAMINE \"{escaped}\"\r\n")?;
    send.flush()?;
    let (mut epoch, mut next, mut exists) = (None, None, None);
    loop {
        let line = wire.line()?;
        let done = status(&line, tag.as_bytes())?;
        response_code(&line, &mut epoch, &mut next)?;
        update_count(&line, &mut exists)?;
        if done {
            break;
        }
    }
    Ok(Selected {
        epoch: epoch.ok_or_else(invalid)?,
        next: next.ok_or_else(invalid)?,
        exists,
    })
}

/// Keep authentication and page read-ahead in one buffer across calls. On I/O
/// or protocol failure discard the session: unread response bytes may remain.
pub fn fetch_buffered_page<S: Read + Write>(
    stream: &mut BufReader<S>,
    mailbox: &str,
    checkpoint: Option<Checkpoint>,
) -> io::Result<Page> {
    let mut wire = Wire {
        reader: stream,
        lines_left: 4096,
        text_left: 4 * 1024 * 1024,
        body_left: 32 * PROBE_LIMIT,
    };
    let Selected {
        epoch: uid_validity,
        next,
        mut exists,
    } = examine(&mut wire, mailbox, "M1")?;
    let mut epoch = Some(uid_validity);
    let last = next - 1;
    let prev = checkpoint
        .filter(|c| c.uid_validity == uid_validity)
        .map_or(0, |c| c.through_uid);
    if prev > last {
        return Err(invalid());
    }
    let pending = last - prev;
    let mut page = Page {
        uid_validity,
        through_uid: last,
        caught_up: true,
        messages: Vec::new(),
    };
    if pending == 0 || exists == Some(0) {
        return Ok(page);
    }
    // Dense normal delivery requires no discovery round trip. Sparse histories and
    // large empty UID intervals must not walk millions of tombstoned integers.
    let mut discover =
        exists.is_some_and(|count| pending > 1024 && pending > count.saturating_mul(4));
    loop {
        let (start, end) = if discover {
            let Some(range) = seek::range(
                &mut wire,
                exists.ok_or_else(invalid)?,
                prev,
                last,
                uid_validity,
            )?
            else {
                return Ok(page);
            };
            range
        } else {
            (prev + 1, prev.saturating_add(32).min(last))
        };
        let send = wire.reader.get_mut();
        write!(
            send,
            "M2 UID FETCH {start}:{end} (UID FLAGS INTERNALDATE BODY.PEEK[]<0.{PROBE_LIMIT}>)\r\n"
        )?;
        send.flush()?;
        loop {
            let line = wire.line()?;
            let done = status(&line, b"M2")?;
            response_code(&line, &mut epoch, &mut None)?;
            update_count(&line, &mut exists)?;
            if done {
                break;
            }
            if let Some(message) = record(&mut wire, &line)?.and_then(|r| r.message) {
                if page.messages.len() >= 32
                    || !(start..=end).contains(&message.uid)
                    || page.messages.iter().any(|old| old.uid == message.uid)
                {
                    return Err(invalid());
                }
                page.messages.push(message);
            }
        }
        if !discover && page.messages.is_empty() && exists.is_some() && pending > 1024 && end < last
        {
            discover = true;
            continue;
        }
        page.messages.sort_unstable_by_key(|m| m.uid);
        page.through_uid = end;
        page.caught_up = end == last;
        return Ok(page);
    }
}

fn update_count(line: &[u8], exists: &mut Option<u32>) -> io::Result<()> {
    let mut s = line;
    if word(&mut s) != b"*" {
        return Ok(());
    }
    let n = word(&mut s);
    let kind = word(&mut s);
    if kind.eq_ignore_ascii_case(b"EXISTS") {
        *exists = Some(number(n)?);
    } else if kind.eq_ignore_ascii_case(b"EXPUNGE") {
        let seq = number(n)?;
        if seq == 0 || exists.is_some_and(|n| seq > n) {
            return Err(invalid());
        }
        *exists = exists.and_then(|n| n.checked_sub(1));
    }
    Ok(())
}

#[cfg(test)]
#[path = "imap_tests.rs"]
mod tests;

#[cfg(test)]
#[test]
fn retained_buffer_preserves_read_ahead_across_pages() {
    use std::io::Cursor;
    struct Script<'a> {
        reply: Cursor<&'a [u8]>,
        commands: Vec<u8>,
    }
    impl Read for Script<'_> {
        fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
            self.reply.read(b)
        }
    }
    impl Write for Script<'_> {
        fn write(&mut self, b: &[u8]) -> io::Result<usize> {
            self.commands.write(b)
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }
    let wire=b"* OK [UIDVALIDITY 7] v\r\n* OK [UIDNEXT 34] n\r\nM1 OK first\r\nM2 OK empty\r\n* 1 EXISTS\r\n* OK [UIDVALIDITY 7] v\r\n* OK [UIDNEXT 34] n\r\nM1 OK again\r\n* 1 FETCH (UID 33 BODY[]<0> {2}\r\nok FLAGS ())\r\nM2 OK done\r\n";
    let mut reader = BufReader::new(Script {
        reply: Cursor::new(wire),
        commands: Vec::new(),
    });
    let first = fetch_buffered_page(&mut reader, "INBOX", None).unwrap();
    assert_eq!((first.through_uid, first.caught_up), (32, false));
    assert!(!reader.buffer().is_empty());
    let second = fetch_buffered_page(
        &mut reader,
        "INBOX",
        Some(Checkpoint {
            uid_validity: first.uid_validity,
            through_uid: first.through_uid,
        }),
    )
    .unwrap();
    assert!(second.caught_up);
    assert!(second.messages[0].body_complete);
    assert_eq!(second.messages[0].body, b"ok");
}
