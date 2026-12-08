//! Capture the open reader's optional Maildir repair target on explicit refresh only.
use crate::{sync, App};

impl App {
    pub(crate) fn manual_refresh_target(&self) -> Option<sync::ManualMaildirTarget> {
        let key = self.reader_header_key()?;
        self.open_reader_row()?;
        let store = self.store.as_ref()?;
        let held = self.source_file.as_ref()?;
        store.check_source(held, &self.profile).ok()?;
        let target = {
            // Keep a real main-database read transaction while checking both the
            // feed revision and the selected identity against its registered mirror.
            let mut pin = store.prepare(c"SELECT 1 FROM main.sqlite_master LIMIT 1", &[]).ok()?;
            if !pin.next().ok()? { return None; }
            store.check_page_version().ok()?;
            // The UI Store owns the live handle and pin for this synchronous read.
            unsafe {
                sync::capture_manual_maildir_target(store.0, held, &self.profile, key.folder, key.id)
            }.ok()??
        };
        // A WAL writer can commit while our snapshot is pinned.
        store.check_page_version().ok()?;
        store.check_source(held, &self.profile).ok()?;
        Some(target)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tests::Fixture;
    use std::fs;

    fn opened_maildir() -> (Fixture, App, i64, i64) {
        let fixture = Fixture::new();
        let profile = fixture.path();
        let source = profile.with_file_name("Maildir");
        for dir in ["cur", "new", "tmp"] { fs::create_dir_all(source.join(dir)).unwrap(); }
        for subject in ["Missing", "Complete"] {
            fs::write(source.join("new").join(subject),
                format!("Subject: {subject}\r\nContent-Type: text/plain\r\n\r\nFixture body.")).unwrap();
        }
        sync::configure_maildir(&profile, &source).unwrap();
        sync::run_pending(&profile).unwrap();
        fixture.exec(c"DELETE FROM maildir_bodies WHERE id IN
            (SELECT id FROM maildir_messages WHERE subject='Missing')");
        let app = App::open(&profile);
        let missing = app.messages.iter().find(|row| row.1 == "Missing").unwrap().0;
        let complete = app.messages.iter().find(|row| row.1 == "Complete").unwrap().0;
        (fixture, app, missing, complete)
    }

    #[test]
    fn manual_refresh_binds_only_the_open_missing_body_on_its_published_revision() {
        let (fixture, mut app, missing, complete) = opened_maildir();
        assert!(app.manual_refresh_target().is_none()); // Populated list, no open reader.
        app.select_message(complete);
        assert!(app.manual_refresh_target().is_none());
        app.select_message(missing);
        assert!(app.manual_refresh_target().is_some());
        fixture.exec(c"UPDATE maildir_messages SET subject='Changed' WHERE subject='Complete'");
        assert!(app.manual_refresh_target().is_none()); // Same selected row, stale feed.
        app.reload();
        assert_eq!(app.message_id, Some(missing));
        assert!(app.manual_refresh_target().is_some());
        app.dismiss_reader();
        assert!(app.manual_refresh_target().is_none());
    }

    #[test]
    fn manual_refresh_does_not_substitute_the_current_profile_for_the_held_file() {
        let (fixture, mut app, missing, _) = opened_maildir();
        app.select_message(missing);
        let original = std::sync::Arc::downgrade(app.source_file.as_ref().unwrap());
        let target = app.manual_refresh_target().unwrap();
        let other = fixture.path().with_file_name("other.db");
        fs::copy(fixture.path(), &other).unwrap();
        app.source_file = Some(fs::File::open(other).unwrap().into());
        assert!(app.manual_refresh_target().is_none());
        app.source_file = None;
        assert!(app.manual_refresh_target().is_none());
        // The dispatched capture keeps the very same File alive after the App releases it.
        assert!(original.upgrade().is_some());
        drop(target);
        assert!(original.upgrade().is_none());
    }
}
