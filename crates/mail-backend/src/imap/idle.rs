//! IMAP IDLE scheduling uses monotonic milliseconds, never wall clock.
//! The host owns a single Android alarm and retains callback identity.
pub const SLACK_MS: i64 = 60_000;

#[derive(Default)]
pub struct Cadence {
    pub minimum: i64,
    pub sampled_at: i64,
}

impl Cadence {
    /// A fresh sample can lengthen the cadence only after two old periods.
    pub fn start(&mut self, now: i64, period: i64, armed: i64) -> Option<(i64, i64)> {
        if now < 0 || period <= SLACK_MS { return None; }
        let trigger = now.checked_add(period)?;
        if self.minimum == 0 || period <= self.minimum
            || now.saturating_sub(self.sampled_at) > self.minimum.saturating_mul(2)
        {
            self.minimum = period;
            self.sampled_at = now;
        }
        let alarm = if armed == 0 || armed.saturating_sub(trigger) > SLACK_MS { trigger } else { armed };
        Some((trigger, alarm))
    }

    /// Fire timers strictly before this boundary so a callback can install
    /// its successor without creating another wakeup in the same interval.
    pub fn cutoff(&self, now: i64) -> i64 {
        now.saturating_add(self.minimum.saturating_sub(SLACK_MS).max(1))
    }
}

/// Dense, registration-ordered deadlines following [minimum, sampled_at].
/// Positive operations stage a start, zero samples the queue, -(index + 1)
/// cancels one pending slot. The return value is the next Android alarm, or
/// zero to disarm. Callers keep platform callbacks and perform all effects
/// after releasing the frame. No allocation or callback while pinned.
pub fn schedule(frame: &mut [i64], count: usize, armed: i64, now: i64, op: i64) -> Option<i64> {
    let [minimum, sampled_at, slots @ ..] = frame else { return None };
    if armed < 0 || now < 0 || count > slots.len() { return None; }
    let mut cadence = Cadence { minimum: *minimum, sampled_at: *sampled_at };
    let earliest = |times: &[i64]| times.iter().copied().min().unwrap_or(0);
    if op > 0 {
        // A failed replacement left the committed prefix intact. Never defer
        // its first wakeup behind the new timer, even after alarm access returns.
        let prior = if armed == 0 { earliest(&slots[..count]) } else { armed };
        let (time, next) = cadence.start(now, op, prior)?;
        *slots.get_mut(count)? = time;
        *minimum = cadence.minimum;
        *sampled_at = cadence.sampled_at;
        return Some(next);
    }
    let times = &mut slots[..count];
    if op < 0 {
        let index = usize::try_from(!op).ok()?;
        let removed = *times.get(index)?;
        times.copy_within(index + 1.., index);
        times[count - 1] = 0;
        return Some(if count == 1 { 0 } else if removed == armed || armed == 0 {
            earliest(&times[..count - 1])
        } else { armed });
    }
    let cutoff = cadence.cutoff(now);
    let mut next = 0;
    for time in times {
        // At i64::MAX the strict cutoff saturates; an already elapsed
        // deadline must not re-arm the same instant forever.
        if *time <= now || *time < cutoff { *time = 0; }
        else if next == 0 || *time < next { next = *time; }
    }
    Some(next)
}

const READY: u8 = 1;
const SENT: u8 = 2;
const CHANGED: u8 = 4;
const STOP: u8 = 8;
const CONTINUE: u8 = 0;
const CHANGE: u8 = 1;
const REFRESH: u8 = 2;
const CANCEL: u8 = 3;
const OK: u8 = 4;
const FAILED: u8 = 5;
const RESET: u8 = 6;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u8)]
enum Effect { Wait, Arm, Done, Restart, Sync, Stopped, Unsupported, Fail }

/// A cancellation or new mail before the continuation is remembered, not
/// written to the socket until the server has accepted IDLE. More mail
/// racing a timer's DONE still forces sync. Cancellation is terminal.
fn step(mut state: u8, event: u8) -> (u8, Effect) {
    if matches!(event, RESET | OK | FAILED) {
        let end = match event {
            RESET if state & STOP != 0 => Effect::Stopped,
            RESET => Effect::Restart,
            _ if state & READY == 0 => Effect::Unsupported,
            FAILED => Effect::Fail,
            _ if state & STOP != 0 => Effect::Stopped,
            _ if state & CHANGED != 0 => Effect::Sync,
            _ => Effect::Restart,
        };
        return (state & STOP, end);
    }
    let first = state & READY == 0 && event == CONTINUE;
    match event {
        CONTINUE => state |= READY,
        CHANGE => state |= CHANGED,
        CANCEL => state |= STOP,
        _ => {}
    }
    if state & (READY | SENT) == READY && (event == REFRESH || state & (CHANGED | STOP) != 0) {
        (state | SENT, Effect::Done)
    } else if first {
        (state, Effect::Arm)
    } else {
        (state, Effect::Wait)
    }
}

/// A single immutable table shared by every account, avoiding JNI and
/// allocation inside the idle read loop. Upper nibble = effect; lower = state.
pub fn transitions() -> [u8; 112] {
    core::array::from_fn(|index| {
        let (next, effect) = step((index % 16) as u8, (index / 16) as u8);
        next | ((effect as u8) << 4)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn queue_stages_only_the_uncommitted_slot_and_skips_retired_deadlines() {
        let mut state = [0; 5];
        assert_eq!(schedule(&mut state, 0, 0, 0, 900_000), Some(900_000));
        assert_eq!(schedule(&mut state, 1, 900_000, 0, 120_000), Some(120_000));
        assert_eq!(schedule(&mut state, 2, 120_000, 0, 600_000), Some(120_000));
        let before = state;
        for invalid in [-4, i64::MIN, 1, 600_000] {
            assert_eq!(schedule(&mut state, 3, 120_000, 0, invalid), None);
            assert_eq!(state, before);
        }
        assert_eq!(schedule(&mut state, 3, 120_000, 0, -2), Some(600_000));
        assert_eq!(&state[2..], &[900_000, 600_000, 0]);
        assert_eq!(schedule(&mut state, 2, 0, 600_000, 0), Some(900_000));
        assert_eq!(&state[2..], &[900_000, 0, 0]);
        assert_eq!(schedule(&mut state, 1, 900_000, 0, -1), Some(0));
    }

    #[test]
    fn strict_batch_boundary_recovery_and_clock_saturation() {
        let mut state = [120_000, 0, 180_000, 179_999, 0];
        assert_eq!(schedule(&mut state, 2, 0, 120_000, 0), Some(180_000));
        assert_eq!(&state[2..], &[180_000, 0, 0]);
        assert_eq!(schedule(&mut state, 1, 0, 120_000, 900_000), Some(180_000));
        state[2] = i64::MAX;
        assert_eq!(schedule(&mut state, 1, 0, i64::MAX, 0), Some(0));
        assert_eq!(state[2], 0);
    }

    #[test]
    fn cancellation_before_continue_defers_done_and_stays_terminal() {
        let (state, action) = step(0, CANCEL);
        assert_eq!(action, Effect::Wait);
        let (sent, action) = step(state, CONTINUE);
        assert_eq!(action, Effect::Done);
        for event in [CANCEL, REFRESH, CONTINUE, CHANGE] {
            assert_eq!(step(sent, event).1, Effect::Wait);
        }
        assert_eq!(step(sent, OK), (STOP, Effect::Stopped));
        assert_eq!(step(STOP, RESET), (STOP, Effect::Stopped));
    }

    #[test]
    fn arm_once_and_keep_changes_received_while_leaving_idle() {
        let (active, action) = step(0, CONTINUE);
        assert_eq!(action, Effect::Arm);
        assert_eq!(step(active, CONTINUE), (active, Effect::Wait));
        let (ending, action) = step(active, REFRESH);
        assert_eq!(action, Effect::Done);
        assert_eq!(step(ending, OK), (0, Effect::Restart));
        assert_eq!(step(step(ending, CHANGE).0, OK), (0, Effect::Sync));
        assert_eq!(step(0, FAILED), (0, Effect::Unsupported));
        assert_eq!(step(active, FAILED), (0, Effect::Fail));
        assert_eq!(step(step(0, CHANGE).0, CONTINUE).1, Effect::Done);
    }

    #[test]
    fn coalesces_nearby_deadlines_and_respects_exact_boundary() {
        let mut c = Cadence::default();
        assert_eq!(c.start(0, 900_000, 0), Some((900_000, 900_000)));
        assert_eq!(c.start(0, 840_000, 900_000), Some((840_000, 900_000)));
        assert_eq!(c.start(0, 600_000, 900_000), Some((600_000, 600_000)));
        assert_eq!(c.cutoff(600_000), 1_140_000);
        c.start(1_200_001, 900_000, 0).unwrap();
        assert_eq!(c.minimum, 900_000);
    }

    #[test]
    fn invalid_or_wrapped_deadlines_never_arm() {
        let mut c = Cadence::default();
        assert!(c.start(0, SLACK_MS, 0).is_none());
        assert!(c.start(i64::MAX - 10, 600_000, 0).is_none());
        assert_eq!(c.minimum, 0);
    }
}
