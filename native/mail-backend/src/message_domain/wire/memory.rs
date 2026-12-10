//! In-memory adapters for bounded MIME input and body materialization.

use alloc::vec::Vec;
use core::convert::Infallible;

use super::{BodyFactory, BodyInfo, Read};

pub struct Slice<'a> {
    remaining: &'a [u8],
}

impl<'a> Slice<'a> {
    pub const fn new(input: &'a [u8]) -> Self {
        Self { remaining: input }
    }
}

impl Read for Slice<'_> {
    type Error = Infallible;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error> {
        let count = output.len().min(self.remaining.len());
        let (prefix, rest) = self.remaining.split_at(count);
        output[..count].copy_from_slice(prefix);
        self.remaining = rest;
        Ok(count)
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MemoryError {
    InvalidState,
    TooLarge,
    Allocation,
}

struct Transaction {
    total_bytes: usize,
    pending: Option<Vec<u8>>,
}

/// Collects original parser output up to a cumulative per-message byte limit.
/// Finished vectors are owned by the parser, which drops them on failed parses;
/// abort discards the active writer and resets the factory for the next message.
pub struct MemoryFactory {
    max_total_bytes: usize,
    transaction: Option<Transaction>,
}

impl MemoryFactory {
    pub const fn new(max_total_bytes: usize) -> Self {
        Self { max_total_bytes, transaction: None }
    }
}

impl BodyFactory for MemoryFactory {
    type Body = Vec<u8>;
    type Error = MemoryError;

    fn begin_message(&mut self) -> Result<(), Self::Error> {
        if self.transaction.is_some() {
            return Err(MemoryError::InvalidState);
        }
        self.transaction = Some(Transaction { total_bytes: 0, pending: None });
        Ok(())
    }

    fn begin_body(&mut self, _info: BodyInfo<'_>) -> Result<(), Self::Error> {
        let transaction = self.transaction.as_mut().ok_or(MemoryError::InvalidState)?;
        if transaction.pending.is_some() {
            return Err(MemoryError::InvalidState);
        }
        transaction.pending = Some(Vec::new());
        Ok(())
    }

    fn write_body(&mut self, bytes: &[u8]) -> Result<(), Self::Error> {
        let transaction = self.transaction.as_mut().ok_or(MemoryError::InvalidState)?;
        let pending = transaction.pending.as_mut().ok_or(MemoryError::InvalidState)?;
        let total = transaction.total_bytes.checked_add(bytes.len())
            .filter(|&total| total <= self.max_total_bytes)
            .ok_or(MemoryError::TooLarge)?;
        pending.try_reserve(bytes.len()).map_err(|_| MemoryError::Allocation)?;
        pending.extend_from_slice(bytes);
        transaction.total_bytes = total;
        Ok(())
    }

    fn finish_body(&mut self) -> Result<Self::Body, Self::Error> {
        self.transaction.as_mut()
            .and_then(|transaction| transaction.pending.take())
            .ok_or(MemoryError::InvalidState)
    }

    fn commit_message(&mut self) -> Result<(), Self::Error> {
        if self.transaction.as_ref().is_none_or(|transaction| transaction.pending.is_some()) {
            return Err(MemoryError::InvalidState);
        }
        self.transaction = None;
        Ok(())
    }

    fn discard_body(&mut self, body: Self::Body) -> Result<(), Self::Error> {
        drop(body);
        Ok(())
    }

    fn abort_message(&mut self) {
        self.transaction = None;
    }
}
