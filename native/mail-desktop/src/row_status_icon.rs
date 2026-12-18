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

pub(crate) const ATTACHMENT_VIEWPORT: i32 = 2400;

/// Non-directional 24×24 contour from Android's message_list_attachment.xml.
/// Source: Google's Material Design Icons, file/attachment/materialiconsoutlined/24px.svg.
/// Absolute coordinates are hundredths of a viewport unit, including cubic tangents.
pub(crate) const ATTACHMENT: &[Segment] = &[
    Segment::Move(1850, 1600),
    Segment::Line(700, 1600),
    Segment::Cubic(479, 1600, 300, 1421, 300, 1200),
    Segment::Cubic(300, 979, 479, 800, 700, 800),
    Segment::Line(1950, 800),
    Segment::Cubic(2088, 800, 2200, 912, 2200, 1050),
    Segment::Cubic(2200, 1188, 2088, 1300, 1950, 1300),
    Segment::Line(900, 1300),
    Segment::Cubic(845, 1300, 800, 1255, 800, 1200),
    Segment::Cubic(800, 1145, 845, 1100, 900, 1100),
    Segment::Line(1850, 1100),
    Segment::Line(1850, 950),
    Segment::Line(900, 950),
    Segment::Cubic(762, 950, 650, 1062, 650, 1200),
    Segment::Cubic(650, 1338, 762, 1450, 900, 1450),
    Segment::Line(1950, 1450),
    Segment::Cubic(2171, 1450, 2350, 1271, 2350, 1050),
    Segment::Cubic(2350, 829, 2171, 650, 1950, 650),
    Segment::Line(700, 650),
    Segment::Cubic(396, 650, 150, 896, 150, 1200),
    Segment::Cubic(150, 1504, 396, 1750, 700, 1750),
    Segment::Line(1850, 1750),
    Segment::Line(1850, 1600),
    Segment::Close,
];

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
