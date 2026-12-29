//! One explicit submission. Keep manual SMTP credentials independent of IMAP and
//! never retry an ambiguous delivery or expose a server reply to the UI.
mod emphasis;

use base64::{engine::general_purpose::STANDARD, Engine};
use lettre::{
    message::{
        header::{ContentTransferEncoding, ContentType, HeaderName, HeaderValue},
        Attachment, Body, Mailbox, Mailboxes, MultiPart, SinglePart,
    },
    transport::smtp::authentication::{Credentials, Mechanism},
    Message, SmtpTransport, Transport,
};
use serde_json::{json, Value};
use std::time::Duration;

fn field<'a>(values: &'a Value, key: &str) -> Result<&'a str, &'static str> {
    let value = values[key].as_str().unwrap_or("");
    if value.chars().any(char::is_control) {
        return Err("Invalid header or login details");
    }
    Ok(value)
}

const MAX_BYTES: usize = 12 * 1024 * 1024;

const FORWARD_INVALID: &str = "Original message cannot be forwarded losslessly as RFC822. Save the .eml instead.";

/// Reject rather than rewrite source octets or use forbidden base64/QP on a
/// message/rfc822 entity. ASCII RFC5322 headers, CRLF-delimited lines, no NUL
/// and at most 998 octets per line. UTF-8 internationalized headers require
/// message/global; binary and overlong data need a different transport.
/// Restrict high-bit body bytes to valid UTF-8 rather than admitting an
/// arbitrary unknown binary representation as 8bit.
pub(crate) fn embedded_encoding(raw:&[u8])->Result<ContentTransferEncoding,&'static str>{
    if raw.is_empty() || raw.len()>MAX_BYTES || !raw.ends_with(b"\r\n") || raw.contains(&0) {return Err(FORWARD_INVALID);}
    let header_end=raw.windows(4).position(|w|w==b"\r\n\r\n").ok_or(FORWARD_INVALID)?;
    if header_end==0 || !raw[..header_end].is_ascii(){return Err(FORWARD_INVALID);}
    // Validate every line without allocating or canonicalizing the original.
    let mut start=0usize;
    let mut field=false;
    for (end,byte) in raw.iter().enumerate(){
        if *byte!=b'\n'{continue;}
        if end==start || raw[end-1]!=b'\r'{return Err(FORWARD_INVALID);}
        let line=&raw[start..end-1];
        if line.len()>998 || line.contains(&b'\r'){return Err(FORWARD_INVALID);}
        if start<header_end {
            if line.iter().any(|&b|b<32 && b!=b'\t' || b==127){return Err(FORWARD_INVALID);}
            if line.first().is_some_and(|b|matches!(*b,b' '|b'\t')){
                if !field{return Err(FORWARD_INVALID);}
            }else{
                let colon=line.iter().position(|&b|b==b':').ok_or(FORWARD_INVALID)?;
                if colon==0 || !line[..colon].iter().all(|&b|(33..=126).contains(&b)&&b!=b':'){
                    return Err(FORWARD_INVALID);
                }
                field=true;
            }
        }
        start=end+1;
    }
    if !field || start!=raw.len(){return Err(FORWARD_INVALID);}
    Ok(if raw.is_ascii() {
        ContentTransferEncoding::SevenBit
    } else {
        std::str::from_utf8(raw).map_err(|_| FORWARD_INVALID)?;
        ContentTransferEncoding::EightBit
    })
}

fn embedded_body(raw:Vec<u8>)->Result<Body,&'static str>{
    let encoding=embedded_encoding(&raw)?;
    // The exact source is already a validated 7bit/8bit entity. Lettre's
    // general-purpose encoder selects QP at >=76 wire octets and Base64 for
    // high-bit Vec<u8>, despite legal RFC822 lines up to 998 octets. Neither
    // encoding is allowed for message/rfc822. Store the validated bytes
    // directly; do not rewrite CRLF, encode, or accept caller-supplied CTE.
    // Lettre still applies SMTP dot-stuffing and requires 8BITMIME when
    // sending non-ASCII bytes.
    Ok(Body::dangerous_pre_encoded(raw, encoding))
}

/// Metadata plus JSON bridge data, only for an explicit source projection.
/// The base64 here transports bytes between clients, not MIME wire encoding.
pub(crate) fn forward_original(raw:&[u8])->Result<Value,&'static str>{
    // Same strict admission as embedded_body, without making a second
    // complete copy only to probe a general-purpose encoding heuristic.
    embedded_encoding(raw)?;
    let subject=mail_backend::mail_file::headers_projection(raw)
        .ok_or(FORWARD_INVALID)?.into_iter().find(|(name,_)|name.eq_ignore_ascii_case("subject"))
        .map(|(_,value)|value.chars().filter(|c|!c.is_control()&&!matches!(c,
            '\u{061c}'|'\u{200e}'|'\u{200f}'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}'
        )).take(512).collect::<String>()).unwrap_or_default();
    let subject=if subject.get(..4).is_some_and(|prefix|prefix.eq_ignore_ascii_case("fwd:")){subject}else{format!("Fwd: {subject}")};
    Ok(json!({"editor":{"subject":subject,"body":"","forwarded":{
        "name":"message.eml","type":"message/rfc822","kind":"rfc822","size":raw.len()
    }},"data":STANDARD.encode(raw)}))
}


fn attachment(part: &Value, remaining: &mut usize) -> Result<SinglePart, &'static str> {
    let name = field(part, "name")?;
    if name.trim().is_empty() || name.len() > 255 || matches!(name, "." | "..")
        || name.contains(['/', '\\']) || name.chars().any(|c| matches!(c,
            '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'))
    {
        return Err("Invalid attachment name");
    }
    let encoded = part["data"].as_str().ok_or("Missing attachment data")?;
    if encoded.len() > (*remaining).div_ceil(3) * 4 {
        return Err("Attachments can total up to 12 MiB");
    }
    let bytes = STANDARD
        .decode(encoded)
        .map_err(|_| "Invalid or oversized attachment")?;
    *remaining = remaining
        .checked_sub(bytes.len())
        .ok_or("Attachments can total up to 12 MiB")?;
    let media = field(part, "type")?;
    if let Some(kind)=part.get("kind"){
        if kind!="rfc822" || media!="message/rfc822" || part["size"].as_u64()!=Some(bytes.len() as u64){
            return Err("Invalid forwarded message attachment");
        }
        let body=embedded_body(bytes)?;
        return Ok(Attachment::new(name.to_owned()).body(body,ContentType::parse("message/rfc822").unwrap()));
    }
    let media = if media.len() <= 127
        && media
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"/.-+_".contains(&c))
        && !media.starts_with("multipart/")
        && !media.starts_with("message/")
    {
        ContentType::parse(media).ok()
    } else {
        None
    }
    .unwrap_or_else(|| ContentType::parse("application/octet-stream").unwrap());
    let body = Body::new_with_encoding(bytes, ContentTransferEncoding::Base64)
        .map_err(|_| "Cannot encode attachment")?;
    Ok(Attachment::new(name.to_owned()).body(body, media))
}

fn build(options: &Value, fields: &Value) -> Result<Message, &'static str> {
    compose(field(options, "from")?, fields, None)
}

/// Format only. Empty recipient lists are valid in drafts. The private
/// formatting envelope is never written to the message or passed to SMTP.
pub(crate) fn draft_mime(from: &str, fields: &Value, id: &str) -> Result<Vec<u8>, &'static str> {
    compose(from, fields, Some(id)).map(|mail| mail.formatted())
}

fn compose(from: &str, fields: &Value, draft: Option<&str>) -> Result<Message, &'static str> {
    let sender: Mailbox = from.parse().map_err(|_| "Check From")?;
    let mut message = Message::builder()
        .from(sender.clone())
        .subject(field(fields, "subject")?)
        .message_id(draft.map(|id| format!("<{id}@draft.bettermail.invalid>")));
    if draft.is_some() {
        let envelope = lettre::address::Envelope::new(None, vec![sender.email.clone()]).map_err(|_| "Check From")?;
        message = message.keep_bcc().envelope(envelope);
    }
    for (key, error) in [
        ("to", "Check To"),
        ("cc", "Check Cc"),
        ("bcc", "Check Bcc"),
        ("replyTo", "Check Reply-To"),
    ] {
        let addresses = field(fields, key)?.trim();
        if addresses.is_empty() {
            continue;
        }
        for address in addresses.parse::<Mailboxes>().map_err(|_| error)? {
            message = match key {
                "to" => message.to(address),
                "cc" => message.cc(address),
                "bcc" => message.bcc(address),
                _ => message.reply_to(address),
            };
        }
    }
    if fields["receipt"].as_bool() == Some(true) {
        message = message.raw_header(HeaderValue::new(
            HeaderName::new_from_ascii_str("Disposition-Notification-To"),
            sender.email.to_string(),
        ));
    }
    let parent = field(fields, "parent")?;
    if !parent.is_empty() && parent.parse::<lettre::Address>().is_ok() {
        let id = format!("<{parent}>");
        message = message.in_reply_to(id.clone()).references(id);
    }
    let body = fields["body"].as_str().unwrap_or("").to_owned();
    let files = match fields.get("attachments") {
        None => &[][..],
        Some(Value::Array(files)) if files.len() <= 16 => files.as_slice(),
        _ => return Err("Attach up to 16 files"),
    };
    let formatted = emphasis::render(&body).map(|(plain, html)| {
        // Reopening a provider draft in a plain editor must keep editable markers.
        MultiPart::alternative_plain_html(if draft.is_some() { body.clone() } else { plain }, html)
    });
    if files.is_empty() {
        return match formatted {
            Some(parts) => message.multipart(parts),
            None => message.header(ContentType::TEXT_PLAIN).body(body),
        }.map_err(|_| "Check recipients and message");
    }
    let mut mixed = match formatted {
        Some(parts) => MultiPart::mixed().multipart(parts),
        None => MultiPart::mixed().singlepart(SinglePart::plain(body)),
    };
    let mut remaining = MAX_BYTES;
    for file in files {
        mixed = mixed.singlepart(attachment(file, &mut remaining)?);
    }
    message
        .multipart(mixed)
        .map_err(|_| "Check recipients and message")
}

pub(crate) fn submit(options: &Value, fields: &Value) -> Result<Value, &'static str> {
    let message = build(options, fields)?;
    let host = field(options, "host")?.trim();
    let user = field(options, "user")?.trim();
    let password = field(options, "password")?;
    if user.is_empty()
        || password.is_empty()
        || host.is_empty()
        || rustls::pki_types::ServerName::try_from(host).is_err()
    {
        return Err("Check SMTP server and login");
    }
    let transport = SmtpTransport::relay(host).map_err(|_| "Cannot configure SMTP TLS")?;
    deliver(transport, user, password, message)
}

pub(crate) fn authorized(
    session: &mut super::oauth::Session,
    fields: &Value,
) -> Result<Value, &'static str> {
    let user = session.user.clone();
    let message = build(&json!({"from":user}), fields)?;
    let transport = SmtpTransport::starttls_relay(session.smtp)
        .map_err(|_| "Cannot configure SMTP TLS")?
        .authentication(vec![Mechanism::Xoauth2]);
    deliver(transport, &user, session.access()?, message)
}

fn deliver(
    builder: lettre::transport::smtp::SmtpTransportBuilder,
    user: &str,
    password: &str,
    message: Message,
) -> Result<Value, &'static str> {
    let transport = builder
        .timeout(Some(Duration::from_secs(30)))
        .credentials(Credentials::new(user.to_owned(), password.to_owned()))
        .allow_partial_recipients(false)
        .build();
    transport.send(&message).map_err(|error| {
        if error.is_tls() {
            "SMTP TLS failed"
        } else if error.is_permanent() || error.is_transient() {
            "SMTP server rejected the request"
        } else {
            "Delivery uncertain. Check the account before sending again."
        }
    })?;
    Ok(json!({"sent":true}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn styled_body_preserves_alternatives_drafts_and_attachments() {
        let sender = "sender@example.org";
        let mut fields = json!({"to":"user@example.org", "body":"Hi **Pat**"});
        let wire = |fields: &Value| String::from_utf8(compose(sender, fields, None).unwrap().formatted()).unwrap();
        let first = wire(&fields);
        assert!(first.contains("multipart/alternative") && first.contains("Hi Pat"));
        assert!(first.contains("Hi <strong>Pat</strong>") && !first.contains("**Pat**"));
        fields["attachments"] = json!([{"name":"a.txt", "type":"text/plain", "data":"eA=="}]);
        let mixed = wire(&fields);
        assert!(mixed.find("multipart/mixed").unwrap() < mixed.find("multipart/alternative").unwrap());
        assert!(mixed.contains("a.txt") && mixed.contains("Hi <strong>Pat</strong>"));
        let draft = String::from_utf8(draft_mime(sender, &fields, "fixture").unwrap()).unwrap();
        assert!(draft.contains("Hi **Pat**") && draft.contains("Hi <strong>Pat</strong>"));
        fields["body"] = json!("literal <x>");
        assert!(!wire(&fields).contains("text/html"));
    }
    #[test]
    fn rfc822_forward_is_exact_nested_message_not_base64_or_octet_stream(){
        let original=b"From: sender@example.org\r\nTo: one@example.org\r\nSubject: Original\r\nDate: Fri, 25 Dec 2026 00:00:00 +0000\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nHello original\r\n";
        let prepared=forward_original(original).unwrap();
        assert_eq!(prepared["editor"]["subject"],"Fwd: Original");
        let mut part=prepared["editor"]["forwarded"].clone();
        part["data"]=prepared["data"].clone();
        let fields=json!({"to":"recipient@example.org","subject":"Fwd: Original","body":"Forward note","attachments":[part]});
        let wire=build(&json!({"from":"me@example.org"}),&fields).unwrap().formatted();
        let rendered=String::from_utf8(wire.clone()).unwrap();
        assert!(rendered.contains("Content-Type: message/rfc822"));
        assert!(rendered.contains("Content-Transfer-Encoding: 7bit"));
        assert!(!rendered.contains("Content-Type: application/octet-stream"));
        assert!(!rendered.contains("Content-Transfer-Encoding: base64"));
        assert!(wire.windows(original.len()).any(|part|part==original));
        assert_eq!(wire.windows(original.len()).filter(|part|*part==original).count(),1);
        let utf8=b"From: sender@example.org\r\nSubject: Eight bit\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nCaf\xc3\xa9\r\n";
        let prepared=forward_original(utf8).unwrap();
        let mut part=prepared["editor"]["forwarded"].clone();
        part["data"]=prepared["data"].clone();
        let wire=build(&json!({"from":"me@example.org"}),&json!({"to":"recipient@example.org","attachments":[part]})).unwrap().formatted();
        assert!(wire.windows(utf8.len()).any(|part|part==utf8));
        assert!(String::from_utf8(wire).unwrap().contains("Content-Transfer-Encoding: 8bit"));
    }

    #[test]
    fn rfc822_forward_accepts_legal_long_lines_and_exact_8bit_without_reencoding() {
        for (line, expected) in [
            ("x".repeat(74), ContentTransferEncoding::SevenBit),
            ("x".repeat(76), ContentTransferEncoding::SevenBit),
            (format!(".{}", "x".repeat(997)), ContentTransferEncoding::SevenBit),
            ("é".repeat(499), ContentTransferEncoding::EightBit),
        ] {
            let raw = format!("From: sender@example.org\r\nSubject: Long line\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n{line}\r\n.\r\n");
            let bytes = raw.as_bytes();
            let projected = forward_original(bytes).unwrap();
            assert_eq!(STANDARD.decode(projected["data"].as_str().unwrap()).unwrap(), bytes);
            let mut part = projected["editor"]["forwarded"].clone();
            part["data"] = projected["data"].clone();
            let mut budget = MAX_BYTES;
            let nested = attachment(&part, &mut budget).unwrap();
            assert_eq!(nested.headers().get::<ContentTransferEncoding>(), Some(expected));
            assert_eq!(nested.raw_body(), bytes);
            assert_eq!(budget, MAX_BYTES - bytes.len());
            // Lettre's SinglePart formatting appends one separator CRLF;
            // the actual nested entity itself must remain byte-identical.
            let mime = nested.formatted();
            let start = mime.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4;
            assert_eq!(&mime[start..mime.len()-2], bytes);
            assert_eq!(&mime[mime.len()-2..], b"\r\n");
            let wire = build(&json!({"from":"me@example.org"}), &json!({
                "to":"recipient@example.org","attachments":[part]
            })).unwrap().formatted();
            assert_eq!(wire.windows(bytes.len()).filter(|slice| *slice == bytes).count(), 1);
        }
    }

    #[test]
    fn rfc822_forward_rejects_noncanonical_and_mismatched_attachment(){
        for raw in [b"Subject: no canonical\n\nbody\n".as_slice(),
            b"Subject: no ending\r\n\r\nbody".as_slice(),
            b"Subject: caf\xc3\xa9\r\n\r\nbody\r\n".as_slice(),
            b"Subject: NUL\r\n\r\nbody\0\r\n".as_slice(),
            b"Subject: Binary\r\n\r\nbody\xff\r\n".as_slice(),
            b"Subject: Bare CR\r\n\r\nbody\rbroken\r\n".as_slice(),
            b"Subject: Bare LF\r\n\r\nbody\nbroken\r\n".as_slice(),
            b" malformed folded header\r\n\r\nbody\r\n".as_slice()] {
            assert!(forward_original(raw).is_err());
        }
        let long=format!("Subject: long\r\n\r\n{}\r\n","x".repeat(999));
        assert!(forward_original(long.as_bytes()).is_err());
        let utf8_long=format!("Subject: long\r\n\r\n{}\r\n","é".repeat(500));
        assert!(forward_original(utf8_long.as_bytes()).is_err());
        let raw=b"Subject: valid\r\n\r\nbody\r\n";
        let prepared=forward_original(raw).unwrap();
        let mut part=prepared["editor"]["forwarded"].clone();
        part["data"]=prepared["data"].clone();
        part["type"]=json!("application/octet-stream");
        let mut budget=MAX_BYTES;
        assert!(attachment(&part,&mut budget).is_err());
        part["type"]=json!("message/rfc822");
        part["size"]=json!(raw.len()+1);
        budget=MAX_BYTES;
        assert!(attachment(&part,&mut budget).is_err());
    }

    #[test]
    fn mixed_message_preserves_binary_files_and_hides_blind_copy() {
        let options = json!({"from":"me@example.org"});
        let file = json!({"name":"sample.bin","type":"application/octet-stream","data":"AAH/"});
        let mut fields = json!({"to":"a@example.org","bcc":"hidden@example.org","body":"Hello",
            "attachments":[file]});
        let message = build(&options, &fields).unwrap();
        let wire = String::from_utf8(message.formatted()).unwrap();
        assert!(wire.contains("multipart/mixed") && wire.contains("Hello"));
        assert!(wire.contains("sample.bin") && wire.contains("AAH/"));
        assert!(!wire.contains("hidden@example.org"));
        assert!(attachment(&file, &mut 2).is_err());
        fields["attachments"][0]["name"] = json!("../private");
        assert!(build(&options, &fields).is_err());
        fields["attachments"] = json!(vec![file; 17]);
        assert!(build(&options, &fields).is_err());
    }

    #[test]
    fn blind_copy_is_only_in_the_envelope() {
        let options = json!({"from":"me@example.org"});
        let message = build(
            &options,
            &json!({"to":"a@example.org", "bcc":"hidden@example.org","body":"Hello"}),
        )
        .unwrap();
        assert_eq!(message.envelope().to().len(), 2);
        assert!(!String::from_utf8_lossy(&message.formatted()).contains("hidden@example.org"));
        assert!(build(
            &options,
            &json!({"to":"a@example.org","subject":"hello\r\nCc: x@example.org"})
        )
        .is_err());
        assert!(build(&options, &json!({"body":"no recipient"})).is_err());
    }

    #[test]
    fn submit_to_loopback_only() {
        use std::io::{BufRead, BufReader, Write};
        use std::net::TcpListener;
        let server = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = server.local_addr().unwrap().port();
        let receive = std::thread::spawn(move || {
            let (mut socket, _) = server.accept().unwrap();
            socket
                .set_read_timeout(Some(Duration::from_secs(5)))
                .unwrap();
            socket.write_all(b"220 localhost\r\n").unwrap();
            let mut data = false;
            let mut wire = String::new();
            let mut recipients = 0;
            for line in BufReader::new(socket.try_clone().unwrap()).lines() {
                let line = line.unwrap();
                let response = if data {
                    if line != "." {
                        wire.push_str(&line);
                        continue;
                    }
                    data = false;
                    "250 queued"
                } else if line.starts_with("EHLO") {
                    "250-localhost\r\n250 AUTH PLAIN"
                } else if line.starts_with("AUTH PLAIN") {
                    "235 ok"
                } else if line.starts_with("RCPT TO:") {
                    recipients += 1;
                    "250 ok"
                } else if line == "DATA" {
                    data = true;
                    "354 go"
                } else if line == "QUIT" {
                    "221 bye"
                } else {
                    "250 ok"
                };
                write!(socket, "{response}\r\n").unwrap();
                if line == "QUIT" {
                    break;
                }
            }
            assert_eq!(recipients, 2);
            assert!(wire.contains("In-Reply-To: <id@example.org>") && wire.contains("Hello"));
            assert!(!wire.contains("private@example.org"));
        });
        let message = build(&json!({"from":"me@example.org"}), &json!({
            "to":"one@example.org","bcc":"private@example.org","parent":"id@example.org","body":"Hello"
        })).unwrap();
        let smtp = SmtpTransport::builder_dangerous("127.0.0.1")
            .port(port)
            .authentication(vec![Mechanism::Plain]);
        assert_eq!(
            deliver(smtp, "test", "test", message).unwrap()["sent"],
            true
        );
        receive.join().unwrap();
    }
}
