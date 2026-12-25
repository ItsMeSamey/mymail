//! Bounded buffering and optional wire line-ending normalization.
use alloc::vec::Vec;

use super::Read;

pub(super) enum Failure<E> {
    Source(E),
    InvalidReadCount,
    Resource,
}

pub(super) struct Buffered<'a, R: Read + ?Sized> {
    source: &'a mut R,
    bytes: Vec<u8>,
    next: usize,
    end: usize,
    eof: bool,
}

impl<'a, R: Read + ?Sized> Buffered<'a, R> {
    pub(super) fn new(source: &'a mut R) -> Result<Self, Failure<R::Error>> {
        const CAPACITY: usize = 8 * 1024;
        let mut bytes = Vec::new();
        bytes.try_reserve_exact(CAPACITY).map_err(|_| Failure::Resource)?;
        bytes.resize(CAPACITY, 0);
        Ok(Self { source, bytes, next: 0, end: 0, eof: false })
    }
}

impl<R: Read + ?Sized> Read for Buffered<'_, R> {
    type Error = Failure<R::Error>;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error> {
        if output.is_empty() || self.eof {
            return Ok(0);
        }
        if self.next == self.end {
            let count = self.source.read(&mut self.bytes).map_err(Failure::Source)?;
            if count > self.bytes.len() {
                return Err(Failure::InvalidReadCount);
            }
            if count == 0 {
                self.eof = true;
                return Ok(0);
            }
            self.next = 0;
            self.end = count;
        }
        let count = (self.end - self.next).min(output.len());
        output[..count].copy_from_slice(&self.bytes[self.next..self.next + count]);
        self.next += count;
        Ok(count)
    }
}

/// Copy an already buffered run, stopping before either CR or LF. Never
/// issue a source read or cross a held delimiter. Zero means use the normal
/// read path (not EOF). Only parser-owned adapters implement this contract.
pub(super) trait SpanRead: Read {
    fn plain(&mut self, output: &mut [u8]) -> usize;
}

impl<R: Read + ?Sized> SpanRead for Buffered<'_, R> {
    fn plain(&mut self, output: &mut [u8]) -> usize {
        let n = (self.end - self.next).min(output.len());
        let ready = &self.bytes[self.next..self.next + n];
        let n = ready.iter().position(|&b| matches!(b, b'\r' | b'\n')).unwrap_or(n);
        output[..n].copy_from_slice(&ready[..n]);
        self.next += n;
        n
    }
}

impl<E> SpanRead for Eol<'_, E> {
    fn plain(&mut self, output: &mut [u8]) -> usize {
        if self.pending_lf || self.deferred_error.is_some() { return 0; }
        let n = self.source.plain(output);
        if n != 0 { self.skip_lf_after_cr = false; }
        n
    }
}

pub(super) struct Eol<'a, E> {
    source: &'a mut dyn SpanRead<Error = E>,
    pending_lf: bool,
    skip_lf_after_cr: bool,
    deferred_error: Option<E>,
}

impl<'a, E> Eol<'a, E> {
    pub(super) fn new(source: &'a mut dyn SpanRead<Error = E>) -> Self {
        Self { source, pending_lf: false, skip_lf_after_cr: false, deferred_error: None }
    }
}

impl<E> Read for Eol<'_, E> {
    type Error = E;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, E> {
        if output.is_empty() {
            return Ok(0);
        }
        if let Some(error) = self.deferred_error.take() {
            return Err(error);
        }
        let mut count = 0;
        let mut byte = [0u8; 1];
        while count < output.len() {
            if self.pending_lf {
                self.pending_lf = false;
                output[count] = b'\n';
            } else {
                if output.len() - count > 1 {
                    count += self.plain(&mut output[count..]);
                    if count == output.len() { break; }
                }
                match self.source.read(&mut byte) {
                    Ok(0) => break,
                    Ok(_) => {}
                    Err(error) if count == 0 => return Err(error),
                    Err(error) => {
                        // Already produced output remains observable before the error.
                        self.deferred_error = Some(error);
                        break;
                    }
                }
                let byte = byte[0];
                let skip = self.skip_lf_after_cr && byte == b'\n';
                self.skip_lf_after_cr = byte == b'\r';
                if skip {
                    continue;
                }
                if matches!(byte, b'\r' | b'\n') {
                    output[count] = b'\r';
                    self.pending_lf = true;
                } else {
                    output[count] = byte;
                }
            }
            count += 1;
        }
        Ok(count)
    }
}
