//! Match the inline formatting shown by both compose editors. Only emit fixed
//! tags. Pasted HTML and quoted lines are text, never document markup.
use mailcraft_html::escape;

pub(super) fn render(source: &str) -> Option<(String, String)> {
    let mut plain = String::new();
    let mut html = String::new();
    let mut copied = 0;
    let mut offset = 0;
    for line in source.split_inclusive('\n') {
        let mut tail = if line.starts_with('>') { "" } else { line };
        while let Some(pos) = tail.find(['*', '~', '`']) {
            let start = &tail[pos..];
            tail = &start[1..];
            let (marker, open, close) = match start.as_bytes() {
                [b'*', b'*', ..] => ("**", "<strong>", "</strong>"),
                [b'*', ..] => ("*", "<em>", "</em>"),
                [b'~', b'~', ..] => ("~~", "<s>", "</s>"),
                [b'`', ..] => ("`", "<code>", "</code>"),
                _ => continue,
            };
            let text = &start[marker.len()..];
            let Some(end) = text.find(['*', '~', '`', '\r', '\n']) else {
                break;
            };
            let value = &text[..end];
            if value.is_empty() || value.trim() != value || !text[end..].starts_with(marker) {
                continue;
            }
            let before = offset + line.len() - start.len();
            let gap = &source[copied..before];
            plain.push_str(gap);
            plain.push_str(value);
            html.push_str(&escape(gap));
            html.push_str(open);
            html.push_str(&escape(value));
            html.push_str(close);
            tail = &text[end + marker.len()..];
            copied = offset + line.len() - tail.len();
        }
        offset += line.len();
    }
    if copied == 0 {
        return None;
    }
    plain.push_str(&source[copied..]);
    html.push_str(&escape(&source[copied..]));
    Some((plain, html.replace("\r\n", "\n").replace('\n', "<br>")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn markup_never_makes_pasted_html_active() {
        let (plain, html) = render("A & **<img>**\r\n*B* ~~old~~ `ß`\n> *quoted*\n\"'").unwrap();
        assert_eq!(plain, "A & <img>\r\nB old ß\n> *quoted*\n\"'");
        assert_eq!(html, "A &amp; <strong>&lt;img&gt;</strong><br><em>B</em> <s>old</s> <code>ß</code><br>&gt; *quoted*<br>&quot;&#39;");
    }

    #[test]
    fn leave_literal_text_alone() {
        for text in [
            "",
            "**unfinished",
            "* not bold *",
            "3 * 5 * 2",
            "x~y",
            ">\t**quote**",
            "*one\ntwo*",
            "<html>",
        ] {
            assert!(render(text).is_none(), "{text}");
        }
    }
}
