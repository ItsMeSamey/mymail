//! Passive RFC 5322 viewing. A file never supplies an account identity or a
//! trusted reply target. Do not return active HTML or follow remote references.
use alloc::string::String;

#[cfg(feature = "live-mail")]
pub use mailcraft_html::{escape, grid, Align, Block, BlockKind, Marker};

pub const MAX_BYTES: usize = 8 * 1024 * 1024;

pub struct Letter {
    pub message_id: String,
    pub reply_address: Option<String>,
    pub sender: String,
    pub subject: String,
    pub text: String,
    /// Inert blocks only. Never pass source markup or picture references to a renderer.
    #[cfg(feature = "live-mail")]
    pub blocks: alloc::vec::Vec<Block>,
    pub attachments: alloc::vec::Vec<mailcraft_mime::Attachment>,
}

fn line(value: &str) -> String {
    value.chars().filter(|c| !c.is_control() && !matches!(c,
        '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'
    )).take(512).collect()
}

pub fn read(bytes: &[u8]) -> Option<Letter> {
    if bytes.is_empty() || bytes.len() > MAX_BYTES {
        return None;
    }
    let message = mailcraft_mime::parse(bytes);
    let sender = match (message.from.name.is_empty(), message.from.email.is_empty()) {
        (false, false) => alloc::format!(
            "{} <{}>",
            line(&message.from.name),
            line(&message.from.email)
        ),
        (false, true) => line(&message.from.name),
        _ => line(&message.from.email),
    };
    // Suggest only a single, unmodified address. Never derive a destination
    // from display text or let a remote header supply extra recipients.
    let reply_fields = message.read_header.lines()
        .filter(|line| line.split_once(':').is_some_and(|(name, _)| name.eq_ignore_ascii_case("reply-to")))
        .take(2)
        .count();
    let reply_address = match (reply_fields, message.reply_to.as_slice()) {
        _ if message.headers_cut || message.read_header_cut => None,
        (0, []) => match mailcraft_mime::sender(bytes) {
            mailcraft_mime::Sender::One(address) => Some(address),
            _ => None,
        },
        (1, [address]) => Some(address.email.clone()),
        _ => None,
    }
    .filter(|email| crate::mailbox::valid_identity(&email.encode_utf16().collect::<alloc::vec::Vec<_>>()));
    let subject = line(&message.subject);
    let text = message.body.text;
    #[cfg(feature = "live-mail")]
    let blocks = message.body.html.as_deref()
        .filter(|source| source.len() <= mailcraft_html::MAX_INPUT)
        .map(mailcraft_html::parse_text)
        .filter(|blocks| mailcraft_html::has_text(blocks))
        .unwrap_or_default();
    #[cfg(feature = "live-mail")]
    let empty = text.is_empty() && blocks.is_empty();
    #[cfg(not(feature = "live-mail"))]
    let empty = text.is_empty();
    if text.len() > MAX_BYTES || (sender.is_empty() && subject.is_empty() && empty && message.attachments.is_empty()) {
        return None;
    }
    Some(Letter {
        message_id: message.message_id,
        reply_address,
        sender,
        subject,
        text,
        #[cfg(feature = "live-mail")]
        blocks,
        attachments: message.attachments,
    })
}

#[cfg(test)]
mod tests {
    #[test]
    fn decodes_header_and_transfer_without_exposing_markup() {
        let message = super::read(b"From: Alice <alice@example.invalid>\r\nSubject: =?UTF-8?Q?caf=C3=A9?=\r\nMessage-ID: <one@example.invalid>\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\nSGVsbG8=").unwrap();
        assert_eq!(message.reply_address.as_deref(), Some("alice@example.invalid"));
        assert_eq!(message.subject, "café");
        assert_eq!(message.message_id, "one@example.invalid");
        assert_eq!(message.text.trim(), "Hello");
    }

    #[test]
    fn ambiguous_or_empty_reply_headers_do_not_suggest_a_recipient() {
        for headers in [
            "From: a@example.org, b@example.org",
            "From: a@example.org\r\nFrom: b@example.org",
            "From: a@example.org\r\nReply-To:",
            "From: a@example.org\r\nReply-To: a@example.org, b@example.org",
            "From: a@example.org\r\nReply-To: b@example.org\r\nReply-To: c@example.org",
        ] {
            let raw = alloc::format!("{headers}\r\nSubject: Example\r\n\r\nBody");
            assert!(super::read(raw.as_bytes()).unwrap().reply_address.is_none());
        }
        let raw = b"From: a@example.org\r\nReply-To: Bob <b@example.org>\r\n\r\nBody";
        assert_eq!(super::read(raw).unwrap().reply_address.as_deref(), Some("b@example.org"));
    }
}
