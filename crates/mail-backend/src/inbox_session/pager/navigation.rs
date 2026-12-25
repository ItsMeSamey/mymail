//! Reader pane transitions. The host samples Android identities, layout and pager
//! callbacks. Never select a speculative tab during a drag or page replacement.
#[repr(i32)]
#[derive(Clone, Copy)]
enum Effect {
    Done, Activate, Interrupt, ClearSwipe, DropNeighbors, PauseChildren, Release,
    RetireWire, RetirePredictions, Settle, InvalidateMenu, BlockDiff, ResumeDiff, Confirm,
}

/// Effects are ordered low nibble first. Fetch the *current* children, pager and
/// selection separately for each effect: cancelling warmup or a popup may reenter.
pub fn pane(event: i32, scroll: i32, ready: bool) -> i32 {
    use Effect::*;
    let actions: &[Effect] = match event {
        0 => &[Activate],
        1 => &[Interrupt, ClearSwipe, DropNeighbors, PauseChildren, Release],
        2 => &[Interrupt, ClearSwipe, DropNeighbors, Release],
        3 => &[RetireWire, Interrupt, RetirePredictions],
        4 if ready && scroll == 0 => &[Settle, ResumeDiff],
        4 if ready => &[InvalidateMenu, BlockDiff],
        5 if ready && scroll == 0 => &[Settle],
        5 if ready && scroll == 2 => &[Confirm],
        _ => &[],
    };
    actions.iter().rev().fold(Done as i32, |word, &next| (word << 4) | next as i32)
}

/// The previous direction matters when the selected message disappeared from
/// a filtered mailbox. A same-position publication must not reset direction.
pub fn direction(previous: i32, selected: i32, last: i32) -> i32 {
    if previous < 0 || selected == previous { last }
    else if selected > previous { 1 } else { -1 }
}

pub fn adjacent(selected: i32, count: i32, direction: i32) -> i32 {
    match direction {
        -1 if selected > 0 => selected - 1,
        1 if selected >= 0 && selected < count.saturating_sub(1) => selected + 1,
        _ => -1,
    }
}

/// A mailbox refresh can retain an idle *opportunity*, never a body or
/// rendering grant. Full row and account identity are rechecked on the host.
pub fn renewal(index: i32, offset: i32, selected: i32, neighbor: i32) -> i32 {
    if (index, offset, selected, neighbor) == (0, 1, -1, 0) { return 2; }
    if selected >= 0 && selected == index && neighbor >= 0 &&
        selected.checked_add(offset) == Some(neighbor) { 1 } else { 0 }
}

/// An offscreen projection may replace the oldest of at most two candidates.
/// A prepared string isn't permission to reuse the selected surface.
pub fn projection(length: i32, retained: i32, replacing: bool) -> i32 {
    if !(0..=48 * 1024).contains(&length) || !(0..=2).contains(&retained) { return 0; }
    if !replacing && retained == 2 { 2 } else { 1 }
}

/// Both a prepared neighbor projection and a held passive renderer must
/// match the selected part. Live page, source, account, attachment and
/// rendering ownership stay on Android and are required in addition.
pub fn reuse(expected: i64, actual: i64, incomplete: bool, annotated: bool) -> bool {
    expected == actual && !incomplete && !annotated
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn teardown_and_visibility_are_not_interchangeable() {
        assert_eq!(pane(0, 0, false), 1);
        assert_eq!(pane(1, 0, false), 0x65432);
        assert_eq!(pane(2, 0, true), 0x6432);
        assert_eq!(pane(3, 0, false), 0x827);
    }

    #[test]
    fn settled_selection_precedes_unblocking_worker_commits() {
        for scroll in 0..=2 {
            assert_eq!(pane(4, scroll, false), 0);
            assert_eq!(pane(5, scroll, false), 0);
        }
        assert_eq!(pane(4, 0, true), 0xc9);
        assert_eq!(pane(4, 1, true), 0xba);
        assert_eq!(pane(4, 2, true), 0xba);
        assert_eq!(pane(5, 0, true), 9);
        assert_eq!(pane(5, 1, true), 0);
        assert_eq!(pane(5, 2, true), 13);
    }

    #[test]
    fn direction_and_retained_unread_filter_position() {
        assert_eq!(direction(-1, 4, -1), -1);
        assert_eq!(direction(4, 4, -1), -1);
        assert_eq!(direction(4, 5, -1), 1);
        assert_eq!(direction(4, 1, 1), -1);
        assert_eq!(adjacent(0, 3, -1), -1);
        assert_eq!(adjacent(1, 3, -1), 0);
        assert_eq!(adjacent(1, 3, 1), 2);
        assert_eq!(adjacent(2, 3, 1), -1);
        assert_eq!(renewal(0, 1, -1, 0), 2);
        assert_eq!(renewal(1, 1, -1, 0), 0);
        assert_eq!(renewal(1, -1, 1, 0), 1);
        assert_eq!(renewal(1, 1, 1, 0), 0);
        assert_eq!(renewal(1, 1, 0, 1), 0);
    }

    #[test]
    fn projection_budget_never_authorizes_an_unsafe_body() {
        assert_eq!(projection(49_152, 2, false), 2);
        assert_eq!(projection(49_152, 2, true), 1);
        assert_eq!(projection(49_153, 0, false), 0);
        assert_eq!(projection(-1, 1, false), 0);
        assert!(reuse(i64::MIN, i64::MIN, false, false));
        assert!(!reuse(1, 2, false, false));
        assert!(!reuse(1, 1, true, false));
        assert!(!reuse(1, 1, false, true));
    }
}
