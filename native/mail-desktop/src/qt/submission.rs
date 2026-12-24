//! One explicit submission. Keep SMTP credentials independent of IMAP and
//! never retry an ambiguous delivery or expose a server reply to the UI.
use lettre::{
    message::{
        header::{ContentType, HeaderName, HeaderValue},
        Mailbox, Mailboxes,
    },
    transport::smtp::authentication::Credentials,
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

fn build(options: &Value, fields: &Value) -> Result<Message, &'static str> {
    let sender: Mailbox = field(options, "from")?.parse().map_err(|_| "Check From")?;
    let mut message = Message::builder()
        .from(sender.clone())
        .subject(field(fields, "subject")?)
        .message_id(None)
        .header(ContentType::TEXT_PLAIN);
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
    message
        .body(fields["body"].as_str().unwrap_or("").to_owned())
        .map_err(|_| "Check recipients and message")
}

pub(super) fn submit(options: &Value, fields: &Value) -> Result<Value, &'static str> {
    let message = build(options, fields)?;
    let host = field(options, "host")?.trim();
    let user = field(options, "user")?.trim();
    let password = field(options, "password")?;
    if user.is_empty()
        || password.is_empty()
        || host.is_empty()
        || mail_backend::mailbox::domain(&host.encode_utf16().collect::<Vec<_>>()).is_err()
    {
        return Err("Check SMTP server and login");
    }
    let transport = SmtpTransport::relay(host)
        .map_err(|_| "Cannot configure SMTP TLS")?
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
}
