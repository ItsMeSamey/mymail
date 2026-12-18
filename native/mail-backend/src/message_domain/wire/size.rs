//! Decoded byte counts for stored transfer-encoded payloads.

use core::convert::Infallible;

use super::{input::{Buffered, Failure}, transfer::Decoded, Error, Read};

/// Count the bytes emitted by the legacy display transfer policy, without
/// applying wire-level EOL normalization. Consume the complete encoded source,
/// including any bytes after Base64 padding, and propagate its read failures.
pub fn decoded_size<R: Read + ?Sized>(
    source: &mut R,
    encoding: &str,
) -> Result<u64, Error<R::Error, Infallible>> {
    copy_decoded(source, encoding, usize::MAX, |_| Ok(()))
}

/// Copy and count a stored transfer in one pass. The sink may receive a
/// prefix before an error; the caller owns staging, release and publication.
pub fn copy_decoded<R: Read + ?Sized, E>(
    source: &mut R,
    encoding: &str,
    pending_space_limit: usize,
    mut write: impl FnMut(&[u8]) -> Result<(), E>,
) -> Result<u64, Error<R::Error, E>> {
    let mut input = Buffered::new(source).map_err(failure)?;
    let mut scratch = [0; 8192];
    let mut size = 0u64;
    {
        let mut decoded = Decoded::new(&mut input, encoding);
        decoded.pending_space_limit = pending_space_limit;
        loop {
            let count = decoded.read(&mut scratch).map_err(failure)?;
            if count == 0 {
                break;
            }
            size = u64::try_from(count).ok().and_then(|count| size.checked_add(count))
                .ok_or(Error::Resource)?;
            write(&scratch[..count]).map_err(Error::Factory)?;
        }
    }
    while input.read(&mut scratch).map_err(failure)? != 0 {}
    Ok(size)
}

fn failure<E, F>(error: Failure<E>) -> Error<E, F> {
    match error {
        Failure::Source(error) => Error::Read(error),
        Failure::InvalidReadCount => Error::InvalidReadCount,
        Failure::Resource => Error::Resource,
    }
}
