//! Inert, streaming reading view. html5ever owns tokenization, entities and raw
//! text. Authored links are inert metadata for deliberate user activation;
//! no URL is opened and no author markup is submitted to a platform widget.
mod cid;

use super::{InlineStyle, ReaderDocument, ReaderLink, TextSpan};
use html5ever::buffer_queue::BufferQueue;
use html5ever::tendril::StrTendril;
use html5ever::tokenizer::states::RawKind;
use html5ever::tokenizer::{Tag, TagKind, Token, TokenSink, TokenSinkResult, Tokenizer};
use html5ever::{LocalName, TokenizerResult};
use std::cell::RefCell;

const MAX_BYTES: usize = 1 << 20;
const MAX_DEPTH: usize = 128;
const MAX_SPANS: usize = ReaderDocument::MAX_SPANS;
pub(super) const MAX_LINKS: usize = 1024;
const MAX_HREF: usize = 4096;
pub(super) const MAX_HREF_BYTES: usize = 64 * 1024;
const LIMIT: &str = "Message exceeds readable view limits";

const IMAGE_FALLBACK: &str = "Embedded image";

pub(super) fn image_label(label: &'static str) -> &'static str {
    if label.len() > 512 || label.trim().is_empty() { IMAGE_FALLBACK } else { label.trim() }
}

pub(super) fn project(input: &str) -> Result<ReaderDocument, &'static str> {
    parse(input, None, IMAGE_FALLBACK)
}

// Keep processing through EOF for depth/hidden state. In the common bounded
// case only visible text/list markers matter; links have no rejecting budget.
pub(super) fn check(input: &str) -> Result<(), &'static str> {
    check_with_label(input, IMAGE_FALLBACK)
}

pub(super) fn check_with_label(input: &str, label: &'static str) -> Result<(), &'static str> {
    parse(input, bounded_output(input, label.len()).then_some(false), label).map(drop)
}

fn bounded_output(input: &str, label_len: usize) -> bool {
    let n = input.len();
    if n > MAX_BYTES / 4 { return false; }
    // Decoded text (including img alt) uses at most 4 bytes per input byte:
    // a character reference consumes >=2 bytes and emits <=2 Unicode scalars.
    // A tag can add two structural gaps (<=4 bytes) and a signed list marker
    // with period and space (<=13). Each tag consumes a distinct literal '<'.
    // Each tag can start one styled run of its own and one in the text after
    // it: between tags the style is fixed and inter-word spaces coalesce.
    // An image can instead contribute one reserved byte and its localized fallback.
    let extra = 4 + 13.max(1 + label_len);
    if n <= (MAX_SPANS - 1) / 2 && n <= MAX_BYTES / (4 + extra) { return true; }
    let tags = input.as_bytes().iter().filter(|&&b| b == b'<').count();
    2 * tags + 1 <= MAX_SPANS && 4 * n + extra * tags <= MAX_BYTES
}

pub(super) fn parse(input: &str, witness: Option<bool>, image_label: &'static str) -> Result<ReaderDocument, &'static str> {
    if input.len() > MAX_BYTES {
        return Err(LIMIT);
    }
    let parser = Tokenizer::new(
        Sink(RefCell::new(Projection { witness, image_label, ..Projection::default() })),
        Default::default(),
    );
    let queue = BufferQueue::default();
    let mut rest = input.strip_prefix('\u{feff}').unwrap_or(input);
    // Stop on a projection limit without tokenizing the rest of the message.
    while !rest.is_empty() {
        let mut cut = rest.len().min(8192);
        while !rest.is_char_boundary(cut) {
            cut -= 1;
        }
        queue.push_back(StrTendril::from_slice(&rest[..cut]));
        while !matches!(parser.feed(&queue), TokenizerResult::Done) {}
        if parser.sink.0.borrow().over_limit {
            return Err(LIMIT);
        }
        rest = &rest[cut..];
    }
    parser.end();
    let mut result = parser.sink.0.into_inner();
    result.finish_link();
    if result.over_limit {
        Err(LIMIT)
    } else if !result.witness.unwrap_or_else(|| !result.out.text.trim().is_empty()) {
        Err("No readable message body")
    } else {
        Ok(result.out)
    }
}

#[derive(Copy, Clone, Default, PartialEq, Eq, PartialOrd, Ord)]
enum Gap {
    #[default]
    None,
    Space,
    Cell,
    Line,
    Paragraph,
}

#[derive(Copy, Clone, Default, PartialEq, Eq)]
enum WhiteSpace { #[default] Collapse, Preserve, PreserveBreaks }

#[derive(Copy, Clone, Default)]
struct Format {
    additive: InlineStyle, // decorations and quote roles
    bold: bool,
    italic: bool,
    mono: bool,
    hidden: bool,
    space: WhiteSpace,
}

impl Format {
    fn ink(self) -> InlineStyle {
        let mut style = self.additive;
        if self.bold { style |= InlineStyle::BOLD; }
        if self.italic { style |= InlineStyle::ITALIC; }
        if self.mono { style |= InlineStyle::MONOSPACE; }
        style
    }
}

struct Frame {
    name: LocalName,
    fmt: Format,
    end: Gap,
    // Only meaningful on <ol>. The bounded input cannot overflow via normal
    // counting; authored ordinals are allowed to saturate.
    ordinal: i32,
}

struct OpenLink {
    underline: bool,
    depth: usize,
    start: usize,
    target: String,
}

#[derive(Default)]
struct Projection {
    stack: Vec<Frame>,
    out: ReaderDocument,
    pending: Gap,
    ignore_initial_lf: bool, // HTML tree-builder rule for <pre> and <listing>
    breaks: usize, // authored <br>s, distinct from collapsible block margins
    link: Option<OpenLink>,
    href_bytes: usize,
    over_limit: bool,
    witness: Option<bool>,
    image_label: &'static str,
}

fn html_space(b: u8) -> bool {
    matches!(b, b' ' | b'\n' | b'\r' | b'\t' | 0x0c)
}

fn void(name: &str) -> bool {
    matches!(
        name,
        "area"
            | "base"
            | "br"
            | "col"
            | "embed"
            | "hr"
            | "img"
            | "input"
            | "link"
            | "meta"
            | "param"
            | "source"
            | "track"
            | "wbr"
    )
}

fn hidden(name: &str) -> bool {
    matches!(
        name,
        "head"
            | "title"
            | "style"
            | "script"
            | "template"
            | "iframe"
            | "object"
            | "svg"
            | "math"
            | "canvas"
            | "textarea"
            | "select"
            | "button"
            | "audio"
            | "video"
    )
}

// A semicolon inside a quoted font name, comment or function is not
// the start of a declaration. No selectors, computed values or shader work.
fn declarations(mut css: &str) -> impl Iterator<Item = (&str, &str, bool)> {
    std::iter::from_fn(move || {
        if css.is_empty() { return None; }
        let b = css.as_bytes();
        let (mut quote, mut depth, mut i) = (0u8, 0usize, 0usize);
        while i < b.len() {
            match b[i] {
                b'\\' => i += 1,
                c if quote != 0 => { if c == quote { quote = 0; } }
                c @ (b'\'' | b'"') => quote = c,
                b'/' if b.get(i + 1) == Some(&b'*') => {
                    i = css[i + 2..].find("*/").map_or(b.len(), |n| i + 3 + n);
                }
                b'(' | b'[' | b'{' => depth += 1,
                b')' | b']' | b'}' => depth = depth.saturating_sub(1),
                b';' if depth == 0 => break,
                _ => {}
            }
            i += 1;
        }
        let stop = i.min(b.len());
        let item = &css[..stop];
        css = css.get(stop + 1..).unwrap_or("");
        Some(item)
    }).filter_map(|item| {
        let (name, full) = item.split_once(':')?;
        let (value, important) = match full.split_once('!') {
            Some((value, priority)) if priority.trim().eq_ignore_ascii_case("important") => (value, true),
            Some(_) => return None,
            None => (full, false),
        };
        let value = value.trim();
        (!value.is_empty()).then(|| (name.trim(), value, important))
    })
}

// Literal line lists and simple shorthands only. Invalid lists or unsupported
// CSS values do not override an earlier recognized declaration.
fn decoration(value: &str, shorthand: bool) -> Option<InlineStyle> {
    let mut parts = 0u8;
    for token in value.split_ascii_whitespace() {
        let bit = if token.eq_ignore_ascii_case("none") { 1 }
            else if token.eq_ignore_ascii_case("underline") { 2 }
            else if token.eq_ignore_ascii_case("line-through") { 4 }
            else if token.eq_ignore_ascii_case("overline") { 8 }
            else if shorthand && ["solid", "double", "dotted", "dashed", "wavy"]
                .iter().any(|v| token.eq_ignore_ascii_case(v)) { 16 }
            else if shorthand && (token.strip_prefix('#').is_some_and(|hex|
                    matches!(hex.len(), 3 | 4 | 6 | 8) && hex.bytes().all(|b| b.is_ascii_hexdigit()))
                || ["currentcolor", "transparent", "red", "green", "blue", "black", "white"]
                    .iter().any(|v| token.eq_ignore_ascii_case(v))) { 32 }
            else { return None };
        if parts & bit != 0 { return None; }
        parts |= bit;
    }
    if parts == 0 || (parts & 1 != 0 && parts & 14 != 0) { return None; }
    let mut style = InlineStyle::default();
    if parts & 2 != 0 { style |= InlineStyle::UNDERLINE; }
    if parts & 4 != 0 { style |= InlineStyle::STRIKE; }
    Some(style)
}

// Honor common inline declarations. The reader paints lines using the
// host's own ink; unsupported CSS stays with the full renderer.
fn inline_format(css: &str, parent: Format, fmt: &mut Format, local: &mut InlineStyle) {
    let mut important = false;
    let mut space_important = false;
    // These are independent properties. A visible display type must not cancel
    // visibility:hidden, and neither may expose an inert or hidden ancestor.
    let (mut display, mut visibility) = ((false, false), (false, false));
    let (mut weight_important, mut style_important, mut family_important) = (false, false, false);
    for (name, value, p) in declarations(css) {
        if name.eq_ignore_ascii_case("display") || name.eq_ignore_ascii_case("visibility") {
            let (slot, hidden, shown): (_, &[&str], &[&str]) = if name.eq_ignore_ascii_case("display") {
                (&mut display, &["none"], &["inline", "block", "inline-block", "contents", "list-item",
                    "flow-root", "flex", "inline-flex", "grid", "inline-grid", "table", "inline-table",
                    "table-row", "table-cell", "table-caption", "table-row-group", "table-header-group",
                    "table-footer-group", "table-column", "table-column-group", "initial", "inherit", "unset"])
            } else {
                (&mut visibility, &["hidden", "collapse"], &["visible", "initial", "inherit", "unset"])
            };
            if !slot.1 || p {
                let hide = hidden.iter().any(|v| value.eq_ignore_ascii_case(v));
                if hide || shown.iter().any(|v| value.eq_ignore_ascii_case(v)) { *slot = (hide, p); }
            }
            continue;
        }
        let longhand = name.eq_ignore_ascii_case("text-decoration-line");
        if longhand || name.eq_ignore_ascii_case("text-decoration") {
            if !important || p {
                if let Some(line) = decoration(value, !longhand) {
                    *local = line;
                    important = p;
                }
            }
            continue;
        }
        if name.eq_ignore_ascii_case("font-weight") {
            if weight_important && !p { continue; }
            fmt.bold = if value.eq_ignore_ascii_case("inherit") || value.eq_ignore_ascii_case("unset") { parent.bold }
                else if value.eq_ignore_ascii_case("normal") || value.eq_ignore_ascii_case("initial") { false }
                else if value.eq_ignore_ascii_case("bold") { true }
                else if let Some(n) = value.parse::<f32>().ok().filter(|n| (1.0..=1000.0).contains(n)) {
                    n >= 600.0 // The native document has regular and bold faces, not variable weights.
                } else { continue };
            weight_important = p;
        } else if name.eq_ignore_ascii_case("font-family") {
            if family_important && !p { continue; }
            // Only the native reader's two generic faces. Never interpret a
            // quoted name, fallback list or URL as a request to load a font.
            fmt.mono = if value.eq_ignore_ascii_case("monospace") { true }
                else if value.eq_ignore_ascii_case("sans-serif") { false }
                else if value.eq_ignore_ascii_case("inherit") || value.eq_ignore_ascii_case("unset") { parent.mono }
                else { continue };
            family_important = p;
        } else if name.eq_ignore_ascii_case("font-style") {
            if style_important && !p { continue; }
            fmt.italic = if value.eq_ignore_ascii_case("inherit") || value.eq_ignore_ascii_case("unset") { parent.italic }
                else if value.eq_ignore_ascii_case("normal") || value.eq_ignore_ascii_case("initial") { false }
                else if value.eq_ignore_ascii_case("italic") || value.eq_ignore_ascii_case("oblique") { true }
                else { continue };
            style_important = p;
        } else if name.eq_ignore_ascii_case("white-space") {
            if space_important && !p { continue; }
            fmt.space = if ["pre", "pre-wrap", "break-spaces"].iter().any(|v| value.eq_ignore_ascii_case(v)) {
                WhiteSpace::Preserve
            } else if value.eq_ignore_ascii_case("pre-line") {
                WhiteSpace::PreserveBreaks
            } else if value.eq_ignore_ascii_case("normal") || value.eq_ignore_ascii_case("nowrap") {
                WhiteSpace::Collapse
            } else { continue };
            space_important = p;
        }
    }
    fmt.hidden |= display.0 || visibility.0;
}

fn attr<'a>(tag: &'a Tag, name: &str) -> Option<&'a str> {
    tag.attrs
        .iter()
        .find(|a| &*a.name.local == name)
        .map(|a| a.value.as_ref())
}

// Only retain explicit destinations for actions offered by native hosts. Do not
// resolve relative destinations against a sender-controlled base or infer a URL
// from the visible caption. Preserve the exact authored path, query and case.
fn safe_href_chars(value: &str) -> bool {
    !value.chars().any(|c| c.is_control() || c.is_whitespace() ||
        matches!(c, '\\' | '<' | '>' | '"' | '\u{fffd}' | '\u{061c}' |
            '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'))
}

pub(super) fn mailto_target(value: &str) -> Option<&str> {
    let value = value.trim_matches(' ');
    if value.len() > MAX_HREF { return None; }
    let (scheme, rest) = value.split_once(':')?;
    (scheme.eq_ignore_ascii_case("mailto") && !rest.starts_with("//") && safe_href_chars(value)).then_some(value)
}

pub(super) fn web_target(value: &str) -> Option<&str> {
    let value = value.trim_matches(' ');
    if value.len() > MAX_HREF { return None; }
    let (scheme, rest) = value.split_once("://")?;
    if !(scheme.eq_ignore_ascii_case("http") || scheme.eq_ignore_ascii_case("https")) || !safe_href_chars(value) {
        return None;
    }
    let authority = rest.split(['/', '?', '#']).next()?;
    if authority.is_empty() || authority.contains('@') { return None; }
    let port = if let Some(ip) = authority.strip_prefix('[') {
        let (ip, rest) = ip.split_once(']')?;
        ip.parse::<std::net::Ipv6Addr>().ok()?;
        if rest.is_empty() { None } else { Some(rest.strip_prefix(':')?) }
    } else {
        let (host, port) = authority.split_once(':').map_or((authority, None), |(h,p)| (h,Some(p)));
        if host.is_empty() || host.contains(['[', ']']) { return None; }
        port
    };
    if let Some(port) = port {
        if port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) || port.parse::<u16>().is_err() {
            return None;
        }
    }
    Some(value)
}

fn boundary(name: &str) -> Gap {
    match name {
        "p" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" => Gap::Paragraph,
        "address" | "article" | "aside" | "blockquote" | "caption" | "dd" | "div" | "dl" | "dt"
        | "fieldset" | "figcaption" | "figure" | "footer" | "form" | "header" | "li" | "main"
        | "nav" | "ol" | "listing" | "pre" | "section" | "table" | "tr" | "ul" => Gap::Line,
        _ => Gap::None,
    }
}

impl Projection {
    fn format(&self) -> Format {
        self.stack.last().map_or_else(Format::default, |f| f.fmt)
    }

    fn run(&mut self, text: &str, style: InlineStyle) {
        if text.is_empty() || self.over_limit {
            return;
        }
        let start = self.out.text.len();
        let end = start + text.len();
        if end > MAX_BYTES {
            self.over_limit = true;
            return;
        }
        if style != InlineStyle::default() {
            if let Some(s) = self
                .out
                .spans
                .last_mut()
                .filter(|s| s.end == start && s.style == style)
            {
                s.end = end;
            } else if self.out.spans.len() == MAX_SPANS {
                self.over_limit = true;
                return;
            } else {
                self.out.spans.push(TextSpan { start, end, style });
            }
        }
        self.out.text.push_str(text);
    }

    fn gap(&mut self, gap: Gap) {
        self.pending = self.pending.max(gap);
    }

    fn flush(&mut self, next: InlineStyle) {
        let gap = std::mem::take(&mut self.pending);
        let breaks = std::mem::take(&mut self.breaks);
        if breaks != 0 {
            // Keep leading and repeated authored breaks, never an incidental leading margin.
            // Block spacing can require a larger gap, but not another break on top of it.
            let floor = if gap == Gap::Paragraph && !self.out.text.is_empty()
                && !self.out.text.ends_with('\n') { 2 } else { 0 };
            let count = breaks.max(floor);
            if count > MAX_BYTES - self.out.text.len() {
                self.over_limit = true;
            } else {
                self.out.text.extend(std::iter::repeat_n('\n', count));
            }
            return;
        }
        let Some(&last) = self.out.text.as_bytes().last() else { return };
        let sep = match gap {
            Gap::None => "",
            Gap::Space if html_space(last) => "",
            Gap::Space => " ",
            Gap::Cell if matches!(last, b'\n' | b'\t') => "",
            Gap::Cell => "\t",
            Gap::Line if last == b'\n' => "",
            Gap::Line => "\n",
            Gap::Paragraph if self.out.text.ends_with("\n\n") => "",
            Gap::Paragraph if last == b'\n' => "\n",
            Gap::Paragraph => "\n\n",
        };
        // Whitespace between like styles belongs to the adjacent run. Leaving
        // it unstyled would allocate one span per word in a long bold section.
        let style = if gap == Gap::Space
            && self
                .out
                .spans
                .last()
                .is_some_and(|s| s.end == self.out.text.len() && s.style == next)
        {
            next
        } else {
            InlineStyle::default()
        };
        self.run(sep, style);
    }

    fn text(&mut self, text: &str, fmt: Format) {
        if fmt.hidden || self.over_limit {
            return;
        }
        if let Some(visible) = &mut self.witness {
            // Normalizing layout whitespace preserves every non-whitespace
            // scalar. Hidden text never reaches this point.
            *visible = *visible || !text.trim().is_empty();
            return;
        }
        let mut ink = fmt.ink();
        if self.link.as_ref().is_some_and(|link| link.underline) { ink |= InlineStyle::UNDERLINE; }
        match fmt.space {
            WhiteSpace::Preserve => {
                self.flush(ink);
                self.run(text, ink);
            }
            WhiteSpace::Collapse => self.collapsed(text, ink),
            WhiteSpace::PreserveBreaks => {
                // HTML tokenization has normalized source CRLF. Like the Android text view,
                // preserve LF itself, not adjacent collapsible padding (including across tags).
                for line in text.split_inclusive('\n') {
                    if let Some(words) = line.strip_suffix('\n') {
                        self.collapsed(words, ink);
                        if self.pending == Gap::Space { self.pending = Gap::None; }
                        self.flush(ink);
                        self.run("\n", ink);
                        if self.over_limit { return; }
                    } else {
                        self.collapsed(line, ink);
                    }
                }
            }
        }
    }

    fn collapsed(&mut self, text: &str, style: InlineStyle) {
        // An ordinary space between two words already has its final value
        // and style. Copy it with the surrounding text. Delay edge spaces
        // so the next tag, token or structural gap still controls their style.
        let mut rest = text;
        let mut scan = 0;
        while let Some(offset) = rest.as_bytes()[scan..].iter().position(|&b| html_space(b)) {
            let space = scan + offset;
            let tail = &rest.as_bytes()[space..];
            if space > 0 && tail[0] == b' ' && tail.get(1).is_some_and(|&b| !html_space(b)) {
                // The scan can resume inside a UTF-8 scalar. The output slices still end at ASCII whitespace.
                scan = space + 2;
                continue;
            }
            if space > 0 {
                self.flush(style);
                self.run(&rest[..space], style);
                if self.over_limit { return; }
            }
            self.gap(Gap::Space);
            let Some(word) = tail.iter().position(|&b| !html_space(b)) else { return };
            rest = &rest[space + word..];
            scan = 0;
        }
        if !rest.is_empty() {
            self.flush(style);
            self.run(rest, style);
        }
    }

    fn finish_link(&mut self) {
        let Some(open) = self.link.take() else { return };
        let range = &self.out.text[open.start..];
        // Pending inter-block or preceding-word gaps belong to neither link.
        let left = range.trim_start_matches(|c| matches!(c, ' ' | '\r' | '\n' | '\t' | '\x0c'));
        let label = left.trim_end_matches(|c| matches!(c, ' ' | '\r' | '\n' | '\t' | '\x0c'));
        if !label.is_empty() {
            let start = open.start + range.len() - left.len();
            self.href_bytes += open.target.len();
            self.out.links.push(ReaderLink { start, end: start + label.len(), target: open.target });
        }
    }

    fn pop_to(&mut self, index: usize) {
        if self.link.as_ref().is_some_and(|l| l.depth >= index) { self.finish_link(); }
        while self.stack.len() > index {
            let frame = self.stack.pop().unwrap();
            if !frame.fmt.hidden {
                self.gap(frame.end);
            }
        }
    }

    // Recognize common optional end tags in generated lists/tables. Never
    // implicitly close a hidden subtree or cross its containing table/list.
    fn close_optional(&mut self, names: &[&str], stop: &[&str]) {
        for (idx, frame) in self.stack.iter().enumerate().rev() {
            let n = frame.name.as_ref();
            if names.contains(&n) {
                self.pop_to(idx);
                return;
            }
            if frame.fmt.hidden || stop.contains(&n) {
                return;
            }
        }
    }

    fn start(&mut self, tag: Tag) -> TokenSinkResult<()> {
        let name = tag.name.as_ref();
        if self.stack.last().is_some_and(|f| &*f.name == "head")
            && !matches!(
                name,
                "base" | "link" | "meta" | "title" | "style" | "script" | "template" | "noscript"
            )
        {
            self.stack.pop();
        }
        // These in-body start tags close a directly open paragraph. Only pop
        // the paragraph itself: unclosed inline formatting has separate HTML
        // reconstruction rules, and an intervening hidden subtree must stay inert.
        // Table handling depends on quirks mode; it isn't an unconditional close.
        if self.stack.last().is_some_and(|f| &*f.name == "p") && matches!(name,
            "address" | "article" | "aside" | "blockquote" | "center" | "dd" | "details" | "dialog"
            | "dir" | "div" | "dl" | "dt" | "fieldset" | "figcaption" | "figure" | "footer"
            | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "header" | "hgroup" | "hr" | "li"
            | "listing" | "main" | "menu" | "nav" | "ol" | "pre" | "search" | "section"
            | "summary" | "ul"
        ) {
            self.pop_to(self.stack.len() - 1);
        }
        match name {
            "li" => self.close_optional(&["li"], &["ol", "ul"]),
            "tr" => self.close_optional(&["tr"], &["table"]),
            "th" | "td" => self.close_optional(&["td", "th"], &["tr", "table"]),
            "p" => self.close_optional(&["p"], &["td", "th", "body"]),
            _ => {}
        }
        let parent = self.format();
        let mut fmt = parent;
        if matches!(name, "pre" | "listing") {
            self.ignore_initial_lf = true;
            fmt.space = WhiteSpace::Preserve;
        }
        fmt.hidden |= hidden(name)
            || attr(&tag, "hidden").is_some()
            || attr(&tag, "aria-hidden").is_some_and(|a| a.trim().eq_ignore_ascii_case("true"));
        if !fmt.hidden && name == "a" && self.witness.is_none() {
            // HTML anchors cannot nest. A visible new anchor ends an open link,
            // including when the new anchor has no supported destination.
            self.finish_link();
            if self.out.links.len() < MAX_LINKS {
                if let Some(target) = attr(&tag, "href").and_then(|href| web_target(href).or_else(|| mailto_target(href)))
                    .filter(|t| self.href_bytes + t.len() <= MAX_HREF_BYTES)
                {
                    self.link = Some(OpenLink {
                        underline: false, depth: self.stack.len(), start: self.out.text.len(), target: target.to_owned(),
                    });
                }
            }
        }
        if !fmt.hidden {
            match name {
                "strong" | "b" | "th" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" => fmt.bold = true,
                "em" | "i" | "cite" => fmt.italic = true,
                "code" | "kbd" | "samp" | "pre" | "listing" | "tt" => fmt.mono = true,
                _ => {}
            }
            // A descendant cannot erase decoration lines painted by an ancestor.
            let anchor = if name == "a" { self.link.as_mut() } else { None };
            let mut local = match name {
                "a" if anchor.is_some() => InlineStyle::UNDERLINE,
                "s" | "del" | "strike" => InlineStyle::STRIKE,
                "u" | "ins" => InlineStyle::UNDERLINE,
                _ => InlineStyle::default(),
            };
            if let Some(css) = attr(&tag, "style") {
                inline_format(css, parent, &mut fmt, &mut local);
            }
            if let Some(anchor) = anchor {
                // Follow the renderer's anchor default and local CSS resets.
                // Tie that underline to the actual live link, not its stack
                // frame: a nested anchor can end it before the frame closes.
                anchor.underline = local.contains(InlineStyle::UNDERLINE);
                if local.contains(InlineStyle::STRIKE) { fmt.additive |= InlineStyle::STRIKE; }
            } else {
                fmt.additive |= local;
            }
        }
        let mut end = boundary(name);
        if !fmt.hidden {
            self.gap(end);
            if name == "blockquote" { fmt.additive |= InlineStyle::QUOTE; }
            match name {
                "br" => {
                    self.breaks += 1;
                    self.gap(if self.pending >= Gap::Line { Gap::Paragraph } else { Gap::Line });
                }
                "hr" => self.gap(Gap::Line),
                "td" | "th" => end = Gap::Cell,
                "img" => self.image(&tag, fmt),
                "li" => {
                    let mut ordinal = None;
                    if let Some(list) = self
                        .stack
                        .iter_mut()
                        .rev()
                        .find(|s| matches!(s.name.as_ref(), "ul" | "ol"))
                    {
                        if &*list.name == "ol" {
                            let n = attr(&tag, "value")
                                .and_then(|s| s.trim().parse().ok())
                                .unwrap_or(list.ordinal);
                            list.ordinal = n.saturating_add(1);
                            ordinal = Some(n);
                        }
                    }
                    // List markers are visible even when the item itself is empty.
                    if let Some(n) = ordinal {
                        self.text(&n.to_string(), fmt);
                        self.text(".", fmt);
                    } else {
                        self.text("•", fmt);
                    }
                    self.gap(Gap::Space);
                }
                _ => {}
            }
        }
        if !void(name) && !(tag.self_closing && matches!(name, "svg" | "math")) {
            if self.stack.len() == MAX_DEPTH {
                self.over_limit = true;
                return TokenSinkResult::Continue;
            }
            let ordinal = if name == "ol" {
                attr(&tag, "start")
                    .and_then(|s| s.trim().parse().ok())
                    .unwrap_or(1)
            } else {
                0
            };
            let raw = match name {
                "title" | "textarea" => Some(RawKind::Rcdata),
                "style" | "iframe" | "xmp" | "noembed" | "noframes" => Some(RawKind::Rawtext),
                "script" => Some(RawKind::ScriptData),
                _ => None,
            };
            self.stack.push(Frame {
                name: tag.name,
                fmt,
                end,
                ordinal,
            });
            if let Some(kind) = raw {
                return TokenSinkResult::RawData(kind);
            }
        }
        TokenSinkResult::Continue
    }
}

struct Sink(RefCell<Projection>);

impl TokenSink for Sink {
    type Handle = ();
    fn process_token(&self, token: Token, _: u64) -> TokenSinkResult<()> {
        let mut p = self.0.borrow_mut();
        if !p.over_limit {
            // Tokenizer diagnostics aren't DOM tokens. Comments and intervening tags are.
            if matches!(token, Token::ParseError(_)) { return TokenSinkResult::Continue; }
            let skip_lf = std::mem::take(&mut p.ignore_initial_lf);
            match token {
                Token::TagToken(tag) if tag.kind == TagKind::StartTag => return p.start(tag),
                Token::TagToken(tag) => {
                    if let Some(i) = p.stack.iter().rposition(|f| f.name == tag.name) {
                        p.pop_to(i);
                    }
                }
                Token::CharacterTokens(text) => {
                    let fmt = p.format();
                    let text: &str = &text;
                    let text = if skip_lf { text.strip_prefix('\n').unwrap_or(text) } else { text };
                    if !text.is_empty() { p.text(text, fmt); }
                }
                Token::NullCharacterToken => {
                    let fmt = p.format();
                    p.text("\u{fffd}", fmt);
                }
                _ => {}
            }
        }
        TokenSinkResult::Continue
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preformatted_opening_drops_only_the_immediate_html_newline() {
        for tag in ["pre", "listing"] {
            for (source, expected) in [("\nA", "A"), ("\r\nA", "A"), ("&#10;A", "A"), ("\n\nA", "\nA"),
                ("<!--x-->\nA", "\nA"), ("<b></b>\nA", "\nA"), (" \nA", " \nA")] {
                let input = format!("<{tag}>{source}<a href='https://x.invalid/'>é</a></{tag}>");
                let doc = project(&input).unwrap();
                assert_eq!(doc.text, format!("{expected}é"));
                assert_eq!(doc.link_index_at(expected.len()), Some(0));
                assert_eq!(check(&input), Ok(()));
            }
        }
        // A CSS declaration preserves whitespace but does not change HTML token consumption.
        assert_eq!(project("<div style='white-space:pre'>\nA</div>").unwrap().text, "\nA");
        let input = format!("{}<pre>\nA</pre>", " ".repeat(8192 - 5));
        assert_eq!(project(&input).unwrap().text, "A");
    }

    #[test]
    fn newsletter_preheader_entities_and_unicode() {
        let doc = project("<head><title>x</title><body><div style='DISPLAY: none !important'>Preview</div><p>Hello <b>Zoë</b> &amp; Lee&nbsp;💌</p>").unwrap();
        assert_eq!(doc.text, "Hello Zoë & Lee\u{a0}💌");
        assert_eq!(doc.spans.len(), 1);
        let s = &doc.spans[0];
        assert_eq!(&doc.text[s.start..s.end], "Zoë");
        assert_eq!(s.style, InlineStyle::BOLD);
    }

    #[test]
    fn receipt_rows_and_optional_ends() {
        let doc = project("<table><tr><td>Order<td>42<tr><td>Total<td>$9</table>").unwrap();
        assert_eq!(doc.text, "Order\t42\nTotal\t$9");
    }

    #[test]
    fn messages_preserve_pre_and_skip_decorative_images() {
        let doc=project("<p>Build<br>failed</p><pre> x  = 1\n y</pre><img src='https://invalid.invalid/t' alt=''>").unwrap();
        assert_eq!(doc.text, "Build\nfailed\n\n x  = 1\n y");
    }

    #[test]
    fn composed_html_preserves_indents_and_non_outlook_call_to_action() {
        let doc = project(concat!(
            "<div style='white-space:PRE-WRAP'>first\n  second</div>",
            "<!--[if mso]><a>Outlook link</a><![endif]-->",
            "<a style='mso-hide:all'>View receipt</a>"
        ))
        .unwrap();
        assert_eq!(doc.text, "first\n  second\nView receipt");
    }

    #[test]
    fn pre_line_inherits_across_links_and_keeps_blank_lines_without_horizontal_padding() {
        let doc = project(concat!("<div style='white-space:Pre-Line !important;white-space:normal'>",
            "  é \t\r\n \n  <a href='https://example.invalid'><b>票   A  \n  B</b></a>",
            "  <span style='white-space:normal'> C \n D </span>E\n</div>")).unwrap();
        assert_eq!(doc.text, "é\n\n票 A\nB C D E\n");
        let [link] = doc.links.as_slice() else { panic!("one authored link") };
        assert_eq!(&doc.text[link.start..link.end], "票 A\nB");
        assert!(doc.runs().any(|(s, style)| s == "票 A\nB" && style.contains(InlineStyle::BOLD)));
    }

    #[test]
    fn pre_line_handles_split_tokens_and_overrides_pre_without_changing_its_siblings() {
        let head = "<pre><span style='white-space:pre-line'>";
        let text = "x".repeat(8191 - head.len());
        let html = format!("{head}{text}\r\n\t y\n </span>  z</pre>");
        assert_eq!(project(&html).unwrap().text, format!("{text}\ny\n  z"));
        assert!(check(&html).is_ok());
        assert!(check("<span style='white-space:pre-line'> \n\t \n</span>").is_err());
    }

    #[test]
    fn native_generic_family_inherits_and_resets_without_changing_link_offsets() {
        let doc = project(concat!(
            "<code style='font-family:sans-serif'>a</code>",
            "<b style='FONT-FAMILY:MoNoSpAcE !important;font-family:sans-serif'>",
            "é<a href='https://example.invalid/A'>連</a>",
            "<i style='font-family:sans-serif'>b<kbd style='font-family:inherit'>c</kbd></i>",
            "<span style='font-family:unset'>d</span></b>z")).unwrap();
        let b = InlineStyle::BOLD;
        let m = InlineStyle::MONOSPACE;
        assert_eq!(doc.runs().collect::<Vec<_>>(), [
            ("a", InlineStyle::default()), ("é", b | m), ("連", b | m | InlineStyle::UNDERLINE),
            ("bc", b | InlineStyle::ITALIC), ("d", b | m), ("z", InlineStyle::default()),
        ]);
        let [link] = doc.links.as_slice() else { panic!("one link"); };
        assert_eq!(&doc.text[link.start..link.end], "連");
        for unsupported in ["'monospace'", "sans-serif, monospace", "url(font)", "monospace !wrong"] {
            let doc = project(&format!("<span style=\"font-family:{unsupported}\">x</span>")).unwrap();
            assert!(doc.spans.is_empty(), "{unsupported}");
        }
    }

    #[test]
    fn raw_text_and_mismatched_tags_never_surface_source_code() {
        let doc = project(r#"<div>One<script>let fake = "</div><strong>hidden</b>";</script><style>.x::after { content: "</div><i>wrong</i>" }</style></b> two</div>"#).unwrap();
        assert_eq!(doc.text, "One two");
    }

    #[test]
    fn remote_images_only_supply_their_alt_text() {
        let doc=project("<script>const s='<b>wrong</b>'</script><iframe src='//tracker'><b>x</b></iframe><template>no</template><img src='file:///private' alt='Your receipt'><img src='//tracker'><p>Go <em><strong>now</strong></em></p>").unwrap();
        assert_eq!(doc.text, "Your receipt\n\nGo now");
        assert_eq!(
            doc.spans.last().unwrap().style,
            InlineStyle::BOLD | InlineStyle::ITALIC
        );
    }

    #[test]
    fn semantic_strike_and_nested_styles_keep_text_and_link_ranges() {
        let html = concat!("a<s>é</s><del><a href='https://x.invalid/q'><b>旧💌</b></a>",
            "<span style='text-decoration:none'>z</span></del><strike>x</strike>y",
            "<span hidden style='text-decoration-line:line-through'>hidden</span>");
        let doc = project(html).unwrap();
        assert_eq!(doc.text, "aé旧💌zxy");
        assert_eq!(doc.runs().collect::<Vec<_>>(), [
            ("a", InlineStyle::default()), ("é", InlineStyle::STRIKE),
            ("旧💌", InlineStyle::BOLD | InlineStyle::STRIKE | InlineStyle::UNDERLINE), ("zx", InlineStyle::STRIKE),
            ("y", InlineStyle::default()),
        ]);
        let link = doc.links.first().unwrap();
        assert_eq!(&doc.text[link.start..link.end], "旧💌");
        assert!(doc.link_at(link.end).is_none());
        assert_eq!(check(html), Ok(()));
    }

    #[test]
    fn local_decoration_is_ordered_and_does_not_reset_ancestor_lines() {
        for (css, expected) in [
            ("text-decoration: none", InlineStyle::default()),
            ("text-decoration:solid red", InlineStyle::default()),
            ("text-decoration-line:underline", InlineStyle::UNDERLINE),
            ("TEXT-DECORATION: #cacaca WAVY underline LINE-THROUGH", InlineStyle::UNDERLINE | InlineStyle::STRIKE),
            ("text-decoration:none; text-decoration-line:line-through", InlineStyle::STRIKE),
            ("text-decoration:none !IMPORTANT; text-decoration:line-through", InlineStyle::default()),
            ("text-decoration:none!important; text-decoration:line-through !important", InlineStyle::STRIKE),
            ("text-decoration:none; text-decoration:line-throughly !important", InlineStyle::default()),
            ("text-decoration:none; text-decoration:line-through none", InlineStyle::default()),
            ("text-decoration:none; text-decoration-line:solid line-through", InlineStyle::default()),
            ("text-decoration:none; font-family:'x;text-decoration:line-through;y'", InlineStyle::default()),
            ("text-decoration:none; background:url(x;text-decoration:line-through;z)", InlineStyle::default()),
            ("text-decoration:none; /* x;text-decoration:line-through;y */ color:red", InlineStyle::default()),
        ] {
            let html = format!(r#"<del style="{css}">x</del>"#);
            let doc = project(&html).unwrap();
            assert_eq!(doc.runs().collect::<Vec<_>>(), [("x", expected)], "{css}");
        }
    }

    #[test]
    fn inherited_font_emphasis_resets_locally_and_resumes_after_the_element() {
        let bold = InlineStyle::BOLD;
        let italic = InlineStyle::ITALIC;
        let html = r#"<b style="font-style:italic">A<span style="font-weight:400">é<i style="FONT-STYLE:normal">票</i>💌</span>B</b><ins><tt>C</tt></ins>"#;
        assert_eq!(project(html).unwrap().runs().collect::<Vec<_>>(), [
            ("A", bold | italic), ("é", italic), ("票", InlineStyle::default()),
            ("💌", italic), ("B", bold | italic), ("C", InlineStyle::UNDERLINE | InlineStyle::MONOSPACE),
        ]);
        let overrides = r#"<b style="font-weight:inherit">X<i style="font-style:unset">Y</i></b><i>Z<b style="font-weight:initial">é</b></i>"#;
        assert_eq!(project(overrides).unwrap().runs().collect::<Vec<_>>(), [
            ("XY", InlineStyle::default()), ("Zé", italic),
        ]);
        for (css, expected) in [
            ("font-weight:600; font-style:oblique", bold | italic),
            ("font-weight:599.5; font-style:normal", InlineStyle::default()),
            ("font-weight:700!important; font-weight:normal; font-style:italic", bold | italic),
            ("font-weight:bold!important; font-weight:400 !IMPORTANT", InlineStyle::default()),
            ("font-style:italic!important; font-style:normal; font-weight:bold !bad", italic),
            ("font-weight:650; font-weight:1001!important; font-style:normal !unknown", bold),
        ] {
            let message = format!(r#"<span style="{css}">text</span>"#);
            assert_eq!(project(&message).unwrap().runs().collect::<Vec<_>>(), [("text", expected)], "{css}");
        }
    }

    #[test]
    fn strike_budget_matches_admission_and_no_readable_body() {
        let message = "<s>A</s>.".repeat(MAX_SPANS);
        assert_eq!(project(&message).unwrap().spans.len(), MAX_SPANS);
        assert_eq!(check(&message), Ok(()));
        let overflow = message + "<s>B</s>";
        assert_eq!(project(&overflow), Err(LIMIT));
        assert_eq!(check(&overflow), Err(LIMIT));
        for html in ["<s></s>", "<del> &nbsp; </del>", "<strike hidden>no</strike>"] {
            assert_eq!(project(html), Err("No readable message body"));
            assert_eq!(check(html), Err("No readable message body"));
        }
    }

    #[test]
    fn authored_line_breaks_survive_in_visible_text_and_link_ranges() {
        let doc = project("<br><br>é<br> <br><span hidden><br></span><br><a href='https://example.invalid'><b>✉</b></a><br><br>").unwrap();
        assert_eq!(doc.text, "\n\né\n\n\n✉");
        assert_eq!(doc.links.len(), 1);
        assert_eq!(&doc.text[doc.links[0].start..doc.links[0].end], "✉");
        assert_eq!(doc.spans.len(), 1);
        assert_eq!(&doc.text[doc.spans[0].start..doc.spans[0].end], "✉");
        assert_eq!(project("<pre>one\n<br>two</pre>").unwrap().text, "one\n\ntwo");
        assert_eq!(project("<p>one</p><p>two</p>").unwrap().text, "one\n\ntwo");
        assert!(check("<br><br><br>").is_err());
    }

    #[test]
    fn list_and_inert_hidden_subtrees() {
        let doc=project("<ol start='4'><li>Four<li>Five<span hidden>Not me</span></ol><img aria-hidden='true' alt='noise'>").unwrap();
        assert_eq!(doc.text, "4. Four\n5. Five");
    }

    #[test]
    fn strings_of_words_preserve_style_across_whitespace_and_token_edges() {
        let mut p = Projection::default();
        let bold = Format { bold: true, ..Format::default() };
        p.text("  Café du ", bold);
        p.text(" matin  déjà\t servi ", bold);
        p.text("à la carte ", Format::default());
        p.gap(Gap::Cell);
        p.text("  💌 ok ", bold);
        assert_eq!(p.out.text, "Café du matin déjà servi à la carte\t💌 ok");
        assert_eq!(p.out.runs().collect::<Vec<_>>(), [
            ("Café du matin déjà servi", InlineStyle::BOLD),
            (" à la carte\t", InlineStyle::default()),
            ("💌 ok", InlineStyle::BOLD),
        ]);
    }

    #[test]
    fn long_styled_paragraph_coalesces_across_words_and_tokenizer_chunks() {
        let message = "some words ".repeat(20_000);
        let doc = project(&format!("<b>{message}</b>")).unwrap();
        assert_eq!(doc.text, message.trim_end());
        assert_eq!(doc.spans.len(), 1);
        assert_eq!(doc.spans[0].end, doc.text.len());
    }

    #[test]
    fn authored_links_cover_visible_utf8_and_decode_href_entities() {
        let doc = project("<p>Pré <a href='HTTPS://example.invalid:8443/report?a=1&amp;b=2'> <b>réçu</b><br>2026 </a> après").unwrap();
        assert_eq!(doc.text, "Pré réçu\n2026 après");
        let link = doc.links.first().unwrap();
        assert_eq!(&doc.text[link.start..link.end], "réçu\n2026");
        assert_eq!(link.target, "HTTPS://example.invalid:8443/report?a=1&b=2");
        assert_eq!(doc.link_at(link.start + 2), Some(link));
        assert!(doc.link_at(link.start - 1).is_none());
        assert!(doc.link_at(link.end).is_none());

        let doc = project("<a href='http://[::1]:8080?key'><img src='//irrelevant' alt='α'></a><a href='https://example.invalid/#b'><i>β").unwrap();
        assert_eq!(doc.text, "αβ");
        assert_eq!(doc.links.len(), 2);
        assert_eq!(doc.link_at(1).unwrap().target, "http://[::1]:8080?key");
        assert_eq!(doc.link_at(2).unwrap().target, "https://example.invalid/#b");
        assert!(doc.link_at(doc.text.len()).is_none());
    }

    #[test]
    fn hidden_empty_and_nested_anchors_do_not_leak_or_overlap() {
        let doc = project(concat!(
            "<a href='https://x.invalid/o'>A<span hidden><a href='https://x.invalid/h'>hidden</a></span>B",
            "<a href='https://x.invalid/i'> C</a> D</a>",
            "<a href='https://x.invalid/e'> <img src='//ignored'></a>",
            "<a href='https://x.invalid/ok'> E<a href='/relative'>F</a>G",
        )).unwrap();
        let labels: Vec<_> = doc.links.iter().map(|l| &doc.text[l.start..l.end]).collect();
        assert_eq!(doc.text, "AB C D EFG");
        assert_eq!(labels, ["AB", "C", "E"]);
    }

    #[test]
    fn anchor_decoration_tracks_the_accepted_destination_and_local_css() {
        let doc = project(concat!(
            "<a href='https://a.invalid'><b>é</b><a href='/unknown'>X</a>Y</a>",
            "<a href='mailto:me@example.invalid' style='text-decoration:none'>写</a>",
            "<a href='https://c.invalid' style='text-decoration:line-through'>C</a>",
            "<u><a href='https://d.invalid' style='text-decoration:none'>D</a></u>",
            "<a href='https://e.invalid'><span style='text-decoration:none'>E</span></a>!",
        )).unwrap();
        assert_eq!(doc.runs().collect::<Vec<_>>(), [
            ("é", InlineStyle::BOLD | InlineStyle::UNDERLINE), ("XY写", InlineStyle::default()),
            ("C", InlineStyle::STRIKE), ("DE", InlineStyle::UNDERLINE), ("!", InlineStyle::default()),
        ]);
        let labels: Vec<_> = doc.links.iter().map(|l| &doc.text[l.start..l.end]).collect();
        assert_eq!(labels, ["é", "写", "C", "D", "E"]);
    }

    #[test]
    fn unsupported_destinations_remain_readable_and_plain_text_is_not_linkified() {
        for href in ["/report", "//example.invalid/report", "file:///report", "mailto://example.invalid/address",
            "x-mailto:p@example.invalid", "mailto&#10;:p@example.invalid", "mailto:p&#x202e;@example.invalid",
            "https:///receipt", "https://:443", "https://example.invalid:65536/",
            "https://example.invalid/a&#10;b", "https://example.invalid/&#x2067;t",
            "https://example.invalid/&#x202e;t"] {
            let doc = project(&format!("<a href='{href}'><b>Read receipt</b></a>")).unwrap();
            assert_eq!(doc.text, "Read receipt");
            assert!(doc.links.is_empty(), "{href:?}");
            assert_eq!(doc.spans[0].style, InlineStyle::BOLD);
        }
        let plain = ReaderDocument::from_plain("https://example.invalid/é");
        assert!(plain.links.is_empty());
    }

    #[test]
    fn explicit_mailto_keeps_authored_bytes_for_draft_admission_only() {
        let doc = project(concat!(
            "<base href='mailto:base@example.invalid'><a href='relative'>é</a> ",
            "<a href=' MAILTO:p%2Btag@example.invalid?subject=R%C3%A9&amp;body=A%0D%0AB '><b>写💌</b></a>",
            "<a style='display:none' href='mailto:hidden@example.invalid'>hidden</a>",
            "<a href='https://site.invalid/mailto:p'>web</a>",
        )).unwrap();
        assert_eq!(doc.text, "é 写💌web");
        assert_eq!(doc.links.len(), 2);
        let link = &doc.links[0];
        assert_eq!((link.start, link.end), (3, 10));
        assert_eq!(&doc.text[link.start..link.end], "写💌");
        assert_eq!(link.mailto_target(), Some("MAILTO:p%2Btag@example.invalid?subject=R%C3%A9&body=A%0D%0AB"));
        assert_eq!(link.web_target(), None);
        assert_eq!(doc.links[1].mailto_target(), None);
        let long = format!("mailto:{}", "é".repeat(MAX_HREF / 2));
        assert!(project(&format!("<a href='{long}'>write</a>")).unwrap().links.is_empty());
        assert!(ReaderDocument::from_plain("mailto:p@example.invalid").links.is_empty());
    }

    #[test]
    fn exceeding_link_budgets_keeps_body_text_and_other_eligible_links() {
        let empty = "<a href='https://x.invalid/e'></a>".repeat(MAX_LINKS + 1);
        let many = "<a href='https://x.invalid/m'>m</a>".repeat(MAX_LINKS + 3);
        let doc = project(&(empty + &many + "<strong>end</strong>")).unwrap();
        assert_eq!(doc.links.len(), MAX_LINKS);
        assert_eq!(doc.text.len(), MAX_LINKS + 6);
        assert_eq!(doc.spans.last().unwrap().style, InlineStyle::BOLD);
        assert!(doc.link_at(MAX_LINKS).is_none());

        let long = "https://x.invalid/".to_owned() + &"q".repeat(3890);
        let n = MAX_HREF_BYTES / long.len();
        let msg = format!("<a href='{long}'>L</a>").repeat(n+1);
        let oversized = "https://x.invalid/".to_owned() + &"Q".repeat(MAX_HREF);
        let doc = project(&format!("{msg}<a href='{oversized}'>X</a><a href='http://x'>s</a>")).unwrap();
        assert_eq!(doc.links.len(), n+1);
        assert_eq!(doc.text, "L".repeat(n+1) + "Xs");
        assert!(doc.link_at(n).is_none());
        assert_eq!(doc.link_at(n+2).unwrap().target, "http://x");
    }

    #[test]
    fn rejects_empty_and_bounded_input_without_partial_render() {
        assert!(project("<style>.hide{display:none}</style>").is_err());
        assert!(project(&"x".repeat(MAX_BYTES + 1)).is_err());
        assert!(project(&("<div>".repeat(MAX_DEPTH + 1) + "ignored")).is_err());
    }
}
