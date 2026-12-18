//! Bounded COPYUID evidence. Reject the entire response if either sequence
//! is malformed; an invalid pair never becomes an accepted partial receipt.
use alloc::{collections::BTreeMap, vec::Vec};

fn unit(c: impl Into<u32>) -> u32 { c.into() }

fn uid<T: Copy + Into<u32>>(digits: &[T]) -> Option<u32> {
    if unit(*digits.first()?) == 48 { return None; }
    digits.iter().try_fold(0u32, |n, &c| {
        let digit = unit(c).checked_sub(48)?;
        if digit >= 10 { return None; }
        n.checked_mul(10)?.checked_add(digit)
    })
}

fn span<T: Copy + Into<u32>>(token: &[T]) -> Option<(u32, u32)> {
    let mut bounds = token.split(|&c| unit(c) == 58);
    let first = uid(bounds.next()?)?;
    let last = if let Some(other) = bounds.next() { uid(other)? } else { first };
    bounds.next().is_none().then_some((first, last))
}

fn count<T: Copy + Into<u32>>(atom: &[T], limit: usize) -> Option<usize> {
    atom.split(|&c| unit(c) == 44).try_fold(0usize, |total, token| {
        let (first, last) = span(token)?;
        let n = total.checked_add(first.abs_diff(last) as usize)?.checked_add(1)?;
        (n <= limit).then_some(n)
    })
}

fn values<T: Copy + Into<u32>>(atom: &[T]) -> impl Iterator<Item = u32> + '_ {
    atom.split(|&c| unit(c) == 44).filter_map(span).flat_map(|(a, b)| {
        (0..=a.abs_diff(b)).map(move |i| if a > b { a - i } else { a + i })
    })
}

/// The submitted UID count is the maximum number of pairs in a reply. Both
/// checks finish before allocating. Keep wire order even for descending ranges.
pub fn pairs<T: Copy + Into<u32>>(source: &[T], destination: &[T], limit: usize) -> Option<Vec<u64>> {
    let n = count(source, limit)?;
    if count(destination, n)? != n { return None; }
    let mut out = Vec::new();
    out.try_reserve_exact(n).ok()?;
    out.extend(values(source).zip(values(destination)).map(|(a, b)| (a as u64) << 32 | b as u64));
    (out.len() == n).then_some(out)
}

// Live storage is bounded by the submitted set even if every code repeats
// the same assignments. A negative key is a parseable noncanonical spelling:
// it participates in uniqueness checks but cannot authorize a canonical UID.
pub struct Receipt {
    remaining: usize,
    selected: Option<Vec<(u32, bool, u32)>>,
    standalone: BTreeMap<u32, u32>,
    words: Vec<u64>,
}

impl Receipt {
    pub fn new(generations: &[i64], expected: Option<&[i64]>) -> Option<Self> {
        let generation = *generations.first()?;
        if !(1..=i64::from(u32::MAX)).contains(&generation) ||
            generations.iter().any(|&value| value != generation) { return None; }
        let mut words = Vec::new();
        words.try_reserve_exact(1).ok()?;
        words.push(generation as u64);
        let selected = if let Some(keys) = expected {
            let mut slots = Vec::new();
            slots.try_reserve_exact(keys.len()).ok()?;
            for &key in keys {
                let uid = u32::try_from(key.unsigned_abs()).ok()?;
                if uid == 0 { return None; }
                slots.push((uid, key > 0, 0));
            }
            slots.sort_unstable_by_key(|slot| slot.0);
            if slots.windows(2).any(|p| p[0].0 == p[1].0) { return None; }
            Some(slots)
        } else { None };
        Some(Self { remaining: generations.len(), selected, standalone: BTreeMap::new(), words })
    }

    /// Any failure discards the entire projection, not just the offending row.
    pub fn accept<T: Copy + Into<u32>>(mut self, source: &[T], destination: &[T]) -> Option<Self> {
        self.remaining = self.remaining.checked_sub(1)?;
        let limit = self.selected.as_ref().map_or(65_536, Vec::len);
        let n = count(source, limit)?;
        if count(destination, n)? != n { return None; }
        for (from, to) in values(source).zip(values(destination)) {
            let previous = match self.selected.as_mut() {
                Some(slots) => {
                    let i = slots.binary_search_by_key(&from, |slot| slot.0).ok()?;
                    let (_, exact, mapped) = &mut slots[i];
                    if !*exact { return None; }
                    mapped
                }
                None => self.standalone.entry(from).or_default(),
            };
            if *previous == to { continue; }
            if *previous != 0 { return None; }
            self.words.try_reserve(1).ok()?;
            self.words.push((u64::from(from) << 32) | u64::from(to));
            *previous = to;
        }
        Some(self)
    }

    pub fn finish(self) -> Option<Vec<u64>> {
        if self.remaining != 0 || self.words.len() <= 1 { return None; }
        let mut targets = Vec::new();
        targets.try_reserve_exact(self.words.len() - 1).ok()?;
        targets.extend(self.words[1..].iter().map(|&word| word as u32));
        targets.sort_unstable();
        if targets.windows(2).any(|pair| pair[0] == pair[1]) { return None; }
        Some(self.words)
    }
}

/// Record acknowledgment before holding or selecting a destination. Missing
/// evidence is not equivalent to a present but inconsistent map.
fn settlement(present: bool, mark: bool, uid_plus: bool, valid: bool) -> i32 {
    match (present, mark, uid_plus, valid) {
        (false, true, true, _) => 1, // acknowledge without safe flag target and hold
        (false, _, _, _) => 2,       // omission permitted
        (true, _, _, false) => 3,    // record partial evidence and hold
        (true, false, _, true) => 4, // fully mapped
        (true, true, _, true) => 5,  // select and recheck destination before marking
    }
}

/// Preflight all three results before submission: omission, invalid/partial,
/// and complete. Never require a fresh JNI call between acceptance and the
/// durable journal acknowledgment.
pub fn plan(mark: bool, uid_plus: bool) -> i32 {
    settlement(false, mark, uid_plus, false)
        | (settlement(true, mark, uid_plus, false) << 4)
        | (settlement(true, mark, uid_plus, true) << 8)
        | (i32::from(mark && !uid_plus) << 12)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receipt_keeps_first_seen_order_without_repeated_growth() {
        let r = Receipt::new(&[22, 22], Some(&[4, 7, 8])).unwrap();
        let r = r.accept(b"8:7", b"103:102").unwrap();
        let r = r.accept(b"4,8:7", b"101,103:102").unwrap();
        assert_eq!(r.finish().unwrap(), [
            22, 8u64 << 32 | 103, 7u64 << 32 | 102, 4u64 << 32 | 101,
        ]);
        assert!(Receipt::new(&[22, 23], Some(&[4])).is_none());
        assert!(Receipt::new(&[22], Some(&[-4, 4])).is_none());
        assert!(Receipt::new(&[0], None).is_none());
        assert!(Receipt::new(&[22], Some(&[-4])).unwrap().accept(b"4", b"11").is_none());
        let partial = Receipt::new(&[22], Some(&[4, 7])).unwrap();
        let partial = partial.accept(b"4", b"20").unwrap();
        assert_eq!(partial.finish().unwrap(), [22, 4u64 << 32 | 20]);
    }

    #[test]
    fn reject_foreign_ids_conflicts_and_collisions_across_frames() {
        let live = || Receipt::new(&[22, 22], Some(&[4, 7])).unwrap();
        assert!(live().accept(b"4", b"10").unwrap().finish().is_none());
        let single = Receipt::new(&[22], None).unwrap().accept(b"4", b"10").unwrap();
        assert!(single.accept(b"4", b"10").is_none());
        assert!(live().accept(b"3", b"4").is_none());
        assert!(live().accept(b"4:4294967295", b"4:4294967295").is_none());
        let r = live();
        let r = r.accept(b"4", b"10").unwrap();
        assert!(r.accept(b"4", b"11").is_none());
        let r = live();
        let r = r.accept(b"4", b"10").unwrap();
        let r = r.accept(b"7", b"10").unwrap();
        assert!(r.finish().is_none());
        assert_eq!(plan(true, false), 0x1532);
        assert_eq!(plan(true, true), 0x0531);
        assert_eq!(plan(false, false), 0x0432);
        assert_eq!(plan(false, true), 0x0432);
        assert_eq!(settlement(false, true, true, false), 1);
        assert_eq!(settlement(false, true, false, false), 2);
        assert_eq!(settlement(true, true, false, false), 3);
        assert_eq!(settlement(true, false, true, true), 4);
        assert_eq!(settlement(true, true, false, true), 5);
    }

    #[test]
    fn sequence_sets_and_reverse_ranges_preserve_order_and_unsigned_bounds() {
        let list = |s: &[u8]| values(s).collect::<Vec<_>>();
        assert_eq!(list(b"1,3,2"), [1, 3, 2]);
        assert_eq!(list(b"1,2:4,9:7"), [1, 2, 3, 4, 9, 8, 7]);
        assert_eq!(list(b"2147483646:2147483648"), [2147483646, 2147483647, 2147483648]);
        assert_eq!(list(b"4294967295"), [u32::MAX]);
        let a: Vec<_> = "4,8:7".encode_utf16().collect();
        let b: Vec<_> = "101,103:102".encode_utf16().collect();
        assert_eq!(pairs(&a, &b, 3).unwrap(), [4u64 << 32 | 101, 8u64 << 32 | 103, 7u64 << 32 | 102]);
    }

    #[test]
    fn rejects_malformed_tokens_and_expansion_beyond_submission() {
        for atom in ["", "a", "a:d", "1,x,5", "1:x", "1:*", "1:", ":1", "1:2:3", "1,,3",
            "0", "01", "+1", "4294967296", "4294967296:4294967297"] {
            assert!(count(atom.as_bytes(), 20).is_none());
        }
        assert!(pairs(b"4:4294967295", b"1:4294967292", 3).is_none());
        assert!(pairs(b"1", b"1,2", 2).is_none());
        assert!(pairs(b"1,2", b"1", 2).is_none());
        assert!(pairs(b"1", b"1", 0).is_none());
    }
}
