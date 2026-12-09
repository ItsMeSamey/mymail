//! Refresh replaces GTK rows. Remember the keyboard cursor independently of the reader.
use super::{gtk::*, SinglePane, Window};
use std::cell::Cell;

// Non-owning identity only; cancellation precedes any feed rebuild.
#[derive(Default)]
pub(super) struct PendingRow(Cell<Widget>);

impl PendingRow {
    pub(super) fn cancel(&self) { self.0.set(std::ptr::null_mut()); }
    fn arm(&self, row: Widget) { self.0.set(row); }
    fn take(&self, row: Widget) -> bool {
        if self.0.get() != row { return false; }
        self.cancel();
        true
    }
}

pub(super) unsafe extern "C" fn focus_changed(_: Widget, _: Widget, data: Widget) {
    (&*data.cast::<Window>()).pending_focus.cancel();
}

unsafe extern "C" fn row_mapped(row: Widget, data: Widget) {
    let window = &*data.cast::<Window>();
    if window.pending_focus.take(row) && window.single.get() == SinglePane::Feed
        && window.viewport.get().is_some_and(|v| !v.uses_split())
        && window_accepts_input(window.root(), None) && focus_row(window, row)
    {
        gtk_list_box_select_row(window.feed, row);
    }
}

unsafe fn owns_row(row: Widget, focus: Widget) -> bool {
    !focus.is_null() && (focus == row || gtk_widget_is_ancestor(focus, row) != 0)
}

// Both callers verify input ownership before this handoff. Grabbing focus
// emits synchronous signals: another handler can open a dialog,
// move focus, or replace this entire feed before gtk_widget_grab_focus returns.
unsafe fn focus_row(window: &Window, row: Widget) -> bool {
    let root = window.root();
    let publication = window.feed_publication.get();
    gtk_widget_grab_focus(row);
    window.feed_publication.get() == publication && window_accepts_input(root, None)
        && owns_row(row, gtk_window_get_focus(root))
}

struct RowCursor { id: i64, index: usize }

impl RowCursor {
    fn index_in(&self, mut ids: impl ExactSizeIterator<Item = i64>) -> Option<usize> {
        let last = ids.len().checked_sub(1)?;
        Some(ids.position(|id| id == self.id).unwrap_or(self.index.min(last)))
    }
}

struct CompactBack { folder: i64, index: usize }

#[derive(Debug, PartialEq, Eq)]
enum ReturnTo { KeepBack, Feed(usize), Refresh }

impl CompactBack {
    fn after_reload(&self, back_mapped: bool, folder: Option<i64>, rows: usize) -> ReturnTo {
        if back_mapped { return ReturnTo::KeepBack; }
        let Some(last) = rows.checked_sub(1) else { return ReturnTo::Refresh };
        // A replacement folder has its own ordering; don't transfer an ordinal into it.
        ReturnTo::Feed(if Some(self.folder) == folder { self.index.min(last) } else { 0 })
    }
}

enum Origin { Rail(RowCursor), Feed(RowCursor), Back(CompactBack) }
pub(super) struct RowFocus(Origin);

impl RowFocus {
    pub(super) unsafe fn visible_feed_id(&self, feed: Widget) -> Option<i64> {
        let Origin::Feed(row) = &self.0 else { return None };
        super::inbox_row::row_in_view(feed, row.index).then_some(row.id)
    }

    pub(super) unsafe fn capture(window: &Window, root: Widget) -> Option<Self> {
        let focus = gtk_window_get_focus(root);
        if focus.is_null() || !window_accepts_input(root, None) { return None; }
        let app = window.app.borrow();
        if focus == window.back && gtk_widget_get_mapped(window.back) != 0 {
            let id = app.message_id?;
            let index = app.messages.iter().position(|r| r.0 == id)?;
            return Some(Self(Origin::Back(CompactBack { folder: app.folder_id?, index })));
        }
        let focused_index = |list| {
            let row = gtk_container_get_focus_child(list);
            if row.is_null() || (row != focus && gtk_widget_is_ancestor(focus, row) == 0) {
                return None;
            }
            usize::try_from(gtk_list_box_row_get_index(row)).ok()
        };
        if let Some(index) = focused_index(window.folders.rail()) {
            return Some(Self(Origin::Rail(RowCursor { id: app.folders.get(index)?.id, index })));
        }
        let index = focused_index(window.feed)?;
        Some(Self(Origin::Feed(RowCursor { id: app.messages.get(index)?.0, index })))
    }

    pub(super) unsafe fn restore(&self, window: &Window, fallback: Widget, change: crate::FeedChange) {
        let root = window.root();
        if !window_accepts_input(root, None) { return; }
        let (list, index) = {
            let app = window.app.borrow();
            match &self.0 {
                // Its live focus never left: don't reselect by index or steal
                // focus back if a signal handler moved it during publication.
                Origin::Rail(_) if change.keeps_folder_rows() => return,
                Origin::Feed(_) if change == crate::FeedChange::Unchanged => return,
                Origin::Rail(_) if change == crate::FeedChange::OtherMailbox =>
                    (window.folders.rail(), app.folders.iter().position(|r| Some(r.id) == app.folder_id)),
                Origin::Rail(c) => (window.folders.rail(), c.index_in(app.folders.iter().map(|r| r.id))),
                Origin::Feed(_) if !change.keeps_folder() => (window.feed, (!app.messages.is_empty()).then_some(0)),
                Origin::Feed(c) => (window.feed, c.index_in(app.messages.iter().map(|r| r.0))),
                Origin::Back(c) => match c.after_reload(
                    gtk_widget_get_mapped(window.back) != 0, app.folder_id.filter(|_| change.keeps_folder()), app.messages.len()
                ) {
                    ReturnTo::KeepBack => return,
                    ReturnTo::Feed(i) => (window.feed, Some(i)),
                    ReturnTo::Refresh => (window.feed, None),
                },
            }
        };
        let row = index.map(|i| gtk_list_box_get_row_at_index(list, i as i32));
        if let Some(row) = row.filter(|r| !r.is_null()) {
            if gtk_widget_get_mapped(row) == 0 {
                if matches!(&self.0, Origin::Back(_)) {
                    // GtkPaned remaps its newly visible child during allocation.
                    // Any subsequent focus change cancels the handoff.
                    window.pending_focus.arm(row);
                    connect(row, c"map", row_mapped as *const (), std::ptr::from_ref(window).cast_mut().cast());
                } else {
                    gtk_widget_grab_focus(fallback);
                }
                return;
            }
            let now = gtk_window_get_focus(root);
            if matches!(&self.0, Origin::Feed(_)) && change.keeps_folder()
                && !now.is_null() && !owns_row(row, now) { return; }
            let active = gtk_list_box_get_selected_row(list);
            if !focus_row(window, row) { return; }
            // A disappearing reader leaves no active message. Select a keyboard
            // destination without activating/opening it; otherwise retain selection.
            let wanted = if active.is_null() && matches!(&self.0, Origin::Back(_)) { row } else { active };
            if gtk_list_box_get_selected_row(list) != wanted {
                gtk_list_box_select_row(list, wanted);
            }
        } else {
            gtk_widget_grab_focus(fallback);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pending_handoff_only_runs_once_for_the_current_row_without_intervening_focus() {
        let pending = PendingRow::default();
        let (mut a, mut b) = (0u8, 0u8);
        let row = std::ptr::from_mut(&mut a).cast();
        let other = std::ptr::from_mut(&mut b).cast();
        pending.arm(row);
        assert!(!pending.take(other));
        pending.cancel();
        assert!(!pending.take(row));
        pending.arm(row);
        assert!(pending.take(row));
        assert!(!pending.take(row));
    }

    #[test]
    fn keyboard_cursor_tracks_its_own_id_not_the_open_message() {
        let cursor = RowCursor { id: 82, index: 1 };
        // 19 remains open; 82 merely had keyboard focus when new mail arrived.
        assert_eq!(cursor.index_in([90, 19, 82].into_iter()), Some(2));
    }

    #[test]
    fn removed_folder_uses_the_nearest_surviving_row_or_toolbar() {
        let cursor = RowCursor { id: 37, index: 2 };
        assert_eq!(cursor.index_in([10, 24].into_iter()), Some(1));
        assert_eq!(cursor.index_in([10, 24, 99, 101].into_iter()), Some(2));
        assert_eq!(cursor.index_in([].into_iter()), None);
    }

    #[test]
    fn surviving_compact_reader_keeps_its_back_button() {
        let back = CompactBack { folder: 7, index: 4 };
        assert_eq!(back.after_reload(true, Some(7), 6), ReturnTo::KeepBack);
    }

    #[test]
    fn lost_reader_returns_to_nearest_survivor_or_refresh_in_same_folder() {
        let back = CompactBack { folder: 7, index: 2 };
        assert_eq!(back.after_reload(false, Some(7), 4), ReturnTo::Feed(2));
        assert_eq!(back.after_reload(false, Some(7), 2), ReturnTo::Feed(1));
        assert_eq!(back.after_reload(false, Some(7), 0), ReturnTo::Refresh);
    }

    #[test]
    fn lost_folder_starts_at_the_new_feeds_first_row_or_refresh() {
        let back = CompactBack { folder: 7, index: 2 };
        assert_eq!(back.after_reload(false, Some(9), 6), ReturnTo::Feed(0));
        assert_eq!(back.after_reload(false, Some(9), 0), ReturnTo::Refresh);
        assert_eq!(back.after_reload(false, None, 0), ReturnTo::Refresh);
    }
}
