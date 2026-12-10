//! App-owned MIME choices for a local attachment viewer. Android still supplies
//! its extension mapping, creates the intent/URI, and resolves and launches it.

use alloc::borrow::Cow;

pub const DEFAULT_ATTACHMENT_MIME_TYPE: &str = "application/octet-stream";

/// The legacy lookup uses the last dot (even a leading or trailing dot) and
/// lowercases with Locale.US. It does not strip paths, queries, or whitespace.
pub fn viewer_extension(display_name: Option<&str>) -> Option<Cow<'_, str>> {
    let (_, extension) = display_name?.rsplit_once('.')?;
    if extension
        .bytes()
        .all(|byte| byte.is_ascii() && !byte.is_ascii_uppercase())
    {
        Some(Cow::Borrowed(extension))
    } else {
        Some(Cow::Owned(extension.to_lowercase()))
    }
}

pub(super) fn is_default_mime_type(mime_type: &str) -> bool {
    if mime_type.is_ascii() {
        return mime_type.eq_ignore_ascii_case(DEFAULT_ATTACHMENT_MIME_TYPE);
    }

    // Java String.equalsIgnoreCase additionally matches these non-ASCII forms
    // of I and S. No other letters in this particular MIME key need a mapping.
    let mut chars = mime_type.chars();
    let matches = DEFAULT_ATTACHMENT_MIME_TYPE.bytes().all(|expected| {
        chars.next().is_some_and(|actual| match actual {
            '\u{0130}' | '\u{0131}' => expected == b'i',
            '\u{017f}' => expected == b's',
            _ => actual.eq_ignore_ascii_case(&char::from(expected)),
        })
    });
    matches && chars.next().is_none()
}

/// The adapter supplies its authoritative Android `MimeTypeMap` result for
/// `viewer_extension`. Prefer a non-generic mapping before consulting the
/// portable catalog. Without an extension, pass `None` for both lookups.
pub fn infer_viewer_mime_type<'a>(
    android_mime_type: Option<&'a str>,
    catalog_mime_type: impl FnOnce() -> Option<&'a str>,
) -> &'a str {
    android_mime_type
        .filter(|mime_type| !is_default_mime_type(mime_type))
        .or_else(catalog_mime_type)
        .unwrap_or(DEFAULT_ATTACHMENT_MIME_TYPE)
}

/// Resolve these candidates in order, stopping at the first candidate with
/// any default activity. If none resolves, launch the final generic intent.
/// The generic fallback is deliberately retained even if already probed.
/// An absent declaration does not produce a viewer intent.
pub fn viewer_mime_candidates<'a>(
    declared: Option<&'a str>,
    inferred: &'a str,
) -> [Option<&'a str>; 3] {
    match declared {
        None => [None; 3],
        Some(mime_type) if is_default_mime_type(mime_type) => {
            [Some(inferred), Some(DEFAULT_ATTACHMENT_MIME_TYPE), None]
        }
        Some(mime_type) if mime_type == inferred => {
            [Some(mime_type), Some(DEFAULT_ATTACHMENT_MIME_TYPE), None]
        }
        Some(mime_type) => [
            Some(mime_type),
            Some(inferred),
            Some(DEFAULT_ATTACHMENT_MIME_TYPE),
        ],
    }
}
