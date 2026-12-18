//! The platform owns clipped geometry, scrollability probes and the final
//! snap target. This reducer never selects a page or starts an active load.
const VERTICAL: i32 = 1;
const HORIZONTAL: i32 = 2;
const BACK: i32 = 4;
const FORWARD: i32 = 8;

/// Request at most one axis probe. A body pan wins over a proposed page
/// intent, and only accepted intents count towards duplicate suppression.
pub fn motion(dx: f32, dy: f32, slop: i32, body: bool, single: bool, rtl: bool, last: i32) -> i32 {
    let (x, y) = (dx.abs(), dy.abs());
    if y > slop as f32 && y > x { return VERTICAL; }
    if !(x > slop as f32 && x > y) { return 0; }
    let direction = if (dx > 0.) != rtl { FORWARD } else { BACK };
    let probe = if body { HORIZONTAL } else { 0 };
    if !single || direction == last { probe } else { probe | direction }
}

/// ViewPager reports the lower visible position in both layout directions.
pub fn target(selected: i32, lower: i32, last: i32) -> i32 {
    if selected < 0 || lower < 0 { return -1; }
    let next = if lower == selected { selected.checked_add(1).unwrap_or(-1) }
        else if lower == selected - 1 { lower } else { -1 };
    if last == next { -1 } else { next }
}

pub fn duration(dx: i32, width: i32, velocity: i32, scale: f32) -> i32 {
    let dx = i64::from(dx);
    let speed = i64::from(velocity);
    if width <= 0 || dx.abs() < i64::from(width / 8) || dx * speed <= 0 ||
        !(scale > 0. && scale <= 1.) { return 0; }
    // Constant deceleration from release velocity. Leave short and disabled
    // animations to the platform rather than overriding user preferences.
    let millis = ((2000 * dx / speed).clamp(80, 180) as f32 * scale) as i32;
    if millis >= 32 { millis } else { 0 }
}

/// 0 = boundary, 1 = not mounted yet, 2 = ineligible, 3 = ready. A lone
/// unmounted neighbor can be offered one layout pass, never speculative I/O.
pub fn preview(left: i32, right: i32, last: i32) -> i32 {
    match (left, right) {
        (0, 1 | 3) | (2, 3) => 1,
        (1 | 3, 0) | (3, 2) => -1,
        (3, 3) => if last > 0 { 1 } else { -1 },
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn direction_is_relative_to_layout_and_body_scroll_wins() {
        assert_eq!(motion(20., 4., 8, true, true, false, 0), HORIZONTAL | FORWARD);
        assert_eq!(motion(20., 4., 8, true, true, false, FORWARD), HORIZONTAL);
        assert_eq!(motion(20., 4., 8, false, true, true, FORWARD), BACK);
        assert_eq!(motion(-20., 4., 8, false, false, false, 0), 0);
        assert_eq!(motion(20., 20., 8, true, true, false, 0), 0);
        assert_eq!(motion(10., -20., 8, false, true, false, 0), VERTICAL);
        assert_eq!(target(2, 1, 1), -1);
        assert_eq!(target(2, 2, 1), 3);
        assert_eq!(duration(-400, 1000, -5000, 0.5), 80);
        assert_eq!(duration(i32::MIN, 1000, i32::MIN, f32::NAN), 0);
        assert_eq!(preview(3, 3, -1), -1);
        assert_eq!(preview(0, 1, -1), 1);
        assert_eq!(preview(1, 3, 1), 0);
        assert_eq!(preview(3, 2, 1), -1);
    }
}
