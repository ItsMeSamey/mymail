//! Read-only quota ordering. The caller admits eligible rows and rechecks
//! each selected item in its account transaction. No files, handles or keys
//! are interpreted by the ranker.
pub const KEEP_MAX: usize = 100;
pub const ADD_MAX: usize = 128;
pub const MAX: usize = KEEP_MAX + ADD_MAX;
pub const STRIDE: usize = 3;

/// Dates and part identifiers remain full signed row values. An account rank
/// follows the Android account string's original lexical order.
pub fn oldest(rows: &[i64], out: &mut [i32]) -> Option<usize> {
    let count = rows.len() / STRIDE;
    if rows.len() % STRIDE != 0 || count > MAX || !(1..=KEEP_MAX).contains(&out.len()) {
        return None;
    }
    let mut order = [0u8; MAX];
    for (i, (slot, row)) in order.iter_mut().zip(rows.chunks_exact(STRIDE)).enumerate() {
        if row[1] < 0 { return None; }
        *slot = i as u8;
    }
    let rank = |i: u8| {
        let start = usize::from(i) * STRIDE;
        (rows[start], rows[start + 1], rows[start + 2], i)
    };
    let keep = out.len().min(count);
    if keep < count { order[..count].select_nth_unstable_by_key(keep, |&i| rank(i)); }
    order[..keep].sort_unstable_by_key(|&i| rank(i));
    for (slot, i) in out.iter_mut().zip(order[..keep].iter().copied()) { *slot = i32::from(i); }
    Some(keep)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn oldest_uses_full_row_parts_then_original_order() {
        let rows = [8, 0, 12, i64::MIN, 1, 9, 8, 0, i64::MAX, 8, 0, 12, 8, 1, 4];
        let mut out = [-1; 4];
        assert_eq!(oldest(&rows, &mut out), Some(4));
        assert_eq!(out, [1, 0, 3, 2]);
        assert!(oldest(&rows[..2], &mut out).is_none());
        assert!(oldest(&[0, -1, 0], &mut out).is_none());
        assert!(oldest(&rows, &mut []).is_none());
    }
}
