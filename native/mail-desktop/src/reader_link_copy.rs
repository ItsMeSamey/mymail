//! The context menu copies the offered destination, not the rendered anchor, and never opens it.
use crate::{reader_navigation::ReaderVisit, App};

#[derive(Debug)]
pub(crate) struct LinkCopyOffer {
    scene: (ReaderVisit, u64),
    index: usize,
    pub(crate) target: String,
}

impl App {
    pub(crate) fn drawn_link_scene(&self) -> Option<(ReaderVisit, u64)> {
        if self.body_publication == 0 || self.reader.links.is_empty() { return None; }
        Some((self.drawn_reader_visit()?, self.body_publication))
    }

    pub(crate) fn offer_link_copy(&self, index: usize) -> Option<LinkCopyOffer> {
        let scene = self.drawn_link_scene()?;
        let target = self.reader.links.get(index)?.web_target()?;
        Some(LinkCopyOffer { scene, index, target: target.to_owned() })
    }

    pub(crate) fn link_to_copy(&self, offer: &LinkCopyOffer) -> Option<&str> {
        if self.drawn_link_scene()? != offer.scene || !self.reader_page_current() { return None; }
        let target = self.reader.links.get(offer.index)?.web_target()?;
        (target == offer.target).then_some(target)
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
    fn copy_uses_the_offered_destination_of_the_current_delivered_body() {
        let (f, mut app) = open();
        let target = "https://example.invalid/mail?q=2&v=7#there";
        let offer = app.offer_link_copy(0).unwrap();
        assert!(app.reader.text.contains("Café ☕"));
        assert_eq!(app.link_to_copy(&offer), Some(target));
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
        assert_eq!(app.link_to_copy(&refreshed), Some(target));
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
