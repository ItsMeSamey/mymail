//! MailCraft display blocks for short, text-first messages. Return no plan
//! whenever the browser is needed for geometry, sender CSS or pictures.
use super::std::sync::LazyLock;
use alloc::{string::String, vec::Vec};
use mailcraft_html::{Align, BlockKind};
use regex::Regex;

pub struct Run {
    pub text: String,
    pub flags: i32,
    pub target: Option<String>,
}

pub fn layout(source: &str, generated: bool) -> Option<Vec<Run>> {
    if source.len() > 64 * 1024 {
        return None;
    }
    static COMPLEX: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)<(?:table|img|svg|style|hr|ol|ul|li|figure|video|picture|iframe|form|font|center|sub|sup|ruby|details|audio|canvas|object|math|map|button|bdi|bdo)\b|\s(?:style|align|background|bgcolor|hidden|dir)\s*="
    ).unwrap()
    });
    // The app appends its trusted styles after the viewport. A sender sheet
    // before it must stay with the full document.
    let (head, body) = source.split_once("</head>")?;
    if !generated {
        let sender = head
            .split_once("<meta name=\"viewport\"")
            .map_or(head, |(s, _)| s);
        if sender.to_ascii_lowercase().contains("<style") {
            return None;
        }
    }
    if COMPLEX.is_match(body) {
        return None;
    }
    let blocks = mailcraft_html::parse_text(body);
    if !mailcraft_html::has_text(&blocks) || blocks.len() > 192 {
        return None;
    }
    let mut runs = Vec::new();
    for block in blocks {
        if block.align != Align::Left || block.beside || block.quote > 0 {
            return None;
        }
        let block_flags = match block.kind {
            BlockKind::Heading(1) => 32 | 1,
            BlockKind::Heading(_) => 64 | 1,
            BlockKind::Preformatted if !generated => 16,
            BlockKind::Paragraph | BlockKind::Preformatted => 0,
            _ => return None,
        };
        if !runs.is_empty() {
            runs.push(Run {
                text: String::from(if block.space > 0 { "\n\n" } else { "\n" }),
                flags: 0,
                target: None,
            });
        }
        for span in block.spans {
            if runs.len() >= 384
                || span.background.is_some()
                || span.color.is_some()
                || span.size.is_some()
                || span.font.is_some()
            {
                return None;
            }
            let target = match span.link.as_deref() {
                Some(url) if url.len() <= 2048 && super::readable::allowed(url) => {
                    Some(String::from(url))
                }
                Some(_) => return None,
                None => None,
            };
            let flags = block_flags
                | i32::from(span.bold)
                | (i32::from(span.italic) << 1)
                | (i32::from(span.underline) << 2)
                | (i32::from(span.strike) << 3)
                | (i32::from(span.code && !generated) << 4);
            runs.push(Run {
                text: span.text,
                flags,
                target,
            });
        }
    }
    Some(runs)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rich_text_and_web_fallback() {
        let runs = layout(
            "<head></head><body><p><b>Hi 📨</b> <a href='https://example.org/'>open</a></p></body>",
            false,
        )
        .unwrap();
        assert!(runs
            .iter()
            .any(|r| r.flags & 1 != 0 && r.text.contains("📨")));
        assert!(runs
            .iter()
            .any(|r| r.target.as_deref() == Some("https://example.org/")));
        for html in [
            "<img src='cid:x'>",
            "<TABLE>",
            "<p style='opacity:0'>",
            "<blockquote>",
        ] {
            assert!(layout(
                &alloc::format!("<head></head><body>{html}text</body>"),
                false
            )
            .is_none());
        }
    }
}
