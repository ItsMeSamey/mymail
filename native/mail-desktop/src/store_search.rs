//! Ephemeral, literal header search. Read from the published connection only.
//! Never parse a body, prompt a provider, store a query or retain a snapshot
//! between turns of the native event loop.
use super::*;
use crate::{App, sync::{RefreshSource, SourceScope}};
use std::{fs::File, rc::Rc, sync::Arc};

const BATCH: usize = 256;
pub(crate) const RESULT_LIMIT: usize = 64;
pub(crate) const CHANGED: &str = "Cannot search this folder. Refresh the message list and try again.";
pub(crate) const INVALID: &str = "Enter a subject or sender (up to 256 characters).";

/// GTK limits Unicode scalars; the Windows edit control limits UTF-16
/// units. Keep one extra scalar in each entry so over-limit text is not
/// searched as a shorter, valid prefix. Do not normalize body searches.
pub(crate) mod input {
    const LIMIT: usize = 256;
    #[cfg(target_os = "linux")]
    pub(crate) const GTK_LIMIT: i32 = LIMIT as i32 + 1;
    #[cfg(any(windows, test))]
    pub(crate) const MAX_UNITS: usize = LIMIT * 2;
    #[cfg(any(windows, test))]
    pub(crate) const EDIT_LIMIT: usize = MAX_UNITS + 2;

    fn accepts(chars: impl Iterator<Item = Option<char>>) -> bool {
        let mut count = 0;
        for ch in chars {
            count += 1;
            if count > LIMIT || !ch.is_some_and(|c| !c.is_control()) { return false; }
        }
        count != 0
    }

    pub(crate) fn valid(text: &str) -> bool { accepts(text.chars().map(Some)) }

    #[cfg(any(windows, test))]
    pub(crate) fn valid_wide(text: &[u16]) -> bool {
        accepts(char::decode_utf16(text.iter().copied()).map(|ch| ch.ok()))
    }
}

pub(crate) struct Search {
    file: Arc<File>,
    source: RefreshSource,
    folder: i64,
    revision: i64,
    visit: u64,
    generation: i64,
    query: String,
    before: Option<i64>,
    hits: Rc<Vec<(i64, String)>>,
    scanning: bool,
    more: bool,
    query_revision: u64,
}

/// A completed native publication shares the row allocation. A reentrant
/// new query replaces Search's owner without copying captions or borrowing it.
pub(crate) struct Results {
    hits: Rc<Vec<(i64, String)>>,
    more: bool,
    status: &'static str,
}

impl Results {
    pub(crate) fn labels(&self) -> impl ExactSizeIterator<Item=&str> {
        self.hits.iter().map(|(_, label)| label.as_str())
    }
    pub(crate) fn more(&self) -> bool { self.more }
    pub(crate) fn status(&self) -> &'static str { self.status }
}

fn matches(row: &MessageRow, query: &str) -> Option<String> {
    let subject = row.display_subject("");
    let from = &row.2;
    let contains = |s: &str| s.to_lowercase().contains(query);
    let sender = if !from.address.is_empty() && contains(&from.address) {
        &from.address
    } else {
        if !contains(&subject) && !contains(&from.sender) { return None; }
        if from.sender.is_empty() { &from.address } else { &from.sender }
    };
    // One native list item. Keep each field's direction independent and
    // don't let source overrides or line separators leak into the next one.
    let caption = |s: &str, max: usize| {
        let mut chars = s.chars().filter(|c| !c.is_control() && !matches!(*c,
            '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}'));
        let mut title: String = chars.by_ref().take(max).collect();
        if chars.next().is_some() { title.push('…'); }
        title
    };
    let title = caption(&subject, 96);
    let name = caption(sender, 64);
    let title = if title.trim().is_empty() { "(No subject)" } else { title.as_str() };
    Some(if name.trim().is_empty() { title.to_owned() } else {
        format!("\u{2068}{name}\u{2069}  ·  \u{2068}{title}\u{2069}")
    })
}

impl Search {
    pub(crate) fn capture(app: &App) -> Option<Self> {
        let file = app.source_file.clone()?;
        let store = app.store.as_ref()?;
        let source = app.refresh_source.clone()?;
        let folder = app.folder_id?;
        if app.messages.is_empty() || !app.reader_page_current() { return None; }
        store.check_foreground_file(&file, &app.profile).ok()?;
        if store.foreground_source(SourceScope::ActivePicker).ok()?? != source { return None; }
        if source == RefreshSource::LocalAccount {
            // Cursor continuity requires unique integer message IDs, not
            // an arbitrary column named id in an older table.
            let mut key = store.prepare(c"SELECT sum(pk>0)=1 AND max(name='id' COLLATE NOCASE
                AND upper(type)='INTEGER' AND pk=1) FROM pragma_table_info('messages','main')", &[]).ok()?;
            if !key.next().ok()? || unsafe { sqlite3_column_int64(key.raw,0) } != 1 { return None; }
        }
        let search = Self {
            file, source, folder, revision: store.published_page_version(),
            visit: app.reader_generation, generation: app.startup.generation,
            query: String::new(), before: None, hits: Rc::default(), scanning: false, more: false, query_revision: 0,
        };
        search.current(app).then_some(search)
    }

    fn current(&self, app: &App) -> bool {
        app.folder_id == Some(self.folder) && self.generation == app.startup.generation
            && self.visit == app.reader_generation && app.refresh_source.as_ref() == Some(&self.source)
            && app.source_file.as_ref().is_some_and(|f| Arc::ptr_eq(f, &self.file))
            && app.store.as_ref().is_some_and(|s| s.published_page_version() == self.revision
                && s.check_foreground_file(&self.file, &app.profile).is_ok() && s.check_page_version().is_ok())
    }

    pub(crate) fn query_revision(&self) -> u64 { self.query_revision }

    fn reset_results(&mut self) {
        self.query_revision = self.query_revision.wrapping_add(1);
        if let Some(hits) = Rc::get_mut(&mut self.hits) {
            hits.clear();
        } else {
            self.hits = Rc::default();
        }
    }

    pub(crate) fn clear(&mut self) {
        self.scanning = false;
        self.more = false;
        self.reset_results();
        self.query.clear();
        self.before = None;
    }

    pub(crate) fn start(&mut self, text: &str, more: bool) -> bool {
        let term = text.trim();
        if term.is_empty() || !input::valid(text) {
            self.clear();
            return false;
        }
        let query = term.to_lowercase();
        if more && (!self.more || self.query != query) { self.clear(); return false; }
        if !more { self.before = None; }
        self.query = query;
        self.scanning = true;
        self.more = false;
        self.reset_results();
        true
    }

    pub(crate) fn more(&self) -> bool { self.more }
    #[cfg(target_os = "windows")]
    pub(crate) fn scanning(&self) -> bool { self.scanning }
    pub(crate) fn has_hit(&self, index: usize) -> bool { !self.scanning && index < self.hits.len() }
    pub(crate) fn results(&self) -> Option<Results> {
        (!self.scanning).then(|| Results { hits: self.hits.clone(), more: self.more, status: self.status() })
    }
    pub(crate) fn owns(&self, results: &Results) -> bool {
        !self.scanning && Rc::ptr_eq(&self.hits, &results.hits)
    }
    pub(crate) fn status(&self) -> &'static str {
        if self.scanning { "Searching locally…" }
        else if self.more { "Showing 64 matches. Select More to keep searching." }
        else if self.hits.is_empty() { "No matches in this batch." }
        else { "End of results." }
    }

    /// Return true only while the host should schedule another slice. On
    /// failure revoke all hits, including those staged in an earlier slice.
    pub(crate) fn step(&mut self, app: &App) -> Option<bool> {
        if !self.scanning { return None; }
        if !self.current(app) || self.read_batch(app.store.as_ref()?).is_err() || !self.current(app) {
            self.clear();
            return None;
        }
        Some(self.scanning)
    }

    fn read_batch(&mut self, store: &Store) -> Result<()> {
        let pin = store.author_page_pin(self.folder)?;
        let mirror = pin.as_ref().map(|(_, kind)| *kind);
        let (_shape, source) = store.page_shape()?;
        let (_, thread) = store.account_date_sort(SortField::Date, source)?;
        let mut sql = String::with_capacity(1024);
        store.header_fields(&mut sql, source, "NULL");
        // Keep the ordinary bounded row decoder and its typed author policy.
        // No preview, flags, destination headers, message parts or sorting data.
        sql.push_str(",NULL,NULL,NULL,");
        if mirror.is_some() {
            sql.push_str(store_authors::FIELDS);
            sql.push_str(",NULL FROM messages m LEFT JOIN main.mail_authors a ON a.message_id=m.id AND a.position=0");
        } else {
            sql.push_str("NULL,NULL,NULL FROM messages m");
        }
        sql.push_str(VISIBLE_FOLDER_MESSAGES);
        sql.push_str(thread);
        let ids = [self.folder, self.before.unwrap_or_default()];
        if self.before.is_some() { sql.push_str(" AND m.id<?2"); }
        sql.push_str(&format!(" ORDER BY m.id DESC LIMIT {BATCH}"));
        let sql = CString::new(sql).expect("Static search SQL");
        let mut rows = store.prepare(&sql, if self.before.is_some() { &ids } else { &ids[..1] })?;
        for _ in 0..BATCH {
            if !rows.next()? { self.scanning = false; return Ok(()); }
            let (_, row) = rows.message_row(mirror, None, None, 9, source == DateSource::Account)?;
            if unsafe { sqlite3_column_type(rows.raw, 0) } != 1 || self.before.is_some_and(|id| id <= row.0) {
                return Err(CHANGED.into());
            }
            self.before = Some(row.0);
            if let Some(label) = matches(&row, &self.query) {
                // Only a completed search can share its results.
                let hits = Rc::get_mut(&mut self.hits).ok_or(CHANGED)?;
                hits.push((row.0, label));
                if hits.len() == RESULT_LIMIT {
                    self.scanning = false;
                    self.more = true;
                    break;
                }
            }
        }
        Ok(())
    }

    pub(crate) fn resolve(&self, app: &App, index: usize) -> Option<(PageRequest, MessagePage, i64)> {
        if self.scanning || !self.current(app) { return None; }
        let (id, label) = self.hits.get(index)?;
        let store = app.store.as_ref()?;
        let (request, page) = store.page_at_message(self.folder, *id, app.inbox_sort).ok()??;
        let first = page.rows.first()?;
        if first.0 != *id || matches(first, &self.query).as_ref() != Some(label) || !self.current(app) {
            return None;
        }
        Some((request, page, *id))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{reader_navigation::Target, tests::Fixture};

    fn collect(search: &mut Search, app: &App, text: &str, more: bool) -> Vec<i64> {
        assert!(search.start(text, more));
        for _ in 0..8 {
            if !search.step(app).unwrap() { return search.hits.iter().map(|hit| hit.0).collect(); }
        }
        panic!("keyset did not advance");
    }

    #[test]
    fn find_counts_unicode_scalars_not_utf16_units_or_bytes() {
        for unit in ["x", "é", "📨"] {
            for count in [0, 1, 128, 129, 255, 256, 257] {
                let text = unit.repeat(count);
                let wide = text.encode_utf16().collect::<Vec<_>>();
                let expected = (1..=256).contains(&count);
                assert_eq!(input::valid(&text), expected);
                assert_eq!(input::valid_wide(&wide), expected);
            }
        }
        assert_eq!("📨".repeat(256).encode_utf16().count(), input::MAX_UNITS);
        assert_eq!("📨".repeat(257).encode_utf16().count(), input::EDIT_LIMIT);
        assert!(input::valid(" ")); // Literal in the body; folder queries still trim.
        assert!(!input::valid("abc\0def"));
        assert!(!input::valid_wide(&[65, 0, 66]));
        assert!(!input::valid_wide(&[65, 0xd800]));
        assert!(!input::valid_wide(&[0xdc00, 65]));
    }

    #[test]
    fn searches_across_pages_and_opens_only_after_reader_admission() {
        let f = Fixture::new();
        let mut app = f.older_inbox();
        let mut search = Search::capture(&app).unwrap();
        assert_eq!(collect(&mut search, &app, "newer", false), (536..=599).rev().collect::<Vec<_>>());
        assert!(search.more());
        assert_eq!(collect(&mut search, &app, "NEWER", true)[0], 535);
        let first = app.messages[0].0;
        assert!(app.cross_reader_page(Target::Hit(&search, 0), |_, _| true, |_| false).is_none());
        assert_eq!(app.messages[0].0, first);
        assert_eq!(app.cross_reader_page(Target::Hit(&search, 0), |_, _| true, |_| true).unwrap().id, 535);
        assert_eq!(app.message_id, Some(535));
        assert!(search.resolve(&app, 0).is_none());
        let mut search = Search::capture(&app).unwrap();
        assert!(search.start("fixture", false));
        assert_eq!(search.step(&app), Some(true));
        assert!(search.resolve(&app, 0).is_none());
        while search.step(&app).unwrap() {}
        assert_eq!(search.hits.len(), 1);
        assert_eq!(search.hits[0].0, 10);
    }

    #[test]
    fn a_published_batch_is_revoked_by_edits_even_when_the_same_query_returns() {
        let f = Fixture::new();
        f.populate();
        let app = App::open(&f.path());
        let mut search = Search::capture(&app).unwrap();
        assert_eq!(collect(&mut search, &app, "fixture", false), [10]);
        let old = search.results().unwrap();
        assert_eq!(old.labels().len(), 1);
        assert!(search.owns(&old));
        search.clear(); // synchronous native edit while the old caption is borrowed
        assert!(!search.owns(&old));
        assert_eq!(old.labels().len(), 1); // still safe to finish the in-flight native call
        assert_eq!(collect(&mut search, &app, "fixture", false), [10]);
        assert!(!search.owns(&old));
        let reopened = Search::capture(&app).unwrap();
        assert!(!reopened.owns(&old)); // a distinct modal owner, same underlying app visit
    }

    #[test]
    fn literal_scoped_sender_and_subject_only_no_stale_disclosure() {
        let f = Fixture::new();
        f.populate();
        f.exec(c"INSERT INTO messages VALUES(12,2,'100%_done',0,0,99,NULL,NULL),
            (14,1,'100%_done',0,1,99,NULL,NULL),(13,1,'100X_done',0,0,99,NULL,NULL);
            ALTER TABLE messages ADD COLUMN sender_list TEXT;
            ALTER TABLE messages ADD COLUMN bcc_list TEXT;
            UPDATE messages SET subject='100%_done',sender_list='sender@example.invalid',bcc_list='hidden@example.invalid'
                WHERE id=10;");
        let app = App::open(&f.path());
        let mut search = Search::capture(&app).unwrap();
        assert_eq!(collect(&mut search, &app, "%_", false), [10]);
        assert!(collect(&mut search, &app, "hidden", false).is_empty());
        assert!(collect(&mut search, &app, "Fixture body", false).is_empty());
        assert_eq!(collect(&mut search, &app, "SENDER@", false), [10]);
        assert!(search.resolve(&App::open(&f.path()), 0).is_none());
        assert!(!search.start("  ", false));
        assert!(search.resolve(&app, 0).is_none());
        assert!(search.start("%_", false));
        f.exec(c"UPDATE messages SET subject='changed' WHERE id=10");
        assert_eq!(search.step(&app), None);
        assert_eq!(search.results().unwrap().labels().len(), 0);
    }
}
