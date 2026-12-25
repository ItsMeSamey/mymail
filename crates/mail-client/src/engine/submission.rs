//! One explicit submission. Keep manual SMTP credentials independent of IMAP and
//! never retry an ambiguous delivery or expose a server reply to the UI.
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
    let sender: Mailbox = field(options, "from")?.parse().map_err(|_| "Check From")?;
    let mut message = Message::builder()
        .from(sender.clone())
        .subject(field(fields, "subject")?)
        .message_id(None);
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
    if files.is_empty() {
        return message
            .header(ContentType::TEXT_PLAIN)
            .body(body)
            .map_err(|_| "Check recipients and message");
    }
    let mut mixed = MultiPart::mixed().singlepart(SinglePart::plain(body));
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
