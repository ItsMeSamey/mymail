//! Strict composer IDs: unlike the received-message threading scanner,
//! an invalid tail invalidates the whole header. Return a slice into the input.
use alloc::string::String;

/// A single canonical message identifier, never an arbitrary header line.
#[derive(Clone, PartialEq, Eq)]
pub struct ReplyId(String);

impl ReplyId {
    pub(super) fn from_header(header: &str) -> Option<Self> {
        parse_ids(header, true).map(|id| Self(String::from(id)))
    }

    /// An original Message-ID is a single field value, not an In-Reply-To list.
    pub fn from_message_id(header: &str) -> Option<Self> {
        parse_ids(header, false).map(|id| Self(String::from(id)))
    }

    pub fn from_stored(id: String) -> Option<Self> {
        (parse_ids(&id, false) == Some(id.as_str())).then_some(Self(id))
    }

    pub fn as_str(&self) -> &str { &self.0 }
}

fn atext(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b"!#$%&'*+-/=?^_`{|}~".contains(&b)
}

fn dot_atom(mut src: &[u8]) -> Option<&[u8]> {
    loop {
        let n = src.iter().take_while(|&&b| atext(b)).count();
        if n == 0 { return None; }
        src = &src[n..];
        match src.strip_prefix(b".") {
            Some(next) => src = next,
            None => return Some(src),
        }
    }
}

// Whitespace and comments may surround, but never split, an identifier.
// Nesting is input-bounded and needs neither recursion nor a scratch buffer.
fn cfws(mut src: &[u8]) -> Option<&[u8]> {
    let mut depth = 0usize;
    while let Some((&b, rest)) = src.split_first() {
        src = match b {
            b' ' | b'\t' => rest,
            b'\r' => {
                let next = rest.strip_prefix(b"\n")?;
                if !matches!(next.first(), Some(b' ' | b'\t')) { return None; }
                &next[1..]
            }
            b'(' => { depth += 1; rest }
            _ if depth == 0 => break,
            b')' => { depth -= 1; rest }
            b'\\' => {
                let (&escaped, next) = rest.split_first()?;
                if !(escaped == b'\t' || (32..=126).contains(&escaped)) { return None; }
                next
            }
            33..=126 => rest,
            _ => return None,
        };
    }
    (depth == 0).then_some(src)
}

fn parse_ids(header: &str, list: bool) -> Option<&str> {
    let mut src = cfws(header.as_bytes())?;
    let mut first = None;
    while !src.is_empty() {
        if !list && first.is_some() { return None; }
        let start = header.len() - src.len();
        src = dot_atom(src.strip_prefix(b"<")?)?.strip_prefix(b"@")?;
        src = if let Some(literal) = src.strip_prefix(b"[") {
            let end = literal.iter().position(|&b| !matches!(b, 33..=90 | 94..=126))?;
            literal[end..].strip_prefix(b"]")?
        } else {
            dot_atom(src)?
        };
        src = src.strip_prefix(b">")?;
        if first.is_none() { first = header.get(start..header.len() - src.len()); }
        src = cfws(src)?;
    }
    first
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn returns_the_original_first_id_only_after_validating_the_entire_list() {
        let id = "<a.b.c@[]>";
        let header = alloc::format!(" (ignored <not@this> (escaped\\)paren))\r\n\t{id}<b@[a>@b]>(end)");
        let parsed = parse_ids(&header, true).unwrap();
        assert_eq!(parsed, id);
        assert_eq!(parsed.as_ptr(), header[header.find(id).unwrap()..].as_ptr());
        for bad in ["", "(only <x@y>)", "<x@y>junk", "<x@y><broken>", "<x..z@y>",
            "<x@y.>", "<x@a.[]>", "<x@[b\\c]>", "<x@über>", "<x@y>\r\n<z@b>",
            "(\\\n)<x@y>", "(unterminated<x@y>", "<x(comment)@y>", "<\"x\"@y>"] {
            assert_eq!(parse_ids(bad, true), None, "{bad:?}");
        }
    }

    #[test]
    fn persisted_target_must_be_exactly_one_canonical_identifier() {
        for bad in ["", " <x@y>", "<x@y> ", "<x@y><z@t>", "(hidden)<x@y>", "<x@y>\0"] {
            assert!(ReplyId::from_stored(String::from(bad)).is_none());
        }
        assert_eq!(ReplyId::from_stored(String::from("<x@[]>")).unwrap().as_str(), "<x@[]>");
    }

    #[test]
    fn original_message_id_requires_a_single_id_not_the_first_of_a_list() {
        for (raw, expected) in [
            (" (skip <fake@id>)\r\n\t<a.b.c@[mail]> (end)", Some("<a.b.c@[mail]>")),
            ("<a@b><c@d>", None), ("<a@b> junk", None), ("(only <a@b>)", None),
        ] {
            assert_eq!(ReplyId::from_message_id(raw).as_ref().map(ReplyId::as_str), expected);
        }
    }

    #[test]
    fn deeply_nested_comments_do_not_consume_call_stack() {
        let header = alloc::format!("{}ignored{}<x@y>", "(".repeat(10_000), ")".repeat(10_000));
        assert_eq!(parse_ids(&header, true), Some("<x@y>"));
    }
}
