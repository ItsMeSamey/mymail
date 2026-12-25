//! SMTP DATA canonicalization, wrapping and dot transparency. A chunk
//! boundary is not an explicit MIME flush. The transaction owns the final dot.

pub const LINE: usize = 1000 - 2;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Boundary { Chunk, Flush, Finish }

#[derive(Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
enum Tail { Text, Cr, Lf, CompletedCr }

pub struct Body<'a> {
    line: &'a mut [u8; LINE],
    sent: usize,
    used: usize,
    space: usize,
    tail: Tail,
}

impl<'a> Body<'a> {
    /// Zero starts a new message. Offsets belong to this line only; neither
    /// a native pointer nor a global session is needed across host writes.
    pub fn resume(line: &'a mut [u8; LINE], cursor: u32) -> Option<Self> {
        let sent = (cursor & 1023) as usize;
        let used = ((cursor >> 10) & 1023) as usize;
        let space = ((cursor >> 20) & 1023) as usize;
        if used > LINE || sent > used || (space != 0 && (space < sent || space >= used || line[space] != b' ')) {
            return None;
        }
        let tail = [Tail::Text, Tail::Cr, Tail::Lf, Tail::CompletedCr][(cursor >> 30) as usize];
        Some(Self { line, sent, used, space, tail })
    }

    pub fn cursor(&self) -> u32 {
        (self.sent as u32) | (self.used as u32) << 10 | (self.space as u32) << 20 | (self.tail as u32) << 30
    }

    /// Normalization precedes wrapping, even when a chunk splits CRLF.
    /// On any sink error discard this attempt; do not replay a partial write.
    pub fn encode<E>(
        &mut self, input: &[u8], boundary: Boundary, mut emit: impl FnMut(&[u8]) -> Result<(), E>,
    ) -> Result<(), E> {
        for &byte in input {
            match (self.tail, byte) {
                (Tail::CompletedCr, b'\n') => {
                    self.tail = Tail::Lf;
                    continue;
                }
                (Tail::Cr, b'\n') => {}
                (Tail::Cr, _) => self.push(b'\n', &mut emit)?,
                (_, b'\n') => self.push(b'\r', &mut emit)?,
                _ => {}
            }
            self.push(byte, &mut emit)?;
            self.tail = match byte {
                b'\r' => Tail::Cr,
                b'\n' => Tail::Lf,
                _ => Tail::Text,
            };
        }
        if boundary == Boundary::Chunk {
            return Ok(());
        }
        if self.tail == Tail::Cr {
            self.push(b'\n', &mut emit)?;
            self.tail = Tail::CompletedCr;
        } else if boundary == Boundary::Finish && self.tail == Tail::Text {
            self.push(b'\r', &mut emit)?;
            self.push(b'\n', &mut emit)?;
            self.tail = Tail::Lf;
        }
        self.emit_until(self.used, &mut emit)?;
        self.sent = self.used;
        self.space = 0;
        Ok(())
    }

    // Stuff at the wire line boundary, not at input boundaries: a soft wrap can
    // move a period to column zero, and a flush can split an ordinary line.
    fn emit_until<E>(
        &self, end: usize, emit: &mut impl FnMut(&[u8]) -> Result<(), E>,
    ) -> Result<(), E> {
        if self.sent == end { return Ok(()); }
        if self.sent == 0 && self.line[0] == b'.' { emit(b".")?; }
        emit(&self.line[self.sent..end])
    }

    fn push<E>(&mut self, byte: u8, emit: &mut impl FnMut(&[u8]) -> Result<(), E>) -> Result<(), E> {
        if matches!(byte, b'\r' | b'\n') {
            // An exact-length line already fits. Never re-emit flushed text
            // or insert an extra blank line at its natural terminator.
            self.emit_until(self.used, emit)?;
            emit(&[byte])?;
            self.used = 0;
            self.sent = 0;
            self.space = 0;
            return Ok(());
        }
        if self.used == LINE {
            // Prefer replacing the last non-leading space; otherwise hard wrap.
            let end = if self.space == 0 { LINE } else { self.space };
            self.emit_until(end, emit)?;
            emit(b"\r\n")?;
            let next = (end + 1).min(LINE);
            self.line.copy_within(next..LINE, 0);
            self.used = LINE - next;
            self.sent = 0;
            self.space = 0;
        }
        if byte == b' ' { self.space = self.used; }
        self.line[self.used] = byte;
        self.used += 1;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn wire(parts: &[(&[u8], Boundary)]) -> Vec<u8> {
        let mut line = [0; LINE];
        let mut cursor = 0;
        let mut output = Vec::new();
        for &(input, boundary) in parts {
            let mut body = Body::resume(&mut line, cursor).unwrap();
            body.encode(input, boundary, |bytes| {
                output.extend_from_slice(bytes);
                Ok::<_, ()>(())
            }).unwrap();
            cursor = body.cursor();
        }
        output
    }

    #[test]
    fn transparency_survives_all_chunk_and_flush_splits() {
        let bytes = b".start\r\n.Hello . dots.\r\n..\r\n.\r\n...\r.\n.\x80.\xff";
        let expected = b"..start\r\n..Hello . dots.\r\n...\r\n..\r\n....\r\n..\r\n..\x80.\xff\r\n";
        for split in 0..=bytes.len() {
            for boundary in [Boundary::Chunk, Boundary::Flush] {
                assert_eq!(wire(&[(&bytes[..split], boundary), (&bytes[split..], Boundary::Finish)]), expected);
            }
        }
    }

    #[test]
    fn flush_does_not_duplicate_a_full_line_even_when_followed_by_a_wrap() {
        let line = [b'x'; LINE];
        for suffix in [b".z".as_slice(), b"\r\n.z"] {
            let out = wire(&[(&line, Boundary::Flush), (&[], Boundary::Flush), (suffix, Boundary::Finish)]);
            assert_eq!(&out[..LINE], &line);
            assert_eq!(&out[LINE..], b"\r\n..z\r\n");
        }
    }

    #[test]
    fn soft_wrap_rechecks_the_new_first_byte() {
        let mut line = [b'x'; LINE];
        line[LINE - 3..].copy_from_slice(b" .a");
        let out = wire(&[(&line, Boundary::Chunk), (b"b", Boundary::Finish)]);
        assert_eq!(&out[..LINE - 3], &line[..LINE - 3]);
        assert_eq!(&out[LINE - 3..], b"\r\n..ab\r\n");
    }
}
