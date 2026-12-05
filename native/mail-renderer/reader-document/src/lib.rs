//! Inert, theme-independent body text for native desktop text controls.
mod html;

#[cfg(test)]
mod visibility_tests;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(transparent)]
pub struct InlineStyle(u8);

impl InlineStyle {
    pub const BOLD: Self = Self(1);
    pub const ITALIC: Self = Self(2);
    pub const MONOSPACE: Self = Self(4);
    pub const UNDERLINE: Self = Self(8);
    pub const QUOTE: Self = Self(16);
    pub const STRIKE: Self = Self(32);
    pub const fn contains(self, other: Self) -> bool { self.0 & other.0 == other.0 }
    pub const fn is_empty(self) -> bool { self.0 == 0 }
}
impl std::ops::BitOr for InlineStyle {
    type Output = Self;
    fn bitor(self, other: Self) -> Self { Self(self.0 | other.0) }
}
impl std::ops::BitOrAssign for InlineStyle {
    fn bitor_assign(&mut self, other: Self) { self.0 |= other.0; }
}

/// Non-overlapping, sorted UTF-8 byte ranges. Unstyled text needs no span.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TextSpan {
    pub start: usize,
    pub end: usize,
    pub style: InlineStyle,
}
/// An explicitly authored web link in visible text. Bounds are UTF-8 byte offsets.
#[derive(Debug, PartialEq, Eq)]
pub struct ReaderLink {
    pub start: usize,
    pub end: usize,
    pub target: String,
}
impl ReaderLink {
    /// Release a target to a native opener only after an explicit user action.
    pub fn web_target(&self) -> Option<&str> { html::web_target(&self.target) }
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct ReaderDocument {
    pub text: String,
    pub spans: Vec<TextSpan>,
    pub links: Vec<ReaderLink>,
}
impl ReaderDocument {
    pub fn from_html(input: &str) -> Result<Self, &'static str> { html::project(input) }
    /// Check renderability without materializing common bounded bodies. Inputs
    /// near an output limit use the exact projection and return the same errors.
    pub fn check_html(input: &str) -> Result<(), &'static str> { html::check(input) }
    pub fn from_plain(input: &str) -> Self { Self::from_plain_owned(input.to_owned()) }

    /// Find the link at a native control's converted UTF-8 byte offset.
    pub fn link_at(&self, byte_index: usize) -> Option<&ReaderLink> {
        let i = self.links.partition_point(|link| link.end <= byte_index);
        self.links.get(i).filter(|link| link.start <= byte_index)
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
