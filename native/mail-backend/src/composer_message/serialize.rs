//! Pure streaming MIME serialization; attachment I/O and output belong to the caller.
use super::{BuiltMessage, Header, MimePart, PartBody};

#[derive(Debug, PartialEq, Eq)]
pub enum Error<E> {
    InvalidHeader, InvalidBoundary, UnsupportedEncoding, NestingLimit,
    Source(E), Sink(E), InvalidRead, SourceTooLarge,
}
/// Raw source reads. Zero means EOF. On any error the caller must discard
/// partial serialized output, never treat it as a completed message.
pub trait AttachmentSource {
    type Error;
    fn read(&mut self, source: &str, offset: u64, output: &mut [u8]) -> Result<usize, Self::Error>;
}
pub fn write_message<S, W>(message: &BuiltMessage, source: &mut S, mut write: W) -> Result<(), Error<S::Error>>
where S: AttachmentSource, W: FnMut(&[u8]) -> Result<(), S::Error> {
    validate_headers(&message.headers)?;
    validate_part(&message.body, 0)?;
    headers(&message.headers, &mut write)?;
    part(&message.body, source, &mut write)
}
fn validate_headers<E>(headers: &[Header]) -> Result<(), Error<E>> {
    for header in headers {
        if header.name.is_empty() || !header.name.bytes().all(|b| (33..=126).contains(&b) && b != b':') {
            return Err(Error::InvalidHeader);
        }
        let bytes = header.value.as_bytes();
        let mut i = 0;
        while i < bytes.len() {
            match bytes[i] {
                b'\r' if bytes.get(i + 1) == Some(&b'\n') && matches!(bytes.get(i + 2), Some(b' ' | b'\t')) => i += 2,
                b'\r' | b'\n' | 0..=8 | 11..=31 | 127 => return Err(Error::InvalidHeader),
                _ => (),
            }
            i += 1;
        }
    }
    Ok(())
}
fn encoding(part: &MimePart) -> Option<&str> {
    part.headers.iter().find(|h| h.name.eq_ignore_ascii_case("Content-Transfer-Encoding")).map(|h| h.value.trim())
}
fn validate_part<E>(part: &MimePart, depth: usize) -> Result<(), Error<E>> {
    if depth > 64 { return Err(Error::NestingLimit); }
    validate_headers(&part.headers)?;
    match &part.body {
        PartBody::Text(_) => {
            if !encoding(part).is_some_and(|e| e.eq_ignore_ascii_case("quoted-printable") || e.eq_ignore_ascii_case("8bit")) {
                return Err(Error::UnsupportedEncoding);
            }
        }
        PartBody::Attachment { .. } => {
            if encoding(part).is_some_and(|e| !["base64", "7bit", "8bit", "binary"].iter().any(|v| e.eq_ignore_ascii_case(v))) {
                return Err(Error::UnsupportedEncoding);
            }
        }
        PartBody::Multipart { boundary, parts } => {
            if boundary.is_empty() || boundary.len() > 70 || boundary.ends_with(' ')
                || !boundary.bytes().all(|b| b.is_ascii_alphanumeric() || b"'()+_,-./:=? ".contains(&b)) {
                return Err(Error::InvalidBoundary);
            }
            for child in parts { validate_part(child, depth + 1)?; }
        }
    }
    Ok(())
}
fn emit<E>(write: &mut impl FnMut(&[u8]) -> Result<(), E>, bytes: &[u8]) -> Result<(), Error<E>> {
    write(bytes).map_err(Error::Sink)
}
fn headers<E>(headers: &[Header], write: &mut impl FnMut(&[u8]) -> Result<(), E>) -> Result<(), Error<E>> {
    for header in headers {
        emit(write, header.name.as_bytes())?; emit(write, b": ")?;
        emit(write, header.value.as_bytes())?; emit(write, b"\r\n")?;
    }
    Ok(())
}
fn part<S: AttachmentSource>(part: &MimePart, source: &mut S, write: &mut impl FnMut(&[u8]) -> Result<(), S::Error>) -> Result<(), Error<S::Error>> {
    headers(&part.headers, write)?;
    emit(write, b"\r\n")?;
    match &part.body {
        PartBody::Text(text) => {
            if encoding(part).is_some_and(|e| e.eq_ignore_ascii_case("8bit")) { emit(write, text.as_bytes()) }
            else { quoted_printable(text.as_bytes(), write) }
        }
        PartBody::Attachment { source: id } => attachment(id, encoding(part).is_some_and(|e| e.eq_ignore_ascii_case("base64")), source, write),
        PartBody::Multipart { boundary, parts } => {
            if parts.is_empty() {
                emit(write, b"--")?; emit(write, boundary.as_bytes())?; emit(write, b"\r\n")?;
            }
            for child in parts {
                emit(write, b"--")?; emit(write, boundary.as_bytes())?; emit(write, b"\r\n")?;
                self::part(child, source, write)?; emit(write, b"\r\n")?;
            }
            emit(write, b"--")?; emit(write, boundary.as_bytes())?; emit(write, b"--\r\n")
        }
    }
}
fn attachment<S: AttachmentSource>(id: &str, base64: bool, source: &mut S, write: &mut impl FnMut(&[u8]) -> Result<(), S::Error>) -> Result<(), Error<S::Error>> {
    let mut input = [0u8; 57];
    let mut offset = 0u64;
    let mut used = 0;
    loop {
        let count = source.read(id, offset, &mut input[used..]).map_err(Error::Source)?;
        if count > input.len() - used { return Err(Error::InvalidRead); }
        offset = offset.checked_add(count as u64).ok_or(Error::SourceTooLarge)?;
        used += count;
        if used == input.len() || count == 0 {
            if used != 0 {
                if base64 {
                    let mut encoded = [0u8; 78];
                    let size = crate::mime_transfer::encode_line(&input[..used], &mut encoded).ok_or(Error::InvalidRead)?;
                    emit(write, &encoded[..size])?;
                } else { emit(write, &input[..used])?; }
            }
            used = 0;
        }
        if count == 0 { return Ok(()); }
    }
}
fn quoted_printable<E>(bytes: &[u8], write: &mut impl FnMut(&[u8]) -> Result<(), E>) -> Result<(), Error<E>> {
    let mut i = 0;
    let mut column = 0;
    let mut line_start = 0;
    while i < bytes.len() {
        let b = bytes[i];
        if b == b'\r' && bytes.get(i + 1) == Some(&b'\n') {
            emit(write, b"\r\n")?;
            i += 2; column = 0; line_start = i; continue;
        }
        let trailing_space = matches!(b, b' ' | b'\t') && (i + 1 == bytes.len() || matches!(bytes.get(i + 1), Some(b'\r' | b'\n')));
        let from_space = b == b' ' && i == line_start + 4 && &bytes[line_start..i] == b"From";
        let literal = ((33..=126).contains(&b) && b != b'=') || (matches!(b, b' ' | b'\t') && !trailing_space && !from_space);
        let size = if literal { 1 } else { 3 };
        if column + size > 75 { emit(write, b"=\r\n")?; column = 0; line_start = i; }
        if literal { emit(write, &bytes[i..i + 1])?; }
        else { emit(write, &[b'=', crate::mime_encode::HEX[(b >> 4) as usize], crate::mime_encode::HEX[(b & 15) as usize]])?; }
        column += size;
        i += 1;
    }
    Ok(())
}
