//! Reader selection ownership and asynchronous load reducer. Platform executors
//! must return the complete request token; preloading never marks a message read.
use alloc::{string::String, vec, vec::Vec};
use crate::message_capability::{RefileAction, RefileActions};

pub mod command;
pub mod action_lease;
pub mod content;
pub mod delivery;
pub mod loader;
pub mod loading_feedback;
pub mod images;
pub mod presentation;
pub mod security_display;
pub mod preview;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MessageKey { pub account: String, pub folder: i64, pub uid: String, pub uid_validity: Option<u64>, pub database_id: Option<i64> }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Request { pub generation: u64, pub key: MessageKey }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Envelope {
    pub subject: String, pub sender: String, pub recipients: Vec<String>,
    pub read: bool, pub starred: bool, pub revision: u64,
    pub can_move: bool, pub can_copy: bool, pub outbox: bool,
    pub archive: Option<i64>, pub spam: Option<i64>,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Phase { Empty, Loading, Ready, Failed(String), Closed }
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Action { Reply, ReplyAll, Forward, Delete, Move(i64), Copy(i64), Archive, Spam, SetRead(bool), SetStarred(bool) }
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Effect {
    Cancel(Request), Load(Request), Preload(MessageKey),
    Execute { request: Request, revision: u64, action: Action },
    Close,
}
#[derive(Clone, Debug)]
pub enum Event {
    Select(MessageKey), Loaded(Request, Envelope),
    #[cfg(any(feature = "mime-structure", test))]
    Extracted(Request, Envelope, crate::reader_extract::Extraction), Failed(Request, String),
    Action(Action), Updated(Request, Envelope), OperationFailed(Request, String), Neighbors(Vec<MessageKey>), Navigate(isize), Retry, Close,
}
#[derive(Clone, Debug)]
pub struct ReaderSession {
    #[cfg(any(feature = "mime-structure", test))]
    pub extraction: Option<crate::reader_extract::Extraction>, pub operation_error: Option<String>, pub request: Option<Request>, pub envelope: Option<Envelope>, pub phase: Phase,
    neighbors: Vec<MessageKey>, generation: u64,
}
impl Default for ReaderSession {
    fn default() -> Self { Self { #[cfg(any(feature = "mime-structure", test))] extraction: None, operation_error: None, request: None, envelope: None, phase: Phase::Empty, neighbors: vec![], generation: 0 } }
}
impl ReaderSession {
    pub fn reduce(&mut self, event: Event) -> Vec<Effect> {
        match event {
            Event::Select(key) => self.select(key),
            #[cfg(any(feature = "mime-structure", test))]
            Event::Extracted(request, envelope, extraction) if self.request.as_ref() == Some(&request) && self.phase == Phase::Loading => {
                let effects = self.reduce(Event::Loaded(request, envelope));
                self.extraction = Some(extraction); effects
            }
            Event::Updated(request, envelope) if self.request.as_ref() == Some(&request) && self.phase == Phase::Ready => {
                if self.envelope.as_ref().is_some_and(|old| envelope.revision >= old.revision) {
                    self.envelope = Some(envelope); self.operation_error = None;
                }
                vec![]
            }
            Event::OperationFailed(request, error) if self.request.as_ref() == Some(&request) => {
                self.operation_error = Some(error); vec![]
            }
            Event::Loaded(request, envelope) if self.request.as_ref() == Some(&request) && self.phase == Phase::Loading => {
                self.phase = Phase::Ready;
                let effects = if !envelope.read { vec![Effect::Execute { request, revision: envelope.revision, action: Action::SetRead(true) }] } else { vec![] };
                self.envelope = Some(envelope);
                effects
            }
            Event::Failed(request, error) if self.request.as_ref() == Some(&request) && self.phase == Phase::Loading => {
                self.phase = Phase::Failed(error); vec![]
            }
            Event::Neighbors(keys) => { self.neighbors = keys; vec![] }
            Event::Navigate(delta) => {
                let index = self.request.as_ref().and_then(|r| self.neighbors.iter().position(|k| k == &r.key));
                let key = index.and_then(|i| i.checked_add_signed(delta)).and_then(|i| self.neighbors.get(i)).cloned();
                key.map(|k| self.select(k)).unwrap_or_default()
            }
            Event::Retry => self.request.clone().map(|r| self.select(r.key)).unwrap_or_default(),
            Event::Action(action) => {
                let (Some(request), Some(envelope)) = (&self.request, &self.envelope) else { return vec![] };
                if self.phase != Phase::Ready { return vec![]; }
                let caps = RefileActions::for_message(envelope.can_move && !envelope.outbox, envelope.can_copy && !envelope.outbox, request.key.folder, envelope.archive, envelope.spam);
                let allowed = match action {
                    Action::Move(folder) => folder != request.key.folder && caps.allows(RefileAction::Move),
                    Action::Copy(folder) => folder != request.key.folder && caps.allows(RefileAction::Copy),
                    Action::Archive => caps.allows(RefileAction::Archive),
                    Action::Spam => caps.allows(RefileAction::Spam),
                    _ => true,
                };
                if allowed { vec![Effect::Execute { request: request.clone(), revision: envelope.revision, action }] } else { vec![] }
            }
            Event::Close => {
                let mut effects: Vec<_> = self.request.take().map(Effect::Cancel).into_iter().collect();
                #[cfg(any(feature = "mime-structure", test))]
        { self.extraction = None; } self.envelope = None; self.operation_error = None; self.phase = Phase::Closed; effects.push(Effect::Close); effects
            }
            _ => vec![],
        }
    }
    fn select(&mut self, key: MessageKey) -> Vec<Effect> {
        let Some(generation) = self.generation.checked_add(1) else {
            self.phase = Phase::Failed("Reader request space exhausted".into()); return vec![];
        };
        self.generation = generation;
        self.operation_error = None;
        let mut effects: Vec<_> = self.request.take().map(Effect::Cancel).into_iter().collect();
        let request = Request { generation, key };
        self.request = Some(request.clone()); #[cfg(any(feature = "mime-structure", test))]
        { self.extraction = None; } self.envelope = None; self.phase = Phase::Loading;
        effects.push(Effect::Load(request)); effects
    }
}
