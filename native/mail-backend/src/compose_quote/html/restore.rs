//! Older bottom-posted drafts only stored the footer. Recover the opening
//! UTF-16 offset from an explicitly closed PREFIX wrapper, never by serializing
//! or searching backwards through arbitrary markup.
use super::{CLOSE, OPEN};
use alloc::{format, string::String, vec};
use core::cell::Cell;
use html5ever::{
    buffer_queue::BufferQueue, tendril::StrTendril, tokenizer::{TagKind, Token, TokenSink, TokenSinkResult, Tokenizer},
    tree_builder::{TreeBuilder, TreeBuilderOpts}, TokenizerResult,
};
use markup5ever_rcdom::{Handle, NodeData, RcDom};

#[derive(Clone, Copy)]
enum Chunk { Body, Open(usize), Close }

struct Positions {
    tree: TreeBuilder<Handle, RcDom>,
    chunk: Cell<Chunk>,
}

impl TokenSink for Positions {
    type Handle = Handle;

    fn process_token(&self, token: Token, line: u64) -> TokenSinkResult<Handle> {
        // Inject only synthetic comment *tokens*, never bytes into quoted
        // content. Inside comments, attributes or raw text no tag is emitted.
        let mark = |key: &str| {
            let _ = self.tree.process_token(Token::CommentToken(StrTendril::from_slice(key)), line);
        };
        let mut after = None;
        let position;
        if let Token::TagToken(tag) = &token {
            match (self.chunk.get(), tag.kind, tag.name.as_ref()) {
                (Chunk::Open(offset), TagKind::StartTag, "div") if tag.attrs.len() == 1 => {
                    position = format!("\0open{offset}");
                    after = Some(position.as_str());
                }
                (Chunk::Close, TagKind::EndTag, "blockquote") => {
                    mark("\0inside");
                    after = Some("\0block");
                }
                (Chunk::Close, TagKind::EndTag, "div") => after = Some("\0wrapper"),
                _ => {}
            }
        }
        let result = self.tree.process_token(token, line);
        if let Some(key) = after { mark(key); }
        result
    }

    fn adjusted_current_node_present_but_not_in_html_namespace(&self) -> bool {
        self.tree.adjusted_current_node_present_but_not_in_html_namespace()
    }

    fn end(&self) { self.tree.end(); }
}

fn comment(node: &Handle) -> Option<&str> {
    if let NodeData::Comment { contents } = &node.data { Some(contents.as_ref()) } else { None }
}

fn has_class(node: &Handle, tag: &str) -> bool {
    let NodeData::Element { name, attrs, .. } = &node.data else { return false };
    name.local.as_ref() == tag && attrs.borrow().iter().any(|attr| {
        attr.name.local.as_ref() == "class"
            && attr.value.split_ascii_whitespace().any(|s| s.eq_ignore_ascii_case("gmail_quote"))
    })
}

fn opening(wrapper: &Handle) -> Option<usize> {
    if !has_class(wrapper, "div") { return None; }
    let children = wrapper.children.borrow();
    let index = comment(children.first()?)?.strip_prefix("\0open")?.parse().ok()?;
    let [.., block, end] = &children[..] else { return None };
    if comment(end) != Some("\0block") || !has_class(block, "blockquote") { return None; }
    // An unclosed paragraph can be popped by the blockquote end tag.
    let mut nodes = vec![block.clone()];
    while let Some(node) = nodes.pop() {
        if comment(&node) == Some("\0inside") { return Some(index); }
        nodes.extend(node.children.borrow().iter().cloned());
    }
    None
}

pub fn restore_header(quoted: &[u16], offset: usize) -> Option<usize> {
    let start = offset.checked_sub(CLOSE.len())?;
    if !quoted.get(start..offset)?.iter().copied().eq(CLOSE.encode_utf16()) { return None; }
    let source = String::from_utf16_lossy(&quoted[..start]);
    // NUL is reserved for local position markers. Never relocate ambiguous input.
    if source.contains('\0') || !source.contains(OPEN) { return None; }
    let lexer = Tokenizer::new(Positions {
        tree: TreeBuilder::new(RcDom::default(), TreeBuilderOpts { scripting_enabled: false, ..Default::default() }),
        chunk: Cell::new(Chunk::Body),
    }, Default::default());
    let queue = BufferQueue::default();
    let feed = |text: &str, chunk| {
        if text.is_empty() { return; }
        lexer.sink.chunk.set(chunk);
        queue.push_back(StrTendril::from_slice(text));
        while !matches!(lexer.feed(&queue), TokenizerResult::Done) {}
    };
    let mut rest = source.as_str();
    let mut units = 0;
    while let Some((before, tail)) = rest.split_once(OPEN) {
        feed(before, Chunk::Body);
        units += before.encode_utf16().count();
        feed(OPEN, Chunk::Open(units));
        units += OPEN.len();
        rest = tail;
    }
    feed(rest, Chunk::Body);
    feed(CLOSE, Chunk::Close);
    lexer.sink.chunk.set(Chunk::Body);
    lexer.end();
    let mut nodes = vec![lexer.sink.tree.sink.document.clone()];
    while let Some(node) = nodes.pop() {
        let children = node.children.borrow();
        for pair in children.windows(2) {
            if comment(&pair[1]) == Some("\0wrapper") { return opening(&pair[0]); }
        }
        nodes.extend(children.iter().cloned());
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn restores_only_the_matching_outer_wrapper_without_normalizing() {
        let wrapper = format!("{OPEN}<blockquote class='mail gmail_quote'><p>👋{CLOSE}");
        let source = format!("😀<body>{OPEN}<blockquote class='gmail_quote'>{wrapper}{CLOSE}");
        let mut units: alloc::vec::Vec<u16> = source.encode_utf16().collect();
        let footer = units.len();
        units.extend("</body>".encode_utf16());
        assert_eq!(restore_header(&units, footer), Some(8));
        for prefix in ["<!-- ", "<script>", "<textarea>", "<p title='"] {
            let input: alloc::vec::Vec<u16> = format!("{prefix}{OPEN}<blockquote class=\"gmail_quote\">x{CLOSE}").encode_utf16().collect();
            assert_eq!(restore_header(&input, input.len()), None);
        }
    }
}
