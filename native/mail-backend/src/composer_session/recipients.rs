//! Recipient presenter state. Parsing and contact/provider queries return data;
//! neither membership nor validation waits for contact metadata.
use alloc::{string::String, vec::Vec};
use crate::compose_recipients::{RecipientEditor, RecipientEntry, RecipientField};

#[derive(Clone, Copy, Default, PartialEq, Eq)]
pub struct Rows { pub cc: bool, pub bcc: bool }
impl Rows { pub fn expander(self) -> bool { !self.cc || !self.bcc } }
pub use crate::compose_recipients::RecipientError;
#[derive(Clone)]
pub struct RecipientSnapshot {
    pub editor: RecipientEditor,
    pub rows: Rows,
    pub force_rows: bool,
    pub reply_needs_destination: bool,
    pub automatic_bcc: Vec<String>,
    pub removed_defaults: Vec<String>,
}
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct ContactTicket { generation: u64, field: RecipientField }

pub struct RecipientState {
    state: RecipientSnapshot,
    defaults: Vec<RecipientEntry>,
    started: bool,
    generation: u64,
    closed: bool,
}
impl Default for RecipientState { fn default() -> Self { Self::new() } }
impl RecipientState {
    pub fn new() -> Self {
        Self::restore(RecipientSnapshot { editor: RecipientEditor::default(), rows: Rows::default(),
            force_rows: false, reply_needs_destination: false, automatic_bcc: Vec::new(), removed_defaults: Vec::new() })
    }
    pub fn restore(state: RecipientSnapshot) -> Self {
        Self { state, defaults: Vec::new(), started: false, generation: 0, closed: false }
    }
    pub fn snapshot(&self) -> RecipientSnapshot { self.state.clone() }
    pub fn editor(&self) -> &RecipientEditor { &self.state.editor }
    pub fn rows(&self) -> Rows { self.state.rows }
    pub fn focus(&mut self, field: RecipientField) { self.state.editor.focus(field); }
    pub fn expand(&mut self) { self.state.rows = Rows { cc: true, bcc: true }; }
    pub fn reply_all(&mut self) { self.state.force_rows = true; self.expand(); }
    pub fn require_explicit_destination(&mut self) { self.state.reply_needs_destination = true; }
    pub fn initialize_reply(&mut self, to: Vec<RecipientEntry>, cc: Vec<RecipientEntry>, all: bool) {
        self.state.reply_needs_destination = to.is_empty() && cc.is_empty();
        if all { self.reply_all(); }
        self.add(RecipientField::To, to);
        self.add(RecipientField::Cc, cc);
    }
    pub fn continue_as_new(&mut self) {
        *self.state.editor.edit(RecipientField::To) = Default::default();
        *self.state.editor.edit(RecipientField::Cc) = Default::default();
        self.require_explicit_destination();
    }
    pub fn leave(&mut self) {
        if self.state.force_rows { return; }
        self.state.rows.cc &= self.editor().field(RecipientField::Cc).has_content();
        self.state.rows.bcc &= self.editor().field(RecipientField::Bcc).has_content();
        self.state.editor.rows_changed(self.state.rows.cc, self.state.rows.bcc);
    }
    pub fn show_error(&mut self, error: RecipientError) {
        match error {
            RecipientError::Incomplete(RecipientField::Cc) => self.state.rows.cc = true,
            RecipientError::Incomplete(RecipientField::Bcc) => self.state.rows.bcc = true,
            _ => (),
        }
    }
    pub fn set_pending(&mut self, field: RecipientField, value: String) -> bool {
        if self.closed || self.editor().field(field).pending() == value { return false; }
        self.state.editor.edit(field).set_pending(value); true
    }
    /// Completion is atomic and bound to the exact text parsed by the native
    /// address parser. Empty/failed or stale completions never consume input.
    pub fn complete(&mut self, field: RecipientField, expected: &str, entries: Vec<RecipientEntry>) -> bool {
        if self.closed || entries.is_empty() || self.editor().field(field).pending() != expected { return false; }
        if entries.iter().any(|entry| !entry.address.is_ascii()) { return false; }
        self.state.editor.edit(field).set_pending(String::new());
        self.add(field, entries);
        true
    }
    pub fn add(&mut self, field: RecipientField, entries: Vec<RecipientEntry>) -> bool {
        if self.closed || entries.is_empty() { return false; }
        if field == RecipientField::Cc { self.state.rows.cc = true; }
        if field == RecipientField::Bcc {
            self.state.rows.bcc = true;
            return self.state.editor.edit(field).admit_bcc(
                &mut self.state.automatic_bcc, &[], crate::compose_recipients::bcc::Input::Explicit(entries));
        }
        let mut changed = false;
        for entry in entries {
            changed |= self.state.editor.edit(field).insert(entry);
        }
        changed
    }
    pub fn remove(&mut self, field: RecipientField, index: usize) -> bool {
        if self.closed { return false; }
        let Some(entry) = self.state.editor.edit(field).remove(index) else { return false; };
        if field == RecipientField::Bcc {
            self.state.automatic_bcc.retain(|address| *address != entry.address);
            if self.defaults.iter().any(|default| default.address == entry.address) && !self.state.removed_defaults.contains(&entry.address) {
                self.state.removed_defaults.push(entry.address);
            }
        }
        true
    }
    pub fn replace(&mut self, field: RecipientField, index: usize, entry: RecipientEntry) -> bool {
        !self.closed && self.state.editor.edit(field).replace(index, entry)
    }
    /// Initial restoration supplies defaults without deleting restored automatic
    /// recipients. Account switches instead retire only auto-added membership.
    pub fn configure_defaults(&mut self, defaults: Vec<RecipientEntry>) { self.defaults = defaults; }
    pub fn switch_account(&mut self, defaults: Vec<RecipientEntry>) {
        let previous = core::mem::take(&mut self.state.automatic_bcc);
        let bcc = self.state.editor.edit(RecipientField::Bcc);
        bcc.retire_defaults(previous);
        self.state.removed_defaults.clear();
        self.defaults = defaults;
        if self.state.force_rows { self.expand(); }
        if self.started { self.admit_defaults(); }
    }
    pub fn start_defaults(&mut self) {
        if self.started || self.closed { return; }
        self.started = true;
        self.admit_defaults();
    }
    fn admit_defaults(&mut self) {
        self.state.editor.edit(RecipientField::Bcc).admit_bcc(
            &mut self.state.automatic_bcc, &self.state.removed_defaults, crate::compose_recipients::bcc::Input::Defaults(&self.defaults));
    }
    /// Called after attempted completion of all three fields. Bcc's historical
    /// validation is pending-text only; To/Cc additionally reject unresolved tokens.
    pub fn validate_send(&self) -> Result<(), RecipientError> {
        self.validate(true, false)
    }
    pub fn validate_draft(&self, is_reply: bool) -> Result<(), RecipientError> {
        self.validate(false, is_reply)
    }
    fn validate(&self, sending: bool, reply: bool) -> Result<(), RecipientError> {
        use crate::compose_recipients::{check, unresolved};
        let fields = [RecipientField::To, RecipientField::Cc, RecipientField::Bcc]
            .map(|field| self.editor().field(field));
        check(sending, reply, self.state.reply_needs_destination,
            fields.map(|f| !f.tokens().is_empty()), fields.map(|f| sending && has_pending(f.pending())),
            |field, complete| fields[field as usize].tokens().iter()
                .any(|entry| unresolved(entry.address.encode_utf16(), complete)))
    }
    pub fn contact_ticket(&self) -> Option<ContactTicket> {
        (!self.closed).then_some(ContactTicket { generation: self.generation, field: self.editor().last_focused() })
    }
    /// Android picks the first available address. A picker result stays bound to
    /// its original field, not whichever field happens to have focus on return.
    pub fn contact_result(&mut self, ticket: ContactTicket, entries: Vec<RecipientEntry>) -> Result<bool, RecipientError> {
        let current = !self.closed && ticket.generation == self.generation;
        let Some(entry) = crate::compose_recipients::contacts::picked(current, entries)? else {
            return Ok(false);
        };
        Ok(self.add(ticket.field, alloc::vec![entry]))
    }
    pub fn close(&mut self) { self.closed = true; self.generation = self.generation.wrapping_add(1); }
}
fn has_pending(text: &str) -> bool {
    !text.is_empty() && !text.strip_prefix('+').is_some_and(|digits| !digits.is_empty() && digits.bytes().all(|byte| byte.is_ascii_digit()))
}
