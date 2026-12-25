//! One-shot warmup and prediction. The platform retains the queue registration,
//! renderer leases and fragment identity; never borrow a page on an idle tick.
#[repr(i32)]
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum Step { Wait = 0, Retire = 1, Queue = 2, WarmList = 3, WarmSwipe = 4 }

/// A hidden list can return on a later traversal. A reader that lost ownership
/// is retired instead. An unsettled layout can wait for its next real draw.
pub fn step(reader: bool, owned: bool, settled: bool, needed: bool, draining: bool) -> Step {
    use Step::*;
    if !owned || (settled && !needed) { return if reader { Retire } else { Wait }; }
    if !settled { return Wait; }
    if !draining { return Queue; }
    if reader { WarmSwipe } else { WarmList }
}

/// These gates are deliberately independent. A swipe preview may still use an
/// existing spare during a gesture. It must never *allocate* one then.
pub struct Opportunity {
    pub visible_owner: bool,
    pub resumed: bool,
    pub trimmed: bool,
    pub touched: bool,
    pub spent: bool,
}

pub enum Use { Preview { gesture: bool }, Provision { capacity: bool } }

impl Opportunity {
    pub fn permits(&self, usage: Use) -> bool {
        if !self.visible_owner || !self.resumed || self.trimmed { return false; }
        let untouched = !self.touched && !self.spent;
        match usage {
            Use::Provision { capacity } => untouched && capacity,
            Use::Preview { gesture } => gesture || untouched,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{Opportunity, step, Step::*, Use::*};

    #[test]
    fn only_a_revalidated_drain_builds() {
        for reader in [false, true] {
            let lost = if reader { Retire } else { Wait };
            assert_eq!(step(reader, true, true, true, false), Queue);
            assert_eq!(step(reader, false, true, true, true), lost);
            assert_eq!(step(reader, true, false, false, true), Wait);
            assert_eq!(step(reader, true, true, false, true), lost);
            assert_eq!(step(reader, true, true, true, true), if reader { WarmSwipe } else { WarmList });
        }
    }

    #[test]
    fn a_gesture_can_use_but_not_provision() {
        let mut window = Opportunity { visible_owner: true, resumed: true, trimmed: false, touched: false, spent: false };
        let allocate = || Provision { capacity: true };
        let claim = || Preview { gesture: true };
        assert!(window.permits(allocate()));
        assert!(!window.permits(Provision { capacity: false }));
        window.spent = true;
        assert!(!window.permits(allocate()));
        window.touched = true;
        assert!(window.permits(claim()));
        assert!(!window.permits(Preview { gesture: false }));
        window.spent = false;
        assert!(!window.permits(allocate()));
        window.touched = false;
        window.trimmed = true;
        assert!(!window.permits(claim()));
        assert!(!window.permits(allocate()));
        window.trimmed = false;
        window.visible_owner = false;
        assert!(!window.permits(claim()));
        window.visible_owner = true;
        window.resumed = false;
        assert!(!window.permits(allocate()));
    }
}
