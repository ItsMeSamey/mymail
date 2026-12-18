//! Validate a single known gradient while accumulating its conservative channel
//! envelope. No per-stop allocation or intermediate Java color list.
use super::{ascii, color, trim_space, Grammar};

fn number(text: &str) -> bool {
    let token = text.strip_prefix(['+', '-']).unwrap_or(text);
    let digits = |s: &str| (1..=4).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit());
    match token.split_once('.') {
        Some((whole, fraction)) => (whole.is_empty() || digits(whole)) && digits(fraction),
        None => digits(token),
    }
}

fn angle(text: &str) -> bool {
    ["deg", "turn", "grad", "rad"].into_iter().any(|unit| text.strip_suffix(unit).is_some_and(number))
}

fn direction(text: &str) -> bool {
    if let Some(expr) = text.strip_prefix("calc(").and_then(|s| s.strip_suffix(')')) {
        let Some((rotation, divisor)) = expr.split_once('/') else { return false };
        let divisor = trim_space(divisor);
        return angle(trim_space(rotation)) && number(divisor)
            && divisor.bytes().any(|b| matches!(b, b'1'..=b'9'));
    }
    if angle(text) { return true; }
    let mut words = text.split_ascii_whitespace();
    if words.next() != Some("to") { return false; }
    let axis = |word: &str| match word {
        "left" | "right" => Some(true),
        "top" | "bottom" => Some(false),
        _ => None,
    };
    let Some(horizontal) = words.next().and_then(axis) else { return false };
    if let Some(next) = words.next() {
        if axis(next) != Some(!horizontal) { return false; }
    }
    words.next().is_none()
}

fn stop(text: &str, conic: bool) -> Option<u32> {
    let end = if text.starts_with("rgb(") {
        text.find(')')? + 1
    } else {
        text.find(|c: char| c.is_ascii_whitespace()).unwrap_or(text.len())
    };
    if end > 30 { return None; }
    let (literal, rest) = text.split_at(end);
    if !rest.is_empty() && !rest.starts_with(|c: char| c.is_ascii_whitespace()) { return None; }
    for (i, position) in rest.split_ascii_whitespace().enumerate() {
        if i == 2 || !(position == "0" && !conic || position.strip_suffix('%').is_some_and(number)) {
            return None;
        }
    }
    color(literal, Grammar::Opaque)
}

/// Returns the worst-case backing when the ink bounds every channel on one
/// side. Otherwise the reader must back the text, even for readable endpoints.
pub fn gradient_backing(source: &[u16], ink: u32) -> Option<u32> {
    if ink >> 24 != 255 { return None; }
    let mut scratch = [0; 1024];
    let text = ascii(source, true, &mut scratch)?;
    let text = text.strip_prefix("repeating-").unwrap_or(text);
    let (shape, mut body) = text.strip_suffix(')')?.split_once('(')?;
    match shape {
        "linear-gradient" => {
            let (first, remaining) = body.split_once(',')?;
            if direction(trim_space(first)) { body = remaining; }
        }
        "conic-gradient" | "radial-gradient" => {}
        _ => return None,
    }
    let mut low = [255u8; 3];
    let mut high = [0u8; 3];
    for count in 1..=16 {
        body = trim_space(body);
        // Commas inside an integer rgb() belong to this stop, never the next.
        let start = if body.starts_with("rgb(") { body.find(')')? + 1 } else { 0 };
        let end = body[start..].find(',').map_or(body.len(), |offset| start + offset);
        let channels = stop(&body[..end], shape == "conic-gradient")?.to_le_bytes();
        for i in 0..3 {
            low[i] = low[i].min(channels[i]);
            high[i] = high[i].max(channels[i]);
        }
        if end == body.len() {
            if count < 2 { return None; }
            let ink = ink.to_le_bytes();
            let [b, g, r] = if (0..3).all(|i| ink[i] >= high[i]) { high }
                else if (0..3).all(|i| ink[i] <= low[i]) { low }
                else { return None };
            return Some(u32::from_le_bytes([b, g, r, 255]));
        }
        body = &body[end + 1..];
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn backing(text: &str, ink: u32) -> Option<u32> {
        gradient_backing(&text.encode_utf16().collect::<Vec<_>>(), ink)
    }

    #[test]
    fn envelope_and_direction_are_independent_of_stop_order() {
        assert_eq!(backing("linear-gradient(calc(90deg / 2),#112,rgb(33, 16, 23) 0 100%)", u32::MAX), Some(0xff211122));
        assert_eq!(backing("linear-gradient(to bottom left,#ff0000,#00ff00)", 0xff000000), Some(0xff000000));
        for image in ["linear-gradient(to left right,#fff,#aaa)", "linear-gradient(calc(90deg / -0.00),#111,#222)",
            "linear-gradient(#111,#222222fe)", "linear-gradient(#111,#222),linear-gradient(#fff,#eee)",
            "conic-gradient(red 0,blue)"] {
            assert_eq!(backing(image, u32::MAX), None);
        }
    }
}
