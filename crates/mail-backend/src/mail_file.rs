//! Passive RFC 5322 viewing. A file never supplies an account identity or a
//! trusted reply target. Do not return active HTML or follow remote references.
use alloc::{string::String, sync::Arc};

pub use mailcraft_html::{escape, grid, Align, Block, BlockKind, Marker};

pub const MAX_BYTES: usize = 32 * 1024 * 1024;

#[derive(Clone)]
pub struct Letter {
    pub message_id: String,
    pub thread: String,
    pub reply_address: Option<String>,
    pub sender: String,
    pub participants: Arc<[(&'static str, String, String)]>,
    pub subject: String,
    pub text: String,
    /// Inert blocks only. Never pass source markup or picture references to a renderer.
    pub blocks: Arc<[Block]>,
    /// Shared by cache hits. The reader only memoizes small documents.
    pub rendered: Arc<std::sync::OnceLock<String>>,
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
    let reply_fields = message
        .read_header
        .lines()
        .filter(|line| {
            line.split_once(':')
                .is_some_and(|(name, _)| name.eq_ignore_ascii_case("reply-to"))
        })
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
    };
    // Preserve actual header roles. A missing To or Cc address is not evidence of Bcc.
    let mut participants = alloc::vec::Vec::new();
    for (role, addresses) in [
        ("from", core::slice::from_ref(&message.from)),
        ("to", message.to.as_slice()),
        ("cc", message.cc.as_slice()),
        ("bcc", message.bcc.as_slice()),
        ("replyTo", message.reply_to.as_slice()),
    ] {
        for address in addresses {
            if !address.email.is_empty() || !address.name.is_empty() {
                participants.push((role, line(&address.name), line(&address.email)));
            }
        }
    }
    let subject = line(&message.subject);
    // Mailcraft's text projection ends at MAX_INPUT. Convert oversized HTML
    // to inert text through the end instead of showing only its prefix.
    let text = match message.body.html.as_deref() {
        Some(source) if source.len() > mailcraft_html::MAX_INPUT => {
            let mut full = mail_parser::decoders::html::html_to_text(source);
            full.shrink_to_fit();
            if full.trim().is_empty() { message.body.text } else { full }
        }
        _ => message.body.text,
    };
    let blocks = message
        .body
        .html
        .as_deref()
        .filter(|source| source.len() <= mailcraft_html::MAX_INPUT)
        .map(mailcraft_html::parse_text)
        .filter(|blocks| mailcraft_html::has_text(blocks))
        .unwrap_or_default();
    let empty = text.is_empty() && blocks.is_empty();
    if text.len() > MAX_BYTES
        || (sender.is_empty() && subject.is_empty() && empty && message.attachments.is_empty())
    {
        return None;
    }
    Some(Letter {
        thread: message.references.first().filter(|s| !s.is_empty()).cloned()
            .unwrap_or_else(|| if message.in_reply_to.is_empty() { message.message_id.clone() } else { message.in_reply_to }),
        message_id: message.message_id,
        reply_address,
        sender,
        participants: participants.into(),
        subject,
        text,
        blocks: blocks.into(),
        rendered: Default::default(),
        attachments: message.attachments,
    })
}
