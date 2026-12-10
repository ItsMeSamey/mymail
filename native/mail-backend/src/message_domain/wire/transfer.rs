//! Streaming MIME transfer decoding for recursive message bodies.

use alloc::{collections::VecDeque, vec::Vec};

use super::{input::Failure, Read};
use super::super::transfer::{display_space, hex, sextet};

enum Encoding {
    Identity,
    Base64 { done: bool },
    Quoted { last_cr: bool, blanks: Vec<u8> },
}

pub(super) struct Decoded<'a, E> {
    input: &'a mut dyn Read<Error = Failure<E>>,
    encoding: Encoding,
    raw: [u8; 256],
    start: usize,
    end: usize,
    eof: bool,
    ready: VecDeque<u8>,
}

impl<'a, E> Decoded<'a, E> {
    pub(super) fn new(input: &'a mut dyn Read<Error = Failure<E>>, encoding: &str) -> Self {
        let encoding = if encoding.eq_ignore_ascii_case("base64") {
            Encoding::Base64 { done: false }
        } else if encoding.eq_ignore_ascii_case("quoted-printable") {
            Encoding::Quoted { last_cr: false, blanks: Vec::new() }
        } else {
            Encoding::Identity
        };
        Self {
            input, encoding,
            raw: [0; 256], start: 0, end: 0, eof: false,
            ready: VecDeque::new(),
        }
    }

    fn peek(&mut self, index: usize) -> Result<Option<u8>, Failure<E>> {
        while index >= self.end - self.start && !self.eof {
            self.raw.copy_within(self.start..self.end, 0);
            self.end -= self.start;
            self.start = 0;
            let capacity = self.raw.len() - self.end;
            let count = self.input.read(&mut self.raw[self.end..])?;
            if count > capacity {
                return Err(Failure::InvalidReadCount);
            }
            self.end += count;
            self.eof = count == 0;
        }
        Ok((index < self.end - self.start).then(|| self.raw[self.start + index]))
    }

    fn next(&mut self) -> Result<Option<u8>, Failure<E>> {
        let byte = self.peek(0)?;
        if byte.is_some() {
            self.start += 1;
        }
        Ok(byte)
    }

    fn base64(&mut self) -> Result<bool, Failure<E>> {
        let mut data = 0u32;
        let mut len = 0;
        while let Some(byte) = self.next()? {
            if byte == b'=' {
                self.encoding = Encoding::Base64 { done: true };
                match len {
                    2 => self.ready.push_back((data >> 4) as u8),
                    3 => self.ready.extend([(data >> 10) as u8, (data >> 2) as u8]),
                    _ => {}
                }
                return Ok(!self.ready.is_empty());
            }
            if let Some(digit) = sextet(byte) {
                data = (data << 6) | u32::from(digit);
                len += 1;
                if len == 4 {
                    self.ready.extend([(data >> 16) as u8, (data >> 8) as u8, data as u8]);
                    return Ok(true);
                }
            }
        }
        self.encoding = Encoding::Base64 { done: true };
        Ok(false)
    }

    fn quoted(&mut self) -> Result<bool, Failure<E>> {
        let Some(byte) = self.next()? else { return Ok(false) };
        let following = if byte == b'=' { self.next()? } else { None };
        let mut third = None;
        let mut line_after_double = false;
        let mut saw_soft_cr = false;
        match following {
            Some(b'=') => {
                line_after_double = match self.peek(0)? {
                    Some(b'\n') => true,
                    Some(b'\r') => self.peek(1)? == Some(b'\n'),
                    _ => false,
                };
            }
            Some(b'\r') => saw_soft_cr = self.peek(0)? == Some(b'\n'),
            Some(next) if !display_space(next) => third = self.next()?,
            _ => {}
        }

        let Encoding::Quoted { last_cr, blanks } = &mut self.encoding else { unreachable!() };
        // Four bytes cover a preceding bare CR and any new small emission.
        self.ready.try_reserve(4).map_err(|_| Failure::Resource)?;
        if *last_cr && byte != b'\n' {
            self.ready.push_back(b'\r');
        }
        *last_cr = byte == b'\r';
        match byte {
            b'\r' => {}
            b'\n' => {
                if blanks.first() != Some(&b'=') {
                    self.ready.extend(*b"\r\n");
                }
                blanks.clear();
            }
            b'=' => {
                flush(&mut self.ready, blanks)?;
                match following {
                    Some(b'=') => {
                        self.ready.push_back(b'=');
                        if line_after_double {
                            blanks.try_reserve(1).map_err(|_| Failure::Resource)?;
                            blanks.push(b'=');
                        }
                    }
                    Some(next) if display_space(next) => {
                        *last_cr = saw_soft_cr;
                        if next != b'\n' {
                            blanks.try_reserve(2).map_err(|_| Failure::Resource)?;
                            blanks.extend([b'=', next]);
                        }
                    }
                    Some(next) => {
                        if let Some((upper, lower)) = hex(next).zip(third.and_then(hex)) {
                            self.ready.push_back((upper << 4) | lower);
                        } else {
                            self.ready.extend([b'=', next]);
                            self.ready.extend(third);
                        }
                    }
                    None => self.ready.push_back(b'='),
                }
            }
            _ if display_space(byte) => {
                // The exact bytes must be kept until a decisive character:
                // LF/EOF discards them, but ordinary text preserves them.
                blanks.try_reserve(1).map_err(|_| Failure::Resource)?;
                blanks.push(byte);
            }
            _ => {
                flush(&mut self.ready, blanks)?;
                self.ready.push_back(byte);
            }
        }
        Ok(true)
    }
}

fn flush<E>(ready: &mut VecDeque<u8>, blanks: &mut Vec<u8>) -> Result<(), Failure<E>> {
    let needed = blanks.len().checked_add(3).ok_or(Failure::Resource)?;
    ready.try_reserve(needed).map_err(|_| Failure::Resource)?;
    ready.extend(blanks.drain(..));
    Ok(())
}

impl<E> Read for Decoded<'_, E> {
    type Error = Failure<E>;

    fn read(&mut self, output: &mut [u8]) -> Result<usize, Self::Error> {
        if output.is_empty() {
            return Ok(0);
        }
        if matches!(self.encoding, Encoding::Identity) {
            let count = self.input.read(output)?;
            return if count <= output.len() { Ok(count) } else { Err(Failure::InvalidReadCount) };
        }
        self.ready.try_reserve(3).map_err(|_| Failure::Resource)?;

        let mut written = 0;
        while written < output.len() {
            if let Some(byte) = self.ready.pop_front() {
                output[written] = byte;
                written += 1;
            } else {
                let more = match self.encoding {
                    Encoding::Base64 { done: false } => self.base64()?,
                    Encoding::Quoted { .. } => self.quoted()?,
                    _ => false,
                };
                if !more {
                    break;
                }
            }
        }
        Ok(written)
    }
}
