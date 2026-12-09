//! Inline Forward from a complete single-part original. Eligibility belongs to
//! the accepted reader snapshot, not the current position of a toolbar button.
use crate::{App, draft::{DraftFields, DraftSession}, reader_load::ReadRequest,
    reader_navigation::ReaderVisit, store::ForwardSource};
use mail_backend::draft::{forward_subject, ReplyTarget};

pub(crate) enum ForwardState {
    Unavailable,
    // SQLite data_version is meaningful only on the UI Store that took it.
    Pending(i64),
    Ready(ReadRequest, i64, ForwardSource),
}

impl App {
    pub(crate) fn drawn_forward_visit(&self) -> Option<ReaderVisit> {
        let ForwardState::Ready(key, version, _) = &self.forward else { return None };
        if self.reader_header_key()? != *key || self.store.as_ref()?.published_page_version() != *version {
            return None;
        }
        Some(ReaderVisit { key: *key, file: self.source_file.clone()? })
    }

    pub(crate) fn forward_draft(&self, visit: &ReaderVisit, catalogs: &[&str],
        date: impl FnOnce(i64) -> Option<String>) -> Option<DraftSession> {
        let current = || self.drawn_forward_visit().as_ref() == Some(visit) && self.reader_page_current()
            && crate::draft::still_at(&visit.file, &self.profile).unwrap_or(false);
        if !current() { return None; }
        let ForwardState::Ready(_, _, source) = &self.forward else { return None };
        let headers = &source.headers;
        let sent = match headers.sent_ms {
            Some(ms) => Some(date(ms).filter(|s| !s.is_empty() && super::header::single_line(s))?),
            None => None,
        };
        let thread = match &source.message_id {
            // References is just the original Message-ID, never its prior chain.
            Some(id) => Some(ReplyTarget::from_stored(id.clone(), Some(String::new()))?),
            None => None,
        };
        let fields = DraftFields {
            subject: forward_subject(headers.subject.as_deref()),
            body: super::header::format(headers, self.body_text(), catalogs, sent.as_deref()),
            in_reply_to: thread,
            ..DraftFields::default()
        };
        current().then(|| DraftSession::forward(fields))
    }
}
