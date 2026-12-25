//! Rebuild a small passive document for both readers from MailCraft's display blocks. Never
//! interpolate message markup, CSS, picture sources, fonts or arbitrary URLs.
use mail_backend::mail_file::{escape, grid, Align, Block, BlockKind, Letter, Marker};
use std::fmt::Write;

const MAX_HTML: usize = 4 * 1024 * 1024;
const MAX_RUNS: usize = 16_384;

fn write_run(
    html: &mut String,
    text: &str,
    url: Option<&str>,
    styles: [(bool, &str); 5],
) -> Option<()> {
    if let Some(url) = url {
        write!(html, "<a href=\"{}\">", escape(url)).ok()?;
    }
    for (enabled, name) in styles {
        if enabled {
            write!(html, "<{name}>").ok()?;
        }
    }
    // Span text is never inserted in an attribute. Copy whole UTF-8 runs
    // straight into the document without allocating two strings per span.
    let mut start = 0;
    for (i, byte) in text.bytes().enumerate() {
        let entity = match byte {
            b'&' => "&amp;",
            b'<' => "&lt;",
            b'>' => "&gt;",
            b'\n' => "<br>",
            _ => continue,
        };
        html.push_str(&text[start..i]);
        html.push_str(entity);
        if html.len() > MAX_HTML {
            return None;
        }
        start = i + 1;
    }
    html.push_str(&text[start..]);
    for (enabled, name) in styles.into_iter().rev() {
        if enabled {
            write!(html, "</{name}>").ok()?;
        }
    }
    if url.is_some() {
        html.push_str("</a>");
    }
    Some(())
}

pub(crate) fn rich_body(letter: &Letter) -> Option<String> {
    if letter.blocks.is_empty() {
        return None;
    }
    if let Some(html) = letter.rendered.get() {
        return Some(html.clone());
    }
    let mut html = format!(
        "<p><big><b>{}</b></big><br>{}</p>",
        escape(&letter.subject),
        escape(&letter.sender)
    );
    html.reserve(letter.text.len().min(64 * 1024));
    let mut remaining = MAX_RUNS;
    append(&mut html, &letter.blocks, &mut remaining)?;
    if html.len() <= 64 * 1024 {
        let _ = letter.rendered.set(html.clone());
    }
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
            if table.layout
                || table.columns > 16
                || table.rows.len() > 256
                || cells.clone().any(|cell| cell.rowspan > 256)
            {
                for cell in cells.filter(|cell| !cell.held) {
                    append(html, &cell.blocks, remaining)?;
                }
                continue;
            }
            let geometry = grid(table);
            *remaining = remaining.checked_sub(geometry.rows.checked_mul(geometry.columns)?)?;
            let border = u8::from(table.border || table.outline);
            write!(
                html,
                "<table cellspacing=\"0\" cellpadding=\"4\" border=\"{border}\">"
            )
            .ok()?;
            let mut placed = geometry.places.iter().zip(cells).peekable();
            for row in 0..geometry.rows {
                html.push_str("<tr>");
                while let Some((place, cell)) = placed.next_if(|(place, _)| place.row == row) {
                    let tag = if cell.header { "th" } else { "td" };
                    write!(
                        html,
                        "<{tag} rowspan=\"{}\" colspan=\"{}\">",
                        place.rows, place.cols
                    )
                    .ok()?;
                    if !cell.held {
                        append(html, &cell.blocks, remaining)?;
                    }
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
        if let BlockKind::Image {
            src,
            data,
            width,
            height,
            ..
        } = &block.kind
        {
            if !matches!(width, Some(0..=1)) && !matches!(height, Some(0..=1)) {
                if let Some(image) = data.as_ref().and_then(|p| crate::images::raster(p)) {
                    html.push_str(&image);
                    continue;
                } else if let Some(marker) = crate::images::marker(src) {
                    html.push_str(&marker);
                }
            }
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
        let margin = if block.gap > 0 {
            block.gap.min(36)
        } else if tag != "p" {
            10
        } else {
            (block.space.min(3) * 10).max(2)
        };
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
            let image_link = match &block.kind {
                BlockKind::Image { link, .. } => link.as_deref(),
                _ => None,
            };
            let url = span.link.as_deref().or(image_link).filter(|url| {
                url.len() <= 2048
                    && url.split_once("://").is_some_and(|(scheme, _)| {
                        scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http")
                    })
                    && mailcraft_html::is_safe_url(url)
            });
            let styles = [
                (span.bold, "b"),
                (span.italic, "i"),
                (span.underline, "u"),
                (span.strike, "s"),
                (
                    span.code || matches!(&block.kind, BlockKind::Preformatted),
                    "tt",
                ),
            ];
            if let Some(size) = span.size {
                let percent = (u16::from(size) * 100 / 16).clamp(85, 200);
                write!(html, "<span style=\"font-size:{percent}%\">").ok()?;
            }
            write_run(html, &span.text, url, styles)?;
            if span.size.is_some() {
                html.push_str("</span>");
            }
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
    fn cached_runs_preserve_wrapping_and_escape_utf8() {
        let raw = "Subject: Example\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p dir=rtl>مرحبا &amp; &lt;example&gt;<br>第二行</p>";
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(
            html.contains("dir=\"rtl\"")
                && html.contains("مرحبا &amp; &lt;example&gt;")
                && html.contains("第二行")
        );
        assert_eq!(letter.rendered.get(), Some(&html));
        assert_eq!(rich_body(&letter.clone()).as_ref(), Some(&html));
    }

    #[test]
    fn oversized_quote_link_keeps_visible_lines_and_respects_run_budget() {
        let url = format!("https://example.org/{}", "a".repeat(2048));
        let span = mailcraft_html::Span::linked("Résumé\n第二行", url);
        let mut block = Block::new(BlockKind::Paragraph, vec![span]);
        block.quote = 1;
        let blocks = [block];
        let mut html = String::new();
        assert!(append(&mut html, &blocks, &mut 1).is_none());
        append(&mut html, &blocks, &mut 2).unwrap();
        assert!(html.contains("› Résumé<br>第二行") && !html.contains("href="));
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
