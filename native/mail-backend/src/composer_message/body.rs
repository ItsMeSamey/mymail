//! TextBodyBuilder placement and UTF-16 draft body ranges. HTML conversion and
//! signature sanitization must precede this assembly, never follow insertion.
use alloc::vec::Vec;
use crate::compose_presentation::QuoteHtml;

#[derive(Clone, Copy, Default)]
pub struct BodyOptions {
    pub include_quote: bool,
    pub reply_after_quote: bool,
    pub signature_before_quote: bool,
    pub append_signature: bool,
    /// Whether the original signature was nonempty before HTML conversion.
    pub original_signature_present: bool,
    pub insert_separator: bool,
}
pub struct BuiltBody {
    pub text: Vec<u16>,
    pub composed_offset: usize,
    pub composed_length: usize,
}
fn ascii(out: &mut Vec<u16>, value: &str) { out.extend(value.bytes().map(u16::from)); }
fn signature_plain(out: &mut Vec<u16>, signature: &[u16], original_present: bool) {
    if original_present { ascii(out, "\r\n"); out.extend_from_slice(signature); }
}
/// `signature` is plain text (HTML signatures must already be converted).
pub fn build_plain(content: &[u16], signature: &[u16], quote: &[u16], options: BodyOptions) -> BuiltBody {
    let mut text = Vec::new();
    let mut offset = 0;
    if options.include_quote && options.reply_after_quote {
        text.extend_from_slice(quote);
        ascii(&mut text, "\r\n");
        offset = text.len();
    }
    text.extend_from_slice(content);
    let early = options.reply_after_quote || options.signature_before_quote;
    if options.append_signature && (!options.include_quote || early) { signature_plain(&mut text, signature, options.original_signature_present); }
    if options.include_quote && !options.reply_after_quote {
        ascii(&mut text, "\r\n\r\n");
        text.extend_from_slice(quote);
    }
    if options.include_quote && options.append_signature && !early { signature_plain(&mut text, signature, options.original_signature_present); }
    BuiltBody { text, composed_offset: offset, composed_length: content.len() }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum BodyError { MissingHtmlQuote }
/// `content_fragment` is textToHtmlFragment output; `signature_fragment` is
/// either sanitized HTML or converted plain signature. Raw HTML is not accepted
/// as user text by this interface. The borrowed quote is never mutated.
pub fn build_html(content_fragment: &[u16], signature_fragment: &[u16], quote: Option<&QuoteHtml>, options: BodyOptions) -> Result<BuiltBody, BodyError> {
    let mut user = Vec::new();
    let mut offset = 0;
    if options.include_quote && options.reply_after_quote && options.insert_separator {
        ascii(&mut user, "<br clear=\"all\">");
        offset = user.len();
    }
    user.extend_from_slice(content_fragment);
    let early = options.reply_after_quote || options.signature_before_quote;
    if options.append_signature && (!options.include_quote || early) { user.extend_from_slice(signature_fragment); }
    let text;
    if options.include_quote {
        let quote = quote.ok_or(BodyError::MissingHtmlQuote)?;
        // InsertableHtmlContent setters normalize invalid header to zero and
        // invalid footer to source length; preserve that source behavior.
        let header = if quote.header <= quote.source.len() { quote.header } else { 0 };
        let footer = quote.footer.min(quote.source.len());
        if !options.reply_after_quote && options.insert_separator { ascii(&mut user, "<br><br>"); }
        let mut source = quote.source.clone();
        if options.append_signature && !early {
            source.splice(footer..footer, signature_fragment.iter().copied());
        }
        let insertion = if options.reply_after_quote { footer } else { header };
        offset += insertion;
        source.splice(insertion..insertion, user);
        text = source;
    } else {
        let mut document = Vec::new();
        ascii(&mut document, "<!DOCTYPE html><html><body>");
        offset = document.len();
        document.extend(user);
        ascii(&mut document, "</body></html>");
        text = document;
    }
    Ok(BuiltBody { text, composed_offset: offset, composed_length: content_fragment.len() })
}
