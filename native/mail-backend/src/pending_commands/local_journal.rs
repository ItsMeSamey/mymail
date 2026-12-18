//! Local queue persistence only. An Android transaction/SQLite host performs
//! these fixed effects; no serialized commands, account data or rows are
//! passed to this planner. Nothing here dispatches a queued command.

#[repr(u8)]
enum Effect {
    Insert = 1,
    CompareAndReplace = 2,
    Remove = 3,
    Clear = 4,
    ForgetInsertedReview = 5,
    ForgetExistingReview = 6,
    ForgetAllReviews = 7,
}

/// Low bit selects the existing writer transaction. Remaining bits are up
/// to two three-bit effects in execution order; zero is the end marker.
const fn tape(transaction: bool, first: Effect, second: Option<Effect>) -> u8 {
    (transaction as u8) | ((first as u8) << 1) |
        match second { Some(step) => (step as u8) << 4, None => 0 }
}

/// Indexed by (operation * 2 + has_empty_review), where operations are
/// append, replace, remove and reset. Only reset ignores the review class.
pub const PLANS: [u8; 8] = {
    use Effect::*;
    [
        tape(false, Insert, None),
        tape(true, Insert, Some(ForgetInsertedReview)),
        tape(false, CompareAndReplace, None),
        tape(true, CompareAndReplace, Some(ForgetExistingReview)),
        tape(false, Remove, None),
        tape(true, Remove, Some(ForgetExistingReview)),
        tape(true, Clear, Some(ForgetAllReviews)),
        tape(true, Clear, Some(ForgetAllReviews)),
    ]
};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_journal_abi_keeps_transaction_class_and_cleanup_order() {
        let observed = PLANS.map(|plan| (plan & 1, (plan >> 1) & 7, plan >> 4));
        assert_eq!(observed, [
            (0, 1, 0), (1, 1, 5),
            (0, 2, 0), (1, 2, 6),
            (0, 3, 0), (1, 3, 6),
            (1, 4, 7), (1, 4, 7),
        ]);
    }
}
