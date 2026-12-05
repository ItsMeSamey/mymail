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
/// Input must reference length readable UTF-16 units from a JNI string. The
/// callback must consume the borrowed triples before returning.
#[no_mangle]
pub unsafe extern "C" fn mail_section_spans_v1(
    input: *const u16,
    length: usize,
    ctx: *mut c_void,
    receive: extern "C" fn(*mut c_void, *const i32, usize),
) -> bool {
    let text = unsafe { slice::from_raw_parts(input, length) };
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
    if result.is_err() {
        return false;
    }
    remove_indent(&mut spans[group..], text, common_indent);
    receive(ctx, spans.as_ptr(), spans.len());
    true
}
