//! Reader navigation follows the published folder's local keyset order.
use crate::{App, reader_load::ReadRequest, store::{MessageRow, PageRequest}};

/// Traverse disjoint painted link ranges without wrapping or trapping focus. GTK uses UTF-8
/// byte positions in the document; RichEdit uses native character positions in its mapped ranges.
pub(crate) fn tab_link<T, P: Ord + Copy>(
    links: &[T], start: P, end: P, back: bool, span: impl Fn(&T) -> (P, P),
) -> Option<&T> {
    if start > end { return None; }
    let caret = start == end;
    let i = if back {
        links.partition_point(|link| if caret { span(link).0 < start } else { span(link).1 <= start })
            .checked_sub(1)?
    } else {
        links.partition_point(|link| if caret { span(link).1 <= end } else { span(link).0 < end })
    };
    links.get(i)
}

/// A mounted reader visit, not evidence that a particular action is permitted.
#[derive(Clone, Debug)]
pub(crate) struct ReaderVisit {
    pub(crate) key: ReadRequest,
    pub(crate) file: std::sync::Arc<std::fs::File>,
}

impl PartialEq for ReaderVisit {
    fn eq(&self, other: &Self) -> bool {
        self.key == other.key && std::sync::Arc::ptr_eq(&self.file, &other.file)
    }
}
impl Eq for ReaderVisit {}
pub(crate) type FindVisit = (ReaderVisit, u64);

/// Do not retain a query or compare its text after a native callback. Even
/// editing A → B → A or closing and reopening the same visit cancels a result.
#[derive(Default)]
pub(crate) struct FindRevision(std::cell::Cell<u64>);

impl FindRevision {
    pub(crate) fn advance(&self) -> u64 {
        let id = self.0.get().wrapping_add(1);
        self.0.set(id);
        id
    }

    pub(crate) fn owns(&self, id: u64) -> bool { self.0.get() == id }
}

/// GTK and RichEdit own their native offsets and Unicode comparisons. Only
/// retry from the far edge if an actual selection constrained the first pass.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum FindPass { Selection, Edge, Wrapped }

impl FindPass {
    pub(crate) fn plan(selected: bool) -> impl Iterator<Item = Self> {
        let first = if selected { Self::Selection } else { Self::Edge };
        std::iter::once(first).chain(selected.then_some(Self::Wrapped))
    }

    /// Search away from a selection, but into the document on an edge or wrap.
    /// The host supplies ordered bounds in its own units (GtkTextIter or RichEdit).
    pub(crate) fn origin<T>(self, backwards: bool, (first, last): (T, T)) -> T {
        match self {
            Self::Selection => if backwards { first } else { last },
            Self::Edge | Self::Wrapped => if backwards { last } else { first },
        }
    }
}

#[derive(Clone, Copy)]
pub(crate) enum Step { Previous, Next }

pub(crate) enum Target<'a> {
    Adjacent(Step),
    Hit(&'a crate::store::search::Search, usize),
}

impl<'a> From<Step> for Target<'a> {
    fn from(step: Step) -> Self { Self::Adjacent(step) }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SortShortcut { Cycle, Reverse }

pub(crate) enum ReaderShortcut { Move(Step), Reply, Forward, Compose, Sort(SortShortcut) }

impl ReaderShortcut {
    pub(crate) fn letter(value: u32) -> Option<Self> {
        match char::from_u32(value)? {
            'j' | 'p' => Some(Self::Move(Step::Previous)),
            'n' | 'k' => Some(Self::Move(Step::Next)),
            'r' => Some(Self::Reply),
            'f' => Some(Self::Forward),
            'c' => Some(Self::Compose),
            'o' => Some(Self::Sort(SortShortcut::Cycle)),
            'i' => Some(Self::Sort(SortShortcut::Reverse)),
            _ => None,
        }
    }
}

impl App {
    /// Propose the same ordering change as the stock Inbox keyboard action.
    /// The host still owns focus and commits through its ordinary sort menu.
    pub(crate) fn inbox_shortcut_sort(&self, action: SortShortcut) -> Option<crate::store::InboxSort> {
        use crate::store::SortField::*;
        if self.store.is_none() || (self.maildir_first_scan_pending() && self.messages.is_empty()) {
            return None;
        }
        let current = self.inbox_sort();
        let field = current.field();
        if action == SortShortcut::Reverse {
            return self.sort_field_available(field).then(|| current.choose(field));
        }
        // SortType.entries order, not the presentation order or persisted wire values.
        let mut next = field;
        loop {
            next = match next {
                Date => Arrival, Arrival => Subject, Subject => Sender, Sender => Unread,
                Unread => Starred, Starred => Attachment, Attachment => Date,
            };
            if next == field { return None; }
            if self.sort_field_available(next) { return Some(current.choose(next)); }
        }
    }

    pub(crate) fn drawn_reply_visit(&self) -> Option<ReaderVisit> {
        self.drawn_reply()?;
        self.drawn_reader_visit()
    }

    /// Two open files may have identical account-local row keys.
    pub(crate) fn drawn_reader_visit(&self) -> Option<ReaderVisit> {
        Some(ReaderVisit { key: self.reader_header_key()?, file: self.source_file.clone()? })
    }

    pub(crate) fn find_visit(&self) -> Option<FindVisit> {
        if self.reader_owns_status || self.body_publication == 0 || self.reader.text.is_empty()
            || !self.reader_page_current() { return None; }
        Some((self.drawn_reader_visit()?, self.body_publication))
    }

    pub(super) fn resolve_reader_heading(&self, id: i64) -> Option<String> {
        let row = self.messages.iter().find(|r| r.0 == id)?;
        // A short title is already complete: no additional schema or message lookup.
        let limit = crate::store::FEED_SUBJECT_CHARS;
        if row.1.len() < limit || row.1.chars().count() != limit { return None; }
        let store = self.store.as_ref()?;
        let folder = self.folder_id?;
        let file = self.source_file.as_deref()?;
        store.check_source(file, &self.profile).ok()?;
        let heading = store.longer_heading(folder, id, &row.1, self.refresh_source.as_ref()?)?;
        // The selected SQLite statement has now been dropped. A changed revision
        // or replaced file cannot supply a suffix to the old page.
        self.reader_page_current().then_some(heading)
    }

    pub(crate) fn heading_for<'a>(&'a self, row: &'a MessageRow, no_subject: &'a str) -> std::borrow::Cow<'a, str> {
        if self.message_id == Some(row.0) {
            if let Some(s) = &self.longer_heading { return std::borrow::Cow::Borrowed(s); }
        }
        row.display_subject(no_subject)
    }

    pub(crate) fn reader_subject_for_copy(&self, visit: &ReaderVisit, no_subject: &str) -> Option<String> {
        if self.reader_header_key()? != visit.key || !std::sync::Arc::ptr_eq(self.source_file.as_ref()?, &visit.file)
            || !self.reader_page_current() { return None; }
        Some(self.heading_for(self.messages.iter().find(|r| r.0 == visit.key.id)?, no_subject).into_owned())
    }

    pub(crate) fn open_reader_row(&self) -> Option<usize> {
        let id = self.message_id?;
        self.messages.iter().position(|row| row.0 == id)
    }

    pub(crate) fn dismiss_reader(&mut self) -> bool {
        let anchor = self.message_id.or_else(|| self.messages.first().map(|row| row.0));
        let regroup = self.store.as_ref().and_then(|s| s.clear_flag_visits(self.inbox_sort.field()));
        self.reader_generation = self.reader_generation.wrapping_add(1);
        self.message_id = None;
        self.reader_identity = Default::default();
        self.reader = Default::default();
        self.reply = None;
        self.forward = crate::reply::ForwardState::Unavailable;
        self.compact_recipients = None;
        self.longer_heading = None;
        if self.reader_owns_status {
            self.status.clear();
            self.reader_owns_status = false;
        }
        self.retained_prior_body = false;
        self.verify_page_on_delivery = false;
        self.body_publication = 0;
        anchor.zip(regroup).is_some_and(|(id,previous)| self.republish_flag_page(id,previous))
    }

    pub(crate) fn adjacent_row(&self, step: Step) -> Option<usize> {
        let id = self.reader_header_key()?.id;
        let current = self.messages.iter().position(|row| row.0 == id)?;
        let offset = match step { Step::Previous => -1, Step::Next => 1 };
        let next = current.checked_add_signed(offset)?;
        (next < self.messages.len()).then_some(next)
    }

    pub(crate) fn admit_reader_row(&mut self, index: usize, admit: impl FnOnce(ReadRequest) -> bool) -> bool {
        let (Some(folder), Some(row)) = (self.folder_id, self.messages.get(index)) else { return false };
        let request = self.next_reader_request(folder, row.0);
        if !self.reader_page_current() { return false; }
        if !admit(request) { return false; }
        self.activate_reader(request, true);
        true
    }

    pub(super) fn reader_page_current(&self) -> bool {
        self.store.as_ref().zip(self.source_file.as_ref()).is_some_and(|(store, file)|
            store.check_source(file, &self.profile).is_ok() && store.check_page_version().is_ok())
    }

    /// Only publish the new page after the host admits its reader request. Checking the
    /// revision and source protects a boundary cursor from folder edits or profile replacement.
    pub(crate) fn cross_reader_page<'a>(
        &mut self, target: impl Into<Target<'a>>, prepare: impl FnOnce(&[MessageRow], ReadRequest) -> bool,
        admit: impl FnOnce(ReadRequest) -> bool,
    ) -> Option<ReadRequest> {
        let (request, page, id) = match target.into() {
            Target::Hit(search, index) => search.resolve(self, index)?,
            Target::Adjacent(step) => {
                let active = self.reader_header_key()?;
                let (edge, request) = match step {
                    Step::Next => (self.messages.last()?, PageRequest::Older(self.older?)),
                    Step::Previous => (self.messages.first()?, PageRequest::Newer(self.newer?)),
                };
                if edge.0 != active.id { return None; }
                let store = self.store.as_ref()?;
                let page = store.adjacent_page(active.folder, request, self.inbox_sort).ok()??;
                let id = match step { Step::Next => page.rows.first()?, Step::Previous => page.rows.last()? }.0;
                (request, page, id)
            }
        };
        let reader = self.next_reader_request(self.folder_id?, id);
        if !prepare(&page.rows, reader) { return None; }
        if !self.reader_page_current() { return None; }
        if !admit(reader) { return None; }
        self.page = request;
        self.older = page.older;
        self.newer = page.newer;
        self.messages = page.rows;
        self.activate_reader(reader, true);
        Some(reader)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;

    #[test]
    fn reply_visit_matches_only_the_same_published_generation_and_original_account() {
        let open = || {
            let fixture = Fixture::new();
            fixture.populate();
            fixture.exec(c"UPDATE message_parts SET header=CAST('From: sender@example.invalid'||char(13,10) AS BLOB)");
            let mut app = App::open(&fixture.path());
            assert!(app.drawn_reply_visit().is_none());
            app.select_message(10);
            (fixture, app)
        };
        let (_a, mut a) = open();
        let (_b, b) = open();
        let first = a.drawn_reply_visit().unwrap();
        assert_eq!(Some(&first), a.drawn_reply_visit().as_ref());
        let other = b.drawn_reply_visit().unwrap();
        assert_eq!(first.key, other.key);
        assert_ne!(first, other);
        a.dismiss_reader();
        assert!(a.drawn_reply_visit().is_none());
        a.select_message(10);
        let reopened = a.drawn_reply_visit().unwrap();
        assert!(std::sync::Arc::ptr_eq(&first.file, &reopened.file));
        assert_ne!(first, reopened);
    }

    #[test]
    fn native_find_only_wraps_after_searching_from_a_selection() {
        use FindPass::*;
        assert!(FindPass::plan(false).eq([Edge]));
        assert!(FindPass::plan(true).eq([Selection, Wrapped]));
    }

    #[test]
    fn native_find_advances_past_the_selection_and_wraps_from_the_opposite_edge() {
        use FindPass::*;
        assert_eq!(Selection.origin(false, (3, 7)), 7);
        assert_eq!(Selection.origin(true, (3, 7)), 3);
        for pass in [Edge, Wrapped] {
            assert_eq!(pass.origin(false, (0, 12)), 0);
            assert_eq!(pass.origin(true, (0, 12)), 12);
        }
    }

    #[test]
    fn a_nested_search_or_equivalent_retyped_query_retires_the_old_result() {
        let id = FindRevision::default();
        let old = id.advance();
        id.advance();
        let new = id.advance();
        assert!(id.owns(new));
        assert!(!id.owns(old));
        id.advance();
        assert!(!id.owns(new));
    }

    #[test]
    fn find_is_bound_to_the_displayed_body_not_just_the_row_number() {
        let fixture = Fixture::new();
        fixture.populate();
        let mut app = App::open(&fixture.path());
        assert!(app.find_visit().is_none());
        app.select_message(10);
        let first = app.find_visit().unwrap();
        app.dismiss_reader();
        assert!(app.find_visit().is_none());
        app.select_message(10);
        assert_ne!(app.find_visit().unwrap(), first);
        fixture.exec(c"UPDATE messages SET subject='Changed' WHERE id=10");
        assert!(app.find_visit().is_none());
    }

    #[test]
    fn subject_copy_uses_displayed_heading_and_retires_across_back_profile_and_page_edits() {
        let fixture = Fixture::new();
        fixture.populate();
        fixture.exec(c"UPDATE messages SET subject='Über'||char(13,10)||'port' WHERE id=10");
        let mut app = App::open(&fixture.path());
        assert!(app.drawn_reader_visit().is_none());
        app.select_message(10);
        let offered = app.drawn_reader_visit().unwrap();
        assert_eq!(app.reader_subject_for_copy(&offered, "No subject").as_deref(), Some("Über port"));

        let other = Fixture::new();
        other.populate();
        other.exec(c"UPDATE messages SET subject='' WHERE id=10");
        let mut second = App::open(&other.path());
        second.select_message(10);
        let own = second.drawn_reader_visit().unwrap();
        assert_eq!(offered.key, own.key);
        assert!(second.reader_subject_for_copy(&offered, "Kein Betreff").is_none());
        assert_eq!(second.reader_subject_for_copy(&own, "Kein Betreff").as_deref(), Some("Kein Betreff"));

        app.dismiss_reader();
        app.select_message(10);
        assert!(app.reader_subject_for_copy(&offered, "No subject").is_none());
        let reopened = app.drawn_reader_visit().unwrap();
        fixture.exec(c"UPDATE messages SET subject='Changed' WHERE id=10");
        assert!(app.reader_subject_for_copy(&reopened, "No subject").is_none());
    }

    #[test]
    fn heading_without_body_or_reply_uses_only_the_current_selected_subject() {
        let f = Fixture::new();
        f.populate();
        let prefix = "💌".repeat(crate::store::FEED_SUBJECT_CHARS);
        let put = |tail: &str| f.exec(&std::ffi::CString::new(format!(
            "UPDATE messages SET subject='{prefix}'||char(10)||'{tail}',message_part_id=NULL WHERE id=10"
        )).unwrap());
        put("first");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let old = app.drawn_reader_visit().unwrap();
        assert!(app.body_text().is_empty() && app.drawn_reply().is_none());
        assert_eq!(app.messages[app.open_reader_row().unwrap()].1, prefix);
        assert_eq!(app.reader_subject_for_copy(&old, "No subject"), Some(format!("{prefix} first")));
        put("second");
        assert!(app.reader_subject_for_copy(&old, "No subject").is_none());
        app.reload();
        app.select_message(10);
        let current = app.drawn_reader_visit().unwrap();
        assert_eq!(app.reader_subject_for_copy(&current, "No subject"), Some(format!("{prefix} second")));
        assert!(app.reader_subject_for_copy(&old, "No subject").is_none());
        app.dismiss_reader();
        assert!(app.longer_heading.is_none() && app.reader_subject_for_copy(&current, "No subject").is_none());
    }

    #[test]
    fn dismissing_a_reader_retires_its_result_and_only_its_own_error() {
        use crate::reader_load::ReadResult;
        let fixture = Fixture::new();
        fixture.populate();
        let mut app = App::open(&fixture.path());
        let rows = app.messages.as_ptr();
        let error = |request| ReadResult { source: None, request, scene: Err("Read failed".into()), forward: None, recipients: None, reply: None };
        let first = app.begin_reader(10).unwrap();
        assert!(app.finish_reader(error(first)));
        app.dismiss_reader();
        assert!(app.status.is_empty() && app.reader_header_key().is_none());
        assert!(!app.finish_reader(error(first)));
        let next = app.begin_reader(10).unwrap();
        assert!(!app.finish_reader(error(first)));
        assert!(app.finish_reader(error(next)));
        app.set_notice("Read failed".into()); // The foreground sync now owns the same text.
        app.dismiss_reader();
        assert_eq!(app.status, crate::AppStatus::Notice("Read failed".into()));
        assert_eq!(app.messages.as_ptr(), rows);
        assert_eq!(app.folder_id, Some(1));
    }

    #[test]
    fn current_page_shortcuts_keep_the_reader_on_refusal_and_reject_a_replaced_body() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"INSERT INTO messages VALUES(12,1,'Next',0,0,1000,20,NULL);");
        let mut app = App::open(&f.path());
        app.select_message(10);
        let first = app.reader_header_key();
        assert!(!app.admit_reader_row(1, |_| false));
        assert_eq!(app.reader_header_key(), first);
        assert!(app.body_text().contains("Fixture body."));
        f.exec(c"UPDATE messages SET subject='new title' WHERE id=12;");
        assert!(!app.admit_reader_row(1, |_| panic!()));
        assert_eq!(app.reader_header_key(), first);
        assert!(app.body_text().contains("Fixture body."));
        app.reload();
        app.select_message(10);
        assert!(app.admit_reader_row(1, |_| true));
        let request = app.reader_header_key().unwrap();
        assert_eq!(request.id, 12);
        f.exec(c"DELETE FROM messages WHERE id=12;
            INSERT INTO messages VALUES(12,1,'replacement',0,0,1000,20,NULL);");
        assert!(app.finish_reader(crate::reader_load::ReadResult { source: app.source_file.clone(),
            request, scene: Ok(mail_reader_document::ReaderDocument::from_plain("replacement")), forward: None, recipients: None, reply: None,
        }));
        assert!(app.body_text().is_empty());
        assert!(app.status.text(&[]).contains("Refresh"));
    }

    #[test]
    fn adjacency_stays_on_the_published_page_and_requires_the_open_row() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<608)
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date) SELECT x,1,'row',0,0,x FROM n;");
        let mut app = App::open(&f.path());
        assert!(app.adjacent_row(Step::Next).is_none());
        let first = app.messages[0].0;
        let last = app.messages.last().unwrap().0;
        app.begin_reader(first).unwrap();
        assert_eq!(app.adjacent_row(Step::Previous), None);
        assert_eq!(app.adjacent_row(Step::Next), Some(1));
        app.begin_reader(last).unwrap();
        assert!(app.has_older());
        assert_eq!(app.adjacent_row(Step::Next), None);
        assert_eq!(app.adjacent_row(Step::Previous), Some(app.messages.len() - 2));
        app.messages.pop();
        assert_eq!(app.adjacent_row(Step::Previous), None);
        assert_eq!(app.adjacent_row(Step::Next), None);
    }

    #[test]
    fn shortcuts_cross_tied_and_null_date_pages_only_after_admission() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"DELETE FROM messages;
            WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<1003)
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id)
            SELECT x,1,'letters',0,0,CASE WHEN x>500 THEN 9 END,20 FROM n;
            INSERT INTO messages VALUES(1004,1,'deleted',1,0,9,20,NULL),
                (1005,2,'other folder',0,0,9,20,NULL),(1006,1,'empty',0,1,NULL,20,NULL);");
        let mut app = App::open(&f.path());
        app.select_message(1003);
        assert_eq!(app.cross_reader_page(Step::Previous, |_, _| panic!(), |_| panic!()), None);
        assert_eq!(app.cross_reader_page(Step::Next, |_, _| panic!(), |_| panic!()), None);
        app.select_message(504);
        let first = app.reader_header_key().unwrap();
        assert!(app.body_text().contains("Fixture body."));
        assert!(app.cross_reader_page(Step::Next, |page, req| {
            assert_eq!((page.len(), req.folder, req.id), (500, 1, 503));
            true
        }, |_| false).is_none());
        assert_eq!(app.reader_header_key(), Some(first));
        assert_eq!(app.messages.last().unwrap().0, 504);
        assert!(app.body_text().contains("Fixture body."));
        let next = app.cross_reader_page(Step::Next, |_, _| true, |_| true).unwrap();
        assert_eq!((next.id, next.generation), (503, first.generation + 1));
        assert!(app.body_text().is_empty());
        assert!(!app.finish_reader(crate::reader_load::ReadResult { source: None,
            request: first, scene: Err("retired read".into()), forward: None, recipients: None, reply: None,
        }));
        assert_eq!(app.cross_reader_page(Step::Previous, |_, _| true, |_| true).unwrap().id, 504);
        assert_eq!(app.cross_reader_page(Step::Next, |_, _| true, |_| true).unwrap().id, 503);
        app.begin_reader(4).unwrap();
        assert_eq!(app.cross_reader_page(Step::Next, |p, _| p.len() == 3, |_| true).unwrap().id, 3);
        app.begin_reader(1).unwrap();
        assert_eq!(app.cross_reader_page(Step::Next, |_, _| panic!(), |_| panic!()), None);
        app.begin_reader(3).unwrap();
        assert_eq!(app.cross_reader_page(Step::Previous, |_, _| true, |_| true).unwrap().id, 4);
        assert_eq!(app.messages.first().unwrap().0, 503);
        app.select_message(4);
        let active = app.reader_header_key();
        assert_eq!(app.cross_reader_page(Step::Next, |_, _| {
            f.exec(c"UPDATE messages SET subject='edited while staging' WHERE id=3;");
            true
        }, |_| panic!()), None);
        assert_eq!(app.cross_reader_page(Step::Next, |_, _| panic!(), |_| panic!()), None);
        assert_eq!(app.reader_header_key(), active);
        assert!(app.body_text().contains("Fixture body."));
        assert_eq!(app.messages.last().unwrap().0, 4);
        app.reload();
        app.select_message(4);
        let request = app.cross_reader_page(Step::Next, |_, _| true, |_| true).unwrap();
        f.exec(c"UPDATE messages SET subject='edited while loading' WHERE id=3;");
        assert!(app.finish_reader(crate::reader_load::ReadResult { source: app.source_file.clone(),
            request, scene: Ok(mail_reader_document::ReaderDocument::from_plain("newer body")), forward: None, recipients: None, reply: None,
        }));
        assert!(app.body_text().is_empty());
        assert!(app.status.text(&[]).contains("Refresh"));
    }
}
