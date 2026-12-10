//! Portable attachment filename and size presentation.

/// Reader attachment metadata sentinel; a zero-byte attachment still has a known size.
pub const UNKNOWN_SIZE: i64 = -1;

/// Preserve every supplied name, including the empty string. For an absent name,
/// use the fallback for this context (e.g., a localized unnamed attachment label).
pub fn filename_or_default<'a>(name: Option<&'a str>, default: &'a str) -> &'a str {
    name.unwrap_or(default)
}

/// Select a localized format by variant. Byte values use an integer; scaled values use
/// one decimal place. Retain single-precision operands to match the reader formatter.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum SizeDisplay {
    Bytes(i64),
    Kilobytes(f32),
    Megabytes(f32),
    Gigabytes(f32),
}

/// Choose the reader's decimal unit and numeric operand before localization.
pub fn size_display(bytes: i64) -> SizeDisplay {
    match bytes {
        999_950_000.. => SizeDisplay::Gigabytes((bytes / 1_000_000) as f32 / 1_000.0),
        999_950.. => SizeDisplay::Megabytes((bytes / 1_000) as f32 / 1_000.0),
        1_000.. => SizeDisplay::Kilobytes(bytes as f32 / 1_000.0),
        _ => SizeDisplay::Bytes(bytes),
    }
}

/// Attachment rows suppress the unknown-size sentinel before formatting.
pub fn attachment_size_display(bytes: i64) -> Option<SizeDisplay> {
    (bytes != UNKNOWN_SIZE).then(|| size_display(bytes))
}
