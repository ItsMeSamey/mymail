//! Schema-92 MIME staging policy; filesystem effects remain host-owned.
use alloc::vec::Vec;
use crate::message_domain::wire::{BodyFactory, BodyInfo, Segment};

pub const MAX_INLINE_LEAF_BYTES: usize = 16 * 1024;

/// Bounds on emitted bytes, not source bytes. Discarded framing still counts.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Limits {
    pub max_total_bytes: u64,
    pub max_framing_bytes: u64,
}

impl Default for Limits {
    fn default() -> Self {
        Self { max_total_bytes: u64::MAX, max_framing_bytes: u64::MAX }
    }
}

/// Exclusively create a private temporary file, not a managed part.
pub trait SpillStorage {
    type Error;
    type Writer: SpillWriter<Error = Self::Error>;
    fn create(&mut self) -> Result<Self::Writer, Self::Error>;
}

/// Both unfinished and finished guards retire their own temporary files on
/// drop. Errors must not leave unowned files. No managed-file adoption here.
pub trait SpillWriter {
    type File;
    type Error;
    fn write_all(&mut self, bytes: &[u8]) -> Result<(), Self::Error>;
    fn finish(self) -> Result<Self::File, Self::Error>;
}

pub enum StagedBody<F> {
    Inline(Vec<u8>),
    File { file: F, encoded_size: u64 },
}

impl<F> StagedBody<F> {
    pub fn encoded_size(&self) -> u64 {
        match self {
            Self::Inline(bytes) => bytes.len() as u64,
            Self::File { encoded_size, .. } => *encoded_size,
        }
    }

    /// Schema 92 stores preamble and epilogue directly in their own columns.
    pub fn into_inline(self) -> Result<Vec<u8>, Self> {
        match self {
            Self::Inline(bytes) => Ok(bytes),
            file => Err(file),
        }
    }
}

#[derive(Debug, Eq, PartialEq)]
pub enum StagingError<E> { InvalidState, TooLarge, Allocation, Storage(E) }

enum Output<W> { Inline(Vec<u8>), Spill(W) }
struct Writer<W> { segment: Segment, bytes: u64, output: Output<W> }

struct Transaction<W> {
    written: u64,
    framing: u64,
    failed: bool,
    active: Option<Writer<W>>,
}

/// Finished bodies are parser-owned until commit. On a parse failure the
/// parser drops them and abort drops the unfinished writer.
pub struct StagingFactory<S: SpillStorage> {
    storage: S,
    limits: Limits,
    transaction: Option<Transaction<S::Writer>>,
}

impl<S: SpillStorage> StagingFactory<S> {
    pub fn new(storage: S) -> Self { Self::with_limits(storage, Limits::default()) }

    pub const fn with_limits(storage: S, limits: Limits) -> Self {
        Self { storage, limits, transaction: None }
    }

    fn transaction(&mut self) -> Result<&mut Transaction<S::Writer>, StagingError<S::Error>> {
        self.transaction.as_mut().filter(|transaction| !transaction.failed)
            .ok_or(StagingError::InvalidState)
    }
}

impl<S: SpillStorage> BodyFactory for StagingFactory<S> {
    type Body = StagedBody<<S::Writer as SpillWriter>::File>;
    type Error = StagingError<S::Error>;

    fn begin_message(&mut self) -> Result<(), Self::Error> {
        if self.transaction.is_some() { return Err(StagingError::InvalidState); }
        self.transaction = Some(Transaction { written: 0, framing: 0, failed: false, active: None });
        Ok(())
    }

    fn begin_body(&mut self, info: BodyInfo<'_>) -> Result<(), Self::Error> {
        let transaction = self.transaction()?;
        if transaction.active.is_some() { return Err(StagingError::InvalidState); }
        transaction.active = Some(Writer { segment: info.segment, bytes: 0, output: Output::Inline(Vec::new()) });
        Ok(())
    }

    fn write_body(&mut self, bytes: &[u8]) -> Result<(), Self::Error> {
        let transaction = self.transaction.as_mut().filter(|transaction| !transaction.failed)
            .ok_or(StagingError::InvalidState)?;
        let writer = transaction.active.as_mut().ok_or(StagingError::InvalidState)?;
        let count = u64::try_from(bytes.len()).map_err(|_| StagingError::TooLarge)?;
        let written = transaction.written.checked_add(count)
            .filter(|&total| total <= self.limits.max_total_bytes).ok_or(StagingError::TooLarge)?;
        let size = writer.bytes.checked_add(count).ok_or(StagingError::TooLarge)?;
        let framing = if writer.segment == Segment::Leaf {
            transaction.framing
        } else {
            transaction.framing.checked_add(count)
                .filter(|&total| total <= self.limits.max_framing_bytes).ok_or(StagingError::TooLarge)?
        };
        match &mut writer.output {
            Output::Inline(prior) if writer.segment == Segment::Leaf && size > MAX_INLINE_LEAF_BYTES as u64 => {
                let mut spill = self.storage.create().map_err(StagingError::Storage)?;
                spill.write_all(prior).map_err(StagingError::Storage)?;
                spill.write_all(bytes).map_err(StagingError::Storage)?;
                writer.output = Output::Spill(spill);
            }
            Output::Inline(prior) => {
                let max = if writer.segment == Segment::Leaf { MAX_INLINE_LEAF_BYTES } else { isize::MAX as usize };
                let size = usize::try_from(size).ok().filter(|&size| size <= max)
                    .ok_or(StagingError::TooLarge)?;
                if size > prior.capacity() {
                    let target = size.max(prior.capacity().saturating_mul(2).min(max));
                    prior.try_reserve_exact(target - prior.len()).map_err(|_| StagingError::Allocation)?;
                }
                prior.extend_from_slice(bytes);
            }
            Output::Spill(spill) => {
                if let Err(error) = spill.write_all(bytes) {
                    transaction.failed = true;
                    return Err(StagingError::Storage(error));
                }
            }
        }
        writer.bytes = size;
        transaction.written = written;
        transaction.framing = framing;
        Ok(())
    }

    fn finish_body(&mut self) -> Result<Self::Body, Self::Error> {
        let transaction = self.transaction()?;
        let Writer { bytes, output, .. } = transaction.active.take().ok_or(StagingError::InvalidState)?;
        match output {
            Output::Inline(bytes) => Ok(StagedBody::Inline(bytes)),
            Output::Spill(spill) => match spill.finish() {
                Ok(file) => Ok(StagedBody::File { file, encoded_size: bytes }),
                Err(error) => {
                    transaction.failed = true;
                    Err(StagingError::Storage(error))
                }
            },
        }
    }

    fn commit_message(&mut self) -> Result<(), Self::Error> {
        if self.transaction()?.active.is_some() { return Err(StagingError::InvalidState); }
        self.transaction = None;
        Ok(())
    }

    fn abort_message(&mut self) { self.transaction = None; }

    fn discard_body(&mut self, body: Self::Body) -> Result<(), Self::Error> {
        if self.transaction()?.active.is_some() { return Err(StagingError::InvalidState); }
        drop(body);
        Ok(())
    }
}
