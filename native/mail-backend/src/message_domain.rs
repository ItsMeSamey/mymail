//! Portable complete-message inspection, independent of transport and mailbox state.
//!
//! This bounded in-memory API is not a streaming parser: callers must retain the
//! original source and must never pass a transport prefix as a complete message.
//! Dates, address admission, charset conversion and rendering remain distinct
//! policies; raw headers never acquire authority merely by being parsed.
use alloc::string::String;

pub mod headers;
pub mod stored;
pub mod wire;
pub mod body_source;
pub mod address;
pub mod entered_address;
pub mod packed_address;
pub mod date;
pub mod header_words;
#[cfg(feature = "charset")]
pub mod charset;
pub mod text_parts;
pub mod text_window;
pub mod transfer;
pub mod attachment_info;
pub mod projection;

pub use headers::{HeaderError, HeaderField, Headers};
pub use text_parts::Entity;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MessageError {
    TooLarge,
    Headers(HeaderError),
    InvalidStructure,
}

pub struct Message<'a> {
    pub headers: Headers,
    pub entity: Entity<'a>,
    source: &'a [u8],
}

impl<'a> Message<'a> {
    pub fn parse_complete(source: &'a [u8]) -> Result<Self, MessageError> {
        if source.len() > crate::mime_structure::MAX_COMPLETE {
            return Err(MessageError::TooLarge);
        }
        let (headers, _) = Headers::parse(source).map_err(MessageError::Headers)?;
        let entity = Entity::parse(source).map_err(|_| MessageError::InvalidStructure)?;
        Ok(Self { headers, entity, source })
    }

    /// Exact original wire representation, including MIME preamble/epilogue.
    pub fn source(&self) -> &'a [u8] { self.source }

    /// Desktop intake retains its stricter attachment/encryption-aware preview
    /// policy; this is deliberately different from the legacy first-text policy.
    pub fn preview_part(&self) -> Option<crate::mime_structure::preview_part::TextPart<'a>> {
        preview_part(self.source)
    }

    /// Fulltext selection follows TextPartFinder. Decode supplies a prefix of at
    /// most 200 KiB of transfer-decoded bytes, then charset conversion/deflow.
    /// The caller must enforce encryption policy before invoking this function.
    /// HTML projection is inert and must not fetch external resources.
    pub fn fulltext<E>(
        &self,
        decode: impl FnOnce(&Entity<'a>, usize) -> Result<String, E>,
        html_to_text: impl FnOnce(&str) -> Result<String, E>,
    ) -> Result<Option<String>, E> {
        let Some(part) = self.entity.first_text() else { return Ok(None); };
        let text = decode(part, 200 * 1024)?;
        if part.media_type.eq_ignore_ascii_case("text/html") {
            html_to_text(&text).map(Some)
        } else {
            Ok(Some(text))
        }
    }
}

/// Complete-source preview using the existing independent header/body budgets.
/// This is not admission for a streaming parser or mailbox storage.
pub fn preview_part(raw: &[u8]) -> Option<crate::mime_structure::preview_part::TextPart<'_>> {
    let (fields, body) = crate::mime_structure::part_headers(raw, false)?;
    crate::mime_structure::preview_part::select(fields, body)
}

impl Entity<'_> {
    /// Strict whole-body transfer decoding; not the truncating fulltext policy.
    pub fn decode_body(&self, limit: usize) -> Result<alloc::vec::Vec<u8>, transfer::DecodeError> {
        transfer::decode(self.body, self.fields.encoding.as_deref().unwrap_or("7bit"), limit)
    }

    pub fn attachment_info<'e, E>(
        &self,
        decode: impl FnMut(attachment_info::AttachmentHeaderKind, &str)
            -> Result<attachment_info::DecodedAttachmentHeader, E>,
        extension: impl FnOnce(&str) -> Option<&'e str>,
    ) -> Result<attachment_info::AttachmentInfo, E> {
        attachment_info::extract_attachment_info(attachment_info::AttachmentHeaders {
            content_type: self.fields.media.as_deref(),
            content_disposition: self.fields.disposition.as_deref(),
            content_id: self.fields.content_id.as_deref(),
            default_mime_type: Some(&self.media_type),
        }, decode, extension)
    }
}

/// A first-header projection retains the exact field when syntax or text cannot
/// be interpreted. Callers must not promote display output into address authority.
pub enum IncomingHeader<'a, T> {
    Missing,
    Invalid(&'a HeaderField),
    Parsed { field: &'a HeaderField, value: T },
}

impl Headers {
    /// Incoming message semantics, distinct from strict compose admission.
    pub fn incoming_addresses(&self, name: &str) -> IncomingHeader<'_, alloc::vec::Vec<address::HeaderMailbox>> {
        #[cfg(feature = "charset")]
        { self.incoming_addresses_with(name, |value| header_words::decode_for_message(value, self)) }
        #[cfg(not(feature = "charset"))]
        { self.incoming_addresses_with(name, header_words::decode) }
    }

    pub fn incoming_addresses_with(
        &self,
        name: &str,
        decode_phrase: impl FnMut(&str) -> String,
    ) -> IncomingHeader<'_, alloc::vec::Vec<address::HeaderMailbox>> {
        let Some(field) = self.first(name) else { return IncomingHeader::Missing; };
        let Some(value) = field.text() else { return IncomingHeader::Invalid(field); };
        match address::parse_list(value, decode_phrase) {
            Ok(value) => IncomingHeader::Parsed { field, value },
            Err(_) => IncomingHeader::Invalid(field),
        }
    }

    /// Only a missing/empty From permits Sender fallback. Invalid From never
    /// promotes another mailbox to author. Repeated headers use the first field.
    pub fn incoming_from(&self) -> IncomingHeader<'_, alloc::vec::Vec<address::HeaderMailbox>> {
        #[cfg(feature = "charset")]
        { self.incoming_from_with(|value| header_words::decode_for_message(value, self)) }
        #[cfg(not(feature = "charset"))]
        { self.incoming_from_with(header_words::decode) }
    }

    pub fn incoming_from_with(
        &self,
        decode_phrase: impl FnMut(&str) -> String,
    ) -> IncomingHeader<'_, alloc::vec::Vec<address::HeaderMailbox>> {
        let name = if self.first("From").is_none_or(|field| field.unfolded_value().is_empty()) {
            "Sender"
        } else { "From" };
        self.incoming_addresses_with(name, decode_phrase)
    }

    /// Conservative portable decoding; malformed words retain their raw spelling.
    pub fn incoming_subject(&self) -> IncomingHeader<'_, String> {
        #[cfg(feature = "charset")]
        { self.incoming_subject_with(|value| header_words::decode_for_message(value, self)) }
        #[cfg(not(feature = "charset"))]
        { self.incoming_subject_with(header_words::decode) }
    }

    pub fn incoming_subject_with(&self, decode: impl FnOnce(&str) -> String) -> IncomingHeader<'_, String> {
        let Some(field) = self.first("Subject") else { return IncomingHeader::Missing; };
        match field.text() {
            Some(value) => IncomingHeader::Parsed { field, value: decode(value) },
            None => IncomingHeader::Invalid(field),
        }
    }

    pub fn sent_date(&self) -> date::MessageDate<'_> { date::message_date(self) }
}
