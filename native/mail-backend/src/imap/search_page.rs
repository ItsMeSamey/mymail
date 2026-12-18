//! A mailbox page is only a transport window, never a second sync owner.
//! The lowest missing receipt ends the publishable prefix, even if later
//! UIDs arrived first or the server repeated an earlier UID.
pub const WINDOW: u32 = 16;

pub fn ready(
    remaining: i32,
    expected: i64,
    selected: i64,
    local: i64,
    envelopes: u32,
    structures: u32,
) -> Option<i32> {
    // Zero local means no prior sync epoch. A missing folder is not zero.
    if remaining < 0 || !(1..=i64::from(u32::MAX)).contains(&expected)
        || expected != selected || (local != 0 && local != expected)
    {
        return None;
    }
    let complete = (envelopes & structures).trailing_ones();
    Some(complete.min(WINDOW).min(remaining as u32) as i32)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mailbox_epoch_and_both_receipts_are_required() {
        let all = u32::MAX;
        let epoch = i64::from(all);
        assert_eq!(ready(50, epoch, epoch, 0, all, all), Some(16));
        assert_eq!(ready(6, epoch, epoch, epoch, 0b111011, 0b011111), Some(2));
        assert_eq!(ready(6, epoch, epoch, epoch, 0b111111, 0b111110), Some(0));
        assert_eq!(ready(2, epoch, epoch, epoch, all, all), Some(2));
        assert_eq!(ready(6, epoch, 1, epoch, all, all), None);
        assert_eq!(ready(6, epoch, epoch, 1, all, all), None);
        assert_eq!(ready(6, epoch, epoch, -1, all, all), None);
        assert_eq!(ready(6, 0, 0, 0, all, all), None);
        assert_eq!(ready(6, epoch + 1, epoch + 1, 0, all, all), None);
    }
}
