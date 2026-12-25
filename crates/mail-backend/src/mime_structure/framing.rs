//! MIME framing is byte-oriented: neither body selection nor delimiter matching
//! requires decoding/allocating an attachment, or assuming it contains UTF-8.
use alloc::{borrow::Cow, string::String, vec::Vec};

/// A digest member without its own Content-Type is an encapsulated message,
/// not a text/plain leaf. This default belongs only to the direct parent.
pub fn default_child_type(parent: &str) -> &'static str {
    if parent.eq_ignore_ascii_case("multipart/digest") { "message/rfc822" } else { "text/plain" }
}

pub struct ContentType<'a> {
    pub kind: &'a str,
    pub boundary: Option<Cow<'a, str>>,
    pub start: Option<Cow<'a, str>>,
    pub charset: Option<Cow<'a, str>>,
    pub named: bool,
}

pub struct Disposition<'a> {
    pub kind: &'a str,
    pub named: bool,
}

fn token(b: u8) -> bool {
    b.is_ascii_graphic() && !b"()<>@,;:\\\"/[]?=".contains(&b)
}

fn hws(s: &str) -> &str {
    s.trim_start_matches([' ', '\t'])
}

fn take_token(s: &str) -> Option<(&str, &str)> {
    let n = s.bytes().take_while(|&b| token(b)).count();
    (n != 0).then(|| s.split_at(n))
}

// Borrow the ordinary case; allocate only if a quoted-pair changes the value.
fn value(s: &str) -> Option<(Cow<'_, str>, &str)> {
    let Some(s) = s.strip_prefix('"') else {
        let (v, rest) = take_token(s)?;
        return Some((Cow::Borrowed(v), rest));
    };
    quoted::<false>(s)
}

// Serialized account headers can contain literal UTF-8. Wire framing uses
// the same decoder but keeps its original ASCII-only grammar.
fn quoted<const UTF8: bool>(s: &str) -> Option<(Cow<'_, str>, &str)> {
    fn quoted_byte(b: u8) -> bool {
        matches!(b, b'\t' | b' '..=b'~')
    }
    let bytes = s.as_bytes();
    let mut out: Option<String> = None;
    let (mut start, mut i) = (0, 0);
    while i < bytes.len() {
        match bytes[i] {
            b'"' => {
                let v = match out {
                    Some(mut buf) => {
                        buf.push_str(&s[start..i]);
                        Cow::Owned(buf)
                    }
                    None => Cow::Borrowed(&s[..i]),
                };
                return Some((v, &s[i + 1..]));
            }
            b'\\' => {
                let first = i + 1;
                let &b = bytes.get(first)?;
                let len = if quoted_byte(b) { 1 } else if UTF8 && !b.is_ascii() {
                    s[first..].chars().next()?.len_utf8()
                } else { return None; };
                let buf = out.get_or_insert_with(String::new);
                buf.push_str(&s[start..i]);
                i = first + len;
                buf.push_str(&s[first..i]);
                start = i;
            }
            b if quoted_byte(b) || (UTF8 && !b.is_ascii()) => i += 1,
            _ => return None,
        }
    }
    None
}

/// A single field from a serialized account header. Preserve the original
/// store's literal unquoted values and UTF-8 names. For quoted-pairs use the
/// same MIME grammar as complete imported mail, consuming the entire field.
pub fn stored_parameter(raw: &str) -> Option<Cow<'_, str>> {
    let Some(inner) = raw.strip_prefix('"') else { return Some(Cow::Borrowed(raw)); };
    let (decoded, tail) = quoted::<true>(inner)?;
    tail.is_empty().then_some(decoded)
}

// One bounded scanner for MIME tokens, quoted-pairs and parameter separators.
// Consumers decide which parameters (and duplicates) their operation understands.
fn parameters<'a>(raw: &'a str, media: bool,
    mut visit: impl FnMut(&'a str, Cow<'a, str>) -> Option<()>) -> Option<&'a str> {
    if raw.len() > super::MAX_HEADERS { return None; }
    let raw = hws(raw);
    let (_, mut rest) = take_token(raw)?;
    if media { (_, rest) = take_token(rest.strip_prefix('/')?)?; }
    let kind = &raw[..raw.len() - rest.len()];
    for _ in 0..128 {
        rest = hws(rest);
        if rest.is_empty() { return Some(kind); }
        let (attr, tail) = take_token(hws(rest.strip_prefix(';')?))?;
        let (v, tail) = value(hws(hws(tail).strip_prefix('=')?))?;
        visit(attr, v)?;
        rest = tail;
    }
    hws(rest).is_empty().then_some(kind)
}

/// Reader format policy differs from Forward admission: unrelated parameters
/// and unrecognized delsp values do not suppress a unique format=flowed.
pub(crate) fn reader_plain_flowed(raw: &str) -> Option<bool> {
    let (mut format, mut delsp) = (None, None);
    let (mut duplicate_format, mut duplicate_delsp) = (false, false);
    let kind = parameters(raw, true, |name, value| {
        if name.eq_ignore_ascii_case("format") {
            duplicate_format |= format.replace(value.eq_ignore_ascii_case("flowed")).is_some();
        } else if name.eq_ignore_ascii_case("delsp") {
            duplicate_delsp |= delsp.replace(value.eq_ignore_ascii_case("yes")).is_some();
        }
        Some(())
    })?;
    (kind.eq_ignore_ascii_case("text/plain") && !duplicate_format && format == Some(true))
        .then_some(!duplicate_delsp && delsp == Some(true))
}

/// Strict original needed by an inline Forward. None for unknown parameters;
/// the inner None denotes fixed text, Some(delsp) denotes format=flowed.
pub fn forward_plain_format(raw: &str) -> Option<(Cow<'_, str>, Option<bool>)> {
    let (mut charset, mut flowed, mut delsp) = (None, None, None);
    let kind = parameters(raw, true, |name, value| {
        if name.eq_ignore_ascii_case("charset") && charset.is_none() && !value.is_empty() {
            charset = Some(value);
        } else if name.eq_ignore_ascii_case("format") && flowed.is_none() {
            flowed = Some(if value.eq_ignore_ascii_case("flowed") { true }
                else if value.eq_ignore_ascii_case("fixed") { false } else { return None });
        } else if name.eq_ignore_ascii_case("delsp") && delsp.is_none() {
            delsp = Some(if value.eq_ignore_ascii_case("yes") { true }
                else if value.eq_ignore_ascii_case("no") { false } else { return None });
        } else { return None; }
        Some(())
    })?;
    if !kind.eq_ignore_ascii_case("text/plain") || (delsp.is_some() && flowed != Some(true)) { return None; }
    Some((charset.unwrap_or(Cow::Borrowed("")), flowed.unwrap_or(false).then_some(delsp.unwrap_or(false))))
}

fn parse<const STRUCTURE_ONLY: bool>(raw: &str, media: bool) -> Option<ContentType<'_>> {
    let mut result = ContentType { kind: "", boundary: None, start: None, charset: None, named: false };
    result.kind = parameters(raw, media, |attr, v| {
        // Extended filenames and continuations are still attachment markers.
        // Do not fall back to the default related root or charset for an
        // extended structural parameter we do not interpret.
        let (base, extended) = attr.split_once('*').map_or((attr, false), |(s, _)| (s, true));
        // The attachment counter needs only a valid media type and multipart
        // boundary. Names (including continuation pairs), charset and start
        // don't affect its tree; display selection retains its stricter checks.
        if STRUCTURE_ONLY && !base.eq_ignore_ascii_case("boundary") { return Some(()); }
        if base.eq_ignore_ascii_case("name") || base.eq_ignore_ascii_case("filename") {
            if result.named {
                return None;
            }
            result.named = true;
            return Some(());
        }
        let slot = if base.eq_ignore_ascii_case("boundary") {
            if !valid_boundary(&v) {
                return None;
            }
            &mut result.boundary
        } else if base.eq_ignore_ascii_case("charset") {
            // A repeated Content-Type charset can still identify one decoder.
            // Compare the unquoted labels, not aliases or trimmed values.
            if media && !extended && result.charset.as_deref().is_some_and(|first| {
                first.eq_ignore_ascii_case(&v) && v.bytes().all(token)
            }) {
                return Some(());
            }
            &mut result.charset
        } else if base.eq_ignore_ascii_case("start") {
            &mut result.start
        } else {
            return Some(());
        };
        if extended || v.is_empty() || slot.replace(v).is_some() {
            return None;
        }
        Some(())
    })?;
    Some(result)
}

pub fn content_type(raw: &str) -> Option<ContentType<'_>> {
    parse::<false>(raw, true)
}

pub(crate) fn structural_type(raw: &str) -> Option<ContentType<'_>> {
    parse::<true>(raw, true)
}

pub fn disposition(raw: &str) -> Option<Disposition<'_>> {
    let m = parse::<false>(raw, false)?;
    Some(Disposition { kind: m.kind, named: m.named })
}

fn valid_boundary(s: &str) -> bool {
    (1..=70).contains(&s.len())
        && !s.ends_with(' ')
        && s.bytes().all(|b| b.is_ascii_alphanumeric() || b"'()+_,-./:=? ".contains(&b))
}

pub fn children<'a>(
    data: &'a [u8],
    boundary: &str,
    limit: usize,
) -> Option<Vec<&'a [u8]>> {
    if limit == 0 || !valid_boundary(boundary) {
        return None;
    }
    let limit = limit.min(super::MAX_PARTS);
    let mut parts = Vec::new();
    let mut start = None;
    let mut offset = 0;
    for raw_line in data.split_inclusive(|&b| b == b'\n') {
        let at = offset;
        offset += raw_line.len();
        let line = match raw_line.strip_suffix(b"\n") {
            Some(s) => s.strip_suffix(b"\r").unwrap_or(s),
            None => raw_line,
        };
        let Some(suffix) = line.strip_prefix(b"--").and_then(|s| s.strip_prefix(boundary.as_bytes()))
        else {
            continue;
        };
        let (closing, padding) = suffix.strip_prefix(b"--").map_or((false, suffix), |s| (true, s));
        if !padding.iter().all(|&b| matches!(b, b' ' | b'\t')) {
            continue;
        }
        if let Some(first) = start {
            let part = &data[first..at];
            // The one line ending immediately before the separator belongs
            // to the delimiter, not to the message body (RFC 2046 §5.1.1).
            parts.push(part.strip_suffix(b"\r\n").or_else(|| part.strip_suffix(b"\n")).unwrap_or(part));
        }
        if closing {
            return (!parts.is_empty()).then_some(parts);
        }
        if parts.len() >= limit {
            return None;
        }
        start = Some(offset);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::format;

    #[test]
    fn structural_fields_preserve_case_and_quoted_pairs() {
        let ct = content_type(r#" Multipart/Related ; TITLE=";boundary=impostor" ; boundary="Ar-9" ; start="<a\"b;c>" "#).unwrap();
        assert_eq!(ct.kind, "Multipart/Related");
        assert!(matches!(ct.boundary, Some(Cow::Borrowed("Ar-9"))));
        assert_eq!(ct.start.as_deref(), Some("<a\"b;c>"));
        let ct = content_type("TEXT/plain; Charset=ISO-8859-1").unwrap();
        assert_eq!(ct.charset.as_deref(), Some("ISO-8859-1"));
        assert!(!ct.named);
    }

    #[test]
    fn stored_quoted_fields_consume_one_whole_value_and_keep_utf8_ids() {
        assert!(matches!(stored_parameter(r#""<猫@local>""#), Some(Cow::Borrowed("<猫@local>"))));
        assert_eq!(stored_parameter(r#""<\猫\@local>""#).as_deref(), Some("<猫@local>"));
        assert_eq!(stored_parameter(r#""part\\""#).as_deref(), Some("part\\"));
        assert!(stored_parameter(r#""part\""#).is_none());
        assert!(stored_parameter(r#""first"second""#).is_none());
        assert!(content_type(r#"multipart/related; start="<\猫\@local>""#).is_none());
    }

    #[test]
    fn filename_family_never_masquerades_as_an_inline_body() {
        for attr in ["name=\"\"", "FILENAME=report", "filename*=utf-8''report", "name*0*=ASCII''report"] {
            assert!(content_type(&format!("text/plain;{attr}")).unwrap().named);
            assert!(disposition(&format!("inline;{attr}")).unwrap().named);
        }
        let d = disposition("attachment;size=12").unwrap();
        assert_eq!(d.kind, "attachment");
        assert!(!d.named);
        assert!(disposition("inline;filename=a;filename*=utf-8''b").is_none());
    }

    #[test]
    fn repeated_ordinary_charsets_must_identify_one_label() {
        for params in [
            "charset=utf-8; charset=utf-8",
            r#"Charset="utf-8"; CHARSET=UTF-8; charset="UTF\-8""#,
        ] {
            let field = format!("text/html;{params}");
            assert_eq!(content_type(&field).unwrap().charset.as_deref(), Some("utf-8"));
        }
        for params in [
            "charset=utf-8;charset=utf-8;charset=us-ascii",
            "charset=utf-8;charset=utf8", // No decoder-specific alias folding.
            "charset=utf-8;charset*0=utf-8",
            "charset*=utf-8''utf-8;charset=utf-8",
            r#"charset="utf-8 ";charset="utf-8 ""#,
        ] {
            let field = format!("text/plain;{params}");
            assert!(content_type(&field).is_none());
            assert!(structural_type(&field).unwrap().charset.is_none());
        }
        assert!(disposition("inline;charset=a;charset=a").is_none());
        assert!(content_type("multipart/related;start=x;start=x").is_none());
    }

    #[test]
    fn malformed_or_ambiguous_parameters_do_not_fall_back() {
        for field in [
            "text", "text/plain extra", "text/plain;", "text/plain; charset=",
            "text/plain; charset*=utf-8''ascii", "text/plain; start*0=x",
            "text/plain; boundary=a;BOUNDARY=a", "text/plain; start=\"\"",
            "text/plain; start=\"<a>\";start=\"<b>\"", "text/plain; charset=a;charset=b",
            "text/plain;charset=\"a", "text/plain;charset=\"a\"b", "text/plain;a=\"a\rb\"",
            "text/plain;boundary=\"c;d\"", "text/plain;boundary=\"xy \"",
        ] {
            assert!(content_type(field).is_none(), "{field:?}");
        }
        let bounded = format!("text/plain{}", ";a=b".repeat(128));
        assert!(content_type(&bounded).is_some());
        assert!(content_type(&(bounded + ";b=c")).is_none());
    }

    #[test]
    fn split_preserves_bytes_and_matches_whole_delimiter_lines() {
        let wire = b"preamble --a\n--a \t\r\nH: a\r\n\r\nraw\xff\r\n--ab\r\n--a---\n--a x\n\r\n--a\n\nlast\n--a--\t\nepilogue\n--a\n";
        let parts = children(wire, "a", 2).unwrap();
        assert_eq!(parts, [&b"H: a\r\n\r\nraw\xff\r\n--ab\r\n--a---\n--a x\n"[..], &b"\nlast"[..]]);
        assert!(children(wire, "a", 1).is_none());
        assert_eq!(children(b"--xyz\n\nbody\n--xyz--", "xyz", 1).unwrap(), [&b"\nbody"[..]]);
    }

    #[test]
    fn incomplete_or_overbudget_multiparts_are_not_partial_results() {
        for wire in [&b"--m\r\nremaining"[..], b"--m--\n", b"--m\nx\n--m--\r", b"--m\nx--m--"] {
            assert!(children(wire, "m", 3).is_none());
        }
        let mut wire = b"--m\n\nbody\n".repeat(128);
        wire.extend_from_slice(b"--m--");
        assert_eq!(children(&wire, "m", usize::MAX).unwrap().len(), 128);
        wire.splice(0..0, b"--m\n\nother\n".iter().copied());
        assert!(children(&wire, "m", usize::MAX).is_none());
        assert!(children(b"--abc\na\n--abc--", "abc", 0).is_none());
    }
}
