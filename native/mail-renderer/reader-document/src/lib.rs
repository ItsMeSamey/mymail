//! Inert, theme-independent body text for native desktop text controls.
mod html;
mod plain_links;

#[cfg(test)]
mod visibility_tests;

pub use smallthingz_mail_text::{InlineStyle, TextSpan};

/// An explicitly authored link in visible text. Bounds are UTF-8 byte offsets.
#[derive(Debug, PartialEq, Eq)]
pub struct ReaderLink {
    pub start: usize,
    pub end: usize,
    pub target: String,
}
impl ReaderLink {
    /// Release a target to a native opener only after an explicit user action.
    pub fn web_target(&self) -> Option<&str> { html::web_target(&self.target) }

    /// The authored URI for local draft parsing after an explicit user action.
    pub fn mailto_target(&self) -> Option<&str> { html::mailto_target(&self.target) }
}

/// An offline image occurrence in logical order. The UTF-8 byte at `at` is
/// an ASCII space for the native image; `text[at + 1..label_end]` is its
/// accessible label (up to 512 bytes). Full fallback text remains copyable.
#[derive(Debug, PartialEq, Eq)]
pub struct InlineCid {
    pub at: usize,
    pub label_end: usize,
    pub cid: String,
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct ReaderDocument {
    pub text: String,
    pub spans: Vec<TextSpan>,
    pub links: Vec<ReaderLink>,
    pub inline_cids: Vec<InlineCid>,
}
impl ReaderDocument {
    /// Maximum number of distinct styled ranges in a native document.
    pub const MAX_SPANS: usize = 16_384;

    pub fn from_html(input: &str) -> Result<Self, &'static str> { html::project(input) }
    /// Check renderability without materializing common bounded bodies. Inputs
    /// near an output limit use the exact projection and return the same errors.
    pub fn check_html(input: &str) -> Result<(), &'static str> { html::check(input) }
    /// Use the native catalog caption when a nondecorative local image is unnamed.
    pub fn from_html_with_image_label(input: &str, image_label: &'static str) -> Result<Self, &'static str> {
        html::parse(input, None, html::image_label(image_label))
    }
    pub fn check_html_with_image_label(input: &str, image_label: &'static str) -> Result<(), &'static str> {
        html::check_with_label(input, html::image_label(image_label))
    }
    pub fn from_plain(input: &str) -> Self { Self::from_plain_owned(input.to_owned()) }

    /// Only a decoded message body gets interactive literal URI ranges. A
    /// status, preview or other plain control string remains non-actionable.
    pub fn from_plain_body(input: String) -> Self {
        Self::from_plain_owned(input).with_plain_links()
    }

    /// Finish a normalized plain message after the caller has classified its
    /// quote lines. Use the same ranges for hit testing and native underline.
    pub fn with_plain_links(mut self) -> Self {
        self.links = plain_links::find(&self.text);
        if !self.links.is_empty() {
            // At the style budget keep the original quote ranges and actions;
            // never change the selectable text or publish half a decoration.
            if let Some(spans) = plain_links::underlined(&self.spans, &self.links) {
                self.spans = spans;
            }
        }
        self
    }

    /// Find a link's source index from a native control's converted UTF-8 byte offset.
    pub fn link_index_at(&self, byte_index: usize) -> Option<usize> {
        let i = self.links.partition_point(|link| link.end <= byte_index);
        (self.links.get(i)?.start <= byte_index).then_some(i)
    }
    pub fn link_at(&self, byte_index: usize) -> Option<&ReaderLink> {
        self.links.get(self.link_index_at(byte_index)?)
    }

    /// Keep the decoded allocation when neither MIME nor the host needs normalization.
    pub fn from_plain_owned(input: String) -> Self {
        if !input.as_bytes().iter().any(|&b| matches!(b, b'\r' | 0)) {
            return Self { text: input, ..Self::default() };
        }
        let mut text = String::with_capacity(input.len());
        let mut chars = input.chars().peekable();
        while let Some(c) = chars.next() {
            match c {
                '\r' => {
                    if chars.peek() == Some(&'\n') { chars.next(); }
                    text.push('\n');
                }
                '\0' => text.push('\u{FFFD}'),
                _ => text.push(c),
            }
        }
        Self { text, ..Self::default() }
    }

    /// Iterate styled *and* plain segments in source order without offset conversions.
    pub fn runs(&self) -> impl Iterator<Item = (&str, InlineStyle)> + '_ {
        let mut cursor = 0;
        let mut index = 0;
        std::iter::from_fn(move || {
            while let Some(s) = self.spans.get(index) {
                if s.start < cursor || s.end <= s.start || self.text.get(s.start..s.end).is_none() {
                    index += 1;
                    continue;
                }
                if s.start > cursor {
                    let text = &self.text[cursor..s.start];
                    cursor = s.start;
                    return Some((text, InlineStyle::default()));
                }
                index += 1;
                cursor = s.end;
                return Some((&self.text[s.start..s.end], s.style));
            }
            if cursor == self.text.len() { return None; }
            let text = &self.text[cursor..];
            cursor = self.text.len();
            Some((text, InlineStyle::default()))
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn runs_preserve_all_text_without_native_offset_conversions() {
        let doc = ReaderDocument {
            text: "élan🚀x".into(),
            spans: vec![TextSpan { start: 2, end: 5, style: InlineStyle::BOLD },
                        TextSpan { start: 5, end: 9, style: InlineStyle::ITALIC }],
            ..ReaderDocument::default()
        };
        assert_eq!(doc.runs().collect::<Vec<_>>(), vec![("é", InlineStyle::default()),
            ("lan", InlineStyle::BOLD), ("🚀", InlineStyle::ITALIC), ("x", InlineStyle::default())]);
    }

    #[test]
    fn plain_preserves_padding_and_normalizes_crlf_and_nul() {
        let doc = ReaderDocument::from_plain("  a\r\nb\rc\0 ");
        assert_eq!(doc.text, "  a\nb\nc� ");
        assert!(doc.spans.is_empty());
        assert_eq!(doc.runs().count(), 1);
        let input = "ready".to_owned();
        let allocation = input.as_ptr();
        assert_eq!(ReaderDocument::from_plain_owned(input).text.as_ptr(), allocation);
        assert_eq!(ReaderDocument::default().runs().count(), 0);
    }

    #[test]
    fn invalid_producer_ranges_never_truncate_or_split_unicode() {
        let doc = ReaderDocument { text: "Été".into(),
            spans: vec![TextSpan { start: 1, end: 3, style: InlineStyle::BOLD },
                        TextSpan { start: 0, end: 6, style: InlineStyle::ITALIC }], ..ReaderDocument::default() };
        assert_eq!(doc.runs().collect::<Vec<_>>(), vec![("Été", InlineStyle::default())]);
    }
}
