//! Strict composer IDs: unlike the received-message threading scanner,
//! an invalid tail invalidates the whole header. Return a slice into the input.
use alloc::{borrow::Cow, string::String};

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

/// Outgoing threading metadata. A compose link supplies In-Reply-To only;
/// a reply to an incoming message also supplies References ending in that ID.
#[derive(Clone, PartialEq, Eq)]
pub struct ReplyTarget {
    parent: ReplyId,
    ancestors: Option<String>,
}

// MimeMessage.setReferences() keeps this many ASCII bytes for the field body.
const REFERENCES_LIMIT: usize = 985;

/// Legacy setReferences receives platform-normalized UTF-16. Only an
/// oversized field is parsed. The grammar then admits ASCII alone, so ID
/// byte counts equal the host's UTF-16 lengths. No parent is synthesized.
pub fn compact_references(normalized: &[u16])
    -> Result<Option<Cow<'_, [u16]>>, alloc::collections::TryReserveError>
{
    if normalized.len() <= REFERENCES_LIMIT { return Ok(Some(Cow::Borrowed(normalized))); }
    if normalized.iter().any(|&unit| unit > 127) { return Ok(None); }
    let mut input = String::new();
    input.try_reserve_exact(normalized.len())?;
    for &unit in normalized { input.push(char::from(unit as u8)); }

    // Count the complete canonical list before selecting a contiguous suffix.
    // Malformed discarded IDs must still invalidate the entire field.
    let mut total = 0usize;
    let mut last = "";
    let Some(root) = visit_ids(&input, true, |id| {
        total += id.len() + 1;
        last = id;
    }) else { return Ok(None) };
    if last.len() > REFERENCES_LIMIT { return Ok(None); }

    let mut out = alloc::vec::Vec::new();
    out.try_reserve_exact(REFERENCES_LIMIT)?;
    if root.len() + 1 + last.len() > REFERENCES_LIMIT {
        out.extend(last.encode_utf16());
    } else {
        out.extend(root.encode_utf16());
        let mut skip = (total - 1).saturating_sub(REFERENCES_LIMIT);
        let mut first = true;
        let _ = visit_ids(&input, true, |id| {
            if first { first = false; }
            else if skip != 0 { skip = skip.saturating_sub(1 + id.len()); }
            else { out.push(32); out.extend(id.encode_utf16()); }
        });
    }
    Ok(Some(Cow::Owned(out)))
}

impl From<ReplyId> for ReplyTarget {
    fn from(parent: ReplyId) -> Self { Self { parent, ancestors: None } }
}

impl ReplyTarget {
    pub fn direct(parent: ReplyId, original_references: &str) -> Self {
        if parent.as_str().len() > REFERENCES_LIMIT { return Self::from(parent); }
        let budget = REFERENCES_LIMIT.saturating_sub(parent.as_str().len() + 1);
        let mut total = 0usize;
        let root = visit_ids(original_references, true, |id| total += 1 + id.len());
        let mut ancestors = String::new();
        // Only admit a complete list. Budget the root and the newest contiguous
        // suffix by complete identifiers; delimiters may occur in a domain literal.
        if let Some(root) = root.filter(|id| id.len() <= budget) {
            let canonical_len = total - 1;
            ancestors.reserve(canonical_len.min(budget));
            ancestors.push_str(root);
            let mut skip = canonical_len.saturating_sub(budget);
            let mut first = true;
            let _ = visit_ids(original_references, true, |id| {
                if first { first = false; }
                else if skip != 0 { skip = skip.saturating_sub(1 + id.len()); }
                else { ancestors.push(' '); ancestors.push_str(id); }
            });
        }
        Self { parent, ancestors: Some(ancestors) }
    }

    pub fn message_id(&self) -> &str { self.parent.as_str() }
    /// None for mailto; the empty string means the parent alone is References.
    pub fn ancestors(&self) -> Option<&str> { self.ancestors.as_deref() }

    pub fn references(&self) -> Option<Cow<'_, str>> {
        let prior = self.ancestors()?;
        Some(if prior.is_empty() { Cow::Borrowed(self.message_id()) }
             else { Cow::Owned(alloc::format!("{prior} {}", self.message_id())) })
    }

    /// Maildir stores the canonical chain from ingestion, not an inferred thread.
    /// An oversized parent may stand alone as In-Reply-To without References.
    pub fn from_ingested_chain(chain: &str) -> Option<Self> {
        let (prior, parent) = match chain.rsplit_once(' ') {
            Some(("", _)) => return None,
            Some((prior,parent)) => (Some(String::from(prior)),parent),
            None => ((chain.len() <= REFERENCES_LIMIT).then(String::new),chain),
        };
        Self::from_stored(parent.into(),prior)
    }

    pub fn from_stored(parent: String, ancestors: Option<String>) -> Option<Self> {
        let parent = ReplyId::from_stored(parent)?;
        if let Some(prior) = ancestors.as_deref() {
            if parent.as_str().len() > REFERENCES_LIMIT ||
                (!prior.is_empty() && (prior.len() > REFERENCES_LIMIT.saturating_sub(parent.as_str().len() + 1) ||
                    !prior.split(' ').all(|id| parse_ids(id, false) == Some(id)))) { return None; }
        }
        Some(Self { parent, ancestors })
    }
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
                let end = next.iter().position(|b| !matches!(b, b' ' | b'\t')).unwrap_or(next.len());
                // Inside a comment, FWS must be followed by content or the closing
                // parenthesis, not another fold. Between IDs the stock parser
                // accepts successive FWS runs.
                if depth != 0 && next.get(end) == Some(&b'\r') { return None; }
                &next[end..]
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
    visit_ids(header, list, |_| ())
}

fn visit_ids<'a>(header: &'a str, list: bool, mut visit: impl FnMut(&'a str)) -> Option<&'a str> {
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
        let id = header.get(start..header.len() - src.len())?;
        visit(id);
        first.get_or_insert(id);
        src = cfws(src)?;
    }
    first
}

#[cfg(test)]
mod tests {
    use super::*;

    // The strict compose parser owns the former Android MessageIdParser
    // cases. These are not fixtures for the permissive received thread scan.
    #[test]
    fn message_id_accepts_surrounding_cfws_and_complete_ordered_lists() {
        let left = "<left-side@right-side>";
        let id = "<left-side@domain.example>";
        let nested = "(".repeat(10_000) + &")".repeat(10_000);
        let single = |source: &str, expected: &str| {
            assert_eq!(parse_ids(source, false), Some(expected));
            let mut seen = alloc::vec::Vec::new();
            assert_eq!(visit_ids(source, true, |item| seen.push(item)), Some(expected));
            assert_eq!(seen, [expected]);
        };
        for value in [left, id, "<a.b.c@x.y.z>", "<left-side@[dtext]>"] {
            single(value, value);
        }
        for extra in [" ", "   ", "\t", "(comment)", "(comment one (nested comment (nested nested comment)))",
            " \r\n\t(comment \\(\r\n more comment)\r\n \t", nested.as_str()] {
            single(&alloc::format!("{extra}{id}"), id);
            single(&alloc::format!("{id}{extra}"), id);
            single(&alloc::format!("{extra}{id}{extra}"), id);
        }
        for sep in [" ", "", "\t", "\r\n ", "(comment <this.is@ignored>)"] {
            let input = alloc::format!("{left}{sep}{id}");
            let mut seen = alloc::vec::Vec::new();
            assert_eq!(visit_ids(&input, true, |item| seen.push(item)), Some(left));
            assert_eq!(seen, [left, id]);
        }
    }

    #[test]
    fn message_id_never_publishes_a_valid_prefix_as_a_valid_list() {
        for input in ["", "<left-side@domain.example> extra", "left-side@domain.example",
            "<@domain.example>", "<left-side>", "<left-side@>", "<first@example> <a.b..c@example>",
            "<one@domain.example> <two@domain.example> extra"] {
            assert!(parse_ids(input, false).is_none());
            assert!(parse_ids(input, true).is_none());
        }
    }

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
    fn direct_replies_and_mailto_have_distinct_wire_contracts() {
        let id = || ReplyId::from_message_id("<p@id>").unwrap();
        let link = ReplyTarget::from(id());
        assert!(link.references().is_none());
        for (original, expected) in [
            ("", "<p@id>"), ("(no ancestors)", "<p@id>"),
            ("<a@b>junk", "<p@id>"), ("<ok@id><bad>", "<p@id>"),
            ("(ignore <f@id>)<a@[b<c>d]>(x)\r\n\t<dup@id><dup@id>",
             "<a@[b<c>d]> <dup@id> <dup@id> <p@id>"),
        ] {
            let target = ReplyTarget::direct(id(), original);
            assert_eq!(target.references().as_deref(), Some(expected));
            let saved = ReplyTarget::from_stored(target.message_id().into(),target.ancestors.clone());
            assert!(saved.as_ref() == Some(&target));
        }
        for bad in [" <a@b>", "<a@b> ", "<a@b>  <c@d>", "<a@b><c@d>", "(x)<a@b>", "<bad>", "<a@b>\0"] {
            assert!(ReplyTarget::from_stored("<p@id>".into(), Some(bad.into())).is_none());
        }
    }

    #[test]
    fn cap_keeps_whole_root_and_newest_suffix_without_splitting_a_domain_literal() {
        fn sized(n: usize) -> String { alloc::format!("<{}@x>", "a".repeat(n - 4)) }
        let parent = || ReplyId::from_message_id("<p@id>").unwrap();
        for total in [984,985,986] {
            let root = "<r@id>";
            let suffix = "<x@[a<b>c]>";
            let middle = sized(total - root.len() - suffix.len() - 6 - 3);
            let input = alloc::format!("{root} {middle} {suffix}");
            let expected = if total <= 985 { alloc::format!("{input} <p@id>") }
                           else { alloc::format!("{root} {suffix} <p@id>") };
            assert_eq!(ReplyTarget::direct(parent(), &input).references().as_deref(), Some(expected.as_str()));
        }
        let large = sized(986);
        assert_eq!(ReplyTarget::direct(parent(), &large).references().as_deref(), Some("<p@id>"));
        assert!(ReplyTarget::from_stored("<p@id>".into(),Some(large.clone())).is_none());
        let exact = sized(985);
        assert_eq!(ReplyTarget::direct(ReplyId::from_message_id(&exact).unwrap(), "<x@y>").references().as_deref(), Some(exact.as_str()));
        let target = ReplyTarget::direct(ReplyId::from_message_id(&large).unwrap(), "<x@y>");
        assert_eq!(target.message_id(),large);
        assert!(target.references().is_none());
        assert!(ReplyTarget::from_ingested_chain(target.message_id()).as_ref() == Some(&target));
        for invalid in [" <p@id>", "<r@id>  <p@id>", "<r@id> ", "<a@b><p@id>"] {
            assert!(ReplyTarget::from_ingested_chain(invalid).is_none());
        }
        let valid = "<r@[a<b>c]> <p@id>";
        assert_eq!(ReplyTarget::from_ingested_chain(valid).unwrap().references().as_deref(), Some(valid));
    }

    #[test]
    fn folded_comments_do_not_forge_parent_or_ancestor_ids() {
        for comment in ["(x\r\n \r\n\ty)", "(nested (\r\n\t  \r\n  ))"] {
            assert!(ReplyId::from_message_id(&alloc::format!("{comment}<parent@id>")).is_none());
            let parent = ReplyId::from_message_id("<parent@id>").unwrap();
            let reply = ReplyTarget::direct(parent, &alloc::format!("<root@id>{comment}<last@id>"));
            assert_eq!(reply.references().as_deref(), Some("<parent@id>"));
        }
        for between in ["\r\n \t\r\n\t", "(\r\n \t(\r\n x)\r\n )", "(\r\n \\ \r\n )"] {
            let parent = ReplyId::from_message_id("<parent@id>").unwrap();
            let reply = ReplyTarget::direct(parent, &alloc::format!("<root@id>{between}<last@id>"));
            assert_eq!(reply.references().as_deref(), Some("<root@id> <last@id> <parent@id>"));
        }
    }

    #[test]
    fn deeply_nested_comments_do_not_consume_call_stack() {
        let header = alloc::format!("{}ignored{}<x@y>", "(".repeat(10_000), ")".repeat(10_000));
        assert_eq!(parse_ids(&header, true), Some("<x@y>"));
    }
}
