//! Identity and result of one offline read in the Qt helper.
use mail_reader_document::ReaderDocument;
use std::{fs::File, sync::Arc};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct ReadRequest {
    pub generation: u64,
    pub folder: i64,
    pub id: i64,
}

pub(crate) struct ReadResult {
    pub request: ReadRequest,
    /// File held by the checked worker connection, never reopened at delivery.
    pub source: Option<Arc<File>>,
    pub scene: Result<ReaderDocument, String>,
    pub reply: Option<crate::reply::Offer>,
    pub recipients: Option<crate::reader_envelope::CompactRecipients>,
    pub forward: Option<crate::store::ForwardSource>,
}
