//! Provider originals never authorize replacing an existing UID.
//! Copy only editable MIME fields. Identity and transport stay with the open account.
use super::{canonical, Engine, MAX_ATTACHMENTS, STANDARD};
use lettre::message::Mailbox;
use mail_parser::{
    decoders::{base64::base64_decode, quoted_printable::quoted_printable_decode},
    Address, Encoding, HeaderName, HeaderValue, MessageParser, MimeHeaders,
};
use serde_json::{json, Value};

const INVALID: &str =
    "This draft cannot be copied completely. Open the original in your mail provider.";

pub(crate) fn project(bytes: &[u8]) -> Result<Value, &'static str> {
    let mail = MessageParser::default().parse(bytes).ok_or(INVALID)?;
    if mail.text_body_count() > 1
        || mail.html_body_count() > 1
        || mail.attachment_count() > 16
        || mail.parts.iter().any(|part| {
            part.is_encoding_problem
                || part.is_content_type("multipart", "signed")
                || part.is_content_type("multipart", "encrypted")
        })
    {
        return Err(INVALID);
    }
    let body = mail.body_text(0).ok_or(INVALID)?;
    let mut fields =
        json!({"body":body,"receipt":mail.header("Disposition-Notification-To").is_some()});
    for (name, field) in [
        (HeaderName::To, "to"),
        (HeaderName::Cc, "cc"),
        (HeaderName::Bcc, "bcc"),
        (HeaderName::ReplyTo, "replyTo"),
    ] {
        let mut addresses = Vec::new();
        for header in mail.header_values(name) {
            if matches!(header, HeaderValue::Empty) {
                continue;
            }
            let Address::List(items) = header.as_address().ok_or(INVALID)? else {
                return Err(INVALID);
            };
            for item in items {
                let email = item
                    .address
                    .as_deref()
                    .ok_or(INVALID)?
                    .parse()
                    .map_err(|_| INVALID)?;
                let name = item.name.as_deref().map(str::to_owned);
                addresses.push(Mailbox::new(name, email).to_string());
            }
        }
        fields[field] = json!(addresses.join(", "));
    }
    for (name, field) in [
        (HeaderName::Subject, "subject"),
        (HeaderName::InReplyTo, "parent"),
    ] {
        let mut headers = mail.header_values(name);
        if let Some(value) = headers.next() {
            if headers.next().is_some() {
                return Err(INVALID);
            }
            if !matches!(value, HeaderValue::Empty) {
                fields[field] = json!(value.as_text().ok_or(INVALID)?);
            }
        }
    }
    if ["to", "cc", "bcc", "replyTo", "subject", "parent"]
        .iter()
        .any(|k| {
            fields[*k].as_str().is_some_and(|s| {
                s.chars()
                    .any(|ch| ch.is_control() || matches!(ch, '\u{2028}' | '\u{2029}' | '\u{fffd}'))
            })
        })
        || body.contains(['\0', '\u{fffd}'])
    {
        return Err(INVALID);
    }
    let mut attachments = Vec::new();
    let mut remaining = MAX_ATTACHMENTS;
    for (i, part) in mail.parts.iter().enumerate() {
        let index = i as u32;
        if part.is_multipart() || mail.text_body.contains(&index) || mail.html_body.contains(&index)
        {
            continue;
        }
        if !mail.attachments.contains(&index) {
            return Err(INVALID);
        }
        // contents() converts text attachments to UTF-8 for display. Preserve
        // the file's original bytes by decoding only its transfer encoding.
        let decoded;
        let data = if part.is_text() {
            let raw = bytes
                .get(part.offset_body as usize..part.offset_end as usize)
                .ok_or(INVALID)?;
            match part.encoding {
                Encoding::None => raw,
                Encoding::Base64 => {
                    decoded = base64_decode(raw).ok_or(INVALID)?;
                    decoded.as_slice()
                }
                Encoding::QuotedPrintable => {
                    decoded = quoted_printable_decode(raw).ok_or(INVALID)?;
                    decoded.as_slice()
                }
            }
        } else {
            part.contents()
        };
        remaining = remaining.checked_sub(data.len()).ok_or(INVALID)?;
        let name = part
            .attachment_name()
            .map(str::to_owned)
            .unwrap_or_else(|| format!("attachment-{i}"));
        let mime = part
            .content_type()
            .and_then(|v| {
                v.c_subtype
                    .as_ref()
                    .map(|sub| format!("{}/{sub}", v.c_type))
            })
            .unwrap_or_else(|| "application/octet-stream".to_owned());
        let mut entry =
            json!({"name":name,"type":mime,"data":STANDARD.encode(data),"size":data.len()});
        if part.is_message() {
            entry["kind"] = json!("rfc822");
        }
        attachments.push(entry);
    }
    if attachments.len() != mail.attachment_count() {
        return Err(INVALID);
    }
    fields["attachments"] = json!(attachments);
    let editor = canonical(&fields).map_err(|_| INVALID)?;
    let plain = mail.html_part(0).is_some_and(|part| part.is_text_html());
    Ok(json!({"editor":editor,"plainCopy":plain}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn provider_copy_keeps_headers_body_and_attachments_but_no_transport() {
        let raw = concat!("From: other@fixture.invalid\r\nTo: a@fixture.invalid\r\nCc: b@fixture.invalid\r\n",
            "Bcc: c@fixture.invalid\r\nReply-To: d@fixture.invalid\r\nIn-Reply-To: <ref@fixture.invalid>\r\n",
            "Subject: =?UTF-8?B?SGVsbG8=?=\r\nDisposition-Notification-To: a@fixture.invalid\r\n",
            "Content-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nLocal edit\r\n",
            "--b\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=data.bin\r\n",
            "Content-Transfer-Encoding: base64\r\n\r\nAQID\r\n--b--\r\n");
        let projected = project(raw.as_bytes()).unwrap();
        let fields = &projected["editor"];
        for (field, value) in [
            ("subject", "Hello"),
            ("to", "a"),
            ("cc", "b"),
            ("bcc", "c"),
            ("replyTo", "d"),
            ("parent", "ref"),
        ] {
            let expected = if field == "subject" {
                value.to_owned()
            } else {
                format!("{value}@fixture.invalid")
            };
            assert_eq!(fields[field], expected);
        }
        assert_eq!(fields["receipt"], true);
        assert_eq!(fields["body"], "Local edit");
        assert_eq!(
            fields["attachments"][0],
            json!({"type":"application/octet-stream","name":"data.bin","size":3,"data":"AQID"})
        );
        for key in ["from", "user", "host", "smtp", "localDraft", "id"] {
            assert!(fields.get(key).is_none());
        }
    }
    #[test]
    fn text_attachments_keep_their_original_bytes() {
        for (encoding, body) in [
            ("8bit", b"caf\xe9".as_slice()),
            ("quoted-printable", b"caf=E9"),
            ("base64", b"Y2Fm6Q=="),
        ] {
            let mut raw = format!(
                "Content-Type: multipart/mixed; boundary=b\r\n\r\n--b\r\nContent-Type: text/plain\r\n\r\nNote\r\n\
                 --b\r\nContent-Type: text/plain; charset=iso-8859-1\r\nContent-Disposition: attachment; filename=a.txt\r\n\
                 Content-Transfer-Encoding: {encoding}\r\n\r\n"
            ).into_bytes();
            raw.extend_from_slice(body);
            raw.extend_from_slice(b"\r\n--b--\r\n");
            let editor = project(&raw).unwrap();
            let file = &editor["editor"]["attachments"][0];
            assert_eq!(file["data"], "Y2Fm6Q==", "{encoding}");
            assert_eq!(file["size"], 4);
        }
    }
    #[test]
    fn provider_copy_marks_html_and_rejects_lossy_fields() {
        let draft =
            project(b"Subject: HTML\r\nContent-Type: text/html\r\n\r\n<p>Editable</p>").unwrap();
        assert_eq!(draft["plainCopy"], true);
        assert!(draft["editor"]["body"]
            .as_str()
            .unwrap()
            .contains("Editable"));
        assert!(project(b"Subject: A\r\nSubject: B\r\n\r\nText").is_err());
        assert!(project(format!("Subject: {}\r\n\r\nText", "x".repeat(32768)).as_bytes()).is_err());
    }
}
