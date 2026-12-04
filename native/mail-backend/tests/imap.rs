use mail_backend::imap::{plan, PlanError};

#[test]
fn orders_singles_before_ranges_and_splits_at_the_exact_budget() {
    let mut ids = [101, 5, 6, 7, 15, 100, 103, 103];
    assert_eq!(plan(&mut ids, 10).unwrap(), b"15,103,5:7\n100:101");
    assert_eq!(plan(&mut ids, 6), Err(PlanError::TooLong));
}

#[test]
fn preserves_signed_singletons_and_grouping_failures() {
    assert_eq!(plan(&mut [i64::MIN], 20).unwrap(), b"-9223372036854775808");
    assert_eq!(plan(&mut [i64::MAX], 19).unwrap(), b"9223372036854775807");
    assert_eq!(plan(&mut [-1, 0, 1], 3).unwrap(), b"0:1");
    assert_eq!(plan(&mut [-1, 0], 2), Err(PlanError::NoGroups));
    assert_eq!(plan(&mut [], 1), Err(PlanError::EmptyInput));
}
