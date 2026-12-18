//! Legacy Autocrypt advisory, gossip and draft-state header grammar.
//! Inputs are unfolded by the platform. Key decoding, provider I/O and
//! making any trust decision about a message or key remain outside this module.
use alloc::vec::Vec;
use crate::compose_recipients::protection::Mode;

fn trim(input: &[u16], mut first: usize, mut end: usize) -> (i32, i32) {
    // Java String.trim(), not Unicode whitespace.
    while first < end && input[first] <= 32 { first += 1; }
    while first < end && input[end - 1] <= 32 { end -= 1; }
    (first as i32, end as i32)
}

/// [name.start, name.end, value.start, value.end] per parameter. Preserve the
/// first equals sign, including an empty name/value; split unconditionally at
/// semicolons (this is not the grammar for a MIME quoted parameter).
pub fn spans(input: &[u16]) -> Option<Vec<i32>> {
    i32::try_from(input.len()).ok()?;
    let mut out = Vec::new();
    let mut start = 0;
    for field in input.split(|&unit| unit == 59) {
        if let Some(local) = field.iter().position(|&unit| unit == 61) {
            let equal = start + local;
            let (ks, ke) = trim(input, start, equal);
            let (vs, ve) = trim(input, equal + 1, start + field.len());
            out.try_reserve(4).ok()?;
            out.extend([ks, ke, vs, ve]);
        }
        start += field.len() + 1;
    }
    Some(out)
}

// Typed host facts (including the result of the existing public-key decoder)
// never include addresses, key bytes, or arbitrary parameter values.
pub fn admission_table() -> [u8; 36] {
    core::array::from_fn(|facts| {
        if facts >= 32 {
            return u8::from(facts & 1 == 0 || facts & 2 != 0);
        }
        if facts & 1 != 0 { 1 } // unsupported explicit type
        else if facts & 2 == 0 { 2 } // missing key
        else if facts & 4 == 0 { 3 } // malformed key
        else if facts & 8 == 0 { 4 } // missing address
        else if facts & 16 != 0 { 5 } // unknown critical parameter
        else { 0 }
    })
}

pub fn draft_header(bits: u32) -> Option<Vec<u16>> {
    if bits > 31 { return None; }
    let mut out = Vec::new();
    out.try_reserve_exact(128).ok()?;
    let encryption = if bits & 1 == 0 { "encrypt=no; " } else { "encrypt=yes; " };
    out.extend(encryption.encode_utf16());
    for (bit, field) in [
        (4, "_is-reply-to-encrypted=yes; "),
        (2, "_sign-only=yes; "),
        (8, "_by-choice=yes; "),
        (16, "_pgp-inline=yes; "),
    ] {
        if bits & bit != 0 { out.extend(field.encode_utf16()); }
    }
    Some(out)
}

/// The local editor's stored preference, not key trust or permission to send.
pub struct DraftEditor {
    inline: bool,
    reply: bool,
    choice: Option<Mode>,
}

impl DraftEditor {
    pub fn wire(self) -> i32 {
        let mode = match self.choice {
            Some(Mode::Sign) => 0,
            Some(Mode::Disable) => 2,
            Some(Mode::Enable) => 3,
            None | Some(Mode::Default) => 1, // retain the current mode
        };
        i32::from(self.inline) | (i32::from(self.reply) << 1) | (mode << 2)
    }
}

const DRAFT_KEYS: [&[u8]; 5] = [
    b"encrypt", b"_sign-only", b"_is-reply-to-encrypted", b"_by-choice", b"_pgp-inline",
];

/// Parse the existing local draft field without an intermediate map or copied
/// unfolded header. Extensions are not consumed by the live composer.
pub fn draft_editor(input: &[u16]) -> Option<DraftEditor> {
    i32::try_from(input.len()).ok()?;
    let mut values = [None; DRAFT_KEYS.len()];
    // CR/LF removal can't change either delimiter; skip those units inside
    // the trimmed spans as well. Leave other whitespace and values untouched.
    let unfolded = |u: &u16| !matches!(*u, 10 | 13);
    for field in input.split(|&u| u == 59) {
        let Some(equal) = field.iter().position(|&u| u == 61) else { continue };
        let (ks, ke) = trim(field, 0, equal);
        let name = &field[ks as usize..ke as usize];
        // Locale.US lowercasing can't map a non-ASCII spelling onto one of
        // these literal keys (the Kelvin-sign-to-k mapping has no target).
        let index = DRAFT_KEYS.iter().position(|key| {
            name.iter().filter(|u| unfolded(u)).map(|&u| match u {
                65..=90 => u + 32,
                _ => u,
            }).eq(key.iter().copied().map(u16::from))
        });
        if let Some(index) = index {
            let (vs, ve) = trim(field, equal + 1, field.len());
            let yes = field[vs as usize..ve as usize].iter().filter(|u| unfolded(u)).copied().eq([121, 101, 115]);
            values[index] = Some(yes); // last recognized duplicate wins
        } else if name.first() != Some(&95) {
            return None; // unknown critical (including an empty name)
        }
    }
    let [encrypt, sign, reply, by_choice, inline] = values;
    let encrypt = encrypt?;
    Some(DraftEditor {
        inline: inline.unwrap_or(false),
        reply: reply.unwrap_or(false),
        choice: by_choice.unwrap_or(false).then_some(match (sign.unwrap_or(false), encrypt) {
            (true, _) => Mode::Sign,
            (false, true) => Mode::Enable,
            (false, false) => Mode::Disable,
        }),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::string::String;

    #[test]
    fn values_keep_extra_equals_empty_fields_and_non_ascii_space() {
        let raw: Vec<_> = " bad ; name =one=two; = ; NAME=last;\u{00a0}x = v\u{00a0}; a=".encode_utf16().collect();
        let rows = spans(&raw).unwrap();
        let pairs: Vec<_> = rows.chunks_exact(4).map(|s| (
            String::from_utf16(&raw[s[0] as usize..s[1] as usize]).unwrap(),
            String::from_utf16(&raw[s[2] as usize..s[3] as usize]).unwrap(),
        )).collect();
        assert_eq!(pairs.iter().map(|(a,b)| (a.as_str(), b.as_str())).collect::<Vec<_>>(), [
            ("name", "one=two"), ("", ""), ("NAME", "last"),
            ("\u{00a0}x", "v\u{00a0}"), ("a", ""),
        ]);
        assert_eq!(spans(&[0xd800, 61, 0xdfff]).unwrap(), [0, 1, 2, 3]);
    }

    #[test]
    fn conservative_admission_order_and_wire_rendering() {
        let flags = admission_table();
        assert_eq!(flags[1], 1);
        assert_eq!(flags[0], 2);
        assert_eq!(flags[2], 3);
        assert_eq!(flags[6], 4);
        assert_eq!(flags[14], 0);
        assert_eq!(flags[30], 5);
        assert_eq!(&flags[32..], &[1, 0, 1, 1]);
        assert_eq!(String::from_utf16(&draft_header(31).unwrap()).unwrap(),
            "encrypt=yes; _is-reply-to-encrypted=yes; _sign-only=yes; _by-choice=yes; _pgp-inline=yes; ");
        assert_eq!(String::from_utf16(&draft_header(0).unwrap()).unwrap(), "encrypt=no; ");
        assert!(draft_header(32).is_none());
    }

    #[test]
    fn editor_restore_uses_legacy_duplicates_and_never_infers_an_explicit_choice() {
        let plan = |s: &str| draft_editor(&s.encode_utf16().collect::<Vec<_>>()).map(DraftEditor::wire);
        assert_eq!(plan("ENC\r\nRYPT=no; encrypt=y\nes; _by-choice=yes; _sign-only=YES; _pgp-inline=yes; _is-reply-to-encrypted=yes"), Some(15));
        assert_eq!(plan("encrypt=yes; _by-choice=yes; _sign-only=yes"), Some(0));
        assert_eq!(plan("encrypt=yes; _by-choice=yes; _by-choice=no"), Some(4));
        assert_eq!(plan("encrypt=YES; _by-choice=yes; _unknown=opaque"), Some(8));
        assert_eq!(plan("encrypt=; _pgp-inline=\u{a0}yes\u{a0}"), Some(4));
        for invalid in ["", "ignored; _pgp-inline=yes", "encrypt=yes; critical=", "encrypt=no; =err",
                        "ENCRYPİT=yes", "encrypt=yes; \u{a0}_extension=ignored"] {
            assert_eq!(plan(invalid), None);
        }
    }
}
