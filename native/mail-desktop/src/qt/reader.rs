//! Rebuild a small passive Qt document from MailCraft's display blocks. Never
//! interpolate message markup, CSS, picture sources, fonts or arbitrary URLs.
use mail_backend::mail_file::{escape, grid, Align, Block, BlockKind, Letter, Marker};
use mail_reader_document::{InlineStyle, ReaderDocument, ReaderLink};
use std::fmt::Write;

const MAX_HTML: usize = 4 * 1024 * 1024;
const MAX_RUNS: usize = 16_384;

/// Offline stores already hold a passive document. Split runs at both style
/// and link boundaries without reparsing text as sender-supplied markup.
pub(super) fn offline_body(doc: &ReaderDocument) -> Option<String> {
    if doc.text.len() > MAX_HTML || doc.spans.len() + doc.links.len() > MAX_RUNS ||
        (doc.spans.is_empty() && doc.links.is_empty())
    {
        return None;
    }
    let mut html = String::from("<p style=\"white-space:pre-wrap\">");
    let mut at = 0;
    let mut spans = doc.spans.iter().peekable();
    let mut links = doc.links.iter().peekable();
    while at < doc.text.len() {
        if html.len() > MAX_HTML { return None; }
        while spans.next_if(|span| span.end <= at).is_some() {}
        while links.next_if(|link| link.end <= at).is_some() {}
        let mut end = doc.text.len();
        let mut style = InlineStyle::default();
        if let Some(span) = spans.peek() {
            if span.start <= at {
                end = end.min(span.end);
                style = span.style;
            } else {
                end = end.min(span.start);
            }
        }
        let mut url = None;
        if let Some(link) = links.peek() {
            if link.start <= at {
                end = end.min(link.end);
                url = link.web_target().filter(|s| s.len() <= 2048);
            } else {
                end = end.min(link.start);
            }
        }
        let styles = [
            (style.contains(InlineStyle::BOLD), "b"),
            (style.contains(InlineStyle::ITALIC) || style.contains(InlineStyle::QUOTE), "i"),
            (style.contains(InlineStyle::UNDERLINE), "u"),
            (style.contains(InlineStyle::STRIKE), "s"),
            (style.contains(InlineStyle::MONOSPACE), "tt"),
        ];
        write_run(&mut html, doc.text.get(at..end)?, url, styles)?;
        at = end;
    }
    html.push_str("</p>");
    (html.len() <= MAX_HTML).then_some(html)
}

fn write_run(html: &mut String, text: &str, url: Option<&str>, styles: [(bool, &str); 5]) -> Option<()> {
    if let Some(url) = url {
        write!(html, "<a href=\"{}\">", escape(url)).ok()?;
    }
    for (enabled, name) in styles {
        if enabled { write!(html, "<{name}>").ok()?; }
    }
    html.push_str(&escape(text).replace('\n', "<br>"));
    for (enabled, name) in styles.into_iter().rev() {
        if enabled { write!(html, "</{name}>").ok()?; }
    }
    if url.is_some() { html.push_str("</a>"); }
    Some(())
}

pub(super) fn rich_body(letter: &Letter) -> Option<String> {
    if letter.blocks.is_empty() {
        return None;
    }
    let mut html = format!(
        "<p><big><b>{}</b></big><br>{}</p>",
        escape(&letter.subject), escape(&letter.sender)
    );
    let mut remaining = MAX_RUNS;
    append(&mut html, &letter.blocks, &mut remaining)?;
    (html.len() <= MAX_HTML).then_some(html)
}

fn append(html: &mut String, blocks: &[Block], remaining: &mut usize) -> Option<()> {
    for block in blocks {
        if html.len() > MAX_HTML {
            return None;
        }
        *remaining = remaining.checked_sub(1 + block.spans.len())?;
        if let BlockKind::Table(table) = &block.kind {
            let cells = table.rows.iter().flat_map(|row| &row.cells);
            // A newsletter layout can stack on a phone-sized pane. Preserve row and
            // column relationships for data such as invoices and reservations.
            if table.layout || table.columns > 16 || table.rows.len() > 256 ||
                cells.clone().any(|cell| cell.rowspan > 256)
            {
                for cell in cells {
                    append(html, &cell.blocks, remaining)?;
                }
                continue;
            }
            let geometry = grid(table);
            *remaining = remaining.checked_sub(geometry.rows.checked_mul(geometry.columns)?)?;
            let border = u8::from(table.border || table.outline);
            write!(html, "<table cellspacing=\"0\" cellpadding=\"4\" border=\"{border}\">").ok()?;
            let mut placed = geometry.places.iter().zip(cells).peekable();
            for row in 0..geometry.rows {
                html.push_str("<tr>");
                while let Some((place, cell)) = placed.next_if(|(place, _)| place.row == row) {
                    let tag = if cell.header { "th" } else { "td" };
                    write!(html, "<{tag} rowspan=\"{}\" colspan=\"{}\">", place.rows, place.cols).ok()?;
                    append(html, &cell.blocks, remaining)?;
                    write!(html, "</{tag}>").ok()?;
                }
                html.push_str("</tr>");
            }
            html.push_str("</table>");
            continue;
        }
        if matches!(&block.kind, BlockKind::Rule) {
            html.push_str("<hr>");
            continue;
        }
        if block.spans.is_empty() {
            continue;
        }
        let tag = match &block.kind {
            BlockKind::Heading(1) => "h2",
            BlockKind::Heading(_) => "h3",
            _ => "p",
        };
        let direction = if block.rtl { " dir=\"rtl\"" } else { "" };
        let depth = match &block.kind {
            BlockKind::ListItem { depth, .. } => *depth,
            _ => 0,
        };
        let indent = 12 * block.quote.saturating_add(depth).min(4);
        let margin = if block.space > 0 || tag != "p" { 10 } else { 2 };
        let align = match block.align {
            Align::Left => "left",
            Align::Center => "center",
            Align::Right => "right",
        };
        let side = if block.rtl { "right" } else { "left" };
        write!(html, "<{tag}{direction} align=\"{align}\" style=\"margin-top:{margin}px;margin-bottom:0;margin-{side}:{indent}px;white-space:pre-wrap\">").ok()?;
        if block.quote > 0 {
            html.push_str("› ");
        }
        if let BlockKind::ListItem { marker, .. } = &block.kind {
            match marker {
                Marker::Bullet => html.push_str("• "),
                Marker::Number(n) => write!(html, "{n}. ").ok()?,
                Marker::Label(label) => write!(html, "{} ", escape(label)).ok()?,
                Marker::None => (),
            }
        }
        for span in &block.spans {
            if html.len() > MAX_HTML {
                return None;
            }
            let link = span.link.as_deref().filter(|url| url.len() <= 2048)
                .map(|url| ReaderLink { start: 0, end: span.text.len(), target: url.to_owned() });
            let url = link.as_ref().and_then(ReaderLink::web_target);
            let styles = [
                (span.bold, "b"),
                (span.italic, "i"),
                (span.underline, "u"),
                (span.strike, "s"),
                (span.code || matches!(&block.kind, BlockKind::Preformatted), "tt"),
            ];
            write_run(html, &span.text, url, styles)?;
        }
        write!(html, "</{tag}>").ok()?;
    }
    Some(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_reconstructed_styles_and_web_addresses_reach_qt() {
        let raw = concat!(
            "Subject: <img src=x>\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<style>p {background-image:url(file:///private)}</style>",
            "<p><b>Welcome</b> &lt;tag&gt; <a href='https://example.org/'>site</a></p>",
            "<img src='https://tracker.invalid/'><a href='file:///secret'>local</a>",
            "<script>alert(1)</script>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("<b>Welcome</b>") && html.contains("&lt;tag&gt;"));
        assert!(html.contains("https://example.org/"));
        for active in ["<img", "tracker.invalid", "file:", "<script", "url("] {
            assert!(!html.contains(active));
        }
    }

    #[test]
    fn offline_reader_splits_utf8_styles_across_links_and_escapes_literal_tags() {
        let mut doc = ReaderDocument::from_plain("é<x>");
        doc.links.push(ReaderLink { start: 0, end: 3, target: "https://example.org/".into() });
        doc.spans.push(mail_reader_document::TextSpan { start: 2, end: 5, style: InlineStyle::BOLD });
        let html = offline_body(&doc).unwrap();
        assert!(html.contains("<b>&lt;</b></a><b>x&gt;</b>"));
        assert!(!html.contains("<x>"));
        doc.spans[0].start = 1;
        assert!(offline_body(&doc).is_none());
    }

    #[test]
    fn data_table_keeps_headers_and_spanning_cells() {
        let raw = concat!(
            "Subject: Invoice\r\nContent-Type: text/html\r\n\r\n",
            "<table border='1'><tr><th>Item</th><th>Price</th></tr>",
            "<tr><td colspan='2'>Paid</td></tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("<table ") && html.contains("<th "));
        assert!(html.contains("colspan=\"2\"") && html.contains("Paid"));
    }

    #[test]
    fn plain_and_hidden_bodies_do_not_generate_rich_content() {
        for raw in [
            "Subject: Plain\r\n\r\n<b>literal</b>",
            "Subject: Hidden\r\nContent-Type: text/html\r\n\r\n<p hidden>secret</p>",
        ] {
            let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
            assert!(rich_body(&letter).is_none());
        }
    }
}
