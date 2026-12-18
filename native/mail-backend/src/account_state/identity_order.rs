//! A positional plan, not an identity store. The platform owner applies it
//! only to the current selection under its existing account snapshot guard.

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum Action {
    Up = 0,
    Down = 1,
    Top = 2,
    Remove = 3,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum Change {
    Keep,
    MoveTo(i32),
    Remove,
}

fn change(size: i32, index: i32, action: Action) -> Change {
    if !(0..size).contains(&index) {
        return Change::Keep;
    }
    match action {
        Action::Up if index > 0 => Change::MoveTo(index - 1),
        Action::Down if index < size - 1 => Change::MoveTo(index + 1),
        Action::Top if index > 0 => Change::MoveTo(0),
        Action::Remove if size > 1 => Change::Remove,
        _ => Change::Keep,
    }
}

const ACTIONS: [Action; 4] = [Action::Up, Action::Down, Action::Top, Action::Remove];

/// Enabled state is derived from the same current-order program as activation.
pub fn wire(size: i32, index: i32, operation: i32) -> i32 {
    if operation == 4 {
        return ACTIONS.into_iter().fold(0, |mask, action|
            mask | (((change(size, index, action) != Change::Keep) as i32) << (action as u32)));
    }
    let outcome = usize::try_from(operation).ok().and_then(|slot| ACTIONS.get(slot))
        .map_or(Change::Keep, |&action| change(size, index, action));
    match outcome {
        Change::Keep => -2,
        Change::Remove => -1,
        Change::MoveTo(destination) => destination,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn menu_and_activation_match_legacy_position_and_minimum() {
        for size in 1..=9 {
            for index in 0..size {
                let expected = [
                    if index > 0 { index - 1 } else { -2 },
                    if index < size - 1 { index + 1 } else { -2 },
                    if index > 0 { 0 } else { -2 },
                    if size > 1 { -1 } else { -2 },
                ];
                let mut mask = 0;
                for (op, destination) in expected.into_iter().enumerate() {
                    assert_eq!(wire(size, index, op as i32), destination);
                    if destination != -2 { mask |= 1 << op; }
                }
                assert_eq!(wire(size, index, 4), mask);
            }
        }
    }

    #[test]
    fn only_current_valid_rows_can_move_and_destinations_keep_signed_width() {
        for (size, index) in [(0, 0), (-1, 0), (2, -1), (2, 2), (i32::MIN, i32::MAX)] {
            assert_eq!(wire(size, index, 4), 0);
            for op in 0..4 { assert_eq!(wire(size, index, op), -2); }
        }
        assert_eq!(wire(i32::MAX, i32::MAX - 2, Action::Down as i32), i32::MAX - 1);
        assert_eq!(wire(5, 2, -1), -2);
        assert_eq!(wire(5, 2, 5), -2);
    }
}
