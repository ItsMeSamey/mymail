//! A bounded streaming view ending at the next delimiter line. An enclosing
//! boundary view presents EOF first, so inner parsing cannot consume its line.
use alloc::{collections::VecDeque, vec::Vec};

use super::{input::SpanRead, Read};

#[derive(Clone, Copy)]
pub(super) struct Delimiter {
    pub closing: bool,
}

pub(super) struct Boundary<'a, E> {
    inner: &'a mut dyn SpanRead<Error = E>,
    prefix: &'a [u8],
    // Failed probes are replayed as ordinary bytes. Holding only the probe
    // (and two lookahead bytes) avoids buffering even very long body lines.
    probe: Vec<u8>,
    replay: VecDeque<u8>,
    output: VecDeque<u8>,
    pending_cr: bool,
    held_eol: Option<bool>, // Some(true): CRLF; Some(false): LF.
    line_start: bool,
    source_eof: bool,
    done: bool,
    invalid_count: bool,
    had_content: bool,
    end: Option<Delimiter>,
}

// Convert the Java UTF-16 boundary once per multipart, not per sibling.
pub(super) fn delimiter(boundary: &str) -> Vec<u8> {
    let mut prefix = Vec::with_capacity(boundary.len().saturating_add(2));
    prefix.extend_from_slice(b"--");
    prefix.extend(boundary.encode_utf16().map(|unit| unit as u8));
    prefix
}

impl<'a, E> Boundary<'a, E> {
    pub fn new(inner: &'a mut dyn SpanRead<Error = E>, prefix: &'a [u8]) -> Self {
        Self {
            inner,
            prefix,
            probe: Vec::new(),
            replay: VecDeque::new(),
            output: VecDeque::new(),
            pending_cr: false,
            held_eol: None,
            line_start: true,
            source_eof: false,
            done: false,
            invalid_count: false,
            had_content: false,
            end: None,
        }
    }

    pub fn end(&self) -> Option<Delimiter> {
        self.end
    }

    pub fn had_content(&self) -> bool {
        self.had_content
    }

    /// Whether delimiter scanning already observed the enclosing source end.
    pub fn source_ended(&self) -> bool {
        self.source_eof && !self.invalid_count && self.replay.is_empty()
    }

    pub fn invalid_read_count(&self) -> bool {
        self.invalid_count
    }

    fn byte(&mut self) -> Result<Option<u8>, E> {
        if let Some(byte) = self.replay.pop_front() {
            return Ok(Some(byte));
        }
        if self.source_eof {
            return Ok(None);
        }
        let mut byte = [0];
        match self.inner.read(&mut byte)? {
            1 => Ok(Some(byte[0])),
            count => {
                self.invalid_count = count != 0;
                self.source_eof = true;
                Ok(None)
            }
        }
    }

    fn flush_eol(&mut self) {
        if let Some(crlf) = self.held_eol.take() {
            if crlf {
                self.output.push_back(b'\r');
            }
            self.output.push_back(b'\n');
        }
    }

    fn content(&mut self, byte: u8) {
        self.had_content = true;
        self.flush_eol();
        self.line_start = byte == b'\n';
        if self.line_start {
            self.held_eol = Some(core::mem::take(&mut self.pending_cr));
        } else {
            if self.pending_cr {
                self.output.push_back(b'\r');
            }
            self.pending_cr = byte == b'\r';
            if !self.pending_cr {
                self.output.push_back(byte);
            }
        }
    }

    fn take_probe_byte(&mut self) -> Result<Option<u8>, E> {
        let byte = self.byte()?;
        self.probe.extend(byte);
        Ok(byte)
    }

    fn failed_probe(&mut self) {
        let first = self.probe[0];
        for byte in self.probe.drain(..).skip(1).rev() {
            self.replay.push_front(byte);
        }
        self.content(first);
    }

    fn finish_at_eof(&mut self) {
        self.flush_eol();
        if core::mem::take(&mut self.pending_cr) {
            self.output.push_back(b'\r');
        }
        self.done = true;
    }

    fn probe_line(&mut self) -> Result<(), E> {
        // Most lines are not delimiter candidates. Do not stage their
        // first byte in a new probe buffer just to replay it immediately.
        match self.byte()? {
            Some(b'-') => self.probe.push(b'-'),
            Some(byte) => { self.content(byte); return Ok(()); }
            None => { self.finish_at_eof(); return Ok(()); }
        }
        for i in 1..self.prefix.len() {
            if self.take_probe_byte()? != Some(self.prefix[i]) {
                self.failed_probe();
                return Ok(());
            }
        }

        let suffix = self.take_probe_byte()?;
        let (mut closing, mut tail) = match suffix {
            None if !self.invalid_count => (false, None),
            Some(byte @ (b' ' | b'\t' | b'\r' | b'\n')) => (false, Some(byte)),
            Some(b'-') if self.take_probe_byte()? == Some(b'-') => (true, Some(b'-')),
            _ => {
                self.failed_probe();
                return Ok(());
            }
        };
        self.probe.clear();
        self.held_eol = None;
        // Mime4j ignores the rest of the delimiter line but recognizes the
        // closing marker anywhere in that tail, not just beside the prefix.
        let mut dash = false;
        while let Some(byte) = tail {
            if byte == b'\n' {
                break;
            }
            closing |= dash && byte == b'-';
            dash = byte == b'-';
            tail = self.byte()?;
        }
        self.end = Some(Delimiter { closing });
        self.done = true;
        Ok(())
    }
}

impl<E> SpanRead for Boundary<'_, E> {
    fn plain(&mut self, output: &mut [u8]) -> usize {
        if self.line_start || self.done || self.pending_cr || self.held_eol.is_some() ||
            self.source_eof || !self.replay.is_empty() || !self.output.is_empty() {
            return 0;
        }
        // The first byte of this line already failed the delimiter probe.
        // All enclosing boundaries have to agree before copying directly.
        self.inner.plain(output)
    }
}

impl<E> Read for Boundary<'_, E> {
    type Error = E;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, E> {
        let mut written = 0;
        while written < output.len() {
            if let Some(byte) = self.output.pop_front() {
                output[written] = byte;
                written += 1;
            } else if self.done {
                break;
            } else if self.line_start {
                self.probe_line()?;
            } else {
                if output.len() - written > 1 {
                    let n = self.plain(&mut output[written..]);
                    if n != 0 {
                        written += n;
                        continue;
                    }
                }
                match self.byte()? {
                    Some(byte) => self.content(byte),
                    None => self.finish_at_eof(),
                }
            }
        }
        Ok(written)
    }
}
