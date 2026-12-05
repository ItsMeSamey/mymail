//! Reply policy uses opaque equality keys. The mail store owns mailbox parsing and identity matching.
use alloc::vec::Vec;
use core::ffi::c_void;

#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Source {
    ReplyTo,
    ListPost,
    From,
    To,
    Cc,
}

const ACTIONS: i32 = 0;
const REPLY: i32 = 1;
const REPLY_ALL: i32 = 2;
const CHUNK: usize = 256;

trait Addresses {
    // When requested, a complemented length means the group contains an account identity.
    fn info(&mut self, source: Source, check_identity: bool) -> Option<i32>;
    // Exact Address equality keys. Negative keys mark additional addresses owned by the account.
    fn keys(&mut self, source: Source, start: i32, initial: bool, out: &mut [i32]) -> Option<()>;
}

fn primary(input: &mut impl Addresses) -> Option<(Source, i32)> {
    primary_with(|group, own| input.info(group, own))
}

// The desktop has no sending identity registry. It may offer an explicitly
// addressed direct draft for an incoming message, never expand To or Cc.
pub fn direct_target<'a>(reply_to: Option<&'a str>, list_post: bool, from: Option<&'a str>) -> Option<&'a str> {
    let source = primary_with(|group, _| Some(match group {
        Source::ReplyTo => i32::from(reply_to.is_some()),
        Source::ListPost => i32::from(list_post),
        Source::From => i32::from(from.is_some()),
        _ => 0,
    }))?.0;
    match source { Source::ReplyTo => reply_to, Source::From => from, _ => None }
}

fn primary_with(mut info: impl FnMut(Source, bool) -> Option<i32>) -> Option<(Source, i32)> {
    for source in [Source::ReplyTo, Source::ListPost, Source::From] {
        let length = info(source, true)?;
        if length < 0 {
            return Some((Source::To, info(Source::To, false)?));
        }
        if length > 0 {
            return Some((source, length));
        }
    }
    Some((Source::From, 0))
}

struct Plan {
    availability: i32,
    primary: Source,
    extra_to: i32,
    // Each pair identifies an original address by source and offset. CC follows TO.
    additional: Vec<i32>,
}

#[derive(Default)]
struct Seen {
    first: u64,
    rest: Vec<bool>,
}

impl Seen {
    fn insert(&mut self, key: usize) -> bool {
        if key < u64::BITS as usize {
            let bit = 1 << key;
            let fresh = self.first & bit == 0;
            self.first |= bit;
            fresh
        } else {
            let index = key - u64::BITS as usize;
            if self.rest.len() <= index {
                self.rest.resize(index + 1, false);
            }
            !core::mem::replace(&mut self.rest[index], true)
        }
    }
}

fn plan(input: &mut impl Addresses, mode: i32) -> Option<Plan> {
    let (primary, initial_len) = primary(input)?;
    // The complete initial array stays intact on the platform, including repeated identities.
    let mut count = initial_len;
    let mut result = Plan {
        availability: count.min(2),
        primary,
        extra_to: 0,
        additional: Vec::new(),
    };
    if mode == REPLY || (mode == ACTIONS && count >= 2) {
        return Some(result);
    }

    let mut seen = Seen::default();
    for (source, initial) in [
        (primary, true),
        (Source::From, false),
        (Source::To, false),
        (Source::Cc, false),
    ] {
        if !initial && source == primary {
            continue;
        }
        let length = if initial {
            initial_len
        } else {
            input.info(source, false)?
        };
        // A sender is often followed by our own To address. Grow the probe gradually
        // so a short prefix of duplicates or own addresses doesn't consume an entire group.
        let mut limit = if mode == ACTIONS { (2 - count) as usize } else { CHUNK };
        let mut start = 0;
        let mut keys = [0; CHUNK];
        while start < length {
            let n = ((length - start) as usize).min(limit);
            input.keys(source, start, initial, &mut keys[..n])?;
            for (offset, &key) in keys[..n].iter().enumerate() {
                if key < 0 || !seen.insert(key as usize) || initial {
                    continue;
                }
                count = count.saturating_add(1);
                if mode == ACTIONS {
                    if count >= 2 {
                        result.availability = 2;
                        return Some(result);
                    }
                } else {
                    if source != Source::Cc {
                        result.extra_to = result.extra_to.checked_add(1)?;
                    }
                    result.additional.extend([source as i32, start + offset as i32]);
                }
            }
            start += n as i32;
            limit = (limit * 2).min(CHUNK);
        }
    }
    // With no initial recipient, a single additional recipient doesn't enable Reply.
    result.availability = if count >= 2 { 2 } else { initial_len };
    Some(result)
}

struct Adapter {
    context: *mut c_void,
    info: extern "C" fn(*mut c_void, i32, bool, *mut i32) -> bool,
    keys: extern "C" fn(*mut c_void, i32, i32, bool, *mut i32, i32) -> bool,
}

impl Addresses for Adapter {
    fn info(&mut self, source: Source, check_identity: bool) -> Option<i32> {
        let mut length = 0;
        (self.info)(self.context, source as i32, check_identity, &mut length).then_some(length)
    }

    fn keys(&mut self, source: Source, start: i32, initial: bool, out: &mut [i32]) -> Option<()> {
        (self.keys)(
            self.context, source as i32, start, initial, out.as_mut_ptr(), out.len() as i32,
        ).then_some(())
    }
}

#[no_mangle]
pub extern "C" fn mail_reply_recipients_v1(
    context: *mut c_void,
    mode: i32,
    info: extern "C" fn(*mut c_void, i32, bool, *mut i32) -> bool,
    keys: extern "C" fn(*mut c_void, i32, i32, bool, *mut i32, i32) -> bool,
    finish: extern "C" fn(*mut c_void, i32, i32, *const i32, usize),
) -> i32 {
    if !matches!(mode, ACTIONS | REPLY | REPLY_ALL) {
        return -1;
    }
    let Some(result) = plan(&mut Adapter { context, info, keys }, mode) else {
        return -1;
    };
    if mode == REPLY_ALL {
        finish(
            context, result.primary as i32, result.extra_to,
            result.additional.as_ptr(), result.additional.len(),
        );
    }
    if mode == ACTIONS {
        result.availability
    } else {
        result.primary as i32
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::{collections::BTreeSet, vec};

    struct Fixture([Vec<i32>; 5]);

    impl Addresses for Fixture {
        fn info(&mut self, source: Source, check_identity: bool) -> Option<i32> {
            let values = &self.0[source as usize];
            let len = values.len() as i32;
            Some(if check_identity && values.iter().any(|&key| key < 0) { !len } else { len })
        }

        fn keys(&mut self, source: Source, start: i32, initial: bool, out: &mut [i32]) -> Option<()> {
            for (index, slot) in out.iter_mut().enumerate() {
                let key = self.0[source as usize][start as usize + index];
                *slot = if initial && key < 0 { !key } else { key };
            }
            Some(())
        }
    }

    #[test]
    fn reader_and_composer_find_the_first_new_cc_after_duplicate_and_identity_batches() {
        let mut cc = vec![!0; CHUNK];
        cc.extend(vec![1; CHUNK]);
        cc.push(2);
        let mut fixture = Fixture([vec![], vec![], vec![1], vec![], cc]);
        assert_eq!(plan(&mut fixture, ACTIONS).unwrap().availability, 2);
        let all = plan(&mut fixture, REPLY_ALL).unwrap();
        assert_eq!(all.extra_to, 0);
        assert_eq!(all.additional, [Source::Cc as i32, (2 * CHUNK) as i32]);
    }

    #[test]
    fn matches_reference_with_duplicates_identities_and_empty_initial_recipients() {
        let mut state = 123u32;
        let mut next = || {
            state = state.wrapping_mul(1664525).wrapping_add(1013904223);
            state >> 16
        };
        for _ in 0..10000 {
            let mut fixture = Fixture(core::array::from_fn(|_| {
                (0..next() % 6).map(|_| match next() % 5 { 0 => !0, key => key as i32 }).collect()
            }));
            let groups = &fixture.0;
            let mut primary = (0..3).find(|&index| !groups[index].is_empty()).unwrap_or(2);
            if groups[primary].iter().any(|&key| key < 0) { primary = 3; }
            let initial = &groups[primary];
            let mut seen: BTreeSet<i32> = initial.iter().copied().collect();
            let mut expected = vec![0, primary as i32, 0];
            for source in 2..=4 {
                for (index, &key) in groups[source].iter().enumerate() {
                    if key >= 0 && seen.insert(key) {
                        expected.extend([source as i32, index as i32]);
                        if source != 4 { expected[2] += 1; }
                    }
                }
            }
            let total = initial.len() + (expected.len() - 3) / 2;
            let action = if total > 1 { 2 } else { i32::from(!initial.is_empty()) };
            expected[0] = action;
            let reply = plan(&mut fixture, REPLY).unwrap();
            assert_eq!(reply.primary as i32, primary as i32);
            assert_eq!(plan(&mut fixture, ACTIONS).unwrap().availability, action);
            let all = plan(&mut fixture, REPLY_ALL).unwrap();
            assert_eq!(all.primary as i32, primary as i32);
            assert_eq!(all.extra_to, expected[2]);
            assert_eq!(all.additional, expected[3..]);
        }
    }
}
