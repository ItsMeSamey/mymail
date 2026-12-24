//! Projection of an already sanitized reader document. The parser
//! supplies decoded attribute values, never output markup. Preserve the original
//! spelling, whitespace, comments and inert text between disjoint source edits.
use alloc::{collections::BTreeMap, format, string::String, vec::Vec};
use core::{cell::{Cell, RefCell}, ops::Range};
use html5ever::{
    buffer_queue::BufferQueue, tendril::StrTendril, tokenizer::{
        states::RawKind, Tag, TagKind, Token, TokenSink, TokenSinkResult, Tokenizer,
    }, TokenizerResult,
};

const HEADER: &str = concat!(
    "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src cid:; ",
    "style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-src 'none'; object-src 'none'\"><style>",
);
const LIMIT: usize = 384 * 1024;
const MAX_DATA: usize = 8 * 1024 * 1024 * 4 / 3 + 128;
type Visit<'a> = dyn FnMut(Option<&str>, i32) -> Option<bool> + 'a;

fn attr<'a>(tag: &'a Tag, name: &str) -> Option<&'a str> {
    tag.attrs.iter().find(|a| a.name.local.as_ref() == name).map(|a| &*a.value)
}
fn starts(value: &str, prefix: &str) -> bool {
    value.get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
}
fn white(ch: char) -> bool {
    ch.is_whitespace() && ch != '\u{85}' || matches!(ch, '\u{1c}'..='\u{1f}')
}
fn radius(css: &str) -> bool {
    css.encode_utf16().take(1025).count() <= 1024 && !css.contains(['"', '\'', '(', '\\', '/']) &&
    css.split(';').filter_map(|v| v.split_once(':')).any(|(name, _)| {
        let name = name.trim_matches(|c: char| c.is_ascii_whitespace());
        ["border-radius", "border-top-left-radius", "border-top-right-radius", "border-bottom-left-radius",
         "border-bottom-right-radius", "border-start-start-radius", "border-start-end-radius",
         "border-end-start-radius", "border-end-end-radius"].iter().any(|s| name.eq_ignore_ascii_case(s))
    })
}

#[derive(Default)]
struct Sites {
    src: Option<Range<usize>>,
    style: Option<usize>,
    insert: usize,
}

// Only locate offsets. Require the HTML5 token's name, order and cardinality,
// so duplicate attributes, nested '<', broken quoting or ambiguous boundaries
// cannot lend a source range to another element. Never infer a URL from bytes.
fn sites(raw: &str, origin: usize, tag: &Tag) -> Option<Sites> {
    let mut tail = raw.strip_prefix('<')?.strip_suffix('>')?;
    let end = origin + raw.len() - 1;
    let name: &str = tag.name.as_ref();
    if tail.contains(['<', '\0']) || !starts(tail, name) { return None; }
    tail = &tail[name.len()..];
    fn space(c: char) -> bool { matches!(c, ' ' | '\n' | '\t' | '\r' | '\x0c') }
    let mut sites = Sites::default();
    for a in &tag.attrs {
        let key: &str = a.name.local.as_ref();
        if !tail.starts_with(space) { return None; }
        tail = tail.trim_start_matches(space);
        if !starts(tail, key) { return None; }
        tail = &tail[key.len()..];
        let Some(rest) = tail.trim_start_matches(space).strip_prefix('=') else { continue; };
        tail = rest.trim_start_matches(space);
        let quoted = tail.starts_with(['"', '\'']);
        let mut start = end - tail.len();
        let value = if quoted {
            let q = tail.as_bytes()[0] as char;
            let (value, rest) = tail[1..].split_once(q)?;
            tail = rest;
            start += 1;
            value
        } else {
            let (value, rest) = tail.split_at(tail.find(space).unwrap_or(tail.len()));
            if value.is_empty() || value.contains(['"', '\'', '=', '\x60']) { return None; }
            tail = rest;
            value
        };
        match key {
            "src" if !value.is_empty() => sites.src = Some(start..start + value.len()),
            "style" if quoted => sites.style = Some(start + value.len()),
            _ => {}
        }
    }
    tail = tail.trim_start_matches(space);
    if tail != (if tag.self_closing { "/" } else { "" }) { return None; }
    sites.insert = end - tail.len();
    Some(sites)
}

fn paint(css: &str, legacy: Option<&str>, sheet: bool) -> i32 {
    if legacy.is_none() && !css.as_bytes().windows(10).any(|s| s.eq_ignore_ascii_case(b"background")) {
        return 0;
    }
    let units = |s: &str| s.encode_utf16().collect::<Vec<_>>();
    crate::reader_css::paper_evidence(&units(css), legacy.map(units).as_deref(), sheet)
}

#[derive(Default)]
struct Paper {
    text: u64,
    largest: u64,
    unpaired: bool,
    tables: Vec<Option<u64>>,
    sheet: Option<String>,
}
impl Paper {
    fn open(&mut self, tag: &Tag, name: &str) {
        if self.unpaired { return; }
        let legacy = attr(tag, "bgcolor").filter(|_| attr(tag, "text").is_none());
        let evidence = paint(attr(tag, "style").unwrap_or(""), legacy, false);
        if evidence < 0 || attr(tag, "background").is_some() {
            self.unpaired = true;
        } else if name == "table" {
            let eligible = evidence > 0 && ["data-email-reader-ink", "data-email-reader-white-paper",
                "data-email-reader-neutral"].iter().all(|a| attr(tag, a).is_none());
            self.tables.push(eligible.then_some(self.text));
        } else if name == "style" { self.sheet = Some(String::new()); }
    }
    fn close(&mut self, name: &str) {
        if name == "table" {
            if let Some(Some(start)) = self.tables.pop() { self.largest = self.largest.max(self.text - start); }
        } else if name == "style" && self.sheet.take().is_some_and(|css| paint(&css, None, true) < 0) {
            self.unpaired = true;
        }
    }
    fn owns_canvas(&self) -> bool {
        !self.unpaired && self.sheet.is_none() && self.tables.is_empty() &&
            self.text > 0 && self.largest * 10 >= self.text * 9
    }
}

enum Edit { Markup(String), Picture(i32, bool) }
#[derive(Default)]
struct Plan {
    previous: usize,
    head: usize,
    root: Option<usize>,
    started: bool,
    shadow: Vec<html5ever::LocalName>,
    raw: bool,
    paper: Paper,
    sources: BTreeMap<String, i32>,
    edits: Vec<(Range<usize>, Edit)>,
    pictures: usize,
    alternatives: usize,
    can_mark: bool,
    failed: bool,
}

impl Plan {
    fn image(&mut self, tag: &Tag, span: Range<usize>, visit: &mut Visit<'_>) {
        if self.pictures >= 4096 { return; }
        let Some(source) = attr(tag, "src") else { return; };
        let remote = starts(source, "https:");
        let index = if let Some(&index) = self.sources.get(source) { index } else {
            if !remote && !starts(source, "cid:") && !(["data:image/png;base64,", "data:image/jpeg;base64,",
                "data:image/gif;base64,", "data:image/webp;base64,", "data:image/avif;base64,"]
                .iter().any(|kind| starts(source, kind)) &&
                source.encode_utf16().take(MAX_DATA + 1).count() <= MAX_DATA) { return; }
            let index = self.sources.len() as i32;
            match visit(Some(source), index) {
                Some(true) => { self.sources.insert(source.into(), index); }
                Some(false) => return,
                None => { self.failed = true; return; }
            }
            index
        };
        let mark = self.can_mark && self.alternatives < 128 && remote &&
            attr(tag, "alt").is_some_and(|s| !s.trim_matches(white).is_empty()) &&
            attr(tag, "style").is_some_and(radius);
        self.alternatives += usize::from(mark);
        self.pictures += 1;
        self.edits.push((span, Edit::Picture(index, mark)));
    }
    fn start(&mut self, tag: &Tag, html: &str, begin: usize, end: usize, visit: &mut Visit<'_>) {
        let name: &str = tag.name.as_ref();
        self.paper.open(tag, name);
        let ink = attr(tag, "data-email-reader-canvas-ink").filter(|s| s.len() == 9 &&
            s.starts_with('#') && s[1..].bytes().all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f')));
        let leading = !self.started;
        if name != "html" { self.started = true; }
        if name != "img" && ink.is_none() && !(leading && matches!(name, "html" | "head")) { return; }
        let Some(raw) = html[begin..end].find('<').map(|i| &html[begin+i..end]) else { return; };
        let Some(site) = sites(raw, end - raw.len(), tag) else { return; };
        if leading && name == "html" && self.root.is_none() { self.root = Some(site.insert); }
        if leading && name == "head" { self.head = end; }
        if let Some(ink) = ink {
            if let Some(i) = site.style {
                self.edits.push((i..i, Edit::Markup(format!(";color:{ink} !important"))));
            } else if attr(tag, "style").is_none() {
                let i = site.insert;
                self.edits.push((i..i, Edit::Markup(format!(" style=\"color:{ink} !important\""))));
            }
        }
        if name == "img" {
            if let Some(span) = site.src { self.image(tag, span, visit); }
        }
    }
}

struct Scanner<'a> {
    html: &'a str,
    end: Cell<usize>,
    plan: RefCell<Plan>,
    visit: RefCell<&'a mut Visit<'a>>,
}
impl TokenSink for Scanner<'_> {
    type Handle = ();
    fn process_token(&self, token: Token, _: u64) -> TokenSinkResult<()> {
        use TokenSinkResult::{Continue, RawData};
        let mut plan = self.plan.borrow_mut();
        if plan.failed { return Continue; }
        match token {
            Token::TagToken(tag) => {
                let end = self.end.get();
                let begin = core::mem::replace(&mut plan.previous, end);
                let name: &str = tag.name.as_ref();
                if tag.kind == TagKind::EndTag {
                    plan.raw = false;
                    if plan.shadow.last() == Some(&tag.name) && name != "plaintext" {
                        plan.shadow.pop();
                    } else if plan.shadow.is_empty() { plan.paper.close(name); }
                    return Continue;
                }
                if matches!(name, "template" | "svg" | "math" | "select" | "plaintext") {
                    if !tag.self_closing || !matches!(name, "svg" | "math") {
                        plan.shadow.push(tag.name.clone());
                    }
                    return Continue;
                }
                if plan.shadow.is_empty() {
                    plan.start(&tag, self.html, begin, end, &mut **self.visit.borrow_mut());
                }
                match name {
                    "script" => { plan.raw = true; return RawData(RawKind::ScriptData); }
                    "title" | "textarea" => { plan.raw = true; return RawData(RawKind::Rcdata); }
                    "style" | "iframe" | "xmp" | "noscript" | "noembed" | "noframes" => {
                        plan.raw = true; return RawData(RawKind::Rawtext);
                    }
                    _ => {}
                }
            }
            Token::CharacterTokens(text) if plan.shadow.is_empty() => {
                if let Some(sheet) = &mut plan.paper.sheet {
                    // Evidence above 65,536 UTF-16 units is not admissible.
                    // Bound temporary storage even for a single giant style tag.
                    if sheet.len() + text.len() > 3 * 65536 { plan.paper.unpaired = true; }
                    else { sheet.push_str(&text); }
                }
                else if !plan.raw && !plan.paper.unpaired {
                    plan.paper.text += text.chars().filter(|&c| !white(c))
                        .map(|c| c.len_utf16() as u64).sum::<u64>();
                }
            }
            Token::CommentToken(_) | Token::DoctypeToken(_) => plan.previous = self.end.get(),
            _ => {}
        }
        Continue
    }
}

// Ordinary text and simple HTML have no picture handles, table canvas or
// local ink edits. Only skip tokenization for exact app-owned head shapes.
// Ambiguous markup always goes through the full scanner.
fn simple_head(html: &str) -> Option<usize> {
    if html.len() > LIMIT { return None; }
    let root = html.trim_start_matches(|c: char| c.is_ascii_whitespace());
    let after = ["<html>", "<html dir=\"auto\">", "<html data-email-reader>",
        "<html data-email-reader dir=\"auto\">"].iter().find_map(|prefix| root.strip_prefix(*prefix))?;
    let body = after.trim_start_matches(|c: char| c.is_ascii_whitespace()).strip_prefix("<head>")?;
    if body.split('<').any(|part| starts(part, "img") || starts(part, "table")) ||
        body.as_bytes().windows(b"data-email-reader-canvas-ink".len()).any(|s|
            s.eq_ignore_ascii_case(b"data-email-reader-canvas-ink")) {
        return None;
    }
    Some(html.len() - body.len())
}

/// The host supplies trusted reader CSS and a fresh per-binding UUID. Callbacks
/// poll cancellation (None,-1), authorize decoded sources (Some,index), and
/// alias approved blocked handles (None,index). No fetches happen here.
pub fn project(html: &str, css: &str, id: &str, blocked: bool, mut visit: impl FnMut(Option<&str>, i32) -> Option<bool>) -> Option<String> {
    if id.is_empty() || !id.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') { return None; }
    if let Some(head) = simple_head(html) {
        if !visit(None, -1)? { return None; }
        let mut result = String::with_capacity(html.len() + HEADER.len() + css.len() + 8);
        result.push_str(&html[..head]);
        result.push_str(HEADER);
        result.push_str(css);
        result.push_str("</style>");
        result.push_str(&html[head..]);
        return visit(None, -1)?.then_some(result);
    }
    let plan = Plan { can_mark: blocked && html.encode_utf16().take(LIMIT + 1).count() <= LIMIT, ..Plan::default() };
    let mut plan = {
        let parser = Tokenizer::new(Scanner {
            html, end: Cell::new(0), plan: RefCell::new(plan), visit: RefCell::new(&mut visit),
        }, Default::default());
        let queue = BufferQueue::default();
        // No lookahead past '>'. A '>' inside a quoted value does not emit a
        // tag token, so each tag callback sees its exact source end position.
        let mut at = 0;
        while at < html.len() {
            if !(parser.sink.visit.borrow_mut())(None, -1)? { return None; }
            let mut until = (at + 8192).min(html.len());
            while !html.is_char_boundary(until) { until -= 1; }
            while at < until {
                let end = html[at..until].find('>').map_or(until, |i| at + i + 1);
                parser.sink.end.set(end);
                queue.push_back(StrTendril::from_slice(&html[at..end]));
                while !matches!(parser.feed(&queue), TokenizerResult::Done) {}
                if parser.sink.plan.borrow().failed { return None; }
                at = end;
            }
        }
        parser.end();
        parser.sink.plan.take()
    };
    if plan.failed || !visit(None, -1)? { return None; }
    if let Some(i) = plan.root.filter(|_| plan.paper.owns_canvas()) {
        plan.edits.push((i..i, Edit::Markup(" data-email-extended-paper".into())));
    }
    drop(plan.sources);
    let rule = if plan.alternatives == 0 { String::new() }
        else { format!("img[src^=\"cid:{id}-b\"]{{border-radius:0!important}}") };
    let corrected = !rule.is_empty() && !html.contains(id) && !css.contains(id) && {
        let mut units = html.encode_utf16().count() as u64 + HEADER.len() as u64 + css.encode_utf16().count() as u64
            + rule.len() as u64 + "</style>".len() as u64;
        for (range, edit) in &plan.edits {
            units -= html[range.clone()].encode_utf16().count() as u64;
            units += match edit {
                Edit::Markup(s) => s.len(),
                Edit::Picture(index, mark) => {
                    let digits = (*index as u32).checked_ilog10().unwrap_or(0) as usize + 1;
                    "cid:-".len() + id.len() + 2 * usize::from(*mark) + digits
                }
            } as u64;
        }
        units <= LIMIT as u64
    };
    let mut output = String::new();
    output.try_reserve(html.len().checked_add(css.len())?).ok()?;
    let mut cursor = 0;
    let extra = if corrected { rule.as_str() } else { "" };
    plan.edits.push((plan.head..plan.head, Edit::Markup(format!("{HEADER}{css}{extra}</style>"))));
    plan.edits.sort_by_key(|(pos, _)| pos.start);
    for (range, edit) in plan.edits {
        output.push_str(html.get(cursor..range.start)?);
        match edit {
            Edit::Markup(s) => output.push_str(&s),
            Edit::Picture(index, mark) => {
                use core::fmt::Write;
                let prefix = if mark && corrected {
                    if !visit(None, index)? { return None; }
                    "b-"
                } else { "" };
                write!(output, "cid:{id}-{prefix}{index}").ok()?;
            }
        }
        cursor = range.end;
    }
    output.push_str(html.get(cursor..)?);
    visit(None, -1)?.then_some(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn simple_documents_keep_the_policy_and_never_skip_picture_or_canvas_edits() {
        let source = "<html data-email-reader dir=\"auto\">\n<head></head><body><pre>  a &amp; b</pre></body></html>";
        let head = simple_head(source).unwrap();
        let output = project(source, "p{}", "abc", false, |value, _| Some(value.is_none())).unwrap();
        assert_eq!(output, format!("{}{HEADER}p{{}}</style>{}", &source[..head], &source[head..]));
        for tag in ["<iMg src='cid:abc'>", "<TABLE>", "<p DATA-EMAIL-READER-CANVAS-INK='#ffffffff'>"] {
            assert_eq!(simple_head(&source.replace("<pre>", tag)), None);
        }
        assert!(project(source, "", "abc", false, |_, _| None).is_none());
    }

    #[test]
    fn untouched_shadow_and_malformed_ranges_cannot_register_images() {
        let inert = concat!(
            "<script>const x = '<img src=\"cid:script\">';</script>",
            "<textarea><img src='cid:text'></textarea>",
            "<template><img src='cid:template'></template>",
            "<!-- <img src='cid:comment'> -->",
            "<div onclick=\"f('<img src=cid:event>')\"></div>",
            "<img src='cid:first' SRC='https://other.invalid'>",
            "<img alt='<img src=cid:nested>' src='cid:outer'>",
            "<img src='../relative'><img src='http://blocked.invalid'>",
            "<img src='intent://blocked'><img src='file:///blocked'>",
            "<img src='data:image/svg+xml;base64,abcd'>",
        );
        let html = format!("{inert}<IMG alt='x > y' SRC='CID:a&amp;b' onerror='inert()'>");
        let mut hits = 0;
        let result = project(&html, "", "abc", false, |source, index| {
            if let Some(s) = source {
                assert_eq!((s, index), ("CID:a&b", 0));
                hits += 1;
            }
            Some(true)
        }).unwrap();
        assert_eq!(hits, 1);
        assert!(result.starts_with(HEADER));
        assert!(result.contains(inert));
        assert!(result.ends_with("<IMG alt='x > y' SRC='cid:abc-0' onerror='inert()'>"));
    }

    #[test]
    fn grant_aliases_come_only_after_url_approval_and_size_checks() {
        let img = "<img alt='x' style='border-radius:50%' src='https://remote.invalid'>";
        let mut aliases = 0;
        let mut allow = |s: Option<&str>, n| {
            if s.is_none() && n >= 0 { aliases += 1; }
            Some(true)
        };
        let corrected = project(img, "", "abc", true, &mut allow).unwrap();
        assert!(corrected.contains("src='cid:abc-b-0'"));
        let collision = project(img, "/*abc*/", "abc", true, &mut allow).unwrap();
        assert!(collision.contains("src='cid:abc-0'"));
        let large = project(img, &" ".repeat(LIMIT), "abc", true, &mut allow).unwrap();
        assert!(!large.contains("cid:abc-b"));
        assert_eq!(aliases, 1);
        assert!(project(img, "", "abc", true, |s, _| Some(s.is_none())).unwrap().ends_with(img));
        assert!(project(img, "", "abc", true, |_, _| None).is_none());
    }
}
