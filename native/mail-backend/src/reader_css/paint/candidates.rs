//! Resolve both paint candidates in a single walk of the original UTF-16.
//! This is *not* the contrast proof: only two local opaque stops are needed
//! to qualify a sender gradient for the newsletter layout marker.
use super::{css_space, is_name, literal, name_space, shorthand, trim, Paint};

fn parts(text: &[u16], separator: u16) -> impl Iterator<Item = &[u16]> {
    let (mut quote, mut nesting) = (0, 0i32);
    text.split(move |&ch| {
        if quote != 0 {
            if ch == quote { quote = 0; }
        } else {
            match ch {
                34 | 39 => quote = ch,
                40 => nesting += 1,
                41 => nesting -= 1,
                _ => return ch == separator && nesting == 0,
            }
        }
        false
    })
}

fn stripped(text: &[u16], space: fn(u16) -> bool) -> &[u16] {
    let (a, b) = trim(text, 0, text.len(), space);
    &text[a..b]
}

fn gradient(value: &[u16]) -> bool {
    if value.last() != Some(&41) { return false; }
    let Some(open) = value.iter().take(26).position(|&x| x == 40) else { return false };
    let name = &value[..open];
    let shape = if name.len() >= 10 && is_name(&name[..10], b"repeating-") { &name[10..] } else { name };
    if !(is_name(shape, b"linear-gradient") || is_name(shape, b"radial-gradient")
        || is_name(shape, b"conic-gradient")) { return false; }
    let args = &value[open + 1..value.len() - 1];
    if args.iter().any(|&c| matches!(c, 34 | 39 | 59 | 92 | 123 | 125))
        || args.windows(4).any(|w| is_name(w, b"url(")) { return false; }
    parts(args, 44).filter(|stop| {
        let stop = stripped(stop, name_space);
        let rgb = stop.len() >= 4 && is_name(&stop[..4], b"rgb(");
        let end = if rgb {
            let Some(close) = stop.iter().position(|&ch| ch == 41) else { return false };
            close + 1
        } else {
            stop.iter().position(|&ch| ch == 32).unwrap_or(stop.len())
        };
        literal(&stop[..end], false).is_some()
    }).nth(1).is_some()
}

#[derive(Clone, Copy)]
struct Winner<'a> { value: &'a [u16], important: bool, shorthand: bool }

/// Low three bits describe the image; the next three describe the fill.
/// Each group: declared, eligible, important. An explicit reset is therefore
/// distinguishable from absent paint even when neither is eligible.
pub fn candidates(css: &[u16], paper: impl Fn(u32) -> bool) -> i32 {
    let mut winners: [Option<Winner<'_>>; 2] = [None, None];
    for part in parts(css, 59) {
        let mut halves = part.splitn(2, |&ch| ch == 58);
        let key = stripped(halves.next().unwrap_or_default(), name_space);
        let shorthand = is_name(key, b"background");
        let both = shorthand || is_name(key, b"all");
        let channels = [both || is_name(key, b"background-image"), both || is_name(key, b"background-color")];
        if !channels[0] && !channels[1] { continue; }
        let raw = stripped(halves.next().unwrap_or_default(), css_space);
        let priority = raw.iter().rposition(|&ch| ch == 33)
            .filter(|&at| super::super::important(stripped(&raw[at+1..], name_space)));
        let value = priority.map_or(raw, |at| stripped(&raw[..at], css_space));
        for (slot, relevant) in winners.iter_mut().zip(channels) {
            if relevant && (priority.is_some() || !slot.is_some_and(|w| w.important)) {
                *slot = Some(Winner { value, important: priority.is_some(), shorthand });
            }
        }
    }
    let mut bits = 0;
    for (i, winner) in winners.into_iter().enumerate() {
        let Some(winner) = winner else { continue };
        let eligible = if i == 0 {
            gradient(winner.value)
        } else if winner.shorthand {
            matches!(shorthand(winner.value, false), Some(Paint::Solid { argb, .. }) if argb >> 24 == 255 && paper(argb))
        } else {
            literal(winner.value, false).is_some_and(&paper)
        };
        let flags = 1 | ((eligible as i32) << 1) | ((winner.important as i32) << 2);
        bits |= flags << (3 * i);
    }
    bits
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;
    #[test]
    fn reset_and_priority_apply_to_the_correct_axis() {
        let flags = |css: &str| candidates(&css.encode_utf16().collect::<Vec<_>>(), |v| v & 0xffffff == 0xffffff);
        assert_eq!(flags("--x:';background:white;'"), 0);
        assert_eq!(flags("background:white;all:initial"), 9);
        assert_eq!(flags("background-color:#fff ! important;background:black"), 57);
        assert_eq!(flags("background:linear-gradient(rgb(1, 2, 3), red 50%);background-color:white"), 27);
        assert_eq!(flags("background-image:linear-gradient(red, url(x), black)"), 1);
    }
}
