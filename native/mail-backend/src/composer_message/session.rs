//! Normal composer-to-message boundary. Uses the live owner, never a separately
//! editable copy of its contents; clocks, account policy and entropy stay inputs.
use alloc::{string::String, vec::Vec};
use crate::compose_envelope::ComposeFormat;
use crate::compose_presentation::{QuoteMode, QuoteStyle};
use crate::compose_recipients::{RecipientEntry, RecipientField};
use crate::composer_session::{Callback, ComposerSession};
use crate::composer_session::draft_revision::SaveTicket;
use crate::composer_session::lifecycle::{Effect, Operation, Phase, Transition};
use super::{attachments, body, conversion, draft_identity, headers, Boundaries, BuildError, BuildInput, BuiltMessage, CryptoRequest, Header};

/// Freshly resolved account policy and platform facts. `original_message` is
/// the existing wire identity of session.source().reference(), not a new format.
/// The caller supplies a UTF-16 editor cursor and never derives it from bytes.
pub struct BuildContext<'a> {
    pub account_id: &'a str,
    pub message_id: &'a crate::draft::ReplyId,
    pub sent_unix_seconds: i64,
    pub utc_offset_minutes: i16,
    pub hide_time_zone: bool,
    pub hide_user_agent: bool,
    pub user_agent: Option<&'a str>,
    pub requires_text: bool,
    pub signature_before_quote: bool,
    pub reply_after_quote: bool,
    pub cursor_position: i32,
    pub original_message: Option<&'a str>,
    pub boundaries: Boundaries,
    pub pgp_inline: bool,
    pub crypto_required: bool,
    pub crypto_policy: Option<String>,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SessionBuildError {
    StaleOperation, AccountChanged, QuoteRefreshRequired, PendingQuote,
    InvalidRecipients, InvalidReplyTo, InvalidCursor, InvalidUtf16, MissingCryptoPolicy,
    Header(headers::HeaderError), Body(body::BodyError), Message(BuildError), SpanOverflow,
}
/// Crypto output is explicitly not the final message to save or queue. Its
/// provider must complete before reporting BuildSucceeded to the lifecycle.
pub enum BuildOutput { Message(BuiltMessage), Crypto(CryptoRequest) }
pub struct BuildIntent {
    pub operation: Callback<Operation>,
    pub output: BuildOutput,
    pub draft_ticket: Option<Callback<SaveTicket>>,
}

impl ComposerSession {
    /// Consume a BuildDraft/BuildSend effect against its exact active operation.
    /// This constructs memory only: no provider invocation, save, enqueue or I/O.
    pub fn build_message(&self, receipt: Callback<Transition>, context: BuildContext<'_>)
        -> Result<BuildIntent, SessionBuildError>
    {
        let is_draft = match (receipt.token.effect, self.phase()) {
            (Effect::BuildDraft, Phase::BuildingDraft) => true,
            (Effect::BuildSend, Phase::BuildingSend) => false,
            _ => return Err(SessionBuildError::StaleOperation),
        };
        let operation = receipt.token.operation.ok_or(SessionBuildError::StaleOperation)?;
        if receipt.session != self.id() || self.active_operation() != Some(operation) {
            return Err(SessionBuildError::StaleOperation);
        }
        let identity_owner = self.identity();
        let identity = &identity_owner.current().identity;
        if context.account_id != identity_owner.current().account_id {
            return Err(SessionBuildError::AccountChanged);
        }
        if context.cursor_position < -1 || context.cursor_position as i64 > self.body().encode_utf16().count() as i64 {
            return Err(SessionBuildError::InvalidCursor);
        }
        let quote = self.quote().state();
        if self.quote().pending().is_some() { return Err(SessionBuildError::PendingQuote); }
        if quote.needs_date_refresh(context.hide_time_zone) { return Err(SessionBuildError::QuoteRefreshRequired); }
        let format = quote.message_format(context.requires_text || context.pgp_inline);
        let from = RecipientEntry { address: identity.email.clone().unwrap_or_default(), name: identity.name.clone() };
        let to = recipients(self, RecipientField::To)?;
        let cc = recipients(self, RecipientField::Cc)?;
        let bcc = recipients(self, RecipientField::Bcc)?;
        let reply_to = parse_addresses(self.reply_to()).map_err(|_| SessionBuildError::InvalidReplyTo)?;
        let built_headers = headers::build(headers::HeaderInput {
            from: &from, to: &to, cc: &cc, bcc: &bcc, reply_to: &reply_to,
            subject: self.subject(), user_agent: if context.hide_user_agent { None } else { context.user_agent },
            thread: None, message_id: context.message_id, sent_unix_seconds: context.sent_unix_seconds,
            utc_offset_minutes: context.utc_offset_minutes, hide_time_zone: context.hide_time_zone,
            request_read_receipt: self.request_read_receipt(), is_draft, pgp_inline: context.pgp_inline,
        }).map_err(SessionBuildError::Header)?;
        let mut message_headers: Vec<Header> = built_headers.fields.iter().map(|header|
            Header { name: String::from(header.name()), value: String::from(header.value()) }).collect();
        // These are already the owner's intended outgoing values. Do not append
        // the parent twice or substitute a draft message's own Message-ID.
        if let Some(value) = self.replied_to() {
            message_headers.push(Header { name: String::from("In-Reply-To"), value: String::from(value) });
        }
        if let Some(value) = self.references() {
            message_headers.push(Header { name: String::from("References"), value: String::from(value) });
        }
        let content = crlf(self.body());
        let signature = String::from_utf16(&identity_owner.signature().editable_value_crlf())
            .map_err(|_| SessionBuildError::InvalidUtf16)?;
        let plain_signature = if identity.signature_is_html { conversion::html_to_text(&signature) } else { signature.clone() };
        let include_quote = is_draft || quote.mode() == QuoteMode::Show;
        let options = body::BodyOptions {
            include_quote: include_quote && !quote.plain().is_empty(),
            reply_after_quote: context.reply_after_quote,
            signature_before_quote: context.signature_before_quote,
            append_signature: !is_draft && identity.signature_use,
            original_signature_present: !signature.is_empty(), insert_separator: !is_draft,
        };
        let plain = body::build_plain(&content.encode_utf16().collect::<Vec<_>>(),
            &plain_signature.encode_utf16().collect::<Vec<_>>(), &quote.plain_crlf(), options);
        let html = if format == ComposeFormat::Html {
            let fragment = conversion::text_to_html_fragment(&content);
            let signature_fragment = if identity.signature_is_html { conversion::sanitize_signature(&signature) }
                else { conversion::text_to_html_fragment(&signature) };
            Some(body::build_html(&fragment.encode_utf16().collect::<Vec<_>>(),
                &signature_fragment.encode_utf16().collect::<Vec<_>>(), quote.html(),
                body::BodyOptions { include_quote: include_quote && quote.html().is_some(), ..options })
                .map_err(SessionBuildError::Body)?)
        } else { None };
        let plain_text = String::from_utf16(&plain.text).map_err(|_| SessionBuildError::InvalidUtf16)?;
        let html_text = html.as_ref().map(|body| String::from_utf16(&body.text))
            .transpose().map_err(|_| SessionBuildError::InvalidUtf16)?;
        let primary = html.as_ref().unwrap_or(&plain);
        let identity_header = if is_draft {
            Some(draft_identity::build(&draft_identity::BuildIdentityHeader {
                body_text: html_text.as_deref().unwrap_or(&plain_text), body_span: Some(span(primary)?),
                plain_body: if html.is_some() { Some(Some(span(&plain)?)) } else { None },
                footer_offset: quote.html().map(|html| i32::try_from(html.footer)).transpose().map_err(|_| SessionBuildError::SpanOverflow)?,
                quote_style: match quote.style() { QuoteStyle::Prefix => "PREFIX", QuoteStyle::Header => "HEADER" },
                message_format: if format == ComposeFormat::Html { "HTML" } else { "TEXT" },
                signature_use: identity.signature_use, signature_changed: identity_owner.signature_changed(),
                signature: Some(&signature), signature_is_html: identity.signature_is_html,
                identity_changed: identity_owner.identity_changed(), name: identity.name.as_deref(), email: identity.email.as_deref(),
                original_message: context.original_message, cursor_position: context.cursor_position,
                quoted_text_mode: quote.mode().saved_name(),
            }))
        } else { None };
        let attachment_parts = attachments::attachment_parts(self.attachments().attachments(), false).map_err(SessionBuildError::Message)?;
        let inline_parts = if format == ComposeFormat::Html {
            attachments::attachment_parts(self.attachments().attachments(), true).map_err(SessionBuildError::Message)?
        } else { Vec::new() };
        let input = BuildInput {
            headers: message_headers, format, plain: plain_text, html: html_text,
            attachments: attachment_parts, inline_attachments: inline_parts, boundaries: context.boundaries,
            is_draft, pgp_inline: context.pgp_inline, crypto_required: context.crypto_required,
            draft_identity_header: identity_header,
        };
        let output = if context.crypto_required {
            let policy = context.crypto_policy.filter(|value| !value.is_empty()).ok_or(SessionBuildError::MissingCryptoPolicy)?;
            BuildOutput::Crypto(super::prepare_crypto(input, policy).map_err(SessionBuildError::Message)?)
        } else { BuildOutput::Message(super::build(input).map_err(SessionBuildError::Message)?) };
        Ok(BuildIntent { operation: self.callback(operation), output,
            draft_ticket: is_draft.then(|| self.save_ticket()) })
    }
}
fn span(body: &body::BuiltBody) -> Result<draft_identity::ComposedSpan, SessionBuildError> {
    Ok(draft_identity::ComposedSpan {
        length: i32::try_from(body.composed_length).map_err(|_| SessionBuildError::SpanOverflow)?,
        offset: i32::try_from(body.composed_offset).map_err(|_| SessionBuildError::SpanOverflow)?,
    })
}
fn crlf(text: &str) -> String {
    let mut output = String::with_capacity(text.len());
    let mut previous_cr = false;
    for c in text.chars() {
        if c == '\n' && !previous_cr { output.push('\r'); }
        output.push(c); previous_cr = c == '\r';
    }
    output
}
fn parse_addresses(text: &str) -> Result<Vec<RecipientEntry>, ()> {
    crate::message_domain::address::parse_list(text, String::from).map(|entries| entries.into_iter()
        .map(|entry| RecipientEntry { address: entry.address, name: entry.personal }).collect()).map_err(|_| ())
}
fn recipients(session: &ComposerSession, field: RecipientField) -> Result<Vec<RecipientEntry>, SessionBuildError> {
    let editor = session.recipients().editor().field(field);
    let mut entries = editor.tokens().to_vec();
    // Token editor's phone-completion placeholder is not an address candidate.
    let phone_placeholder = editor.pending().strip_prefix('+').is_some_and(|digits|
        !digits.is_empty() && digits.bytes().all(|byte| byte.is_ascii_digit()));
    if !editor.pending().is_empty() && !phone_placeholder {
        let pending = parse_addresses(editor.pending()).map_err(|_| SessionBuildError::InvalidRecipients)?;
        for entry in pending { if !entries.contains(&entry) { entries.push(entry); } }
    }
    Ok(entries)
}
