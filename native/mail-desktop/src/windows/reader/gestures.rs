use super::links::NativeLink;

#[derive(Default)]
pub(super) struct Controller {
    pressed: Option<(usize, i32, i32)>,
}

impl Controller {
    pub(super) fn is_armed(&self) -> bool {
        self.pressed.is_some()
    }

    pub(super) fn press(&mut self, range_index: usize, x: i32, y: i32) {
        self.pressed = Some((range_index, x, y));
    }

    pub(super) fn moved(&mut self, x: i32, y: i32, drag_x: i32, drag_y: i32) {
        if let Some((_, down_x, down_y)) = self.pressed {
            if x.abs_diff(down_x) >= drag_x.max(1) as u32
                || y.abs_diff(down_y) >= drag_y.max(1) as u32
            {
                self.cancel();
            }
        }
    }

    pub(super) fn cancel(&mut self) {
        self.pressed = None;
    }

    pub(super) fn release(&mut self, range_index: usize) -> bool {
        self.pressed
            .take()
            .is_some_and(|(id, _, _)| id == range_index)
    }
}

/// All lookups operate on the ordered, disjoint output of `native_links`.
pub(super) fn at(links: &[NativeLink], cp: i32) -> Option<&NativeLink> {
    links
        .get(links.partition_point(|link| link.end <= cp))
        .filter(|link| link.start <= cp)
}

pub(super) fn keyboard_link(links: &[NativeLink], start: i32, end: i32) -> Option<&NativeLink> {
    at(links, start).filter(|link| start == end || (start == link.start && end == link.end))
}

pub(super) fn tab_link(
    links: &[NativeLink],
    start: i32,
    end: i32,
    back: bool,
) -> Option<&NativeLink> {
    if start < 0 || end < start {
        return None;
    }
    if back {
        let count = if start == end {
            links.partition_point(|link| link.start < start)
        } else {
            links.partition_point(|link| link.end <= start)
        };
        count.checked_sub(1).and_then(|i| links.get(i))
    } else {
        let next = if start == end {
            links.partition_point(|link| link.end <= end)
        } else {
            links.partition_point(|link| link.start < end)
        };
        links.get(next)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // Adjacent ranges may be reported as one contiguous CFE_LINK span by RichEdit.
    const LINKS: [NativeLink; 3] = [
        NativeLink {
            start: 1,
            end: 4,
            index: 5,
        },
        NativeLink {
            start: 4,
            end: 6,
            index: 2,
        },
        NativeLink {
            start: 8,
            end: 10,
            index: 0,
        },
    ];

    #[test]
    fn release_consumes_the_original_press_even_on_a_different_target() {
        let mut controller = Controller::default();
        assert!(!controller.is_armed());
        assert!(!controller.release(2));
        controller.press(5, 8, 12);
        assert!(controller.is_armed());
        assert!(!controller.release(2));
        assert!(!controller.is_armed());
        assert!(!controller.release(5));
        controller.press(2, 8, 12);
        controller.moved(10, 9, 4, 4);
        assert!(controller.release(2));
        assert!(!controller.release(2));
        controller.press(2, 8, 12);
        controller.cancel();
        assert!(!controller.release(2));
    }

    #[test]
    fn returning_to_the_start_after_drag_does_not_rearm_the_link() {
        for (x, y) in [(14, 10), (6, 10), (10, 15), (10, 5), (i32::MIN, i32::MAX)] {
            let mut controller = Controller::default();
            controller.press(5, 10, 10);
            controller.moved(x, y, 4, 5);
            controller.moved(10, 10, 4, 5);
            assert!(!controller.release(5));
        }
    }

    #[test]
    fn enter_requires_one_caret_or_exact_link_not_a_text_selection() {
        assert_eq!(at(&LINKS, 3), Some(&LINKS[0]));
        assert_eq!(keyboard_link(&LINKS, 4, 4), Some(&LINKS[1]));
        assert_eq!(keyboard_link(&LINKS, 1, 4), Some(&LINKS[0]));
        for (start, end) in [(1, 3), (2, 4), (1, 6), (6, 6), (-1, -1), (5, 4)] {
            assert_eq!(keyboard_link(&LINKS, start, end), None);
        }
    }

    #[test]
    fn tab_traverses_adjacent_links_in_both_directions_without_wrapping() {
        assert_eq!(tab_link(&LINKS, 0, 0, false), Some(&LINKS[0]));
        assert_eq!(tab_link(&LINKS, 2, 2, false), Some(&LINKS[0]));
        assert_eq!(tab_link(&LINKS, 1, 4, false), Some(&LINKS[1]));
        assert_eq!(tab_link(&LINKS, 4, 6, true), Some(&LINKS[0]));
        assert_eq!(tab_link(&LINKS, 4, 4, true), Some(&LINKS[0]));
        assert_eq!(tab_link(&LINKS, 4, 4, false), Some(&LINKS[1]));
        assert_eq!(tab_link(&LINKS, 2, 5, false), Some(&LINKS[2]));
        assert_eq!(tab_link(&LINKS, 2, 5, true), None);
        assert_eq!(tab_link(&LINKS, 1, 4, true), None);
        assert_eq!(tab_link(&LINKS, 8, 10, false), None);
        assert_eq!(tab_link(&[], 0, 0, false), None);
    }
}
