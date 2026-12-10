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
    let mut input = Buffered::new(source).map_err(failure)?;
    let mut scratch = [0; 4096];
    let mut size = 0u64;
    {
        let mut decoded = Decoded::new(&mut input, encoding);
        loop {
            let count = decoded.read(&mut scratch).map_err(failure)?;
            if count == 0 {
                break;
            }
            size = u64::try_from(count).ok().and_then(|count| size.checked_add(count))
                .ok_or(Error::Resource)?;
        }
    }
    while input.read(&mut scratch).map_err(failure)? != 0 {}
    Ok(size)
}

fn failure<E>(error: Failure<E>) -> Error<E, Infallible> {
    match error {
        Failure::Source(error) => Error::Read(error),
        Failure::InvalidReadCount => Error::InvalidReadCount,
        Failure::Resource => Error::Resource,
    }
}
