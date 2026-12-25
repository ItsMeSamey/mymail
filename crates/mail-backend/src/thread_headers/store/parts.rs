//! Depth-first MIME persistence. Retain only the active ancestor chain. Each
//! successful visit provides the actual SQLite ID and child count, so neither a
//! speculative row-ID allocation nor a JVM object per pending sibling is needed.
use alloc::vec::Vec;

const INLINE: i64 = 16 * 1024;

pub fn write(replace: i64, mut visit: impl FnMut([i64; 6]) -> Option<[i64; 2]>) -> Option<i64> {
    if replace < 0 { return None; }
    let mut stack = Vec::<(i64, i64, i64)>::new(); // parent, next child, end
    let mut root = 0;
    let mut seq = 0i32;
    loop {
        let (parent, child) = match stack.last_mut() {
            None => (-1, 0),
            Some((id, next, _)) => {
                let index = *next;
                *next += 1;
                (*id, index)
            }
        };
        let [id, count] = visit([stack.len() as i64, child, root, parent, seq as i64, INLINE])?;
        if id <= 0 || !(0..=i32::MAX as i64).contains(&count) { return None; }
        if replace > 0 { return (id == replace).then_some(id); }
        if root == 0 { root = id; }
        if count > 0 {
            stack.try_reserve(1).ok()?;
            stack.push((id, 0, count));
        }
        while stack.last().is_some_and(|(_, next, end)| next == end) { stack.pop(); }
        if stack.is_empty() { return Some(root); }
        seq = seq.checked_add(1)?;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nested_then_sibling_uses_assigned_parent_not_sequence() {
        let visits = [
            ([0,0,0,-1,0,INLINE], [31,2]), ([1,0,31,31,1,INLINE], [77,1]),
            ([2,0,31,77,2,INLINE], [90,0]), ([1,1,31,31,3,INLINE], [97,0]),
        ];
        let mut expected = visits.into_iter();
        assert_eq!(write(0, |command| {
            let (want, reply) = expected.next()?;
            assert_eq!(command, want);
            Some(reply)
        }), Some(31));
        assert_eq!(expected.next(), None);
    }

    #[test]
    fn update_never_walks_descendants_or_accepts_a_different_id() {
        let mut calls = 0;
        assert_eq!(write(41, |_| { calls += 1; Some([41, 28]) }), Some(41));
        assert_eq!(calls, 1);
        assert_eq!(write(41, |_| Some([40,0])), None);
        assert_eq!(write(0, |_| None), None);
        assert_eq!(write(0, |_| Some([1,-1])), None);
    }
}
