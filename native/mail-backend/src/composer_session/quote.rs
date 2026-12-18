//! Quote interaction owner. Source extraction/rendering is supplied as a receipt;
//! stale extraction must never replace an edited or restored quote.
use alloc::vec::Vec;
use crate::compose_presentation::{QuoteState, QuoteMode, QuoteStyle, QuoteFormat, QuoteHtml};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct QuoteTicket(u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuoteError { MissingSource, SourceUnavailable, GenerationFailed }
pub struct GeneratedQuote {
    pub mode: QuoteMode,
    pub style: QuoteStyle,
    pub format: QuoteFormat,
    pub html: Option<QuoteHtml>,
    pub plain: Vec<u16>,
    pub hides_zone: bool,
}
pub struct QuoteSession {
    state: QuoteState,
    generation: u64,
    pending: Option<QuoteTicket>,
    source_available: bool,
    error: Option<QuoteError>,
}
/// Serializable process-recreation content. Source ownership and outstanding
/// extraction callbacks are deliberately not resumed from this snapshot.
pub struct QuoteSnapshot {
    pub mode: QuoteMode,
    pub style: QuoteStyle,
    pub format: QuoteFormat,
    pub html: Option<QuoteHtml>,
    pub plain: Vec<u16>,
    pub force_plain: bool,
    pub error: Option<QuoteError>,
    pub generation: u64,
}
impl QuoteSession {
    pub fn new(state: QuoteState) -> Self {
        Self { state, generation: 0, pending: None, source_available: false, error: None }
    }
    pub fn state(&self) -> &QuoteState { &self.state }
    pub fn error(&self) -> Option<QuoteError> { self.error }
    pub fn pending(&self) -> Option<QuoteTicket> { self.pending }
    pub fn snapshot(&self) -> QuoteSnapshot {
        QuoteSnapshot {
            mode: self.state.mode(), style: self.state.style(), format: self.state.format(),
            html: self.state.html().map(|html| QuoteHtml {
                source: html.source.clone(), header: html.header, footer: html.footer,
            }),
            plain: self.state.plain().to_vec(), force_plain: self.state.force_plain(),
            error: self.error, generation: self.generation,
        }
    }
    /// Retaining the live session by move keeps pending extraction intact.
    /// Recreation instead invalidates tickets and makes the saved quote
    /// user-owned, so changed date settings cannot regenerate edited content.
    pub fn from_snapshot(saved: QuoteSnapshot) -> Self {
        Self {
            state: QuoteState::restore(saved.mode, saved.style, saved.format,
                saved.html, saved.plain, saved.force_plain),
            generation: saved.generation.checked_add(1).expect("quote generation exhausted"),
            pending: None, source_available: false, error: saved.error,
        }
    }
    pub fn set_source_available(&mut self, available: bool) {
        self.source_available = available;
        if !available { self.invalidate(); }
    }
    fn invalidate(&mut self) {
        self.generation = self.generation.checked_add(1).expect("quote generation exhausted");
        self.pending = None;
    }
    /// Also used for initial source loading. The owner holds the actual source
    /// reference; no message content or account identifier is logged here.
    pub fn request_generation(&mut self) -> Result<QuoteTicket, QuoteError> {
        if !self.source_available { return Err(QuoteError::SourceUnavailable); }
        self.invalidate();
        let ticket = QuoteTicket(self.generation);
        self.pending = Some(ticket);
        self.error = None;
        Ok(ticket)
    }
    pub fn request_plain_edit(&mut self) -> Result<Option<QuoteTicket>, QuoteError> {
        if !self.source_available { return Err(QuoteError::MissingSource); }
        if !self.state.begin_plain_edit() { return Ok(None); }
        self.request_generation().map(Some)
    }
    pub fn request_date_refresh(&mut self, hides_zone: bool) -> Result<Option<QuoteTicket>, QuoteError> {
        if !self.state.needs_date_refresh(hides_zone) { return Ok(None); }
        self.request_generation().map(Some)
    }
    pub fn complete(&mut self, ticket: QuoteTicket, result: Result<GeneratedQuote, QuoteError>) -> bool {
        if self.pending != Some(ticket) { return false; }
        self.pending = None;
        match result {
            Ok(value) => {
                self.state.set_generated(value.mode, value.style, value.format, value.html, value.plain, value.hides_zone);
                self.error = None;
            }
            Err(error) => self.error = Some(error),
        }
        true
    }
    /// Return value tells the containing composer to mark its draft dirty and
    /// recompute message format. Hidden HTML remains available for draft saving.
    pub fn set_visible(&mut self, visible: bool) -> bool {
        let changed = self.state.set_visible(visible);
        if changed { self.invalidate(); }
        changed
    }
    pub fn edit_plain(&mut self, text: Vec<u16>) -> bool {
        let changed = self.state.edit_plain(text);
        if changed { self.invalidate(); }
        changed
    }
    pub fn restore(&mut self, state: QuoteState) {
        self.invalidate();
        self.state = state;
        self.error = None;
    }
}
