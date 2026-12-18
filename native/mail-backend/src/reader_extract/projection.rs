//! Reader assembly schedule for an opaque platform MIME tree. Only descriptors
//! cross the boundary; selected payloads are decoded once by the caller.
use alloc::{vec, vec::Vec};
use core::ops::Range;

const HTML: i32 = 1;
const TEXT: i32 = 2;
const DIVIDER: i32 = 4;
const GENERATED: i32 = 1;
const ORIGINAL: i32 = 2;
const DIRECT: i32 = 4; // header only; individual actions retain their DIVIDER bit
const MAX_NODES: usize = 65_536;

#[derive(Clone, Copy)]
enum DisplayLeaf { Plain, Authored }

impl DisplayLeaf {
    const fn generated(self) -> bool { matches!(self, Self::Plain) }
}

const SINGLE_AUTHORED: i32 = 1;
const SINGLE_PLAIN_OUTPUT: i32 = 2;
const SINGLE_ORIGINAL: i32 = 4;
const SINGLE_CLASSIFY: i32 = 8;
const SINGLE_VISIBLE_PREFIX: i32 = 16;

fn single(kind: DisplayLeaf, both: bool, decoded: bool, files: bool) -> i32 {
    let authored = !kind.generated();
    let evidence = if !decoded { 0 }
    else if files { SINGLE_CLASSIFY }
    else if !authored { SINGLE_VISIBLE_PREFIX }
    else { 0 };
    (if authored { SINGLE_AUTHORED } else { 0 })
        | (if decoded && both { SINGLE_PLAIN_OUTPUT } else { 0 })
        | (if decoded && !authored { SINGLE_ORIGINAL } else { 0 })
        | evidence
}

/// Direct display never allocates a projection tree or borrows the body for
/// classification. Android caches this small table for all subsequent reads.
pub fn single_table() -> [i32; 16] {
    core::array::from_fn(|facts| {
        let kind = if facts & 1 == 0 { DisplayLeaf::Plain } else { DisplayLeaf::Authored };
        single(kind, facts & 2 != 0, facts & 4 != 0, facts & 8 != 0)
    })
}

struct Group {
    nodes: Range<usize>,
    channels: i32,
    divider: bool,
    has_text: bool,
    trusted: bool,
}

impl Group {
    fn new(nodes: Range<usize>, channels: i32, divider: bool) -> Self {
        Self { nodes, channels, divider, has_text: false, trusted: true }
    }
}

/// A negative descriptor denotes plain, authored or header (-1/-2/-3).
/// Otherwise the host appended the two child lists to its index table and
/// returned their sizes (plain high, rich low). Unselected siblings never
/// require a body, filename, header, or recursive inspection.
pub fn schedule(root_count: usize, both: bool, mut inspect: impl FnMut(usize) -> Option<i64>) -> Option<Vec<i32>> {
    if root_count > MAX_NODES { return None; }
    let mut total = root_count;
    let mut result = vec![0];
    let requested = if both { HTML | TEXT } else { HTML };
    let mut stack = vec![Group::new(0..root_count, requested, false)];
    loop {
        let outer = stack.len() == 1;
        let group = stack.last_mut()?;
        let Some(index) = group.nodes.next() else {
            // Generated status is a property of the selected HTML path only,
            // and each nested alternative must contribute actual plain text.
            let generated = group.has_text && group.trusted;
            let rich = group.channels & HTML != 0;
            stack.pop();
            if outer {
                if generated { result[0] |= GENERATED; }
                // Only an expanded, single alternative can have this shape. Nested
                // headers are never emitted; each requested channel must receive
                // one unframed string, in the same order as buffered assembly.
                let direct = root_count == 1 && total > 1 && match &result[1..] {
                    [shared] => *shared & 7 == requested,
                    [plain, html] => both && *plain & 7 == TEXT && *html & 7 == HTML,
                    _ => false,
                };
                if direct { result[0] |= DIRECT; }
                return Some(result);
            }
            if rich {
                let parent = stack.last_mut()?;
                parent.trusted &= generated;
                parent.has_text |= generated;
            }
            continue;
        };
        let channels = group.channels;
        let divider = group.divider;
        let action = ((index as i32) << 3) | channels | if divider { DIVIDER } else { 0 };
        group.divider = true;
        match inspect(index)? {
            kind @ (-1 | -2) => {
                let kind = if kind == -1 { DisplayLeaf::Plain } else { DisplayLeaf::Authored };
                if kind.generated() { group.has_text = true; }
                else { group.trusted = false; }
                result.push(action);
            }
            -3 if outer => { group.divider = false; result.push(action); }
            -3 => {} // An encapsulated header is not emitted inside an alternative.
            sizes if sizes >= 0 => {
                let split = total.checked_add((sizes >> 32) as usize)?;
                let end = split.checked_add(sizes as u32 as usize)?;
                if end > MAX_NODES { return None; }
                let plain = total..split;
                let html = split..end;
                total = end;
                if outer && both && root_count == 1 && !plain.is_empty() { result[0] |= ORIGINAL; }
                if channels == (HTML | TEXT) && !plain.is_empty() && !html.is_empty() {
                    // The legacy reader renders plain first when projections diverge.
                    stack.push(Group::new(html, HTML, divider));
                    stack.push(Group::new(plain, TEXT, divider));
                } else {
                    let selected = if html.is_empty() || (channels == TEXT && !plain.is_empty()) { plain } else { html };
                    stack.push(Group::new(selected, channels, divider));
                }
            }
            _ => return None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn direct_leaf_keeps_original_plain_and_evidence_without_adding_channels() {
        // Index bits: authored, plain output requested, decoded value present,
        // and attachments present. Empty decoded values still count as present.
        assert_eq!(single_table(), [0, 1, 0, 1, 20, 1, 22, 3, 0, 1, 0, 1, 12, 9, 14, 11]);
        for (shape, kind) in [(-1, DisplayLeaf::Plain), (-2, DisplayLeaf::Authored)] {
            let plan = schedule(1, true, |_| Some(shape)).unwrap();
            assert_eq!(plan[0] & GENERATED != 0, kind.generated());
        }
    }

    #[test]
    fn markup_always_forces_authored_display_and_plain_is_optional() {
        let alternative = (1i64 << 32) | 1;
        let all = schedule(1, true, |i| Some([alternative, -1, -2][i])).unwrap();
        assert_eq!(all, [ORIGINAL | DIRECT, 8 | TEXT, 16 | HTML]);
        let rich = schedule(1, false, |i| {
            assert_ne!(i, 1);
            Some([alternative, -1, -2][i])
        }).unwrap();
        assert_eq!(rich, [DIRECT, 16 | HTML]);
    }

    #[test]
    fn only_one_unframed_value_per_requested_channel_can_be_used_directly() {
        let plan = |shapes: &[i64]| schedule(1, true, |i| shapes.get(i).copied()).unwrap();
        let plain = 1i64 << 32;
        assert_eq!(plan(&[plain, -1]), [DIRECT | GENERATED | ORIGINAL, 8 | HTML | TEXT]);
        assert_eq!(plan(&[1, -2]), [DIRECT, 8 | HTML | TEXT]);
        assert_eq!(plan(&[plain, plain | 1, -1, -2]), [DIRECT | ORIGINAL, 16 | TEXT, 24 | HTML]);
        // Same nested split, but only the root descriptor can confer ORIGINAL.
        assert_eq!(plan(&[1, plain | 1, -1, -2]), [DIRECT, 16 | TEXT, 24 | HTML]);
        // A trailing empty alternative revokes generated trust without framing the text.
        assert_eq!(plan(&[plain * 2, -1, 0]), [DIRECT | ORIGINAL, 8 | TEXT | HTML]);
        assert_eq!(plan(&[0]), [0]);
        assert_eq!(plan(&[plain, -3]), [ORIGINAL]);
        assert_eq!(plan(&[plain | 1, -3, -2]), [ORIGINAL, 16 | HTML]);
        assert_eq!(plan(&[plain * 2, -3, -1]), [GENERATED | ORIGINAL, 16 | TEXT | HTML | DIVIDER]);
        assert_eq!(plan(&[plain * 2, -1, -1]), [GENERATED | ORIGINAL, 8 | TEXT | HTML, 16 | TEXT | HTML | DIVIDER]);
        assert!(schedule(1, true, |_| Some(-4)).is_none());
    }

    #[test]
    fn a_single_branch_is_shared_and_inherits_the_forward_divider() {
        let fields = [-1, -3, 2i64 << 32, -1, -1];
        assert_eq!(schedule(3, true, |i| Some(fields[i])).unwrap(),
            [GENERATED, 3, 8 | 7, 24 | 3, 32 | 7]);
        assert_eq!(schedule(1, true, |_| Some(-3)).unwrap(), [0, 3]);
        assert_eq!(schedule(2, true, |i| Some([-1, 0][i])).unwrap(), [0, 3]);
        assert!(schedule(1, false, |_| Some(MAX_NODES as i64)).is_none());
    }
}
