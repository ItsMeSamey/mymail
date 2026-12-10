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
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderEditor { rows: Vec<Row>, cutoff: usize, dragged: Option<Row>, drag_moved: bool }
impl OrderEditor {
    pub fn new(raw: &str, saved_cutoff: i32) -> Self {
        let mut rows: Vec<_> = normalize_order(raw).into_iter().map(Row::Action).collect();
        // Preserve an old oversized cutoff in the initial snapshot, as the Kotlin controller does.
        let cutoff = (saved_cutoff.max(0) as usize).min(rows.len());
        rows.insert(cutoff, Row::Cutoff);
        Self { rows, cutoff, dragged: None, drag_moved: false }
    }
    pub fn rows(&self) -> &[Row] { &self.rows }
    pub fn cutoff(&self) -> usize { self.cutoff }
    pub fn dragged(&self) -> Option<Row> { self.dragged }
    pub fn snapshot(&self) -> OrderCommit { OrderCommit { actions: self.rows.iter().filter_map(|r| match r { Row::Action(a) => Some(*a), Row::Cutoff => None }).collect(), cutoff: self.cutoff } }
    /// Changing/ending a drag emits precisely one commit if that drag moved.
    pub fn select_drag(&mut self, row: Option<Row>) -> Option<OrderCommit> {
        if self.dragged == row { return None; }
        let commit = self.drag_moved.then(|| self.snapshot());
        self.dragged = row.filter(|r| self.rows.contains(r));
        self.drag_moved = false;
        commit
    }
    pub fn can_move(&self, row: Row, delta: i32) -> bool {
        self.indices(row, delta).is_some_and(|(from, to)| self.admits(from, to))
    }
    pub fn move_step(&mut self, row: Row, delta: i32) -> Option<OrderCommit> {
        if self.dragged.is_some() { return None; }
        let (from, to) = self.indices(row, delta)?;
        self.move_row(from, to).then(|| self.snapshot())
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
    fn move_row(&mut self, from: usize, to: usize) -> bool {
        if !self.admits(from, to) { return false; }
        let previous_cutoff = self.cutoff;
        let previous_last = previous_cutoff.checked_sub(1).map(|i| self.rows[i]);
        let row = self.rows.remove(from);
        self.rows.insert(to, row);
        self.cutoff = self.rows.iter().position(|r| *r == Row::Cutoff).unwrap();
        if (to..from).contains(&previous_cutoff) && self.cutoff > MAX_VISIBLE_ACTIONS {
            if let Some(index) = self.rows[..self.cutoff].iter().position(|r| Some(*r) == previous_last) {
                let kicked = self.rows.remove(index);
                self.cutoff -= 1;
                self.rows.insert(self.cutoff + 1, kicked);
            }
        }
        if self.cutoff > MAX_VISIBLE_ACTIONS {
            self.rows.remove(self.cutoff);
            self.rows.insert(MAX_VISIBLE_ACTIONS, Row::Cutoff);
            self.cutoff = MAX_VISIBLE_ACTIONS;
        }
        true
    }
}
