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
    if !reply_all {
        return ReplyRecipients { to: initial.to_vec(), cc: Vec::new() };
    }
    let mut result = ReplyRecipients::default();
    expand(message, identities, initial, false, |entry, cc| {
        if cc { result.cc.push(entry.clone()); } else { result.to.push(entry.clone()); }
    });
    result
}

pub fn has_multiple_reply_all(message: &ReplyMessageRecipients, identities: &[String]) -> bool {
    expand(message, identities, initial(message, identities), true, |_, _| {})
}

fn expand(message: &ReplyMessageRecipients, identities: &[String], initial: &[RecipientEntry],
    probe: bool, mut append: impl FnMut(&RecipientEntry, bool)) -> bool {
    let groups = [initial, &message.from[..], &message.to[..], &message.cc[..]];
    crate::compose_recipients::reply::select::<_, core::convert::Infallible>(
        groups.map(<[RecipientEntry]>::len), probe, |g, i| {
            let entry = &groups[g][i];
            Ok((g == 0 || !is_identity(entry, identities)).then_some(entry))
        }, |g, i, cc| { append(&groups[g][i], cc); Ok(()) },
    ).unwrap()
}

fn initial<'a>(message: &'a ReplyMessageRecipients, identities: &[String]) -> &'a [RecipientEntry] {
    let group = crate::compose_recipients::reply::candidate(message.reply_to.len(), message.list_post.len());
    let candidates = [&message.reply_to, &message.list_post, &message.from][group];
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

pub use crate::draft::mailto::first_list_post_mailto;
