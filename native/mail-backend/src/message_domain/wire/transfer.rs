//! Streaming MIME transfer decoding for recursive message bodies and stores.
use alloc::vec::Vec;
use super::{input::{Failure, SpanRead}, Read};
use super::super::transfer::DisplayDecoder;

pub(super) struct Decoded<'a, E> {
    input: &'a mut dyn SpanRead<Error = Failure<E>>,
    base64: Option<bool>,
    decoder: DisplayDecoder,
    ready: Vec<u8>,
    cursor: usize,
    pub(super) pending_space_limit: usize,
}

impl<'a, E> Decoded<'a, E> {
    pub(super) fn new(input: &'a mut dyn SpanRead<Error = Failure<E>>, encoding: &str) -> Self {
        let base64 = if encoding.eq_ignore_ascii_case("base64") { Some(true) }
            else if encoding.eq_ignore_ascii_case("quoted-printable") { Some(false) }
            else { None };
        Self {
            input, base64, decoder: DisplayDecoder::default(),
            ready: Vec::new(), cursor: 0, pending_space_limit: usize::MAX,
        }
    }
}

impl<E> SpanRead for Decoded<'_, E> {
    fn plain(&mut self, output: &mut [u8]) -> usize {
        if self.base64.is_none() { self.input.plain(output) } else { 0 }
    }
}

impl<E> Read for Decoded<'_, E> {
    type Error = Failure<E>;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error> {
        if output.is_empty() { return Ok(0); }
        let Some(base64) = self.base64 else {
            let count = self.input.read(output)?;
            return if count <= output.len() { Ok(count) } else { Err(Failure::InvalidReadCount) };
        };

        let mut written = 0;
        while written < output.len() {
            if self.cursor < self.ready.len() {
                let n = (self.ready.len() - self.cursor).min(output.len() - written);
                output[written..written + n].copy_from_slice(&self.ready[self.cursor..self.cursor + n]);
                written += n;
                self.cursor += n;
            } else {
                if self.decoder.finished() { break; }
                let mut raw = [0; 256];
                let n = self.input.read(&mut raw)?;
                if n > raw.len() { return Err(Failure::InvalidReadCount); }
                self.cursor = 0;
                self.ready.clear();
                self.decoder.feed(&raw[..n], base64, n == 0, self.pending_space_limit,
                    &mut self.ready, usize::MAX).map_err(|_| Failure::Resource)?;
            }
        }
        Ok(written)
    }
}
