//! SMTP mailbox and DNS-label grammar. Positions and size limits count UTF-16 units.
use alloc::{borrow::Cow, vec::Vec};
use core::net::{IpAddr, Ipv6Addr};

#[derive(Clone, Copy)]
pub struct Config {
    pub check_local_length: bool,
    pub check_total_length: bool,
    pub allow_quoted: bool,
    pub allow_required_quotes: bool,
    pub allow_empty: bool,
}

impl Config {
    pub const RELAXED: Self = Self {
        check_local_length: false,
        check_total_length: false,
        allow_quoted: true,
        allow_required_quotes: true,
        allow_empty: false,
    };

    pub const LIMITED: Self = Self {
        check_local_length: true,
        check_total_length: true,
        allow_quoted: false,
        allow_required_quotes: false,
        allow_empty: false,
    };
}

#[repr(u32)]
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
pub enum Error {
    End = 1,
    Trailing = 2,
    Local = 3,
    DotString = 4,
    QuotedString = 5,
    Domain = 6,
    Literal = 7,
    LocalLength = 8,
    LabelLength = 9,
    DomainLength = 10,
    TotalLength = 11,
    Quoted = 12,
    RequiresQuotes = 13,
    Empty = 14,
    ExpectedAt = 15,
    ExpectedQuote = 16,
    ExpectedLetDig = 17,
    Allocation = 18,
}

type Failure = (Error, usize);

fn ascii(c: u16) -> u8 {
    u8::try_from(c).unwrap_or(0xff)
}
fn atom(c: u16) -> bool {
    let c = ascii(c);
    c.is_ascii_alphanumeric() || b"!#$%&'*+-/=?^_`{|}~".contains(&c)
}
fn qtext(c: u16) -> bool {
    matches!(c, 32..=33 | 35..=91 | 93..=126)
}
fn dot_string(local: &[u16]) -> bool {
    local.split(|&c| c == 46).all(|part| !part.is_empty() && part.iter().copied().all(atom))
}

pub const LONG_LOCAL: u32 = 1;
pub const LONG_ADDRESS: u32 = 2;
pub const EMPTY_LOCAL: u32 = 4;
pub const NEEDS_QUOTES: u32 = 8;

pub struct Encoding<'a> {
    pub encoded: Cow<'a, [u16]>,
    pub warnings: u32,
}

pub fn encode(local: &[u16], domain_len: usize) -> Result<Encoding<'_>, Failure> {
    encode_local(local, domain_len, dot_string(local))
}

fn encode_local(local: &[u16], domain_len: usize, unquoted: bool) -> Result<Encoding<'_>, Failure> {
    let mut warnings = 0;
    let encoded = if unquoted {
        Cow::Borrowed(local)
    } else {
        warnings |= NEEDS_QUOTES;
        let mut quoted = Vec::new();
        let escapes = local.iter().filter(|&&c| !qtext(c)).count();
        let size = local.len().checked_add(escapes).and_then(|n| n.checked_add(2))
            .filter(|&n| n <= i32::MAX as usize).ok_or((Error::Allocation, 0))?;
        quoted.try_reserve_exact(size).map_err(|_| (Error::Allocation, 0))?;
        quoted.push(34);
        for &c in local {
            if !qtext(c) {
                quoted.push(92);
            }
            quoted.push(c);
        }
        quoted.push(34);
        Cow::Owned(quoted)
    };
    if local.is_empty() {
        warnings |= EMPTY_LOCAL;
    }
    if local.len() > 64 {
        warnings |= LONG_LOCAL;
    }
    if encoded.len().saturating_add(domain_len) >= 254 {
        warnings |= LONG_ADDRESS;
    }
    Ok(Encoding { encoded, warnings })
}

#[derive(Clone, Copy, PartialEq)]
enum Grammar { Smtp, Identity }

struct Parser<'a> {
    input: &'a [u16],
    pos: usize,
    grammar: Grammar,
}

impl<'a> Parser<'a> {
    fn peek(&self) -> Option<u8> {
        self.input.get(self.pos).copied().map(ascii)
    }
    fn take(&mut self, c: u8) -> bool {
        if self.peek() != Some(c) {
            return false;
        }
        self.pos += 1;
        true
    }
    fn expect(&mut self, c: u8, e: Error) -> Result<(), Failure> {
        if self.take(c) { Ok(()) } else { Err((e, self.pos)) }
    }

    fn local(&mut self, allow_quoted: bool) -> Result<Cow<'a, [u16]>, Failure> {
        match self.peek() {
            None => Err((Error::End, self.pos)),
            Some(b'"') if allow_quoted => self.quoted(),
            Some(b'"') => Err((Error::Quoted, self.pos)),
            Some(c) if atom(c.into()) => {
                let start = self.pos;
                loop {
                    let atom_start = self.pos;
                    while self.input.get(self.pos).copied().is_some_and(atom) {
                        self.pos += 1;
                    }
                    if self.pos == atom_start {
                        return Err((Error::DotString, self.pos));
                    }
                    if !self.take(b'.') {
                        break;
                    }
                }
                Ok(Cow::Borrowed(&self.input[start..self.pos]))
            }
            _ => Err((Error::Local, self.pos)),
        }
    }

    fn quoted(&mut self) -> Result<Cow<'a, [u16]>, Failure> {
        self.pos += 1;
        let mut start = self.pos;
        let mut decoded = Vec::new();
        while let Some(c) = self.peek() {
            match c {
                b'"' => break,
                b'\\' => {
                    let part = &self.input[start..self.pos];
                    decoded.try_reserve(part.len() + 1).map_err(|_| (Error::Allocation, self.pos))?;
                    decoded.extend_from_slice(part);
                    self.pos += 1;
                    let escaped = self.peek().ok_or((Error::End, self.pos))?;
                    self.pos += 1;
                    if !(32..=126).contains(&escaped) && !(self.grammar == Grammar::Identity && escaped == 9) {
                        return Err((Error::QuotedString, self.pos));
                    }
                    decoded.push(escaped.into());
                    start = self.pos;
                }
                c if qtext(c.into()) || (self.grammar == Grammar::Identity && c == 9) => self.pos += 1,
                _ => return Err((Error::QuotedString, self.pos)),
            }
        }
        let tail = &self.input[start..self.pos];
        self.expect(b'"', Error::ExpectedQuote)?;
        if decoded.is_empty() {
            return Ok(Cow::Borrowed(tail));
        }
        decoded.try_reserve(tail.len()).map_err(|_| (Error::Allocation, self.pos))?;
        decoded.extend_from_slice(tail);
        Ok(Cow::Owned(decoded))
    }

    fn domain(&mut self) -> Result<(), Failure> {
        let start = self.pos;
        let mut label;
        loop {
            label = self.pos;
            if !self.peek().is_some_and(|c| c.is_ascii_alphanumeric()) {
                return Err((Error::ExpectedLetDig, self.pos));
            }
            self.pos += 1;
            while self.peek().is_some_and(|c| {
                c.is_ascii_alphanumeric() || c == b'-' || (self.grammar == Grammar::Identity && c == b'_')
            }) {
                self.pos += 1;
            }
            if !ascii(self.input[self.pos - 1]).is_ascii_alphanumeric() {
                return Err((Error::ExpectedLetDig, self.pos));
            }
            if self.grammar == Grammar::Smtp && self.pos - label > 63 {
                return Err((Error::LabelLength, self.pos));
            }
            if !self.take(b'.') {
                break;
            }
        }
        if self.grammar == Grammar::Smtp && self.pos - start > 253 {
            return Err((Error::DomainLength, self.pos));
        }
        if self.grammar == Grammar::Identity && start != label && !ascii(self.input[label]).is_ascii_alphabetic() {
            return Err((Error::Domain, label));
        }
        if self.pos != self.input.len() {
            return Err((Error::Trailing, self.pos));
        }
        Ok(())
    }
}

pub fn domain(input: &[u16]) -> Result<(), Failure> {
    Parser { input, pos: 0, grammar: Grammar::Smtp }.domain()
}

pub fn parse<T>(
    input: &[u16],
    config: Config,
    finish: impl FnOnce(&[u16], &[u16], Encoding<'_>) -> T,
) -> Result<T, Failure> {
    let mut parser = Parser { input, pos: 0, grammar: Grammar::Smtp };
    let local = parser.local(config.allow_quoted)?;
    let at = parser.pos;
    parser.expect(b'@', Error::ExpectedAt)?;
    let start = parser.pos;
    match parser.peek() {
        None => return Err((Error::End, start)),
        Some(b'[') => return Err((Error::Literal, start)),
        Some(c) if c.is_ascii_alphanumeric() => (),
        _ => return Err((Error::Domain, start)),
    }
    parser.domain()?;
    let domain = &input[start..];
    let unquoted = input.first() != Some(&34) || dot_string(&local);
    let encoding = encode_local(&local, domain.len(), unquoted)?;
    let warnings = encoding.warnings;
    if config.check_total_length && warnings & LONG_ADDRESS != 0 {
        return Err((Error::TotalLength, input.len()));
    }
    if config.check_local_length && warnings & LONG_LOCAL != 0 {
        return Err((Error::LocalLength, at));
    }
    if !config.allow_required_quotes && warnings & NEEDS_QUOTES != 0 {
        return Err((Error::RequiresQuotes, 0));
    }
    if !config.allow_empty && warnings & EMPTY_LOCAL != 0 {
        return Err((Error::Empty, 1));
    }
    Ok(finish(&local, domain, encoding))
}

/// The existing identity editor and backup grammar permits underscores, quoted tabs,
/// and long labels. Only the last label of a multi-label hostname must start with a letter.
pub fn valid_identity(input: &[u16]) -> bool {
    let mut parser = Parser { input, pos: 0, grammar: Grammar::Identity };
    parser.local(true).is_ok_and(|local| !local.is_empty()) && parser.take(b'@') && parser.domain().is_ok()
}

pub(crate) fn blank(input: &[u16]) -> bool {
    // Kotlin Char.isWhitespace combines Character.isWhitespace and Character.isSpaceChar.
    input.iter().all(|c| matches!(c, 9..=13 | 28..=32 | 160 | 0x1680 | 0x2000..=0x200a |
        0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000))
}

#[repr(u32)]
pub enum AccountValidation { Valid, Blank, NotAllowed, InvalidOrUnsupported, Invalid }

pub fn account(input: &[u16]) -> AccountValidation {
    use AccountValidation::*;
    if blank(input) {
        return Blank;
    }
    match parse(input, Config::LIMITED, |_, _, _| ()) {
        Ok(()) => Valid,
        Err((Error::Literal | Error::LocalLength | Error::LabelLength | Error::DomainLength |
             Error::TotalLength | Error::Quoted | Error::RequiresQuotes | Error::Empty, _)) => NotAllowed,
        Err(_) if input.contains(&64) => InvalidOrUnsupported,
        Err(_) => Invalid,
    }
}

#[repr(u32)]
pub enum RecipientValidation { Accept, Skip, NonAscii }

/// Compose checks the extracted mailbox after display-name tokenization. Its host
/// grammar accepts a final DNS root dot and bare (non-unspecified) IPv6 addresses.
pub fn recipient(input: &[u16]) -> RecipientValidation {
    use RecipientValidation::*;
    let Some(at) = input.iter().rposition(|&c| c == 64) else { return Skip; };
    let host = &input[at + 1..];
    if blank(host) {
        return Skip;
    }
    if input.iter().any(|&c| c > 127) {
        return NonAscii;
    }
    if legal_host(host, false) { Accept } else { Skip }
}

/// Six full hex groups with separators, then a dotted IPv4 tail.
pub const MAX_IP_UNITS: usize = 6 * 5 + 15;

/// Strict bare literals for address classification and certificate display.
/// Keep numeric DNS labels separate. A zero first *decimal* octet is illegal,
/// including in a dotted tail; an equivalent pair of hex groups remains legal.
pub fn ip_literal(host: &[u16]) -> Option<IpAddr> {
    let mut bytes = [0; MAX_IP_UNITS];
    let input = bytes.get_mut(..host.len())?;
    for (dst, &unit) in input.iter_mut().zip(host) {
        if unit > 127 { return None; }
        *dst = unit as u8;
    }
    let text = core::str::from_utf8(input).ok()?;
    if let Some((_, tail)) = text.rsplit_once(':') {
        if tail.starts_with("0.") { return None; }
        let ip = text.parse::<Ipv6Addr>().ok()?;
        (!ip.is_unspecified()).then_some(IpAddr::V6(ip))
    } else {
        if text.starts_with("0.") { return None; }
        text.parse().ok().map(IpAddr::V4)
    }
}

/// Unlike Display, never compress zeros or emit an IPv4-mapped dotted suffix.
pub fn expanded_ipv6(ip: Ipv6Addr) -> [u16; 39] {
    let mut text = [b':' as u16; 39];
    for (word, column) in ip.segments().into_iter().zip(text.chunks_mut(5)) {
        for (digit, shift) in column.iter_mut().zip([12u32, 8, 4, 0]) {
            *digit = b"0123456789abcdef"[usize::from((word >> shift) & 15u16)] as u16;
        }
    }
    text
}

/// HostNameUtils accepts a final root dot, bare IPv6 and DNS labels matched
/// by the platform's Unicode case-insensitive ASCII letter range.
pub(crate) fn legal_host(host: &[u16], java_i_fold: bool) -> bool {
    if host.len() > 255 {
        return false;
    }
    if host.contains(&58) {
        return ip_literal(host).is_some();
    }
    let labels = host.strip_suffix(&[46]).unwrap_or(host);
    let alphanumeric = |c: u16| {
        ascii(c).is_ascii_alphanumeric() || matches!(c, 0x17f | 0x212a) ||
            (java_i_fold && matches!(c, 0x130 | 0x131))
    };
    labels.split(|&c| c == 46).all(|label| {
        (1..=63).contains(&label.len())
            && alphanumeric(label[0])
            && alphanumeric(label[label.len() - 1])
            && label.iter().all(|&c| alphanumeric(c) || c == 45)
    })
}

#[cfg(test)]
mod literal_tests {
    use super::*;
    use alloc::{string::String, vec::Vec};

    #[test]
    fn only_strict_literals_skip_hostname_handling() {
        let parse = |s: &str| ip_literal(&s.encode_utf16().collect::<Vec<_>>());
        assert!(matches!(parse("1.0.0.255"), Some(IpAddr::V4(_))));
        for text in ["0.1.2.3", "1.0.00.1", "1.2.3.256", "+1.2.3.4", "::ffff:0.1.2.3",
            "::ffff:1.00.2.3", "::", "::0", "1:2:3:4:5:6:7::8", "1::2::3", "::+1",
            "00000::1", "[::1]", "fe80::1%1", "::１", "::1\0"] {
            assert!(parse(text).is_none(), "{text}");
        }
        assert!(ip_literal(&[58, 58, 0xd800]).is_none());
        for (text, expected) in [
            ("::FFFF:192.0.2.128", "0000:0000:0000:0000:0000:ffff:c000:0280"),
            ("::ffff:0:1", "0000:0000:0000:0000:0000:ffff:0000:0001"),
            ("ffff:ffff:ffff:ffff:ffff:ffff:255.255.255.255", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"),
        ] {
            let Some(IpAddr::V6(ip)) = parse(text) else { panic!("{text}") };
            assert_eq!(String::from_utf16(&expanded_ipv6(ip)).unwrap(), expected);
        }
    }
}
