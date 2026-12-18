//! Lossless JSON syntax for persisted pending commands. Never format raw values
//! or source fragments into diagnostics.

use alloc::{string::String, vec::Vec};
use core::char::decode_utf16;
use super::scope::{FieldKind, ScopeFields};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(super) enum Error {
    Syntax,
    Depth,
    Trailing,
}

pub(super) struct Node<'a> {
    pub raw: &'a str,
    pub value: Value<'a>,
}

pub(super) enum Value<'a> {
    Null,
    Bool(bool),
    Number(&'a str),
    String(Vec<u16>),
    Array(Vec<Node<'a>>),
    Object(Vec<(Vec<u16>, Node<'a>)>),
    OpaqueScope,
}

#[cfg(test)]
fn parse(input: &str) -> Result<Node<'_>, Error> {
    parse_command(input, false)
}

pub(super) fn parse_command(input: &str, admits_scope: bool) -> Result<Node<'_>, Error> {
    let mut parser = Parser { input, at: 0, admits_scope };
    let node = parser.node(0)?;
    parser.space();
    if parser.at != input.len() { return Err(Error::Trailing); }
    Ok(node)
}

pub(super) fn parse_scope(input: &str) -> Result<Node<'_>, Error> {
    let mut parser = Parser { input, at: 0, admits_scope: true };
    let node = parser.scope_node()?;
    if parser.at != input.len() || node.raw != input { return Err(Error::Trailing); }
    Ok(node)
}

struct Parser<'a> {
    input: &'a str,
    at: usize,
    admits_scope: bool,
}

impl<'a> Parser<'a> {
    fn peek(&self) -> Option<u8> {
        self.input.as_bytes().get(self.at).copied()
    }

    fn space(&mut self) {
        while matches!(self.peek(), Some(b' ' | b'\t' | b'\r' | b'\n')) {
            self.at += 1;
        }
    }

    fn take(&mut self, byte: u8) -> bool {
        if self.peek() != Some(byte) { return false; }
        self.at += 1;
        true
    }

    fn require(&mut self, byte: u8) -> Result<(), Error> {
        if self.take(byte) { Ok(()) } else { Err(Error::Syntax) }
    }

    fn keyword(&mut self, keyword: &[u8]) -> Result<(), Error> {
        let tail = &self.input.as_bytes()[self.at..];
        let candidate = tail.get(..keyword.len()).ok_or(Error::Syntax)?;
        if !candidate.eq_ignore_ascii_case(keyword) { return Err(Error::Syntax); }
        self.at += keyword.len();
        Ok(())
    }

    fn node(&mut self, depth: usize) -> Result<Node<'a>, Error> {
        self.space();
        let start = self.at;
        let value = match self.peek() {
            Some(b'n' | b'N') => { self.keyword(b"null")?; Value::Null }
            Some(b't' | b'T') => { self.keyword(b"true")?; Value::Bool(true) }
            Some(b'f' | b'F') => { self.keyword(b"false")?; Value::Bool(false) }
            Some(b'"') => Value::String(self.string()?),
            Some(b'-' | b'0'..=b'9') => Value::Number(self.number()?),
            Some(b'[') => Value::Array(self.array(depth)?),
            Some(b'{') => Value::Object(self.object(depth)?),
            _ => return Err(Error::Syntax),
        };
        Ok(Node { raw: &self.input[start..self.at], value })
    }

    fn digits(&mut self) {
        while matches!(self.peek(), Some(b'0'..=b'9')) { self.at += 1; }
    }

    fn nonempty_digits(&mut self) -> Result<(), Error> {
        let start = self.at;
        self.digits();
        if self.at != start { Ok(()) } else { Err(Error::Syntax) }
    }

    fn number(&mut self) -> Result<&'a str, Error> {
        let start = self.at;
        self.take(b'-');
        if self.take(b'0') {
            if matches!(self.peek(), Some(b'0'..=b'9')) { return Err(Error::Syntax); }
        } else {
            self.nonempty_digits()?;
        }
        if self.take(b'.') { self.nonempty_digits()?; }
        if self.take(b'e') || self.take(b'E') {
            if !self.take(b'+') { self.take(b'-'); }
            self.nonempty_digits()?;
        }
        Ok(&self.input[start..self.at])
    }

    fn array(&mut self, depth: usize) -> Result<Vec<Node<'a>>, Error> {
        if depth >= 255 { return Err(Error::Depth); }
        self.require(b'[')?;
        self.space();
        let mut values = Vec::new();
        if self.take(b']') { return Ok(values); }
        loop {
            values.push(self.node(depth + 1)?);
            self.space();
            if self.take(b']') { return Ok(values); }
            self.require(b',')?;
        }
    }

    fn object(&mut self, depth: usize) -> Result<Vec<(Vec<u16>, Node<'a>)>, Error> {
        if depth >= 255 { return Err(Error::Depth); }
        self.require(b'{')?;
        self.space();
        let mut members = Vec::new();
        if self.take(b'}') { return Ok(members); }
        loop {
            self.space();
            let key = self.string()?;
            self.space();
            self.require(b':')?;
            let value = if depth == 0 && self.admits_scope
                && "mailboxScope".encode_utf16().eq(key.iter().copied())
            {
                self.scope_node()?
            } else {
                self.node(depth + 1)?
            };
            members.push((key, value));
            self.space();
            if self.take(b'}') { return Ok(members); }
            self.require(b',')?;
        }
    }

    fn scope_node(&mut self) -> Result<Node<'a>, Error> {
        self.space();
        let start = self.at;
        if !self.take(b'{') {
            return match self.peek() {
                Some(b'[' | b'"') => self.opaque_scope(start),
                _ => {
                    let value = self.node(1)?;
                    self.literal_boundary()?;
                    Ok(value)
                }
            };
        }
        let mut members = Vec::new();
        let mut fields = ScopeFields::new();
        self.space();
        if !self.take(b'}') {
            loop {
                self.space();
                let name = self.string()?;
                let Some(field) = fields.key(&name) else {
                    // Legacy returns before even peeking at this field's value.
                    return self.opaque_scope(start);
                };
                self.space();
                self.require(b':')?;
                self.space();
                let value = match self.peek() {
                    Some(b'{' | b'[') => return self.opaque_scope(start),
                    Some(b'"') if !matches!(field, FieldKind::Text | FieldKind::OptionalText) => {
                        return self.opaque_scope(start);
                    }
                    _ => self.node(2)?,
                };
                if !matches!(value.value, Value::String(_)) {
                    self.literal_boundary()?;
                }
                let accepted = match (field, &value.value) {
                    (FieldKind::Text | FieldKind::OptionalText, Value::String(_)) |
                    (FieldKind::OptionalText, Value::Null) |
                    (FieldKind::Boolean, Value::Bool(_)) => true,
                    (FieldKind::Integer, Value::Number(number)) => number.parse::<i32>().is_ok(),
                    _ => false,
                };
                if !accepted { return self.opaque_scope(start); }
                members.push((name, value));
                self.space();
                if self.take(b'}') { break; }
                self.require(b',')?;
            }
        }
        Ok(Node { raw: &self.input[start..self.at], value: Value::Object(members) })
    }

    fn literal_boundary(&self) -> Result<(), Error> {
        match self.peek() {
            None | Some(b' ' | b'\t' | b'\r' | b'\n' | 0x0c | b',' | b':' |
                        b'[' | b']' | b'{' | b'}') => Ok(()),
            _ => Err(Error::Syntax),
        }
    }

    fn opaque_quote(&mut self, quote: u8) -> Result<(), Error> {
        while let Some(byte) = self.peek() {
            self.at += 1;
            if byte == quote { return Ok(()); }
            if byte == b'\\' {
                self.peek().ok_or(Error::Syntax)?;
                self.at += 1;
            }
        }
        Err(Error::Syntax)
    }

    fn opaque_scope(&mut self, start: usize) -> Result<Node<'a>, Error> {
        self.at = start;
        if self.take(b'"') {
            self.opaque_quote(b'"')?;
        } else {
            // JsonValueSource counts delimiters by depth, not type.
            self.at += 1;
            let mut depth = 1usize;
            while depth != 0 {
                let byte = self.peek().ok_or(Error::Syntax)?;
                self.at += 1;
                match byte {
                    b'{' | b'[' => depth += 1,
                    b'}' | b']' => depth -= 1,
                    b'"' | b'\'' => self.opaque_quote(byte)?,
                    b'/' if self.take(b'*') => {
                        let tail = &self.input.as_bytes()[self.at..];
                        let end = tail.windows(2).position(|bytes| bytes == b"*/")
                            .ok_or(Error::Syntax)?;
                        self.at += end + 2;
                    }
                    b'/' if self.take(b'/') => self.opaque_line_comment(),
                    b'#' => self.opaque_line_comment(),
                    _ => {}
                }
            }
        }
        Ok(Node { raw: &self.input[start..self.at], value: Value::OpaqueScope })
    }

    fn opaque_line_comment(&mut self) {
        while let Some(byte) = self.peek() {
            self.at += 1;
            if matches!(byte, b'\r' | b'\n') { break; }
        }
    }

    fn string(&mut self) -> Result<Vec<u16>, Error> {
        self.require(b'"')?;
        let mut units = Vec::new();
        let bytes = self.input.as_bytes();
        loop {
            let start = self.at;
            while let Some(&byte) = bytes.get(self.at) {
                // Moshi's strict quoted scanner looks only for quote and slash;
                // it does not reject unescaped controls inside double quotes.
                if matches!(byte, b'"' | b'\\') { break; }
                self.at += 1;
            }
            units.extend(self.input[start..self.at].encode_utf16());
            if self.take(b'"') { return Ok(units); }
            self.require(b'\\')?;
            let escaped = self.peek().ok_or(Error::Syntax)?;
            self.at += 1;
            let unit = match escaped {
                b'"' | b'\\' | b'/' | b'\'' | b'\n' => u16::from(escaped),
                b'b' => 0x08,
                b'f' => 0x0c,
                b'n' => 0x0a,
                b'r' => 0x0d,
                b't' => 0x09,
                b'u' => {
                    let hex = bytes.get(self.at..self.at + 4).ok_or(Error::Syntax)?;
                    let mut code = 0;
                    for &byte in hex {
                        let digit = match byte {
                            b'0'..=b'9' => byte - b'0',
                            b'a'..=b'f' => byte - b'a' + 10,
                            b'A'..=b'F' => byte - b'A' + 10,
                            _ => return Err(Error::Syntax),
                        };
                        code = (code << 4) | u16::from(digit);
                    }
                    self.at += 4;
                    code
                }
                _ => return Err(Error::Syntax),
            };
            units.push(unit);
        }
    }
}

pub(super) fn write_string(output: &mut String, units: &[u16]) {
    use core::fmt::Write as _;

    output.push('"');
    for value in decode_utf16(units.iter().copied()) {
        match value {
            Ok('"') => output.push_str("\\\""),
            Ok('\\') => output.push_str("\\\\"),
            Ok('\u{08}') => output.push_str("\\b"),
            Ok('\u{0c}') => output.push_str("\\f"),
            Ok('\n') => output.push_str("\\n"),
            Ok('\r') => output.push_str("\\r"),
            Ok('\t') => output.push_str("\\t"),
            Ok(ch @ ('\0'..='\u{1f}' | '\u{2028}' | '\u{2029}')) => {
                let _ = write!(output, "\\u{:04x}", u32::from(ch));
            }
            Ok(ch) => output.push(ch),
            Err(lone) => {
                let _ = write!(output, "\\u{:04x}", lone.unpaired_surrogate());
            }
        }
    }
    output.push('"');
}

#[cfg(test)]
mod tests {
    use super::{parse, Error, Value};
    use alloc::format;

    #[test]
    fn raw_spans_exclude_delimiter_whitespace_but_preserve_object_interior() {
        let node = parse(" { \"scope\" : \t{ \"x\" : -0, \"x\" : 1.2e+3 } \r\n } ").unwrap();
        let Value::Object(members) = node.value else { panic!("expected object"); };
        assert!(members[0].1.raw == "{ \"x\" : -0, \"x\" : 1.2e+3 }");
        let Value::Object(scope) = &members[0].1.value else { panic!("expected scope object"); };
        assert!(scope[0].0 == scope[1].0);
        assert!(matches!(scope[0].1.value, Value::Number("-0")));
        assert!(matches!(scope[1].1.value, Value::Number("1.2e+3")));
    }

    #[test]
    fn reader_accepts_moshi_quoted_controls_and_literal_case_only() {
        let node = parse("[TrUe, FaLsE, NuLl, \"a\tb\\'c\\\nd\"]").unwrap();
        let Value::Array(elements) = node.value else { panic!("expected array"); };
        assert!(matches!(elements[0].value, Value::Bool(true)));
        assert!(matches!(elements[1].value, Value::Bool(false)));
        assert!(matches!(elements[2].value, Value::Null));
        let Value::String(utf16) = &elements[3].value else { panic!("expected string"); };
        assert!(utf16.iter().copied().eq("a\tb'c\nd".encode_utf16()));
        for input in [r#""\q""#, "01", "1.e2", "+2", "1e-", "[0,]", "{\"x\":0,}", "/*x*/0"] {
            assert!(matches!(parse(input), Err(Error::Syntax)));
        }
        assert!(matches!(parse("0 1"), Err(Error::Trailing)));
    }

    #[test]
    fn depth_counts_open_containers_excluding_document_scope() {
        let nested = |depth| format!("{}0{}", "[".repeat(depth), "]".repeat(depth));
        assert!(parse(&nested(255)).is_ok());
        assert!(matches!(parse(&nested(256)), Err(Error::Depth)));
    }

    #[test]
    fn early_rejected_scope_is_held_without_interpreting_its_body() {
        use crate::pending_commands::{decode, Command, Scope};
        let deep = format!(r#"{{"future":{}0{}}}"#, "[".repeat(300), "]".repeat(300));
        for raw in [
            r#"{"future" ??? "bad\q"}"#,
            r#"[/* note: [ */ null}"#,
            r#""bad\q""#,
            &deep,
        ] {
            let payload = format!(r#"{{"mailboxScope": {raw} }}"#);
            let record = decode(1, "empty_trash", &payload).unwrap();
            let encoded = crate::pending_commands::encode(&record);
            assert!(encoded.data.contains(raw));
            assert!(decode(1, encoded.name, &encoded.data).unwrap() == record);
            let Command::EmptyTrash { mailbox_scope: Some(Scope::Held(scope)), .. } = record.command else {
                panic!("expected held scope");
            };
            assert!(scope.as_json() == raw);
        }
    }

    #[test]
    fn scope_raw_framing_is_not_a_general_json_recovery_mode() {
        use crate::pending_commands::{decode, Error};
        for (name, payload) in [
            ("empty_trash", r#"{"mailboxScope":{"host":"bad\q","future":[]}}"#),
            ("empty_trash", r#"{"mailboxScope":{"port":1.0x}}"#),
            ("append", r#"{"mailboxScope":{"future" ??? 0}}"#),
            ("empty_trash", r#"{"nested":{"mailboxScope":{"future" ??? 0}}}"#),
        ] {
            assert!(matches!(decode(1, name, payload), Err(Error::InvalidJson)));
        }
    }
}
