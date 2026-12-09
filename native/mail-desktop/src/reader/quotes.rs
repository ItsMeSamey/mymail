//! Apply the Android reader's plain-text quote classification without deleting
//! literal prefixes from the selectable native document or from a reply.
use mail_reader_document::{InlineStyle, ReaderDocument, TextSpan};
use std::{ffi::c_void, slice};

unsafe extern "C" {
    fn mail_section_spans_v1(input: *const u16, len: usize, ctx: *mut c_void,
        receive: extern "C" fn(*mut c_void, *const i32, usize)) -> bool;
}

pub(super) fn plain(text: String) -> ReaderDocument {
    let mut doc = ReaderDocument::from_plain_owned(text);
    classify(&mut doc);
    doc.with_plain_links()
}

fn classify(doc: &mut ReaderDocument) {
    if !doc.text.contains('>') { return; }
    let len = doc.text.encode_utf16().count();
    let mut input = Vec::new();
    if len > i32::MAX as usize || input.try_reserve_exact(len).is_err() { return; }
    input.extend(doc.text.encode_utf16());
    // The linked mail backend borrows both input and context synchronously.
    unsafe { mail_section_spans_v1(input.as_ptr(), len, (doc as *mut ReaderDocument).cast(), receive); }
}

extern "C" fn receive(ctx: *mut c_void, data: *const i32, len: usize) {
    let doc = unsafe { &mut *ctx.cast::<ReaderDocument>() };
    let triples = unsafe { slice::from_raw_parts(data, len) };
    if let Some(spans) = quoted_lines(&doc.text, triples) { doc.spans = spans; }
}

fn quoted_lines(text: &str, triples: &[i32]) -> Option<Vec<TextSpan>> {
    let mut spans: Vec<TextSpan> = Vec::new();
    let mut lines = text.split_inclusive('\n');
    let (mut units, mut bytes) = (0, 0);
    let mut triples = triples.chunks_exact(3);
    if !triples.remainder().is_empty() { return None; }
    for row in &mut triples {
        if row[0] == 0 { continue; }
        let end = usize::try_from(row[2]).ok()?;
        // Each positive-depth triple ends at an original logical line end.
        // Its start omits the quote markers and common indent; keep both, and
        // translate from UTF-16 to UTF-8 once, in document order.
        let start = loop {
            let line = lines.next()?;
            let start = bytes;
            let previous = units;
            bytes += line.len();
            units += line.encode_utf16().count();
            if units > end { return None; }
            if units == end {
                if row[0] < 0 || !(previous..=end).contains(&usize::try_from(row[1]).ok()?) { return None; }
                break start;
            }
        };
        if let Some(last) = spans.last_mut().filter(|last| last.end == start) {
            last.end = bytes;
        } else {
            if spans.len() == ReaderDocument::MAX_SPANS { return None; }
            spans.try_reserve(1).ok()?;
            spans.push(TextSpan { start, end: bytes, style: InlineStyle::QUOTE });
        }
    }
    Some(spans)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_partial_styles_on_excess_ranges_or_invalid_utf16_line_ends() {
        let text = "> É\n.\n".repeat(ReaderDocument::MAX_SPANS + 1);
        let doc = plain(text.clone());
        assert_eq!(doc.text, text);
        assert!(doc.spans.is_empty());
        assert!(quoted_lines("> 🚲\n> b", &[1, 2, 5, 1, 7, 7]).is_none());
    }
}
