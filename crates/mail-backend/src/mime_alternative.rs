//! One pass over multipart/alternative in the reader and attachment counter.
//! Keep every matching leaf from the first direct child that supplies each
//! representation. A nested mixed branch can win plain, HTML, both or neither.
//! This is not the Inbox excerpt selector or the desktop mirror display order.
pub(crate) const PLAIN: u8 = 1;
pub(crate) const HTML: u8 = 2;
use alloc::{vec, vec::Vec};
use core::ops::Range;

#[derive(Default)]
pub(crate) struct Winners {
    claimed: u8,
    blocked: u8,
}

impl Winners {
    pub(crate) fn next_branch(&mut self) { self.blocked = self.claimed; }

    pub(crate) fn select(&mut self, kinds: u8) -> u8 {
        self.claimed |= kinds;
        kinds & !self.blocked
    }
}

/// Compact platform shapes. No part objects, filenames, or payloads cross
/// this boundary. An index addresses the caller's private, append-only table.
const MESSAGE: u8 = 3;
const FILE: u8 = 4;
const BEGIN: u8 = 5;
const END: u8 = 6;
const IGNORE: u8 = 7;
const MIXED: u8 = 8;
const ALTERNATIVE: u8 = 9;
const SIGNED: u8 = 10;
const MISSING: u8 = 11;
const FOUND: u8 = 12;

const NORMAL: i32 = 0;
const BRANCH: i32 = 1;
const OPAQUE: i32 = 2;
const PRESENCE: i32 = 3;
const LEAF: i32 = 4;
const STORED: i32 = 5;
const TEXT: i32 = 6;

struct Tree<F> {
    inspect: F,
    count: usize,
}

impl<F: FnMut(i32) -> Option<i32>> Tree<F> {
    fn children(&mut self, index: usize, mode: i32) -> Option<(u8, Range<usize>)> {
        let word = (self.inspect)((index as i32) | (mode << 16))?;
        let tag = word as u8;
        let len = usize::try_from(word >> 8).ok()?;
        let start = self.count;
        let end = start.checked_add(len)?;
        if end > 65_536 || (len > 0 && !matches!(tag, MIXED | ALTERNATIVE | SIGNED | MESSAGE))
            || (tag == MESSAGE && len != 1)
        {
            return None;
        }
        self.count = end;
        Some((tag, start..end))
    }
}

fn emit(out: &mut Vec<i32>, index: usize, action: u8) {
    out.push(((index as i32) << 4) | i32::from(action));
}

fn next(stack: &mut Vec<Range<usize>>, reverse: bool) -> Option<usize> {
    loop {
        let frame = stack.last_mut()?;
        let item = if reverse { frame.next_back() } else { frame.next() };
        if item.is_some() { return item; }
        stack.pop();
    }
}

fn alternative(tree: &mut Tree<impl FnMut(i32) -> Option<i32>>, branches: Range<usize>,
    files: bool, out: &mut Vec<i32>) -> Option<()> {
    let mut winners = Winners::default();
    let mut attachments = Vec::new();
    let mut stack = Vec::new();
    out.push(i32::from(BEGIN));
    for branch in branches {
        winners.next_branch();
        // Finish a whole winning branch. Only later branches skip disposition.
        let mode = if winners.claimed == (PLAIN | HTML) { OPAQUE } else { BRANCH };
        stack.push(branch..branch + 1);
        while let Some(index) = next(&mut stack, false) {
            let (tag, children) = tree.children(index, mode)?;
            match tag {
                MIXED => stack.push(children),
                PLAIN | HTML if winners.select(tag) != 0 => emit(out, index, tag),
                PLAIN | HTML | FILE => if files { emit(&mut attachments, index, FILE); },
                _ => return None,
            }
        }
    }
    // The host suppresses a losing file equal to a selected plain JVM Part.
    // Emit all winners first, then preserve attachment order.
    out.extend(attachments);
    out.push(i32::from(END));
    Some(())
}

/// Modes 1–3 collect views/files. 4 checks presence; 5 looks up a MIME
/// leaf in wire order. 6 visits stored parts in reverse sibling order, matching
/// the old LIFO search including encapsulated messages. 7 and 8 remember the
/// first fallback but stop at the first preferred plain or HTML leaf.
pub fn extract(mode: i32, inspect: impl FnMut(i32) -> Option<i32>) -> Option<Vec<i32>> {
    let probe = match mode {
        1..=3 => NORMAL, 4 => PRESENCE, 5 => LEAF, 6 => STORED, 7 | 8 => TEXT,
        _ => return None,
    };
    let mut tree = Tree { inspect, count: 1 };
    let mut stack = vec![0..1];
    let mut output = Vec::new();
    let views = mode & 1 != 0;
    let files = mode & 2 != 0;
    while let Some(index) = next(&mut stack, probe == STORED) {
        let (tag, children) = tree.children(index, probe)?;
        match tag {
            MIXED => stack.push(children),
            MISSING if mode == 4 => return Some(vec![1]),
            IGNORE => {}
            FOUND if matches!(probe, LEAF | STORED) => return Some(vec![index as i32]),
            PLAIN | HTML if probe == TEXT => {
                if (mode == 7) == (tag == PLAIN) { return Some(vec![index as i32]); }
                if output.is_empty() { output.push(index as i32); }
            }
            _ if probe != NORMAL => return None,
            SIGNED => if !children.is_empty() { stack.push(children.start..children.start + 1); },
            ALTERNATIVE => alternative(&mut tree, children, files, &mut output)?,
            MESSAGE => if views {
                emit(&mut output, index, MESSAGE);
                output.push(children.start as i32);
                stack.push(children);
            },
            PLAIN | HTML => if views { emit(&mut output, index, tag); },
            FILE => if files { emit(&mut output, index, FILE); },
            _ => return None,
        }
    }
    Some(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn alternate_branches_finish_winners_and_do_not_inspect_later_dispositions() {
        // 0: alternative([plain, plain, html], opaque, opaque)
        let tags = [9 | 3 << 8, 8 | 3 << 8, 4, 4, 1, 1, 2];
        let plan = extract(3, |word| {
            let index = (word & 0xffff) as usize;
            assert_eq!(word >> 16, match index { 0 => NORMAL, 2 | 3 => OPAQUE, _ => BRANCH });
            Some(tags[index])
        }).unwrap();
        assert_eq!(plan, [5, 4 << 4 | 1, 5 << 4 | 1, 6 << 4 | 2, 2 << 4 | 4, 3 << 4 | 4, 6]);
    }

    #[test]
    fn lookups_have_distinct_order_and_never_promote_a_later_fallback() {
        let probe = |mode, leaves: [u8; 3]| extract(mode, |word| {
            let ix = (word & 0xffff) as usize;
            Some(if ix == 0 { 8 | 3 << 8 } else { leaves[ix - 1].into() })
        }).unwrap();
        assert_eq!(probe(5, [FOUND; 3]), [1]);
        assert_eq!(probe(6, [FOUND; 3]), [3]);
        assert_eq!(probe(7, [HTML, HTML, PLAIN]), [3]);
        assert_eq!(probe(7, [HTML, HTML, IGNORE]), [1]);
        assert_eq!(probe(8, [PLAIN, HTML, HTML]), [2]);
        assert!(probe(8, [IGNORE; 3]).is_empty());
    }

    #[test]
    fn signed_and_embedded_children_are_not_generic_multiparts() {
        let shape = [10 | 2 << 8, 3 | 1 << 8, 4, 1];
        assert_eq!(extract(3, |i| Some(shape[i as usize])).unwrap(), [19, 3, 49]);
        assert!(extract(2, |i| Some(shape[i as usize])).unwrap().is_empty());
        assert_eq!(extract(4, |i| Some([520, 7, 11][(i & 0xffff) as usize])).unwrap(), [1]);
        for mode in 1..=8 {
            assert!(extract(mode, |_| Some(8 | (65_536 << 8))).is_none());
            assert!(extract(mode, |_| Some(-1)).is_none());
            assert!(extract(mode, |_| Some(1 | (1 << 8))).is_none());
            assert!(extract(mode, |_| Some(3)).is_none());
        }
    }
}
