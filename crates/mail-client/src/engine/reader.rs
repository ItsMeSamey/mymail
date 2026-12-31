//! Rebuild a small passive document for both readers from MailCraft's display blocks. Never
//! interpolate message markup, CSS, picture sources, fonts or arbitrary URLs.
use mail_backend::mail_file::{Align, Block, BlockKind, Letter, Marker, escape, grid};
use mailcraft_html::{
    Cell, Insets, Length, Line, LineHeight, LineStyle, Rgb, Sides, Span, Table, VAlign,
};
use std::{fmt::Write, sync::{Arc, LazyLock}};
use crate::images::{web_url, PicturePresentation};
use mail_backend::passive_action::{linked_picture_label, LinkedPictureLabel, NEUTRAL_LINKED_PICTURE_LABEL};

const MAX_HTML: usize = 4 * 1024 * 1024;
const MAX_RUNS: usize = 16_384;

fn room_for_html(html: &str, bytes: usize) -> bool {
    html.len().checked_add(bytes).is_some_and(|n| n <= MAX_HTML)
}
fn push_html(html: &mut String, text: &str) -> Option<()> {
    if !room_for_html(html, text.len()) {
        return None;
    }
    html.push_str(text);
    Some(())
}

fn write_run(html: &mut String, text: &str, styles: [(bool, &str); 5]) -> Option<()> {
    for (enabled, name) in styles {
        if enabled {
            if !room_for_html(html, name.len() + 2) { return None; }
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
        push_html(html, &text[start..i])?;
        push_html(html, entity)?;
        start = i + 1;
    }
    push_html(html, &text[start..])?;
    for (enabled, name) in styles.into_iter().rev() {
        if enabled {
            if !room_for_html(html, name.len() + 3) { return None; }
            write!(html, "</{name}>").ok()?;
        }
    }
    Some(())
}

// Colour names and geometry are typed, bounded MailCraft values, never raw
// CSS. Explicit paper colours can retain sender colours with readable
// contrast; unknown paper (the host's live theme) uses its default colours.
static SRGB: LazyLock<[f64; 256]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let v = i as f64 / 255.0;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    })
});
fn luminance(Rgb(r, g, b): Rgb) -> f64 {
    0.2126 * SRGB[r as usize] + 0.7152 * SRGB[g as usize] + 0.0722 * SRGB[b as usize]
}
fn contrast(a: Rgb, b: Rgb) -> f64 {
    let (a, b) = (luminance(a), luminance(b));
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}
fn readable_color(paper: Rgb, requested: Option<Rgb>) -> Rgb {
    requested
        .filter(|&c| contrast(c, paper) >= 4.5)
        .unwrap_or_else(|| {
            let black = Rgb(0, 0, 0);
            let white = Rgb(255, 255, 255);
            if contrast(black, paper) >= contrast(white, paper) {
                black
            } else {
                white
            }
        })
}
fn css_color(html: &mut String, property: &str, Rgb(r, g, b): Rgb) -> Option<()> {
    write!(html, "{property}:#{r:02x}{g:02x}{b:02x};").ok()
}
fn align_name(align: Align) -> &'static str {
    match align {
        Align::Left => "left",
        Align::Center => "center",
        Align::Right => "right",
    }
}
fn css_width(html: &mut String, width: Option<Length>) -> Option<()> {
    match width {
        Some(Length::Px(n)) => write!(html, "width:{}px;max-width:100%;", n.clamp(1, 640)).ok()?,
        Some(Length::Percent(n)) => {
            write!(html, "width:{}%;max-width:100%;", n.clamp(1, 100)).ok()?
        }
        None => (),
    }
    Some(())
}
// Placement of the frame is independent of the text inside its cells.
fn css_frame_placement(html: &mut String, align: Align) {
    match align {
        Align::Left => (),
        Align::Center => html.push_str("margin-left:auto;margin-right:auto;"),
        Align::Right => html.push_str("margin-left:auto;margin-right:0;"),
    }
}
fn css_padding(html: &mut String, padding: Option<Insets>) -> Option<()> {
    if let Some(p) = padding {
        write!(
            html,
            "padding:{}px {}px {}px {}px;",
            p.top.min(32),
            p.right.min(48),
            p.bottom.min(32),
            p.left.min(48)
        )
        .ok()?;
    }
    Some(())
}
// A retained footer spacer belongs inside the cell, not to the next
// row or paragraph. Keep its original bottom padding (or the reader's
// default) and cap the combined room at MailCraft's own 64px bound.
fn css_cell_padding(
    html: &mut String,
    padding: Option<Insets>,
    room_below: u8,
    default_bottom: u8,
) -> Option<()> {
    css_padding(html, padding)?;
    if room_below > 0 {
        let bottom = padding.map_or(default_bottom, |p| p.bottom);
        let total = bottom.saturating_add(room_below).min(mailcraft_html::MAX_BOX_PX);
        write!(html, "padding-bottom:{total}px;").ok()?;
    }
    Some(())
}
fn css_lines(
    html: &mut String,
    lines: [Line; 4],
    sides: Sides,
    all: bool,
    paper: Option<Rgb>,
) -> Option<()> {
    for (i, (side, flag)) in [
        ("top", sides.top),
        ("right", sides.right),
        ("bottom", sides.bottom),
        ("left", sides.left),
    ]
    .into_iter()
    .enumerate()
    {
        let line = lines[i];
        if line.width == 0 && !flag && !all {
            continue;
        }
        let style = match line.style {
            LineStyle::Solid => "solid",
            LineStyle::Dashed => "dashed",
            LineStyle::Dotted => "dotted",
        };
        write!(html, "border-{side}:{}px {style} ", line.width.clamp(1, 4)).ok()?;
        if let Some(Rgb(r, g, b)) = line
            .color
            .filter(|&c| paper.is_some_and(|bg| contrast(c, bg) >= 3.0))
        {
            write!(html, "#{r:02x}{g:02x}{b:02x};").ok()?;
        } else {
            html.push_str("currentColor;");
        }
    }
    Some(())
}
fn styled_table(t: &Table) -> bool {
    t.background.is_some() || t.outline || t.radius > 0 || t.lines.iter().any(|l| l.is_set())
}
fn styled_cell_surface(c: &Cell) -> bool {
    c.background.is_some()
        || c.padding.is_some()
        || c.radius > 0
        || c.border.any()
        || c.lines.iter().any(|l| l.is_set())
        || c.valign.is_some()
}
fn styled_cell(c: &Cell) -> bool {
    c.room_below > 0 || styled_cell_surface(c)
}
// A simple presentation row may carry distinct pixel widths, e.g. an icon
// column or a narrower secondary action. Keep those typed widths as flex
// bases without growing them into equal columns; the parent's wrapping and
// the cells' max-width still admit a stack in a narrower reader. Relative
// widths have meaning only when this entire simple row accounts for 100%.
fn relative_row_gap(cells: &[Cell], gap: u8) -> Option<u16> {
    if !(2..=3).contains(&cells.len()) { return None; }
    let total = cells.iter().try_fold(0u16, |sum, cell| match cell.width {
        Some(Length::Percent(n @ 1..=100)) => Some(sum + u16::from(n)),
        _ => None,
    })?;
    (total == 100).then_some(u16::from(gap) * (cells.len() as u16 - 1))
}

fn css_simple_cell_flex(html: &mut String, width: Option<Length>, relative_gap: Option<u16>) -> Option<()> {
    match width {
        Some(Length::Px(n)) => write!(html, "flex:0 1 {}px;", n.clamp(1, 640)).ok()?,
        Some(Length::Percent(n)) if relative_gap.is_some() => {
            // Share the existing row gap in exact hundredths of a CSS pixel.
            // The 160px preferred basis retains wrapping, not a minimum width:
            // a singleton can still shrink to the reader's available width.
            let share = relative_gap? * u16::from(n);
            write!(html, "flex:{n} 1 max(160px,calc({n}% - {}.{:02}px));", share / 100, share % 100).ok()?;
        }
        _ => html.push_str("flex:1 1 160px;"),
    }
    Some(())
}
// CSS vertical-align has no effect on a flex item. Keep the surface and its
// hit area stretched with the row, aligning only one normal-flow content
// wrapper when the authored simple layout cell asks for middle or bottom.
fn simple_cell_vertical_alignment(cell: &Cell, simple: bool) -> Option<&'static str> {
    if !simple { return None; }
    match cell.valign {
        Some(VAlign::Middle) => Some("center"),
        Some(VAlign::Bottom) => Some("flex-end"),
        _ => None,
    }
}

fn vertical_content_style(html: &mut String, alignment: &str) -> Option<()> {
    write!(html, "display:flex;flex-direction:column;justify-content:{alignment};").ok()
}

fn table_css(html: &mut String, t: &Table, paper: Option<Rgb>, width: bool) -> Option<()> {
    if let Some(bg) = t.background {
        css_color(html, "background-color", bg)?;
        css_color(html, "color", readable_color(bg, None))?;
    }
    css_lines(
        html,
        t.lines,
        Sides::default(),
        t.outline,
        t.background.or(paper),
    )?;
    if t.radius > 0 {
        write!(html, "border-radius:{}px;", t.radius.min(24)).ok()?;
    }
    if width {
        css_width(html, t.width)?;
    }
    Some(())
}
fn cell_css(
    html: &mut String,
    c: &Cell,
    paper: Option<Rgb>,
    width: bool,
    default_bottom: u8,
) -> Option<()> {
    if let Some(bg) = c.background {
        css_color(html, "background-color", bg)?;
        css_color(html, "color", readable_color(bg, None))?;
    }
    css_lines(html, c.lines, c.border, false, c.background.or(paper))?;
    css_cell_padding(html, c.padding, c.room_below, default_bottom)?;
    if c.radius > 0 {
        write!(html, "border-radius:{}px;", c.radius.min(24)).ok()?;
    }
    if let Some(valign) = c.valign {
        write!(
            html,
            "vertical-align:{};",
            match valign {
                VAlign::Top => "top",
                VAlign::Middle => "middle",
                VAlign::Bottom => "bottom",
            }
        )
        .ok()?;
    }
    if width {
        css_width(html, c.width)?;
    }
    Some(())
}
fn css_font(html: &mut String, font: &str) -> Option<()> {
    // Only bounded local family names; never a CSS value or URL supplied by
    // the message. Generic families retain their normal CSS meaning.
    let mut started = false;
    for name in font.split(',').take(8) {
        let name = name.trim();
        // Same typed family-name contract as MailCraft: letters and
        // digits in any script, literal spaces/hyphens, at most 32
        // characters. No quotes, CSS punctuation, escapes or controls.
        if name.is_empty()
            || name.chars().count() > 32
            || matches!(name, "inherit" | "initial" | "unset" | "revert" | "revert-layer")
            || !name.chars().all(|c| c.is_alphanumeric() || c == ' ' || c == '-')
        {
            continue;
        }
        if !started {
            html.push_str("font-family:");
            started = true;
        } else {
            html.push(',');
        }
        if matches!(
            name,
            "serif" | "sans-serif" | "monospace" | "cursive" | "fantasy" | "system-ui"
        ) {
            html.push_str(name);
        } else {
            write!(html, "'{name}'").ok()?;
        }
    }
    if started {
        html.push(';');
    }
    Some(())
}
#[cfg(test)]
fn write_span(
    html: &mut String,
    span: &Span,
    url: Option<&str>,
    pre: bool,
    paper: Option<Rgb>,
) -> Option<()> {
    write_span_run(html, span, url, pre, paper, true, &mut String::new())
}

fn write_span_run(
    html: &mut String, span: &Span, url: Option<&str>, pre: bool,
    paper: Option<Rgb>, wrap_link: bool, prefix: &mut String,
) -> Option<()> {
    if !room_for_html(html, span.text.len()) {
        return None;
    }
    // Only the bounded attribute prefix is assembled separately; message
    // text still streams directly into the checked document.
    prefix.clear();
    if let Some(url) = url.filter(|_| wrap_link) {
        write!(
            prefix,
            "<a href=\"{}\"{}>",
            escape(url),
            if span.bare {
                " style=\"text-decoration:none\""
            } else {
                ""
            }
        )
        .ok()?;
    }
    let effective_paper = span.background.or(paper);
    let explicit_color = effective_paper.is_some()
        && (span.color.is_some() || span.background.is_some() || url.is_some());
    let styled = span.background.is_some()
        || explicit_color
        || span.size.is_some()
        || span.weight.is_some()
        || span.font.is_some();
    if styled {
        prefix.push_str("<span style=\"");
        if let Some(bg) = span.background {
            css_color(prefix, "background-color", bg)?;
        }
        if let Some(bg) = effective_paper.filter(|_| explicit_color) {
            css_color(prefix, "color", readable_color(bg, span.color))?;
        }
        if let Some(size) = span.size {
            let percent = (u16::from(size) * 100 / 16).clamp(70, 250);
            write!(prefix, "font-size:{percent}%;").ok()?;
        }
        if let Some(weight) = span.weight {
            write!(prefix, "font-weight:{};", weight.clamp(100, 900)).ok()?;
        }
        if let Some(font) = &span.font {
            css_font(prefix, font)?;
        }
        prefix.push_str("\">");
    }
    push_html(html, prefix)?;
    let styles = [
        (span.bold && span.weight.is_none(), "b"),
        (span.italic, "i"),
        (span.underline, "u"),
        (span.strike, "s"),
        (span.code || pre, "tt"),
    ];
    write_run(html, &span.text, styles)?;
    if styled {
        push_html(html, "</span>")?;
    }
    if wrap_link && url.is_some() {
        push_html(html, "</a>")?;
    }
    Some(())
}

// MailCraft clones one Arc for the runs of a single admitted authored link.
// Do not infer ownership from equal URL text. Its parser may already have
// coalesced identical-format adjacent authored links, which cannot be split here.
fn same_anchor(owner: &Arc<str>, other: Option<&Arc<str>>) -> bool {
    other.is_some_and(|other| Arc::ptr_eq(owner, other))
}

fn write_inline_spans(
    html: &mut String, spans: &[Span], image_link: Option<&str>,
    pre: bool, paper: Option<Rgb>,
) -> Option<()> {
    let mut index = 0;
    // Reuse attribute storage across runs, never across messages.
    let mut prefix = String::new();
    while let Some(span) = spans.get(index) {
        let explicit = span.link.as_ref();
        let url = explicit.map(|link| link.as_ref()).or(image_link).and_then(web_url);
        let mut end = index + 1;
        if let (Some(owner), Some(_)) = (explicit, url) {
            while spans.get(end).is_some_and(|next|
                next.bare == span.bare && same_anchor(owner, next.link.as_ref()))
            {
                end += 1;
            }
        }
        if end == index + 1 {
            write_span_run(html, span, url, pre, paper, true, &mut prefix)?;
        } else {
            let url = url?;
            prefix.clear();
            write!(prefix, "<a href=\"{}\"{}>", escape(url),
                if span.bare { " style=\"text-decoration:none\"" } else { "" }).ok()?;
            push_html(html, &prefix)?;
            for run in &spans[index..end] {
                // Keep the admitted-link color witness even without a nested anchor.
                write_span_run(html, run, Some(url), pre, paper, false, &mut prefix)?;
            }
            push_html(html, "</a>")?;
        }
        index = end;
    }
    Some(())
}

struct Cta<'a> {
    table: &'a Table,
    cell: &'a Cell,
    block: &'a Block,
    url: &'a str,
}
// A box is a passive clickable action only when every child belongs to one
// admitted web destination. MailCraft splits a label around a picture into
// multiple blocks; that must not split the button into unrelated hit targets.
// Require real linked text; image-only, mixed, quoted, held and spanning
// cells retain their existing ordinary rendering.
fn linked_cta_cell(c: &Cell) -> Option<(&Block, &str)> {
    if c.held || c.spacer || c.header || c.colspan != 1 || c.rowspan != 1 {
        return None;
    }
    let b = c.blocks.iter().find(|b|
        matches!(&b.kind, BlockKind::Paragraph | BlockKind::Heading(_))
    )?;
    let owner = b.spans.first()?.link.as_ref()?;
    let url = web_url(owner.as_ref())?;
    let mut visible_label = false;
    for child in &c.blocks {
        if child.quote != 0 || child.in_item || child.align != b.align || child.rtl != b.rtl
            || (c.blocks.len() > 1 && child.inset != [0, 0])
        {
            return None;
        }
        match &child.kind {
            BlockKind::Paragraph | BlockKind::Heading(_) => {
                if child.line_height != b.line_height || child.spans.is_empty()
                    || !child.spans.iter().all(|s| same_anchor(owner, s.link.as_ref()))
                {
                    return None;
                }
                visible_label |= child.spans.iter().any(|s| !s.text.trim().is_empty());
            }
            BlockKind::Image { link, width, height, .. } => {
                // The picture's own link is authoritative for its alt text.
                // A conflicting alt span or tracking-sized image does not
                // qualify, and a missing picture link is never inferred.
                if !same_anchor(owner, link.as_ref())
                    || matches!(width, Some(0..=1)) || matches!(height, Some(0..=1))
                    || !child.spans.iter().all(|s| s.link.is_none() || same_anchor(owner, s.link.as_ref()))
                {
                    return None;
                }
            }
            _ => return None,
        }
    }
    visible_label.then_some((b, url))
}

fn cta_content_cost(cell: &Cell) -> Option<(usize, usize)> {
    cell.blocks.iter().try_fold((0usize, 0usize), |(text, runs), block| {
        let text = block.spans.iter().try_fold(text, |n, span| n.checked_add(span.text.len()))?;
        Some((text, runs.checked_add(1usize.checked_add(block.spans.len())?)?))
    })
}

fn write_cta_content(html: &mut String, cell: &Cell, paper: Option<Rgb>) -> Option<()> {
    let mut prefix = String::new();
    for (i, block) in cell.blocks.iter().enumerate() {
        if i != 0 {
            // MailCraft moves the spaces around pictures into the block
            // relationship; separate lines are not concatenated either.
            push_html(html, if block.beside { " " } else { "<br>" })?;
        }
        if !write_picture_with_outer_action(html, block, false, true)? {
            for span in &block.spans {
                write_span_run(html, span, None, false, paper, false, &mut prefix)?;
            }
        }
        if !room_for_html(html, 0) { return None; }
    }
    Some(())
}

fn cta(block: &Block) -> Option<Cta<'_>> {
    let BlockKind::Table(t) = &block.kind else {
        return None;
    };
    if block.quote != 0 || block.in_item || !t.layout || t.columns != 1
        || t.rows.len() != 1 || t.rows[0].cells.len() != 1
    {
        return None;
    }
    let c = &t.rows[0].cells[0];
    if !styled_table(t) && !styled_cell_surface(c) {
        return None;
    }
    let (b, url) = linked_cta_cell(c)?;
    Some(Cta {
        table: t,
        cell: c,
        block: b,
        url,
    })
}

// Template newsletters commonly encode adjacent Yes/No or primary/secondary
// actions as styled cells in the same presentation table. These are not
// separate 1x1 tables. Keep the original cell/flex geometry, but let the
// actual passive anchor own its whole typed surface rather than just words.
// A bare alignment, width or footer spacer alone does not create a button.
fn layout_cell_cta(c: &Cell) -> Option<(&Block, &str)> {
    if !(c.background.is_some() || c.padding.is_some() || c.radius > 0
        || c.border.any() || c.lines.iter().any(|line| line.is_set()))
    {
        return None;
    }
    linked_cta_cell(c)
}

fn write_layout_cell_cta(
    html: &mut String,
    cell: &Cell,
    b: &Block,
    url: &str,
    simple: bool,
    relative_gap: Option<u16>,
    remaining: &mut usize,
    paper: Option<Rgb>,
) -> Option<()> {
    // The caller already charged the cell, exactly as its stacked path does.
    let (minimum_text, runs) = cta_content_cost(cell)?;
    if !room_for_html(html, minimum_text) { return None; }
    let mut head = String::new();
    *remaining = remaining.checked_sub(runs)?;
    let surface = cell.background.or(paper);
    let vertical = simple_cell_vertical_alignment(cell, simple);
    write!(head, "<a href=\"{}\"{} style=\"", escape(url), if b.rtl { " dir=\"rtl\"" } else { "" }).ok()?;
    if let Some(alignment) = vertical { vertical_content_style(&mut head, alignment)?; }
    else { head.push_str("display:block;"); }
    write!(head, "box-sizing:border-box;max-width:100%;min-width:0;overflow-wrap:anywhere;white-space:normal;text-align:{};text-decoration:none;", align_name(b.align)).ok()?;
    if simple {
        css_simple_cell_flex(&mut head, cell.width, relative_gap)?;
    }
    // Do not duplicate the table's own frame or infer cell width from it.
    // Use the same bounded typed cell surface as the old layout path.
    cell_css(&mut head, cell, paper, false, 0)?;
    if cell.background.is_none() {
        if let Some(bg) = surface {
            css_color(&mut head, "color", readable_color(bg, None))?;
        }
    }
    match b.line_height {
        Some(LineHeight::Scale(n)) => write!(head, "line-height:{}%;", n.clamp(100, 250)).ok()?,
        Some(LineHeight::Px(n)) => write!(head, "line-height:{}px;", n.clamp(10, 64)).ok()?,
        None => (),
    }
    head.push_str("\">");
    if !room_for_html(html, head.len().checked_add(minimum_text)?) { return None; }
    push_html(html, &head)?;
    if vertical.is_some() { push_html(html, "<div style=\"min-width:0;max-width:100%;\">")?; }
    write_cta_content(html, cell, surface)?;
    if vertical.is_some() { push_html(html, "</div>")?; }
    push_html(html, "</a>")?;
    Some(())
}
fn write_cta(
    html: &mut String,
    cta: &Cta<'_>,
    remaining: &mut usize,
    paper: Option<Rgb>,
) -> Option<()> {
    let Cta {
        table: t,
        cell: c,
        block: b,
        url,
    } = cta;
    let (minimum_text, runs) = cta_content_cost(c)?;
    if !room_for_html(html, minimum_text) { return None; }
    let mut head = String::new();
    *remaining = remaining.checked_sub(runs)?;
    let explicit = c.background.or(t.background);
    let surface = explicit.or(paper);
    write!(head, "<a href=\"{}\"{} style=\"display:inline-block;box-sizing:border-box;max-width:100%;vertical-align:middle;white-space:normal;overflow-wrap:anywhere;text-align:{};text-decoration:none;",
        escape(url), if b.rtl { " dir=\"rtl\"" } else { "" }, align_name(b.align)).ok()?;
    // One anchor contains the entire styled target, even when text spans have
    // different emphasis. Do not emit forms, buttons, VML or nested anchors.
    css_width(&mut head, c.width.or(t.width))?;
    if let Some(bg) = explicit {
        css_color(&mut head, "background-color", bg)?;
    }
    if let Some(bg) = surface {
        css_color(&mut head, "color", readable_color(bg, None))?;
    }
    css_cell_padding(
        &mut head,
        c.padding.or(Some(Insets {
            top: 6,
            right: 12,
            bottom: 6,
            left: 12,
        })),
        c.room_below,
        6,
    )?;
    css_lines(&mut head, t.lines, Sides::default(), t.outline, surface)?;
    css_lines(&mut head, c.lines, c.border, false, surface)?;
    if t.radius.max(c.radius) > 0 {
        write!(head, "border-radius:{}px;", t.radius.max(c.radius).min(24)).ok()?;
    }
    // The linked paragraph's direction and bounded line-height are part of
    // MailCraft's typed box, just as for adjacent layout-cell actions.
    match b.line_height {
        Some(LineHeight::Scale(n)) => write!(head, "line-height:{}%;", n.clamp(100, 250)).ok()?,
        Some(LineHeight::Px(n)) => write!(head, "line-height:{}px;", n.clamp(10, 64)).ok()?,
        None => (),
    }
    if t.inline {
        write!(
            head,
            "margin-left:{}px;margin-right:{}px;",
            t.box_margin[0].min(32),
            t.box_margin[1].min(32)
        )
        .ok()?;
    }
    head.push_str("\">");
    if !room_for_html(html, head.len().checked_add(minimum_text)?) { return None; }
    push_html(html, &head)?;
    write_cta_content(html, c, surface)?;
    push_html(html, "</a>")?;
    Some(())
}

// A picture has one safe emission path, whether it is in an ordinary
// paragraph or on a line of its own. Only the explicit local raster and
// the existing host-consent marker can appear; no raw source is embedded.
fn write_picture(html: &mut String, block: &Block, aligned_line: bool) -> Option<bool> {
    write_picture_with_outer_action(html, block, aligned_line, false)
}

fn write_picture_with_outer_action(
    html: &mut String,
    block: &Block,
    aligned_line: bool,
    inside_action: bool,
) -> Option<bool> {
    let BlockKind::Image { src, data, width, height, link } = &block.kind else {
        return Some(false);
    };
    if matches!(width, Some(0..=1)) || matches!(height, Some(0..=1)) {
        return Some(false);
    }
    let alt: String = block.spans.iter().flat_map(|s| s.text.chars()).take(256).collect();
    let action_link = if inside_action { None } else { link.as_deref().and_then(web_url) };
    let fallback_label = linked_picture_label(&block.spans, action_link, src, *width, *height);
    let display_alt = if fallback_label == Some(LinkedPictureLabel::Neutral) {
        NEUTRAL_LINKED_PICTURE_LABEL
    } else {
        &alt
    };
    let picture = PicturePresentation {
        align: aligned_line.then(|| align_name(block.align)),
        // The enclosing action already owns this exact destination. Do not
        // nest a second anchor, including when a consented image later
        // replaces its inert marker.
        link: action_link,
        alt: display_alt,
        width: width.map(|w| w.clamp(2, 1024)),
        max_height: if width.is_none() { height.map(|h| h.clamp(2, 1024)) } else { None },
        padding: block.image_padding.map(|p| [p.top.min(32), p.right.min(48), p.bottom.min(32), p.left.min(48)]),
    };
    if data.as_ref().is_some_and(|bytes| picture.write_inline(html, bytes, MAX_HTML)) {
        return Some(true);
    }
    if let Some(marker) = picture.marker(src) {
        push_html(html, &marker)?;
        // A linked image with no admitted raster still has a readable
        // action. An enclosing CTA already owns its link; the picture's
        // link is None there, so no nested/duplicate anchor is introduced.
        // Only consume a complete, same-owner alt or an explicitly sized
        // label-less offered picture. A malformed typed
        // image whose spans name a different destination, or whose alt
        // exceeds the picture metadata budget, retains the old span path.
        if fallback_label.is_some() {
            if let Some(fallback) = picture.linked_fallback() {
                push_html(html, &fallback)?;
                // The fallback consumed this picture's alt spans and link.
                // Do not let append_paper/beside emit the same action again.
                return Some(true);
            }
        }
    }
    Some(false)
}

// MailCraft's beside flag is a line relationship, not a request to
// collapse paragraphs indiscriminately. Admit only complete ordinary runs
// with the same paragraph style and an already supplied picture. Leave
// lists, quotes, CTA/other tables, remote/missing images and mixed direction
// on their existing rendering path.
fn beside_picture_run(blocks: &[Block], index: usize) -> Option<&[Block]> {
    let tail = blocks.get(index..)?;
    let first = tail.first()?;
    if first.beside || !tail.get(1).is_some_and(|next| next.beside) {
        return None;
    }
    let end = tail[1..].iter().position(|b| !b.beside).map_or(tail.len(), |i| i+1);
    let run = &tail[..end];
    let mut picture = false;
    for (i, b) in run.iter().enumerate() {
        if b.align != first.align || b.rtl != first.rtl || b.quote != 0 || b.in_item
            || b.inset != first.inset || b.line_height != first.line_height
            || (i != 0 && (b.space != 0 || b.gap != 0))
        {
            return None;
        }
        match &b.kind {
            BlockKind::Paragraph => (),
            BlockKind::Image { data: Some(_), width, height, .. }
                if !matches!(width, Some(0..=1)) && !matches!(height, Some(0..=1)) => picture = true,
            _ => return None,
        }
    }
    picture.then_some(run)
}

fn write_beside_picture_run(
    html: &mut String,
    run: &[Block],
    paper: Option<Rgb>,
    remaining: &mut usize,
) -> Option<()> {
    let first = run.first()?;
    let direction = if first.rtl { " dir=\"rtl\"" } else { "" };
    let margin = if first.gap > 0 { first.gap.min(36) } else { (first.space.min(3)*10).max(2) };
    write!(html, "<p{direction} align=\"{}\" style=\"margin-top:{margin}px;margin-bottom:0;margin-left:{}px;margin-right:{}px;white-space:pre-wrap;overflow-wrap:anywhere;",
        align_name(first.align),first.inset[0].min(64),first.inset[1].min(64)).ok()?;
    match first.line_height {
        Some(LineHeight::Scale(n)) => write!(html, "line-height:{}%;", n.clamp(100,250)).ok()?,
        Some(LineHeight::Px(n)) => write!(html, "line-height:{}px;", n.clamp(10,64)).ok()?,
        None => (),
    }
    html.push_str("\">");
    for (i, block) in run.iter().enumerate() {
        // First block's budget was charged by append_paper already.
        if i != 0 {
            *remaining = remaining.checked_sub(1 + block.spans.len())?;
            // The model trims whitespace at picture boundaries; its text
            // projection uses a space for beside rather than a line break.
            html.push(' ');
        }
        if !write_picture(html, block, false)? {
            let image_link = match &block.kind {
                BlockKind::Image { link, .. } => link.as_deref(),
                _ => None,
            };
            write_inline_spans(html, &block.spans, image_link, false, paper)?;
        }
        if html.len() > MAX_HTML { return None; }
    }
    html.push_str("</p>");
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
    append_paper(html, blocks, remaining, None)
}
fn append_paper(
    html: &mut String,
    blocks: &[Block],
    remaining: &mut usize,
    paper: Option<Rgb>,
) -> Option<()> {
    let mut inline_open = false;
    let mut skip_until = 0;
    for (index, block) in blocks.iter().enumerate() {
        if index < skip_until { continue; }
        if html.len() > MAX_HTML {
            return None;
        }
        *remaining = remaining.checked_sub(1 + block.spans.len())?;
        let button = cta(block);
        if inline_open
            && button
                .as_ref()
                .is_none_or(|v| !v.table.inline || !block.beside)
        {
            html.push_str("</div>");
            inline_open = false;
        }
        if let Some(run) = beside_picture_run(blocks,index) {
            write_beside_picture_run(html,run,paper,remaining)?;
            skip_until = index + run.len();
            continue;
        }
        if let Some(button) = button {
            if !inline_open {
                write!(
                    html,
                    "<div style=\"text-align:{};margin-top:4px;margin-bottom:4px\">",
                    align_name(block.align)
                )
                .ok()?;
            } else if button.table.spaced {
                html.push(' ');
            }
            write_cta(html, &button, remaining, paper)?;
            if button.table.inline {
                inline_open = true;
            } else {
                html.push_str("</div>");
            }
            continue;
        }
        if let BlockKind::Table(table) = &block.kind {
            let cells = table.rows.iter().flat_map(|row| &row.cells);
            // A newsletter layout can stack on a phone-sized pane. Preserve row and
            // column relationships for data such as invoices and reservations.
            if table.layout
                || table.columns > 16
                || table.rows.len() > 256
                || cells.clone().any(|cell| cell.rowspan > 256)
            {
                // Layout tables still stack responsively; only safe typed
                // presentation survives on bounded wrappers (not raw geometry).
                let table_paper = table.background.or(paper);
                let simple = table.layout
                    && (2..=3).contains(&table.columns)
                    && table.rows.len() <= 32
                    && table.rows.iter().all(|r| {
                        r.cells.len() == usize::from(table.columns)
                            && r.cells
                                .iter()
                                .all(|c| c.colspan == 1 && c.rowspan == 1 && !c.held && !c.spacer)
                    });
                let framed_column = table.layout && table.columns == 1 && styled_table(table);
                let wrap = styled_table(table) || simple;
                if wrap {
                    html.push_str("<div style=\"box-sizing:border-box;max-width:100%;");
                    if table.inline && !simple {
                        html.push_str("display:inline-block;vertical-align:middle;");
                    }
                    // A framed single-column card has a real, bounded width;
                    // its placement must not change the alignment of child text.
                    if !table.inline && (simple || framed_column) && table.width.is_some() {
                        css_frame_placement(html, block.align);
                    }
                    table_css(html, table, paper, simple || table.inline || framed_column)?;
                    html.push_str("\">");
                }
                for row in &table.rows {
                    let gap = table.spacing.unwrap_or(6).min(16);
                    let relative_gap = if simple { relative_row_gap(&row.cells, gap) } else { None };
                    if simple {
                        // CSS flex is only a layout hint: the same ordered
                        // child blocks read as a stack in narrower or less
                        // capable native HTML renderers.
                        write!(html,"<div style=\"display:flex;flex-wrap:wrap;gap:{}px;align-items:stretch\">",gap).ok()?;
                    }
                    for cell in row.cells.iter().filter(|cell| !cell.held) {
                        *remaining = remaining.checked_sub(1)?;
                        if table.layout && block.quote == 0 && !block.in_item {
                            if let Some((button, url)) = layout_cell_cta(cell) {
                                write_layout_cell_cta(html, cell, button, url, simple, relative_gap, remaining, table_paper)?;
                                continue;
                            }
                        }
                        let wrap = styled_cell(cell) || simple;
                        let vertical = simple_cell_vertical_alignment(cell, simple);
                        if wrap {
                            html.push_str("<div style=\"box-sizing:border-box;max-width:100%;");
                            if let Some(alignment) = vertical { vertical_content_style(html, alignment)?; }
                            if simple {
                                css_simple_cell_flex(html, cell.width, relative_gap)?;
                                html.push_str("min-width:0;");
                            }
                            cell_css(html, cell, table_paper, false, 0)?;
                            html.push_str("\">");
                        }
                        if vertical.is_some() { push_html(html, "<div style=\"min-width:0;max-width:100%;\">")?; }
                        append_paper(
                            html,
                            &cell.blocks,
                            remaining,
                            cell.background.or(table_paper),
                        )?;
                        if vertical.is_some() { push_html(html, "</div>")?; }
                        if wrap {
                            html.push_str("</div>");
                        }
                    }
                    if simple {
                        html.push_str("</div>");
                    }
                }
                if wrap {
                    html.push_str("</div>");
                }
                continue;
            }
            let geometry = grid(table);
            *remaining = remaining.checked_sub(geometry.rows.checked_mul(geometry.columns)?)?;
            let border = u8::from(table.border || table.outline);
            write!(
                html,
                "<table cellspacing=\"0\" cellpadding=\"4\" border=\"{border}\""
            )
            .ok()?;
            if block.align != Align::Left {
                // Qt's native rich text recognizes table alignment; browsers
                // use the auto margins without floating subsequent text.
                write!(html, " align=\"{}\"", align_name(block.align)).ok()?;
            }
            html.push_str(" style=\"box-sizing:border-box;max-width:100%;");
            if block.align != Align::Left {
                html.push_str("float:none;");
                css_frame_placement(html, block.align);
            }
            table_css(html, table, paper, true)?;
            if let Some(spacing) = table.spacing.filter(|n| *n > 0) {
                write!(
                    html,
                    "border-collapse:separate;border-spacing:{}px;",
                    spacing.min(16)
                )
                .ok()?;
            }
            html.push_str("\">");
            let table_paper = table.background.or(paper);
            let mut placed = geometry.places.iter().zip(cells).peekable();
            for row in 0..geometry.rows {
                html.push_str("<tr>");
                while let Some((place, cell)) = placed.next_if(|(place, _)| place.row == row) {
                    let tag = if cell.header { "th" } else { "td" };
                    write!(
                        html,
                        "<{tag} rowspan=\"{}\" colspan=\"{}\"",
                        place.rows, place.cols
                    )
                    .ok()?;
                    if cell.held {
                        html.push_str(" style=\"visibility:hidden\"");
                    } else if styled_cell(cell)
                        || cell.header && table_paper.is_some()
                        || table.columns <= 4 && cell.width.is_some()
                    {
                        html.push_str(" style=\"");
                        if cell.header && cell.background.is_none() && table_paper.is_some() {
                            html.push_str("background-color:transparent;");
                        }
                        cell_css(html, cell, table_paper, table.columns <= 4, 4)?;
                        html.push('"');
                    }
                    html.push('>');
                    if !cell.held {
                        append_paper(
                            html,
                            &cell.blocks,
                            remaining,
                            cell.background.or(table_paper),
                        )?;
                    }
                    write!(html, "</{tag}>").ok()?;
                }
                html.push_str("</tr>");
            }
            html.push_str("</table>");
            continue;
        }
        if matches!(&block.kind, BlockKind::Rule) {
            if block.line.is_set() {
                html.push_str("<hr style=\"border:0;");
                css_lines(
                    html,
                    [
                        block.line,
                        Line::default(),
                        Line::default(),
                        Line::default(),
                    ],
                    Sides::default(),
                    false,
                    paper,
                )?;
                html.push_str("\">");
            } else {
                html.push_str("<hr>");
            }
            continue;
        }
        if matches!(&block.kind, BlockKind::Image { .. }) {
            let aligned_line = block.align != Align::Left
                && !block.beside
                && !blocks.get(index + 1).is_some_and(|next| next.beside);
            if write_picture(html, block, aligned_line)? {
                continue;
            }
        }
        if block.spans.is_empty() {
            continue;
        }
        let tag = match &block.kind {
            BlockKind::Heading(1) => "h2",
            BlockKind::Heading(2) => "h3",
            BlockKind::Heading(3) => "h4",
            BlockKind::Heading(4) => "h5",
            BlockKind::Heading(_) => "h6",
            BlockKind::Preformatted => "pre",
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
        let left =
            u16::from(block.inset[0].min(64)) + if block.rtl { 0 } else { u16::from(indent) };
        let right =
            u16::from(block.inset[1].min(64)) + if block.rtl { u16::from(indent) } else { 0 };
        let role = if matches!(&block.kind, BlockKind::ListItem { .. }) {
            " role=\"listitem\""
        } else {
            ""
        };
        if block.quote > 0 {
            write!(
                html,
                "<blockquote style=\"margin:0;padding:0;border-{side}:1px solid currentColor\">"
            )
            .ok()?;
        }
        write!(html, "<{tag}{direction}{role} align=\"{align}\" style=\"margin-top:{margin}px;margin-bottom:0;margin-left:{left}px;margin-right:{right}px;white-space:pre-wrap;overflow-wrap:anywhere;").ok()?;
        match block.line_height {
            Some(LineHeight::Scale(n)) => {
                write!(html, "line-height:{}%;", n.clamp(100, 250)).ok()?
            }
            Some(LineHeight::Px(n)) => write!(html, "line-height:{}px;", n.clamp(10, 64)).ok()?,
            None => (),
        }
        html.push_str("\">");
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
        let image_link = match &block.kind {
            BlockKind::Image { link, .. } => link.as_deref(),
            _ => None,
        };
        write_inline_spans(html, &block.spans, image_link,
            matches!(&block.kind, BlockKind::Preformatted), paper)?;
        write!(html, "</{tag}>").ok()?;
        if block.quote > 0 {
            html.push_str("</blockquote>");
        }
    }
    if inline_open {
        html.push_str("</div>");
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
    fn plain_authored_link_runs_group_without_merging_distinct_owners() {
        let raw = concat!(
            "Subject: Action\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<p><a href='https://example.invalid/go'>Open <b>now</b></a>",
            "<a href='https://example.invalid/go'><i>Separate</i></a>",
            "<a href='javascript:alert(1)'>Inert</a></p>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let paragraph = letter.blocks.iter().find(|b| b.spans.iter().any(|s| s.text.contains("Open"))).unwrap();
        let links: Vec<_> = paragraph.spans.iter().filter_map(|s| s.link.as_ref()).collect();
        assert_eq!(links.len(), 3);
        assert!(Arc::ptr_eq(links[0], links[1]) && !Arc::ptr_eq(links[1], links[2]));
        let html = rich_body(&letter).unwrap();
        assert_eq!(html.matches("href=\"https://example.invalid/go\"").count(), 2);
        assert!(html.contains("Open <b>now</b></a>") && html.contains("<i>Separate</i></a>"));
        assert!(html.contains("Inert") && !html.contains("javascript:") && !html.contains("<form") && !html.contains("<button"));
    }

    #[test]
    fn grouped_inline_runs_keep_link_contrast_escape_and_bare_boundary() {
        let owner: Arc<str> = Arc::from("https://example.invalid/go?a=1&b=2");
        let mut a = Span::linked("A<&", owner.clone());
        let mut b = Span::linked("B", owner.clone());
        b.bold = true;
        a.color = Some(Rgb(0, 0, 0));
        let mut html = String::new();
        write_inline_spans(&mut html, &[a.clone(), b.clone()], None, false, Some(Rgb(0, 0, 0))).unwrap();
        assert_eq!(html.matches("<a ").count(), 1);
        assert!(html.contains("a=1&amp;b=2") && html.contains("A&lt;&amp;") && html.contains("<b>B</b>"));
        assert_eq!(html.matches("color:#ffffff;").count(), 2);
        b.bare = true;
        html.clear();
        write_inline_spans(&mut html, &[a,b], None, false, None).unwrap();
        assert_eq!(html.matches("<a ").count(), 2);
    }

    #[test]
    fn transactional_cta_retains_one_safe_clickable_box_and_visible_text() {
        let raw = concat!(
            "Subject: Parcel ready\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<p>Track your parcel</p><a href='https://example.org/go' ",
            "style='display:block;background:#0041d9;color:#ffffff;text-align:center;",
            "padding:10px 0;border-radius:8px;text-decoration:none'>Explore <b>now</b></a>",
            "<p>Delivery details below</p>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert_eq!(html.matches("href=\"https://example.org/go\"").count(), 1);
        for marker in [
            "display:inline-block",
            "background-color:#0041d9",
            "color:#ffffff",
            "width:100%",
            "padding:10px 0px 10px 0px",
            "border-radius:8px",
            "text-align:center",
            "Explore",
            "now",
            "Delivery details below",
        ] {
            assert!(html.contains(marker), "{marker}: {html}");
        }
        assert!(!html.contains("<button") && !html.contains("<form"));
    }

    #[test]
    fn multi_child_cta_owns_local_picture_and_label_without_nested_links() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        use mailcraft_html::Row;
        let url = "https://example.org/report";
        let owner: Arc<str> = Arc::from(url);
        let png = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        let mut icon = Block::new(
            BlockKind::Image {
                src: "cid:report".into(),
                width: Some(24),
                height: Some(24),
                link: Some(owner.clone()),
                data: Some(mailcraft_html::Picture(std::sync::Arc::new(png))),
            },
            vec![Span::plain("Report icon")],
        );
        icon.beside = true;
        let cell = Cell {
            background: Some(Rgb(0, 65, 217)),
            padding: Some(Insets { top: 8, right: 12, bottom: 8, left: 12 }),
            blocks: vec![
                Block::new(BlockKind::Paragraph, vec![Span::linked("Open", owner.clone())]),
                icon,
                Block::new(BlockKind::Paragraph, vec![Span::linked("report", owner.clone())]),
            ],
            ..Cell::default()
        };
        let table = |row: Vec<Cell>| Table {
            layout: true,
            columns: row.len() as u16,
            rows: vec![Row { cells: row }],
            ..Table::default()
        };
        let block = Block::new(BlockKind::Table(table(vec![cell.clone()])), vec![]);
        assert!(cta(&block).is_some());
        let (text, runs) = cta_content_cost(&cell).unwrap();
        assert_eq!((text, runs), (21, 6));
        let mut html = String::new();
        let mut budget = runs;
        assert!(append(&mut html, &[block.clone()], &mut budget).is_none());
        html.clear();
        budget = runs + 1;
        append(&mut html, &[block], &mut budget).unwrap();
        assert_eq!(budget, 0);
        assert_eq!(html.matches("<a ").count(), 1);
        assert_eq!(html.matches("</a>").count(), 1);
        for marker in [
            "href=\"https://example.org/report\"",
            "background-color:#0041d9;",
            "padding:8px 12px 8px 12px;",
            "Open <img src=\"data:image/png;base64,",
            "alt=\"Report icon\"",
            "<br>report</a>",
        ] {
            assert!(html.contains(marker), "{marker}: {html}");
        }
        assert!(!html.contains("cid:report"));

        // A damaged CID icon must not swallow the label, create a second
        // link or prevent later content from rendering inside the button.
        let mut broken = cell.clone();
        if let BlockKind::Image { data, .. } = &mut broken.blocks[1].kind {
            *data = Some(mailcraft_html::Picture(Arc::new(b"\x89PNG\r\n\x1a\n".to_vec())));
        }
        let mut fallback = String::new();
        let mut budget = MAX_RUNS;
        append(&mut fallback, &[Block::new(BlockKind::Table(table(vec![broken])), vec![])],
            &mut budget).unwrap();
        assert!(fallback.contains("Open Report icon<br>report</a>"));
        assert!(!fallback.contains("<img") && !fallback.contains("cid:"));
        assert_eq!(fallback.matches("<a ").count(), 1);

        // The same admission and single-anchor content path is used when
        // two presentation cells hold different actions.
        let second_url = "https://example.org/other";
        let second = Cell {
            background: Some(Rgb(245, 245, 245)),
            blocks: vec![Block::new(BlockKind::Paragraph, vec![Span::linked("Other", second_url)])],
            ..Cell::default()
        };
        html.clear();
        budget = MAX_RUNS;
        append(&mut html, &[Block::new(BlockKind::Table(table(vec![cell.clone(), second])), vec![])], &mut budget).unwrap();
        assert_eq!(html.matches("<a ").count(), 2);
        assert_eq!(html.matches("</a>").count(), 2);
        assert_eq!(html.matches(url).count(), 1);
        assert_eq!(html.matches(second_url).count(), 1);
        assert!(html.contains("display:flex;flex-wrap:wrap"));

        // A picture or a later text run must not borrow the other
        // destination just because the cell looks like a button.
        let mut mixed = cell.clone();
        if let BlockKind::Image { link, .. } = &mut mixed.blocks[1].kind {
            *link = Some(second_url.into());
        }
        assert!(linked_cta_cell(&mixed).is_none());
        mixed = cell.clone();
        mixed.blocks[1].spans[0].link = Some(second_url.into());
        assert!(linked_cta_cell(&mixed).is_none());
        mixed = cell.clone();
        mixed.blocks[2].spans[0].link = None;
        assert!(linked_cta_cell(&mixed).is_none());
        mixed = cell.clone();
        mixed.blocks[2].spans[0].link = Some("javascript:alert(1)".into());
        assert!(linked_cta_cell(&mixed).is_none());
        mixed = cell.clone();
        mixed.blocks[2].quote = 1;
        assert!(linked_cta_cell(&mixed).is_none());
        if let BlockKind::Image { width, .. } = &mut mixed.blocks[1].kind {
            *width = Some(1);
        }
        mixed.blocks[2].quote = 0;
        assert!(linked_cta_cell(&mixed).is_none());
        assert!(linked_cta_cell(&Cell { held: true, ..cell.clone() }).is_none());
        assert!(linked_cta_cell(&Cell { rowspan: 2, ..cell.clone() }).is_none());
        assert!(linked_cta_cell(&Cell { colspan: 2, ..cell.clone() }).is_none());
        let mut quoted = Block::new(BlockKind::Table(table(vec![cell])), vec![]);
        quoted.quote = 1;
        assert!(cta(&quoted).is_none());
    }

    #[test]
    fn reader_parses_picture_label_action_and_keeps_remote_source_inert() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let raw = concat!(
            "Subject: Your report\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<a href='https://example.org/report' style='display:block;background:#0041d9;color:#fff;",
            "padding:10px 12px;border-radius:6px'>Open <img src='https://assets.example.org/icon.png'",
            " width='24' height='24' alt='Icon'> report</a>",
            "<table border='1'><tr><th>Item</th><th>State</th></tr>",
            "<tr><td>Report</td><td>Ready</td></tr></table>",
            "<script>alert(1)</script><a href='javascript:alert(2)'>unsafe label</a>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let action = letter.blocks.iter().find_map(cta).expect("MailCraft retains the styled linked box");
        assert!(action.cell.blocks.len() > 1, "fixture must exercise the multi-child action path");
        let html = rich_body(&letter).unwrap();
        assert_eq!(html.matches("href=\"https://example.org/report\"").count(), 1);
        let anchor = html.split_once("<a href=\"https://example.org/report\"").unwrap().1
            .split_once("</a>").unwrap().0;
        assert!(anchor.contains("Open") && anchor.contains("report") && anchor.contains("Icon"));
        assert!(anchor.contains("background-color:#0041d9;") && anchor.contains("padding:10px 12px 10px 12px;"));
        assert!(!anchor.contains("<a ") && !html.contains("assets.example.org") && !html.contains("<img src="));
        assert!(!html.contains("javascript:") && !html.contains("<script"));
        assert!(html.contains("<table ") && html.contains("<th ") && html.contains("Ready"));
        let marker = anchor.split_once("<!--bm-image:").unwrap().1.split_once("-->").unwrap().0;
        let (_, presentation) = marker.split_once(':').unwrap();
        let fields: serde_json::Value = serde_json::from_slice(&STANDARD.decode(presentation).unwrap()).unwrap();
        assert!(fields[1].is_null(), "consented replacement must not add a nested anchor");
        assert_eq!(fields[2], "Icon");
    }

    #[test]
    fn remote_image_only_action_has_visible_passive_link_before_consent() {
        let raw = concat!(
            "Subject: Image action\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<p><a href='https://example.org/action'><img src='https://assets.example.org/button.png' alt='Open &amp; review' width='120'></a></p>",
            "<p><a href='javascript:alert(1)'><img src='https://assets.example.org/other.png' alt='Unsafe target' width='120'></a></p>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("<!--bm-link-fallback-->"));
        assert!(html.contains("<a href=\"https://example.org/action\">Open &amp; review</a>"));
        assert_eq!(html.matches("href=\"https://example.org/action\"").count(),1);
        assert_eq!(html.matches("<!--bm-link-fallback-->").count(),1);
        assert!(!html.contains("assets.example.org") && !html.contains("<img src=") && !html.contains("javascript:"));
        assert!(!html.contains("Unsafe target"),"unqualified picture must not be promoted with the link");
    }

    #[test]
    fn image_only_linked_action_gate_is_same_in_responsive_look() {
        let valid="<a class='action' href='https://example.org/go'><img src='https://assets.example.org/button.png' width='120' alt='Open invoice'></a>";
        let unlinked="<img src='https://assets.example.org/other.png' width='120' alt='Unlinked'>";
        let unsafe_action="<a href='javascript:alert(1)'><img src='https://assets.example.org/other2.png' width='120' alt='Unsafe'></a>";
        let tiny="<a href='https://example.org/tiny'><img src='https://assets.example.org/tiny.png' width='2' alt='Tracking'></a>";
        let blank="<a href='https://example.org/blank'><img src='https://assets.example.org/blank.png' width='120' alt='   '></a>";
        let hidden=format!("<div style='display:none'>{valid}</div>");
        let long=format!("<a href='https://example.org/long'><img src='https://assets.example.org/long.png' width='120' alt='{}'></a>","x".repeat(257));
        let combined=format!("{valid}{unlinked}{unsafe_action}{tiny}{blank}");
        let raw=|html:&str|format!("Subject: Action\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<style>@media (max-width:400px) {{ .action {{ color:#0041d9; }} }}</style>{html}");
        let raw_combined=raw(&combined);
        let initial=mail_backend::mail_file::read(raw_combined.as_bytes()).unwrap();
        let mut media=mail_backend::mail_file::ResponsiveMedia::default();
        let (look,letter)=media.project(raw_combined.as_bytes(),320,true,"").unwrap();
        assert_ne!(look,"default","fixture must exercise alternate blocks_for_env");
        for letter in [initial,letter.unwrap()] {
            let html=rich_body(&letter).unwrap();
            assert_eq!(html.matches("<!--bm-link-fallback-->").count(),1);
            assert_eq!(html.matches("href=\"https://example.org/go\"").count(),1);
            assert!(html.contains(">Open invoice</a>"));
            assert!(!html.contains("assets.example.org")&&!html.contains("<img src="));
            for refused in ["Unlinked","Unsafe","Tracking","https://example.org/blank"] {
                assert!(!html.contains(refused),"{refused}");
            }
        }
        for bad in [unlinked,unsafe_action,tiny,blank,hidden.as_str(),long.as_str()] {
            let raw_bad=raw(bad);
            let initial=mail_backend::mail_file::read(raw_bad.as_bytes()).unwrap();
            assert!(rich_body(&initial).is_none(),"default {bad}");
            let mut media=mail_backend::mail_file::ResponsiveMedia::default();
            let (look,letter)=media.project(raw_bad.as_bytes(),320,true,"").unwrap();
            assert_ne!(look,"default");
            assert!(rich_body(&letter.unwrap()).is_none(),"responsive {bad}");
        }
    }

    #[test]
    fn explicitly_sized_label_less_image_action_is_visible_before_consent() {
        let picture = "<a href='https://example.invalid/open' aria-label='Sender label'><img src='https://example.invalid/button.png' width='120' height='40'></a>";
        let raw = |body: &str| format!("Subject: Action\r\nContent-Type: text/html; charset=utf-8\r\n\r\n{body}");
        // A message containing only the image still has a meaningful safe action.
        // Aria-label is not available in the typed representation: the neutral
        // action is explicitly ours, never presented as the sender's wording.
        for body in [picture.to_string(), format!("<p>Before</p>{picture}<p>After</p>")] {
            let letter = mail_backend::mail_file::read(raw(&body).as_bytes()).unwrap();
            let html = rich_body(&letter).unwrap();
            assert_eq!(html.matches("href=\"https://example.invalid/open\"").count(),1);
            assert_eq!(html.matches(">Open linked image</a>").count(),1);
            assert_eq!(html.matches("<!--bm-link-fallback-->").count(),1);
            assert!(!html.contains("Sender label") && !html.contains("<img src="));
        }
        // Refuse hidden, tracking-dimension, unknown-size, unlinked and unsafe
        // actions, even if other visible text would keep the HTML reader alive.
        let hidden = format!("<div style='display:none'>{picture}</div>");
        let cases = [hidden, picture.replace("width='120'", "width='2'"),
            picture.replace("height='40'", "height='2'"), picture.replace(" height='40'", ""),
            picture.replace("https://example.invalid/open", "javascript:alert(1)"),
            "<img src='https://example.invalid/button.png' width='120' height='40'>".to_string()];
        for refused in cases {
            let letter=mail_backend::mail_file::read(raw(&format!("<p>Before</p>{refused}<p>After</p>")).as_bytes()).unwrap();
            let html=rich_body(&letter).unwrap();
            assert!(!html.contains("Open linked image") && !html.contains("<!--bm-link-fallback-->"));
        }
        let real = picture.replace("height='40'", "height='40' alt='Real alt'");
        let letter=mail_backend::mail_file::read(raw(&real).as_bytes()).unwrap();
        let html=rich_body(&letter).unwrap();
        assert!(html.contains(">Real alt</a>") && !html.contains("Open linked image"));
    }

    #[test]
    fn neutral_image_action_retires_only_after_exact_cached_raster() {
        use base64::{engine::general_purpose::STANDARD, Engine};
        use sha2::{Digest, Sha256};
        use serde_json::json;
        let source="https://example.invalid/button.png";
        let raw=format!("Subject: Action\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Before</p><a href='https://example.invalid/open'><img src='{source}' width='120' height='40'></a><p>After</p>");
        let letter=mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html=rich_body(&letter).unwrap();
        let dir=std::env::temp_dir().join(format!("bm-neutral-linked-{}",std::process::id()));
        std::fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup { fn drop(&mut self) { let _=std::fs::remove_dir_all(&self.0); } }
        let _cleanup=Cleanup(dir.clone());
        let request=json!({"path":dir,"id":html,"enabled":false});
        let missing=crate::images::load(&request).unwrap();
        assert_eq!(missing["missing"],true);
        assert!(missing["html"].as_str().unwrap().contains(">Open linked image</a>"));
        let path=dir.join(format!("{:x}.img",Sha256::digest(STANDARD.encode(source))));
        let png=STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        crate::cache::write(&path,&png).unwrap();
        let loaded=crate::images::load(&request).unwrap();
        let actual=loaded["html"].as_str().unwrap();
        assert_eq!(loaded["missing"],false);
        assert_eq!(actual.matches("href=\"https://example.invalid/open\"").count(),1);
        assert!(actual.contains("alt=\"Open linked image\"") && actual.contains("<img src=\"data:image/png;base64,"));
        assert!(!actual.contains(">Open linked image</a>") && !actual.contains("bm-link-fallback"));
        assert!(actual.contains("Before") && actual.contains("After"));
    }

    #[test]
    fn single_cell_cta_preserves_typed_direction_and_line_height() {
        use mailcraft_html::Row;
        let owner: Arc<str> = Arc::from("https://example.org/action");
        for (rtl, height, expected) in [
            (true, Some(LineHeight::Scale(135)), Some("line-height:135%;")),
            (true, Some(LineHeight::Px(24)), Some("line-height:24px;")),
            (false, None, None),
            (false, Some(LineHeight::Scale(900)), Some("line-height:250%;")),
            (false, Some(LineHeight::Px(200)), Some("line-height:64px;")),
        ] {
            let mut emphasis = Span::linked(" 42", owner.clone());
            emphasis.bold = true;
            let mut linked = Block::new(BlockKind::Paragraph, vec![
                Span::linked(if rtl { "מוצר" } else { "Product" }, owner.clone()), emphasis,
            ]);
            linked.rtl = rtl;
            linked.align = if rtl { Align::Right } else { Align::Left };
            linked.line_height = height;
            let table = Table {
                layout: true,
                columns: 1,
                rows: vec![Row { cells: vec![Cell {
                    background: Some(Rgb(0, 65, 217)),
                    padding: Some(Insets { top: 10, right: 12, bottom: 10, left: 12 }),
                    blocks: vec![linked],
                    ..Cell::default()
                }] }],
                ..Table::default()
            };
            let block = Block::new(BlockKind::Table(table), vec![]);
            assert!(cta(&block).is_some(), "fixture must take the single-cell action path");
            let mut html = String::new();
            let mut remaining = MAX_RUNS;
            append(&mut html, &[block], &mut remaining).unwrap();
            let anchor = html.split_once("<a href=\"https://example.org/action\"").unwrap().1;
            let (head, text) = anchor.split_once('>').unwrap();
            assert_eq!(head.contains(" dir=\"rtl\""), rtl);
            assert!(head.contains(if rtl { "text-align:right;" } else { "text-align:left;" }));
            match expected {
                Some(value) => assert!(head.contains(value), "{value}: {head}"),
                None => assert!(!head.contains("line-height:")),
            }
            assert!(head.contains("background-color:#0041d9;") && head.contains("padding:10px 12px 10px 12px;"));
            assert!(text.contains("<b> 42</b>"));
            assert_eq!(html.matches("<a ").count(), 1);
            assert!(!html.contains("<button") && !html.contains("<form"));
        }
    }

    #[test]
    fn adjacent_presentation_table_buttons_keep_whole_distinct_clickable_surfaces() {
        // Same shape as MailCraft's actual filled/outlined two-cell CTA contract.
        let raw = concat!(
            "Subject: Choose\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<table><tr><td bgcolor='#1a73e8'><a href='https://example.org/y' style='color:#fff'>Yes</a></td><td width=8>&nbsp;</td>",
            "<td style='border:1px solid #ccc'><a href='https://example.org/n'>No</a></td></tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let table = letter.blocks.iter().find_map(|block| match &block.kind {
            BlockKind::Table(t) if t.layout && t.columns == 2 => Some(t),
            _ => None,
        }).expect("MailCraft retains the two action cells in one layout table");
        assert!(table.rows[0].cells.iter().all(|c| layout_cell_cta(c).is_some()));
        let html = rich_body(&letter).unwrap();
        let yes = html.split_once("<a href=\"https://example.org/y\"").unwrap().1.split_once("</a>").unwrap().0;
        let no = html.split_once("<a href=\"https://example.org/n\"").unwrap().1.split_once("</a>").unwrap().0;
        assert_eq!(html.matches("href=\"https://example.org/y\"").count(), 1);
        assert_eq!(html.matches("href=\"https://example.org/n\"").count(), 1);
        assert!(yes.contains("display:block") && yes.contains("flex:1 1 160px;") && yes.contains("background-color:#1a73e8"));
        assert!(yes.contains("Yes") && !yes.contains("<a "));
        assert!(no.contains("display:block") && no.contains("border-top:1px solid") && no.contains("No"));
        assert!(html.contains("display:flex;flex-wrap:wrap") && !html.contains("<button") && !html.contains("<form"));
    }

    #[test]
    fn simple_presentation_rows_retain_pixel_widths_in_cells_and_passive_actions() {
        use mailcraft_html::Row;
        let raw = concat!(
            "Subject: Layout\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<table role='presentation' width='400' cellspacing='6'><tr>",
            "<td width='185' style='padding:4px'>First column</td>",
            "<td width='99' bgcolor='#1a73e8'><a href='https://example.org/next'>Next</a></td>",
            "</tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let row = letter.blocks.iter().find_map(|block| match &block.kind {
            BlockKind::Table(t) if t.layout && t.columns == 2 => t.rows.first(),
            _ => None,
        }).expect("the parser retains the presentation row");
        assert_eq!(row.cells[0].width, Some(Length::Px(185)));
        assert_eq!(row.cells[1].width, Some(Length::Px(99)));
        assert!(layout_cell_cta(&row.cells[1]).is_some());
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("display:flex;flex-wrap:wrap;gap:6px"));
        assert!(html.contains("max-width:100%;flex:0 1 185px;min-width:0;"));
        let action = html.split_once("<a href=\"https://example.org/next\"").unwrap().1
            .split_once("</a>").unwrap().0;
        assert!(action.contains("max-width:100%;min-width:0;"));
        assert!(action.contains("flex:0 1 99px;"));
        assert!(action.contains("Next"));
        assert_eq!(html.matches("href=\"https://example.org/next\"").count(), 1);
        assert!(!html.contains("<button") && !html.contains("<form"));
        assert!(!html.contains("flex:1 1 160px;"));
        assert!(html.find("First column").unwrap() < html.find("Next").unwrap());

        // The same typed row restricts geometry without relying on parsing
        // heuristics. A hostile oversized width is no larger than the other
        // reader width cap; an explicit relative width keeps the old behavior.
        let paragraph = |name: &str| Block::new(BlockKind::Paragraph, vec![Span::plain(name)]);
        let make = |width| Cell {
            width,
            blocks: vec![paragraph("ordinary")],
            ..Cell::default()
        };
        let action = Cell {
            width: Some(Length::Px(u16::MAX)),
            background: Some(Rgb(10, 30, 80)),
            blocks: vec![Block::new(BlockKind::Paragraph, vec![
                Span::linked("Action", "https://example.org/action"),
            ])],
            ..Cell::default()
        };
        let table = Table {
            layout: true,
            columns: 3,
            rows: vec![Row { cells: vec![make(None), make(Some(Length::Percent(30))), action] }],
            ..Table::default()
        };
        let mut typed = String::new();
        let mut remaining = MAX_RUNS;
        append(&mut typed, &[Block::new(BlockKind::Table(table), vec![])], &mut remaining).unwrap();
        assert_eq!(typed.matches("flex:1 1 160px;").count(), 2);
        assert!(typed.contains("flex:0 1 640px;"));
        assert!(!typed.contains("65535px") && !typed.contains("width:30%"));
        assert_eq!(typed.matches("href=\"https://example.org/action\"").count(), 1);
    }

    #[test]
    fn simple_presentation_row_relative_widths_keep_actions_and_gap_budget() {
        let raw = concat!(
            "Subject: Layout\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<table role='presentation' cellspacing='6'><tr>",
            "<td width='25%' style='padding:4px;border:1px solid #999'>First column</td>",
            "<td width='75%' style='padding:8px;background:#1a73e8'>",
            "<a href='https://example.invalid/next'>Next</a></td></tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let row = letter.blocks.iter().find_map(|block| match &block.kind {
            BlockKind::Table(t) if t.layout && t.columns == 2 => t.rows.first(),
            _ => None,
        }).expect("parser retains the simple relative presentation row");
        assert_eq!(row.cells[0].width, Some(Length::Percent(25)));
        assert_eq!(row.cells[1].width, Some(Length::Percent(75)));
        assert!(layout_cell_cta(&row.cells[1]).is_some());
        let html = rich_body(&letter).unwrap();
        // Synthetic, reconstructed output also feeds the independent engine
        // geometry test under --nocapture. No message markup is passed through.
        println!("BM_RELATIVE_TWO={html}");
        assert!(html.contains("gap:6px"));
        assert!(html.contains("flex:25 1 max(160px,calc(25% - 1.50px));"));
        let action = html.split_once("<a href=\"https://example.invalid/next\"").unwrap().1
            .split_once("</a>").unwrap().0;
        assert!(action.contains("flex:75 1 max(160px,calc(75% - 4.50px));"));
        assert!(action.contains("Next") && !action.contains("<a "));
        assert_eq!(html.matches("href=\"https://example.invalid/next\"").count(), 1);
        assert!(!html.contains("<button") && !html.contains("<form"));
    }

    #[test]
    fn simple_presentation_relative_rows_only_admit_complete_widths() {
        use mailcraft_html::Row;
        let make = |width| Cell {
            width,
            padding: Some(Insets { top: 4, right: 6, bottom: 4, left: 6 }),
            blocks: vec![Block::new(BlockKind::Paragraph, vec![Span::plain("column")])],
            ..Cell::default()
        };
        let render = |a,b,c| {
            let table = Table {
                layout: true, columns: 3, spacing: Some(16),
                rows: vec![Row { cells: vec![make(a), make(b), make(c)] }],
                ..Table::default()
            };
            let mut html = String::new();
            let mut remaining = MAX_RUNS;
            append(&mut html, &[Block::new(BlockKind::Table(table), vec![])], &mut remaining).unwrap();
            html
        };
        let pct = |n| Some(Length::Percent(n));
        let html = render(pct(33), pct(33), pct(34));
        println!("BM_RELATIVE_THREE={html}");
        assert_eq!(html.matches("flex:33 1 max(160px,calc(33% - 10.56px));").count(), 2);
        assert!(html.contains("flex:34 1 max(160px,calc(34% - 10.88px));"));
        for widths in [(pct(33),pct(33),pct(33)), (pct(40),pct(40),pct(40)),
                       (pct(0),pct(50),pct(50)), (pct(101),pct(1),pct(1)),
                       (pct(30),pct(70),None)] {
            let fallback = render(widths.0,widths.1,widths.2);
            assert_eq!(fallback.matches("flex:1 1 160px;").count(), 3);
            assert!(!fallback.contains("max(160px"));
        }
        let mixed = render(pct(30),Some(Length::Px(150)),pct(70));
        assert_eq!(mixed.matches("flex:1 1 160px;").count(), 2);
        assert!(mixed.contains("flex:0 1 150px;"));
    }

    #[test]
    fn simple_presentation_vertical_alignment_keeps_outer_surfaces_and_text_flow() {
        let raw = concat!(
            "Subject: Align\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<table role='presentation' cellspacing='6'><tr>",
            "<td width='33%' style='padding:4px;border:1px solid #999' valign='top'>",
            "<p>Tall text one.</p><p>Tall text two.</p><p>Tall text three.</p><p>Tall text four.</p></td>",
            "<td width='33%' style='padding:8px;background:#eeeeee' valign='middle'>",
            "<p>Middle <b>text</b>.</p></td>",
            "<td width='34%' style='padding:8px;background:#1a73e8' valign='bottom'>",
            "<a href='https://example.invalid/next'>Next <b>now</b></a></td></tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let row = letter.blocks.iter().find_map(|block| match &block.kind {
            BlockKind::Table(t) if t.layout && t.columns == 3 => t.rows.first(),
            _ => None,
        }).expect("parser retains the simple presentation row");
        assert_eq!(row.cells[0].valign, Some(VAlign::Top));
        assert_eq!(row.cells[1].valign, Some(VAlign::Middle));
        assert_eq!(row.cells[2].valign, Some(VAlign::Bottom));
        assert!(layout_cell_cta(&row.cells[2]).is_some());
        let html = rich_body(&letter).unwrap();
        println!("BM_VALIGN={html}");
        assert!(html.contains("display:flex;flex-direction:column;justify-content:center;"));
        let action = html.split_once("<a href=\"https://example.invalid/next\"").unwrap().1
            .split_once("</a>").unwrap().0;
        assert!(action.contains("display:flex;flex-direction:column;justify-content:flex-end;"));
        assert!(action.contains("<div style=\"min-width:0;max-width:100%;\">"));
        assert!(html.contains("Middle ") && html.contains("<b>text</b>"));
        assert!(action.contains("Next ") && action.contains("<b>now</b>") && !action.contains("<a "));
        assert_eq!(html.matches("href=\"https://example.invalid/next\"").count(), 1);
        assert_eq!(html.matches("flex-direction:column;").count(), 2);
    }

    #[test]
    fn native_data_table_vertical_alignment_stays_on_its_cells() {
        use mailcraft_html::Row;
        let cell = |valign| Cell {
            valign: Some(valign), blocks: vec![Block::new(BlockKind::Paragraph, vec![Span::plain("value")])],
            ..Cell::default()
        };
        let table = Table {
            rows: vec![Row { cells: vec![cell(VAlign::Middle), cell(VAlign::Bottom)] }],
            columns: 2, layout: false, ..Table::default()
        };
        let mut html = String::new();
        let mut remaining = MAX_RUNS;
        append(&mut html, &[Block::new(BlockKind::Table(table), vec![])], &mut remaining).unwrap();
        assert!(html.contains("<table ") && html.matches("<td ").count()==2);
        assert!(html.contains("vertical-align:middle;") && html.contains("vertical-align:bottom;"));
        assert!(!html.contains("flex-direction:column;") && !html.contains("min-width:0;max-width:100%;"));
    }

    #[test]
    fn layout_cell_action_admission_does_not_promote_mixed_unsafe_or_data_cells() {
        use mailcraft_html::Row;
        let owner: Arc<str> = Arc::from("https://example.org/one");
        let mut emphasis = Span::linked(" label", owner.clone());
        emphasis.bold = true;
        let mut block = Block::new(BlockKind::Paragraph, vec![Span::linked("Link", owner.clone()), emphasis]);
        block.rtl = true;
        block.line_height = Some(LineHeight::Scale(135));
        let valid = Cell {
            background: Some(Rgb(10, 30, 80)),
            padding: Some(Insets { top: 8, right: 12, bottom: 8, left: 12 }),
            blocks: vec![block],
            ..Cell::default()
        };
        let mut html = String::new();
        let (b, link) = layout_cell_cta(&valid).unwrap();
        let mut remaining = MAX_RUNS;
        write_layout_cell_cta(&mut html, &valid, b, link, false, None, &mut remaining, None).unwrap();
        assert!(html.contains("dir=\"rtl\"") && html.contains("line-height:135%;") && !html.contains("flex:"));
        assert!(html.contains("padding:8px 12px 8px 12px;") && html.contains("<b> label</b>"));
        assert_eq!(html.matches("<a ").count(), 1);
        assert!(layout_cell_cta(&Cell { background: None, padding: None, ..valid.clone() }).is_none());
        assert!(layout_cell_cta(&Cell { header: true, ..valid.clone() }).is_none());
        assert!(layout_cell_cta(&Cell { rowspan: 2, ..valid.clone() }).is_none());
        let mut distinct = valid.clone();
        distinct.blocks[0].spans[1].link = Some(Arc::from("https://example.org/one"));
        assert!(layout_cell_cta(&distinct).is_none(), "distinct authored links sharing a URL");
        assert!(cta(&Block::new(BlockKind::Table(Table {
            layout: true, columns: 1, rows: vec![Row { cells: vec![distinct.clone()] }],
            ..Table::default()
        }), vec![])).is_none());
        let mut independent = String::new();
        write_inline_spans(&mut independent, &distinct.blocks[0].spans, None, false, None).unwrap();
        assert_eq!(independent.matches("href=\"https://example.org/one\"").count(), 2);
        let mut mixed = valid.clone();
        mixed.blocks[0].spans.push(Span::plain("Unlinked text"));
        assert!(layout_cell_cta(&mixed).is_none());
        mixed.blocks[0].spans[2] = Span::linked("Other", "https://example.org/two");
        assert!(layout_cell_cta(&mixed).is_none());
        let mut unsafe_cell = valid.clone();
        unsafe_cell.blocks[0].spans[0].link = Some("javascript:alert(1)".into());
        assert!(layout_cell_cta(&unsafe_cell).is_none());
        let data = Table {
            columns: 2,
            rows: vec![Row { cells: vec![valid.clone(), Cell {
                blocks: vec![Block::new(BlockKind::Paragraph, vec![Span::plain("Data")])],
                ..Cell::default()
            }] }],
            ..Table::default()
        };
        let mut data_html = String::new();
        let mut remaining = MAX_RUNS;
        append(&mut data_html, &[Block::new(BlockKind::Table(data), vec![])], &mut remaining).unwrap();
        assert!(data_html.contains("<table ") && data_html.contains("<td ") && data_html.contains("Data"));
        assert!(!data_html.contains("<a href=\"https://example.org/one\" dir="));
    }

    #[test]
    fn cta_and_plain_tail_refuse_output_over_the_html_cap() {
        let block = Block::new(BlockKind::Paragraph, vec![Span::linked(
            "x".repeat(MAX_HTML + 1), "https://example.org/action")]);
        let cell = Cell { background: Some(Rgb(0, 0, 0)), blocks: vec![block], ..Cell::default() };
        let (b, url) = layout_cell_cta(&cell).unwrap();
        let mut html = String::new();
        let mut remaining = MAX_RUNS;
        assert!(write_layout_cell_cta(&mut html, &cell, b, url, false, None, &mut remaining, None).is_none());
        assert!(html.is_empty(), "oversized plain text refused before anchor emission");
        use mailcraft_html::Row;
        let block = Block::new(BlockKind::Table(Table {
            layout: true, columns: 1, rows: vec![Row { cells: vec![cell] }], ..Table::default()
        }), vec![]);
        let button = cta(&block).unwrap();
        assert!(write_cta(&mut html, &button, &mut remaining, None).is_none());
        assert!(html.is_empty());
        // Escapes can use up the remaining budget before the final plain run.
        let mut edge = "x".repeat(MAX_HTML - 8);
        let styles = [(false, "b"); 5];
        assert!(write_run(&mut edge, "&<long", styles).is_none());
        assert!(edge.len() <= MAX_HTML);
        assert!(push_html(&mut edge, "tail").is_none());
        assert!(edge.len() <= MAX_HTML);
    }

    #[test]
    fn inline_attributes_stop_at_each_run_and_obey_the_byte_limit() {
        let mut link = Span::linked("é", "https://example.org/?a=1&b=2");
        link.bare = true;
        link.weight = Some(650);
        let spans = [link.clone(), link, Span::plain("<tail>")];
        let expected = concat!(
            r#"<a href="https://example.org/?a=1&amp;b=2" style="text-decoration:none">"#,
            r#"<span style="font-weight:650;">é</span><span style="font-weight:650;">é</span>"#,
            "</a>&lt;tail&gt;"
        );
        let mut html = "x".repeat(MAX_HTML - expected.len());
        write_inline_spans(&mut html, &spans, None, false, None).unwrap();
        assert_eq!(html.len(), MAX_HTML);
        assert!(html.ends_with(expected));
        html.truncate(MAX_HTML - expected.len() + 1);
        assert!(write_inline_spans(&mut html, &spans, None, false, None).is_none());
        assert!(html.len() <= MAX_HTML);
    }

    #[test]
    fn typed_colors_fonts_and_link_contrast_are_bounded() {
        let mut span = Span::linked("readable", "https://example.org/");
        span.background = Some(Rgb(255, 255, 255));
        span.color = Some(Rgb(255, 255, 255)); // hostile white-on-white presentation
        span.weight = Some(650);
        span.size = Some(20);
        span.font = Some("Georgia,serif,bad;position:fixed,also\"bad".into());
        let mut html = String::new();
        write_span(&mut html, &span, Some("https://example.org/"), false, None).unwrap();
        assert!(html.starts_with("<a href=\"https://example.org/\"><span"));
        for marker in [
            "background-color:#ffffff",
            "color:#000000",
            "font-weight:650",
            "font-size:125%",
            "font-family:'Georgia',serif;",
        ] {
            assert!(html.contains(marker));
        }
        assert!(!html.contains("position:") && !html.contains("also\"bad"));
        for bg in [
            Rgb(0, 0, 0),
            Rgb(255, 255, 255),
            Rgb(127, 127, 127),
            Rgb(0, 65, 217),
        ] {
            assert!(contrast(bg, readable_color(bg, Some(bg))) >= 4.5);
        }
        // Unknown actual theme/paper: never apply arbitrary sender-only fg.
        let mut no_paper = String::new();
        write_span(
            &mut no_paper,
            &Span {
                color: Some(Rgb(0, 0, 0)),
                text: "theme".into(),
                ..Span::default()
            },
            None,
            false,
            None,
        )
        .unwrap();
        assert_eq!(no_paper, "theme");
    }

    #[test]
    fn newsletter_layout_wraps_simple_columns_and_preserves_nested_data() {
        use mailcraft_html::Row;
        let paragraph = |name: &str| Block::new(BlockKind::Paragraph, vec![Span::plain(name)]);
        let nested = Table {
            columns: 1,
            rows: vec![Row {
                cells: vec![Cell {
                    header: true,
                    blocks: vec![paragraph("Invoice heading")],
                    ..Cell::default()
                }],
            }],
            ..Table::default()
        };
        let layout = Table {
            layout: true,
            columns: 2,
            background: Some(Rgb(245, 245, 245)),
            rows: vec![Row {
                cells: vec![
                    Cell {
                        blocks: vec![paragraph("Newsletter text")],
                        padding: Some(Insets {
                            top: 8,
                            right: 16,
                            bottom: 8,
                            left: 16,
                        }),
                        ..Cell::default()
                    },
                    Cell {
                        blocks: vec![Block::new(BlockKind::Table(nested), vec![])],
                        ..Cell::default()
                    },
                ],
            }],
            ..Table::default()
        };
        let mut html = String::new();
        let mut budget = MAX_RUNS;
        append(
            &mut html,
            &[Block::new(BlockKind::Table(layout), vec![])],
            &mut budget,
        )
        .unwrap();
        for marker in [
            "display:flex;flex-wrap:wrap",
            "flex:1 1 160px;min-width:0",
            "background-color:#f5f5f5",
            "padding:8px 16px 8px 16px",
            "Newsletter text",
            "<table ",
            "<th ",
            "Invoice heading",
        ] {
            assert!(html.contains(marker), "{marker}: {html}");
        }
        // Complex sender layout never widens a mobile pane into an enormous
        // grid; it still shows every visible cell in reading order.
        let wide = Table {
            layout: true,
            columns: 20,
            rows: vec![Row {
                cells: vec![
                    Cell {
                        blocks: vec![paragraph("first")],
                        ..Cell::default()
                    },
                    Cell {
                        blocks: vec![paragraph("last")],
                        ..Cell::default()
                    },
                ],
            }],
            ..Table::default()
        };
        let mut stacked = String::new();
        let mut budget = MAX_RUNS;
        append(
            &mut stacked,
            &[Block::new(BlockKind::Table(wide), vec![])],
            &mut budget,
        )
        .unwrap();
        assert!(!stacked.contains("display:flex") && !stacked.contains("<table"));
        assert!(stacked.find("first").unwrap() < stacked.find("last").unwrap());
    }

    #[test]
    fn quoted_rtl_lists_preformatted_rules_and_hostile_markup_remain_passive() {
        let mut quote = Block::new(BlockKind::Paragraph, vec![Span::plain("مرحبا")]);
        quote.quote = 1;
        quote.rtl = true;
        quote.align = Align::Right;
        quote.inset = [2, 4];
        quote.line_height = Some(LineHeight::Scale(150));
        let list = Block::new(
            BlockKind::ListItem {
                marker: Marker::Number(2),
                depth: 1,
            },
            vec![Span::plain("item")],
        );
        let pre = Block::new(BlockKind::Preformatted, vec![Span::plain("x  y")]);
        let mut rule = Block::new(BlockKind::Rule, vec![]);
        rule.line = Line {
            width: 2,
            style: LineStyle::Dashed,
            color: None,
        };
        let mut html = String::new();
        let mut budget = MAX_RUNS;
        append(&mut html, &[quote, list, pre, rule], &mut budget).unwrap();
        for marker in [
            "<blockquote",
            "dir=\"rtl\"",
            "line-height:150%",
            "role=\"listitem\"",
            "2. item",
            "<pre",
            "x  y",
            "border-top:2px dashed currentColor",
        ] {
            assert!(html.contains(marker), "{marker}");
        }
        let raw = concat!(
            "Subject: Hostile example\r\nContent-Type: text/html\r\n\r\n",
            "<p>Visible</p><style>p{position:fixed;background-image:url(https://tracker.invalid/p)}</style>",
            "<a href='javascript:alert(1)' onclick='alert(2)' style='background:#fff;padding:20px'>unsafe link</a>",
            "<form action='https://tracker.invalid/post'><button type='submit'>Submit</button></form>",
            "<script>alert(3)</script>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("Visible"));
        for forbidden in [
            "<style",
            "<script",
            "<form",
            "<button",
            "onclick=",
            "javascript:",
            "position:fixed",
            "url(",
            "tracker.invalid",
        ] {
            assert!(!html.contains(forbidden), "{forbidden}: {html}");
        }
    }

    #[test]
    fn admitted_local_raster_keeps_safe_image_link_and_escaped_alt() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let png=STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jR2sAAAAASUVORK5CYII=").unwrap();
        let block = Block::new(
            BlockKind::Image {
                src: "cid:fixture".into(),
                width: Some(88),
                height: Some(44),
                link: Some("https://example.org/image".into()),
                data: Some(mailcraft_html::Picture(std::sync::Arc::new(png))),
            },
            vec![Span::plain("Launch \"app\"")],
        );
        let mut html = String::new();
        let mut budget = MAX_RUNS;
        append(&mut html, &[block], &mut budget).unwrap();
        assert!(html.starts_with(
            "<a href=\"https://example.org/image\"><img src=\"data:image/png;base64,"
        ));
        assert!(
            html.contains("alt=\"Launch &quot;app&quot;\"")
                && html.contains("width:88px;")
                && html.ends_with("</a>")
        );
        assert!(!html.contains("cid:fixture"));
    }

    #[test]
    fn framed_table_placement_is_independent_of_cell_text_alignment() {
        // The pinned MailCraft nested_align_tests contract: the inner
        // frame is centered by its containing cell, but its text stays left.
        let raw = concat!(
            "Subject: Card\r\nContent-Type: text/html\r\n\r\n",
            "<table width='100%'><tr><td align='center'>",
            "<table width='300' style='border:1px solid #7f7f7f'>",
            "<tr><td>Stay safe</td></tr><tr><td>Check the sender.</td></tr>",
            "</table></td></tr></table>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let frame = letter.blocks.iter().find(|b| {
            matches!(&b.kind, BlockKind::Table(t) if t.outline)
        }).expect("MailCraft retains the framed inner table");
        assert_eq!(frame.align, Align::Center);
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("margin-left:auto;margin-right:auto;"));
        assert!(html.contains("width:300px;max-width:100%;"));
        assert!(html.contains("align=\"left\"") && html.contains("Stay safe"));

        // Also exercise the layout and data branches directly: the same
        // width and placement are preserved, no float can capture following
        // text, and the children retain their own typed alignment.
        use mailcraft_html::Row;
        for layout in [false, true] {
            for align in [Align::Center, Align::Right] {
                let table = Table {
                    layout,
                    columns: 1,
                    width: Some(Length::Px(900)),
                    outline: true,
                    rows: vec![Row {
                        cells: vec![Cell {
                            header: !layout,
                            blocks: vec![Block::new(BlockKind::Paragraph, vec![Span::plain("left child")])],
                            ..Cell::default()
                        }],
                    }],
                    ..Table::default()
                };
                let mut block = Block::new(BlockKind::Table(table), vec![]);
                block.align = align;
                let mut html = String::new();
                let mut budget = MAX_RUNS;
                append(&mut html, &[block], &mut budget).unwrap();
                let expected = if align == Align::Center {
                    "margin-left:auto;margin-right:auto;"
                } else {
                    "margin-left:auto;margin-right:0;"
                };
                assert!(html.contains(expected), "{html}");
                assert!(html.contains("width:640px;max-width:100%;"));
                assert!(html.contains("align=\"left\"") && html.contains("left child"));
                if !layout {
                    assert!(html.contains(&format!("<table cellspacing=\"0\" cellpadding=\"4\" border=\"1\" align=\"{}\"", align_name(align))));
                    assert!(html.contains("float:none;") && html.contains("<th "));
                }
            }
        }
    }

    #[test]
    fn standalone_logo_uses_its_typed_alignment_without_breaking_beside_runs() {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let png = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jR2sAAAAASUVORK5CYII=").unwrap();
        let mut logo = Block::new(
            BlockKind::Image {
                src: "cid:fixture".into(),
                width: Some(120),
                height: Some(40),
                link: Some("https://example.org/logo".into()),
                data: Some(mailcraft_html::Picture(std::sync::Arc::new(png))),
            },
            vec![Span::plain("Logo")],
        );
        for align in [Align::Center, Align::Right] {
            logo.align = align;
            let mut html = String::new();
            let mut budget = MAX_RUNS;
            append(&mut html, &[logo.clone()], &mut budget).unwrap();
            assert!(html.starts_with(&format!("<p align=\"{}\"", align_name(align))));
            assert!(html.contains("<a href=\"https://example.org/logo\"><img src=\"data:image/png;base64,"));
            assert!(html.ends_with("</a></p>") && html.contains("max-width:100%;"));
            assert!(!html.contains("cid:fixture"));
        }
        let mut following = Block::new(BlockKind::Paragraph, vec![Span::plain("beside text")]);
        following.beside = true;
        let mut html = String::new();
        let mut budget = MAX_RUNS;
        append(&mut html, &[logo, following], &mut budget).unwrap();
        // Do not introduce a new aligned paragraph splitting a typed
        // beside run; inline-run fidelity is separate from this change.
        assert!(html.starts_with("<a href=") && html.contains("beside text"));
    }

    #[test]
    fn retained_cell_footer_spacer_keeps_bounded_room_and_other_padding() {
        // Two exact patterns from MailCraft's two_column_tests: a collapsed
        // nested spacer row is retained as Cell.room_below, even when the
        // enclosing cell does not explicitly specify padding.
        for (opening, wanted_padding) in [
            ("<table cellpadding='0'>", Some(0)),
            ("<table bgcolor='#eeeeee'>", None),
        ] {
            let raw = format!(concat!(
                "Subject: Spacer\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
                "{opening}<tr><td>Example Ltd",
                "<table><tr><td style='padding:10px 0 20px;font-size:1px;line-height:1px'>&nbsp;</td></tr></table>",
                "</td><td>B</td></tr></table>"
            ), opening = opening);
            let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
            let table = letter.blocks.iter().find_map(|b| match &b.kind {
                BlockKind::Table(t) => Some(t),
                _ => None,
            }).expect("MailCraft retains the two-column structure");
            let first = &table.rows[0].cells[0];
            assert_eq!(first.room_below, 30);
            assert_eq!(first.padding.map(|p| p.bottom), wanted_padding);
            let expected = if first.padding.is_none() && !table.layout { 34 } else { 30 };
            let html = rich_body(&letter).unwrap();
            assert!(html.contains(&format!("padding-bottom:{expected}px;")));
            assert!(html.contains("Example Ltd") && html.contains(">B<"));
        }

        let mut cell = Cell {
            room_below: 30,
            ..Cell::default()
        };
        assert!(styled_cell(&cell), "room alone needs a wrapper");
        assert!(!styled_cell_surface(&cell), "room alone is not a CTA surface");
        let mut html = String::new();
        cell_css(&mut html, &cell, None, false, 0).unwrap();
        assert_eq!(html, "padding-bottom:30px;");
        html.clear();
        cell_css(&mut html, &cell, None, true, 4).unwrap();
        assert_eq!(html, "padding-bottom:34px;");
        cell.padding = Some(Insets { top: 7, right: 9, bottom: 60, left: 11 });
        html.clear();
        cell_css(&mut html, &cell, None, false, 0).unwrap();
        assert!(html.contains("padding:7px 9px 32px 11px;"));
        assert!(html.ends_with("padding-bottom:64px;"));
        cell.room_below = 0;
        html.clear();
        cell_css(&mut html, &cell, None, false, 0).unwrap();
        assert_eq!(html, "padding:7px 9px 32px 11px;");
    }

    #[test]
    fn local_unicode_font_names_keep_typed_order_without_css_injection() {
        let raw = concat!(
            "Subject: Local fonts\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
            "<p style='font-family:メイリオ, Meiryo, sans-serif'>日本語</p>"
        );
        let letter = mail_backend::mail_file::read(raw.as_bytes()).unwrap();
        let html = rich_body(&letter).unwrap();
        assert!(html.contains("font-family:'メイリオ','meiryo',sans-serif;"));
        assert!(html.contains("日本語"));

        let mut css = String::new();
        css_font(&mut css, "Ärger Sans,漢字-12,serif,bad;position:fixed,bad\"quote,bad'quote,bad\\escape,inherit").unwrap();
        assert_eq!(css, "font-family:'Ärger Sans','漢字-12',serif;");
        css.clear();
        css_font(&mut css, &format!("{}, {},monospace", "é".repeat(32), "é".repeat(33))).unwrap();
        assert_eq!(css, format!("font-family:'{}',monospace;", "é".repeat(32)));
        css.clear();
        css_font(&mut css, "a,b,c,d,e,f,g,h,i").unwrap();
        assert_eq!(css, "font-family:'a','b','c','d','e','f','g','h';");
    }

    fn admitted_picture_blocks(source: &str) -> Vec<Block> {
        use base64::{Engine, engine::general_purpose::STANDARD};
        let raster = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        let mut blocks = mailcraft_html::parse(source);
        // Exercise MailCraft's actual line projection; only the existing
        // admitted local CID raster is supplied by this synthetic fixture.
        for block in &mut blocks {
            if let BlockKind::Image { src, data, .. } = &mut block.kind {
                if src.starts_with("cid:") {
                    *data = Some(mailcraft_html::Picture(std::sync::Arc::new(raster.clone())));
                }
            }
        }
        blocks
    }

    #[test]
    fn typed_beside_picture_runs_keep_text_links_and_line_breaks() {
        let blocks = admitted_picture_blocks(concat!(
            "<p>Before <a href='https://example.org/logo'><img src='cid:logo' width='24' height='24' alt='Logo'></a> After</p>",
            "<p>Next line</p>"
        ));
        assert_eq!(blocks.iter().map(|b| b.beside).collect::<Vec<_>>(), [false,true,true,false]);
        assert_eq!(beside_picture_run(&blocks,0).map(|r| r.len()), Some(3));
        let mut html = String::new();
        let required: usize = blocks.iter().map(|b| 1+b.spans.len()).sum();
        let mut budget = required;
        append(&mut html,&blocks,&mut budget).unwrap();
        assert_eq!(budget,0);
        let line = html.split_once("</p>").unwrap().0;
        assert!(line.contains("Before <a href=\"https://example.org/logo\"><img src=\"data:image/png;base64,"));
        assert!(line.contains("alt=\"Logo\"") && line.ends_with("</a> After"));
        assert_eq!(html.matches("<p ").count(),2);
        assert!(html.contains("Next line") && !html.contains("cid:logo"));
        let mut too_small = String::new();
        let mut insufficient = required-1;
        assert!(append(&mut too_small,&blocks,&mut insufficient).is_none());

        let broken = admitted_picture_blocks("<p>Before <img src='cid:logo' width='24' height='24'><br>After</p>");
        assert!(beside_picture_run(&broken,0).is_some());
        assert!(!broken.last().unwrap().beside);
        let mut html = String::new();
        let mut budget = MAX_RUNS;
        append(&mut html,&broken,&mut budget).unwrap();
        assert!(!html.split_once("</p>").unwrap().0.contains("After"));
        assert!(html.contains("After"));
    }

    #[test]
    fn beside_invalid_local_raster_with_remote_marker_consumes_one_linked_fallback() {
        use base64::{engine::general_purpose::STANDARD, Engine};
        use sha2::{Digest, Sha256};
        use serde_json::json;
        let mut blocks = admitted_picture_blocks(
            "<p>Before <a href='https://example.org/logo'><img src='cid:logo' width='24' height='24' alt='Logo'></a> After</p>"
        );
        let source = "https://example.invalid/logo.png";
        let image = blocks.iter_mut().find(|b| matches!(&b.kind,BlockKind::Image{..})).unwrap();
        if let BlockKind::Image { src, data, .. } = &mut image.kind {
            *src = source.into();
            *data = Some(mailcraft_html::Picture(std::sync::Arc::new(b"invalid raster".to_vec())));
        }
        assert_eq!(beside_picture_run(&blocks,0).map(|r|r.len()),Some(3),
            "exercise the actual beside writer's fallback branch");
        let mut html=String::new();
        let mut budget=MAX_RUNS;
        append(&mut html,&blocks,&mut budget).unwrap();
        assert_eq!(html.matches("href=\"https://example.org/logo\"").count(),1);
        assert_eq!(html.matches(">Logo</a>").count(),1);
        assert!(html.contains("Before ")&&html.ends_with(" After</p>"));
        assert!(!html.contains("<img")&&!html.contains("example.invalid"));
        let dir=std::env::temp_dir().join(format!("bm-beside-linked-fallback-{}",std::process::id()));
        std::fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup {fn drop(&mut self){let _=std::fs::remove_dir_all(&self.0);}}
        let _cleanup=Cleanup(dir.clone());
        let request=json!({"path":dir,"id":html,"enabled":false});
        let missing=crate::images::load(&request).unwrap();
        assert_eq!(missing["missing"],true);
        let absent=missing["html"].as_str().unwrap();
        assert_eq!(absent.matches("href=\"https://example.org/logo\"").count(),1);
        assert!(absent.contains(">Logo</a>"));
        let path=dir.join(format!("{:x}.img",Sha256::digest(STANDARD.encode(source))));
        let png=STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        crate::cache::write(&path,&png).unwrap();
        let loaded=crate::images::load(&request).unwrap();
        let actual=loaded["html"].as_str().unwrap();
        assert_eq!(loaded["missing"],false);
        assert_eq!(actual.matches("href=\"https://example.org/logo\"").count(),1);
        assert!(actual.contains("<img src=\"data:image/png;base64,")&&actual.ends_with(" After</p>"));
        assert!(!actual.contains(">Logo</a>")&&!actual.contains("bm-link-fallback"));
    }

    #[test]
    fn paired_link_fallback_does_not_consume_mismatched_or_truncated_alt_spans() {
        let blocks=admitted_picture_blocks(
            "<p><a href='https://example.org/logo'><img src='https://example.invalid/logo.png' width='24' alt='Logo'></a></p>"
        );
        let source=blocks.iter().find(|b|matches!(&b.kind,BlockKind::Image{..})).unwrap().clone();
        let mut mixed=source.clone();
        mixed.spans[0].link=Some("https://example.org/other".into());
        let mut long=source;
        long.spans[0].text="x".repeat(257);
        for block in [&mixed,&long] {
            let mut html=String::new();
            assert!(!write_picture(&mut html,block,false).unwrap());
            assert!(html.starts_with("<!--bm-image:")&&!html.contains("bm-link-fallback"));
        }
    }

    #[test]
    fn typed_beside_picture_rtl_and_admission_fences_are_passive() {
        let mut blocks = admitted_picture_blocks("<p dir='rtl'><img src='cid:logo' width='20' height='20'> שלום</p>");
        assert_eq!(beside_picture_run(&blocks,0).map(|r| r.len()),Some(2));
        if let BlockKind::Image { link, .. } = &mut blocks[0].kind {
            *link=Some("javascript:alert(1)".into());
        }
        let mut html=String::new();
        let mut budget=MAX_RUNS;
        append(&mut html,&blocks,&mut budget).unwrap();
        assert!(html.starts_with("<p dir=\"rtl\" align=\"right\""));
        assert!(html.contains("<img src=\"data:image/png;base64,") && html.ends_with(" שלום</p>"));
        assert!(!html.contains("javascript:")&&!html.contains("href="));
        let mut conflicting=blocks.clone();
        conflicting[1].rtl=false;
        assert!(beside_picture_run(&conflicting,0).is_none());
        conflicting=blocks.clone();
        conflicting[0].quote=1;
        assert!(beside_picture_run(&conflicting,0).is_none());
        conflicting=blocks.clone();
        conflicting[1].in_item=true;
        assert!(beside_picture_run(&conflicting,0).is_none());
        let remote=admitted_picture_blocks("<p>Before <img src='https://example.invalid/tracker.png' width='20' height='20'> After</p>");
        assert!(beside_picture_run(&remote,0).is_none());
        let mut rendered=String::new();
        append(&mut rendered,&remote,&mut budget).unwrap();
        assert!(rendered.contains("<!--bm-image:")&&!rendered.contains("<img")&&!rendered.contains("tracker.png"));
    }

    #[test]
    fn remote_picture_retains_exact_passive_raster_presentation() {
        use base64::{engine::general_purpose::STANDARD, Engine};
        use serde_json::json;
        use sha2::{Digest, Sha256};
        let src = "https://example.invalid/photo.png";
        let mut blocks = admitted_picture_blocks(
            "<p><a href='https://example.org/go?q=1&amp;x=2'><img src='https://example.invalid/photo.png' width='24' height='20' alt='A &quot;logo&quot;'></a></p>"
        );
        let block = blocks.iter_mut().find(|b| matches!(&b.kind, BlockKind::Image { .. })).unwrap();
        block.align = Align::Right;
        block.image_padding = Some(Insets {top: 3, right: 5, bottom: 7, left: 9});
        let mut pending = String::new();
        assert!(write_picture(&mut pending, block, true).unwrap());
        assert!(pending.starts_with("<!--bm-image:") && pending.ends_with("<!--/bm-link-fallback-->"));
        assert!(!pending.contains("<img") && !pending.contains("example.invalid"));
        assert_eq!(pending.matches("href=\"https://example.org/go?q=1&amp;x=2\"").count(),1);
        let fallback = pending.split_once("-->").unwrap().1;
        assert!(fallback.contains(">A &quot;logo&quot;</a>"));
        let dir = std::env::temp_dir().join(format!("bm-picture-presentation-{}", std::process::id()));
        std::fs::create_dir(&dir).unwrap();
        struct Cleanup(std::path::PathBuf);
        impl Drop for Cleanup { fn drop(&mut self) { let _ = std::fs::remove_dir_all(&self.0); } }
        let _cleanup = Cleanup(dir.clone());
        let request = json!({"path": dir, "id": pending, "enabled": false});
        let missing = crate::images::load(&request).unwrap();
        assert_eq!(missing["html"], fallback);
        assert_eq!(missing["missing"], true);
        let path = dir.join(format!("{:x}.img", Sha256::digest(STANDARD.encode(src))));
        let bytes = STANDARD.decode("iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAEElEQVR4nGMQaPgARwzEcQBiUhgBrsojNwAAAABJRU5ErkJggg==").unwrap();
        crate::cache::write(&path, &bytes).unwrap();
        let loaded = crate::images::load(&request).unwrap();
        if let BlockKind::Image { data, .. } = &mut block.kind {
            *data = Some(mailcraft_html::Picture(std::sync::Arc::new(bytes)));
        }
        let mut local = String::new();
        assert!(write_picture(&mut local, block, true).unwrap());
        assert_eq!(loaded["missing"], false);
        assert_eq!(loaded["html"], local);
        assert_eq!(local.matches("href=\"https://example.org/go?q=1&amp;x=2\"").count(),1);
        assert!(!local.contains("bm-link-fallback"));
        assert!(local.starts_with("<p align=\"right\" style=\"margin:0;max-width:100%;\"><a href=\"https://example.org/go?q=1&amp;x=2\"><img src=\"data:image/png;base64,"));
        assert!(local.contains("alt=\"A &quot;logo&quot;\""));
        assert!(local.contains("width:24px;padding:3px 5px 7px 9px;"));
        assert!(local.ends_with("</a></p>") && !local.contains("example.invalid"));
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
