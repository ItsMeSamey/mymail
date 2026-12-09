//! Show the locally stored header fields only on an explicit action for the selected reader.
use crate::{reader_navigation::ReaderVisit, App};
mod text;
pub(crate) use text::display;

#[derive(Debug, Eq, PartialEq)]
pub(crate) enum HeaderDisclosure {
    Stale,
    Unavailable,
    Text(String),
}

impl App {
    pub(crate) fn stored_reader_headers(&self, visit: &ReaderVisit) -> HeaderDisclosure {
        use HeaderDisclosure::*;
        let current = || self.drawn_reader_visit().as_ref() == Some(visit) && self.reader_page_current();
        let Some(store) = self.store.as_ref().filter(|_| current()) else { return Stale };
        let result = store.stored_reader_headers(visit.key.folder, visit.key.id);
        // A file may have been replaced or a different process may have changed the
        // selected page while we read its snapshot. Never publish that old copy.
        if !current() { return Stale; }
        match result {
            Ok(Some(fields)) => Text(fields),
            _ => Unavailable,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn show_headers_requires_the_same_visit_page_and_open_file() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"UPDATE message_parts SET header=CAST('X-Trace: first' || char(13,10) ||
            'x-trace: second' || char(13,10,9) || 'hop' AS BLOB) WHERE id=20");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let first = app.drawn_reader_visit().unwrap();
        let fields = HeaderDisclosure::Text("X-Trace: first\n\nx-trace: second\thop".into());
        assert_eq!(app.stored_reader_headers(&first), fields);
        app.dismiss_reader();
        assert!(app.drawn_reader_visit().is_none());
        assert_eq!(app.stored_reader_headers(&first), HeaderDisclosure::Stale);
        app.select_message(10);
        let reopened = app.drawn_reader_visit().unwrap();
        assert_ne!(reopened, first);
        assert_eq!(app.stored_reader_headers(&first), HeaderDisclosure::Stale);
        assert_eq!(app.stored_reader_headers(&reopened), fields);
        let other = Fixture::new();
        other.populate();
        let mut other_app = App::open(&other.path());
        other_app.select_message(10);
        let other_visit = other_app.drawn_reader_visit().unwrap();
        assert_eq!(first.key, other_visit.key);
        assert_eq!(other_app.stored_reader_headers(&first), HeaderDisclosure::Stale);
        assert_eq!(other_app.stored_reader_headers(&other_visit), HeaderDisclosure::Unavailable);
        f.exec(c"UPDATE message_parts SET header=x'' WHERE id=20");
        assert_eq!(app.stored_reader_headers(&reopened), HeaderDisclosure::Stale);
    }
}
