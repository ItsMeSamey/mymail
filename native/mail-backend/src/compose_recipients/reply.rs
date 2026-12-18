//! Ordered reply expansion over platform-owned groups. Deciding whether to
//! offer Reply All visits only until the second retained recipient.
use alloc::collections::BTreeSet;

pub fn candidate(reply: usize, list: usize) -> usize {
    if reply != 0 { 0 } else if list != 0 { 1 } else { 2 }
}

/// Groups are initial, From, To, Cc. The host supplies exact (mailbox, name)
/// keys, returning None for self in non-initial groups. The initial array is
/// retained verbatim, even when an identity fallback yields duplicates.
pub fn select<K: Ord, E>(
    lengths: [usize; 4], probe: bool,
    mut key: impl FnMut(usize, usize) -> Result<Option<K>, E>,
    mut append: impl FnMut(usize, usize, bool) -> Result<(), E>,
) -> Result<bool, E> {
    if probe && lengths[0] > 1 { return Ok(true); }
    let mut first = None;
    let mut seen = BTreeSet::new();
    let mut count = 0usize;
    for (group, len) in lengths.into_iter().enumerate() {
        for row in 0..len {
            let Some(entry) = key(group, row)? else { continue; };
            if probe {
                if let Some(prev) = &first {
                    if prev != &entry { return Ok(true); }
                } else { first = Some(entry); }
            } else if seen.insert(entry) || group == 0 {
                append(group, row, group == 3)?;
                count += 1;
            }
        }
    }
    Ok(count > 1)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    #[test]
    fn preserves_original_duplicates_and_distinguishes_absent_names() {
        let keys = [[("self", None), ("self", None)], [("a", None), ("a", Some(""))],
            [("a", None), ("self", None)], [("a", Some("")), ("b", None)]];
        let mut result = Vec::new();
        let count = select([2; 4], false, |g, i| {
            let v = keys[g][i];
            Ok::<_, ()>((g == 0 || v.0 != "self").then_some(v))
        }, |g, i, cc| { result.push((g, i, cc)); Ok(()) }).unwrap();
        assert!(count);
        assert_eq!(result, [(0,0,false), (0,1,false), (1,0,false), (1,1,false), (3,1,true)]);
        assert_eq!(select::<u8, ()>([2; 4], true, |_, _| panic!(), |_, _, _| panic!()), Ok(true));
        assert_eq!(select::<u8, ()>([1, 0, 1, 0], true, |_, _| Ok(Some(1)), |_, _, _| panic!()), Ok(false));
    }
}
