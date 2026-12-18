//! MessageBuilder envelope/header construction. Inputs contain no provider or
//! account handles; the caller supplies time and a generated Message-ID.
use alloc::{format, string::String, vec::Vec};
use crate::{compose_recipients::RecipientEntry, draft::{ReplyId, ReplyTarget}, mailbox};

pub struct HeaderInput<'a> {
    pub from: &'a RecipientEntry,
    pub to: &'a [RecipientEntry],
    pub cc: &'a [RecipientEntry],
    pub bcc: &'a [RecipientEntry],
    pub reply_to: &'a [RecipientEntry],
    pub subject: &'a str,
    pub user_agent: Option<&'a str>,
    pub thread: Option<&'a ReplyTarget>,
    pub message_id: &'a ReplyId,
    pub sent_unix_seconds: i64,
    pub utc_offset_minutes: i16,
    pub hide_time_zone: bool,
    pub request_read_receipt: bool,
    pub is_draft: bool,
    pub pgp_inline: bool,
}
#[derive(Clone, PartialEq, Eq)]
pub struct Header { name: &'static str, value: String }
impl Header {
    pub fn name(&self) -> &'static str { self.name }
    pub fn value(&self) -> &str { &self.value }
}
pub struct MessageHeaders {
    pub fields: Vec<Header>,
    pub draft: bool,
    pub draft_openpgp_inline: bool,
}

/// Outgoing values, not a source message or a draft's own Message-ID.
/// None omits only that field; Some("") is an explicitly present empty value.
struct ThreadHeaders {
    in_reply_to: Option<String>,
    references: Option<String>,
}

impl ThreadHeaders {
    fn generated(target: &ReplyTarget) -> Self {
        Self {
            in_reply_to: Some(String::from(target.message_id())),
            references: target.references().map(|chain| chain.into_owned()),
        }
    }

    fn fields(self) -> impl Iterator<Item = Header> {
        [("In-Reply-To", self.in_reply_to), ("References", self.references)]
            .into_iter().filter_map(|(name, value)| value.map(|value| Header { name, value }))
    }
}

impl MessageHeaders {
    /// Session values are already final. Keep their position after Message-ID
    /// and move, rather than clone, the other fields into the MIME request.
    /// Both plain and provider requests still pass through assemble validation.
    pub(super) fn into_session_fields(self, in_reply_to: Option<&str>, references: Option<&str>)
        -> Vec<super::Header>
    {
        let thread = ThreadHeaders {
            in_reply_to: in_reply_to.map(String::from),
            references: references.map(String::from),
        };
        self.fields.into_iter().chain(thread.fields())
            .map(|Header { name, value }| super::Header { name: String::from(name), value })
            .collect()
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HeaderError { Injection, InvalidMailbox, InvalidDate, LineTooLong, InvalidMessageId }

pub fn build(input: HeaderInput<'_>) -> Result<MessageHeaders, HeaderError> {
    let mut fields = Vec::new();
    push(&mut fields, "Date", date(input.sent_unix_seconds, input.utc_offset_minutes, input.hide_time_zone)?)?;
    let from = address(input.from, !input.is_draft)?;
    push(&mut fields, "From", from.clone())?;
    for (name, values) in [("To", input.to), ("CC", input.cc), ("BCC", input.bcc)] {
        if !values.is_empty() { push(&mut fields, name, addresses(values, !input.is_draft)?)?; }
    }
    // MessageCompose unfolds the subject; do it here as well so callers cannot
    // accidentally bypass the builder's subject policy.
    let subject = crate::compose_envelope::unfold_subject(input.subject);
    clean(&subject)?;
    push(&mut fields, "Subject", encoded(&subject, 9))?;
    if input.request_read_receipt {
        for name in ["Disposition-Notification-To", "X-Confirm-Reading-To", "Return-Receipt-To"] {
            push(&mut fields, name, from.clone())?;
        }
    }
    if let Some(agent) = input.user_agent.filter(|value| !value.is_empty()) {
        clean(agent)?;
        push(&mut fields, "User-Agent", encoded(agent, 12))?;
    }
    if !input.reply_to.is_empty() { push(&mut fields, "Reply-to", addresses(input.reply_to, !input.is_draft)?)?; }
    if let Some(thread) = input.thread {
        for field in ThreadHeaders::generated(thread).fields() {
            push(&mut fields, field.name, field.value)?;
        }
    }
    if !input.message_id.as_str().is_ascii() { return Err(HeaderError::InvalidMessageId); }
    push(&mut fields, "Message-ID", String::from(input.message_id.as_str()))?;
    Ok(MessageHeaders { fields, draft: input.is_draft, draft_openpgp_inline: input.is_draft && input.pgp_inline })
}
fn clean(value: &str) -> Result<(), HeaderError> {
    if value.chars().any(|c| (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')) {
        Err(HeaderError::Injection)
    } else { Ok(()) }
}
fn address(entry: &RecipientEntry, require_deliverable: bool) -> Result<String, HeaderError> {
    clean(&entry.address)?;
    // Address.toEncodedString() preserves incomplete tokens when persisting a
    // draft. Keep that spelling without admitting it to a delivery envelope.
    // Header injection checks above apply equally to both paths.
    if require_deliverable {
        let units: Vec<u16> = entry.address.encode_utf16().collect();
        mailbox::parse(&units, mailbox::Config::RELAXED, |_, _, _| ())
            .map_err(|_| HeaderError::InvalidMailbox)?;
    }
    let Some(name) = entry.name.as_deref().filter(|value| !value.trim().is_empty()) else { return Ok(entry.address.clone()); };
    clean(name)?;
    let display = if name.is_ascii() && name.len() <= 70 {
        if name.bytes().all(|b| b.is_ascii_alphanumeric() || b" !#$%&'*+-/=?^_`{|}~".contains(&b)) {
            String::from(name)
        } else {
            let mut quoted = String::from("\"");
            for c in name.chars() {
                if matches!(c, '"' | '\\') { quoted.push('\\'); }
                quoted.push(c);
            }
            quoted.push('"'); quoted
        }
    } else { encoded(name, 6) };
    Ok(format!("{display} <{}>", entry.address))
}
fn addresses(entries: &[RecipientEntry], require_deliverable: bool) -> Result<String, HeaderError> {
    let mut output = String::new();
    let mut column = 0;
    for entry in entries {
        let item = address(entry, require_deliverable)?;
        if !output.is_empty() {
            if column + 2 + item.len() + 1 > 78 {
                output.push_str(",\r\n "); column = 1;
            } else { output.push_str(", "); column += 2; }
        }
        output.push_str(&item);
        column = item.rsplit_once("\r\n").map_or(column + item.len(), |(_, last)| last.len());
    }
    Ok(output)
}
fn encoded(value: &str, used: i32) -> String {
    let units: Vec<u16> = value.encode_utf16().collect();
    crate::mime_words::encode_words(&units, used).unwrap_or_else(|| String::from(value))
}

fn push(fields: &mut Vec<Header>, name: &'static str, value: String) -> Result<(), HeaderError> {
    let mut lines = value.split("\r\n");
    let first = lines.next().unwrap_or("");
    clean(first)?;
    if first.len() + name.len() + 2 > 998 { return Err(HeaderError::LineTooLong); }
    for line in lines {
        if !line.starts_with([' ', '\t']) { return Err(HeaderError::Injection); }
        clean(line)?;
        if line.len() > 998 { return Err(HeaderError::LineTooLong); }
    }
    fields.push(Header { name, value }); Ok(())
}
fn date(seconds: i64, offset: i16, hide: bool) -> Result<String, HeaderError> {
    if !(-1439..=1439).contains(&offset) { return Err(HeaderError::InvalidDate); }
    let offset = if hide { 0 } else { offset };
    let seconds = seconds.checked_add(i64::from(offset) * 60).ok_or(HeaderError::InvalidDate)?;
    let days = seconds.div_euclid(86400);
    // Gregorian civil date conversion, with bounded year for RFC 5322 output.
    let z = days.checked_add(719468).ok_or(HeaderError::InvalidDate)?;
    let era = z.div_euclid(146097);
    let doe = z.rem_euclid(146097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let year = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = mp + if mp < 10 { 3 } else { -9 };
    let year = year + i64::from(month <= 2);
    if !(1900..=9999).contains(&year) { return Err(HeaderError::InvalidDate); }
    let clock = seconds.rem_euclid(86400);
    let weekdays = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"];
    let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
    let zone = i32::from(offset).abs();
    Ok(format!("{}, {:02} {} {:04} {:02}:{:02}:{:02} {}{:02}{:02}",
        weekdays[days.rem_euclid(7) as usize], day, months[(month - 1) as usize], year,
        clock / 3600, clock / 60 % 60, clock % 60, if offset < 0 { '-' } else { '+' }, zone / 60, zone % 60))
}
