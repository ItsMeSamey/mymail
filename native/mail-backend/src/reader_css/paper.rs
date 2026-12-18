//! Conservative sender-canvas proof for the extended reader. Never infer
//! independent ink from a custom property, quoted token, reset or duplicate.
use super::{is_name, name_space, trim, visit, PROPERTIES};

fn stripped(text: &[u16]) -> &[u16] {
    let (a, b) = trim(text, 0, text.len(), name_space);
    &text[a..b]
}

fn any(value: &[u16], choices: &[&[u8]]) -> bool {
    choices.iter().any(|word| is_name(value, word))
}

fn white(value: &[u16]) -> bool {
    any(value, &[b"white", b"#fff", b"#ffffff", b"rgb(255,255,255)", b"rgb(255, 255, 255)"])
}

fn independent(value: &[u16]) -> bool {
    if let Some(hex) = value.strip_prefix(&[35]) {
        return (matches!(hex.len(), 3 | 6) || hex.len() == 8 && is_name(&hex[6..], b"ff"))
            && hex.iter().all(|&c| matches!(c, 48..=57 | 65..=70 | 97..=102));
    }
    if value.len() >= 5 && is_name(&value[..4], b"rgb(") && value.last() == Some(&41) {
        let mut channels = value[4..value.len()-1].split(|&c| c == 44);
        return (0..3).all(|_| channels.next().is_some_and(|token| {
            let (a, b) = trim(token, 0, token.len(), |c| matches!(c, 9..=13 | 32));
            (1..=3).contains(&(b-a)) && token[a..b].iter().all(|&c| matches!(c, 48..=57))
        })) && channels.next().is_none();
    }
    any(value, &[b"white", b"black", b"navy", b"blue", b"red", b"green", b"yellow", b"gray", b"grey"])
}

fn background(name: &[u16]) -> bool {
    name.len() >= 10 && is_name(&name[..10], b"background")
}

// CSS declaration ranges are shared with the contrast cascade. For table
// ownership we also reject unknown background extensions, even if inert.
fn declarations(css: &[u16], legacy: Option<&[u16]>) -> i32 {
    let mut ink = None;
    let mut fill = None;
    let mut reject_ink = css.len() > 4096;
    let mut reject_fill = css.len() > 2048;
    if !reject_ink {
        visit(css, |[key, _, at, end]| {
            if key >= 0 { return; }
            let property = PROPERTIES[(!key) as usize];
            let value = &css[(if at < 0 { !at } else { at }) as usize..end as usize];
            match property {
                b"all" => { reject_ink = true; reject_fill = true; }
                b"color" => {
                    reject_fill = true;
                    reject_ink |= ink.replace(value).is_some();
                }
                b"background-color" => reject_fill |= at < 0 || fill.replace(value).is_some(),
                key if key.starts_with(b"background") => reject_fill = true,
                _ => {}
            }
        });
    }
    if !reject_ink && ink.is_some_and(independent) { return 0; }
    if legacy.is_some_and(|value| !white(stripped(value))) { return -1; }
    for token in css.split(|&c| c == 59) {
        let mut parts = token.splitn(2, |&c| c == 58);
        let key = stripped(parts.next().unwrap_or_default());
        if !background(key) { continue; }
        let value = parts.next().unwrap_or(token);
        reject_fill |= !is_name(key, b"background-color");
        if any(key, &[b"background", b"background-color"]) {
            let value = stripped(value.split(|&c| c == 33).next().unwrap_or_default());
            if !white(value) && !any(value, &[b"transparent", b"none"]) { return -1; }
        } else if is_name(key, b"background-image") {
            if !is_name(stripped(value), b"none") { return -1; }
        } else if !any(key, &[b"background-size", b"background-position", b"background-repeat",
                             b"background-attachment", b"background-clip", b"background-origin"]) {
            return -1;
        }
    }
    i32::from(!reject_fill && fill.is_some_and(white))
}

/// -1 unpaired surface, 0 neutral, 1 eligible white fill. The streaming
/// caller supplies legacy bgcolor only in the absence of a paired text attr.
pub fn paper_evidence(css: &[u16], legacy: Option<&[u16]>, sheet: bool) -> i32 {
    let painted = css.windows(10).any(background);
    if !painted && legacy.is_none_or(|value| white(stripped(value))) { return 0; }
    if sheet && css.len() > 65536 || css.contains(&92) || css.windows(2).any(|w| w == [47, 42]) {
        return -1;
    }
    if !sheet { return declarations(css, legacy); }
    let mut start = 0;
    for (i, &ch) in css.iter().enumerate() {
        if ch == 125 && declarations(&css[start..i], None) < 0 { return -1; }
        if ch == 123 || ch == 125 { start = i + 1; }
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;
    #[test]
    fn single_fill_and_independent_ink_require_unambiguous_paint() {
        let evidence = |s: &str, sheet| paper_evidence(&s.encode_utf16().collect::<Vec<_>>(), None, sheet);
        assert_eq!(evidence("background-color:WHITE", false), 1);
        assert_eq!(evidence("background-color:white!important", false), 0);
        assert_eq!(evidence("background-color:white;background-attachment:fixed", false), 0);
        assert_eq!(evidence(".x{background:#123;--hint:'a;color:red;b'}", true), -1);
        assert_eq!(evidence(".x{background:#123;color:#FFFFFFff ! important}", true), 0);
        assert_eq!(evidence(".x{background:#123;color:#fff;all:initial}", true), -1);
    }
}
