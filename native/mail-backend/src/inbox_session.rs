//! Portable committed-list controller. Hosts own queries and effects, never list identity.
//! A request is usable only for the visit and committed revision that produced it.
pub mod history;
pub mod identity;
pub mod loading;
pub mod publication;
pub mod projections;
pub mod remote_search;
pub mod scroll;
pub mod reader;
pub mod pager;
pub mod pending;
pub mod refiling;
pub mod overlay;
pub mod subject;
pub mod swipe;

use alloc::{collections::BTreeSet, vec, vec::Vec};

pub use crate::inbox_selection::{flag_order, publish_selection, row_action, swipe_effect, RowDecision, SwipeEffect};
use crate::inbox_selection::{self, Change};
use history::{History, Visit};
use identity::{Row, RowIdentity, RowIdRegistry};
use scroll::{ScrollAnchor, ScrollPosition};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Binding { pub visit: Visit, pub revision: u64 }
#[derive(Clone, Debug)]
pub struct ActionRequest { pub binding: Binding, pub targets: Vec<RowIdentity>, pub command: u32 }
#[derive(Clone, Debug)]
pub enum Effect {
    Render,
    Scroll(ScrollPosition),
    Open(RowIdentity),
    Execute(ActionRequest),
    Load(Visit),
    Exit,
}
#[derive(Clone, Copy, Debug)]
pub enum SelectionChange { Toggle(i64), Add(i64), Remove(i64), All, Clear }
#[derive(Clone, Debug)]
pub struct SavedSelection { pub grouped: bool, pub identities: Vec<RowIdentity> }

pub struct InboxSession<S> {
    history: History<S>,
    loading: loading::LoadingState,
    pub reader: reader::ReaderState,
    pub search: pending::SearchDraft,
    pub pending: pending::PendingActions,
    rows: Vec<Row>,
    registry: RowIdRegistry,
    selected: Vec<i64>,
    selected_messages: i32,
    grouped: bool,
    revision: u64,
    focused: Option<RowIdentity>,
    context: Option<ActionRequest>,
    anchor: Option<ScrollAnchor>,
    restore: Option<SavedSelection>,
    previous_views: Vec<(SavedSelection, Option<ScrollAnchor>, Option<RowIdentity>)>,
}

fn same(a: &RowIdentity, b: &RowIdentity, grouped: bool) -> bool {
    a.account == b.account && a.folder == b.folder && a.uid == b.uid &&
    a.database_id == b.database_id && a.uid_validity == b.uid_validity &&
    (!grouped || a.thread_root == b.thread_root)
}

impl<S> InboxSession<S> {
    pub fn new(scope: S) -> Self {
        Self { history: History::new(scope), loading: loading::LoadingState::default(), reader: reader::ReaderState::default(), search: pending::SearchDraft::default(), pending: pending::PendingActions::default(), rows: Vec::new(), registry: RowIdRegistry::default(),
            selected: Vec::new(), selected_messages: 0, grouped: false, revision: 0,
            focused: None, context: None, anchor: None, restore: None, previous_views: Vec::new() }
    }
    pub fn loading(&self) -> &loading::LoadingState { &self.loading }
    pub fn loading_mut(&mut self, visit: Visit) -> Option<&mut loading::LoadingState> {
        if self.history.accepts(visit) { Some(&mut self.loading) } else { None }
    }
    pub fn scope(&self) -> &S { self.history.scope() }
    pub fn binding(&self) -> Binding { Binding { visit: self.history.visit(), revision: self.revision } }
    pub fn rows(&self) -> &[Row] { &self.rows }
    pub fn selected_ids(&self) -> &[i64] { &self.selected }
    pub fn selected_message_count(&self) -> i32 { self.selected_messages }
    pub fn grouped(&self) -> bool { self.grouped }
    pub fn accepts(&self, binding: Binding) -> bool { self.binding() == binding }
    pub fn capture_scroll(&mut self, index: usize, offset_px: i32) {
        self.anchor = ScrollAnchor::capture(&self.rows, index, offset_px);
    }
    /// Input order is the existing inbox_sort owner's committed order. Never sort a partial query here.
    /// Duplicate exact action identities are rejected atomically; callers must not publish ambiguous rows.
    pub fn commit(&mut self, binding: Binding, mut rows: Vec<Row>, grouped: bool) -> Option<Vec<Effect>> {
        if !self.accepts(binding) { return None; }
        let revision = self.revision.checked_add(1)?;
        let mut identities = BTreeSet::new();
        for row in &mut rows {
            let mut key = row.identity.clone();
            if !grouped { key.thread_root = 0; }
            if !identities.insert(key.clone()) { return None; }
            row.id = self.registry.id_for(&key)?;
        }
        let position = self.anchor.as_ref().and_then(|a| {
            rows.iter().position(|row| same(&a.identity, &row.identity, grouped))
                .map(|index| ScrollPosition { index, offset_px: a.position.offset_px })
                .or_else(|| a.remap(&self.rows, &rows))
        });
        let previous_grouped = self.grouped;
        self.rows = rows;
        self.grouped = grouped;
        self.revision = revision;
        self.context = None;
        if let Some(saved) = self.restore.take() {
            self.selected = if saved.grouped == grouped { self.rows.iter().filter(|row|
                saved.identities.iter().any(|id| same(id, &row.identity, grouped)))
                .map(|row| row.id).collect() } else { Vec::new() };
            self.reduce(Change::Keep, grouped, None);
        } else { self.reduce(Change::Keep, previous_grouped, None); }
        if self.focused.as_ref().is_some_and(|id| !self.rows.iter().any(|r| same(id, &r.identity, grouped))) {
            self.focused = None;
        }
        let mut effects = vec![Effect::Render];
        if let Some(position) = position {
            self.anchor = ScrollAnchor::capture(&self.rows, position.index, position.offset_px);
            effects.push(Effect::Scroll(position));
        }
        Some(effects)
    }
    fn reduce(&mut self, change: Change, previous_grouped: bool, target: Option<i64>) {
        let selected: BTreeSet<_> = self.selected.iter().copied().collect();
        let mut packed = Vec::with_capacity(1 + self.rows.len() * 3);
        packed.push(0);
        for row in &self.rows {
            packed.extend([row.id, i64::from(row.thread_count), 1 |
                if selected.contains(&row.id) { 2 } else { 0 } |
                if target == Some(row.id) { 4 } else { 0 }]);
        }
        if let Some(end) = inbox_selection::reduce(change, self.grouped, previous_grouped, &mut packed, &[]) {
            self.selected_messages = packed[0] as i32;
            self.selected.clear(); self.selected.extend_from_slice(&packed[1..end]);
        }
    }
    pub fn select(&mut self, binding: Binding, change: SelectionChange) -> bool {
        if !self.accepts(binding) { return false; }
        let (change, target) = match change {
            SelectionChange::Toggle(id) => (Change::Toggle, Some(id)),
            SelectionChange::Add(id) => (Change::Add, Some(id)),
            SelectionChange::Remove(id) => (Change::Remove, Some(id)),
            SelectionChange::All => (Change::All, None),
            SelectionChange::Clear => { self.selected.clear(); (Change::Keep, None) },
        };
        self.context = None;
        self.reduce(change, self.grouped, target); true
    }
    pub fn save_selection(&self) -> SavedSelection {
        SavedSelection { grouped: self.grouped, identities: self.rows.iter()
            .filter(|r| self.selected.contains(&r.id)).map(|r| r.identity.clone()).collect() }
    }
    /// Host discards replayed cached query windows before invoking commit.
    pub fn restore_selection(&mut self, saved: SavedSelection) { self.restore = Some(saved); }
    pub fn activate(&mut self, binding: Binding, id: i64) -> Option<Effect> {
        if !self.accepts(binding) { return None; }
        let identity = self.rows.iter().find(|r| r.id == id)?.identity.clone();
        self.focused = Some(identity.clone());
        if !self.selected.is_empty() { self.select(binding, SelectionChange::Toggle(id)); Some(Effect::Render) }
        else { Some(Effect::Open(identity)) }
    }
    /// Facts are supplied by the account owner for each current selected row, including exact
    /// request-local account indexes in the upper 32 bits. Missing facts deny the entire action.
    pub fn action(&self, binding: Binding, command: u32, scope: u32, facts: &[(i64, u64)]) -> Option<ActionRequest> {
        if !self.accepts(binding) || command.count_ones() != 1 || command >= 4096 { return None; }
        let targets: Vec<_> = self.rows.iter().filter(|r| self.selected.contains(&r.id)).collect();
        let words: Option<Vec<_>> = targets.iter().map(|r| facts.iter().find(|(id, _)| *id == r.id).map(|(_, f)| *f)).collect();
        let allowed = inbox_selection::toolbar(scope, self.rows.len(), &words?);
        if allowed as u32 & command == 0 { return None; }
        Some(ActionRequest { binding, command, targets: targets.into_iter().map(|r| r.identity.clone()).collect() })
    }
    /// Context targets are tied to a committed binding, never a retained position.
    pub fn open_context(&mut self, binding: Binding, id: i64, command: u32) -> bool {
        if !self.accepts(binding) || command.count_ones() != 1 || command >= 4096 { return false; }
        let Some(row) = self.rows.iter().find(|row| row.id == id) else { return false; };
        self.context = Some(ActionRequest { binding, targets: vec![row.identity.clone()], command });
        true
    }
    pub fn take_context(&mut self) -> Option<ActionRequest> { self.context.take() }
    pub fn single_action(&self, binding: Binding, id: i64, command: u32, scope: u32, facts: u64) -> Option<ActionRequest> {
        if !self.accepts(binding) || command.count_ones() != 1 || command >= 4096 { return None; }
        let row = self.rows.iter().find(|r| r.id == id)?;
        if inbox_selection::toolbar(scope, 1, &[facts]) as u32 & command == 0 { return None; }
        Some(ActionRequest { binding, command, targets: vec![row.identity.clone()] })
    }
    /// Call after the host accepts dispatch into its confirmation or operation owner.
    pub fn did_dispatch(&mut self, binding: Binding, command: u32, command_mask: u32) -> bool {
        if !self.accepts(binding) || command.count_ones() != 1 || command_mask & command == 0 { return false; }
        if (command_mask >> 12) & command != 0 {
            self.selected.clear(); self.selected_messages = 0;
        }
        self.context = None;
        true
    }
    /// A permission lookup or confirmation never authorizes a later binding. The host must also
    /// revalidate its account/connection revisions immediately before executing an effect.
    pub fn authorize(&self, request: ActionRequest, currently_allowed: u32) -> Option<Effect> {
        if !self.accepts(request.binding) || request.targets.is_empty() ||
            request.command.count_ones() != 1 || currently_allowed & request.command == 0 ||
            !request.targets.iter().all(|id| self.rows.iter().any(|r| same(id, &r.identity, self.grouped))) { return None; }
        Some(Effect::Execute(request))
    }
    fn retire(&mut self) {
        self.loading.reset(false);
        self.reader = reader::ReaderState::default();
        self.pending.clear();
        self.rows.clear(); self.selected.clear(); self.selected_messages = 0;
        self.context = None; self.focused = None; self.anchor = None; self.restore = None;
    }
    pub fn enter(&mut self, scope: S) -> Effect { self.previous_views.push((self.save_selection(), self.anchor.clone(), self.focused.clone())); let visit = self.history.push(scope); self.retire(); Effect::Load(visit) }
    pub fn replace(&mut self, scope: S) -> Effect { self.previous_views.clear(); let visit = self.history.reset(scope); self.retire(); Effect::Load(visit) }
    pub fn can_go_back(&self) -> bool { self.history.can_go_back() }
    pub fn dismiss_transient(&mut self) -> Option<Effect> {
        if self.context.take().is_some() { return Some(Effect::Render); }
        if !self.selected.is_empty() { self.selected.clear(); self.selected_messages = 0; return Some(Effect::Render); }
        None
    }
    pub fn back(&mut self) -> Effect {
        if let Some(effect) = self.dismiss_transient() { return effect; }
        self.back_scope()
    }
    /// History-only Back for hosts whose focused pane owns transient dismissal.
    pub fn back_scope(&mut self) -> Effect {
        if let Some(visit) = self.history.back() { self.retire(); if let Some((selection, anchor, focus)) = self.previous_views.pop() { self.restore = Some(selection); self.anchor = anchor; self.focused = focus; } Effect::Load(visit) } else { Effect::Exit }
    }
}
