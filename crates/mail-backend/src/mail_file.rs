//! Passive RFC 5322 viewing. A file never supplies an account identity or a
//! trusted reply target. Do not return active HTML or follow remote references.
use alloc::{string::String, sync::Arc};

pub use mailcraft_html::{escape, grid, Align, Block, BlockKind, Marker};

pub const MAX_BYTES: usize = 32 * 1024 * 1024;

#[derive(Clone)]
pub struct Letter {
    pub message_id: String,
    pub thread: String,
    pub reply_address: Option<String>,
    pub sender: String,
    pub participants: Arc<[(&'static str, String, String)]>,
    pub subject: String,
    pub text: String,
    /// Inert blocks and admitted bounded local raster bytes only. Never pass source markup.
    pub blocks: Arc<[Block]>,
    /// The original has bounded CSS media rules; the active reader may request another look.
    pub responsive: bool,
    /// Shared by cache hits. The reader only memoizes small documents.
    pub rendered: Arc<std::sync::OnceLock<String>>,
    pub attachments: alloc::vec::Vec<mailcraft_mime::Attachment>,
}

pub(crate) fn line(value: &str) -> String {
    value.chars().filter(|c| !c.is_control() && !matches!(c,
        '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'
    )).take(512).collect()
}

fn display_text(text:String,html:Option<&str>)->String{
    match html{
        Some(source) if source.len()>mailcraft_html::MAX_INPUT=>{
            let mut full=mail_parser::decoders::html::html_to_text(source);
            full.shrink_to_fit();
            if full.trim().is_empty(){text}else{full}
        }
        _=>text,
    }
}

/// On-demand alternative body, from the retained original only. Do not
/// build HTML blocks or retain a second large document at message open.
pub fn plain_projection(bytes:&[u8])->Option<String>{
    if bytes.is_empty()||bytes.len()>MAX_BYTES{return None;}
    let message=mailcraft_mime::parse(bytes);
    // MailCraft already prefers explicit plain MIME alternatives. Its HTML
    // fallback is bounded; only extend that fallback when the raw MIME body
    // confirms an HTML-only ordinary message. Never replace explicit plain
    // text with a different HTML alternative, including opaque signed mail.
    let html_only = message.body.html.as_deref().is_some_and(|html| {
        html.len() > mailcraft_html::MAX_INPUT &&
            mail_parser::MessageParser::default().parse(bytes).is_some_and(|raw| {
                (0..raw.html_body_count()).any(|i| {
                    raw.html_part(i as u32).is_some_and(|part| matches!(&part.body, mail_parser::PartType::Html(source) if source.as_ref()==html))
                }) &&
                    !(0..raw.text_body_count()).any(|i| {
                        raw.text_part(i as u32).is_some_and(|part| matches!(&part.body, mail_parser::PartType::Text(text) if !text.trim().is_empty()))
                    }) && mailcraft_html::text_and_hidden(html).0 == message.body.text
            })
    });
    let text = if html_only {
        display_text(message.body.text,message.body.html.as_deref())
    } else { message.body.text };
    let text = crate::calendar::fallback(bytes, text);
    (text.len()<=MAX_BYTES).then_some(text)
}

const MAX_HEADER_BYTES:usize=256*1024;
/// Ordered, decoded header fields from only the outer RFC5322 header
/// block. Never parse the body, nested attachments or remote references.
pub fn headers_projection(bytes:&[u8])->Option<Vec<(String,String)>>{
    if bytes.is_empty()||bytes.len()>MAX_BYTES{return None;}
    let prefix=&bytes[..bytes.len().min(MAX_HEADER_BYTES+4)];
    let crlf=prefix.windows(4).position(|w|w==b"\r\n\r\n").map(|i|(i,i+4));
    let lf=prefix.windows(2).position(|w|w==b"\n\n").map(|i|(i,i+2));
    let (begin,end)=crlf.into_iter().chain(lf).min_by_key(|(i,_)|*i)?;
    if begin>MAX_HEADER_BYTES{return None;}
    // Match original header-list semantics: unfold and decode each
    // field as text, preserving order and repeated fields. Explicit
    // Subject parser ensures the configured all-text fallback is used.
    let parser=mail_parser::MessageParser::new()
        .header_text(mail_parser::HeaderName::Subject).default_header_text();
    let message=parser.parse_headers(&prefix[..end])?;
    let mut headers=Vec::new();
    let mut size=0usize;
    for field in message.headers(){
        let name=field.name.as_str().to_owned();
        let value=field.value.as_text().map(str::to_owned).unwrap_or_else(||{
            prefix.get(field.offset_start as usize..field.offset_end as usize)
                .map(|raw|String::from_utf8_lossy(raw).trim().to_owned()).unwrap_or_default()
        });
        // An encoded/invalid input can expand in UTF-8. Bound the actual
        // presentation payload too, and fail explicitly rather than hide
        // headers while claiming to show the complete original.
        size=size.checked_add(name.len())?.checked_add(value.len())?;
        if size>MAX_HEADER_BYTES*3||headers.len()>=4096{return None;}
        headers.push((name,value));
    }
    (!headers.is_empty()).then_some(headers)
}

pub fn read(bytes: &[u8]) -> Option<Letter> {
    if bytes.is_empty() || bytes.len() > MAX_BYTES {
        return None;
    }
    let message = mailcraft_mime::parse(bytes);
    let responsive = message.body.html.as_deref().filter(|s|s.len()<=mailcraft_html::MAX_INPUT)
        .is_some_and(|s|!mailcraft_html::media_lists(s).is_empty());
    read_parsed(bytes,message,None,responsive)
}

/// Only the currently admitted original owns this small verdict cache. A key describes a
/// look, not a message identifier. The caller must separately authorize the exact original.
#[derive(Default)]
pub struct ResponsiveMedia {
    lists: Option<Vec<String>>,
}

impl ResponsiveMedia {
    fn look(lists:&[String],env:&mailcraft_html::Env)->String {
        let default=mailcraft_html::Env::default();
        let verdicts=mailcraft_html::media_verdicts(lists,env);
        // At the upstream collection cap the set of lists may be incomplete. Do not
        // claim equivalence between different widths in that conservative case.
        if *env==default || (lists.len()<400 && !env.dark() &&
            verdicts==mailcraft_html::media_verdicts(lists,&default)) {
            return "default".into();
        }
        let mut key=String::from(if env.dark(){"dark:"}else{"light:"});
        if lists.len()>=400 {key.push_str(&alloc::format!("{}:",env.width()));}
        key.extend(verdicts.into_iter().map(|v|if v{'1'}else{'0'}));
        key
    }

    /// No I/O. The host supplies the look it actually displays, so a discarded or
    /// canceled UI response never changes the meaning of a future unchanged result.
    pub fn project(&mut self,bytes:&[u8],width:u16,dark:bool,known:&str)
        ->Option<(String,Option<Letter>)> {
        if bytes.is_empty() || bytes.len()>MAX_BYTES || width==0 || width>16384 || known.len()>416{return None;}
        let env=mailcraft_html::Env::for_pane(width as f32,dark);
        if let Some(lists)=self.lists.as_ref(){
            if lists.is_empty(){return None;}
            let look=Self::look(lists,&env);
            if look==known{return Some((look,None));}
        }
        let message=mailcraft_mime::parse(bytes);
        let source=message.body.html.as_deref().filter(|s|s.len()<=mailcraft_html::MAX_INPUT)?;
        let lists=self.lists.get_or_insert_with(||mailcraft_html::media_lists(source));
        if lists.is_empty(){return None;}
        let look=Self::look(lists,&env);
        if look==known{return Some((look,None));}
        // Reuse the original default path for its canonical look. Alternative looks
        // go through the same typed blocks/local-raster admission, never source HTML.
        let alternate=if look=="default"{None}else{Some(env)};
        Some((look,Some(read_parsed(bytes,message,alternate,true)?)))
    }
}

fn read_parsed(bytes:&[u8],message:mailcraft_mime::Message,
    env:Option<mailcraft_html::Env>,responsive:bool)->Option<Letter> {
    let sender = match (message.from.name.is_empty(), message.from.email.is_empty()) {
        (false, false) => alloc::format!(
            "{} <{}>",
            line(&message.from.name),
            line(&message.from.email)
        ),
        (false, true) => line(&message.from.name),
        _ => line(&message.from.email),
    };
    // Suggest only a single, unmodified address. Never derive a destination
    // from display text or let a remote header supply extra recipients.
    let reply_fields = message
        .read_header
        .lines()
        .filter(|line| {
            line.split_once(':')
                .is_some_and(|(name, _)| name.eq_ignore_ascii_case("reply-to"))
        })
        .take(2)
        .count();
    let reply_address = match (reply_fields, message.reply_to.as_slice()) {
        _ if message.headers_cut || message.read_header_cut => None,
        (0, []) => match mailcraft_mime::sender(bytes) {
            mailcraft_mime::Sender::One(address) => Some(address),
            _ => None,
        },
        (1, [address]) => Some(address.email.clone()),
        _ => None,
    };
    // Preserve actual header roles. A missing To or Cc address is not evidence of Bcc.
    let mut participants = alloc::vec::Vec::new();
    for (role, addresses) in [
        ("from", core::slice::from_ref(&message.from)),
        ("to", message.to.as_slice()),
        ("cc", message.cc.as_slice()),
        ("bcc", message.bcc.as_slice()),
        ("replyTo", message.reply_to.as_slice()),
    ] {
        for address in addresses {
            if !address.email.is_empty() || !address.name.is_empty() {
                participants.push((role, line(&address.name), line(&address.email)));
            }
        }
    }
    let subject = line(&message.subject);
    // Mailcraft's text projection ends at MAX_INPUT. Convert oversized HTML
    // to inert text through the end instead of showing only its prefix.
    let text = display_text(message.body.text, message.body.html.as_deref());
    let blocks = message
        .body
        .html
        .as_deref()
        .filter(|source| source.len() <= mailcraft_html::MAX_INPUT)
        .map(|source|match env{
            Some(env)=>crate::inline_image::blocks_for_env(source,&message.attachments,&env),
            None=>crate::inline_image::blocks(source,&message.attachments),
        })
        .unwrap_or_default();
    let text = if blocks.is_empty() { crate::calendar::fallback(bytes, text) } else { text };
    let empty = text.is_empty() && blocks.is_empty();
    if text.len() > MAX_BYTES
        || (sender.is_empty() && subject.is_empty() && empty && message.attachments.is_empty())
    {
        return None;
    }
    Some(Letter {
        thread: message.references.first().filter(|s| !s.is_empty()).cloned()
            .unwrap_or_else(|| if message.in_reply_to.is_empty() { message.message_id.clone() } else { message.in_reply_to }),
        message_id: message.message_id,
        reply_address,
        sender,
        participants: participants.into(),
        subject,
        text,
        blocks: blocks.into(),
        responsive,
        rendered: Default::default(),
        attachments: message.attachments,
    })
}
