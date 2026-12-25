//! Owned reader attachment metadata translated from the current message view.
//! Provider and mail-store objects are represented by opaque, owner-scoped
//! handles; the platform must resolve these again before using them.

use alloc::{string::String, vec::Vec};

use super::presentation::{
    AttachmentCardKind, ReaderAttachment as PresentationAttachment, ReaderAttachments,
};

/// Android distinguishes inline bytes from a downloaded provider image.
/// Both map to the same card on desktop. No platform objects cross this wire.
#[repr(i32)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CardSource { File, InlineFile, Image, InlineImage, Unavailable }

pub const fn card_source(unavailable: bool, image: bool, downloaded: bool, inline: bool) -> CardSource {
    if unavailable { CardSource::Unavailable }
    else if image && downloaded { CardSource::Image }
    else if image && inline { CardSource::InlineImage }
    else if inline { CardSource::InlineFile }
    else { CardSource::File }
}

/// One occurrence within a reader owner, not a filename, URI, or list index.
#[derive(Clone, PartialEq, Eq)]
pub struct ReaderAttachment {
    pub identity: u64,
    pub filename: Option<String>,
    pub mime_type: Option<String>,
    /// Decoded size when known; the reader uses -1 for unknown size.
    pub size: i64,
    /// Present when the host has a validated nonempty reader content URI.
    /// Intern canonical URI identities within the reader generation: identical
    /// URIs must share this token, while distinct row occurrences keep distinct
    /// `identity` values. Presence does not imply downloaded/readable content.
    pub source: Option<u64>,
    /// The original store part handle, if any.
    pub part: Option<u64>,
    pub inline: bool,
    /// The adapter's MIME + filename image support check.
    pub supported_image: bool,
    pub downloaded: bool,
    /// Distinct from a not-yet-downloaded part: for example, decrypted content
    /// that failed to export and cannot be fetched again as a stored part.
    pub unavailable: bool,
}

impl ReaderAttachment {
    pub fn has_reader_actions(&self) -> bool {
        super::presentation::has_reader_actions(self.unavailable, self.source.is_some())
    }

    pub fn can_save_to_directory(&self) -> bool {
        !self.inline && self.has_reader_actions()
    }

    pub const fn card_kind(&self) -> AttachmentCardKind {
        match card_source(self.unavailable, self.supported_image, self.downloaded, self.inline) {
            CardSource::Image | CardSource::InlineImage => AttachmentCardKind::Image,
            CardSource::File | CardSource::InlineFile => AttachmentCardKind::File,
            CardSource::Unavailable => AttachmentCardKind::Unavailable,
        }
    }

    pub fn presentation(&self) -> PresentationAttachment<'_> {
        PresentationAttachment {
            name: self.filename.as_deref(),
            size: self.size,
            inline: self.inline,
            has_reader_actions: self.has_reader_actions(),
        }
    }
}

/// The two groups belong to the same mounted reader owner. The extra group
/// represents locked attachments; it must not contribute targets to Save All.
#[derive(Clone, PartialEq, Eq)]
pub struct ReaderAttachmentSnapshot {
    pub owner: u64,
    pub ordinary: Vec<ReaderAttachment>,
    pub extra: Vec<ReaderAttachment>,
}

/// Borrowed metadata adapted once for the existing summary and sheet policy.
/// Row order and indices still refer to the two original snapshot lists.
pub struct ReaderAttachmentPresentation<'a> {
    rows: Vec<PresentationAttachment<'a>>,
    ordinary_len: usize,
}

impl ReaderAttachmentPresentation<'_> {
    /// Reuse this view for count, summary, sheet rows and Save All visibility.
    pub fn view(&self) -> ReaderAttachments<'_> {
        let (ordinary, extra) = self.rows.split_at(self.ordinary_len);
        ReaderAttachments { ordinary, extra }
    }
}

impl ReaderAttachmentSnapshot {
    /// No metadata strings are copied; the row buffer holds views of them.
    pub fn presentation(&self) -> ReaderAttachmentPresentation<'_> {
        let mut rows = Vec::with_capacity(self.ordinary.len() + self.extra.len());
        rows.extend(
            self.ordinary.iter().chain(&self.extra).map(ReaderAttachment::presentation),
        );
        ReaderAttachmentPresentation { rows, ordinary_len: self.ordinary.len() }
    }

    /// Resolve an identity against both lists. A malformed duplicate is never
    /// resolved, even if one occurrence is inline or otherwise unavailable.
    /// The returned flag indicates membership in the locked/extra group.
    pub fn attachment(&self, identity: u64) -> Option<(&ReaderAttachment, bool)> {
        let mut matches = self
            .ordinary
            .iter()
            .map(|item| (item, false))
            .chain(self.extra.iter().map(|item| (item, true)))
            .filter(|(item, _)| item.identity == identity);
        let matched = matches.next()?;
        matches.next().is_none().then_some(matched)
    }

    /// Eligible ordinary attachments in original list order. The operation
    /// owner still revalidates each captured identity before any save.
    pub fn directory_targets(&self) -> impl Iterator<Item = &ReaderAttachment> {
        self.ordinary.iter().filter(|item| item.can_save_to_directory())
    }
}
