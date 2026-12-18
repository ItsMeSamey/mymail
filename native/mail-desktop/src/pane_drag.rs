//! A retained resize transaction shared by GTK and Win32.
//! The host owns hit testing, pointer capture, and accessibility input. The
//! native-ui pane model owns layout; this snapshot prevents a transient native
//! pixel position from becoming a different remembered logical width.
use smallthingz_native_ui::mail::adaptive_layout::{Divider, PaneState, SinglePane, Viewport};

pub(crate) fn same_viewport(a: Viewport, b: Viewport) -> bool {
    a.width == b.width && a.height == b.height && a.scale == b.scale
        && a.font_scale == b.font_scale && a.rtl == b.rtl && a.platform == b.platform
}

#[derive(Clone, Copy)]
pub(crate) struct DividerDrag {
    divider: Divider,
    viewport: Viewport,
    original: PaneState,
    position: i32,
    rail_present: bool,
}

impl DividerDrag {
    fn capture(original: PaneState, viewport: Viewport, divider: Divider, position: i32) -> Option<Self> {
        let layout = original.layout(viewport, SinglePane::Feed);
        let rail_present = layout.folders.width > 0;
        (layout.split && (divider != Divider::Folders || rail_present))
            .then_some(Self { divider, viewport, original, position, rail_present })
    }

    pub(crate) fn divider(self) -> Divider { self.divider }

    pub(crate) fn valid(self, current: &PaneState, v: Viewport) -> bool {
        v.uses_split() && same_viewport(self.viewport, v)
            && (current.layout(v, SinglePane::Feed).folders.width > 0) == self.rail_present
    }

    #[cfg(any(target_os = "linux", test))]
    pub(crate) fn from_native_width(original: PaneState, v: Viewport, divider: Divider, width: i32) -> Option<Self> {
        if displayed(&original, v, divider) != width { return None; }
        Self::capture(original, v, divider, width)
    }

    /// GtkPaned reports an already-constrained width. Retire only its
    /// round-trip rounding; do not overwrite an intervening change to a peer.
    #[cfg(any(target_os = "linux", test))]
    pub(crate) fn settle_native_width(self, current: &mut PaneState, v: Viewport, width: i32) {
        if width != self.position || !self.valid(current, v) || displayed(current, v, self.divider) != width {
            return;
        }
        let (a, b) = current.remembered_widths();
        let (old_a, old_b) = self.original.remembered_widths();
        match self.divider {
            Divider::Folders if b == old_b && a != old_a => current.restore_widths(old_a, b),
            Divider::Feed if a == old_a && b != old_b => current.restore_widths(a, old_b),
            _ => {}
        }
    }

    #[cfg(any(target_os = "windows", test))]
    pub(crate) fn from_pointer(original: PaneState, v: Viewport, divider: Divider, x: i32) -> Option<Self> {
        Self::capture(original, v, divider, x)
    }

    /// Resolve every absolute pointer location against the original state.
    /// Returning to the initial display pixel preserves even a clamped value.
    #[cfg(any(target_os = "windows", test))]
    pub(crate) fn follow_pointer(self, current: &PaneState, v: Viewport, x: i32) -> Option<PaneState> {
        if !self.valid(current, v) { return None; }
        let mut next = self.original;
        next.begin_drag(self.divider, self.position);
        next.drag_to(v, x);
        next.end_drag();
        Some(next)
    }

    #[cfg(any(target_os = "windows", test))]
    pub(crate) fn changed_width(self, current: &PaneState) -> Option<f32> {
        let width = |state: &PaneState| match self.divider {
            Divider::Folders => state.remembered_widths().0,
            Divider::Feed => state.remembered_widths().1,
        };
        let new = width(current);
        (new != width(&self.original)).then_some(new)
    }
}

#[cfg(any(target_os = "linux", test))]
fn displayed(state: &PaneState, v: Viewport, divider: Divider) -> i32 {
    let layout = state.layout(v, SinglePane::Feed);
    match divider { Divider::Folders => layout.folders.width, Divider::Feed => layout.feed.width }
}

#[cfg(test)]
mod tests {
    use super::*;
    use smallthingz_native_ui::mail::adaptive_layout::Platform;

    fn viewport() -> Viewport {
        Viewport { width: 1100, height: 600, scale: 1., font_scale: 1., rtl: false, platform: Platform::Desktop }
    }

    #[test]
    fn returning_to_origin_preserves_fractional_and_clamped_widths_on_both_hosts() {
        for rtl in [false, true] {
            for (d, prefs) in [(Divider::Folders, (147.5, 350.)), (Divider::Feed, (147.5, 1400.))] {
                let v = Viewport { rtl, ..viewport() };
                let mut initial = PaneState::default();
                initial.restore_widths(prefs.0, prefs.1);
                let width = displayed(&initial, v, d);
                let logical_delta = -17;
                let physical_delta = if rtl { -logical_delta } else { logical_delta };
                let gtk = DividerDrag::from_native_width(initial, v, d, width).unwrap();
                let win = DividerDrag::from_pointer(initial, v, d, 500).unwrap();
                let mut moved = win.follow_pointer(&initial, v, 500 + physical_delta).unwrap();
                let away = moved.remembered_widths();
                assert_ne!(away, prefs);
                gtk.settle_native_width(&mut moved, v, width + logical_delta);
                assert_eq!(moved.remembered_widths(), away);
                assert_eq!(win.follow_pointer(&moved, v, 500).unwrap().remembered_widths(), prefs);

                moved.nudge(v, d, -physical_delta);
                assert_ne!(moved.remembered_widths(), prefs);
                gtk.settle_native_width(&mut moved, v, width);
                assert_eq!(moved.remembered_widths(), prefs);
                assert_eq!(win.changed_width(&moved), None);
            }
        }
    }

    #[test]
    fn a_dpi_or_direction_change_retires_pointer_without_discarding_completed_motion() {
        let v = viewport();
        let p = PaneState::default();
        let drag = DividerDrag::from_pointer(p, v, Divider::Feed, 500).unwrap();
        let moved = drag.follow_pointer(&p, v, 525).unwrap();
        let width = moved.remembered_widths().1;
        for changed in [
            Viewport { width: v.width + 1, ..v }, Viewport { height: v.height + 1, ..v },
            Viewport { rtl: true, ..v }, Viewport { scale: 1.25, ..v },
            Viewport { font_scale: 1.25, ..v },
        ] {
            assert!(drag.follow_pointer(&moved, changed, 500).is_none());
            assert_eq!(drag.changed_width(&moved), Some(width));
        }
        let mut no_rail = moved;
        no_rail.set_folder_rail(false);
        assert!(drag.follow_pointer(&no_rail, v, 500).is_none());
        assert!(DividerDrag::from_pointer(no_rail, v, Divider::Folders, 500).is_none());
    }
}
