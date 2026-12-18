//! Emit the plain and quoted spans used by both the reader and Inbox previews.
//! Ranges refer to the original UTF-16 text, including terminating line feeds.
use alloc::vec::Vec;
use core::{ffi::c_void, ops::Range, slice};

pub(super) fn scan<E>(
    text: &[u16],
    mut segment: impl FnMut(usize, Option<usize>, Range<usize>) -> Result<(), E>,
) -> Result<(), E> {
    let mut line_start = 0;
    let mut plain_start = 0;
    let mut previous_depth = 0;
    while line_start < text.len() {
        let mut i = line_start;
        let mut depth = 0;
        let mut indent = 0;
        while i < text.len() {
            match text[i] {
                32 => indent += 1,
                62 => {
                    depth += 1;
                    indent = 0;
                }
                _ => break,
            }
            i += 1;
        }
        if previous_depth == 0 && depth > 0 && plain_start != line_start {
            segment(0, Some(0), plain_start..line_start)?;
        }
        // A final unfinished line containing only quote prefixes does not
        // establish a new section in the original section extractor.
        if i == text.len() {
            break;
        }
        if depth == 0 && previous_depth != 0 {
            plain_start = line_start;
        }
        let blank = text[i] == 10;
        let end = text[i..]
            .iter()
            .position(|&u| u == 10)
            .map_or(text.len(), |p| i + p + 1);
        if depth > 0 {
            segment(depth, (!blank).then_some(indent), i - indent..end)?;
        }
        previous_depth = depth;
        line_start = end;
    }
    if previous_depth == 0 {
        segment(0, Some(0), plain_start..text.len())?;
    }
    Ok(())
}

// Each triple's start and end refer directly to text. Strip common indentation
// once per group so managed readers can borrow the same array for all sections.
fn remove_indent(spans: &mut [i32], text: &[u16], indent: usize) {
    if indent == 0 || indent == usize::MAX {
        return;
    }
    for span in spans.chunks_exact_mut(3) {
        let start = span[1] as usize;
        let end = span[2] as usize;
        let newline = usize::from(text[end - 1] == 10);
        span[1] += indent.min(end - start - newline) as i32;
    }
}

/// Return reader section depths and trimmed UTF-16 spans in one callback.
///
/// # Safety
/// Input must reference length readable UTF-16 units. The
/// callback must consume the borrowed triples before returning.
#[no_mangle]
pub unsafe extern "C" fn mail_section_spans_v1(
    input: *const u16,
    length: usize,
    ctx: *mut c_void,
    receive: extern "C" fn(*mut c_void, *const i32, usize),
) -> bool {
    let text = unsafe { slice::from_raw_parts(input, length) };
    let Some(spans) = section_spans(text) else { return false; };
    receive(ctx, spans.as_ptr(), spans.len());
    true
}

pub(super) fn section_spans(text: &[u16]) -> Option<Vec<i32>> {
    if text.len() > i32::MAX as usize { return None; }
    let mut spans = Vec::new();
    let mut previous_depth = 0;
    let mut group = 0;
    let mut common_indent = usize::MAX;
    let result = scan(text, |depth, indent, range| {
        if previous_depth != depth {
            remove_indent(&mut spans[group..], text, common_indent);
            group = spans.len();
            common_indent = usize::MAX;
            previous_depth = depth;
        }
        common_indent = common_indent.min(indent.unwrap_or(usize::MAX));
        if spans.len() > i32::MAX as usize - 3 {
            return Err(());
        }
        spans.try_reserve(3).map_err(|_| ())?;
        spans.extend_from_slice(&[depth as i32, range.start as i32, range.end as i32]);
        Ok(())
    });
    result.ok()?;
    remove_indent(&mut spans[group..], text, common_indent);
    Some(spans)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    fn sections(text: &[u16]) -> Vec<(i32, Vec<u16>)> {
        let spans = section_spans(text).expect("quote spans");
        let mut groups: Vec<(i32, Vec<u16>)> = Vec::new();
        for span in spans.chunks_exact(3) {
            let (depth, start, end) = (span[0], span[1] as usize, span[2] as usize);
            if groups.last().is_none_or(|previous| previous.0 != depth) {
                groups.push((depth, Vec::new()));
            }
            groups.last_mut().unwrap().1.extend_from_slice(&text[start..end]);
        }
        groups
    }

    #[test]
    fn scanner_preserves_quote_groups_and_indentation() {
        let fixtures: &[(&str, &[(i32, &str)])] = &[
            ("Hi Alice,\n\nare we still on for new Thursday?\n\nBest\nBob",
                &[(0, "Hi Alice,\n\nare we still on for new Thursday?\n\nBest\nBob")]),
            ("Hello\n\n", &[(0, "Hello\n\n")]),
            ("Alice <alice@example.org> wrote:\n> Hi there\n\nHi, what's up?",
                &[(0, "Alice <alice@example.org> wrote:\n"), (1, "Hi there\n"), (0, "\nHi, what's up?")]),
            ("Three\n\nBob <bob@example.org> wrote:\n> Two\n> \n> Alice <alice@example.org> wrote:\n>> One",
                &[(0, "Three\n\nBob <bob@example.org> wrote:\n"), (1, "Two\n\nAlice <alice@example.org> wrote:\n"), (2, "One")]),
            ("> Quoted text\n> ", &[(1, "Quoted text\n")]),
            (">>> One\n> Three\nFour\n>> Two\n", &[(3, "One\n"), (1, "Three\n"), (0, "Four\n"), (2, "Two\n")]),
            ("Quote header:\n> \n> Quoted text", &[(0, "Quote header:\n"), (1, "\nQuoted text")]),
            (">\n>  Quoted text\n>   \n> \n>  More quoted text", &[(1, "\nQuoted text\n \n\nMore quoted text")]),
        ];
        for &(text, expected) in fixtures {
            let units: Vec<_> = text.encode_utf16().collect();
            let expected: Vec<_> = expected.iter()
                .map(|&(depth, text)| (depth, text.encode_utf16().collect::<Vec<_>>()))
                .collect();
            assert_eq!(sections(&units), expected, "{text:?}");
        }
    }

    #[test]
    fn long_quote_keeps_each_original_utf16_unit() {
        let lines = ["alpha", "  beta 😄", "", "gamma\r"];
        let mut source = Vec::new();
        let mut expected = Vec::new();
        for i in 0..4096 {
            source.extend(">  ".encode_utf16());
            source.extend(lines[i % lines.len()].encode_utf16());
            source.push(10);
            expected.extend(lines[i % lines.len()].encode_utf16());
            expected.push(10);
        }
        source.extend(">  end".encode_utf16());
        expected.extend("end".encode_utf16());
        assert_eq!(sections(&source), [(1, expected)]);
    }

    #[test]
    fn spans_are_borrowed_ranges_even_for_unpaired_surrogates() {
        let quote = [62, 32, 0xd800, 10, 62, 32, 0xdc00];
        assert_eq!(section_spans(&quote).unwrap(), [1, 2, 4, 1, 6, 7]);
        assert_eq!(sections(&quote), [(1, vec![0xd800, 10, 0xdc00])]);
        let unquoted: Vec<_> = "Unquoted: 😄\n".repeat(3).encode_utf16().collect();
        assert_eq!(section_spans(&unquoted).unwrap(), [0, 0, unquoted.len() as i32]);
    }
}
