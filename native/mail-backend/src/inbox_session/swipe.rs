//! Inbox swipes are physical, horizontal and distance-only. Keep recognition,
//! release and deferred one-shot delivery independent of the platform animator.
pub const LEFT: i32 = 4;
pub const RIGHT: i32 = 8;

fn side(dx: f32) -> i32 {
    if !dx.is_finite() || dx == 0.0 { 0 } else if dx < 0.0 { LEFT } else { RIGHT }
}

pub fn capture(dx: f32, dy: f32, slop: i32) -> i32 {
    if dx.abs() >= slop as f32 && dx.abs() > dy.abs() { side(dx) } else { 0 }
}

/// Keep pointer distance distinct from strip width and layout compensation.
pub fn displacement(dx: f32, allowed: i32, limit: i32) -> f32 {
    if side(dx) & allowed == 0 { return 0.0; }
    let max = limit.max(0) as f32;
    dx.clamp(-max, max)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Phase {
    Clear = 0,
    Cancel = 1,
    Out = 2,
    Hold = 3,
    DispatchOut = 4,
    DispatchReturn = 5,
    Return = 6,
    Spent = 7,
}

/// UP never contributes fresh displacement. A fast tap or a reversal on
/// a disabled side must not dispatch. Physical LEFT/RIGHT don't flip in RTL.
pub fn release(dx: f32, captured: i32, current: i32, width: i32, threshold: f32,
               cancelled: bool, removes: bool) -> Phase {
    if cancelled || side(dx) & captured & current == 0 || width <= 0 ||
        !threshold.is_finite() || threshold < 0.0 || dx.abs() <= width as f32 * threshold {
        return Phase::Cancel;
    }
    if removes { Phase::Out } else { Phase::Hold }
}

/// Called after animation completion and while waiting for platform idleness.
/// Consume the dispatch phase *before* invoking the app; never replay it on
/// synchronous invalidation, detach, or a queued frame from a former owner.
pub fn advance(phase: i32, current: bool, busy: bool) -> Phase {
    use Phase::*;
    if !current { return Clear; }
    match phase {
        n if n == Out as i32 => if busy { Out } else { DispatchOut },
        n if n == Hold as i32 => if busy { Hold } else { DispatchReturn },
        n if n == DispatchOut as i32 => Spent,
        n if n == DispatchReturn as i32 => Return,
        _ => Clear,
    }
}

#[cfg(test)]
mod tests {
    use super::{Phase::*, *};

    #[test]
    fn horizontal_only_without_velocity_or_relative_directions() {
        assert_eq!(capture(-8.0, 7.9, 8), LEFT);
        assert_eq!(capture(8.0, 7.9, 8), RIGHT);
        for (dx, dy) in [(7.9, 0.0), (8.0, -8.0), (8.0, 9.0), (f32::NAN, 0.0), (f32::INFINITY, 0.0)] {
            assert_eq!(capture(dx, dy, 8), 0);
        }
        assert_eq!(displacement(-90.0, RIGHT, 50), 0.0);
        assert_eq!(displacement(-90.0, LEFT, 50), -50.0);
        assert_eq!(displacement(90.0, RIGHT, 50), 50.0);
    }

    #[test]
    fn release_uses_uncapped_move_and_intersects_both_permissions() {
        let lift = |dx, at_start, now, cancel, remove|
            release(dx, at_start, now, 320, 0.25, cancel, remove);
        assert_eq!(lift(-80.0, LEFT, LEFT, false, true), Cancel);
        assert_eq!(lift(-81.0, LEFT, LEFT, false, true), Out);
        assert_eq!(lift(81.0, RIGHT, RIGHT, false, false), Hold);
        assert_eq!(lift(81.0, RIGHT, RIGHT, true, true), Cancel);
        assert_eq!(lift(81.0, LEFT, LEFT | RIGHT, false, true), Cancel);
        assert_eq!(lift(81.0, LEFT | RIGHT, LEFT, false, true), Cancel);
        assert_eq!(lift(f32::NAN, RIGHT, RIGHT, false, true), Cancel);
        assert_eq!(release(81.0, RIGHT, RIGHT, 0, 0.25, false, true), Cancel);
    }

    #[test]
    fn idle_frame_dispatches_once_or_clears_on_owner_loss() {
        for (pending, action, finish) in [(Out, DispatchOut, Spent), (Hold, DispatchReturn, Return)] {
            assert_eq!(advance(pending as i32, true, true), pending);
            assert_eq!(advance(pending as i32, false, true), Clear);
            assert_eq!(advance(pending as i32, true, false), action);
            assert_eq!(advance(action as i32, false, false), Clear);
            assert_eq!(advance(action as i32, true, false), finish);
            assert_eq!(advance(finish as i32, true, false), Clear);
        }
        assert_eq!(advance(Cancel as i32, true, false), Clear);
    }
}
