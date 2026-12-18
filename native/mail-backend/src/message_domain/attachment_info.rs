//! Header-derived metadata shared by attachment storage and presentation.
//! The caller owns MIME text decoding, catalog access, and attachment bytes.

use alloc::{format, string::String};

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct AttachmentHeaders<'a> {
    pub content_type: Option<&'a str>,
    pub content_disposition: Option<&'a str>,
    /// A present but empty header still counts as present for inline images.
    pub content_id: Option<&'a str>,
    /// Effective default for missing or invalid Content-Type, supplied by the
    /// containing entity (normally text/plain; message/rfc822 in a digest).
    pub default_mime_type: Option<&'a str>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentHeaderKind {
    /// When a disposition filename is available, only the media type is needed.
    ContentType { resolve_name: bool },
    ContentDisposition,
}

/// Selected output from a structured MIME parameter decoder. Pass the decoded
/// filename for Content-Disposition and the decoded name for Content-Type.
/// The decoder must resolve RFC 2231 continuations and RFC 2047 text before
/// returning these values; unsupported text may be reported as an error.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct DecodedAttachmentHeader {
    pub value: String,
    pub name: Option<String>,
    /// The decoded Content-Disposition size parameter; ignored for Content-Type.
    pub size: Option<String>,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DecodedAttachmentPart<'a> {
    /// Effective media type, not the raw Content-Type value with parameters.
    pub mime_type: Option<&'a str>,
    pub disposition: Option<&'a str>,
    pub disposition_filename: Option<&'a str>,
    pub content_type_name: Option<&'a str>,
    pub disposition_size: Option<&'a str>,
    pub content_id: Option<&'a str>,
}

#[derive(Clone, mail_pii::PiiSafe, Eq, PartialEq)]
#[pii(has_pii)]
pub struct AttachmentInfo {
    mime_type: Option<String>,
    #[pii(mask)]
    content_id: Option<String>,
    #[pii(mask)]
    name: String,
    declared_name: bool,
    basic_name_end: usize,
    basic_size: Option<i64>,
    inline_image: bool,
}

#[cfg(test)]
mod pii_tests {
    use super::*;

    #[test]
    fn attachment_masks_filename_and_cid_but_keeps_other_metadata() {
        let mut attachment = AttachmentInfo {
            mime_type: Some("image/png".into()),
            content_id: Some("fixture-cid@example.invalid".into()),
            name: "fixture-image.png".into(),
            declared_name: true,
            basic_name_end: 13,
            basic_size: Some(64),
            inline_image: true,
        };
        let formatted = alloc::format!("{attachment:?}");
        assert!(formatted.contains("content_id = <sensitive>"));
        assert!(formatted.contains("name = <sensitive>"));
        assert!(formatted.contains("mime_type = image/png"));
        assert!(formatted.contains("basic_size = 64"));
        assert!(formatted.contains("inline_image = true"));
        assert!(!formatted.contains(attachment.name.as_str()));
        assert!(!formatted.contains("fixture-cid"));
        assert_eq!(formatted, alloc::format!("{attachment}"));
        attachment.content_id = None;
        assert!(alloc::format!("{attachment:?}").contains("content_id = <sensitive>"));
    }
}

/// Apply attachment metadata policy to raw header values. The decoder adapter
/// owns parameter syntax, text conversion and malformed-header recovery. Its
/// errors propagate instead of replacing undecodable names with generated ones.
/// The extension adapter receives a lowercased MIME key and should use the
/// same reverse catalog as the viewer.
pub fn extract_attachment_info<'a, E>(
    headers: AttachmentHeaders<'_>,
    mut decode: impl FnMut(AttachmentHeaderKind, &str) -> Result<DecodedAttachmentHeader, E>,
    extension: impl FnOnce(&str) -> Option<&'a str>,
) -> Result<AttachmentInfo, E> {
    let disposition = headers.content_disposition
        .map(|raw| decode(AttachmentHeaderKind::ContentDisposition, raw)).transpose()?;
    let resolve_name = disposition.as_ref().is_none_or(|header| header.name.is_none());
    let content_type = headers.content_type
        .map(|raw| decode(AttachmentHeaderKind::ContentType { resolve_name }, raw)).transpose()?;
    let mime_type = content_type.as_ref().and_then(|header| normalized_mime_type(&header.value));
    Ok(AttachmentInfo::from_decoded(DecodedAttachmentPart {
        mime_type: mime_type.as_deref().or(headers.default_mime_type),
        disposition: disposition.as_ref().map(|header| header.value.as_str()),
        disposition_filename: disposition.as_ref().and_then(|header| header.name.as_deref()),
        content_type_name: content_type.as_ref().and_then(|header| header.name.as_deref()),
        disposition_size: disposition.as_ref().and_then(|header| header.size.as_deref()),
        content_id: headers.content_id,
    }, extension))
}

pub fn normalized_mime_type(value: &str) -> Option<String> {
    fn token(value: &str) -> bool {
        !value.is_empty() && value.bytes().all(|b| b.is_ascii_alphanumeric()
            || b"-!#$%&'*+.^_`{|}~".contains(&b))
    }

    let (major, minor) = value.split_once('/')?;
    (token(major) && token(minor)).then(|| value.to_ascii_lowercase())
}

/// Shared catalog fallback and basic-name cutoff. A present empty extension
/// appends a dot only in the attachment viewer, never in stored basic metadata.
pub fn generated_name(extension: Option<&str>) -> (String, usize) {
    match extension {
        None => (String::from("noname"), "noname".len()),
        Some("") => (String::from("noname."), "noname".len()),
        Some(ext) => {
            let name = format!("noname.{ext}");
            let len = name.len();
            (name, len)
        }
    }
}

/// The Android adapters used signed JVM decimal parsers, not MIME's ASCII
/// grammar. Accumulate negatively so MIN is valid and positive overflow is not.
pub fn android_header_size(units: &[u16]) -> Option<i64> {
    let (negative, digits) = match units {
        [0x2d, rest @ ..] => (true, rest),
        [0x2b, rest @ ..] => (false, rest),
        _ => (false, units),
    };
    if digits.is_empty() { return None; }
    let mut value = 0i64;
    for &unit in digits {
        value = value.checked_mul(10)?.checked_sub(i64::from(crate::utf16::digit(unit)?))?;
    }
    if negative { Some(value) } else { value.checked_neg() }
}

/// The stored view size wins even outside i32. Only the missing sentinel
/// admits a signed 32-bit header fallback. Neither value proves byte availability.
pub fn view_size(stored: Option<i64>, header: Option<i64>) -> Option<i64> {
    stored.filter(|&n| n != -1).or_else(|| {
        header.and_then(|n| i32::try_from(n).ok()).filter(|&n| n != -1).map(i64::from)
    })
}

impl AttachmentInfo {
    /// Use already decoded inputs, including an authoritative MIME type when
    /// a stored part's MIME type differs from its raw Content-Type.
    pub fn from_decoded<'a>(
        part: DecodedAttachmentPart<'_>,
        extension: impl FnOnce(&str) -> Option<&'a str>,
    ) -> Self {
        let declared_name = part.disposition_filename.or(part.content_type_name);
        let (name, basic_name_end) = match declared_name {
            Some(name) => (String::from(name), name.len()),
            None => generated_name(part.mime_type.and_then(|kind| {
                if kind.bytes().all(|b| b.is_ascii() && !b.is_ascii_uppercase()) {
                    extension(kind)
                } else {
                    extension(&kind.to_lowercase())
                }
            })),
        };
        let inline_image = part.disposition.is_some_and(|kind| kind.eq_ignore_ascii_case("inline"))
            && part.content_id.is_some()
            && part.mime_type.and_then(|kind| kind.get(..6))
                .is_some_and(|major| major.eq_ignore_ascii_case("image/"));

        Self {
            mime_type: part.mime_type.map(String::from),
            content_id: part.content_id.map(String::from),
            name,
            declared_name: declared_name.is_some(),
            basic_name_end,
            basic_size: part.disposition_size.and_then(|size| size.parse().ok()),
            inline_image,
        }
    }

    pub fn mime_type(&self) -> Option<&str> {
        self.mime_type.as_deref()
    }

    /// Original Content-ID header value; not a normalized cid: URL.
    pub fn content_id(&self) -> Option<&str> {
        self.content_id.as_deref()
    }

    /// Only the message-declared filename/name, including a declared empty string.
    pub fn declared_name(&self) -> Option<&str> {
        self.declared_name.then_some(self.name.as_str())
    }

    pub fn basic_display_name(&self) -> &str {
        &self.name[..self.basic_name_end]
    }

    pub fn view_display_name(&self) -> &str {
        &self.name
    }

    /// Basic metadata uses the complete signed 64-bit disposition size range.
    /// MIME decimal digits are ASCII; absent, invalid, or overflowed values are unknown.
    pub fn basic_size(&self) -> Option<i64> {
        self.basic_size
    }

    /// View metadata prefers a known stored size. The legacy fallback uses the
    /// signed 32-bit disposition size range, and treats -1 as unknown in either source.
    pub fn view_size(&self, stored_size: Option<i64>) -> Option<i64> {
        view_size(stored_size, self.basic_size)
    }

    /// Unavailable decrypted content is presented as a regular attachment row.
    pub fn is_inline_image(&self, is_unavailable: bool) -> bool {
        self.inline_image && !is_unavailable
    }
}
