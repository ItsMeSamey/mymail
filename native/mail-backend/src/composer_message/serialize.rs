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
            if !super::valid_boundary(boundary) {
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
            let frames = crate::mime_transfer::MultipartFrames::new(boundary.as_bytes(), parts.len(), false)
                .ok_or(Error::InvalidBoundary)?;
            frames.visit(|range, child| {
                emit(write, &frames.bytes()[range])?;
                if let Some(i) = child { self::part(&parts[i], source, write)?; }
                Ok(())
            })
        }
    }
}
fn attachment<S: AttachmentSource>(id: &str, base64: bool, source: &mut S, write: &mut impl FnMut(&[u8]) -> Result<(), S::Error>) -> Result<(), Error<S::Error>> {
    use crate::mime_transfer::{copy_attachment, AttachmentFormat, CopyError};
    let format = if base64 { AttachmentFormat::Mime } else { AttachmentFormat::Raw };
    copy_attachment(format, |offset, buf| source.read(id, offset, buf), write).map_err(|error| match error {
        CopyError::Source(e) => Error::Source(e),
        CopyError::Sink(e) => Error::Sink(e),
        CopyError::InvalidRead => Error::InvalidRead,
        CopyError::Overflow => Error::SourceTooLarge,
    })
}

#[cfg(test)]
#[test]
fn attachment_blocks_keep_short_reads_and_terminal_padding() {
    use alloc::vec::Vec;
    struct Source<'a>(&'a [u8], usize);
    impl AttachmentSource for Source<'_> {
        type Error = ();
        fn read(&mut self, _: &str, offset: u64, out: &mut [u8]) -> Result<usize, ()> {
            let tail = &self.0[offset as usize..];
            let n = tail.len().min(out.len()).min(self.1);
            out[..n].copy_from_slice(&tail[..n]);
            Ok(n)
        }
    }
    let input: Vec<_> = (0..8300).map(|i| i as u8).collect();
    for n in [0, 1, 2, 57, 58, 4103, 4104, 4105, 8300] {
        let mut encoded = Vec::new();
        for line in input[..n].chunks(57) {
            let mut bytes = [0; 78];
            let len = crate::mime_transfer::encode_line(line, &mut bytes).unwrap();
            encoded.extend_from_slice(&bytes[..len]);
        }
        for chunk in [1, 53, 8192] {
            for base64 in [true, false] {
                let mut out = Vec::new();
                attachment("fixture", base64, &mut Source(&input[..n], chunk), &mut |bytes| {
                    out.extend_from_slice(bytes);
                    Ok(())
                }).unwrap();
                assert_eq!(out, if base64 { &encoded[..] } else { &input[..n] });
            }
        }
    }
}
fn quoted_printable<E>(bytes: &[u8], write: &mut impl FnMut(&[u8]) -> Result<(), E>) -> Result<(), Error<E>> {
    use crate::mime_transfer::quoted::{block, INPUT, OUTPUT};
    let mut state = [0; 3];
    let mut encoded = [0u8; OUTPUT];
    let mut chunks = bytes.chunks(INPUT).peekable();
    while let Some(chunk) = chunks.next() {
        let n = block(&mut state, chunk, &mut encoded, true, true, chunks.peek().is_none())
            .ok_or(Error::InvalidRead)?;
        if n != 0 { emit(write, &encoded[..n])?; }
    }
    Ok(())
}
