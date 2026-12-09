// The catalog grammar admits only objects, arrays, strings and booleans.
use std::collections::BTreeMap;
use std::borrow::Cow;
use super::{Error, Result};

pub enum Json<'a> {
    Str(Cow<'a, str>), Bool(bool), Array(Vec<Self>), Object(BTreeMap<Cow<'a, str>, Self>),
}
impl<'a> Json<'a> {
    pub fn obj(&self) -> Result<&BTreeMap<Cow<'a, str>, Self>> {
        if let Self::Object(x) = self { Ok(x) } else { Err("expected object") }
    }
    pub fn string(&self) -> Result<&str> {
        if let Self::Str(x) = self { Ok(x) } else { Err("expected string") }
    }
    pub fn boolean(&self) -> Result<bool> {
        if let Self::Bool(x) = self { Ok(*x) } else { Err("expected boolean") }
    }
}

struct Reader<'a>(&'a str);
impl<'a> Reader<'a> {
    fn eat(&mut self, token: &str) -> bool {
        if let Some(rest) = self.0.strip_prefix(token) { self.0 = rest; true } else { false }
    }
    fn space(&mut self) { self.0 = self.0.trim_start_matches([' ', '\n', '\r', '\t']); }
    fn word(&mut self) -> Result<u16> {
        let digits = self.0.as_bytes().get(..4).ok_or("short unicode escape")?;
        if !digits.iter().all(u8::is_ascii_hexdigit) { return Err("bad unicode escape"); }
        let n = u16::from_str_radix(&self.0[..4], 16).map_err(|_| "bad unicode escape")?;
        self.0 = &self.0[4..]; Ok(n)
    }
    fn string(&mut self) -> Result<Cow<'a, str>> {
        if !self.eat("\"") { return Err("expected quoted string"); }
        let mut decoded: Option<String> = None;
        loop {
            let end = self.0.bytes().position(|b| b == b'"' || b == b'\\' || b < 32)
                .ok_or("unterminated string")?;
            let part = &self.0[..end]; self.0 = &self.0[end..];
            if self.eat("\"") {
                return Ok(match decoded { Some(mut s) => {s.push_str(part); Cow::Owned(s)}, None => Cow::Borrowed(part) });
            }
            if !self.eat("\\") { return Err("unescaped control character"); }
            let ch = self.0.chars().next().ok_or("truncated escape")?;
            self.0 = &self.0[ch.len_utf8()..];
            let ch = match ch {
                '"' | '\\' | '/' => ch, 'b' => '\x08', 'f' => '\x0c',
                'n' => '\n', 'r' => '\r', 't' => '\t', 'u' => {
                    let high = u32::from(self.word()?);
                    let scalar = if (0xd800..=0xdbff).contains(&high) {
                        if !self.eat("\\u") { return Err("missing low surrogate"); }
                        let low = u32::from(self.word()?);
                        if !(0xdc00..=0xdfff).contains(&low) { return Err("bad low surrogate"); }
                        0x10000 + ((high - 0xd800) << 10) + low - 0xdc00
                    } else { high };
                    char::from_u32(scalar).ok_or("bad unicode scalar")?
                }, _ => return Err("bad string escape"),
            };
            let s = decoded.get_or_insert_with(String::new); s.push_str(part); s.push(ch);
        }
    }
    fn value(&mut self, depth: u8) -> Result<Json<'a>> {
        self.space();
        if depth > 8 { return Err("catalog nested too deeply"); }
        if self.eat("{") {
            let mut obj = BTreeMap::new(); self.space();
            if !self.eat("}") { loop {
                self.space(); let key = self.string()?; self.space();
                if !self.eat(":") { return Err("expected colon"); }
                if obj.insert(key, self.value(depth+1)?).is_some() { return Err("duplicate object member"); }
                self.space(); if self.eat("}") { break; }
                if !self.eat(",") { return Err("expected comma"); }
            }}
            Ok(Json::Object(obj))
        } else if self.eat("[") {
            let mut list = Vec::new(); self.space();
            if !self.eat("]") { loop {
                list.push(self.value(depth+1)?); self.space();
                if self.eat("]") { break; } if !self.eat(",") { return Err("expected comma"); }
            }}
            Ok(Json::Array(list))
        } else if self.0.starts_with('"') { self.string().map(Json::Str) }
        else if self.eat("true") { Ok(Json::Bool(true)) }
        else if self.eat("false") { Ok(Json::Bool(false)) }
        else { Err("expected catalog value") }
    }
}
pub fn parse(text: &str) -> std::result::Result<Json<'_>, Error> {
    let mut r = Reader(text); let doc = r.value(0)?; r.space();
    if r.0.is_empty() { Ok(doc) } else { Err("trailing data") }
}
