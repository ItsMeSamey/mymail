//! Portable composer presentation. File loading, localized text, HTML rendering,
//! and draft I/O belong to the caller.
use crate::compose_envelope::{compose_format, ComposeFormat};
use crate::compose_quote::{self, LineRules};
use alloc::{borrow::Cow, vec::Vec};

const CRLF: &[u16] = &[13, 10];

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum QuoteMode {
    #[default]
    None,
    Hide,
    Show,
}

impl QuoteMode {
    pub fn from_saved_name(name: &str) -> Self {
        match name {
            "HIDE" => Self::Hide,
            "SHOW" => Self::Show,
            _ => Self::None,
        }
    }

    pub fn saved_name(self) -> &'static str {
        match self {
            Self::None => "NONE",
            Self::Hide => "HIDE",
            Self::Show => "SHOW",
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuoteStyle {
    Prefix,
    Header,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuoteFormat {
    Plain,
    Html,
}

/// Keep this source and its insertion points separate from the plain fallback
/// and the renderer's display document.
pub struct QuoteHtml {
    pub source: Vec<u16>,
    pub header: usize,
    pub footer: usize,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuoteView {
    Absent,
    ShowButton,
    PlainEditor,
    HtmlPreview,
}

pub struct QuoteState {
    mode: QuoteMode,
    style: QuoteStyle,
    format: QuoteFormat,
    html: Option<QuoteHtml>,
    plain: Vec<u16>,
    force_plain: bool,
    generated_hides_zone: Option<bool>,
}

impl QuoteState {
    pub fn new(style: QuoteStyle) -> Self {
        Self::restore(QuoteMode::None, style, QuoteFormat::Plain, None, Vec::new(), false)
    }

    /// A restored quote is user-owned and must not be regenerated when account
    /// date preferences change. Plain editor values use LF.
    pub fn restore(
        mode: QuoteMode,
        style: QuoteStyle,
        format: QuoteFormat,
        html: Option<QuoteHtml>,
        plain: Vec<u16>,
        force_plain: bool,
    ) -> Self {
        Self {
            mode,
            style,
            format,
            html,
            plain: to_lf_owned(plain),
            force_plain,
            generated_hides_zone: None,
        }
    }

    /// Called only after all generated quote data is prepared successfully.
    /// Forward callers supply the header style, regardless of the account default.
    pub fn set_generated(
        &mut self,
        mode: QuoteMode,
        style: QuoteStyle,
        format: QuoteFormat,
        html: Option<QuoteHtml>,
        plain: Vec<u16>,
        hides_zone: bool,
    ) {
        // Reloading as text changes the active view but the previous HTML can
        // still be needed by the draft builder, notably when the quote is hidden.
        if format == QuoteFormat::Html {
            self.html = html;
        }
        self.mode = mode;
        self.style = style;
        self.format = format;
        self.plain = to_lf_owned(plain);
        self.generated_hides_zone = Some(hides_zone);
    }

    pub fn needs_date_refresh(&self, hides_zone: bool) -> bool {
        self.generated_hides_zone.is_some_and(|previous| previous != hides_zone)
    }

    pub fn mode(&self) -> QuoteMode {
        self.mode
    }

    pub fn style(&self) -> QuoteStyle {
        self.style
    }

    pub fn format(&self) -> QuoteFormat {
        self.format
    }

    pub fn html(&self) -> Option<&QuoteHtml> {
        self.html.as_ref()
    }

    pub fn plain(&self) -> &[u16] {
        &self.plain
    }

    pub fn plain_crlf(&self) -> Cow<'_, [u16]> {
        to_crlf(&self.plain)
    }

    pub fn view(&self) -> QuoteView {
        match (self.mode, self.format) {
            (QuoteMode::None, _) => QuoteView::Absent,
            (QuoteMode::Hide, _) => QuoteView::ShowButton,
            (QuoteMode::Show, QuoteFormat::Plain) => QuoteView::PlainEditor,
            (QuoteMode::Show, QuoteFormat::Html) => QuoteView::HtmlPreview,
        }
    }

    pub fn set_visible(&mut self, visible: bool) -> bool {
        if self.mode == QuoteMode::None {
            return false;
        }
        let mode = if visible { QuoteMode::Show } else { QuoteMode::Hide };
        let changed = self.mode != mode;
        self.mode = mode;
        changed
    }

    /// The caller reloads the original quote as plain text using its source
    /// owner. Until that succeeds, retain the existing HTML and editor content.
    pub fn begin_plain_edit(&mut self) -> bool {
        if self.view() != QuoteView::HtmlPreview {
            return false;
        }
        self.force_plain = true;
        true
    }

    pub fn force_plain(&self) -> bool {
        self.force_plain
    }

    pub fn message_format(&self, requires_text: bool) -> ComposeFormat {
        compose_format(
            self.mode == QuoteMode::Show,
            self.force_plain,
            requires_text,
        )
    }

    pub fn edit_plain(&mut self, value: Vec<u16>) -> bool {
        if self.view() != QuoteView::PlainEditor {
            return false;
        }
        let value = to_lf_owned(value);
        if value == self.plain {
            return false;
        }
        self.plain = value;
        self.generated_hides_zone = None;
        true
    }
}

/// The adapter supplies localized attribution and date/address/subject values.
/// For HEADER, omit absent fields but pass a present empty subject as an empty
/// value. Lines must be in From / Date / To / Cc / Subject order.
pub enum PlainQuote<'a> {
    Prefix {
        attribution: &'a [u16],
        prefix: &'a [u16],
        rules: LineRules,
    },
    Header {
        separator: &'a [u16],
        lines: &'a [(&'a [u16], &'a [u16])],
    },
}

/// The original plain-edit/reply path strips a CRLF signature separator. The
/// text fallback alongside an HTML quote, and all forwards, pass false.
pub fn plain_quote(
    kind: PlainQuote<'_>,
    body: &[u16],
    strip_reply_signature: bool,
) -> Result<Vec<u16>, ()> {
    let body = if strip_reply_signature {
        const SIG: &[u16] = &[13, 10, 45, 45, 32, 13, 10];
        body.windows(SIG.len())
            .position(|window| window == SIG)
            .map_or(body, |at| &body[..at + CRLF.len()])
    } else {
        body
    };
    match kind {
        PlainQuote::Prefix { attribution, prefix, rules } => {
            compose_quote::prefix_quote(attribution, body, prefix, rules)
        }
        PlainQuote::Header { separator, lines } => {
            let size = lines.iter().fold(
                body.len().saturating_add(separator.len()).saturating_add(3 * CRLF.len()),
                |size, (label, value)| size.saturating_add(label.len())
                    .saturating_add(value.len()).saturating_add(1 + CRLF.len()),
            );
            if size > i32::MAX as usize {
                return Err(());
            }
            let mut out = Vec::new();
            out.try_reserve_exact(size).map_err(|_| ())?;
            out.extend_from_slice(CRLF);
            out.extend_from_slice(separator);
            out.extend_from_slice(CRLF);
            for (label, value) in lines {
                out.extend_from_slice(label);
                out.push(32);
                out.extend_from_slice(value);
                out.extend_from_slice(CRLF);
            }
            out.extend_from_slice(CRLF);
            out.extend_from_slice(body);
            Ok(out)
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SignaturePosition {
    AboveQuote,
    BelowQuote,
}

#[derive(Clone, Copy, Eq, PartialEq)]
pub enum SignatureView<'a> {
    Hidden,
    TextEditor { position: SignaturePosition, text: &'a [u16] },
    HtmlPreview { position: SignaturePosition, source: &'a [u16] },
}

pub struct SignatureState {
    position: SignaturePosition,
    enabled: bool,
    html_preview: bool,
    raw: Vec<u16>,
}

impl SignatureState {
    pub fn new(position: SignaturePosition) -> Self {
        Self {
            position,
            enabled: false,
            html_preview: false,
            raw: Vec::new(),
        }
    }

    /// Loading an identity replaces the editor value. A present empty HTML
    /// signature still uses preview, whereas a null signature uses the editor.
    pub fn update(&mut self, enabled: bool, html: bool, signature: Option<Vec<u16>>) {
        self.enabled = enabled;
        if enabled {
            self.html_preview = html && signature.is_some();
            self.raw = to_lf_owned(signature.unwrap_or_default());
        }
    }

    pub fn view(&self) -> SignatureView<'_> {
        if !self.enabled {
            SignatureView::Hidden
        } else if self.html_preview {
            SignatureView::HtmlPreview { position: self.position, source: &self.raw }
        } else {
            SignatureView::TextEditor { position: self.position, text: &self.raw }
        }
    }

    pub fn edit(&mut self, text: Vec<u16>) -> bool {
        if !self.enabled || self.html_preview {
            return false;
        }
        let text = to_lf_owned(text);
        if self.raw == text {
            return false;
        }
        self.raw = text;
        true
    }

    /// The original HTML, never rendered text, is the editor value of an HTML
    /// signature. Visibility and the identity's enabled flag are separate from
    /// that value, as in the existing hidden editor.
    pub fn editable_value_crlf(&self) -> Cow<'_, [u16]> {
        to_crlf(&self.raw)
    }
}

fn to_lf_owned(mut value: Vec<u16>) -> Vec<u16> {
    let Some(first) = value.windows(2).position(|pair| pair == CRLF) else {
        return value;
    };
    let mut write = first;
    for read in first..value.len() {
        let unit = value[read];
        if unit == 13 && value.get(read + 1) == Some(&10) {
            continue;
        }
        value[write] = unit;
        write += 1;
    }
    value.truncate(write);
    value
}

fn to_crlf(value: &[u16]) -> Cow<'_, [u16]> {
    let count = value.iter().filter(|&&unit| unit == 10).count();
    if count == 0 {
        return Cow::Borrowed(value);
    }
    let mut out = Vec::with_capacity(value.len() + count);
    for &unit in value {
        if unit == 10 {
            out.push(13);
        }
        out.push(unit);
    }
    Cow::Owned(out)
}

/// Only rows passing the loader stage and supported-type policy get a thumbnail.
/// The platform supplies extension lookup for a generic octet-stream part.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AttachmentStage {
    UriOnly,
    Metadata,
    Complete,
    Cancelled,
}

#[derive(Clone, Copy, Eq, PartialEq)]
pub enum AttachmentLabel<'a> {
    Loading,
    Name(Option<&'a str>),
}

#[derive(Clone, Copy, Eq, PartialEq)]
pub struct AttachmentRow<'a> {
    pub label: AttachmentLabel<'a>,
    pub size: Option<u64>,
    pub loading: bool,
    pub thumbnail: bool,
}

pub fn attachment_row<'a>(
    stage: AttachmentStage,
    name: Option<&'a str>,
    size: Option<i64>,
    resolved_mime_type: Option<&str>,
) -> Option<AttachmentRow<'a>> {
    let label = match stage {
        AttachmentStage::Cancelled => return None,
        AttachmentStage::UriOnly => AttachmentLabel::Loading,
        AttachmentStage::Metadata | AttachmentStage::Complete => AttachmentLabel::Name(name),
    };
    let size = size.and_then(|value| u64::try_from(value).ok());
    let loading = stage != AttachmentStage::Complete;
    let thumbnail = stage == AttachmentStage::Complete && resolved_mime_type.is_some_and(|mime| {
        ["image/jpeg", "image/png", "image/gif", "image/webp"]
            .iter()
            .any(|candidate| mime.eq_ignore_ascii_case(candidate))
    });
    Some(AttachmentRow {
        label,
        size,
        loading,
        thumbnail,
    })
}
