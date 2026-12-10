//! ReplyToParser recipient selection over decoded message headers. Selection
//! never consults contacts or sends mail. Header parsing remains the MIME owner.
use alloc::{string::String, vec::Vec};
use crate::compose_recipients::RecipientEntry;

#[derive(Clone, Default, PartialEq, Eq)]
pub struct ReplyMessageRecipients {
    pub reply_to: Vec<RecipientEntry>,
    /// One first mailto addressee per List-Post header, in header order.
    pub list_post: Vec<RecipientEntry>,
    pub from: Vec<RecipientEntry>,
    pub to: Vec<RecipientEntry>,
    pub cc: Vec<RecipientEntry>,
}
#[derive(Clone, Default, PartialEq, Eq)]
pub struct ReplyRecipients {
    pub to: Vec<RecipientEntry>,
    pub cc: Vec<RecipientEntry>,
}
impl ReplyRecipients {
    pub fn needs_destination(&self) -> bool { self.to.is_empty() && self.cc.is_empty() }
}

/// Reply-To outranks List-Post, which outranks From. Sender is deliberately not
/// a fallback. If *any* candidate is an account identity, use the original To
/// array, preserving its order and duplicates, including remaining identities.
pub fn derive(message: &ReplyMessageRecipients, identities: &[String], reply_all: bool) -> ReplyRecipients {
    let initial = initial(message, identities);
    let mut result = ReplyRecipients { to: initial.to_vec(), cc: Vec::new() };
    if !reply_all { return result; }
    for entry in message.from.iter().chain(message.to.iter()) {
        if !result.to.contains(entry) && !is_identity(entry, identities) {
            result.to.push(entry.clone());
        }
    }
    for entry in &message.cc {
        if !result.to.contains(entry) && !result.cc.contains(entry) && !is_identity(entry, identities) {
            result.cc.push(entry.clone());
        }
    }
    result
}

/// The reader's reply-all action availability uses identical initial selection
/// and duplicate rules without allocating the composed recipient arrays.
pub fn has_multiple_reply_all(message: &ReplyMessageRecipients, identities: &[String]) -> bool {
    let initial = initial(message, identities);
    if initial.len() > 1 { return true; }
    let mut first = initial.first();
    for entry in message.from.iter().chain(message.to.iter()).chain(message.cc.iter()) {
        if first == Some(entry) || is_identity(entry, identities) { continue; }
        if first.is_some() { return true; }
        first = Some(entry);
    }
    false
}
fn initial<'a>(message: &'a ReplyMessageRecipients, identities: &[String]) -> &'a [RecipientEntry] {
    let candidates = if !message.reply_to.is_empty() { &message.reply_to }
        else if !message.list_post.is_empty() { &message.list_post }
        else { &message.from };
    if candidates.iter().any(|entry| is_identity(entry, identities)) { &message.to } else { candidates }
}
fn is_identity(entry: &RecipientEntry, identities: &[String]) -> bool {
    identities.iter().any(|identity| identity_equal(identity, &entry.address))
}
fn identity_equal(left: &str, right: &str) -> bool {
    // Kotlin equals(ignoreCase=true) uses simple Unicode case mappings, not
    // full folding (so e.g. sharp-s does not become two letters).
    fn upper(c: char) -> char {
        let mut mapped = c.to_uppercase();
        let first = mapped.next().unwrap_or(c);
        if mapped.next().is_some() { c } else { first }
    }
    let mut right = right.chars();
    for a in left.chars() {
        let Some(b) = right.next() else { return false; };
        if a != b && upper(a) != upper(b) && upper(a).to_lowercase().next() != upper(b).to_lowercase().next() {
            return false;
        }
    }
    right.next().is_none()
}

/// Exact ListHeaders container selection: first lowercase `<mailto:...>` with
/// a nonempty body and no angle brackets or line breaks. An invalid first
/// matching mailto does not fall through to a later container. Decode this URI
/// through the native mailto/MIME address owner and retain only its first To.
/// Uppercase MAILTO and the RFC `NO` sentinel intentionally produce no address.
pub fn first_list_post_mailto(header: &str) -> Option<&str> {
    for (start, _) in header.match_indices("<mailto:") {
        let body_start = start + "<mailto:".len();
        let tail = &header[body_start..];
        let end = tail.find(['<', '>', '\r', '\n'])?;
        if end > 0 && tail.as_bytes()[end] == b'>' {
            return Some(&header[start + 1..body_start + end]);
        }
    }
    None
}
