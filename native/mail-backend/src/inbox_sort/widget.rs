//! Stable newest-first Android widget publication. Neither Android rows nor
//! accounts cross the boundary; original slot is the stable tie break.
use alloc::vec::Vec;
use core::cmp::Ordering;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum OrderError { Input, Allocation }

pub fn order(rows: &[[i64; 2]], split: usize, keep: usize) -> Result<Option<Vec<i32>>, OrderError> {
    if split > rows.len() || keep > rows.len() || rows.len() > i32::MAX as usize {
        return Err(OrderError::Input);
    }
    if keep == 0 { return Ok(None); }

    let by_value = |a: &[i64; 2], b: &[i64; 2]| b[0].cmp(&a[0]).then_with(|| b[1].cmp(&a[1]));
    let sorted = |run: &[[i64; 2]]| run.windows(2).all(|w| by_value(&w[0], &w[1]) != Ordering::Greater);
    let (left, right) = rows.split_at(split);
    let left_sorted = sorted(left);
    let right_sorted = sorted(right);
    let mut out = Vec::new();

    if left_sorted && right_sorted {
        if left.last().zip(right.first()).is_none_or(|(a, b)| by_value(a, b) != Ordering::Greater) {
            return Ok(None); // first keep slots already agree with the stable order
        }
        out.try_reserve_exact(keep).map_err(|_| OrderError::Allocation)?;
        let (mut a, mut b) = (0, split);
        while out.len() < keep {
            // Equal dates and IDs preserve the original account/input run order.
            if b == rows.len() || (a < split && by_value(&rows[a], &rows[b]) != Ordering::Greater) {
                out.push(a as i32);
                a += 1;
            } else {
                out.push(b as i32);
                b += 1;
            }
        }
        return Ok(Some(out));
    }

    // The accumulated left run may concatenate several small accounts before
    // its first truncation. Also preserve the old stable comparison if a DB
    // row's platform coercion does not agree with SQLite's sort order.
    out.try_reserve_exact(rows.len()).map_err(|_| OrderError::Allocation)?;
    out.extend(0..rows.len() as i32);
    let compare = |a: &i32, b: &i32| {
        by_value(&rows[*a as usize], &rows[*b as usize]).then_with(|| a.cmp(b))
    };
    if keep < out.len() {
        out.select_nth_unstable_by(keep, compare);
        out.truncate(keep);
    }
    out.sort_unstable_by(compare);
    Ok(Some(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_runs_keep_full_signed_width_and_first_account_for_exact_ties() {
        let keys = [[i64::MAX, -8], [0, i64::MAX], [0, 1], [i64::MIN, 3],
            [10, -5], [0, 1], [0, i64::MIN], [i64::MIN, 3]];
        assert_eq!(order(&keys, 4, 6).unwrap().unwrap(), [0, 4, 1, 2, 5, 6]);
        assert_eq!(order(&keys, 4, 8).unwrap().unwrap(), [0, 4, 1, 2, 5, 6, 3, 7]);
        assert_eq!(order(&keys[..4], 2, 2), Ok(None));
    }

    #[test]
    fn deferred_and_malformed_runs_match_stable_sort_before_every_prefix_cut() {
        let keys = [[9, 2], [3, -1], [10, 0], [3, -1], [3, i64::MAX], [0, i64::MIN], [3, -1]];
        for split in 0..=keys.len() {
            for keep in 0..=keys.len() {
                let mut reference: Vec<i32> = (0..keys.len() as i32).collect();
                reference.sort_by_key(|&i| core::cmp::Reverse(keys[i as usize]));
                reference.truncate(keep);
                let plan = order(&keys, split, keep).unwrap()
                    .unwrap_or_else(|| (0..keep as i32).collect());
                assert_eq!(plan, reference);
            }
        }
        assert_eq!(order(&keys, 8, 3), Err(OrderError::Input));
        assert_eq!(order(&keys, 0, 8), Err(OrderError::Input));
    }
}
