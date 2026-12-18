//! Bounded authored CSS paint facts for the reader. A background shorthand
//! must prove a single layer; the less strict foreground decoder cannot do that.
use super::{css_space, is_name, name_space, trim};

mod gradient;
mod candidates;
pub use candidates::candidates;
pub use gradient::gradient_backing;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Paint {
    Image,
    Variable { start: usize, len: usize },
    Solid { start: usize, len: usize, argb: u32 },
}

fn image(value: &[u16]) -> bool {
    if !(5..=4096).contains(&value.len()) || value.last() != Some(&41) { return false; }
    if is_name(&value[..4], b"url(") {
        let (start, end) = trim(value, 4, value.len() - 1, |c| matches!(c, 9..=13 | 32));
        let body = &value[start..end];
        return match body {
            [quote @ (34 | 39), rest @ .., last] if quote == last =>
                !rest.iter().any(|c| c == quote || matches!(*c, 10 | 12 | 13 | 92)),
            _ => !body.is_empty() && !body.iter().any(|c| matches!(*c, 9..=13 | 32 | 34 | 39..=41 | 92)),
        };
    }
    let Some(open) = value.iter().take(26).position(|&c| c == 40) else { return false };
    let name = &value[..open];
    let shape = if name.len() >= 10 && is_name(&name[..10], b"repeating-") { &name[10..] } else { name };
    if !(is_name(shape, b"linear-gradient") || is_name(shape, b"radial-gradient")
        || is_name(shape, b"conic-gradient")) { return false; }
    let mut depth = 0;
    let mut last = 0;
    for &c in &value[open + 1..value.len() - 1] {
        match c {
            40 => depth += 1,
            41 if depth > 0 => depth -= 1,
            41 | 34 | 39 | 92 | 123 | 125 | 59 => return false,
            47 if last == 42 => return false,
            42 if last == 47 => return false,
            _ => {}
        }
        last = c;
    }
    depth == 0
}

fn hex(digits: &str) -> Option<u32> {
    if !matches!(digits.len(), 3 | 4 | 6 | 8) || !digits.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut color = u32::from_str_radix(digits, 16).ok()?;
    if digits.len() <= 4 {
        color = (0..digits.len()).fold(0, |v, index| {
            v | (((color >> (4 * index)) & 15) * 17 << (8 * index))
        });
    }
    Some(if matches!(digits.len(), 4 | 8) { color.rotate_right(8) } else { color | 0xff00_0000 })
}

fn trim_space(text: &str) -> &str {
    text.trim_matches(|c: char| matches!(c, '\t'..='\r' | ' '))
}

fn decimal(token: &str) -> bool {
    fn unsigned(s: &str) -> &str { s.strip_prefix(['+', '-']).unwrap_or(s) }
    let digits = |s: &str, max| !s.is_empty() && s.len() <= max && s.bytes().all(|b| b.is_ascii_digit());
    let mut head = unsigned(token);
    if let Some((mantissa, exp)) = head.split_once('e') {
        if !digits(unsigned(exp), 2) { return false; }
        head = mantissa;
    }
    match head.split_once('.') {
        Some((whole, fraction)) => (whole.is_empty() || digits(whole, 6)) && digits(fraction, 6),
        None => digits(head, 6),
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Grammar { Opaque, Foreground, Background }

fn rgb(text: &str, grammar: Grammar) -> Option<u32> {
    let body = text.strip_prefix("rgb(")
        .or_else(|| (grammar != Grammar::Opaque).then(|| text.strip_prefix("rgba(")).flatten())?
        .strip_suffix(')')?;
    if body.is_empty() || body.len() > 80 { return None; }
    let comma = body.contains(',');
    let mut count = 0;
    let mut result = 0xff00_0000;
    let mut first_percent = false;
    let mut receive = |raw: &str| -> Option<()> {
        if count >= 4 { return None; }
        let percent = raw.ends_with('%');
        let number = raw.strip_suffix('%').unwrap_or(raw);
        if count == 0 { first_percent = percent; }
        let byte = if grammar == Grammar::Opaque {
            if percent || raw.len() > 3 || !raw.bytes().all(|b| b.is_ascii_digit()) { return None; }
            raw.parse::<u8>().ok()?
        } else {
            if grammar == Grammar::Background &&
                (!decimal(number) || (comma && count < 3 && percent != first_percent)) { return None; }
            let n = number.strip_suffix(['d', 'f']).unwrap_or(number).parse::<f64>().ok()?;
            if !n.is_finite() { return None; }
            let scale = if percent { 2.55 } else if count == 3 { 255.0 } else { 1.0 };
            let scaled = (n * scale).clamp(0.0, 255.0);
            let byte = scaled as u8;
            let byte = byte.saturating_add(u8::from(scaled - f64::from(byte) >= 0.5));
            // An almost-transparent/opaque author alpha isn't proof of either endpoint.
            if grammar == Grammar::Background && count == 3 && matches!(byte, 0 | 255)
                && n > 0.0 && n < (if percent { 100.0 } else { 1.0 }) { return None; }
            byte
        };
        if count == 3 { result = (result & 0x00ff_ffff) | (u32::from(byte) << 24); }
        else { result |= u32::from(byte) << (16 - count * 8); }
        count += 1;
        Some(())
    };
    if grammar == Grammar::Foreground {
        for part in body.split(|c: char| matches!(c, ',' | '/' | '\t'..='\r' | ' ')).filter(|p| !p.is_empty()) {
            receive(part)?;
        }
    } else if comma {
        for part in body.split(',') { receive(trim_space(part))?; }
    } else if grammar == Grammar::Background {
        let (channels, alpha) = body.split_once('/').map_or((body, None), |(s, a)| (s, Some(a)));
        let mut parts = channels.split_ascii_whitespace();
        for _ in 0..3 { receive(parts.next()?)?; }
        if parts.next().is_some() { return None; }
        if let Some(alpha) = alpha { receive(trim_space(alpha))?; }
    }
    (count == 3 || count == 4 && grammar != Grammar::Opaque).then_some(result)
}

fn color(token: &str, grammar: Grammar) -> Option<u32> {
    if let Some(digits) = token.strip_prefix('#') {
        let argb = hex(digits)?;
        return (grammar != Grammar::Opaque || argb >> 24 == 255).then_some(argb);
    }
    let literal = match token {
        "white" => 0xffffff, "black" => 0, "gray" | "grey" => 0x808080, "silver" => 0xc0c0c0,
        "whitesmoke" => 0xf5f5f5, "ivory" => 0xfffff0, "snow" => 0xfffafa, "green" => 0x008000,
        "teal" => 0x008080, "purple" => 0x800080, "orange" => 0xffa500, "maroon" => 0x800000,
        "navy" => 0x000080, "blue" => 0x0000ff, "red" => 0xff0000,
        "transparent" if grammar != Grammar::Opaque => return Some(0),
        _ => return rgb(token, grammar),
    };
    Some(literal | 0xff00_0000)
}

fn ascii<'a>(value: &[u16], strict: bool, scratch: &'a mut [u8]) -> Option<&'a str> {
    let output = scratch.get_mut(..value.len())?;
    for (byte, &word) in output.iter_mut().zip(value) {
        let c = if !strict && word == 0x212a { b'k' } else { u8::try_from(word).ok()? };
        if !(32..=126).contains(&c) && !css_space(word) && (strict || word != 11) { return None; }
        *byte = c.to_ascii_lowercase();
    }
    core::str::from_utf8(output).ok()
}

/// Opaque mode returns RGB for the limited authored newsletter grammar. Foreground
/// mode accepts explicit alpha and the legacy loose channel delimiters, returning ARGB.
pub fn literal(value: &[u16], alpha: bool) -> Option<u32> {
    let (start, end) = trim(value, 0, value.len(), name_space);
    if !alpha && end - start > 30 { return None; }
    let mut buffer = [0; 128];
    let text = ascii(&value[start..end], false, &mut buffer)?;
    if alpha { color(text, Grammar::Foreground) }
    else { color(text, Grammar::Opaque).map(|c| c & 0x00ff_ffff) }
}

pub fn shorthand(value: &[u16], substitution: bool) -> Option<Paint> {
    if !substitution && image(value) { return Some(Paint::Image); }
    let mut buffer = [0; 128];
    let text = ascii(value, true, &mut buffer)?;
    if substitution && matches!(text, "initial" | "inherit" | "unset" | "revert" | "revert-layer") {
        return None;
    }
    if matches!(text, "none" | "initial" | "unset" | "no-repeat" | "repeat" | "repeat-x" |
            "repeat-y" | "round" | "space" | "scroll" | "fixed" | "local" | "border-box" |
            "padding-box" | "content-box" | "left" | "right" | "top" | "bottom" | "center" | "0") {
        return Some(Paint::Solid { start: 0, len: text.len(), argb: 0 });
    }
    if let Some(args) = text.strip_prefix("var(") {
        if substitution { return None; }
        let name = trim_space(args.strip_suffix(')')?);
        let key = name.strip_prefix("--")?;
        if !(1..=96).contains(&key.len()) || !key.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_')) {
            return None;
        }
        // Preserve original case in the exact UTF-16 slice, not in a folded key.
        return Some(Paint::Variable { start: text.find(name)?, len: name.len() });
    }
    let space = |c: char| css_space(c as u16);
    let (start, token) = if let Some(prefix) = text.strip_suffix("no-repeat").filter(|s| s.ends_with(space)) {
        (0, prefix.trim_end_matches(space))
    } else if let Some(suffix) = text.strip_prefix("no-repeat").filter(|s| s.starts_with(space)) {
        let token = suffix.trim_start_matches(space);
        (text.len() - token.len(), token)
    } else { (0, text) };
    let argb = if token == "none" { 0 } else {
        let trimmed = trim_space(token);
        let opaque = (trimmed.len() <= 30).then(|| color(trimmed, Grammar::Opaque)).flatten();
        opaque.or_else(|| color(token, Grammar::Background))?
    };
    Some(Paint::Solid { start, len: token.len(), argb })
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn decode(source: &str) -> Option<Paint> {
        shorthand(&source.encode_utf16().collect::<Vec<_>>(), false)
    }

    #[test]
    fn exact_tokens_and_alpha() {
        assert_eq!(decode("var( --Ink )"), Some(Paint::Variable { start: 5, len: 5 }));
        assert_eq!(decode("NO-repeat  #1234"), Some(Paint::Solid { start: 11, len: 5, argb: 0x44112233 }));
        assert_eq!(decode("url('cid:🔆')"), Some(Paint::Image));
        assert_eq!(decode("repeating-linear-gradient(rgb(0,0,0),#fff)"), Some(Paint::Image));
        let rgba = "rgb(0 0 0 / .999)".encode_utf16().collect::<Vec<_>>();
        assert_eq!(literal(&rgba, false), None);
        assert_eq!(literal(&rgba, true), Some(0xff000000));
        assert_eq!(shorthand(&rgba, false), None);
    }

    #[test]
    fn only_a_complete_literal_proves_the_background() {
        for text in ["rgb(0 0,0)", "rgb(0%, 0, 0)", "url(cid:a) url(cid:b)", "initial no-repeat"] {
            assert_eq!(decode(text), None);
        }
        for text in ["inherit", "initial", "unset", "var(--Nested)", "url(cid:one)"] {
            assert_eq!(shorthand(&text.encode_utf16().collect::<Vec<_>>(), true), None);
        }
        for text in ["rgb(0 0 0 / 100%)", "rgba(0%, 0%, 0%, 1)", "rgba(0,0,0)"] {
            assert_eq!(decode(text), Some(Paint::Solid { start: 0, len: text.len(), argb: 0xff000000 }));
        }
    }
}
