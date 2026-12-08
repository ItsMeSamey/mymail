//! Mirror these original Android contours exactly once for RTL before filling.
use crate::store::RowStatus;

pub(crate) const VIEWPORT: i32 = 5760;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Segment {
    Move(i16, i16),
    Line(i16, i16),
    Cubic(i16, i16, i16, i16, i16, i16),
    Close,
}

include!(concat!(env!("OUT_DIR"), "/row_status_icons.rs"));

pub(crate) fn path(status: RowStatus) -> &'static [Segment] {
    match status {
        RowStatus::None => &[],
        RowStatus::Answered => ANSWERED,
        RowStatus::Forwarded => FORWARDED,
        RowStatus::Both => BOTH,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn original_status_art_has_one_bent_arrow_two_chevrons_or_opposing_arrows() {
        assert!(path(RowStatus::None).is_empty());
        for (role, contours, curved) in [
            (RowStatus::Answered, 1, true), (RowStatus::Forwarded, 2, true), (RowStatus::Both, 2, false)
        ] {
            let segments = path(role);
            assert!(matches!(segments.first(), Some(Segment::Move(..))));
            assert_eq!(segments.iter().filter(|s| matches!(s, Segment::Move(..))).count(), contours);
            assert_eq!(segments.iter().filter(|s| **s == Segment::Close).count(), contours);
            assert_eq!(segments.iter().any(|s| matches!(s, Segment::Cubic(..))), curved);
            assert_eq!(segments.last(), Some(&Segment::Close));
        }
    }
}
