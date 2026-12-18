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
    NoEntry,
    VaultUnavailable,
    Rejected,
    InvalidReply,
    Io,
}
impl fmt::Display for AdmissionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::NeedsSignIn => "IMAP account needs sign-in",
            Self::NoEntry => super::vault::MISSING,
            Self::VaultUnavailable => super::vault::UNAVAILABLE,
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

/// One bounded response. Never log the payload, including on error. Wipe
/// the initialized bytes before releasing the allocation on any exit path.
pub(super) struct Response(Vec<u8>);
impl Drop for Response {
    fn drop(&mut self) {
        for byte in &mut self.0 { unsafe { std::ptr::write_volatile(byte, 0); } }
    }
}

impl Response {
    // Stream parts through the same padded encoder used for MIME. A zero
    // wrap width inserts no line endings; only the SASL terminator follows.
    fn segments(parts: &[&[u8]]) -> Result<Self, AdmissionError> {
        let bytes = parts.iter().map(|s| s.len()).sum::<usize>();
        let mut out = Self(Vec::with_capacity(bytes.div_ceil(3) * 4 + 2));
        let mut state = [0; 3];
        for (i, part) in parts.iter().enumerate() {
            mail_backend::mime_transfer::transfer(&mut state, true, 0, &[], part, i + 1 == parts.len(),
                |bytes| { out.0.extend_from_slice(bytes); Some(()) })
                .ok_or(AdmissionError::NeedsSignIn)?;
        }
        out.0.extend_from_slice(b"\r\n");
        Ok(out)
    }

    fn oauth(auth: Bearer<'_>) -> Result<Self, AdmissionError> {
        if auth.username.is_empty() || auth.username.len() > 1024 || auth.username.chars().any(char::is_control)
            || auth.token.is_empty() || auth.token.len() > 16 * 1024
            || !auth.token.bytes().all(|b| (33..127).contains(&b)) {
            return Err(AdmissionError::NeedsSignIn);
        }
        Self::segments(&[b"user=", auth.username.as_bytes(), b"\x01auth=Bearer ", auth.token.as_bytes(), b"\x01\x01"])
    }

    pub(super) fn app_password(user: &str, password: &str) -> Result<Self, AdmissionError> {
        if user.is_empty() || user.len() > 1024 || user.chars().any(char::is_control)
            || password.is_empty() || password.len() > 1024 || password.chars().any(char::is_control) {
            return Err(AdmissionError::NeedsSignIn);
        }
        // RFC 4616: no explicit authorization identity. Never route through LOGIN.
        Self::segments(&[b"\0", user.as_bytes(), b"\0", password.as_bytes()])
    }
}

pub(super) enum Method<'a> {
    OAuth(&'a mut dyn Xoauth2Session),
    AppPassword(&'a mut dyn FnMut() -> Result<Response, AdmissionError>),
}

#[cfg(test)]
pub fn admit<S: Read + Write>(
    tls: S, provider: Option<&mut dyn Xoauth2Session>,
) -> Result<Session<S>, AdmissionError> {
    admit_bound(tls, provider.map(Method::OAuth), || true)
}

/// Called after implicit TLS verification. A selected authentication method
/// cannot silently become PREAUTH (possibly a different signed-in identity).
pub(super) fn admit_bound<S: Read + Write>(
    tls: S,
    provider: Option<Method<'_>>,
    current: impl Fn() -> bool,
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
            if provider.is_some() { return Err(AdmissionError::Rejected); }
            return Ok(wire.session);
        }
        status(kind)?;
    }
    let mut provider = provider.ok_or(AdmissionError::NeedsSignIn)?;
    let (offer, command): (&[u8], &[u8]) = match &provider {
        Method::OAuth(_) => (b"AUTH=XOAUTH2", b"A2 AUTHENTICATE XOAUTH2\r\n"),
        Method::AppPassword(_) => (b"AUTH=PLAIN", b"A2 AUTHENTICATE PLAIN\r\n"),
    };
    wire.send(b"A1 CAPABILITY\r\n")?;
    let mut supported = false;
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
            supported = fields.any(|s| s.eq_ignore_ascii_case(offer));
        } else {
            status(kind)?;
        }
    }
    if !supported || !current() {
        return Err(AdmissionError::NeedsSignIn);
    }
    wire.send(command)?;
    let mut sent = false;
    let mut challenged = false;
    loop {
        wire.line(&mut line)?;
        let mut fields = words(&line);
        let first = fields.next().ok_or(AdmissionError::InvalidReply)?;
        if first == b"+" {
            if !sent {
                if fields.any(|v| !v.is_empty()) || !current() {
                    return Err(AdmissionError::InvalidReply);
                }
                let response = match &mut provider {
                    Method::OAuth(provider) => Response::oauth(provider.credentials().ok_or(AdmissionError::NeedsSignIn)?)?,
                    Method::AppPassword(load) => load()?,
                };
                // A system prompt can block, change the active account or
                // outlive the original handshake deadline. Fail before writing.
                if wire.start.elapsed() >= Duration::from_secs(30) || !current() {
                    return Err(AdmissionError::NeedsSignIn);
                }
                wire.send(&response.0)?;
                sent = true;
            } else if !challenged && matches!(&provider, Method::OAuth(_)) {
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
            if !sent || challenged || !current() {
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
