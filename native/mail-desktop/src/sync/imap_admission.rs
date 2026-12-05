//! IMAP admission after server-verified implicit TLS. The caller configures I/O
//! timeouts and supplies only an already authorized session for this account/server.
use std::fmt;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::time::{Duration, Instant};

pub struct Bearer<'a> {
    pub username: &'a str,
    pub token: &'a str,
}
pub trait Xoauth2Session {
    fn credentials(&mut self) -> Option<Bearer<'_>>;
}
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub enum AdmissionError {
    NeedsSignIn,
    Rejected,
    InvalidReply,
    Io,
}
impl fmt::Display for AdmissionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::NeedsSignIn => "IMAP account needs sign-in",
            Self::Rejected => "IMAP server refused admission",
            Self::InvalidReply => "Invalid IMAP admission response",
            Self::Io => "IMAP admission transport error",
        })
    }
}
impl std::error::Error for AdmissionError {}

/// Keep data that the greeting/handshake reader already read from the socket.
pub struct Session<S>(BufReader<S>);
impl<S> Session<S> {
    pub fn into_reader(self) -> BufReader<S> {
        self.0
    }
}
impl<S: Read> Read for Session<S> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.0.read(buf)
    }
}
impl<S: Write> Write for Session<S> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.0.get_mut().write(buf)
    }
    fn flush(&mut self) -> io::Result<()> {
        self.0.get_mut().flush()
    }
}
struct Admission<S> {
    session: Session<S>,
    left: usize,
    lines: u8,
    start: Instant,
}
impl<S: Read + Write> Admission<S> {
    fn line(&mut self, out: &mut Vec<u8>) -> Result<(), AdmissionError> {
        self.lines = self
            .lines
            .checked_sub(1)
            .ok_or(AdmissionError::InvalidReply)?;
        out.clear();
        loop {
            if self.start.elapsed() >= Duration::from_secs(30) {
                return Err(AdmissionError::Io);
            }
            let chunk = self.session.0.fill_buf().map_err(|_| AdmissionError::Io)?;
            if chunk.is_empty() {
                return Err(AdmissionError::Io);
            }
            let lf = chunk.iter().position(|&ch| ch == b'\n');
            let take = lf.map_or(chunk.len(), |p| p + 1);
            self.left = self
                .left
                .checked_sub(take)
                .ok_or(AdmissionError::InvalidReply)?;
            if out.len() + take > 16 * 1024 {
                return Err(AdmissionError::InvalidReply);
            }
            out.extend_from_slice(&chunk[..take]);
            self.session.0.consume(take);
            if lf.is_some() {
                if !out.ends_with(b"\r\n") {
                    return Err(AdmissionError::InvalidReply);
                }
                out.truncate(out.len() - 2);
                if out.iter().any(|&b| b < b' ' || b == 127) {
                    return Err(AdmissionError::InvalidReply);
                }
                return Ok(());
            }
        }
    }
    fn send(&mut self, data: &[u8]) -> Result<(), AdmissionError> {
        self.session
            .write_all(data)
            .and_then(|()| self.session.flush())
            .map_err(|_| AdmissionError::Io)
    }
}
fn words(line: &[u8]) -> impl Iterator<Item = &[u8]> {
    line.split(|&b| b == b' ')
}
fn status(atom: &[u8]) -> Result<(), AdmissionError> {
    if atom.eq_ignore_ascii_case(b"OK") {
        Ok(())
    } else if [b"NO".as_slice(), b"BAD", b"BYE"]
        .iter()
        .any(|v| atom.eq_ignore_ascii_case(v))
    {
        Err(AdmissionError::Rejected)
    } else {
        Err(AdmissionError::InvalidReply)
    }
}

// Encode directly from borrowed segments, without a second cleartext token.
fn response(auth: Bearer<'_>) -> Result<Vec<u8>, AdmissionError> {
    if auth.username.is_empty()
        || auth.username.len() > 1024
        || auth.username.chars().any(char::is_control)
        || auth.token.is_empty()
        || auth.token.len() > 16 * 1024
        || !auth.token.bytes().all(|b| (33..127).contains(&b))
    {
        return Err(AdmissionError::NeedsSignIn);
    }
    const ABC: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let parts = [
        b"user=".as_slice(),
        auth.username.as_bytes(),
        b"\x01auth=Bearer ",
        auth.token.as_bytes(),
        b"\x01\x01",
    ];
    let mut out =
        Vec::with_capacity(parts.iter().map(|s| s.len()).sum::<usize>().div_ceil(3) * 4 + 2);
    let mut input = parts.into_iter().flatten().copied();
    while let Some(a) = input.next() {
        let b = input.next();
        let c = input.next();
        let mid = b.unwrap_or(0);
        let end = c.unwrap_or(0);
        out.extend_from_slice(&[
            ABC[(a >> 2) as usize],
            ABC[((a << 4 | mid >> 4) & 63) as usize],
            if b.is_some() {
                ABC[((mid << 2 | end >> 6) & 63) as usize]
            } else {
                b'='
            },
            if c.is_some() {
                ABC[(end & 63) as usize]
            } else {
                b'='
            },
        ]);
    }
    out.extend_from_slice(b"\r\n");
    Ok(out)
}

/// Admit PREAUTH or perform XOAUTH2. No session callback is invoked until the
/// server advertises the compatible mechanism on the verified TLS channel.
pub fn admit<S: Read + Write>(
    tls: S,
    provider: Option<&mut dyn Xoauth2Session>,
) -> Result<Session<S>, AdmissionError> {
    let mut wire = Admission {
        session: Session(BufReader::new(tls)),
        left: 64 * 1024,
        lines: 64,
        start: Instant::now(),
    };
    let mut line = Vec::new();
    wire.line(&mut line)?;
    {
        let mut greeting = words(&line);
        if greeting.next() != Some(b"*") {
            return Err(AdmissionError::InvalidReply);
        }
        let kind = greeting.next().ok_or(AdmissionError::InvalidReply)?;
        if kind.eq_ignore_ascii_case(b"PREAUTH") {
            return Ok(wire.session);
        }
        status(kind)?;
    }
    let provider = provider.ok_or(AdmissionError::NeedsSignIn)?;
    wire.send(b"A1 CAPABILITY\r\n")?;
    let mut xoauth2 = false;
    loop {
        wire.line(&mut line)?;
        let mut fields = words(&line);
        let tag = fields.next().ok_or(AdmissionError::InvalidReply)?;
        let kind = fields.next().ok_or(AdmissionError::InvalidReply)?;
        if tag == b"A1" {
            status(kind)?;
            break;
        }
        if tag != b"*" {
            return Err(AdmissionError::InvalidReply);
        }
        if kind.eq_ignore_ascii_case(b"CAPABILITY") {
            xoauth2 = fields.any(|s| s.eq_ignore_ascii_case(b"AUTH=XOAUTH2"));
        } else {
            status(kind)?;
        }
    }
    if !xoauth2 {
        return Err(AdmissionError::NeedsSignIn);
    }
    let mut encoded = Some(response(
        provider.credentials().ok_or(AdmissionError::NeedsSignIn)?,
    )?);
    wire.send(b"A2 AUTHENTICATE XOAUTH2\r\n")?;
    let mut challenged = false;
    loop {
        wire.line(&mut line)?;
        let mut fields = words(&line);
        let first = fields.next().ok_or(AdmissionError::InvalidReply)?;
        if first == b"+" {
            if let Some(bytes) = encoded.take() {
                if fields.any(|v| !v.is_empty()) {
                    return Err(AdmissionError::InvalidReply);
                }
                wire.send(&bytes)?;
            } else if !challenged {
                wire.send(b"\r\n")?; // Finish error challenge without replaying the token.
                challenged = true;
            } else {
                return Err(AdmissionError::InvalidReply);
            }
            continue;
        }
        let kind = fields.next().ok_or(AdmissionError::InvalidReply)?;
        if first == b"A2" {
            status(kind)?;
            if encoded.is_some() || challenged {
                return Err(AdmissionError::InvalidReply);
            }
            return Ok(wire.session);
        }
        if first != b"*" {
            return Err(AdmissionError::InvalidReply);
        }
        status(kind)?;
    }
}

#[cfg(test)]
#[path = "imap_admission_tests.rs"]
mod tests;
