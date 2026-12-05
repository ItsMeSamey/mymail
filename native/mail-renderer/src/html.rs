//! HTML5 tree construction for the compact reader. html5ever decides where
//! nodes belong (including implied html/head/body/tbody). The compact arena
//! stores contiguous subtrees, so a repair that moves nodes needs the host.
use crate::node::{Attribute, ElementData, NodeData, Tree};
use html5ever::buffer_queue::BufferQueue;
use html5ever::tendril::StrTendril;
use html5ever::tokenizer::{TagKind, Token, TokenSink, TokenSinkResult, Tokenizer};
use html5ever::tree_builder::{ElementFlags, NodeOrText, QuirksMode, TreeBuilder, TreeSink};
use html5ever::{ExpandedName, QualName, TokenizerResult, ns};
use std::borrow::Cow;
use std::cell::{Cell, RefCell};

const MAX_HTML_BYTES: usize = 1024 * 1024;

pub(crate) fn parse(bytes: &[u8]) -> Option<(Tree, String)> {
    if bytes.len() > MAX_HTML_BYTES {
        return None;
    }
    let html = std::str::from_utf8(bytes).ok()?;
    // The two parsers' source normalization can differ on these inputs.
    if html.starts_with('\u{feff}') || html.contains(['\r', '\0']) {
        return None;
    }
    let builder = TreeBuilder::new(Sink::new(), Default::default());
    let tokenizer = Tokenizer::new(
        MailTokens {
            builder,
            closed: Cell::new(false),
        },
        Default::default(),
    );
    let input = BufferQueue::default();
    let mut rest = html;
    // Stop feeding promptly when a tree or policy bound is hit. Chunk
    // boundaries are Unicode boundaries, invisible to the HTML5 tokenizer.
    while !rest.is_empty() {
        let end = rest.floor_char_boundary(4096.min(rest.len()));
        input.push_back(StrTendril::from_slice(&rest[..end]));
        while !matches!(tokenizer.feed(&input), TokenizerResult::Done) {}
        if tokenizer.sink.builder.sink.declined.get() {
            return None;
        }
        rest = &rest[end..];
    }
    tokenizer.end();
    tokenizer.sink.builder.sink.finish()
}

// jsoup retains whitespace before head and after body in a different parent.
// Hand those exact token contexts back to it. The HTML5 tokenizer still owns
// entities, comments, quoting, raw text, and all element-name recognition.
struct MailTokens {
    builder: TreeBuilder<Handle, Sink>,
    closed: Cell<bool>,
}

impl TokenSink for MailTokens {
    type Handle = Handle;

    fn process_token(&self, token: Token, line: u64) -> TokenSinkResult<Handle> {
        let sink = &self.builder.sink;
        match &token {
            Token::TagToken(tag)
                if tag.kind == TagKind::EndTag && matches!(tag.name.as_ref(), "body" | "html") =>
            {
                self.closed.set(true)
            }
            Token::CharacterTokens(text)
                if self.closed.get()
                    || (sink.seen_quirks.get()
                        && !sink.has_head.get()
                        && text.starts_with([' ', '\t', '\n', '\x0c'])) =>
            {
                sink.declined.set(true)
            }
            Token::DoctypeToken(dt) => {
                // jsoup 1.24.1 HtmlTreeBuilderState.Initial deliberately uses a
                // shorter quirks table. Only proceed when both builders choose
                // the same table/paragraph insertion behavior.
                let quirks = dt.force_quirks
                    || dt.name.as_deref() != Some("html")
                    || dt
                        .public_id
                        .as_deref()
                        .is_some_and(|id| id.eq_ignore_ascii_case("html"));
                sink.host_quirks.set(Some(quirks));
            }
            _ => {}
        }
        self.builder.process_token(token, line)
    }

    fn adjusted_current_node_present_but_not_in_html_namespace(&self) -> bool {
        self.builder
            .adjusted_current_node_present_but_not_in_html_namespace()
    }

    fn end(&self) {
        self.builder.end();
    }
}

#[derive(Clone)]
struct Handle {
    key: usize,
    name: Option<QualName>,
    element: Option<u16>,
}

struct Document {
    tree: Tree,
    // Parser handles on the path to the most recently appended element,
    // and their compact node IDs. Omitted metadata has no compact node.
    path: Vec<(usize, Option<u16>)>,
    text_parent: Option<usize>,
    nodes: usize,
    stylesheets: usize,
    expanded_bytes: usize,
    paragraph_flow: String,
}

impl Document {
    fn count_node(&mut self) -> Option<()> {
        self.nodes += 1;
        (self.nodes < crate::MAX_ELEMENTS && self.path.len() <= crate::MAX_DEPTH).then_some(())
    }

    // Count literal names, even where the old wire could use a one-byte token.
    fn charge(&mut self, bytes: usize) -> Option<()> {
        self.expanded_bytes = self.expanded_bytes.checked_add(bytes)?;
        (self.expanded_bytes <= crate::MAX_DOM_BYTES - 16).then_some(())
    }

    fn close_to(&mut self, len: usize) {
        for (_, id) in self.path.drain(len..) {
            if let Some(id) = id {
                self.tree.close(id);
            }
        }
    }

    fn append(&mut self, parent: &Handle, child: NodeOrText<Handle>) -> Option<()> {
        let pos = self.path.iter().rposition(|(key, _)| *key == parent.key)?;
        self.close_to(pos + 1);
        let parent_id = self.path[pos].1;
        match child {
            NodeOrText::AppendNode(node) => {
                self.count_node()?;
                self.text_parent = None;
                if node.name.is_some() {
                    let id = match (parent_id, node.element) {
                        (Some(parent), Some(index)) => {
                            Some(self.tree.create(NodeData::Element(index), parent))
                        }
                        _ => None,
                    };
                    self.path.push((node.key, id));
                }
            }
            NodeOrText::AppendText(text) if !text.is_empty() => {
                let continued = self.text_parent == Some(parent.key);
                if !continued {
                    self.count_node()?;
                }
                self.text_parent = Some(parent.key);
                if let Some(parent) = parent_id {
                    self.charge(text.len() + if continued { 0 } else { 5 })?;
                    if continued {
                        self.tree.text.push_str(&text);
                        *self.tree.text_offsets.last_mut()? = self.tree.text.len() as u32;
                    } else {
                        let index = (self.tree.text_offsets.len() - 1) as u16;
                        self.tree.text.push_str(&text);
                        self.tree.text_offsets.push(self.tree.text.len() as u32);
                        self.tree.create(NodeData::Text(index), parent);
                    }
                }
            }
            NodeOrText::AppendText(_) => {}
        }
        Some(())
    }

    fn element(
        &mut self,
        name: &QualName,
        attrs: Vec<html5ever::Attribute>,
    ) -> Option<Option<u16>> {
        let tag = name.local.as_ref();
        if name.ns != *ns!(html) {
            return None;
        }
        match tag {
            // MailDom skips these metadata nodes and all of their contents.
            "base" | "link" | "meta" | "title" => return Some(None),
            // Ordinary authored and generated mail. Other elements, including
            // active and foreign content, stay with the established reader.
            "html" | "head" | "body" | "style" | "a" | "area" | "b" | "blockquote" | "br"
            | "caption" | "center" | "cite" | "code" | "col" | "colgroup" | "dd" | "del"
            | "div" | "dl" | "dt" | "em" | "font" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6"
            | "hr" | "i" | "img" | "ins" | "kbd" | "li" | "map" | "ol" | "p" | "pre"
            | "article" | "section" | "q" | "s" | "samp" | "small" | "span" | "strike"
            | "strong" | "sub" | "sup" | "table" | "tbody" | "td" | "tfoot" | "th" | "thead"
            | "tr" | "tt" | "u" | "ul" | "var" => {}
            _ => return None,
        }
        // Stay inside jsoup's per-start-tag attribute limit. In particular,
        // additional attributes can affect selectors and compact-reader policy.
        if attrs.len() > 128 || self.tree.elements.len() >= crate::MAX_ELEMENTS {
            return None;
        }
        let start = self.tree.attrs.len() as u32;
        self.charge(10 + tag.len())?;
        let mut css = true;
        for attr in attrs {
            let key: &str = attr.name.local.as_ref();
            if !key
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"-_:.".contains(&b))
            {
                return None;
            }
            if tag == "body" {
                match key {
                    "data-email-reader-paragraph-flow" => {
                        self.paragraph_flow = attr.value.to_string()
                    }
                    "data-email-reader-local-gradient" | "data-email-reader-invisible-layout" => {
                        return None;
                    }
                    _ => {}
                }
            }
            if matches!(tag, "td" | "th") && key == "rowspan" && row_span(&attr.value) != 1 {
                self.tree.has_rowspans = true;
            }
            if tag == "style" && key == "type" {
                css = attr.value.is_empty() || attr.value.eq_ignore_ascii_case("text/css");
            }
            if attr.name.ns == *ns!() && keep_attribute(key) {
                self.charge(8 + key.len() + attr.value.len())?;
                self.tree.attrs.push(Attribute {
                    name: attr.name.local,
                    value: attr.value,
                });
            }
        }
        if tag == "style" && css {
            self.stylesheets += 1;
            if self.stylesheets > 64 {
                return None;
            }
        }
        let index = self.tree.elements.len() as u16;
        self.tree.elements.push(ElementData::new(
            name.local.clone(),
            start..self.tree.attrs.len() as u32,
        ));
        Some(Some(index))
    }
}

pub(crate) fn row_span(value: &str) -> usize {
    let number = value.trim_matches(|c| c <= ' ');
    let number = number.strip_prefix('+').unwrap_or(number);
    let mut digits = number.bytes().take_while(u8::is_ascii_digit).peekable();
    if digits.peek().is_none() {
        return 1;
    }
    digits.fold(0usize, |span, d| {
        (span * 10 + usize::from(d - b'0')).min(crate::span_grid::MAX_ROWS + 1)
    })
}

fn keep_attribute(name: &str) -> bool {
    !name.is_empty()
        && !name.starts_with("on")
        && !matches!(
            name,
            "action"
                | "formaction"
                | "srcdoc"
                | "srcset"
                | "ping"
                | "autofocus"
                | "contenteditable"
                | "autocomplete"
                | "download"
                | "target"
                | "autoplay"
                | "poster"
        )
}

struct Sink {
    doc: RefCell<Document>,
    next: Cell<usize>,
    declined: Cell<bool>,
    seen_quirks: Cell<bool>,
    has_head: Cell<bool>,
    host_quirks: Cell<Option<bool>>,
    document_mode: Cell<QuirksMode>,
}

impl Sink {
    fn new() -> Self {
        Self {
            doc: RefCell::new(Document {
                tree: Tree::new(),
                path: vec![(0, Some(0))],
                text_parent: None,
                nodes: 0,
                stylesheets: 0,
                expanded_bytes: 0,
                paragraph_flow: String::new(),
            }),
            next: Cell::new(1),
            declined: Cell::new(false),
            seen_quirks: Cell::new(false),
            has_head: Cell::new(false),
            host_quirks: Cell::new(None),
            document_mode: Cell::new(QuirksMode::NoQuirks),
        }
    }

    fn handle(&self, name: Option<QualName>, element: Option<u16>) -> Handle {
        let key = self.next.get();
        self.next.set(key + 1);
        Handle { key, name, element }
    }
}

impl TreeSink for Sink {
    type Handle = Handle;
    type Output = Option<(Tree, String)>;
    type ElemName<'a> = ExpandedName<'a>;

    fn finish(self) -> Self::Output {
        if self.declined.get() {
            return None;
        }
        let mut doc = self.doc.into_inner();
        doc.close_to(0);
        // Existing compact layouts use their established cascade. The new
        // spanning-table path replaces a browser document and uses its mode.
        if doc.tree.has_rowspans {
            use style::context::QuirksMode as StyleMode;
            doc.tree.quirks = match self.document_mode.get() {
                QuirksMode::NoQuirks => StyleMode::NoQuirks,
                QuirksMode::LimitedQuirks => StyleMode::LimitedQuirks,
                QuirksMode::Quirks => StyleMode::Quirks,
            };
        }
        Some((doc.tree, doc.paragraph_flow))
    }

    fn parse_error(&self, msg: Cow<'static, str>) {
        // The tree builder reports this error once when a document omits its
        // doctype, immediately before selecting quirks mode and creating html.
        let expected = !self.seen_quirks.get()
            && (msg == "Unexpected token"
                || (msg == "Bad DOCTYPE" && self.host_quirks.get().is_some()));
        if !expected {
            self.declined.set(true);
        }
    }

    fn set_quirks_mode(&self, mode: QuirksMode) {
        self.document_mode.set(mode);
        if self
            .host_quirks
            .get()
            .is_some_and(|host| host != (mode == QuirksMode::Quirks))
        {
            self.declined.set(true);
        }
        self.seen_quirks.set(true);
    }

    fn get_document(&self) -> Handle {
        Handle {
            key: 0,
            name: None,
            element: None,
        }
    }

    fn elem_name<'a>(&'a self, node: &'a Handle) -> ExpandedName<'a> {
        node.name
            .as_ref()
            .expect("tree builder requested an element")
            .expanded()
    }

    fn same_node(&self, a: &Handle, b: &Handle) -> bool {
        a.key == b.key
    }

    fn create_element(
        &self,
        name: QualName,
        attrs: Vec<html5ever::Attribute>,
        flags: ElementFlags,
    ) -> Handle {
        if name.local == html5ever::local_name!("head") {
            self.has_head.set(true);
        }
        let mut element = None;
        if !self.declined.get() {
            match self.doc.borrow_mut().element(&name, attrs) {
                Some(index) if !flags.had_duplicate_attributes => element = index,
                _ => self.declined.set(true),
            }
        }
        self.handle(Some(name), element)
    }

    fn create_comment(&self, _: StrTendril) -> Handle {
        self.handle(None, None)
    }

    fn append(&self, parent: &Handle, child: NodeOrText<Handle>) {
        if !self.declined.get() && self.doc.borrow_mut().append(parent, child).is_none() {
            self.declined.set(true);
        }
    }

    fn append_doctype_to_document(&self, _: StrTendril, _: StrTendril, _: StrTendril) {
        if self.doc.borrow_mut().count_node().is_none() {
            self.declined.set(true);
        }
    }

    // These operations cannot be represented by appending to a preorder
    // arena. Never return a partial tree, even if subsequent tokens balance.
    fn append_before_sibling(&self, _: &Handle, _: NodeOrText<Handle>) {
        self.declined.set(true);
    }
    fn append_based_on_parent_node(&self, _: &Handle, _: &Handle, _: NodeOrText<Handle>) {
        self.declined.set(true);
    }
    fn add_attrs_if_missing(&self, _: &Handle, _: Vec<html5ever::Attribute>) {
        self.declined.set(true);
    }
    fn remove_from_parent(&self, _: &Handle) {
        self.declined.set(true);
    }
    fn reparent_children(&self, _: &Handle, _: &Handle) {
        self.declined.set(true);
    }
    fn get_template_contents(&self, _: &Handle) -> Handle {
        self.declined.set(true);
        self.handle(None, None)
    }
    fn create_pi(&self, _: StrTendril, _: StrTendril) -> Handle {
        self.declined.set(true);
        self.handle(None, None)
    }
}
