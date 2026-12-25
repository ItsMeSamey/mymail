//! POP3 control-line and RETR/TOP framing. Bytes after a delimiter belong to
//! the next frame. End of input is never success without the required delimiter.

pub mod listing;
pub mod download;

/// Compact one control-line fragment. Preserve the Android protocol reader's
/// tolerance: LF ends the line, every CR is ignored, and all other bytes are
/// unsigned Latin-1 units. The unconsumed suffix is never written to.
pub fn control_line(bytes: &mut [u8]) -> (usize, usize, bool) {
    let mut written = 0;
    for pos in 0..bytes.len() {
        match bytes[pos] {
            b'\n' => return (pos + 1, written, true),
            b'\r' => {}
            byte => {
                bytes[written] = byte;
                written += 1;
            }
        }
    }
    (bytes.len(), written, false)
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Response {
    #[default]
    Start,
    Text,
    Dot,
    DotCr,
    Done,
}

impl Response {
    /// Returns (input consumed, output written). Discard a malformed response
    /// and close its connection rather than interpreting the remainder as mail.
    pub fn decode(&mut self, bytes: &mut [u8]) -> Option<(usize, usize)> {
        use Response::*;
        if *self == Done { return Some((0, 0)); }
        let mut written = 0;
        for pos in 0..bytes.len() {
            let byte = bytes[pos];
            *self = match (*self, byte) {
                (Start, b'.') => Dot,
                (Dot, b'\r') => DotCr,
                (DotCr, b'\n') => {
                    *self = Done;
                    return Some((pos + 1, written));
                }
                (DotCr, _) => return None,
                _ => {
                    bytes[written] = byte;
                    written += 1;
                    if byte == b'\n' { Start } else { Text }
                }
            };
        }
        Some((bytes.len(), written))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    #[test]
    fn control_line_preserves_bytes_and_stops_before_the_next_frame() {
        let wire = b"+OK st\ra\x80\xff\r\nnext\n";
        for width in 1..=wire.len() {
            let mut offset = 0;
            let mut output = Vec::new();
            for part in wire.chunks(width) {
                let mut block = part.to_vec();
                let (used, written, complete) = control_line(&mut block);
                assert_eq!(&block[used..], &part[used..]);
                output.extend_from_slice(&block[..written]);
                offset += used;
                if complete { break; }
            }
            assert_eq!(output, b"+OK sta\x80\xff");
            assert_eq!(&wire[offset..], b"next\n");
        }
    }

    #[test]
    fn empty_control_line_and_partial_control_input_have_distinct_receipts() {
        assert_eq!(control_line(&mut b"\n+OK".to_vec()), (1, 0, true));
        assert_eq!(control_line(&mut b"\r\n+OK".to_vec()), (2, 0, true));
        assert_eq!(control_line(&mut b"\r".to_vec()), (1, 0, false));
        assert_eq!(control_line(&mut b"+OK partial".to_vec()), (11, 11, false));
    }

    #[test]
    fn split_at_every_byte_and_leave_next_response_unread() {
        let wire = b"..first\r\n...\x80\r\nsecond\r\n.\r\n+OK next\r\n";
        for width in 1..=wire.len() {
            let mut state = Response::default();
            let mut out = Vec::new();
            let mut offset = 0;
            for part in wire.chunks(width) {
                let mut block = part.to_vec();
                let (read, written) = state.decode(&mut block).unwrap();
                offset += read;
                out.extend_from_slice(&block[..written]);
                if state == Response::Done { break; }
            }
            assert_eq!(state, Response::Done);
            assert_eq!(out, b".first\r\n..\x80\r\nsecond\r\n");
            assert_eq!(&wire[offset..], b"+OK next\r\n");
        }
    }

    #[test]
    fn partial_line_and_bare_lf_are_not_completion() {
        for partial in [b".".as_slice(), b".\r", b".\n", b"body\r\n"] {
            let mut state = Response::default();
            assert!(state.decode(&mut partial.to_vec()).is_some());
            assert_ne!(state, Response::Done);
        }
        assert!(Response::default().decode(&mut b".\rX".to_vec()).is_none());
    }
}

/// Android supplies message numbers from its current UIDL snapshot. Never
/// reinterpret a missing or invalid number as a request for an entire listing.
pub fn numbered_command(operation: i32, number: i32, lines: i32) -> Option<alloc::vec::Vec<u8>> {
    use pop3_codec::types::Command;
    let msg = u32::try_from(number).ok().filter(|n| *n != 0)?;
    let command = match (operation, lines) {
        (1, 0) => Command::Uidl { msg },
        (2, 0) => Command::List { msg },
        (3, 0) => Command::Retr { msg },
        (4, _) => Command::Top { msg, n: u32::try_from(lines).ok()? },
        (5, 0) => Command::Dele { msg },
        _ => return None,
    };
    let mut bytes = command.serialize();
    // The socket writer appends its own CRLF.
    bytes.truncate(bytes.strip_suffix(b"\r\n")?.len());
    Some(bytes)
}

#[test]
fn numbered_operations_never_widen_an_invalid_request() {
    assert_eq!(numbered_command(4, 9, 0).as_deref(), Some(&b"TOP 9 0"[..]));
    assert_eq!(numbered_command(3, 9, 0).as_deref(), Some(&b"RETR 9"[..]));
    assert!(numbered_command(4, 9, -1).is_none());
    assert!(numbered_command(1, 0, 0).is_none());
    assert!(numbered_command(5, -1, 0).is_none());
}
