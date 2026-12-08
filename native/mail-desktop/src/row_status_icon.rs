//! Original Android icon contours. Both the Inbox and reader arrows mirror in RTL.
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

/// Home's edit pencil uses the button's foreground, in the same orientation in LTR and RTL.
pub(crate) use self::EDIT as COMPOSE;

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
    fn compose_and_status_contours_fit_the_native_point_buffer() {
        let sizes = [COMPOSE, ANSWERED, FORWARDED, BOTH, REPLY, FORWARD].map(|segments| {
            segments.iter().map(|s| match s {
                Segment::Move(..) | Segment::Line(..) => 1,
                Segment::Cubic(..) => 3,
                Segment::Close => 0,
            }).sum::<usize>()
        });
        assert_eq!(sizes[0], 47);
        assert_eq!(sizes.into_iter().max(), Some(MAX_PATH_POINTS));
    }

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


// Exercise the real build adapter without running a second build or changing an asset.
#[cfg(test)]
#[allow(dead_code)]
#[path = "../row_status_icons.rs"]
mod build_adapter;
