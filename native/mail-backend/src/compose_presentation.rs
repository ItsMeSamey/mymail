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

/// AUTO recovery is intentionally narrower than ordinary message display.
/// Parse only literal charset or boundary parameters, never attachment names,
/// continued fields, duplicates, or the usable prefix of a malformed header.
pub enum AutoPart { Wrapper, Body(QuoteFormat) }

pub fn auto_part(raw: &[u16]) -> Option<AutoPart> {
    use crate::mime_params::{ascii_eq, parse, Value};
    if raw.len() > 4096 || raw.iter().any(|&u| !matches!(u, 9 | 10 | 13 | 32..=39 | 42..=126)) {
        return None; // No comments, non-ASCII, or control characters.
    }
    let header = parse(raw, false, |_| false).ok()?;
    if header.error_at.is_some() || !header.ignored.is_empty() { return None; }
    let kind = |s: &[u8]| ascii_eq(&header.value, s);
    let param = |key: &str| matches!(header.get(key), Some(Value::Plain(v)) if !v.is_empty());
    if kind(b"multipart/alternative") || kind(b"multipart/mixed") || kind(b"multipart/related") {
        return (header.parameters.len() == 1 && param("boundary")).then_some(AutoPart::Wrapper);
    }
    if !header.parameters.is_empty() && !(header.parameters.len() == 1 && param("charset")) {
        return None;
    }
    if kind(b"text/plain") { Some(AutoPart::Body(QuoteFormat::Plain)) }
    else if kind(b"text/html") { Some(AutoPart::Body(QuoteFormat::Html)) }
    else { None }
}

#[test]
fn auto_draft_requires_a_unique_literal_type() {
    let parse = |s: &str| auto_part(&s.encode_utf16().collect::<Vec<_>>());
    assert!(matches!(parse("Text/Plain; charset=\"utf-8\""), Some(AutoPart::Body(QuoteFormat::Plain))));
    assert!(matches!(parse("multipart/mixed; boundary=ok"), Some(AutoPart::Wrapper)));
    for bad in ["text/plain; name=x", "text/html; filename*=UTF-8''x", "text/plain; name*0=x",
                "text/plain; charset=utf-8; CHARSET=x", "text/html; charset=UTF-8; name",
                "multipart/mixed; boundary=x; name=y", "message/rfc822", "text/plain ("] {
        assert!(parse(bad).is_none());
    }
}

/// Body selection is independent of the account's outgoing format preference.
/// A legacy untyped message remains entirely editable. AUTO was never a
/// draft format: recover only an unambiguous body, never a blank editor.
pub fn draft_quote(
    format: Option<&str>, mode: Option<&str>, style: Option<&str>,
    single: Option<QuoteFormat>, offset: bool, length: bool, alternative: bool,
) -> i32 {
    if !matches!(style, None | Some("HEADER" | "PREFIX")) { return -1; }
    let body = match format {
        Some("TEXT") => 1,
        Some("HTML") => if alternative { 3 } else { 2 },
        Some("AUTO") => match single {
            None => return -1,
            Some(_) if offset && !length => return -1,
            Some(_) if !length => 4,
            Some(QuoteFormat::Plain) => 4 | 1,
            Some(QuoteFormat::Html) => 4 | 2,
        },
        _ => 0,
    };
    body | match QuoteMode::from_saved_name(mode.unwrap_or_default()) {
        QuoteMode::Hide => 8, QuoteMode::Show => 16, QuoteMode::None => 0,
    }
}

#[test]
fn draft_format_is_not_an_account_preference() {
    let plan = |format, single| draft_quote(format, Some("SHOW"), None, single, true, true, true);
    assert_eq!(plan(None, None), 16);
    assert_eq!(plan(Some("HTML"), None), 19);
    assert_eq!(plan(Some("AUTO"), None), -1);
    assert_eq!(plan(Some("AUTO"), Some(QuoteFormat::Plain)), 21);
    assert_eq!(plan(Some("AUTO"), Some(QuoteFormat::Html)), 22);
    assert_eq!(draft_quote(Some("TEXT"), None, Some("OTHER"), None, false, false, false), -1);
}

/// Interactive hydration is deliberately separate from the strict draft
/// thaw path. A fallback plain draft can remain editable, while a malformed
/// HTML or untyped-recovery range cannot publish its envelope.
pub struct DraftHydration {
    pub primary: i32,
    pub alternative: bool,
    pub recover: bool,
}

impl DraftHydration {
    pub fn from_plan(plan: i32) -> Option<Self> {
        if !(0..=23).contains(&plan) { return None; }
        let primary = plan & 3;
        Some(Self { primary: primary.min(2), alternative: primary == 3, recover: plan & 4 != 0 })
    }

    pub fn html(&self) -> bool { self.primary == 2 }

    pub fn requires_split(&self, length_present: bool) -> bool {
        self.html() || length_present
    }

    pub fn accepts_range(&self, offset: i32, authored_empty: bool) -> bool {
        (!self.html() || offset >= 0) && (!self.recover || (offset >= 0 && !authored_empty))
    }
}

/// Unattended saved-draft access is deliberately stricter than interactive
/// editing; no recovery from a stale or ambiguous body span is allowed.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum StrictDraftError { Invalid = -1, Unsupported = -2, MissingBody = -3 }

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct StrictSpan { pub offset: i32, pub length: i32 }

impl StrictSpan {
    /// Reject before the host pins a potentially large body.
    pub fn fits(self, length: i32) -> bool {
        self.offset >= 0 && self.length >= 0 && self.offset <= length && self.length <= length - self.offset
    }
}

pub enum StrictDraftBody {
    Untyped,
    Written(QuoteFormat, StrictSpan),
}

impl StrictDraftBody {
    // The host retains its legacy platform integer parser. -1 means absent;
    // all other negative receipts represent an invalid input.
    pub fn plan(marked: bool, format: Option<&str>, offset: i32, length: i32) -> Result<Self, StrictDraftError> {
        use StrictDraftError::*;
        let Some(format) = format else { return if marked { Err(Unsupported) } else { Ok(Self::Untyped) } };
        let offset = if offset == -1 { 0 } else { offset };
        if length < 0 || offset < 0 { return Err(Invalid); }
        let format = match format { "TEXT" => QuoteFormat::Plain, "HTML" => QuoteFormat::Html, _ => return Err(Invalid) };
        Ok(Self::Written(format, StrictSpan { offset, length }))
    }

    pub fn footer(quote: usize, value: i32) -> Result<Option<i32>, StrictDraftError> {
        if quote == 0 || value == -1 { return Ok(None); }
        if value < 0 || value as usize > quote { return Err(StrictDraftError::Invalid); }
        Ok(Some(value))
    }

    pub fn alternative(present: bool, offset: i32, length: i32) -> Result<Option<StrictSpan>, StrictDraftError> {
        // Invalid metadata is still invalid on a missing alternative. An
        // absent field is not invalid, and never selects the alternative.
        if offset < -1 || length < -1 { return Err(StrictDraftError::Invalid); }
        Ok((present && offset >= 0 && length >= 0).then_some(StrictSpan { offset, length }))
    }
}

#[test]
fn strict_draft_keeps_untyped_fallback_and_distinguishes_absent_from_invalid_metadata() {
    use StrictDraftBody as D;
    use StrictDraftError::{Invalid, Unsupported};
    assert!(matches!(D::plan(false, None, -2, -2), Ok(D::Untyped)));
    assert!(matches!(D::plan(true, None, -2, -2), Err(Unsupported)));
    assert!(matches!(D::plan(true, Some("AUTO"), 0, 1), Err(Invalid)));
    assert!(matches!(D::plan(true, Some("TEXT"), -1, 1), Ok(D::Written(QuoteFormat::Plain, StrictSpan { offset: 0, length: 1 }))));
    assert!(matches!(D::plan(true, Some("HTML"), -1, -1), Err(Invalid)));
    assert!(!(StrictSpan { offset: i32::MAX, length: 1 }).fits(i32::MAX));
    assert_eq!(D::footer(0, -2), Ok(None));
    assert_eq!(D::footer(1, -2), Err(Invalid));
    assert_eq!(D::footer(1, 2), Err(Invalid));
    assert_eq!(D::alternative(false, -2, -1), Err(Invalid));
    assert_eq!(D::alternative(true, 7, -1), Ok(None));
}

#[test]
fn draft_hydration_retains_plain_fallback_without_widening_html_recovery() {
    let plain = DraftHydration::from_plan(1).unwrap();
    assert!(!plain.requires_split(false));
    assert!(plain.accepts_range(-1, false));
    let rich = DraftHydration::from_plan(3 | 16).unwrap();
    assert!(rich.html() && rich.alternative && rich.requires_split(false));
    assert!(!rich.accepts_range(-1, false));
    assert!(rich.accepts_range(0, true));
    let recovery = DraftHydration::from_plan(1 | 4 | 16).unwrap();
    assert!(!recovery.accepts_range(0, true));
    assert!(recovery.accepts_range(0, false));
    assert!(DraftHydration::from_plan(-1).is_none());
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

/// App-owned quote controls, separate from native views, edited text and the
/// lifecycle of the source. Android can have no known persisted body format.
struct QuoteControls {
    mode: QuoteMode,
    format: Option<QuoteFormat>,
    force_plain: bool,
    generated_hides_zone: Option<bool>,
}

impl QuoteControls {
    fn mode_tag(mode: QuoteMode) -> i32 {
        match mode { QuoteMode::None => 0, QuoteMode::Hide => 1, QuoteMode::Show => 2 }
    }

    fn from_mode_tag(tag: i32) -> QuoteMode {
        match tag { 1 => QuoteMode::Hide, 2 => QuoteMode::Show, _ => QuoteMode::None }
    }

    fn from_format_tag(tag: i32) -> Option<QuoteFormat> {
        match tag { 1 => Some(QuoteFormat::Plain), 2 => Some(QuoteFormat::Html), _ => None }
    }

    fn wire(&self) -> i32 {
        let format = match self.format { None => 0, Some(QuoteFormat::Plain) => 1, Some(QuoteFormat::Html) => 2 };
        let generated = match self.generated_hides_zone { None => 0, Some(false) => 32, Some(true) => 96 };
        Self::mode_tag(self.mode) | (format << 2) | (i32::from(self.force_plain) << 4) | generated
    }

    fn from_wire(state: i32) -> Self {
        Self { mode: Self::from_mode_tag(state & 3), format: Self::from_format_tag((state >> 2) & 3),
            force_plain: state & 16 != 0, generated_hides_zone: if state & 32 != 0 { Some(state & 64 != 0) } else { None } }
    }

    fn needs_date_refresh(&self, hides_zone: bool) -> bool {
        self.generated_hides_zone.is_some_and(|previous| previous != hides_zone)
    }

    fn set_generated(&mut self, mode: QuoteMode, hides_zone: bool) {
        self.mode = mode;
        self.generated_hides_zone = Some(hides_zone);
    }

    fn view(&self) -> QuoteView {
        match (self.mode, self.format) {
            (QuoteMode::None, _) => QuoteView::Absent,
            (QuoteMode::Hide, _) => QuoteView::ShowButton,
            (QuoteMode::Show, Some(QuoteFormat::Html)) => QuoteView::HtmlPreview,
            (QuoteMode::Show, _) => QuoteView::PlainEditor,
        }
    }
}

/// Protocol for the Android quote adapter. RefreshDate only projects whether
/// a source read is needed; the platform must reject it if its text was edited.
pub fn quote_control(state: i32, event: i32, value: i32) -> i32 {
    let mut quote = QuoteControls::from_wire(state);
    match event {
        1 => quote.mode = QuoteControls::from_mode_tag(value),
        2 => quote.format = QuoteControls::from_format_tag(value),
        3 => quote.force_plain = true,
        4 => quote.generated_hides_zone = None,
        5 => quote.set_generated(QuoteControls::from_mode_tag(value & 3), value & 4 != 0),
        6 => return i32::from(quote.needs_date_refresh(value != 0)),
        7 => quote = QuoteControls::from_wire(value & 31),
        _ => {}
    }
    quote.wire()
}

#[test]
fn android_quote_retains_persisted_null_format_and_keeps_generation_out_of_snapshot() {
    let show_unknown = quote_control(0, 1, 2);
    assert_eq!(show_unknown, 2);
    assert_eq!(QuoteControls::from_wire(show_unknown).view(), QuoteView::PlainEditor);
    let rich = quote_control(quote_control(show_unknown, 2, 2), 5, 2 | 4);
    assert_eq!(QuoteControls::from_wire(rich).view(), QuoteView::HtmlPreview);
    assert_eq!(quote_control(rich, 6, 0), 1);
    assert_eq!(quote_control(rich, 6, 1), 0);
    let edit_pending = quote_control(rich, 3, 0);
    assert_eq!(QuoteControls::from_wire(edit_pending).view(), QuoteView::HtmlPreview);
    let hidden = quote_control(edit_pending, 1, 1);
    assert_eq!(QuoteControls::from_wire(hidden).view(), QuoteView::ShowButton);
    assert_eq!(quote_control(hidden, 7, edit_pending), 26);
    let reopened = quote_control(hidden, 7, edit_pending);
    assert_eq!(quote_control(reopened, 6, 0), 0);
    assert_eq!(quote_control(quote_control(hidden, 4, 0), 6, 0), 0);
}

pub struct QuoteState {
    controls: QuoteControls,
    style: QuoteStyle,
    html: Option<QuoteHtml>,
    plain: Vec<u16>,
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
            controls: QuoteControls { mode, format: Some(format), force_plain, generated_hides_zone: None },
            style,
            html,
            plain: to_lf_owned(plain),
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
        self.style = style;
        self.controls.format = Some(format);
        self.plain = to_lf_owned(plain);
        self.controls.set_generated(mode, hides_zone);
    }

    pub fn needs_date_refresh(&self, hides_zone: bool) -> bool {
        self.controls.needs_date_refresh(hides_zone)
    }

    pub fn mode(&self) -> QuoteMode {
        self.controls.mode
    }

    pub fn style(&self) -> QuoteStyle {
        self.style
    }

    pub fn format(&self) -> QuoteFormat {
        self.controls.format.unwrap_or(QuoteFormat::Plain)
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
        self.controls.view()
    }

    pub fn set_visible(&mut self, visible: bool) -> bool {
        if self.controls.mode == QuoteMode::None {
            return false;
        }
        let mode = if visible { QuoteMode::Show } else { QuoteMode::Hide };
        let changed = self.controls.mode != mode;
        self.controls.mode = mode;
        changed
    }

    /// The caller reloads the original quote as plain text using its source
    /// owner. Until that succeeds, retain the existing HTML and editor content.
    pub fn begin_plain_edit(&mut self) -> bool {
        if self.view() != QuoteView::HtmlPreview {
            return false;
        }
        self.controls.force_plain = true;
        true
    }

    pub fn force_plain(&self) -> bool {
        self.controls.force_plain
    }

    pub fn message_format(&self, requires_text: bool) -> ComposeFormat {
        compose_format(
            self.controls.mode == QuoteMode::Show,
            self.controls.force_plain,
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
        self.controls.generated_hides_zone = None;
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
    let body = compose_quote::reply_body(body, strip_reply_signature);
    match kind {
        PlainQuote::Prefix { attribution, prefix, rules } => compose_quote::prefix_quote(attribution, body, prefix, rules),
        PlainQuote::Header { separator, lines } => compose_quote::header_lines(separator, lines.iter().copied(), body),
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
