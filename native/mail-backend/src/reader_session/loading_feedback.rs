//! One selected reader loading lifecycle. Android supplies monotonic uptime,
//! viewport admission and actual indicator visibility. The adapter rejects
//! withheld progress callbacks before calling this reducer.
//! It owns all native widget, animation, layout, and Handler effects.

const EFFECTS: u64 = 31;
const SCHEDULE: u64 = 1;
const SHOW: u64 = 2;
const HIDE: u64 = 4;
const UPDATE: u64 = 8;
const MOUNT: u64 = 16;
const NUMERIC: u64 = 1 << 5;
const LEVEL: u64 = 0x3fff << 6;
const CLOCK_SHIFT: u32 = 20;
const MAX_CLOCK: u64 = u64::MAX >> CLOCK_SHIFT;

// Match the Kotlin Float divide/multiply and positive Math.round rule. Rounding
// a rounded (value + .5) instead would change some samples just below a tie.
fn progress_level(current: i32, maximum: i32) -> u64 {
    let scaled = ((current.clamp(0, maximum) as f32) / (maximum as f32)) * 10_000.0;
    let whole = scaled as u64;
    whole + ((scaled - whole as f32 >= 0.5) as u64)
}

/// The low bits are one-shot effects. The retained deadline is absolute uptime,
/// never delayed further by an arriving header or pause/re-attach. A progress
/// plan's numeric bit and level are published separately at the host's existing
/// mount and paint boundaries, so mounting uses the previous level.
pub fn transition(state: u64, event: i32, now: u64, facts: i32, current: i32, maximum: i32) -> u64 {
    let state = state & !EFFECTS;
    let deadline = state >> CLOCK_SHIFT;
    let can_reveal = facts & 1 != 0;
    let visible = facts & 2 != 0;
    match event {
        0 | 1 => {
            let due = if event == 0 && deadline == 0 {
                now.saturating_add(current.max(0) as u64).min(MAX_CLOCK)
            } else { deadline };
            (state & ((1 << CLOCK_SHIFT) - 1)) | (due << CLOCK_SHIFT) |
                if due != 0 && can_reveal && !visible { SCHEDULE } else { 0 }
        }
        2 if deadline != 0 && can_reveal => state | SHOW,
        3 => state | HIDE, // pause without expiring the original deadline
        4 if deadline != 0 => (state & ((1 << CLOCK_SHIFT) - 1)) | HIDE,
        5 => state & !(NUMERIC | LEVEL), // a new loading presentation
        6 => state & !NUMERIC, // partial-body error retains last paint
        7 if maximum > 0 => {
            (state & !LEVEL) | (progress_level(current, maximum) << 6) | NUMERIC | UPDATE |
                if state & NUMERIC == 0 { MOUNT } else { 0 }
        }
        _ => state,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn header_pause_resume_and_stop_keep_one_deadline() {
        let begin = transition(0, 0, 120, 1, 500, 0);
        assert_eq!((begin >> CLOCK_SHIFT, begin & EFFECTS), (620, SCHEDULE));
        let paused = transition(begin, 3, 180, 0, 0, 0);
        let header = transition(paused, 0, 900, 0, 500, 0);
        assert_eq!(header >> CLOCK_SHIFT, 620);
        assert_eq!(transition(header, 1, 920, 1, 0, 0) & EFFECTS, SCHEDULE);
        assert_eq!(transition(header, 2, 925, 1, 0, 0) & EFFECTS, SHOW);
        let stop = transition(header, 4, 930, 0, 0, 0);
        assert_eq!(stop, HIDE);
        assert_eq!(transition(stop, 2, 940, 1, 0, 0), 0);
    }

    #[test]
    fn accepted_progress_mounts_once_and_invalid_maximum_is_ignored() {
        let begin = transition(0, 0, 100, 1, 500, 0) & !EFFECTS;
        assert_eq!(transition(begin, 7, 0, 0, 1, 0), begin);
        let first = transition(begin, 7, 0, 0, 1, 3);
        assert_eq!(first & EFFECTS, MOUNT | UPDATE);
        assert_eq!((first & LEVEL) >> 6, 3333);
        let later = transition(first, 7, 0, 0, i32::MAX, i32::MAX);
        assert_eq!(later & EFFECTS, UPDATE);
        assert_eq!((later & LEVEL) >> 6, 10_000);
        assert_eq!(transition(later, 5, 0, 0, 0, 0), begin);
        assert_eq!(progress_level(1, 20_000), 1);
        assert_eq!(progress_level(-1, 4), 0);
    }
}
