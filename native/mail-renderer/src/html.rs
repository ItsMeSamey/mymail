//! HTML5 tree construction for the compact reader. html5ever decides where
//! nodes belong (including implied html/head/body/tbody). The compact arena
//! is produced only after the bounded mutable tree has completed repairs.
use crate::node::{Attribute, ElementData, NodeData, Tree};
use html5ever::buffer_queue::BufferQueue;
use html5ever::tendril::StrTendril;
use html5ever::tokenizer::{TagKind, Token, TokenSink, TokenSinkResult, Tokenizer};
use html5ever::tree_builder::{ElementFlags, NodeOrText, QuirksMode, TreeBuilder, TreeSink};
use html5ever::{ExpandedName, QualName, TokenizerResult, ns};
use std::borrow::Cow;
use std::cell::{Cell, RefCell};

#[path = "html_tree.rs"]
mod html_tree;
use html_tree::{Arena, Kind};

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
            Token::TagToken(tag) if tag.kind == TagKind::StartTag
                && matches!(tag.name.as_ref(), "a" | "b" | "big" | "code" | "em" | "font" | "i" | "nobr" | "s" | "small" | "strike" | "strong" | "tt" | "u") => {
                sink.formatting_tokens.set(sink.formatting_tokens.get().saturating_add(1));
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
    integration_point: bool,
}

struct Document {
    tree: Tree,
    stylesheets: usize,
    expanded_bytes: usize,
    paragraph_flow: String,
}

impl Document {
    fn charge(&mut self, bytes: usize) -> Option<()> {
        self.expanded_bytes = self.expanded_bytes.checked_add(bytes)?;
        (self.expanded_bytes <= crate::MAX_DOM_BYTES - 16).then_some(())
    }

    fn flatten(&mut self, arena: &Arena, key: usize, parent: u16, depth: usize, visible: bool) -> Option<()> {
        if depth > crate::MAX_DEPTH { return None; }
        let node = arena.nodes.get(key)?;
        let mut compact = None;
        let keep = match &node.kind {
            Kind::Element { name, attrs, .. } => {
                let keep = visible && name.ns == *ns!(html) && keep_element(name.local.as_ref());
                if keep {
                    let index = self.element(name, attrs)?;
                    compact = Some(self.tree.create(NodeData::Element(index), parent));
                }
                keep
            }
            Kind::Text(text) if visible => {
                self.charge(text.len() + 5)?;
                let index = (self.tree.text_offsets.len() - 1) as u16;
                self.tree.text.push_str(text);
                self.tree.text_offsets.push(self.tree.text.len() as u32);
                self.tree.create(NodeData::Text(index), parent);
                false
            }
            Kind::Document => visible,
            _ => false,
        };
        for &child in &node.children {
            self.flatten(arena, child, compact.unwrap_or(parent), depth + 1, keep)?;
        }
        if let Kind::Element { template: Some(contents), .. } = &node.kind {
            // Template contents are a separate inert fragment, but still count
            // toward traversal/depth limits exactly like suppressed descendants.
            self.flatten(arena, *contents, parent, depth, false)?;
        }
        if let Some(id) = compact { self.tree.close(id); }
        Some(())
    }

    fn element(&mut self, name: &QualName, attrs: &[html5ever::Attribute]) -> Option<u16> {
        let tag = name.local.as_ref();
        if attrs.len() > 128 || self.tree.elements.len() >= crate::MAX_ELEMENTS { return None; }
        let start = self.tree.attrs.len() as u32;
        self.charge(10 + tag.len())?;
        let mut css = true;
        for attr in attrs {
            let key: &str = attr.name.local.as_ref();
            if tag == "body" {
                match key {
                    "data-email-reader-paragraph-flow" => self.paragraph_flow = attr.value.to_string(),
                    "data-email-reader-local-gradient" | "data-email-reader-invisible-layout" => return None,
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
                self.tree.attrs.push(Attribute { name: attr.name.local.clone(), value: attr.value.clone() });
            }
        }
        if tag == "style" && css {
            self.stylesheets += 1;
            if self.stylesheets > 64 { return None; }
        }
        let index = self.tree.elements.len() as u16;
        self.tree.elements.push(ElementData::new(name.local.clone(), start..self.tree.attrs.len() as u32));
        Some(index)
    }
}

fn keep_element(name: &str) -> bool {
    !matches!(name, "script" | "template" | "link" | "meta" | "base" | "title"
        | "form" | "input" | "button" | "textarea" | "select" | "option" | "optgroup"
        | "fieldset" | "legend" | "datalist" | "label" | "output" | "keygen" | "iframe"
        | "frame" | "frameset" | "fencedframe" | "portal" | "object" | "embed" | "applet"
        | "canvas" | "audio" | "video" | "source" | "track")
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
    arena: RefCell<Arena>,
    formatting_tokens: Cell<usize>,
    adoption_repair: Cell<bool>,
    repair_excluded: Cell<bool>,
    declined: Cell<bool>,
    seen_quirks: Cell<bool>,
    has_head: Cell<bool>,
    host_quirks: Cell<Option<bool>>,
    document_mode: Cell<QuirksMode>,
}

impl Sink {
    fn new() -> Self {
        Self {
            arena: RefCell::new(Arena::new()), declined: Cell::new(false),
            formatting_tokens: Cell::new(0), adoption_repair: Cell::new(false), repair_excluded: Cell::new(false),
            seen_quirks: Cell::new(false), has_head: Cell::new(false),
            host_quirks: Cell::new(None), document_mode: Cell::new(QuirksMode::NoQuirks),
        }
    }

    fn create(&self, kind: Kind, name: Option<QualName>) -> Handle {
        let key = if self.declined.get() { None } else { self.arena.borrow_mut().create(kind) };
        if key.is_none() { self.declined.set(true); }
        Handle { key: key.unwrap_or(0), name, integration_point: false }
    }

    fn mutate(&self, f: impl FnOnce(&mut Arena) -> Option<()>) {
        if !self.declined.get() && f(&mut self.arena.borrow_mut()).is_none() { self.declined.set(true); }
    }
}

fn node_or_text(child: NodeOrText<Handle>) -> NodeOrText<usize> {
    match child {
        NodeOrText::AppendNode(handle) => NodeOrText::AppendNode(handle.key),
        NodeOrText::AppendText(text) => NodeOrText::AppendText(text),
    }
}

impl TreeSink for Sink {
    type Handle = Handle;
    type Output = Option<(Tree, String)>;
    type ElemName<'a> = ExpandedName<'a>;

    fn finish(self) -> Self::Output {
        if self.declined.get() || (self.adoption_repair.get()
            && (self.formatting_tokens.get() > 12 || self.repair_excluded.get())) { return None; }
        let arena = self.arena.into_inner();
        let mut doc = Document { tree: Tree::new(), stylesheets: 0, expanded_bytes: 0, paragraph_flow: String::new() };
        for &child in &arena.nodes[0].children { doc.flatten(&arena, child, 0, 1, true)?; }
        doc.tree.close(0);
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
        let expected = !self.seen_quirks.get() && (msg == "Unexpected token"
            || (msg == "Bad DOCTYPE" && self.host_quirks.get().is_some()));
        // jsoup 1.24.1 and html5ever share this adoption-agency operation.
        // Restrict the whole document to the common reconstruction/special-tag
        // subset; notably, table text foster parenting is NOT equivalent.
        if msg == "Formatting element not current node" {
            self.adoption_repair.set(true);
        } else if !expected { self.declined.set(true); }
    }

    fn set_quirks_mode(&self, mode: QuirksMode) {
        self.document_mode.set(mode);
        if self.host_quirks.get().is_some_and(|host| host != (mode == QuirksMode::Quirks)) {
            self.declined.set(true);
        }
        self.seen_quirks.set(true);
    }
    fn get_document(&self) -> Handle { Handle { key: 0, name: None, integration_point: false } }
    fn elem_name<'a>(&'a self, node: &'a Handle) -> ExpandedName<'a> {
        node.name.as_ref().expect("tree builder requested an element").expanded()
    }
    fn same_node(&self, a: &Handle, b: &Handle) -> bool { a.key == b.key }
    fn create_element(&self, name: QualName, attrs: Vec<html5ever::Attribute>, flags: ElementFlags) -> Handle {
        // Preserve the existing duplicate-attribute compatibility guard even
        // if a tokenizer version changes which recoverable error it emits.
        if flags.had_duplicate_attributes { self.declined.set(true); }
        // jsoup parses a noscript fallback island even when scripting is on;
        // html5ever's default treats its body as raw text instead.
        if name.local.as_ref() == "noscript" { self.declined.set(true); }
        if name.local == html5ever::local_name!("head") { self.has_head.set(true); }
        if name.ns != *ns!(html) || matches!(name.local.as_ref(), "template" | "search" | "keygen" | "isindex") {
            self.repair_excluded.set(true);
        }
        let template = if flags.template {
            let handle = self.create(Kind::Document, None);
            Some(handle.key)
        } else { None };
        let mut handle = self.create(Kind::Element { name: name.clone(), attrs, template }, Some(name));
        handle.integration_point = flags.mathml_annotation_xml_integration_point;
        handle
    }
    fn create_comment(&self, _: StrTendril) -> Handle { self.create(Kind::Omitted, None) }
    fn create_pi(&self, _: StrTendril, _: StrTendril) -> Handle { self.create(Kind::Omitted, None) }
    fn append(&self, parent: &Handle, child: NodeOrText<Handle>) {
        self.mutate(|arena| arena.append(parent.key, node_or_text(child)));
    }
    fn append_doctype_to_document(&self, _: StrTendril, _: StrTendril, _: StrTendril) {
        let handle = self.create(Kind::Omitted, None);
        self.mutate(|arena| arena.append(0, NodeOrText::AppendNode(handle.key)));
    }
    fn append_before_sibling(&self, sibling: &Handle, child: NodeOrText<Handle>) {
        self.mutate(|arena| arena.before(sibling.key, node_or_text(child)));
    }
    fn append_based_on_parent_node(&self, node: &Handle, previous: &Handle, child: NodeOrText<Handle>) {
        self.mutate(|arena| {
            if arena.nodes.get(node.key)?.parent.is_some() { arena.before(node.key, node_or_text(child)) }
            else { arena.append(previous.key, node_or_text(child)) }
        });
    }
    fn add_attrs_if_missing(&self, node: &Handle, attrs: Vec<html5ever::Attribute>) {
        self.mutate(|arena| arena.add_attrs(node.key, attrs));
    }
    fn remove_from_parent(&self, node: &Handle) { self.mutate(|arena| arena.detach(node.key)); }
    fn reparent_children(&self, node: &Handle, parent: &Handle) {
        self.mutate(|arena| arena.reparent(node.key, parent.key));
    }
    fn is_mathml_annotation_xml_integration_point(&self, node: &Handle) -> bool { node.integration_point }
    fn get_template_contents(&self, node: &Handle) -> Handle {
        let key = self.arena.borrow().template(node.key);
        if key.is_none() { self.declined.set(true); }
        Handle { key: key.unwrap_or(0), name: None, integration_point: false }
    }
}
