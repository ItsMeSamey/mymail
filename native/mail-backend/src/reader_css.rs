//! Declaration ranges used by the selected reader's contrast projection.
//! UTF-16 offsets let the caller retain the original spelling of values and custom properties.

pub mod paint;
pub mod sheet;
mod paper;
pub use paper::paper_evidence;

/// Split the UTF-8 stylesheet only between top-level declarations.
pub fn entries(css: &str) -> impl Iterator<Item = &str> {
    let (mut quote, mut depth) = (None, 0i32);
    css.split(move |c| {
        match (quote, c) {
            (Some(q), _) if q == c => quote = None,
            (Some(_), _) => {}
            (_, '"' | '\'') => quote = Some(c),
            (_, '(') => depth += 1,
            (_, ')') => depth -= 1,
            (_, ';') if depth == 0 => return true,
            _ => {}
        }
        false
    })
}

// Negative keys address this compact table; a nonnegative key is the
// beginning of a case-sensitive custom property in the original UTF-16 input.
pub(crate) const PROPERTIES: &[&[u8]] = &[
    b"all", b"background", b"background-image", b"background-color", b"background-size",
    b"background-repeat", b"background-blend-mode", b"background-position",
    b"background-position-x", b"background-position-y", b"color", b"display", b"visibility",
    b"opacity", b"font-size",
];

fn css_space(c: u16) -> bool {
    matches!(c, 9 | 10 | 12 | 13 | 32)
}

// The previous Kotlin parser trims property names using Char.isWhitespace().
fn name_space(c: u16) -> bool {
    matches!(c, 9..=13 | 28..=32 | 0xa0 | 0x1680 | 0x2000..=0x200a
        | 0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000)
}

fn trim(source: &[u16], mut start: usize, mut end: usize, space: fn(u16) -> bool) -> (usize, usize) {
    while start < end && space(source[start]) {
        start += 1;
    }
    while end > start && space(source[end - 1]) {
        end -= 1;
    }
    (start, end)
}

fn is_name(source: &[u16], name: &[u8]) -> bool {
    source.len() == name.len() && source.iter().zip(name).all(|(&c, &letter)| {
        c == u16::from(letter) || letter.is_ascii_lowercase() && c == u16::from(letter.to_ascii_uppercase())
    })
}

fn important(token: &[u16]) -> bool {
    // Kotlin's case-insensitive equality also folds dotted/dotless I to ASCII I.
    token.len() == 9 && matches!(token[0], 0x69 | 0x49 | 0x130 | 0x131)
        && is_name(&token[1..], b"mportant")
}

fn declaration(
    source: &[u16],
    start: usize,
    end: usize,
    colon: Option<usize>,
    bang: Option<usize>,
) -> Option<[i32; 4]> {
    let colon = colon?;
    let (key, key_end) = trim(source, start, colon, name_space);
    let name = &source[key..key_end];
    let (kind, background) = if name.starts_with(&[u16::from(b'-'); 2]) && name.len() <= 128 {
        (key as i32, false)
    } else {
        let index = PROPERTIES.iter().position(|property| is_name(name, property))?;
        (!(index as i32), PROPERTIES[index] == b"background")
    };
    let (value, end) = trim(source, colon + 1, end, css_space);
    if value == end || end - value > 4096 && !background {
        return None;
    }
    if let Some(bang) = bang.filter(|&pos| pos >= value && pos < end) {
        let (priority, stop) = trim(source, bang + 1, end, css_space);
        if important(&source[priority..stop]) {
            let (value, end) = trim(source, value, bang, css_space);
            return Some([kind, key_end as i32, !(value as i32), end as i32]);
        }
    }
    Some([kind, key_end as i32, value as i32, end as i32])
}

pub(crate) fn visit(source: &[u16], mut receive: impl FnMut([i32; 4])) {
    let mut start = 0;
    let mut quote = 0;
    let mut nesting = 0i32;
    let mut colon = None;
    let mut bang = None;
    for (index, c) in source.iter().copied().chain(core::iter::once(u16::from(b';'))).enumerate() {
        if index == source.len() || quote == 0 && nesting == 0 && c == u16::from(b';') {
            if let Some(record) = declaration(source, start, index, colon, bang) {
                receive(record);
            }
            start = index + 1;
            colon = None;
            bang = None;
            continue;
        }
        // The source grammar takes its first colon and final bang even inside a token.
        if c == u16::from(b':') && colon.is_none() {
            colon = Some(index);
        }
        if c == u16::from(b'!') {
            bang = Some(index);
        }
        if quote != 0 {
            if c == quote {
                quote = 0;
            }
        } else {
            match c {
                34 | 39 => quote = c,
                40 => nesting += 1,
                41 => nesting -= 1,
                _ => {}
            }
        }
    }
}

/// Returns the required number of i32 slots. Common inline styles fit the caller's stack output.
pub fn ranges(source: &[u16], out: &mut [i32]) -> usize {
    let mut used = 0;
    visit(source, |record| {
        if let Some(slot) = out.get_mut(used..used + 4) { slot.copy_from_slice(&record); }
        used += 4;
    });
    used
}

#[cfg(test)]
mod tests {
    extern crate std;
    use super::*;
    use std::string::String;

    #[test]
    fn preserves_utf16_source_and_priority() {
        let source: std::vec::Vec<u16> = "\u{2007}--色 : 'x;y' !ımportant ; color:red; font-size".encode_utf16().collect();
        let mut words = [0; 8];
        assert_eq!(ranges(&source, &mut words), words.len());
        assert_eq!((words[0], words[1]), (1, 4));
        assert!(words[2] < 0);
        assert_eq!(String::from_utf16(&source[(!words[2]) as usize..words[3] as usize]).unwrap(), "'x;y'");
        assert_eq!(PROPERTIES[(!words[4]) as usize], b"color");
    }

    #[test]
    fn reports_required_capacity_and_respects_token_boundaries() {
        let source: std::vec::Vec<u16> = "unknown:fn(x;color:bad);color:blue;opacity:1;color:black".encode_utf16().collect();
        let mut short = [0; 4];
        let mut all = [0; 12];
        assert_eq!(ranges(&source, &mut short), all.len());
        assert_eq!(ranges(&source, &mut all), all.len());
        assert_eq!(short, all[..4]);
    }
}
