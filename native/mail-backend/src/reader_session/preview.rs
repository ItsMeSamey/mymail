//! A forecast is never visible at its first visual fence. A swipe can
//! claim it either side of that fence, but must obtain another one for
//! the exact viewport it will expose. The host retains the renderer and
//! compares the complete source, parent and opaque commit ticket.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Effect { Ignore, Stage, Queue, Fence, Reveal, Recover }

pub fn step(event: i32, owned: bool, ticket: bool, geometry: bool) -> Effect {
    use Effect::*;
    match event {
        0 | 1 if !owned || !ticket => Ignore,
        0 => Stage, // speculative commit
        1 if geometry => Reveal, // directly held commit
        2 if owned => if ticket { Fence } else { Queue }, // claim
        3 if owned && ticket && geometry => Reveal, // fresh fence
        1..=3 => Recover,
        _ => Ignore,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Wake { Stop, Draw, Bounds, Visibility }

/// No polling after three active frames. Missing space needs a layout
/// edge; an invisible ancestor may return at exactly the same bounds.
pub fn wake(attempts: i32, sized: bool, shown: bool) -> Wake {
    match attempts {
        0..=2 => Wake::Draw,
        3 if !sized => Wake::Bounds,
        3 if !shown => Wake::Visibility,
        _ => Wake::Stop,
    }
}

#[cfg(test)]
mod tests {
    use super::{step, wake, Effect::*, Wake::*};

    #[test]
    fn forecast_claim_needs_a_new_fence_even_when_already_staged() {
        assert_eq!(step(2, true, false, true), Queue);
        assert_eq!(step(0, true, true, true), Stage);
        assert_eq!(step(2, true, true, true), Fence);
        assert_eq!(step(3, true, false, true), Recover);
        assert_eq!(step(3, true, true, false), Recover);
        assert_eq!(step(3, true, true, true), Reveal);
        assert_eq!(step(1, true, true, false), Recover);
        for event in 0..4 {
            assert_ne!(step(event, false, true, true), Reveal);
            assert_ne!(step(event, true, false, true), Reveal);
        }
    }

    #[test]
    fn dormant_wakes_never_request_a_fourth_frame() {
        assert_eq!(wake(2, false, false), Draw);
        assert_eq!(wake(3, false, false), Bounds);
        assert_eq!(wake(3, true, false), Visibility);
        assert_eq!(wake(3, true, true), Stop);
    }
}
