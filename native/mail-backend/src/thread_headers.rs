//! Match the legacy threading header grammar against Java UTF-16 code units.
use alloc::vec::Vec;
use core::{ffi::c_void, slice};

pub mod store;

fn atom(c: u16) -> bool {
    u8::try_from(c).is_ok_and(|b| b.is_ascii_alphanumeric() || b"!#$%&'*+-/=?^_`{|}~".contains(&b))
}

fn dot_atom(s: &[u16], mut i: usize) -> Option<usize> {
    loop {
        let start = i;
        while s.get(i).copied().is_some_and(atom) {
            i += 1;
        }
        if i == start {
            return None;
        }
        if s.get(i) != Some(&(b'.' as u16)) {
            return Some(i);
        }
        i += 1;
    }
}

fn delimited(s: &[u16], mut i: usize, close: u16) -> Option<usize> {
    i += 1;
    loop {
        let c = *s.get(i)?;
        i += 1;
        if c == close {
            return Some(i);
        }
        if c == b'\\' as u16 {
            // Java Pattern's unflagged dot excludes these five line terminators.
            if matches!(*s.get(i)?, 10 | 13 | 0x85 | 0x2028 | 0x2029) {
                return None;
            }
            i += 1;
        }
    }
}

fn match_end(s: &[u16], start: usize) -> Option<usize> {
    let left = start + 1;
    let at = if s.get(left) == Some(&(b'"' as u16)) {
        delimited(s, left, b'"' as u16)?
    } else {
        dot_atom(s, left)?
    };
    if s.get(at) != Some(&(b'@' as u16)) {
        return None;
    }
    let right = at + 1;
    let end = if s.get(right) == Some(&(b'[' as u16)) {
        delimited(s, right, b']' as u16)?
    } else {
        dot_atom(s, right)?
    };
    (s.get(end) == Some(&(b'>' as u16))).then_some(end + 1)
}

fn matches(s: &[u16]) -> impl Iterator<Item = (usize, usize)> + '_ {
    let mut i = 0;
    core::iter::from_fn(move || {
        while let Some(offset) = s[i..].iter().position(|&c| c == b'<' as u16) {
            let start = i + offset;
            if let Some(end) = match_end(s, start) {
                i = end;
                return Some((start, end));
            }
            i = start + 1;
        }
        None
    })
}

/// Pairs index References, with a complemented start marking the optional reply.
fn thread_spans(references: &[u16], reply: &[u16]) -> Vec<i32> {
    let mut spans = Vec::new();
    let reply = matches(reply)
        .next()
        .map(|(start, end)| (start, end, &reply[start..end]));
    let mut found = false;
    for (start, end) in matches(references) {
        spans.extend([start as i32, end as i32]);
        found |= reply.is_some_and(|(_, _, id)| id == &references[start..end]);
    }
    if let Some((start, end, _)) = reply.filter(|_| !found) {
        spans.extend([!(start as i32), end as i32]);
    }
    spans
}

/// Native store counterpart of ThreadHeaderBackend.messageIds. References keep
/// their order and duplicates; only the first reply id is appended if absent.
#[cfg(feature = "compose-launch")]
pub fn message_ids(references: &str, reply: &str) -> Vec<alloc::string::String> {
    let references: Vec<u16> = references.encode_utf16().collect();
    let reply: Vec<u16> = reply.encode_utf16().collect();
    let mut ids: Vec<alloc::string::String> = matches(&references)
        .map(|(start, end)| alloc::string::String::from_utf16(&references[start..end])
            .expect("message id is a span of valid UTF-16"))
        .collect();
    if let Some((start, end)) = matches(&reply).next() {
        let id = alloc::string::String::from_utf16(&reply[start..end])
            .expect("message id is a span of valid UTF-16");
        if !ids.contains(&id) { ids.push(id); }
    }
    ids
}

/// # Safety
/// Nonempty inputs must point to readable UTF-16 arrays of the indicated lengths.
/// The callback must consume the temporary span array before returning.
#[no_mangle]
pub unsafe extern "C" fn mail_thread_headers_v1(
    references: *const u16,
    nrefs: i32,
    reply: *const u16,
    nreply: i32,
    context: *mut c_void,
    receive: unsafe extern "C" fn(*mut c_void, *const i32, i32),
) {
    let read = |ptr, len| {
        if len == 0 {
            &[][..]
        } else {
            unsafe { slice::from_raw_parts(ptr, len as usize) }
        }
    };
    let spans = thread_spans(read(references, nrefs), read(reply, nreply));
    unsafe { receive(context, spans.as_ptr(), spans.len() as i32) };
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    fn spans(refs: &str, reply: &str) -> Vec<i32> {
        thread_spans(&refs.encode_utf16().collect::<Vec<_>>(), &reply.encode_utf16().collect::<Vec<_>>())
    }

    #[test]
    fn keeps_duplicate_references_and_appends_only_the_first_reply() {
        assert_eq!(spans("<a@b> <a@b>", "<a@b><c@d>"), vec![0, 5, 6, 11]);
        assert_eq!(spans("<a@b>", " <c@d><a@b>"), vec![0, 5, !1, 6]);
    }

    #[test]
    fn retains_original_utf16_offsets_in_quoted_and_literal_forms() {
        assert_eq!(spans("😀 <\"旅\"@[域]>", ""), vec![3, 12]);
        assert_eq!(spans("<bad..dot@x><bad<ok@a>>", ""), vec![16, 22]);
    }
}
