//! Passive participant presentation. The collapsed reader uses the selected feed
//! row; the full envelope is decoded and projected only on explicit disclosure.
use smallthingz_native_ui::{mail::message_details, reader_header};
use std::{borrow::Cow, collections::hash_map::DefaultHasher, fmt::Write, hash::{Hash, Hasher}};

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Participant {
    pub name: String,
    pub address: String,
}

/// From, Sender, Reply-To, To, Cc, Bcc, in the shared details component's ABI order.
pub(crate) type AddressGroups = [Vec<Participant>; 6];

#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct Envelope {
    pub groups: AddressGroups,
    pub incomplete: bool,
}

fn parts<'a>(name: &'a str, address: &'a str) -> (&'a str, &'a str) {
    let (name, address) = (name.trim(), address.trim());
    if address.is_empty() {
        (name, "")
    } else if name.is_empty() || name.eq_ignore_ascii_case(address) {
        (address, "")
    } else {
        (name, address)
    }
}

// Do not let a message-supplied formatting control change the reading order
// of the separately bound mailbox (or the next participant). Show the code
// point instead of silently changing a potentially significant address.
fn directional_control(c: char) -> bool {
    matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
}

fn visible(value: &str) -> Cow<'_, str> {
    let Some(pos) = value.find(directional_control) else { return Cow::Borrowed(value) };
    let mut out = String::with_capacity(value.len() + 5);
    out.push_str(&value[..pos]);
    for c in value[pos..].chars() {
        if directional_control(c) {
            write!(out, "\\u{{{:04X}}}", c as u32).expect("writing to String");
        } else {
            out.push(c);
        }
    }
    Cow::Owned(out)
}

fn append_person(output: &mut String, name: &str, address: &str) {
    output.push_str(&visible(name));
    if !address.is_empty() {
        output.push_str(" <");
        output.push_str(&visible(address));
        output.push('>');
    }
}

pub(crate) fn compact_sender<'a>(name: &'a str, address: &'a str) -> Cow<'a, str> {
    let (name, address) = parts(name, address);
    if address.is_empty() {
        return visible(name);
    }
    let mut text = String::with_capacity(name.len() + address.len() + 3);
    append_person(&mut text, name, address);
    Cow::Owned(text)
}

/// Date and available width use the same pixel coordinate system as the measured font.
pub(crate) fn inline_date(width_px: i32, date_px: i32, font_px: f32, scale: f32) -> bool {
    reader_header::stui_reader_inline_date(width_px, date_px, -1, font_px, scale)
}

impl Envelope {
    pub(crate) fn details_text(&self, labels: &[&str; 6]) -> String {
        if self.groups.iter().all(Vec::is_empty) {
            return String::new();
        }
        let mut counts = [0; 6];
        for (slot, group) in counts.iter_mut().zip(&self.groups) {
            let Ok(count) = i32::try_from(group.len()) else { return String::new() };
            *slot = count;
        }
        // The SDK receives only counts and identity tokens, never the address text.
        let words = unsafe { message_details::stui_mail_details_words(&counts, 0, false) };
        if words <= 0 { return String::new() }
        let mut people = Vec::with_capacity(counts.iter().map(|&n| n as usize).sum());
        people.extend(self.groups.iter().flatten().map(|p| {
            let mut hash = DefaultHasher::new();
            p.address.hash(&mut hash);
            ((hash.finish() << 2) | (u64::from(!p.name.is_empty()) << 1)) as i64
        }));
        let mut frame = vec![0; words as usize];
        // Counts describe the contiguous people buffer; frame has exactly the
        // exclusive word capacity returned by the same component above.
        let valid = unsafe {
            message_details::stui_mail_details_project(
                &counts, people.as_ptr(), people.len() as i32, 0, false, false,
                frame.as_mut_ptr(), words,
            )
        };
        if !valid { return String::new() }
        let mut text = String::new();
        for row in frame.chunks_exact(2) {
            let descriptor = row[0] as u64;
            let group = ((descriptor >> 4) & 15) as usize;
            match descriptor & 15 {
                2 => { // Heading
                    if !text.is_empty() { text.push_str("\n\n"); }
                    text.push_str(labels[group]);
                }
                3 => { // Participant; contact lookup, actions and pictures are disabled.
                    let person = &self.groups[group][(descriptor >> 16) as usize];
                    let (name, address) = parts(&person.name, &person.address);
                    text.push('\n');
                    append_person(&mut text, name, address);
                }
                _ => {} // The host binds its own selected date, if it exists.
            }
        }
        text
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compact_sender_preserves_actual_address_without_repeating_it() {
        assert_eq!(compact_sender("A", "a@example.org"), "A <a@example.org>");
        assert!(matches!(compact_sender("ME@example.org", "me@example.org"), Cow::Borrowed("me@example.org")));
        assert_eq!(compact_sender("", ""), "");
        assert_eq!(compact_sender("List", ""), "List");
    }

    #[test]
    fn directional_overrides_cannot_reorder_the_bound_mailbox() {
        assert_eq!(compact_sender("ليلى", "a@example.org"), "ليلى <a@example.org>");
        assert_eq!(compact_sender("ليلى\u{202e}", "a@example.org"), r"ليلى\u{202E} <a@example.org>");
        assert_eq!(compact_sender("", "a\u{2067}b@example.org"), r"a\u{2067}b@example.org");
    }

    #[test]
    fn details_bind_only_present_groups_and_their_own_participants() {
        let mut envelope = Envelope::default();
        let labels = ["Auteur", "Expéditeur", "Répondre à", "À", "Cc", "Cci"];
        assert_eq!(envelope.details_text(&labels), "");
        envelope.groups[0].push(Participant { name: "A".into(), address: "a@example.org".into() });
        envelope.groups[3].push(Participant { name: "".into(), address: "b@example.org".into() });
        envelope.groups[3].push(Participant { name: "c@example.org".into(), address: "c@example.org".into() });
        envelope.groups[5].push(Participant { name: "D".into(), address: "d@example.org".into() });
        assert_eq!(envelope.details_text(&labels),
            "Auteur\nA <a@example.org>\n\nÀ\nb@example.org\nc@example.org\n\nCci\nD <d@example.org>");
    }
}
