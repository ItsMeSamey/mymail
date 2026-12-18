//! TextBodyBuilder placement and UTF-16 draft body ranges. HTML conversion and
//! signature sanitization must precede this assembly, never follow insertion.
use alloc::vec::Vec;
#[cfg(feature = "compose-launch")]
use crate::compose_presentation::QuoteHtml;

#[derive(Clone, Copy)]
pub struct MimeTree {
    pub alternative: bool,
    pub related: bool,
    pub mixed: bool,
}
impl MimeTree {
    pub fn new(html: bool, attachments: bool, inline: bool) -> Self {
        Self { alternative: html, related: html && inline, mixed: attachments }
    }
}

/// Android materializer operations. MIME byte encoding, boundary generation,
/// attachment streams, and provider work stay with the existing host APIs.
/// Values are private wire ordinals; zero is the end of the program.
#[repr(u8)]
enum MimeOp {
    Html = 1, OpenAlternative, AddPlain, HtmlPart, Related, AddHtml,
    Plain, MixPlain, MixAlternative, Install, DraftIdentity,
}

impl MimeTree {
    /// Run the same layout as the Rust serializer while preserving Android's
    /// observable order: render HTML before allocating the alternative, write
    /// plain before related, allocate mixed before wrapping its first child,
    /// and publish the body before adding the optional draft identity header.
    /// Group presence is independent of any individual attachment's readiness.
    /// One scalar, no payload copies, allocations, or per-part JNI calls.
    pub fn android_program(self, body: BodyPlan, draft: bool) -> u64 {
        use MimeOp::*;
        let mut word = (body.plain as u64) << 3 | (body.rich as u64) << 4
            | (body.signature as u64) << 5 | (body.separator as u64) << 6;
        let mut offset = 8;
        let mut emit = |op: MimeOp| {
            word |= (op as u64) << offset;
            offset += 4;
        };
        if self.alternative {
            for op in [Html, OpenAlternative, AddPlain, HtmlPart] { emit(op); }
            if self.related { emit(Related); }
            emit(AddHtml);
        } else {
            emit(Plain);
        }
        if self.mixed { emit(if self.alternative { MixAlternative } else { MixPlain }); }
        emit(Install);
        if draft { emit(DraftIdentity); }
        word
    }
}

#[test]
fn materializer_program_preserves_legacy_order_for_every_topology() {
    let shapes: &[(bool, bool, bool, &[u8])] = &[
        (false, false, false, &[7, 10]),
        (false, false, true,  &[7, 10]),
        (false, true, false,  &[7, 8, 10]),
        (false, true, true,   &[7, 8, 10]),
        (true, false, false,  &[1, 2, 3, 4, 6, 10]),
        (true, false, true,   &[1, 2, 3, 4, 5, 6, 10]),
        (true, true, false,   &[1, 2, 3, 4, 6, 9, 10]),
        (true, true, true,    &[1, 2, 3, 4, 5, 6, 9, 10]),
    ];
    for &(html, files, inline, expected) in shapes {
        for draft in [false, true] {
            let plan = BodyPlan::new(draft, false, true, true, true);
            let word = MimeTree::new(html, files, inline).android_program(plan, draft);
            assert_eq!(word & 255, if draft { 24 } else { 96 });
            let mut tape = word >> 8;
            for &op in expected {
                assert_eq!(tape & 15, u64::from(op));
                tape >>= 4;
            }
            assert_eq!(tape, if draft { 11 } else { 0 });
        }
    }
}

/// Decide once for both representations. A hidden quote is retained for
/// later editing in a draft but never included in the outgoing message.
#[derive(Clone, Copy)]
pub struct BodyPlan {
    pub plain: bool,
    pub rich: bool,
    pub signature: bool,
    pub separator: bool,
}
impl BodyPlan {
    pub fn new(draft: bool, shown: bool, use_signature: bool, plain: bool, rich: bool) -> Self {
        let include = draft || shown;
        Self { plain: include && plain, rich: include && rich,
            signature: !draft && use_signature, separator: !draft }
    }
}

#[test]
fn draft_quoting_and_mime_nesting_are_independent() {
    let draft = BodyPlan::new(true, false, true, true, true);
    assert!(draft.plain && draft.rich && !draft.signature && !draft.separator);
    let hidden = BodyPlan::new(false, false, true, true, true);
    assert!(!hidden.plain && !hidden.rich && hidden.signature && hidden.separator);
    let rich = BodyPlan::new(false, true, false, false, true);
    assert!(!rich.plain && rich.rich && !rich.signature && rich.separator);
    let text = MimeTree::new(false, true, true);
    assert!(text.mixed && !text.alternative && !text.related);
    let nested = MimeTree::new(true, false, true);
    assert!(!nested.mixed && nested.alternative && nested.related);
}

#[derive(Clone, Copy, Default)]
pub struct BodyOptions {
    pub include_quote: bool,
    pub reply_after_quote: bool,
    pub signature_before_quote: bool,
    pub append_signature: bool,
    /// Whether the original signature was nonempty before HTML conversion.
    pub original_signature_present: bool,
    pub insert_separator: bool,
}
pub struct BuiltBody {
    pub text: Vec<u16>,
    pub composed_offset: usize,
    pub composed_length: usize,
}
fn ascii(out: &mut Vec<u16>, value: &str) { out.extend(value.bytes().map(u16::from)); }
fn signature_plain(out: &mut Vec<u16>, signature: &[u16], original_present: bool) {
    if original_present { ascii(out, "\r\n"); out.extend_from_slice(signature); }
}
/// `signature` is plain text (HTML signatures must already be converted).
pub fn build_plain(content: &[u16], signature: &[u16], quote: &[u16], options: BodyOptions) -> BuiltBody {
    let mut capacity = content.len();
    if options.include_quote { capacity += quote.len() + if options.reply_after_quote { 2 } else { 4 }; }
    if options.append_signature && options.original_signature_present { capacity += 2 + signature.len(); }
    let mut text = Vec::with_capacity(capacity);
    let mut offset = 0;
    if options.include_quote && options.reply_after_quote {
        text.extend_from_slice(quote);
        ascii(&mut text, "\r\n");
        offset = text.len();
    }
    text.extend_from_slice(content);
    let early = options.reply_after_quote || options.signature_before_quote;
    if options.append_signature && (!options.include_quote || early) { signature_plain(&mut text, signature, options.original_signature_present); }
    if options.include_quote && !options.reply_after_quote {
        ascii(&mut text, "\r\n\r\n");
        text.extend_from_slice(quote);
    }
    if options.include_quote && options.append_signature && !early { signature_plain(&mut text, signature, options.original_signature_present); }
    BuiltBody { text, composed_offset: offset, composed_length: content.len() }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum BodyError { MissingHtmlQuote }
/// `content_fragment` is textToHtmlFragment output; `signature_fragment` is
/// either sanitized HTML or converted plain signature. Raw HTML is not accepted
/// as user text by this interface. The borrowed quote is never mutated.
#[cfg(feature = "compose-launch")]
pub fn build_html(content_fragment: &[u16], signature_fragment: &[u16], quote: Option<&QuoteHtml>, options: BodyOptions) -> Result<BuiltBody, BodyError> {
    let (source, header, footer) = if options.include_quote {
        let q = quote.ok_or(BodyError::MissingHtmlQuote)?;
        (q.source.as_slice(), q.header, q.footer)
    } else {
        (&[][..], 0, 0)
    };
    Ok(assemble_html(content_fragment, signature_fragment, source, header, footer, options))
}

/// Both hosts pass a borrowed quote. Emit each UTF-16 unit once, preserving
/// even old drafts whose header and footer offsets are in reverse order.
pub fn assemble_html(
    content: &[u16], signature: &[u16], quote: &[u16], header: usize, footer: usize,
    options: BodyOptions,
) -> BuiltBody {
    let signature = if options.append_signature { signature } else { &[] };
    let quote = if options.include_quote { quote } else { &[] };
    let mut text = Vec::with_capacity(content.len() + signature.len() + quote.len() + 48);
    let early = !options.include_quote || options.reply_after_quote || options.signature_before_quote;
    let header = if header <= quote.len() { header } else { 0 };
    let footer = footer.min(quote.len());
    let (before, after) = quote.split_at(footer);
    let late = if early { &[][..] } else { signature };
    // Split the logical sequence (before, late signature, after) without
    // cloning the entire quoted document or shifting two inserted spans.
    let mut tail = [before, late, after];
    if options.include_quote {
        let mut remaining = if options.reply_after_quote { footer } else { header };
        for part in &mut tail {
            let current = *part;
            let (left, right) = current.split_at(remaining.min(current.len()));
            text.extend_from_slice(left);
            remaining -= left.len();
            *part = right;
        }
        if options.insert_separator && options.reply_after_quote { ascii(&mut text, "<br clear=\"all\">"); }
    } else {
        ascii(&mut text, "<!DOCTYPE html><html><body>");
    }
    let offset = text.len();
    text.extend_from_slice(content);
    if early { text.extend_from_slice(signature); }
    if options.include_quote {
        if options.insert_separator && !options.reply_after_quote { ascii(&mut text, "<br><br>"); }
        for part in tail { text.extend_from_slice(part); }
    } else {
        ascii(&mut text, "</body></html>");
    }
    BuiltBody { text, composed_offset: offset, composed_length: content.len() }
}

pub struct Restored<'a> {
    pub offset: usize,
    pub authored: &'a [u16],
    pub quote: alloc::borrow::Cow<'a, [u16]>,
}

/// Undo draft insertion without normalizing the source. A missing/invalid
/// plain span leaves the entire part in the editor. Never guess an HTML
/// insertion point from negative or overflowing metadata.
pub fn restore(text: &[u16], html: bool, offset: i32, length: i32) -> Result<Option<Restored<'_>>, ()> {
    split(text, html, offset, length, true)
}

/// Noninteractive draft access must reject stale HTML ranges, not infer a new
/// authored body from them. Offsets and CRLF placement still use editor units.
pub fn restore_exact(text: &[u16], html: bool, offset: i32, length: i32) -> Result<Option<Restored<'_>>, ()> {
    split(text, html, offset, length, false)
}

fn split(text: &[u16], html: bool, offset: i32, length: i32, recover: bool) -> Result<Option<Restored<'_>>, ()> {
    use alloc::borrow::Cow;
    let Some(end) = offset.checked_add(length) else { return Ok(None) };
    if offset < 0 || length < 0 { return Ok(None); }
    let (start, end) = if end as usize <= text.len() {
        (offset as usize, end as usize)
    } else if html && recover {
        // Externally edited HTML: keep all markup as the original quote.
        (0, 0)
    } else {
        return Ok(None);
    };
    let before = &text[..start];
    let after = &text[end..];
    let quote = if start == 0 {
        Cow::Borrowed(if html { after } else { after.strip_prefix(&[13, 10, 13, 10]).unwrap_or(after) })
    } else if end == text.len() {
        Cow::Borrowed(if html { before } else { before.strip_suffix(&[13, 10]).unwrap_or(before) })
    } else if start == end {
        Cow::Borrowed(text)
    } else {
        let mut joined = Vec::new();
        joined.try_reserve_exact(before.len() + after.len()).map_err(|_| ())?;
        joined.extend_from_slice(before);
        joined.extend_from_slice(after);
        Cow::Owned(joined)
    };
    Ok(Some(Restored { offset: start, authored: &text[start..end], quote }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::string::String;

    #[test]
    fn restore_preserves_blank_payloads_and_never_wraps_the_span() {
        for (text, start) in [(&[13, 10, 13, 10, 90][..], 0), (&[90, 13, 10][..], 3)] {
            let result = restore(text, false, start, 0).unwrap().unwrap();
            assert_eq!(result.quote.as_ref(), &[90]);
            assert!(result.authored.is_empty());
        }
        let source = &[0xd800, 65, 66, 0];
        let result = restore(source, true, 1, 2).unwrap().unwrap();
        assert_eq!(result.quote.as_ref(), &[0xd800, 0]);
        assert_eq!(result.authored, &[65, 66]);
        assert!(restore(source, true, i32::MAX, 1).unwrap().is_none());
        assert!(restore(source, false, -1, 1).unwrap().is_none());
        assert_eq!(restore(source, true, 5, 1).unwrap().unwrap().quote.as_ref(), source);
    }

    #[test]
    fn exact_draft_ranges_never_recover_or_normalize() {
        let text = [0xd800, 65, 66, 0xdc00];
        for html in [false, true] {
            for (offset, length) in [(-1, 1), (0, -1), (5, 0), (4, 1), (i32::MAX, 1)] {
                assert!(restore_exact(&text, html, offset, length).unwrap().is_none());
            }
            let parts = restore_exact(&text, html, 1, 2).unwrap().unwrap();
            assert_eq!(parts.authored, &[65, 66]);
            assert_eq!(parts.quote.as_ref(), &[0xd800, 0xdc00]);
            let empty = restore_exact(&text, html, 2, 0).unwrap().unwrap();
            assert_eq!(empty.quote.as_ref(), &text);
            assert!(empty.authored.is_empty());
        }
    }

    #[test]
    fn offsets_count_utf16_and_signatures_never_enter_the_draft_span() {
        let units = |value: &str| value.encode_utf16().collect::<Vec<_>>();
        let source = units("「🗨」");
        let message = units("💌");
        for (after, expected, offset) in [(false, "「💌🗨sig」", 1), (true, "「🗨💌sig」", 3)] {
            let options = BodyOptions {
                include_quote: true, reply_after_quote: after, append_signature: true,
                original_signature_present: true, ..BodyOptions::default()
            };
            let body = assemble_html(&message, &units("sig"), &source, 1, 3, options);
            assert_eq!(String::from_utf16(&body.text).unwrap(), expected);
            assert_eq!((body.composed_offset, body.composed_length), (offset, 2));
        }
        assert_eq!(source, units("「🗨」"));
    }
}
