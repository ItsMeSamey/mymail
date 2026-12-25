//! Inert image-consent hints and prefix matching. No activation, resource loading or permission
//! changes: the renderer independently enforces the user's image grant.
extern crate std;
use alloc::string::String;
use core::cell::{Cell, RefCell};
use html5ever::{
    buffer_queue::BufferQueue, tendril::StrTendril, tokenizer::{
        states::RawKind, TagKind, Token, TokenSink, TokenSinkResult, Tokenizer,
    }, TokenizerResult,
};
use regex::Regex;
use self::std::sync::OnceLock;

pub const RASTER_PREFIX: usize = 16;

/// Recognize only the existing reader signatures. This is not an image
/// decoder or proof of a valid image. Return all matches: sniffing takes the
/// first, but an explicitly declared MIME type may match a later signature.
pub fn raster_mask(prefix: &[u8]) -> u8 {
    let at = |offset: usize, word: &[u8]| prefix.get(offset..offset + word.len()) == Some(word);
    let png = prefix.starts_with(b"\x89PNG\r\n\x1a\n");
    let jpeg = prefix.starts_with(b"\xff\xd8\xff");
    let gif = prefix.starts_with(b"GIF87a") || prefix.starts_with(b"GIF89a");
    let webp = prefix.starts_with(b"RIFF") && at(8, b"WEBP");
    let avif = at(4, b"ftyp") && (at(8, b"avif") || at(8, b"avis"));
    u8::from(png) | (u8::from(jpeg) << 1) | (u8::from(gif) << 2) |
        (u8::from(webp) << 3) | (u8::from(avif) << 4)
}

fn remote_css(css: &str) -> bool {
    // Consume complete comments and quoted literals before testing boundaries.
    static CSS: OnceLock<Regex> = OnceLock::new();
    let pattern = CSS.get_or_init(|| Regex::new(concat!(
        r#"(?is:/\*.*?(?:\*/|\z)|"(?:\\.|[^"\\])*(?:"|\z)|'(?:\\.|[^'\\])*(?:'|\z)|"#,
        r#"(?:^|[;{])\s*background(?:-image)?\s*:\s*(?:[-#\w.%]+\s+)?"#,
        r#"(url\(\s*['"]?https?://[^\s'"()]+['"]?\s*\)))"#,
    )).expect("constant reader consent pattern"));
    pattern.captures_iter(css).any(|m| m.get(1).is_some())
}

fn network(value: &str) -> bool {
    let value = value.trim_matches(|c| c <= ' ');
    ["https://", "http://"].iter().any(|prefix| {
        value.get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
    })
}

#[derive(Default)]
struct Images {
    found: Cell<bool>,
    stylesheet: RefCell<Option<String>>,
}

impl Images {
    fn finish_style(&self) {
        if self.stylesheet.take().is_some_and(|css| remote_css(&css)) {
            self.found.set(true);
        }
    }
}

impl TokenSink for Images {
    type Handle = ();
    fn process_token(&self, token: Token, _: u64) -> TokenSinkResult<()> {
        if self.found.get() { return TokenSinkResult::Continue; }
        match token {
            Token::TagToken(tag) if tag.kind == TagKind::StartTag => {
                let name: &str = tag.name.as_ref();
                for attr in tag.attrs {
                    let value: &str = &attr.value;
                    let remote = match attr.name.local.as_ref() {
                        "src" if name == "img" => value.trim_start().split_once(':')
                            .is_some_and(|(scheme, _)| scheme.eq_ignore_ascii_case("https")
                                || scheme.eq_ignore_ascii_case("http")),
                        "background" => network(value),
                        "style" if name != "style" => remote_css(value),
                        _ => false,
                    };
                    if remote { self.found.set(true); break; }
                }
                let raw = match name {
                    "style" => {
                        self.stylesheet.replace(Some(String::new()));
                        RawKind::Rawtext
                    }
                    "script" => RawKind::ScriptData,
                    "title" | "textarea" => RawKind::Rcdata,
                    "iframe" | "xmp" | "noembed" | "noframes" => RawKind::Rawtext,
                    _ => return TokenSinkResult::Continue,
                };
                return TokenSinkResult::RawData(raw);
            }
            Token::CharacterTokens(text) => {
                if let Some(css) = self.stylesheet.borrow_mut().as_mut() { css.push_str(&text); }
            }
            Token::TagToken(_) | Token::EOFToken => self.finish_style(),
            _ => {}
        }
        TokenSinkResult::Continue
    }
}

/// Stream the selected display source without building a second DOM. In the
/// common case of local-only messages not even the tokenizer is needed.
pub fn detected(html: &str) -> bool {
    if !html.contains('&') && !html.as_bytes().windows(4).any(|s| s.eq_ignore_ascii_case(b"http")) {
        return false;
    }
    let parser = Tokenizer::new(Images::default(), Default::default());
    let queue = BufferQueue::default();
    let mut rest = html;
    while !rest.is_empty() {
        let mut cut = rest.len().min(8192);
        while !rest.is_char_boundary(cut) { cut -= 1; }
        queue.push_back(StrTendril::from_slice(&rest[..cut]));
        while !matches!(parser.feed(&queue), TokenizerResult::Done) {}
        if parser.sink.found.get() { return true; }
        rest = &rest[cut..];
    }
    parser.end();
    parser.sink.found.get()
}

#[cfg(test)]
mod raster_tests {
    use super::raster_mask;

    #[test]
    fn exact_signatures_and_all_truncations_match_legacy_thresholds() {
        let cases: [(&[u8], u8, usize); 8] = [
            (b"\x89PNG\r\n\x1a\nextra", 1, 8),
            (b"\xff\xd8\xffextra", 2, 3),
            (b"GIF87aextra", 4, 6),
            (b"GIF89aextra", 4, 6),
            (b"RIFF\0\0\0\0WEBPextra", 8, 12),
            (b"\0\0\0\x1cftypavifextra", 16, 12),
            (b"\0\0\0\x1cftypavisextra", 16, 12),
            (b"\xff\xd8\xff\0ftypavifextra", 18, 12),
        ];
        for (wire, mask, last) in cases {
            for length in 0..=wire.len() {
                let expected = if length >= last { mask }
                    else if mask == 18 && length >= 3 { 2 } else { 0 };
                assert_eq!(raster_mask(&wire[..length]), expected, "{wire:?} at {length}");
            }
        }
        for wire in [b"\0\0\0\x1cftypheic".as_slice(), b"\0\0\0\x1cftypmif1",
            b"\0\0\0\x1cftypmsf1", b"RIFF\0\0\0\0WAVE", b"GIF90a", b"<svg/>"] {
            assert_eq!(raster_mask(wire), 0);
        }
    }
}
