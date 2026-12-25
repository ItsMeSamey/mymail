//! Reader actions belong to the exact link and body publication the user acted on.
use crate::{draft::DraftSession, reader_navigation::ReaderVisit, App};
use mail_reader_document::ReaderLink;
use std::borrow::Cow;

/// Distinguish local actions by the path addressee. Query recipients and message
/// content do not belong on the menu or in its accessible name.
pub(crate) fn compose_link_caption(compose: &'static str, uri: &str) -> Cow<'static, str> {
    let Some(recipient) = mail_backend::draft::mailto::path_recipient(uri) else { return Cow::Borrowed(compose) };
    let mut caption = String::from(compose);
    caption.push_str(" — ");
    let mut chars = recipient.trim().chars();
    caption.extend(chars.by_ref().take(96));
    if chars.next().is_some() { caption.push('…'); }
    Cow::Owned(caption)
}

#[derive(Debug, Eq, PartialEq)]
pub(crate) struct LinkCopyOffer {
    scene: (ReaderVisit, u64),
    index: usize,
    pub(crate) target: String,
}

impl LinkCopyOffer {
    pub(crate) fn index(&self) -> usize { self.index }

    // Only validated web and mailto targets enter an offer. A mail action copies
    // the decoded path, never the draft's To/Cc/Bcc, subject, body or fragment.
    pub(crate) fn is_email(&self) -> bool {
        self.target.get(..7).is_some_and(|s| s.eq_ignore_ascii_case("mailto:"))
    }

    fn clipboard_text(&self) -> Option<Cow<'_, str>> {
        if self.is_email() { mail_backend::draft::mailto::path_recipient(&self.target) }
        else { Some(Cow::Borrowed(&self.target)) }
    }

    pub(crate) fn has_copy_action(&self) -> bool { self.clipboard_text().is_some() }
}

pub(crate) enum ReaderLinkAction {
    Web(String),
    Compose(DraftSession),
}

impl App {
    pub(crate) fn drawn_link_scene(&self) -> Option<(ReaderVisit, u64)> {
        if self.body_publication == 0 || self.reader.links.is_empty() { return None; }
        Some((self.drawn_reader_visit()?, self.body_publication))
    }

    fn link_offer(&self, index: usize, target: &str) -> Option<LinkCopyOffer> {
        Some(LinkCopyOffer { scene: self.drawn_link_scene()?, index, target: target.to_owned() })
    }

    pub(crate) fn offer_reader_link(&self, index: usize) -> Option<LinkCopyOffer> {
        let link = self.reader.links.get(index)?;
        self.link_offer(index, link.web_target().or_else(|| link.mailto_target())?)
    }

    pub(crate) fn offer_reader_link_at(&self, byte: usize) -> Option<LinkCopyOffer> {
        self.offer_reader_link(self.reader.link_index_at(byte)?)
    }

    pub(crate) fn offer_link_copy(&self, index: usize) -> Option<LinkCopyOffer> {
        let offer = self.offer_reader_link(index)?;
        offer.has_copy_action().then_some(offer)
    }

    fn current_link(&self, offer: &LinkCopyOffer) -> Option<&ReaderLink> {
        let link = self.reader.links.get(offer.index)?;
        (self.drawn_link_scene()? == offer.scene && link.target == offer.target
            && self.reader_page_current()).then_some(link)
    }

    pub(crate) fn link_to_copy<'a>(&self, offer: &'a LinkCopyOffer) -> Option<Cow<'a, str>> {
        self.current_link(offer)?;
        offer.clipboard_text()
    }

    fn text_for_link(&self, link: &ReaderLink) -> Option<&str> {
        link.web_target()?;
        // An embedded image carries an object position and a fallback caption.
        // These are not a text anchor to copy. Never substitute its CID or URL.
        if self.reader.inline_cids.iter().any(|img| img.at < link.end && img.label_end > link.start) {
            return None;
        }
        self.reader.text.get(link.start..link.end).filter(|text| !text.is_empty())
    }

    pub(crate) fn offers_link_text(&self, index: usize) -> bool {
        self.reader.links.get(index).and_then(|link| self.text_for_link(link)).is_some()
    }

    pub(crate) fn link_text_to_copy(&self, offer: &LinkCopyOffer) -> Option<&str> {
        self.text_for_link(self.current_link(offer)?)
    }

    pub(crate) fn reader_link_action(&self, offer: &LinkCopyOffer) -> Option<ReaderLinkAction> {
        let link = self.current_link(offer)?;
        if let Some(web) = link.web_target() { return Some(ReaderLinkAction::Web(web.to_owned())); }
        // Reuse desktop mailto launch semantics. Never hand a refused compose URI to the OS.
        let fields = mail_backend::draft::mailto::parse(link.mailto_target()?).ok()?;
        Some(ReaderLinkAction::Compose(DraftSession::unsaved(fields)))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{reader_load::ReadResult, tests::Fixture, ReaderDocument};

    fn open() -> (Fixture, App) {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET mime_type='text/html',
            data=CAST('<p><a href=\"https://example.invalid/mail?q=2&amp;v=7#there\">Café ☕</a></p>' AS BLOB) WHERE id=20");
        let mut app = App::open(&f.path());
        app.select_message(10);
        (f, app)
    }

    #[test]
    fn copying_text_uses_the_drawn_unicode_range_not_the_url_or_image_label() {
        let (f, mut app) = open();
        let offer = app.offer_link_copy(0).unwrap();
        assert!(app.offers_link_text(0));
        assert_eq!(app.link_text_to_copy(&offer), Some("Café ☕"));
        let sql = cr#"UPDATE message_parts SET data=CAST('<a href="https://example.invalid/mail?q=2&amp;v=7#there"><b>New</b> label</a> /
            <a href="https://example.invalid/logo"><img src="cid:logo" alt="Photo"></a> /
            <a href="mailto:a@example.invalid">Email</a>' AS BLOB) WHERE id=20"#;
        f.exec(sql);
        assert!(app.link_text_to_copy(&offer).is_none());
        let mut next = App::open(&f.path()); next.select_message(10);
        assert_eq!(next.link_text_to_copy(&next.offer_link_copy(0).unwrap()), Some("New label"));
        assert!(next.link_text_to_copy(&offer).is_none() && !next.offers_link_text(1) && !next.offers_link_text(2));
    }

    #[test]
    fn authored_mailto_opens_only_an_unsaved_draft_for_the_exact_visible_anchor() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET mime_type='text/html',
            data=CAST('<p>☕ <a href=\"https://desk.invalid/\">Contact</a> /
            <a style=\"text-decoration:none\" href=\"MAILTO:%22Doe%2C%20Ada%22%20%3Cada%40desk.invalid%3E?to=team%40desk.invalid&amp;cc=c%40desk.invalid&amp;bcc=b%40desk.invalid&amp;subject=R%C3%A9%26%3F&amp;subject=ignored&amp;body=a+b%0D%0Ac&amp;in-reply-to=%3Cthread%40desk.invalid%3E\">Contact</a> /
            <a href=\"mailto:?subject=Review\">Empty To</a> /
            <a href=\"mailto:x@desk.invalid?subject=a%0Ab\">Invalid header</a></p>' AS BLOB) WHERE id=20");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let caption = "Contact";
        let first = app.reader.text.find(caption).unwrap();
        let second = app.reader.text.rfind(caption).unwrap();
        assert_ne!(first, second);
        let underlined = |byte| app.reader.spans.iter().any(|s| s.start <= byte && byte < s.end
            && s.style.contains(mail_reader_document::InlineStyle::UNDERLINE));
        assert!(underlined(first) && !underlined(second));
        let web = app.offer_reader_link_at(first).unwrap();
        assert!(matches!(app.reader_link_action(&web), Some(ReaderLinkAction::Web(s)) if s == "https://desk.invalid/"));
        let offer = app.offer_reader_link_at(second).unwrap();
        assert_eq!(Some(&offer), app.offer_reader_link(1).as_ref());
        assert!(app.offer_reader_link_at(second + caption.len()).is_none());
        assert_eq!(app.offer_link_copy(1).as_ref(), Some(&offer));
        assert_eq!(app.link_to_copy(&offer).as_deref(), Some(r#""Doe, Ada" <ada@desk.invalid>"#));
        let Some(ReaderLinkAction::Compose(draft)) = app.reader_link_action(&offer) else { panic!("not a local draft") };
        assert!(draft.key().is_none() && !draft.is_dirty());
        let fields = draft.fields();
        assert_eq!(fields.to, "\"Doe, Ada\" <ada@desk.invalid>, team@desk.invalid");
        assert_eq!((&*fields.cc, &*fields.bcc), ("c@desk.invalid", "b@desk.invalid"));
        assert_eq!((&*fields.subject, &*fields.body), ("Ré&?", "a+b\nc"));
        assert_eq!(fields.in_reply_to.as_ref().unwrap().message_id(), "<thread@desk.invalid>");
        assert!(!fields.request_read_receipt);
        let empty = app.offer_reader_link(2).unwrap();
        assert!(matches!(app.reader_link_action(&empty), Some(ReaderLinkAction::Compose(d)) if
            d.fields().to.is_empty() && d.fields().subject == "Review"));
        assert!(app.offer_link_copy(2).is_none() && app.link_to_copy(&empty).is_none());
        let invalid = app.offer_reader_link(3).unwrap();
        // A malformed Subject cannot launch a draft or add text to the copied path.
        assert!(app.reader_link_action(&invalid).is_none());
        assert_eq!(app.link_to_copy(&invalid).as_deref(), Some("x@desk.invalid"));

        // The new publication still contains the very same caption, index and URI.
        app.select_message(10);
        let fresh = app.offer_reader_link(1).unwrap();
        assert_ne!(offer, fresh);
        assert!(app.link_to_copy(&offer).is_none());
        assert!(app.reader_link_action(&offer).is_none());
        f.exec(c"UPDATE messages SET date=date+1 WHERE id=10");
        assert!(app.reader_link_action(&fresh).is_none());
        app.dismiss_reader();
        assert!(app.reader_link_action(&fresh).is_none());
    }

    #[test]
    fn copy_uses_the_offered_destination_of_the_current_delivered_body() {
        let (f, mut app) = open();
        let target = "https://example.invalid/mail?q=2&v=7#there";
        let offer = app.offer_link_copy(0).unwrap();
        assert!(app.reader.text.contains("Café ☕"));
        assert_eq!(app.link_to_copy(&offer).as_deref(), Some(target));
        assert!(app.offer_link_copy(1).is_none());

        let (_other, replacement) = open();
        assert_eq!(app.reader_header_key(), replacement.reader_header_key());
        assert!(replacement.link_to_copy(&offer).is_none()); // same row and URL, different open file

        let request = app.reader_header_key().unwrap();
        let deliver = |app: &mut App, request| {
            let scene = ReaderDocument::from_html("<a href='https://example.invalid/mail?q=2&amp;v=7#there'>Updated</a>");
            let result = ReadResult { request, source: app.source_file.clone(), scene: scene.map_err(String::from),
                reply: None, recipients: None, forward: None };
            assert!(app.finish_reader(result));
        };
        deliver(&mut app, request);
        assert!(app.link_to_copy(&offer).is_none()); // second publication of this very same visit
        let refreshed = app.offer_link_copy(0).unwrap();
        assert_eq!(app.link_to_copy(&refreshed).as_deref(), Some(target));
        let pending = app.begin_reader(10).unwrap();
        assert!(app.offer_link_copy(0).is_none() && app.link_to_copy(&refreshed).is_none());
        deliver(&mut app, pending);
        let current = app.offer_link_copy(0).unwrap();
        f.exec(c"UPDATE messages SET date=date+1 WHERE id=10");
        assert!(app.link_to_copy(&current).is_none());
        app.dismiss_reader();
        assert!(app.drawn_link_scene().is_none());
    }
}
