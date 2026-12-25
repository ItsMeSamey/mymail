//! Access to stored transfer-encoded bytes without taking ownership of the source.

use super::stored::{MissingReason, Payload};

/// An adapter-owned, random-access reader of the original encoded body bytes.
pub trait BodyReader<S> {
    type Error;

    /// Fill the start of `buffer` with bytes at the given encoded byte offset.
    /// A short positive read is not EOF. For a nonempty buffer, zero means EOF.
    fn read(
        &mut self,
        source: &S,
        offset: u64,
        buffer: &mut [u8],
    ) -> Result<usize, Self::Error>;
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ReadError<E> {
    Missing(MissingReason),
    Source(E),
    InvalidCount,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum CopyError<E, W> {
    EmptyScratch,
    Read(ReadError<E>),
    Write(W),
    OffsetOverflow,
}

/// Read encoded bytes without applying transfer decoding or a decoded-size limit.
/// An empty buffer returns zero for a present payload without calling the adapter.
pub fn read_encoded<S, R: BodyReader<S> + ?Sized>(
    payload: &Payload<S>,
    reader: &mut R,
    offset: u64,
    buffer: &mut [u8],
) -> Result<usize, ReadError<R::Error>> {
    match payload {
        Payload::Missing(reason) => Err(ReadError::Missing(reason.clone())),
        Payload::Inline(bytes) => {
            let Some(tail) = usize::try_from(offset).ok().and_then(|start| bytes.get(start..)) else {
                return Ok(0);
            };
            let count = tail.len().min(buffer.len());
            buffer[..count].copy_from_slice(&tail[..count]);
            Ok(count)
        }
        Payload::External(source) => {
            if buffer.is_empty() {
                return Ok(0);
            }
            let count = reader.read(source, offset, buffer).map_err(ReadError::Source)?;
            if count > buffer.len() {
                return Err(ReadError::InvalidCount);
            }
            Ok(count)
        }
    }
}

/// Copy all encoded bytes from offset zero, using only caller-supplied scratch
/// space. On error, the sink may contain a previously written prefix.
pub fn copy_encoded<S, R: BodyReader<S> + ?Sized, W>(
    payload: &Payload<S>,
    reader: &mut R,
    buffer: &mut [u8],
    mut write: impl FnMut(&[u8]) -> Result<(), W>,
) -> Result<u64, CopyError<R::Error, W>> {
    if buffer.is_empty() {
        return Err(CopyError::EmptyScratch);
    }
    let mut offset = 0u64;
    loop {
        let count = read_encoded(payload, reader, offset, buffer).map_err(CopyError::Read)?;
        if count == 0 {
            return Ok(offset);
        }
        let next = u64::try_from(count)
            .ok()
            .and_then(|count| offset.checked_add(count))
            .ok_or(CopyError::OffsetOverflow)?;
        write(&buffer[..count]).map_err(CopyError::Write)?;
        offset = next;
    }
}
