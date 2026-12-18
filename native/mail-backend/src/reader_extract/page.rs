//! Select only uninterrupted full-width white wrappers. The host supplies
//! at most 24 ancestors, not a second parse or a copy of the message body.
extern crate std;
use super::text_edges::{class_eq, class_whitespace, kotlin_whitespace, simple_match};
use crate::reader_css::{entries, paint::literal};
use alloc::{borrow::Cow, string::String, vec::Vec};
use regex::Regex;
use std::sync::LazyLock;

static TOKEN: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"\A(?-u:(?:[a-zA-Z][\w-]*|\*)?(?:[.#][\w-]+)*)\z"
).unwrap());
static VIEWPORT: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u)\A@media\s*(?:screen\s+and\s*)?\(\s*(?:min|max)-width\s*:\s*\d+(?:\.\d+)?(?:px|em|rem)\s*\)\z"
).unwrap());
static TYPOGRAPHY: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u)\A(?:font-size|line-height|font-weight|font-style)\s*:\s*[a-z0-9.%+-]+(?:\s*!important)?\z"
).unwrap());

fn trim(s: &str) -> &str { s.trim_matches(kotlin_whitespace) }
fn folded(s: &str) -> Cow<'_, str> {
    let s = trim(s);
    if s.bytes().any(|c| c.is_ascii_uppercase()) { Cow::Owned(s.to_ascii_lowercase()) }
    else { Cow::Borrowed(s) }
}

#[derive(Default)]
struct Paint { wide: bool, white: bool, denied: bool }

impl Paint {
    fn fill(&mut self, value: &str) {
        if matches!(value, "transparent" | "none") { return; }
        let mut text = [0; 30];
        let mut n = 0;
        for unit in value.encode_utf16() {
            if n == text.len() { self.denied = true; return; }
            text[n] = unit;
            n += 1;
        }
        if literal(&text[..n], false) == Some(0xffffff) { self.white = true; }
        else { self.denied = true; }
    }

    fn declarations(&mut self, tag: &str, css: &str) {
        for part in entries(css) {
            if self.denied { return; }
            if trim(part).is_empty() { continue; }
            let (key, value) = part.split_once(':').unwrap_or((part, ""));
            let key = folded(key);
            let lower = folded(value);
            let value = lower.strip_suffix("!important").map(trim).unwrap_or(&lower);
            let zero = matches!(value, "0" | "0px");
            match key.as_ref() {
                "width" | "inline-size" if value == "100%" => self.wide = true,
                "background" | "background-color" => self.fill(value),
                "background-image" if value == "none" => {}
                "display" if value == "block" && matches!(tag, "html" | "body" | "div") => {}
                "border-collapse" | "border-spacing" | "vertical-align" | "text-align" | "white-space" |
                "overflow-wrap" | "user-select" | "-webkit-user-select" | "box-sizing" | "color" | "line-height" => {}
                name if name.starts_with("font") => {}
                name if (name == "margin" || name.starts_with("margin-")) && zero => {}
                name if (name == "padding" || name.starts_with("padding-")) && (zero || tag == "td") => {}
                _ => self.denied = true,
            }
        }
    }
}

struct Wrapper<'a> { tag: &'a str, id: &'a str, classes: &'a str, paint: Paint }

fn matches_path(path: &[Wrapper<'_>], selector: &str) -> bool {
    let mut ancestors = path.iter().rev();
    for (index, part) in selector.rsplit(' ').filter(|s| !s.is_empty()).enumerate() {
        let matches = |el: &Wrapper<'_>| simple_match(part, el.tag, |key, value| {
            if key == b'#' { el.id == value }
            else { el.classes.split(class_whitespace).any(|name| class_eq(name, value)) }
        });
        if index == 0 {
            if !ancestors.next().is_some_and(matches) { return false; }
        } else if !ancestors.any(matches) { return false; }
    }
    true
}

fn after_typography(mut css: &str) -> Option<&str> {
    loop {
        css = css.trim_start_matches(kotlin_whitespace);
        if let Some(rest) = css.strip_prefix('}') { return Some(rest); }
        let (targets, tail) = css.split_once('{')?;
        if !targets.split(',').map(trim).all(|s| !s.is_empty() && TOKEN.is_match(s)) { return None; }
        let (body, tail) = tail.split_once('}')?;
        if !body.split(';').map(trim).all(|s| s.is_empty() || TYPOGRAPHY.is_match(s)) { return None; }
        css = tail;
    }
}

fn cascade(path: &mut [Wrapper<'_>], sheets: &[String]) -> Option<()> {
    let mut count = 0;
    for source in sheets {
        let mut css = trim(source);
        if css.encode_utf16().count() > 32768 || css.contains('\\') || css.contains("/*") { return None; }
        while !css.is_empty() {
            let (header, rest) = css.split_once('{')?;
            let header = trim(header);
            if VIEWPORT.is_match(header) {
                css = after_typography(rest)?;
                continue;
            }
            let (body, tail) = rest.split_once('}')?;
            if header.contains(['@', '}']) || body.contains(['@', '{']) { return None; }
            for raw in header.split(',').map(trim) {
                count += 1;
                if count > 128 { return None; }
                if raw.starts_with(":where(html:not([data-email-reader])) ") { continue; }
                let base = raw.strip_suffix("::after").unwrap_or(raw);
                let base = base.strip_suffix(":after").unwrap_or(base);
                if base.is_empty() || base.len() > 140 || !base.split(' ').all(|part| TOKEN.is_match(part)) {
                    return None;
                }
                for index in 0..path.len() {
                    if matches_path(&path[..=index], base) {
                        let el = &mut path[index];
                        if base != raw { el.paint.denied = true; }
                        else { el.paint.declarations(el.tag, body); }
                    }
                }
            }
            css = tail;
        }
    }
    Some(())
}

/// Path columns: tag, ID, classes, width, bgcolor, inline CSS. The output
/// has one bit per element, and is zero unless a white table was reached.
pub fn page_paper(fields: &[String], sheets: &[String]) -> i32 {
    if fields.len() > 24 * 6 || fields.len() % 6 != 0 { return 0; }
    let mut path = Vec::with_capacity(fields.len() / 6);
    for row in fields.chunks_exact(6) {
        let mut paint = Paint::default();
        match row[3].as_str() { "" => (), "100%" => paint.wide = true, _ => break }
        if !row[4].is_empty() { paint.fill(&row[4]); }
        paint.declarations(&row[0], &row[5]);
        if paint.denied { break; }
        path.push(Wrapper { tag: &row[0], id: &row[1], classes: &row[2], paint });
    }
    if !path.iter().any(|el| el.tag == "table") || cascade(&mut path, sheets).is_none() { return 0; }
    let (mut mask, mut table) = (0, false);
    for (i, el) in path.iter().enumerate() {
        if el.paint.denied || el.tag == "table" && !el.paint.wide { break; }
        if !el.paint.white { continue; }
        if !matches!(el.tag, "body" | "table" | "div") { break; }
        table |= el.tag == "table";
        mask |= 1 << i;
    }
    if table { mask } else { 0 }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_proved_page_tables_lose_their_paper() {
        let fields = ["html","","","","","", "body","","","","white","",
                      "table","main","Page","100%","",""].map(String::from);
        let mask = |css: &str| page_paper(&fields, &[String::from(css)]);
        assert_eq!(mask("body table.page{background:#fff}@media(max-width:40em){p{font-size:10px}}"), 6);
        assert_eq!(mask("table{background:white}#main::after{color:red}"), 0);
        assert_eq!(mask("table{background:white;padding:1px}"), 0);
        assert_eq!(mask("table{background:white}@media(max-width:40em){p{width:1px}}"), 0);
    }
}
