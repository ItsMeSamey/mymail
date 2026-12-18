//! Notification settings and the notification-action editor. Persistence is returned to
//! the settings owner; this module never schedules notifications or touches accounts.
use alloc::{borrow::ToOwned, string::String, vec::Vec};
use super::{Store, Value};

pub const ORDER_KEY: &str = "messageActionsOrder";
pub const CUTOFF_KEY: &str = "messageActionsCutoff";
pub const MAX_VISIBLE_ACTIONS: usize = 3;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Action { Reply, MarkAsRead, Delete, Star, Archive, Spam }
impl Action {
    pub const ALL: [Self; 6] = [Self::Reply, Self::MarkAsRead, Self::Delete, Self::Star, Self::Archive, Self::Spam];
    pub const fn token(self) -> &'static str {
        match self { Self::Reply => "reply", Self::MarkAsRead => "mark_as_read", Self::Delete => "delete", Self::Star => "star", Self::Archive => "archive", Self::Spam => "spam" }
    }
    pub fn from_token(token: &str) -> Option<Self> { Self::ALL.into_iter().find(|action| action.token() == token) }
}

/// Unknown/duplicate saved tokens do not become editor rows. Newly supported actions
/// are appended in default order, matching NotificationActionTokens.normalizeOrder.
pub fn normalize_order(raw: &str) -> Vec<Action> {
    let mut result = Vec::with_capacity(Action::ALL.len());
    for action in raw.split(',').filter_map(|token| Action::from_token(token.trim())).chain(Action::ALL) {
        if !result.contains(&action) { result.push(action); }
    }
    result
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuickDelete { Always, ForSingleMessage, Never }
impl QuickDelete {
    pub const fn wire(self) -> &'static str { match self { Self::Always => "ALWAYS", Self::ForSingleMessage => "FOR_SINGLE_MSG", Self::Never => "NEVER" } }
    pub fn parse(value: &str) -> Option<Self> { match value { "ALWAYS" => Some(Self::Always), "FOR_SINGLE_MSG" => Some(Self::ForSingleMessage), "NEVER" => Some(Self::Never), _ => None } }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NotificationSettings {
    pub quiet_time_starts: String,
    pub quiet_time_ends: String,
    /// Raw tokens remain intact on unrelated saves, for compatible backups.
    pub action_tokens: Vec<String>,
    pub cutoff: i32,
    pub quick_delete: QuickDelete,
}
impl NotificationSettings {
    pub fn read(store: &Store) -> Self {
        let text = |key: &str, fallback: &str| match store.get(key) { Some(Value::Text(value)) => value.clone(), _ => fallback.to_owned() };
        Self {
            quiet_time_starts: text("quietTimeStarts", "21:00"),
            quiet_time_ends: text("quietTimeEnds", "7:00"),
            action_tokens: text(ORDER_KEY, "reply,mark_as_read,delete,star,archive,spam").split(',').map(str::trim).filter(|s| !s.is_empty()).map(str::to_owned).collect(),
            cutoff: match store.get(CUTOFF_KEY) { Some(Value::Int(value)) => *value, _ => 3 },
            quick_delete: QuickDelete::parse(&text("notificationQuickDelete", "ALWAYS")).unwrap_or(QuickDelete::Always),
        }
    }
    pub fn encoded(&self) -> Store {
        let mut output = Store::new();
        for (key, value) in [("quietTimeStarts", self.quiet_time_starts.clone()), ("quietTimeEnds", self.quiet_time_ends.clone()), (ORDER_KEY, self.action_tokens.join(",")), ("notificationQuickDelete", self.quick_delete.wire().to_owned()), ("lockScreenNotificationVisibility", "MESSAGE_COUNT".to_owned())] { output.insert(key.to_owned(), Value::Text(value)); }
        output.insert(CUTOFF_KEY.to_owned(), Value::Int(self.cutoff));
        for (key, value) in [("quietTimeEnabled", false), ("notificationDuringQuietTimeEnabled", true), ("isSummaryDeleteActionEnabled", true), ("showContactPictureInNotification", true)] { output.insert(key.to_owned(), Value::Bool(value)); }
        output
    }
    pub fn editor(&self) -> OrderEditor { OrderEditor::new(&self.action_tokens.join(","), self.cutoff) }
    pub fn apply_order(&mut self, commit: &OrderCommit) {
        self.action_tokens = commit.actions.iter().map(|a| a.token().to_owned()).collect();
        self.cutoff = commit.cutoff as i32;
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Row { Action(Action), Cutoff }
impl Row {
    pub const fn key(self) -> &'static str { match self { Self::Action(Action::Reply) => "action:reply", Self::Action(Action::MarkAsRead) => "action:mark_as_read", Self::Action(Action::Delete) => "action:delete", Self::Action(Action::Star) => "action:star", Self::Action(Action::Archive) => "action:archive", Self::Action(Action::Spam) => "action:spam", Self::Cutoff => "cutoff" } }
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderCommit { pub actions: Vec<Action>, pub cutoff: usize }
const ROW_COUNT: usize = Action::ALL.len() + 1;
const ROW_BITS: usize = ROW_COUNT * 3;
const NO_DRAG: u32 = 7;
const MOVED: u32 = 1 << (ROW_BITS + 3);
pub const ORDER_COMMIT: u32 = MOVED << 1;
const FRAME_MASK: u32 = ORDER_COMMIT - 1;

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderEditor { rows: [Row; ROW_COUNT], cutoff: usize, dragged: Option<Row>, drag_moved: bool }
impl OrderEditor {
    pub fn new(raw: &str, saved_cutoff: i32) -> Self {
        let actions = normalize_order(raw).try_into().expect("complete notification catalog");
        Self::from_actions(actions, saved_cutoff)
    }
    fn from_actions(actions: [Action; ROW_COUNT - 1], saved_cutoff: i32) -> Self {
        // Preserve an old oversized cutoff in the initial snapshot, as the Kotlin controller does.
        let cutoff = (saved_cutoff.max(0) as usize).min(actions.len());
        let mut rows = [Row::Cutoff; ROW_COUNT];
        for (index, action) in actions.into_iter().enumerate() {
            rows[index + usize::from(index >= cutoff)] = Row::Action(action);
        }
        Self { rows, cutoff, dragged: None, drag_moved: false }
    }
    pub fn rows(&self) -> &[Row] { &self.rows }
    pub fn cutoff(&self) -> usize { self.cutoff }
    pub fn dragged(&self) -> Option<Row> { self.dragged }
    pub fn snapshot(&self) -> OrderCommit { OrderCommit { actions: self.rows.iter().filter_map(|r| match r { Row::Action(a) => Some(*a), Row::Cutoff => None }).collect(), cutoff: self.cutoff } }
    /// Changing/ending a drag emits precisely one commit if that drag moved.
    pub fn select_drag(&mut self, row: Option<Row>) -> Option<OrderCommit> {
        self.change_drag(row).then(|| self.snapshot())
    }
    fn change_drag(&mut self, row: Option<Row>) -> bool {
        if self.dragged == row { return false; }
        let commit = self.drag_moved;
        self.dragged = row;
        self.drag_moved = false;
        commit
    }
    pub fn can_move(&self, row: Row, delta: i32) -> bool {
        self.indices(row, delta).is_some_and(|(from, to)| self.admits(from, to))
    }
    pub fn move_step(&mut self, row: Row, delta: i32) -> Option<OrderCommit> {
        self.apply_step(row, delta).then(|| self.snapshot())
    }
    fn apply_step(&mut self, row: Row, delta: i32) -> bool {
        if self.dragged.is_some() { return false; }
        self.indices(row, delta).is_some_and(|(from, to)| self.move_row(from, to))
    }
    pub fn move_dragged_to(&mut self, target: usize) -> bool {
        let Some(row) = self.dragged else { return false; };
        let Some(from) = self.rows.iter().position(|r| *r == row) else { return false; };
        let moved = self.move_row(from, target);
        self.drag_moved |= moved;
        moved
    }
    /// Rebinding authoritative state retires any in-flight gesture without committing it.
    pub fn rebind(&mut self, raw: &str, cutoff: i32) { *self = Self::new(raw, cutoff); }
    fn indices(&self, row: Row, delta: i32) -> Option<(usize, usize)> {
        let from = self.rows.iter().position(|r| *r == row)?;
        let to = (from as i64).checked_add(i64::from(delta))?;
        (to >= 0 && to < self.rows.len() as i64).then_some((from, to as usize))
    }
    fn admits(&self, from: usize, to: usize) -> bool {
        from < self.rows.len() && to < self.rows.len() && from != to && (from != self.cutoff || to <= MAX_VISIBLE_ACTIONS)
    }
    fn rotate(&mut self, from: usize, to: usize) {
        if from < to {
            self.rows[from..=to].rotate_left(1);
        } else if to < from {
            self.rows[to..=from].rotate_right(1);
        }
    }
    fn move_row(&mut self, from: usize, to: usize) -> bool {
        if !self.admits(from, to) { return false; }
        let previous_cutoff = self.cutoff;
        let previous_last = previous_cutoff.checked_sub(1).map(|i| self.rows[i]);
        self.rotate(from, to);
        self.cutoff = self.rows.iter().position(|r| *r == Row::Cutoff).unwrap();
        if (to..from).contains(&previous_cutoff) && self.cutoff > MAX_VISIBLE_ACTIONS {
            if let Some(index) = self.rows[..self.cutoff].iter().position(|r| Some(*r) == previous_last) {
                self.rotate(index, self.cutoff);
                self.cutoff -= 1;
            }
        }
        if self.cutoff > MAX_VISIBLE_ACTIONS {
            self.rotate(self.cutoff, MAX_VISIBLE_ACTIONS);
            self.cutoff = MAX_VISIBLE_ACTIONS;
        }
        true
    }

    fn frame(&self) -> u32 {
        let mut state = self.dragged.map_or(NO_DRAG, Row::id) << ROW_BITS;
        if self.drag_moved { state |= MOVED; }
        for (index, row) in self.rows.iter().enumerate() {
            state |= row.id() << (3 * index);
        }
        state
    }

    fn read_frame(state: u32) -> Option<Self> {
        if state & !FRAME_MASK != 0 { return None; }
        let mut rows = [Row::Cutoff; ROW_COUNT];
        let mut seen = 0;
        for (index, slot) in rows.iter_mut().enumerate() {
            let id = (state >> (3 * index)) & 7;
            if seen & (1 << id) != 0 { return None; }
            seen |= 1 << id;
            *slot = Row::from_id(id)?;
        }
        let cutoff = rows.iter().position(|row| *row == Row::Cutoff)?;
        let selected = (state >> ROW_BITS) & 7;
        let dragged = if selected == NO_DRAG { None } else { Some(Row::from_id(selected)?) };
        let drag_moved = state & MOVED != 0;
        if drag_moved && dragged.is_none() { return None; }
        Some(Self { rows, cutoff, dragged, drag_moved })
    }
}

impl Row {
    /// The matching Android NotificationAction native ID, not its enum ordinal.
    fn id(self) -> u32 {
        match self {
            Self::Cutoff => 0,
            Self::Action(Action::Reply) => 1,
            Self::Action(Action::MarkAsRead) => 2,
            Self::Action(Action::Delete) => 3,
            Self::Action(Action::Star) => 4,
            Self::Action(Action::Archive) => 5,
            Self::Action(Action::Spam) => 6,
        }
    }

    fn from_id(id: u32) -> Option<Self> {
        Some(match id {
            0 => Self::Cutoff,
            1..=6 => Self::Action(Action::ALL[id as usize - 1]),
            _ => return None,
        })
    }
}

/// Android handoff: seven 3-bit rows, a 3-bit optional drag ID, and a dirty bit.
/// All changes are stack-bound. The commit bit belongs only to the returned receipt,
/// not the next state: hosts install that state before calling their preference owner.
pub fn order_event(state: u32, operation: i32, row: i32, value: i32) -> u32 {
    const ACTION_BITS: usize = (ROW_COUNT - 1) * 3;
    if operation == 0 {
        if state >> ACTION_BITS != 0 { return 0; }
        let mut actions = [Action::Reply; ROW_COUNT - 1];
        let mut seen = 0;
        for (index, slot) in actions.iter_mut().enumerate() {
            let id = (state >> (3 * index)) & 7;
            if seen & (1 << id) != 0 { return 0; }
            seen |= 1 << id;
            let Some(Row::Action(action)) = Row::from_id(id) else { return 0; };
            *slot = action;
        }
        return OrderEditor::from_actions(actions, value).frame();
    }
    let Some(mut editor) = OrderEditor::read_frame(state) else { return 0; };
    let target = || Row::from_id(row as u32);
    let commit = match operation {
        1 => editor.change_drag(if row == NO_DRAG as i32 { None } else {
            let Some(row) = target() else { return 0; };
            Some(row)
        }),
        2 => {
            if value < 0 || !editor.move_dragged_to(value as usize) { return 0; }
            false
        }
        3 => {
            let Some(row) = target() else { return 0; };
            if !editor.apply_step(row, value) { return 0; }
            true
        }
        4 => return u32::from(target().is_some_and(|row| editor.can_move(row, value))),
        _ => return 0,
    };
    editor.frame() | if commit { ORDER_COMMIT } else { 0 }
}

#[cfg(test)]
mod order_tests {
    use super::*;

    const ORDER: u32 = 1 | (5 << 3) | (2 << 6) | (6 << 9) | (4 << 12) | (3 << 15);

    #[test]
    fn frame_select_move_drop_and_replay_are_exact() {
        let initial = order_event(ORDER, 0, 0, 3);
        let selected = order_event(initial, 1, 6, 0);
        let moved = order_event(selected, 2, 0, 3);
        let editor = OrderEditor::read_frame(moved).unwrap();
        assert_eq!(editor.cutoff(), 3);
        assert_eq!(editor.snapshot().actions, [
            Action::Reply, Action::Archive, Action::Spam, Action::MarkAsRead, Action::Star, Action::Delete,
        ]);
        assert_eq!(order_event(moved, 3, 4, -1), 0);
        let settled = order_event(moved, 1, 7, 0);
        assert_eq!(settled & ORDER_COMMIT, ORDER_COMMIT);
        let normalized = settled & FRAME_MASK;
        assert_eq!(order_event(normalized, 1, 7, 0), normalized);
        assert_eq!(order_event(settled, 1, 7, 0), 0);
    }

    #[test]
    fn wire_preserves_oversized_cutoff_until_first_accepted_move_and_rejects_bad_frames() {
        let initial = order_event(ORDER, 0, 0, i32::MAX);
        assert_eq!(OrderEditor::read_frame(initial).unwrap().cutoff(), 6);
        assert_eq!(order_event(initial, 4, 0, -1), 0);
        assert_eq!(order_event(initial, 3, 0, -1), 0);
        let moved = order_event(initial, 3, 5, -1);
        assert_eq!(OrderEditor::read_frame(moved & FRAME_MASK).unwrap().cutoff(), 3);
        assert_eq!(order_event(0, 0, 0, 3), 0);
        assert_eq!(order_event(initial | MOVED, 1, 7, 0), 0);
    }
}
