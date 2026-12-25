//! Spare-renderer budget. No page data, identity or platform view crosses the boundary.
//! At most one spare; predictions only borrow an existing spare. Explicit foreground
//! warmup can reopen a trimmed pool, while an old return or gesture cannot.
pub const BORROW: i32 = 1;
pub const SWIPE: i32 = 2;
pub const WARM: i32 = 4;
pub const RETURN: i32 = 8;
pub const ADOPT: i32 = 16;
pub const MOUNT: i32 = 32;

#[derive(Clone, Copy, Default)]
pub struct Pool {
    pub closed: bool,
    pub accepting: bool,
    pub spare: bool,
    pub loans: i32,
    pub prediction: bool,
    pub finishing: bool,
    pub destroyed: bool,
}

impl Pool {
    /// Only a verified, measured, local document supplies a nonnegative UTF-16 length.
    /// Allocation/return also require a started activity, checked at the native lifecycle edge.
    pub fn permissions(self, local_units: i32) -> i32 {
        if self.closed || self.destroyed || self.finishing || self.loans < 0 { return 0; }
        // Visible checkouts are never denied. Do not retain a spare beside two live loans.
        let room = !self.spare && self.loans < 2;
        let mut out = if room { WARM } else { 0 };
        if !self.accepting { return out; }
        if room { out |= RETURN; }
        if self.prediction { return out | ADOPT; }
        if self.spare { return out | BORROW; }
        if self.loans == 1 {
            out |= SWIPE;
            if (0..=16_384).contains(&local_units) { out |= MOUNT; }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_forecast_allocates_when_trimmed_already_loaned_or_finished() {
        let pool = Pool { accepting: true, loans: 1, ..Pool::default() };
        assert_eq!(pool.permissions(-1), WARM | RETURN | SWIPE);
        assert_eq!(pool.permissions(16_384) & MOUNT, MOUNT);
        assert_eq!(pool.permissions(16_385) & MOUNT, 0);
        assert_eq!(Pool { loans: 0, ..pool }.permissions(1), WARM | RETURN);
        for loans in [2, 3] {
            assert_eq!(Pool { loans, ..pool }.permissions(1), 0);
            assert_eq!(Pool { loans, prediction: true, ..pool }.permissions(1), ADOPT);
        }
        assert_eq!(Pool { accepting: false, ..pool }.permissions(1), WARM);
        assert_eq!(Pool { spare: true, ..pool }.permissions(1), BORROW);
        assert_eq!(Pool { prediction: true, ..pool }.permissions(1), WARM | RETURN | ADOPT);
        assert_eq!(Pool { prediction: true, spare: true, ..pool }.permissions(1), ADOPT);
        assert_eq!(Pool { finishing: true, ..pool }.permissions(1), 0);
        assert_eq!(Pool { destroyed: true, ..pool }.permissions(1), 0);
        assert_eq!(Pool { closed: true, ..pool }.permissions(1), 0);
    }
}
