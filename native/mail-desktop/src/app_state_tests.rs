use crate::{reader_load::ReadResult, tests::Fixture, App, FeedChange, ReaderDocument};

#[test]
fn expanded_folder_counts_follow_the_published_mailbox_without_moving_the_reader() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN flagged INTEGER DEFAULT 0;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(20,2,'Elsewhere',0,0,2)");
    let mut app = App::open(&f.path());
    let archive = |a: &App| {
        let row = a.folders.iter().find(|row| row.id == 2).unwrap();
        (row.unread_count, row.starred_count)
    };
    assert_eq!(archive(&app), (None, None)); // the launch did not load badges
    app.select_message(10);
    let visit = app.reader_header_key().unwrap();
    app.prepare_folder_counts();
    assert_eq!(archive(&app), (Some(1), Some(0)));
    assert_eq!(app.reader_header_key(), Some(visit));
    f.exec(c"UPDATE messages SET read=1,flagged=1 WHERE id=20");
    app.prepare_folder_counts();
    assert_eq!(archive(&app), (None, None)); // identical IDs do not attest the new revision
    assert_eq!(app.reader_header_key(), Some(visit));
    assert_eq!(app.reload_local_account(true).unwrap(), FeedChange::Unchanged);
    assert_eq!(archive(&app), (None, None));
    app.prepare_folder_counts();
    assert_eq!(archive(&app), (Some(0), Some(1)));
    assert_eq!((app.folder_id, app.message_id), (Some(1), Some(10)));
}

#[test]
fn folder_choice_compares_published_ids_not_display_names() {
    use crate::FolderChoiceState::{Alternatives, CurrentOnly, Hidden};
    let f = Fixture::new();
    let mut app = App::open(&f.path());
    assert!(app.profile_missing);
    assert_eq!(app.folder_choice_state(), Hidden);

    f.populate();
    f.exec(c"UPDATE folders SET name='Same title',visible=0");
    app.reload();
    assert!(!app.profile_missing);
    assert_eq!(app.folder_choice_state(), Hidden);

    f.exec(c"UPDATE folders SET visible=1 WHERE id=1");
    app.reload();
    assert_eq!(app.folder_id, Some(1));
    assert_eq!(app.folder_choice_state(), CurrentOnly);
    for not_current in [None, Some(2)] {
        app.folder_id = not_current;
        assert_eq!(app.folder_choice_state(), Alternatives);
    }
    assert!(app.select_folder(1));
    assert_eq!(app.folder_choice_state(), CurrentOnly);

    f.exec(c"UPDATE folders SET visible=1 WHERE id=2");
    app.reload();
    assert_eq!(app.folders[0].name, app.folders[1].name);
    assert_eq!(app.folder_choice_state(), Alternatives);
    assert!(app.select_folder(2));
    assert_eq!(app.folder_choice_state(), Alternatives);
}

#[test]
fn refresh_follows_the_open_500th_message_after_an_arrival() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<598)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT x,1,'Earlier arrival',0,0,1800000000 FROM n;");
    let mut app = App::open(&f.path());
    assert_eq!(app.messages[499].0, 10);
    app.select_message(10);
    let old = app.reader_header_key().unwrap();
    let mut unopened = App::open(&f.path());
    f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(600,1,'New arrival',0,0,1900000000)");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::SameFolder);
    assert_eq!((app.message_id, app.messages[0].0), (Some(10), 10));
    assert!(app.has_newer() && !app.has_older() && app.body_text().contains("Fixture body."));
    assert!(!app.finish_reader(ReadResult { source: None, request: old, scene: Err("late".into()), forward: None, recipients: None, reply: None }));
    let current = app.begin_reader(10).unwrap();
    f.exec(c"UPDATE message_parts SET data=CAST('Changed meanwhile' AS BLOB) WHERE id=20");
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request: current, scene: Ok(ReaderDocument::from_plain("Changed meanwhile")), forward: None, recipients: None, reply: None }));
    assert!(app.body_text().is_empty() && app.status.text(&[]).contains("Refresh"));
    assert_eq!(app.reload_comparing_rows(true), FeedChange::Unchanged); // The recovered page itself is a valid refresh cursor.
    app.turn_page(false);
    unopened.reload();
    assert_eq!(app.messages, unopened.messages);
    assert_eq!((app.messages.len(), app.messages[0].0), (500, 600));
    assert!(app.has_older() && !app.has_newer());
}

#[test]
fn recovery_seeks_across_a_burst_of_tied_null_dates_and_requires_a_visible_same_folder_id() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE messages SET date=NULL WHERE id=10");
    let mut app = App::open(&f.path());
    app.select_message(10);
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1299)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT x,1,'Burst',0,0,NULL FROM n;");
    app.reload();
    assert_eq!(app.message_id, Some(10));
    assert_eq!(app.messages[0].0, 10);
    assert!(app.has_newer());
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=10");
    app.reload();
    assert_eq!(app.folder_id, Some(1));
    assert!(app.message_id.is_none() && app.body_text().is_empty());
    assert_eq!(app.messages[0].0, 1299);

    app.select_message(1299);
    f.exec(c"UPDATE messages SET deleted=1 WHERE id=1299");
    app.reload();
    assert!(app.message_id.is_none());
    app.select_message(1298);
    f.exec(c"UPDATE messages SET empty=1 WHERE id=1298");
    app.reload();
    assert!(app.message_id.is_none());
    app.select_message(1297);
    f.exec(c"DELETE FROM messages WHERE id=1297");
    app.reload();
    assert!(app.message_id.is_none());
    app.select_message(1296);
    f.exec(c"UPDATE folders SET visible=0 WHERE id=1");
    app.reload();
    assert_eq!(app.folder_id, Some(2));
    assert!(app.message_id.is_none());
}

#[test]
fn refresh_compares_visible_rows_while_reloading_reader_and_pager() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN flagged INTEGER;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<598)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT x,1,'Extra',0,0,0 FROM n;");
    let mut app = App::open(&f.path());
    app.select_message(10);
    assert!(!app.has_older());
    let pending = app.begin_reader(10).unwrap();
    f.exec(c"UPDATE message_parts SET data=CAST('Refreshed body' AS BLOB) WHERE id=20;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(99,1,'Older',0,0,-1);");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::Unchanged);
    assert!(app.has_older());
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), request: pending, forward: None, recipients: None, reply: None, scene: Ok(ReaderDocument::from_plain("stale")) }));
    app.select_message(10);
    assert_eq!(app.body_text(), "Refreshed body");

    f.exec(c"UPDATE messages SET flagged=1 WHERE id=100;");
    let change = app.reload_comparing_rows(true);
    assert_eq!(change, FeedChange::SameFolder);
    assert!(change.keeps_folder_rows());
    f.exec(c"UPDATE folders SET name='Filed' WHERE id=2;");
    let change = app.reload_comparing_rows(true);
    assert_eq!(change, FeedChange::SameFolderNewChoices);
    assert!(change.keeps_folder() && !change.keeps_folder_rows());
    assert_eq!(app.reload_comparing_rows(true), FeedChange::Unchanged);
}

#[test]
fn an_empty_feed_keeps_its_folder_rows_until_order_role_or_full_id_changes() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"DELETE FROM messages; ALTER TABLE folders ADD COLUMN top_group;
        INSERT INTO folders VALUES(4294967298,'Archive','Filed',1,'regular',0)");
    let mut app = App::open(&f.path());
    assert!(app.reload_comparing_rows(true).keeps_folder_rows());
    let ids = |app: &App| app.folders.iter().map(|r| r.id).collect::<Vec<_>>();
    assert_eq!(ids(&app), [1, 2, 4294967298]);
    f.exec(c"UPDATE folders SET top_group=1 WHERE id=4294967298");
    assert!(!app.reload_comparing_rows(true).keeps_folder_rows());
    assert_eq!(ids(&app), [1, 4294967298, 2]);
    f.exec(c"UPDATE folders SET type='sent' WHERE id=4294967298");
    assert!(!app.reload_comparing_rows(true).keeps_folder_rows());
    assert_eq!(ids(&app), [1, 4294967298, 2]);
    f.exec(c"UPDATE folders SET id=8589934594 WHERE id=4294967298");
    assert!(!app.reload_comparing_rows(true).keeps_folder_rows());
    assert_eq!(ids(&app), [1, 8589934594, 2]);
    assert_eq!(app.folder_id, Some(1));
}

#[test]
fn reclassified_mailbox_in_the_original_file_cannot_keep_its_chooser_or_open_message() {
    let f = Fixture::new();
    f.populate();
    let mut app = App::open(&f.path());
    app.select_message(10);
    assert_eq!(app.refresh_source, Some(crate::sync::RefreshSource::LocalAccount));
    f.exec(c"PRAGMA application_id=419");
    let change = app.reload_comparing_rows(true);
    assert_eq!(change, FeedChange::OtherMailbox);
    assert!(!change.keeps_folder_rows() && app.message_id.is_none());
    assert_eq!(app.folders[0].id, 1);
    assert_eq!(app.messages[0].0, 10);
}

#[cfg(unix)]
#[test]
fn identical_unopened_rows_belong_to_their_original_profile() {
    let original = Fixture::new();
    let replacement = Fixture::new();
    original.populate();
    replacement.populate();
    let mut app = App::open(&original.path());
    assert_eq!(app.reload_comparing_rows(true), FeedChange::Unchanged);
    std::fs::rename(replacement.path(), original.path()).unwrap();
    let change = app.reload_comparing_rows(true);
    assert_eq!(change, FeedChange::OtherMailbox);
    assert!(!change.keeps_folder_rows());
    assert_eq!(app.messages[0].0, 10);
    assert_eq!(change.position(&app.messages, Some(10)), None);
}

#[test]
fn cursor_recovery_uses_the_full_id_only_within_the_same_folder() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        VALUES(4294967306,1,'Cursor',0,0,1800000000)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let cursor = Some(app.messages[0].0);
    assert_eq!(cursor, Some(4294967306)); // Same low 32 bits as the open message.
    f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        VALUES(120,1,'Arrival',0,0,1900000000)");
    let change = app.reload_comparing_rows(true);
    assert_eq!(change.position(&app.messages, cursor), Some(1));
    assert_eq!(change.position(&app.messages, app.message_id), Some(2));
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=4294967306;
        UPDATE folders SET visible=0 WHERE id=1;");
    let change = app.reload_comparing_rows(true);
    assert_eq!(change, FeedChange::OtherFolder);
    assert!(!change.keeps_folder_rows());
    assert!(app.messages.iter().any(|m| Some(m.0) == cursor));
    assert_eq!(change.position(&app.messages, cursor), None);
}

#[test]
fn empty_folder_list_does_not_admit_an_unreadable_message_schema() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"UPDATE folders SET visible=0; ALTER TABLE messages RENAME COLUMN subject TO incompatible_subject");
    let mut app = App::open(&fixture.path());
    assert!(app.can_choose_initial_account() && !app.profile_missing);
    assert!(app.store.is_none() && app.source_file.is_none() && !app.offers_feed_compose());
    assert_eq!(app.status, crate::AppStatus::Notice("Unable to read the Mail database schema.".into()));

    fixture.exec(c"ALTER TABLE messages RENAME COLUMN incompatible_subject TO subject");
    app.reload();
    assert_eq!(app.status, crate::AppStatus::EmptyFolders);
    assert!(!app.can_choose_initial_account() && app.offers_feed_compose());

    fixture.exec(c"DROP TABLE messages");
    app.reload();
    assert!(!app.can_choose_initial_account() && !app.offers_feed_compose());
}

#[test]
fn failed_first_page_discards_staged_folders_and_keeps_only_the_initial_chooser() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages RENAME COLUMN subject TO incompatible_subject");
    let error = {
        let store = crate::store::Store::open(&fixture.path()).unwrap();
        assert_eq!(store.folders().unwrap().len(), 2);
        store.messages(1).unwrap_err()
    };

    let mut app = App::open(&fixture.path());
    assert!(app.can_choose_initial_account());
    assert_eq!(app.status, crate::AppStatus::Notice(error.clone()));
    assert!(app.store.is_none() && app.source_file.is_none() && app.folder_id.is_none());
    assert!(app.folders.is_empty() && app.messages.is_empty() && !app.offers_feed_compose());

    fixture.exec(c"ALTER TABLE messages RENAME COLUMN incompatible_subject TO subject");
    app.reload();
    assert_eq!((app.folder_id, app.messages[0].0), (Some(1), 10));
    assert!(!app.can_choose_initial_account());

    fixture.exec(c"ALTER TABLE messages RENAME COLUMN subject TO incompatible_subject");
    assert_eq!(app.reload_comparing_rows(true), FeedChange::OtherMailbox);
    assert!(!app.can_choose_initial_account());
    assert_eq!(app.status, crate::AppStatus::Notice(error));
    assert!(app.store.is_none() && app.source_file.is_none() && app.folder_id.is_none());
    assert!(app.folders.is_empty() && app.messages.is_empty() && !app.offers_feed_compose());
}

#[test]
fn pending_maildir_explains_retry_until_a_completed_empty_scan_is_published() {
    use crate::AppStatus::{EmptyMessages, FolderNotSynced};

    let fixture = Fixture::new();
    let profile = fixture.path();
    let maildir = profile.with_file_name("Maildir");
    for name in ["cur", "new", "tmp"] {
        std::fs::create_dir_all(maildir.join(name)).unwrap();
    }
    crate::sync::configure_maildir(&profile, &maildir).unwrap();

    let welcome = App::open(&profile.with_extension("missing"));
    let mut cold = App::open(&profile);
    let mut chosen = welcome.open_existing_account(&profile).unwrap();
    for app in [&cold, &chosen] {
        assert!(app.messages.is_empty() && app.first_scan_target().is_some());
        assert_eq!(app.status, FolderNotSynced);
        assert!(!app.offers_feed_compose());
    }

    // Publish the marker of a completed empty scan without starting a worker.
    fixture.exec(c"UPDATE mirror SET first_scan_pending=0");
    for app in [&mut cold, &mut chosen] {
        app.reload();
        assert!(app.messages.is_empty() && app.first_scan_target().is_none());
        assert_eq!(app.status, EmptyMessages);
        assert!(app.offers_feed_compose());
    }
}

#[test]
fn failed_page_change_keeps_rows_cursor_and_reader_for_retry() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<650)
        INSERT INTO messages SELECT x,1,'Extra',0,0,500-x,NULL,NULL FROM n");
    let mut app = App::open(&fixture.path());
    app.select_message(10);
    assert!(app.has_older() && app.reader.text.contains("Fixture body."));
    fixture.exec(c"ALTER TABLE messages RENAME TO unavailable");
    app.turn_page(true);
    assert_eq!(app.messages.len(), 500);
    assert_eq!(app.message_id, Some(10));
    assert!(app.has_older() && !app.status.is_empty());
    fixture.exec(c"ALTER TABLE unavailable RENAME TO messages");
    assert!(!app.turn_display_page(true)); // The repaired schema is a new publication.
    assert_eq!(app.message_id,Some(10));
    app.reload();
    assert!(app.turn_display_page(true));
    assert!(app.has_newer() && !app.has_older());
    assert!(app.message_id.is_none() && app.reader.text.is_empty());
    let old_id = app.messages[0].0;
    app.select_message(old_id);
    app.reload();
    assert_eq!(app.message_id, Some(old_id));
    assert!(app.has_newer());
}

#[test]
fn reopening_same_id_after_folder_switch_rejects_old_reader_completion() {
    let fixture = Fixture::new();
    fixture.populate();
    let mut app = App::open(&fixture.path());
    let old = app.begin_reader(10).unwrap();
    app.select_folder(2);
    app.select_folder(1);
    let fresh = app.begin_reader(10).unwrap();
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: old, scene: Ok(ReaderDocument::from_plain("old"))}));
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: fresh, scene: Ok(ReaderDocument::from_plain("new"))}));
    assert_eq!(app.body_text(),"new");
}

#[test]
fn refreshed_header_never_pairs_with_an_old_message_body() {
    let fixture = Fixture::new();
    fixture.populate();
    let mut app = App::open(&fixture.path());
    app.select_message(10);
    app.reload();
    assert!(app.retained_prior_body && app.body_text().contains("Fixture body."));
    let old = app.begin_reader(10).unwrap();
    fixture.exec(c"UPDATE messages SET subject='Changed subject' WHERE id=10;
        UPDATE message_parts SET data=CAST('Changed body' AS BLOB) WHERE id=20");
    app.reload();
    assert_eq!(app.message_id,Some(10));
    assert!(!app.retained_prior_body && app.body_text().is_empty());
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: old,scene:Ok(ReaderDocument::from_plain("stale"))}));
    app.select_message(10);
    assert_eq!(app.body_text(),"Changed body");
}

#[cfg(unix)]
#[test]
fn replacing_profile_with_matching_headers_resets_reader_folder_and_page() {
    let original = Fixture::new();
    let replacement = Fixture::new();
    for fixture in [&original, &replacement] {
        fixture.populate();
        fixture.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<600)
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            SELECT x,2,'Archived',0,0,x FROM n");
    }
    replacement.exec(c"UPDATE message_parts SET data=CAST('Replacement body.' AS BLOB) WHERE id=20");
    let mut inbox = App::open(&original.path());
    inbox.select_message(10);
    let pending = inbox.begin_reader(10).unwrap();
    assert_eq!(inbox.body_text(), "Fixture body.");
    let mut archive = App::open(&original.path());
    archive.select_folder(2);
    archive.turn_page(true);
    assert!(archive.has_newer());

    std::fs::rename(replacement.path(), original.path()).unwrap();
    inbox.reload();
    assert_eq!((inbox.folder_id, inbox.messages[0].0), (Some(1), 10));
    assert!(inbox.message_id.is_none() && inbox.body_text().is_empty());
    assert!(!inbox.finish_reader(ReadResult { source: inbox.source_file.clone(), request: pending, scene: Ok(ReaderDocument::from_plain("stale")), forward: None, recipients: None, reply: None }));
    inbox.select_message(10);
    assert_eq!(inbox.body_text(), "Replacement body.");
    archive.reload();
    assert_eq!(archive.folder_id, Some(1));
    assert!(!archive.has_newer());
}

#[test]
fn reload_without_a_prior_file_handle_starts_at_the_default_folder() {
    let fixture = Fixture::new();
    fixture.populate();
    let mut app = App::open(&fixture.path());
    app.select_folder(2);
    app.source_file = None;
    app.reload();
    assert_eq!((app.folder_id, app.messages[0].0), (Some(1), 10));
    assert!(app.message_id.is_none());
}

#[cfg(unix)]
#[test]
fn profile_change_during_sqlite_open_publishes_no_rows_until_retry() {
    for restore_name in [false, true] {
        let first = Fixture::new();
        let other = Fixture::new();
        first.populate();
        other.populate();
        let (mut app, retained) = App::open_selected(&first.path(), None, |path| {
            let saved = path.with_file_name("saved.db");
            std::fs::rename(path, &saved).unwrap(); // App holds the first file.
            std::fs::rename(other.path(), path).unwrap();
            let store = crate::store::Store::open(path)?;
            if restore_name {
                // Only SQLite now points at a different file from the profile path.
                std::fs::rename(path, other.path()).unwrap();
                std::fs::rename(saved, path).unwrap();
            }
            Ok(store)
        });
        assert!(!retained && !app.status.is_empty());
        assert!(app.source_file.is_none() && app.store.is_none());
        assert!(app.folders.is_empty() && app.messages.is_empty() && app.body_text().is_empty());
        app.reload();
        assert_eq!((app.folder_id, app.messages[0].0), (Some(1), 10));
    }
}

#[test]
fn details_follow_the_selected_header_before_and_after_body_load() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN to_list TEXT;
        UPDATE messages SET sender_list='author@example.test',to_list='team@example.test' WHERE id=10;
        UPDATE messages SET deleted=0,sender_list='next@example.test' WHERE id=11");
    let mut app = App::open(&fixture.path());
    let first = app.begin_reader(10).unwrap();
    assert_eq!(app.reader_header_key(), Some(first));
    let details = app.reader_details(first).unwrap();
    assert_eq!(details.groups[3][0].address, "team@example.test");
    let second = app.begin_reader(11).unwrap();
    assert!(app.reader_details(first).is_err());
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: first, scene: Ok(ReaderDocument::from_plain("late")) }));
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: second, scene: Ok(ReaderDocument::from_plain("current")) }));
    assert_eq!(app.reader_header_key(), Some(second));
    let details = app.reader_details(second).unwrap();
    assert_eq!(details.groups[0][0].address, "next@example.test");
    assert!(details.groups[3].is_empty());
    app.reload();
    assert!(app.reader_details(second).is_err());
    assert!(app.reader_header_key().is_none(), "old body must not expose new details");
    let refreshed = app.begin_reader(second.id).unwrap();
    assert!(app.reader_header_key().is_none());
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), forward: None, recipients: None, reply: None, request: refreshed, scene: Ok(ReaderDocument::from_plain("refreshed")) }));
    assert_eq!(app.reader_header_key(),Some(refreshed));
    assert_eq!(app.reader_details(refreshed).unwrap().groups[0][0].address, "next@example.test");
    app.select_folder(2);
    assert!(app.reader_header_key().is_none());
}

#[test]
fn details_refuse_recycled_sqlite_ids_until_the_feed_is_reloaded() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN to_list TEXT;
        UPDATE messages SET to_list='original@example.test' WHERE id=10");
    let mut app = App::open(&f.path());
    let old = app.begin_reader(10).unwrap();
    assert_eq!(app.reader_details(old).unwrap().groups[3][0].address, "original@example.test");
    f.exec(c"DELETE FROM messages WHERE id=10; INSERT INTO messages(id,folder_id,subject,deleted,empty,date,to_list)
        VALUES(10,1,'Fixture subject',0,0,1700000000,'replacement@example.test')");
    assert!(app.reader_details(old).is_err());
    app.reload();
    assert!(app.reader_details(old).is_err());
    let new = app.reader_header_key().unwrap();
    assert_eq!(app.reader_details(new).unwrap().groups[3][0].address, "replacement@example.test");
}


#[cfg(target_os = "linux")]
mod inline_publication {
    use super::*;
    use crate::reader_load::ReadRequest;
    use mail_reader_document::InlineCid;

    fn install(app: &mut App, request: ReadRequest) {
        let mut body = ReaderDocument::from_plain(" Logo");
        body.inline_cids.push(InlineCid { at: 0, label_end: 5, cid: "logo@example.invalid".into() });
        assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request, scene: Ok(body), forward: None, recipients: None, reply: None }));
    }

    #[test]
    fn slots_belong_to_a_finished_body_not_a_header_or_retained_text() {
        let f = Fixture::new();
        f.populate();
        let mut app = App::open(&f.path());
        let first = app.begin_reader(10).unwrap();
        assert!(!app.accepts_inline_cids(first));
        install(&mut app, first);
        assert!(app.accepts_inline_cids(first));
        let second = app.begin_reader(first.id).unwrap();
        assert!(!app.accepts_inline_cids(first));
        assert!(!app.accepts_inline_cids(second), "retained same-id text is not the new publication");
        install(&mut app, second);
        assert!(app.accepts_inline_cids(second));
        app.reload();
        assert!(!app.accepts_inline_cids(second));
        let third = app.begin_reader(first.id).unwrap();
        assert!(!app.accepts_inline_cids(third));
        assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request: third, scene: Ok(ReaderDocument::from_plain("text only")), forward: None, recipients: None, reply: None }));
        assert!(!app.accepts_inline_cids(third));
    }

    #[test]
    fn changed_feed_revision_or_replaced_source_rejects_already_prepared_images() {
        let f = Fixture::new();
        f.populate();
        let mut app = App::open(&f.path());
        let first = app.begin_reader(10).unwrap();
        install(&mut app, first);
        assert!(app.accepts_inline_cids(first));
        f.exec(c"UPDATE message_parts SET data=CAST('Different' AS BLOB) WHERE id=20");
        assert!(!app.accepts_inline_cids(first));

        app.reload();
        let next = app.begin_reader(first.id).unwrap();
        install(&mut app, next);
        assert!(app.accepts_inline_cids(next));
        let replacement = Fixture::new();
        replacement.populate();
        std::fs::rename(replacement.path(), f.path()).unwrap();
        assert!(!app.accepts_inline_cids(next), "same ids do not establish the same source file");
    }
}

#[test]
fn only_published_empty_states_translate_and_primary_errors_stay_verbatim() {
    use crate::{AppStatus, catalog::{EmptyLabels, StockLabel}};
    let f = Fixture::new();
    f.populate();
    let lang = &["fr"][..];
    let empty_folders = StockLabel::EmptyFolders.label(&[]);
    // A real locale can share the English fallback. Distinct probe labels
    // distinguish a typed empty state from a verbatim notice with those bytes.
    let probe = EmptyLabels { folders: "[folders]", messages: "[messages]", not_synced: "[not synced]" };
    let not_synced = AppStatus::FolderNotSynced;
    assert_eq!(not_synced.text(lang), StockLabel::FolderNotSynced.label(lang));
    assert_eq!(not_synced.localized(&probe), probe.not_synced);
    let literal = StockLabel::FolderNotSynced.label(&[]);
    assert_eq!(AppStatus::Notice(literal.into()).localized(&probe), literal);
    // Store admission failed before it could publish either folders or messages.
    let (mut app, _) = App::open_selected(&f.path(), None, |_| Err(empty_folders.into()));
    assert_eq!(app.status, AppStatus::Notice(empty_folders.into()));
    assert_eq!(app.status.text(lang), empty_folders);
    assert_eq!(app.status.localized(&probe), empty_folders);

    f.exec(c"UPDATE folders SET visible=0");
    app.reload();
    assert!(!app.profile_missing && app.folder_id.is_none() && app.folders.is_empty());
    assert_eq!(app.status, AppStatus::EmptyFolders);
    assert!(!app.status.is_empty());
    assert_eq!(app.status.text(lang), StockLabel::EmptyFolders.label(lang));
    assert_eq!(app.status.text(&[]), empty_folders);
    assert_eq!(app.status.localized(&probe), probe.folders);

    f.exec(c"UPDATE folders SET visible=1 WHERE id=2");
    app.reload();
    assert_eq!(app.folder_id, Some(2));
    assert!(app.messages.is_empty());
    assert_eq!(app.status, AppStatus::EmptyMessages);
    assert_eq!(app.status.text(lang), StockLabel::EmptyMessages.label(lang));
    assert_eq!(app.status.localized(&probe), probe.messages);
    // A foreground operation can own precisely the same English bytes as the placeholder.
    let literal = app.status.text(&[]).to_owned();
    app.set_notice(literal.clone());
    assert_eq!(app.status.text(lang), literal);
    assert_eq!(app.status.localized(&probe), literal);
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=10");
    app.reload();
    assert_eq!(app.messages[0].0, 10);
    assert!(app.status.is_empty());
}

#[test]
fn date_sort_recovers_reader_and_highlight_and_never_persists_a_stale_transition() {
    use crate::{reader_navigation::Step, store::DateOrder::*};
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1299)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT x,1,'Tied',0,0,CASE x%4 WHEN 0 THEN NULL WHEN 1 THEN 0 WHEN 2 THEN -10 ELSE 10 END FROM n");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let old = app.reader_header_key().unwrap();
    let original = app.messages.clone();
    assert!(app.set_date_order_with(EarliestFirst, None, || Err("write failed".into())).is_err());
    assert_eq!((app.date_order(), &app.messages, app.reader_header_key()), (LatestFirst, &original, Some(old)));
    app.set_date_order_with(EarliestFirst, Some(1299), || Ok(())).unwrap();
    assert_eq!(app.message_id, Some(10));
    assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(), [10]);
    assert!(app.has_older() && !app.has_newer());
    assert!(app.body_text().contains("Fixture body."));
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), request: old, scene: Err("stale".into()), forward: None, recipients: None, reply: None }));
    app.select_message(10);
    let prev = app.cross_reader_page(Step::Previous, |_, _| true, |_| true).unwrap();
    assert_eq!(prev.id, 103);
    let next = app.cross_reader_page(Step::Next, |_, _| true, |_| true).unwrap();
    assert_eq!(next.id, 10);
    app.reload();
    assert_eq!((app.date_order(), app.message_id), (EarliestFirst, Some(10)));
    assert!(app.select_folder(1));
    let mut expected: Vec<i64> = (100..=1299).rev().collect();
    expected.sort_by_key(|id| match id%4 { 2 => -10, 3 => 10, _ => 0 });
    expected.push(10);
    assert!(!app.has_older() && app.has_newer());
    for start in [0,500,1000] {
        let end = (start+500).min(expected.len());
        assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(), expected[start..end]);
        for row in &app.messages {
            if row.0%4 == 0 { assert_eq!(row.2.timestamp_ms, None); }
            if row.0%4 == 1 { assert_eq!(row.2.timestamp_ms, Some(0)); }
        }
        if app.has_newer() { app.turn_page(false); }
    }
    app.turn_page(true);
    assert_eq!(app.messages[0].0, expected[500]);
    let highlight = app.messages.last().unwrap().0;
    app.set_date_order_with(LatestFirst, Some(highlight), || Ok(())).unwrap();
    assert!(app.message_id.is_none() && app.messages.iter().any(|r| r.0==highlight));
    f.exec(c"UPDATE messages SET subject='Changed' WHERE id=10");
    assert!(app.set_date_order_with(EarliestFirst, None, || panic!("stale preference write")).is_err());
    assert_eq!(app.date_order(), LatestFirst);
}

#[test]
fn date_order_requires_an_account_before_persisting() {
    use crate::store::DateOrder::*;
    let f = Fixture::new();
    let mut app = App::open(&f.path());
    assert!(app.set_date_order_with(EarliestFirst, None, || panic!("welcome persisted an order")).is_err());
    assert_eq!(app.date_order(), LatestFirst);
    app.set_date_order_with(LatestFirst, None, || panic!("no-op wrote a preference")).unwrap();
    f.populate();
    f.exec(c"DELETE FROM messages");
    let mut app = App::open(&f.path());
    app.set_date_order(EarliestFirst).unwrap();
    assert!(app.messages.is_empty() && app.date_order() == EarliestFirst);
}

#[test]
fn settings_visit_rejects_reopened_file_or_changed_choice_without_retaining_the_file() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only; UPDATE folders SET local_only=0");
    let mut app = App::open(&f.path());
    let visit = app.preference_visit().unwrap();
    assert!(visit.current_folder(&app));
    assert!(!visit.current(&App::open(&f.path())));
    app.set_startup_folder_with(Some(2), |_, _| Ok(())).unwrap();
    assert!(visit.current(&app) && !visit.current_folder(&app));
    let held = std::sync::Arc::downgrade(app.source_file.as_ref().unwrap());
    drop(app);
    assert!(held.upgrade().is_none());
    assert!(!visit.current(&App::open(&f.path())));
}

#[test]
fn account_admission_reports_both_settings_and_keeps_a_stable_sort_key() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only; UPDATE folders SET local_only=0");
    let mut app = App::open(&f.path());
    let key = app.inbox_order_pref_key().unwrap();
    let context = crate::store::SenderContext { show_names: true, unknown_sender: "Unknown" };
    let (order, error) = app.restore_inbox_presentation(
        context, "Unavailable", |_| Ok(Some("invalid".into())),
        Some(|_: &str| Err("Unreadable order".into())),
    );
    assert_eq!(order, Some(key));
    assert_eq!(error.as_deref(), Some("Unavailable\nUnreadable order"));
    assert_eq!(app.sender_context, Some(context));
    let current = app.folder_id;
    let (_, error) = app.restore_inbox_presentation(
        context, "Unavailable", |_| panic!("in-place refresh reopened the folder"),
        Some(|_: &str| Ok(crate::store::InboxSort::default())),
    );
    assert_eq!(error, None);
    assert_eq!(app.folder_id, current);
}

#[test]
fn startup_folder_changes_only_next_open_and_requires_the_same_remote_folder() {
    use crate::startup_folder::RestoreOutcome::*;
    let f = Fixture::new();
    f.populate();
    assert!(!App::open(&f.path()).startup_folder_available());
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only;
        UPDATE folders SET local_only=0;
        INSERT INTO folders VALUES(3,'Archive','Remote:📁',1,'regular',0),
            (4,'Hidden','H',0,'regular',0),(5,'Local','L',1,'regular',1),
            (6,'Remote?','R',1,'regular','0'),(7,'Outbox','O',1,'outbox',0),
            (8,'Missing ID',NULL,1,'regular',0),(9,'No flag','N',1,'regular',NULL)");
    let mut app = App::open(&f.path());
    assert!(app.startup_folder_available());
    assert!(app.can_set_startup_folder(2) && app.can_set_startup_folder(3));
    for id in [4,5,6,7,8,9] { assert!(!app.can_set_startup_folder(id)); }
    app.select_message(10);
    let reader = app.reader_header_key();
    let mut saved = String::new();
    let key = app.startup_folder_pref_key().unwrap();
    assert!(app.set_startup_folder_with(Some(3), |_,_| Err("write error".into())).is_err());
    assert_eq!(app.startup_folder_id(), None);
    app.set_startup_folder_with(Some(3), |k,t| {
        assert_eq!(k, key); saved = t.unwrap().to_owned(); Ok(())
    }).unwrap();
    assert_eq!((app.folder_id, app.startup_folder_id(), app.reader_header_key()), (Some(1), Some(3), reader));
    assert_eq!(app.restore_startup_folder(Some(&saved)).unwrap(), Ready);
    assert_eq!(app.folder_id, Some(1));
    // Inspecting another window's assignment changes the checked preference, not this page.
    for (value, expected_id, missing) in [
        (None, None, false), (Some("damaged".to_owned()), None, true), (Some(saved.clone()), Some(3), false)
    ] {
        let (bound, seen) = app.inspect_startup_folder(|name| { assert_eq!(name, key); Ok(value.clone()) }).unwrap();
        assert_eq!((bound.as_str(), seen), (key.as_str(), value));
        assert_eq!((app.startup_folder_id(), app.startup_folder_unavailable()), (expected_id, missing));
        assert_eq!((app.folder_id, app.reader_header_key()), (Some(1), reader));
    }
    assert!(app.inspect_startup_folder(|_| Err("unreadable".into())).is_err());
    assert_eq!(app.startup_folder_id(), Some(3));
    let mut next = App::open(&f.path());
    assert_eq!(next.restore_startup_folder(Some(&saved)).unwrap(), Ready);
    assert_eq!((next.folder_id, next.startup_folder_id()), (Some(3),Some(3)));
    next.select_folder(2);
    let generation = next.startup_folder_revision();
    f.exec(c"UPDATE folders SET name='Renamed' WHERE id=3");
    assert!(next.set_startup_folder_with(Some(3), |_,_| panic!("stale write")).is_err());
    next.reload();
    assert_ne!(next.startup_folder_revision(), generation);
    assert_eq!((next.folder_id, next.startup_folder_id()), (Some(2), Some(3)));
    next.set_startup_folder_with(None, |k,t| { assert_eq!(k,key); assert!(t.is_none()); Ok(()) }).unwrap();
    assert_eq!((next.folder_id,next.startup_folder_id()), (Some(2),None));
    f.exec(c"UPDATE folders SET visible=0 WHERE id=3");
    let mut hidden = App::open(&f.path());
    assert_eq!(hidden.restore_startup_folder(Some(&saved)).unwrap(), FolderNotFound);
    assert_eq!(hidden.folder_id, Some(1));
    assert!(hidden.startup_folder_unavailable() && hidden.startup_folder_id().is_none());
    hidden.reload();
    assert!(hidden.startup_folder_unavailable());
    for target in [None, Some(2)] {
        assert!(hidden.set_startup_folder_with(target, |_,_| Err("write failed".into())).is_err());
        assert!(hidden.startup_folder_unavailable());
    }
    hidden.set_startup_folder_with(Some(2), |_,_| Ok(())).unwrap();
    assert!(!hidden.startup_folder_unavailable() && hidden.startup_folder_id() == Some(2));
    f.exec(c"UPDATE folders SET visible=1,server_id='Reused' WHERE id=3");
    let mut reused = App::open(&f.path());
    assert_eq!(reused.restore_startup_folder(Some(&saved)).unwrap(), FolderNotFound);
    f.exec(c"DELETE FROM folders WHERE id=3");
    let mut gone = App::open(&f.path());
    assert_eq!(gone.restore_startup_folder(Some(&saved)).unwrap(), FolderNotFound);
    assert_eq!(gone.folder_id, Some(1));
    assert!(gone.startup_folder_unavailable());
    gone.set_startup_folder_with(None,|_,v| { assert!(v.is_none()); Ok(()) }).unwrap();
    assert!(!gone.startup_folder_unavailable() && gone.startup_folder_id().is_none());
}

#[test]
fn startup_folder_rejects_replacement_file_and_preserves_automatic_outbox_fallback() {
    use crate::startup_folder::RestoreOutcome::*;
    let a = Fixture::new();
    let b = Fixture::new();
    for f in [&a,&b] {
        f.populate();
        f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
            INSERT INTO folders VALUES(3,'Outbox','Outbox',1,'outbox',1);
            UPDATE folders SET visible=0 WHERE id=1");
    }
    let mut original = App::open(&a.path());
    assert_eq!(original.folder_id,Some(3));
    let key = original.startup_folder_pref_key().unwrap();
    let mut saved = String::new();
    original.set_startup_folder_with(Some(2),|_,token| {saved = token.unwrap().into(); Ok(())}).unwrap();
    let mut replacement = App::open(&b.path());
    assert_ne!(replacement.startup_folder_pref_key().unwrap(),key);
    assert_eq!(replacement.restore_startup_folder(Some(&saved)).unwrap(),FolderNotFound);
    assert_eq!(replacement.folder_id,Some(3));
    let mut automatic = App::open(&a.path());
    assert_eq!(automatic.restore_startup_folder(None).unwrap(),Ready);
    assert_eq!(automatic.folder_id,Some(3));
    assert!(!automatic.startup_folder_unavailable() && automatic.startup_folder_id().is_none());
}

#[test]
fn startup_folder_does_not_open_unpublished_rows_or_reused_reader_ids() {
    use crate::startup_folder::RestoreOutcome::*;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        INSERT INTO folders VALUES(3,'ZZZ','chosen-original',1,'regular',0);
        INSERT INTO messages VALUES(30,3,'Chosen',0,0,5,20,NULL)");
    let mut old = App::open(&f.path());
    let mut token = String::new();
    old.set_startup_folder_with(Some(3), |_,v| {token = v.unwrap().into(); Ok(())}).unwrap();
    old.select_folder(3);
    old.select_message(30);
    let stale = old.reader_header_key().unwrap();
    f.exec(c"UPDATE folders SET server_id='unrelated' WHERE id=3");
    assert_eq!(old.reload_comparing_rows(true),FeedChange::OtherFolder);
    assert_eq!((old.folder_id,old.message_id,old.startup_folder_id()),(Some(1),None,None));
    assert!(old.startup_folder_unavailable());
    assert!(!old.finish_reader(ReadResult { source: old.source_file.clone(), request: stale, scene: Err("late".into()), forward: None, recipients: None, reply: None }));
    f.exec(c"UPDATE folders SET server_id='chosen-original' WHERE id=3;
        WITH RECURSIVE seq(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM seq WHERE x<2150)
        INSERT INTO folders(id,name,server_id,visible,type,local_only) SELECT x,'A','f'||x,1,'regular',0 FROM seq");
    let mut truncated = App::open(&f.path());
    assert_eq!(truncated.folders.len(),2048);
    assert!(!truncated.can_set_startup_folder(3));
    assert_eq!(truncated.restore_startup_folder(Some(&token)).unwrap(),FolderNotFound);
    assert_eq!((truncated.folder_id,truncated.message_id), (Some(1),None));
}

#[test]
fn startup_summary_recovers_only_the_original_remote_folder_without_moving_the_reader() {
    use crate::startup_folder::RestoreOutcome;
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0");
    let mut app = App::open(&f.path());
    let mut token = String::new();
    app.set_startup_folder_with(Some(2), |_,v| { token = v.unwrap().into(); Ok(()) }).unwrap();
    app.select_message(10);
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2");
    app.reload();
    let mut cold = App::open(&f.path());
    assert_eq!(cold.restore_startup_folder(Some(&token)).unwrap(), RestoreOutcome::FolderNotFound);
    cold.select_message(10);
    for a in [&app, &cold] {
        assert!(a.startup_folder_unavailable());
        assert_eq!((a.startup_folder_id(),a.folder_id,a.message_id),(None,Some(1),Some(10)));
    }
    f.exec(c"INSERT INTO folders VALUES(3,'Archive','Archive',1,'regular',0);
        UPDATE folders SET visible=1,server_id='Other' WHERE id=2");
    for a in [&mut app,&mut cold] {
        a.reload();
        assert!(a.startup_folder_unavailable());
        assert_eq!(a.startup_folder_id(),None);
    }
    f.exec(c"UPDATE folders SET server_id='Archive' WHERE id=2");
    for a in [&mut app,&mut cold] {
        a.reload();
        assert!(!a.startup_folder_unavailable());
        assert_eq!((a.startup_folder_id(),a.folder_id,a.message_id),(Some(2),Some(1),Some(10)));
        assert!(a.body_text().contains("Fixture body."));
        a.set_startup_folder_with(None,|_,v| { assert!(v.is_none()); Ok(()) }).unwrap();
    }
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2");
    app.reload();
    f.exec(c"UPDATE folders SET visible=1 WHERE id=2");
    app.reload();
    assert!(!app.startup_folder_unavailable());
    assert_eq!((app.startup_folder_id(),app.message_id),(None,Some(10)));
}

#[test]
fn arrival_pages_use_the_selected_accounts_internal_date_and_keep_display_dates() {
    use crate::store::{DateOrder::*, InboxSort, SortField::*};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN internal_date;
        UPDATE messages SET internal_date=90 WHERE id=10;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1399)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,internal_date)
        SELECT x,1,'Arrival',0,0,50000-x,CASE x%5 WHEN 0 THEN NULL WHEN 1 THEN 0
            WHEN 2 THEN -3 WHEN 3 THEN 0.9 ELSE '11tail' END FROM n");
    let mut app = App::open(&f.path());
    assert!(app.arrival_sort_available());
    app.select_message(10);
    let old = app.reader_header_key().unwrap();
    let ascending = app.inbox_sort().choose(Arrival).with_order(EarliestFirst);
    app.set_inbox_sort_with(ascending, Some(101), || Ok(())).unwrap();
    assert_eq!((app.message_id,app.messages[0].0,app.messages[0].2.timestamp_ms), (Some(10),10,Some(1700000000)));
    assert!(app.body_text().contains("Fixture body."));
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), request: old, scene: Err("old".into()), forward: None, recipients: None, reply: None }));
    let value = |id: i64| if id == 10 { 90 } else { match id%5 { 2 => -3, 4 => 11, _ => 0 } };
    for order in [EarliestFirst, LatestFirst] {
        app.set_inbox_sort(ascending.with_order(order)).unwrap();
        assert!(app.select_folder(1));
        let mut expected: Vec<_> = (100..=1399).rev().chain([10]).collect();
        expected.sort_by_key(|&id| if order == EarliestFirst {value(id)} else {-value(id)});
        for (index, batch) in expected.chunks(500).enumerate() {
            assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(), batch);
            for r in &app.messages {
                assert_eq!(r.2.timestamp_ms, Some(if r.0 == 10 {1700000000} else {50000-r.0}));
            }
            if index<2 { app.turn_page(order==LatestFirst); }
        }
        app.turn_page(order!=LatestFirst);
        assert_eq!(app.messages[0].0,expected[500]);
    }
    let highlight = app.messages.last().unwrap().0;
    app.set_inbox_sort_with(ascending.choose(Date), Some(highlight), || Ok(())).unwrap();
    assert!(app.message_id.is_none() && app.messages.iter().any(|r| r.0==highlight));
    let restored = app.inbox_sort().choose(Arrival);
    assert_eq!(restored, ascending);
    for n in 0..64 {
        let sort = InboxSort::decode(n).unwrap();
        assert_eq!(sort.encode(), n);
        assert_eq!(sort.choose(sort.field()).choose(sort.field()),sort);
    }
    assert!(InboxSort::decode(132).is_none());
    assert_eq!(InboxSort::decode(1).unwrap(), InboxSort::default().with_order(EarliestFirst));
}

#[test]
fn stale_arrival_column_declines_persistence_and_refresh_recovers_the_open_reader() {
    use crate::store::{DateOrder::*, InboxSort, SortField::*};
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN internal_date INTEGER;
        UPDATE messages SET internal_date=0");
    let mut app=App::open(&f.path());
    let stored=InboxSort::default().with_order(EarliestFirst).choose(Arrival);
    app.set_inbox_sort(stored).unwrap();
    app.select_message(10);
    let before=app.reader_header_key();
    f.exec(c"ALTER TABLE messages RENAME COLUMN internal_date TO old_arrival");
    assert!(app.set_inbox_sort_with(stored.choose(Arrival),None,|| panic!("stale write")).is_err());
    assert_eq!((app.inbox_sort(),app.reader_header_key()),(stored,before));
    app.reload();
    assert!(!app.arrival_sort_available());
    assert_eq!((app.inbox_sort().field(),app.date_order(),app.message_id),(Date,EarliestFirst,Some(10)));
    assert!(app.body_text().contains("Fixture body."));
    let mut fresh=App::open(&f.path());
    fresh.set_inbox_sort(stored).unwrap();
    assert_eq!(fresh.inbox_sort(),stored.choose(Date));
    assert!(fresh.set_inbox_sort_with(stored,None,|| panic!("unavailable write")).is_err());
    f.exec(c"ALTER TABLE messages RENAME TO original;
        CREATE VIEW messages AS SELECT *,old_arrival AS internal_date FROM original");
    let view=App::open(&f.path());
    assert!(!view.arrival_sort_available());
}

#[test]
fn flag_pages_follow_android_boolean_then_remembered_date_then_descending_id() {
    use crate::store::{DateOrder::*, InboxSort, SortField::*};
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD uid;
        ALTER TABLE messages ADD read;
        ALTER TABLE messages ADD flagged;
        ALTER TABLE messages ADD flag_group DEFAULT 77;
        CREATE TABLE threads(message_id INTEGER PRIMARY KEY);
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1330)
        INSERT INTO messages(id,folder_id,subject,empty,deleted,date,read,flagged,uid)
        SELECT x,1,'flag',0,0,CASE x%3 WHEN 0 THEN NULL WHEN 1 THEN 0 ELSE -10 END,
            CASE x%5 WHEN 0 THEN NULL WHEN 1 THEN '1tail' WHEN 2 THEN 4294967297
                WHEN 3 THEN 1.5 ELSE 3 END, CASE x%2 WHEN 0 THEN 1 ELSE -1 END,
            'uid-'||x FROM n;
        INSERT INTO threads SELECT id FROM messages WHERE id>100");
    let mut app = App::open(&f.path());
    for field in [Unread, Starred] {
        assert!(app.sort_field_available(field));
        for dates in [EarliestFirst, LatestFirst] {
            for groups in [LatestFirst, EarliestFirst] {
                let sort = InboxSort::default().with_order(dates).choose(field).with_order(groups);
                app.set_inbox_sort(sort).unwrap();
                app.select_folder(1);
                let mut expected: Vec<i64> = (101..=1330).rev().collect();
                expected.sort_by_key(|&id| {
                    let matched = if field == Unread { matches!(id%5, 0|4) } else { id%2==0 };
                    let date = if id%3==2 { -10 } else { 0 };
                    (matched == (groups==EarliestFirst), if dates==EarliestFirst { date } else { -date })
                });
                for (i,batch) in expected.chunks(500).enumerate() {
                    assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(),batch);
                    for row in &app.messages {
                        assert_eq!(row.2.read,Some(!matches!(row.0%5,0|4)));
                        assert_eq!(row.2.starred,Some(row.0%2==0));
                    }
                    if i<2 { app.turn_page(groups==LatestFirst); }
                }
                app.turn_page(groups!=LatestFirst);
                assert_eq!(app.messages[0].0,expected[500]);
                let before=app.messages.clone();
                assert!(app.set_inbox_sort_with(sort.choose(field),None,||Err("refused".into())).is_err());
                assert_eq!(app.messages,before);
                assert_eq!(app.inbox_sort(),sort);
            }
        }
    }
}

#[test]
fn reader_flag_positions_use_three_stable_visits_and_republish_actual_badges() {
    use crate::store::SortField::{Unread,Starred};
    let f=Fixture::new();
    f.populate();
    f.exec(c"PRAGMA journal_mode=WAL;
        ALTER TABLE messages ADD uid;
        ALTER TABLE messages ADD read DEFAULT 0;
        ALTER TABLE messages ADD flagged DEFAULT 0;
        UPDATE messages SET uid='quote''10',date=100 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,uid)
            VALUES(20,1,'a',0,0,90,'u20'),(30,1,'b',0,0,80,'u30'),(40,1,'c',0,0,70,'u40')");
    let mut app=App::open(&f.path());
    app.set_inbox_sort(app.inbox_sort().choose(Unread)).unwrap();
    let ids=|app:&App| app.messages.iter().map(|r|r.0).collect::<Vec<_>>();
    for id in [10,20,30,20] { app.begin_reader(id).unwrap(); }
    assert_eq!(app.flag_page_generation(),0);
    f.exec(c"UPDATE messages SET read=1,flagged=1 WHERE id IN (10,20)");
    app.reload();
    assert_eq!(ids(&app),[10,20,30,40]);
    assert_eq!(app.messages[0].2.read,Some(true));
    assert_eq!(app.messages[0].2.starred,Some(true));
    assert_eq!(app.message_id,Some(20));
    let generation=app.flag_page_generation();
    app.begin_reader(40).unwrap();
    assert_ne!(app.flag_page_generation(),generation);
    assert_eq!(ids(&app),[20,30,40,10]);
    assert_eq!(app.message_id,Some(40));
    app.set_inbox_sort(app.inbox_sort().choose(Starred)).unwrap();
    assert_eq!(ids(&app),[10,20,30,40]);
    // Releasing the remembered unstarred bit moves 20 ahead of the other
    // unstarred rows only if its date would otherwise have placed it later.
    f.exec(c"UPDATE messages SET date=60 WHERE id=20");
    app.reload();
    assert_eq!(ids(&app),[10,30,40,20]);
    assert!(app.dismiss_reader());
    assert_eq!(ids(&app),[10,20,30,40]);
    assert_eq!(app.message_id,None);
    app.begin_reader(20).unwrap();
    f.exec(c"UPDATE messages SET uid='new20',flagged=0 WHERE id=20");
    app.reload();
    assert_eq!(app.message_id,None);
    assert_eq!(ids(&app),[10,30,40,20]);
}

#[test]
fn lost_active_flag_visit_rebases_a_deep_page_and_drops_other_remembered_groups() {
    use crate::store::SortField::Unread;
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD uid;
        ALTER TABLE messages ADD read DEFAULT 0;
        ALTER TABLE folders ADD local_only INTEGER;
        UPDATE folders SET server_id=NULL,local_only=1 WHERE id=1;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1399)
        INSERT INTO messages(id,folder_id,subject,date,deleted,empty,uid)
        SELECT x,1,'local folder',0,0,'local-'||x FROM n");
    let mut app=App::open(&f.path());
    app.set_inbox_sort(app.inbox_sort().choose(Unread)).unwrap();
    app.turn_page(true);
    assert!(matches!(app.page,crate::store::PageRequest::Older(_)));
    let (a,b)=(app.messages[2].0,app.messages[3].0);
    app.begin_reader(a).unwrap();
    app.begin_reader(b).unwrap();
    let change=std::ffi::CString::new(format!("UPDATE messages SET read=1 WHERE id={a};
        UPDATE messages SET uid='reused' WHERE id={b}")).unwrap();
    f.exec(&change);
    app.reload();
    assert_eq!(app.message_id,None);
    assert!(matches!(app.page,crate::store::PageRequest::Newest));
    assert_eq!(app.messages[0].0,10);
    assert!(!app.store.as_ref().unwrap().has_flag_visit(1,a));
}

#[test]
fn stale_dismiss_keeps_the_published_flag_order_until_refresh_can_rebind() {
    use crate::store::SortField::Unread;
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD uid;
        ALTER TABLE messages ADD read DEFAULT 0;
        UPDATE messages SET uid='ten';
        INSERT INTO messages(id,folder_id,subject,date,deleted,empty,uid)
        VALUES(20,1,'second',0,0,0,'twenty')");
    let mut app=App::open(&f.path());
    app.set_inbox_sort(app.inbox_sort().choose(Unread)).unwrap();
    app.begin_reader(10).unwrap();
    f.exec(c"UPDATE messages SET read=1 WHERE id=10");
    app.reload();
    assert_eq!(app.messages[0].0,10);
    let before=app.messages.clone();
    f.exec(c"UPDATE messages SET subject='newer' WHERE id=20");
    assert!(!app.dismiss_reader());
    assert!(app.store.as_ref().unwrap().has_flag_visit(1,10));
    assert_eq!(app.messages,before);
    assert_eq!(app.flag_page_generation(),0);
    assert!(!app.status.text(&[]).is_empty());
    app.reload();
    assert_eq!(app.messages[0].0,20);
    assert!(!app.store.as_ref().unwrap().has_flag_visits());
}

#[test]
fn a_later_flag_column_has_no_historic_override_and_unremembered_date_visits_keep_their_identity() {
    use crate::store::SortField::{Date,Starred,Unread};
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD uid; ALTER TABLE messages ADD read DEFAULT 0;
        UPDATE messages SET uid='ten',date=0 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,uid)
        VALUES(20,1,'twenty',0,0,100,'twenty')");
    let mut app=App::open(&f.path());
    assert!(!app.sort_field_available(Starred));
    app.set_inbox_sort(app.inbox_sort().choose(Unread)).unwrap();
    app.begin_reader(10).unwrap();
    f.exec(c"ALTER TABLE messages ADD flagged DEFAULT 0; UPDATE messages SET flagged=1 WHERE id=10");
    app.reload();
    app.set_inbox_sort(app.inbox_sort().choose(Starred)).unwrap();
    assert_eq!(app.messages[0].0,10);
    app.set_inbox_sort(app.inbox_sort().choose(Date)).unwrap();
    app.begin_reader(20).unwrap();
    app.set_inbox_sort(app.inbox_sort().choose(Unread)).unwrap();
    app.reload();
    assert_eq!(app.message_id,Some(20));
    assert!(app.store.as_ref().unwrap().has_flag_visit(1,10));
    assert!(!app.store.as_ref().unwrap().has_flag_visit(1,20));
    f.exec(c"UPDATE messages SET uid='different-20' WHERE id=20");
    app.reload();
    assert_eq!(app.message_id,None);
    assert!(!app.store.as_ref().unwrap().has_flag_visits());
}

/// Test the OS case functions independently of SQL registration and account schema.
fn verify_subject_support(app: &mut App) -> bool {
    use crate::store::SortField::{Date,Subject};
    let available=crate::store::subject_mapping_available();
    assert_eq!(app.sort_field_available(Subject),available);
    if !available {
        let before=app.messages.clone();
        let stored=app.inbox_sort().choose(Subject);
        app.set_inbox_sort(stored).unwrap();
        assert_eq!(app.inbox_sort().field(),Date);
        assert!(app.set_inbox_sort_with(stored,None,|| panic!("unavailable Subject preference")).is_err());
        assert_eq!(app.messages,before);
    }
    available
}

#[test]
fn subject_pages_use_the_complete_stock_key_in_both_directions() {
    use crate::store::{DateOrder::*, InboxSort, SortField::Subject};
    let f=Fixture::new();
    f.populate();
    f.exec(c"CREATE TABLE threads(message_id INTEGER PRIMARY KEY);
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1361)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT x,1,CASE x%10 WHEN 0 THEN NULL WHEN 1 THEN '' WHEN 2 THEN 'I' WHEN 3 THEN char(305)
            WHEN 4 THEN char(233) WHEN 5 THEN char(201)
            WHEN 6 THEN 'x'||printf('%05000d',0)||'A' WHEN 7 THEN 'x'||printf('%05000d',0)||'Z'
            WHEN 8 THEN char(66560) ELSE char(66600) END,0,0,
            CASE x%4 WHEN 0 THEN NULL WHEN 1 THEN 0.9 WHEN 2 THEN '-2tail' ELSE 3 END FROM n;
        INSERT INTO threads SELECT id FROM messages WHERE id>=100 AND id%31!=0");
    let mut app=App::open(&f.path());
    if !verify_subject_support(&mut app) { return; }
    let mut expected:Vec<i64>=(100..=1361).rev().filter(|id| id%31!=0).collect();
    for dates in [LatestFirst,EarliestFirst] {
        for subjects in [LatestFirst,EarliestFirst] {
            let sort=InboxSort::default().with_order(dates).choose(Subject).with_order(subjects);
            app.set_inbox_sort(sort).unwrap();
            app.select_folder(1);
            expected.sort_by_key(|&id| {
                let group=[0,0,1,1,4,4,2,3,5,6][(id%10) as usize];
                let date=[0,0,-2,3][(id%4) as usize];
                (if subjects==LatestFirst { group } else { -group },
                 if dates==EarliestFirst { date } else { -date },-id)
            });
            for (i,batch) in expected.chunks(500).enumerate() {
                if i!=0 { assert!(app.has_display_page(true)); app.turn_display_page(true); }
                assert_eq!(app.messages.iter().map(|r|r.0).collect::<Vec<_>>(),batch);
                assert_eq!(app.has_display_page(false),i!=0);
            }
            assert!(!app.has_display_page(true));
            app.turn_display_page(false);
            assert_eq!(app.messages[0].0,expected[500]);
            app.reload();
            assert_eq!(app.messages[0].0,expected[500]);
            let deep=app.messages.last().unwrap().0;
            app.begin_reader(deep).unwrap();
            app.set_inbox_sort(sort.choose(Subject)).unwrap();
            assert_eq!(app.message_id,Some(deep));
            assert!(app.open_reader_row().is_some());
            app.dismiss_reader();
        }
    }
}

#[test]
fn subject_sort_rejects_a_stale_boundary_and_unavailable_source_before_persistence() {
    use crate::store::SortField::Subject;
    let f=Fixture::new();
    let mut app=f.older_inbox();
    if !verify_subject_support(&mut app) { return; }
    let sort=app.inbox_sort().choose(Subject);
    app.set_inbox_sort(sort).unwrap();
    app.select_folder(1);
    let before=app.messages.clone();
    let boundary=before.last().unwrap().0;
    f.exec(&std::ffi::CString::new(format!("DELETE FROM messages WHERE id={boundary};
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES({boundary},1,'Moved',0,0,0)")).unwrap());
    app.turn_display_page(true);
    assert_eq!(app.messages,before);
    assert!(app.set_inbox_sort_with(sort.choose(Subject),None,|| panic!("stale preference")).is_err());
    app.reload();
    assert!(app.has_display_page(true));
    app.turn_display_page(true);
    assert!(app.has_display_page(false));
    let ids:Vec<_>=app.messages.iter().map(|r|r.0).collect();
    assert_eq!(ids.len(),2);
    f.exec(c"ALTER TABLE messages RENAME TO source_messages;
        CREATE VIEW messages AS SELECT * FROM source_messages");
    app.reload();
    assert!(!app.sort_field_available(Subject));
    assert!(app.set_inbox_sort_with(sort,None,|| panic!("unavailable preference")).is_err());
}

#[test]
fn subject_requires_a_native_signed_row_id_and_a_genuine_optional_threads_relation() {
    use crate::store::SortField::Subject;
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages RENAME TO original;
        CREATE TABLE messages(id INTEGER PRIMARY KEY DESC,folder_id,subject,deleted,empty,date);
        INSERT INTO messages VALUES(NULL,1,'one',0,0,0),(NULL,1,'two',0,0,0)");
    assert!(!App::open(&f.path()).sort_field_available(Subject));
    f.exec(c"DROP TABLE messages; ALTER TABLE original RENAME TO messages;
        CREATE VIEW threads AS SELECT id AS message_id FROM messages");
    assert!(!App::open(&f.path()).sort_field_available(Subject));
}

#[test]
fn subject_sort_codec_retains_all_prior_orders_and_excludes_ambiguous_encodings() {
    use crate::store::{DateOrder::EarliestFirst,InboxSort,SortField::Subject};
    for value in 0..=u16::from(u8::MAX) {
        if value & 128 != 0 && value & 12 != 0 { assert!(InboxSort::decode(value).is_none()); continue; }
        let sort=InboxSort::decode(value).unwrap();
        assert_eq!(sort.encode(),value);
        if value<64 {
            let subject=sort.choose(Subject).with_order(EarliestFirst);
            assert_eq!(subject.choose(sort.field()).encode(),value|64);
        }
    }
}

#[test]
fn refused_display_page_keeps_the_active_subject_or_flag_reader_and_its_published_cursors() {
    use crate::store::SortField::{Subject,Unread,Starred};
    for field in [Subject,Unread,Starred] {
        let f=Fixture::new(); f.populate();
        f.exec(c"PRAGMA journal_mode=WAL;
            ALTER TABLE messages ADD uid; ALTER TABLE messages ADD read DEFAULT 0;
            ALTER TABLE messages ADD flagged DEFAULT 1;
            UPDATE messages SET uid='selected';
            WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<650)
            INSERT INTO messages(id,folder_id,subject,date,deleted,empty,uid)
            SELECT x,1,'zzz',0,0,0,'uid-'||x FROM n");
        let mut app=App::open(&f.path());
        if field==Subject && !verify_subject_support(&mut app) { continue; }
        assert!(app.sort_field_available(field));
        app.set_inbox_sort(app.inbox_sort().choose(field)).unwrap();
        app.select_message(10);
        if field!=Subject {
            f.exec(c"UPDATE messages SET read=1,flagged=0 WHERE id=10");
            app.reload();
            assert!(app.store.as_ref().unwrap().has_flag_visit(1,10));
        }
        assert!(app.has_display_page(true));
        let key=app.reader_header_key();
        let before=app.messages.clone();
        let cursors=(app.older,app.newer);
        let generation=app.flag_page_generation();
        assert!(!app.turn_display_page(false));
        f.exec(c"UPDATE messages SET subject='changed' WHERE id=100");
        assert!(!app.turn_display_page(true));
        assert_eq!(app.reader_header_key(),key);
        assert_eq!(app.body_text(),"Fixture body.");
        assert_eq!(app.messages,before);
        assert_eq!((app.older,app.newer),cursors);
        assert_eq!(app.flag_page_generation(),generation);
        assert!(app.status.text(&[]).contains("Refresh"));
        assert!(app.store.as_ref().unwrap().check_page_version().is_err());
        if field!=Subject { assert!(app.store.as_ref().unwrap().has_flag_visit(1,10)); }
        app.reload();
        // Closing a flag reader can move its anchor to the end. If that leaves
        // no next page, the turn must leave the active view intact.
        if field==Subject {
            assert!(app.turn_display_page(true));
            assert!(app.message_id.is_none());
        } else {
            assert!(!app.turn_display_page(true));
            assert_eq!(app.message_id,Some(10));
            assert!(app.store.as_ref().unwrap().has_flag_visit(1,10));
        }
    }
}

#[test]
fn attachment_pages_use_mapped_count_and_date_for_both_groups_and_reanchor() {
    use crate::store::{DateOrder::*,InboxSort,SortField::Attachment};
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD attachment_count;
        CREATE TABLE threads(message_id INTEGER PRIMARY KEY);
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1600)
        INSERT INTO messages(id,folder_id,subject,date,empty,deleted,attachment_count)
        SELECT x,1,'test',CASE x%4 WHEN 0 THEN '0x10trail' WHEN 1 THEN 2 WHEN 2 THEN NULL ELSE '010tail' END,0,0,
            CASE x%8 WHEN 0 THEN NULL WHEN 1 THEN 2147483648 WHEN 2 THEN 4294967297 WHEN 3 THEN -4294967295
            WHEN 4 THEN '0x2more' WHEN 5 THEN 1.75 WHEN 6 THEN 4294967295 ELSE 0 END FROM n;
        INSERT INTO threads SELECT id FROM messages WHERE id%23!=0 AND id>=100;
        INSERT INTO messages(id,folder_id,subject,date,empty,deleted,attachment_count)
            VALUES(8000,1,'threadless',x'0001',0,0,x'31'), (8001,1,'deleted',x'31',0,1,x'31'),
            (8002,1,'empty',x'31',1,0,x'31'), (8003,2,'elsewhere',x'31',0,0,x'31');
        INSERT INTO threads VALUES(8001),(8002),(8003)");
    let mut app=App::open(&f.path());
    assert!(app.sort_field_available(Attachment));
    let mut expected:Vec<i64>=(100..=1600).filter(|id| id%23!=0).collect();
    let attached=|id:i64| matches!(id%8,2..=5);
    for date in [LatestFirst,EarliestFirst] {
        for group in [LatestFirst,EarliestFirst] {
            let sort=InboxSort::default().with_order(date).choose(Attachment).with_order(group);
            app.set_inbox_sort_with(sort,None,||Ok(())).unwrap();
            assert!(app.select_folder(1));
            expected.sort_by_key(|&id| {
                let mapped_date=[16,2,0,8][(id%4) as usize];
                (attached(id)==(group==EarliestFirst), if date==EarliestFirst {mapped_date} else {-mapped_date},-id)
            });
            for (i,batch) in expected.chunks(500).enumerate() {
                if i!=0 { assert!(app.turn_display_page(true)); }
                assert_eq!(app.messages.iter().map(|r|r.0).collect::<Vec<_>>(),batch);
                assert!(app.messages.iter().all(|r| r.2.has_attachments==attached(r.0)));
            }
            assert!(app.turn_display_page(false));
            assert_eq!(app.messages[0].0,expected[500]);
            app.reload();
            assert_eq!(app.messages[0].0,expected[500]);
            let picked=app.messages[250].0;
            app.begin_reader(picked).unwrap();
            app.set_inbox_sort_with(sort.choose(Attachment),None,||Ok(())).unwrap();
            assert_eq!(app.message_id,Some(picked));
            assert!(app.open_reader_row().is_some());
            app.dismiss_reader();
        }
    }
    let saved=app.inbox_sort();
    let page=app.messages.clone();
    f.exec(c"UPDATE messages SET attachment_count=0 WHERE id=101");
    assert!(app.set_inbox_sort_with(saved.choose(Attachment),None,||panic!("stale save")).is_err());
    assert_eq!((app.inbox_sort(),&app.messages),(saved,&page));
}

#[test]
fn an_unsupported_attachment_count_or_date_refuses_the_whole_folder_and_recovers() {
    use crate::store::{InboxSort,SortField::{Attachment,Date},INVALID_ATTACHMENT_ORDER};
    let f=Fixture::new(); f.populate();
    let saved=InboxSort::default().choose(Attachment);
    let mut app=App::open(&f.path());
    assert!(!app.sort_field_available(Attachment));
    assert!(app.set_inbox_sort_with(saved,None,||panic!("missing column save")).is_err());
    f.exec(c"ALTER TABLE messages ADD attachment_count; UPDATE messages SET attachment_count=1");
    app.reload();
    app.set_inbox_sort_with(saved,None,||Ok(())).unwrap();
    app.select_message(10);
    f.exec(c"INSERT INTO messages(id,folder_id,subject,date,empty,deleted,attachment_count)
        VALUES(30,1,'bad count',-50,0,0,x'31')");
    app.reload();
    assert_eq!(app.inbox_sort().field(),Date);
    assert_eq!(app.message_id,Some(10));
    assert!(!app.sort_field_available(Attachment));
    assert!(app.messages.iter().any(|r| r.0==30 && !r.2.has_attachments));
    let mut fresh=App::open(&f.path());
    let before=fresh.messages.clone();
    assert_eq!(fresh.set_inbox_sort_with(saved,None,||panic!("bad count saved")).unwrap_err(),INVALID_ATTACHMENT_ORDER);
    assert_eq!(fresh.messages,before);
    let mut changed_mind=App::open(&f.path());
    changed_mind.set_inbox_sort(saved).unwrap();
    let effective=changed_mind.inbox_sort();
    assert!(changed_mind.set_inbox_sort_with(effective,None,||Err("write refused".into())).is_err());
    assert!(changed_mind.select_folder(2));
    assert_eq!(changed_mind.inbox_sort(),saved);
    assert!(changed_mind.select_folder(1));
    changed_mind.set_inbox_sort_with(effective,None,||Ok(())).unwrap();
    assert!(changed_mind.select_folder(2));
    assert_eq!(changed_mind.inbox_sort(),effective);
    let mut reopened=App::open(&f.path());
    reopened.set_inbox_sort(saved).unwrap();
    assert_eq!(reopened.inbox_sort().field(),Date);
    assert!(reopened.status.text(&[]).contains("attachment order"));
    f.exec(c"UPDATE messages SET attachment_count=0,date=x'32' WHERE id=30");
    reopened.reload();
    assert_eq!(reopened.inbox_sort().field(),Date);
    assert!(!reopened.sort_field_available(Attachment));
    assert!(reopened.status.text(&[]).contains("attachment order"));
    assert!(reopened.set_inbox_sort_with(saved,None,||panic!("bad date saved")).is_err());
    assert!(reopened.select_folder(2));
    assert_eq!(reopened.inbox_sort(),saved);
    assert!(reopened.select_folder(1));
    assert_eq!(reopened.inbox_sort().field(),Date);
    f.exec(c"UPDATE messages SET date='0x20' WHERE id=30");
    reopened.reload();
    assert!(reopened.sort_field_available(Attachment));
    assert_eq!(reopened.inbox_sort(),saved);
}

#[test]
fn attachment_codec_retains_legacy_subject_codes_and_rejects_multiple_fields() {
    use crate::store::{DateOrder::EarliestFirst,InboxSort,SortField::Attachment};
    for value in 0..=1023 {
        let invalid=if value & 256 !=0 {value & (128|12)!=0} else {value & 128!=0 && value & 12!=0};
        if invalid { assert!(InboxSort::decode(value).is_none()); continue; }
        let sort=InboxSort::decode(value).unwrap();
        assert_eq!(sort.encode(),value);
        if value<256 {
            let with=sort.choose(Attachment).with_order(EarliestFirst);
            assert_eq!(with.choose(sort.field()).encode(),value|512);
        }
    }
    for invalid in [1024|256,1024|128,1024|4,4096,u16::MAX] { assert!(InboxSort::decode(invalid).is_none()); }
}

#[test]
fn physical_time_projection_preserves_cursorwindow_base_zero_dates_across_pages_and_reader_reanchors() {
    use crate::store::{DateOrder::*,InboxSort,SortField::*};
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD internal_date;
        ALTER TABLE messages ADD read DEFAULT 0;
        ALTER TABLE messages ADD flagged DEFAULT 1;
        ALTER TABLE messages ADD uid;
        UPDATE messages SET subject='Same',date='0x10tail',internal_date='010suffix',uid='selected' WHERE id=10;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1400)
        INSERT INTO messages(id,folder_id,subject,date,internal_date,deleted,empty,uid)
        SELECT x,1,'Same',
            CASE x%8 WHEN 0 THEN '0x10tail' WHEN 1 THEN 2 WHEN 2 THEN '010suffix' WHEN 3 THEN NULL
                WHEN 4 THEN x'3939' WHEN 5 THEN 1e999 WHEN 6 THEN 'junk' ELSE -2.9 END,
            CASE x%4 WHEN 0 THEN '010suffix' WHEN 1 THEN 2 WHEN 2 THEN '0x10tail' ELSE x'3939' END,
            0,0,'uid-'||x FROM n");
    let timestamp=|id:i64| -> Option<i64> {
        if id==10 { return Some(16); }
        [Some(16),Some(2),Some(8),None,None,None,Some(0),Some(-2)][(id%8) as usize]
    };
    let arrival=|id:i64| if id==10 {8} else {[8,2,16,0][(id%4) as usize]};
    let mut app=App::open(&f.path());
    let mut fields=vec![Date,Arrival,Unread,Starred];
    if verify_subject_support(&mut app) { fields.push(Subject); }
    for field in fields {
        for direction in [LatestFirst,EarliestFirst] {
            let mut sort=InboxSort::default().with_order(direction);
            if field!=Date { sort=sort.choose(field); }
            if field==Arrival { sort=sort.with_order(direction); }
            app.set_inbox_sort_with(sort,None,||Ok(())).unwrap();
            assert!(app.select_folder(1));
            let mut expected:Vec<i64>=(100..=1400).chain([10]).collect();
            expected.sort_by_key(|&id| {
                let key=if field==Arrival {arrival(id)} else {timestamp(id).unwrap_or(0)};
                (if direction==EarliestFirst {key} else {-key},-id)
            });
            for (index,batch) in expected.chunks(500).enumerate() {
                if index!=0 { assert!(app.turn_display_page(true)); }
                assert_eq!(app.messages.iter().map(|r|r.0).collect::<Vec<_>>(),batch);
                for row in &app.messages { assert_eq!(row.2.timestamp_ms,timestamp(row.0)); }
            }
            assert!(app.turn_display_page(false));
            assert_eq!(app.messages[0].0,expected[500]);
            // Reanchor by the actual selected row, including when its full time
            // key compares differently from sqlite3_column_int64('0x10tail').
            let (_,page)=app.store.as_ref().unwrap().page_at_message(1,10,sort).unwrap().unwrap();
            assert_eq!((page.rows[0].0,page.rows[0].2.timestamp_ms),(10,Some(16)));
        }
    }
    app.set_inbox_sort_with(InboxSort::default(),None,||Ok(())).unwrap();
    assert!(app.select_folder(1));
    app.select_message(10);
    assert_eq!(app.body_text(),"Fixture body.");
    let reverse=InboxSort::default().with_order(EarliestFirst);
    app.set_inbox_sort_with(reverse,None,||Ok(())).unwrap();
    assert_eq!(app.message_id,Some(10));
    assert_eq!(app.messages[app.open_reader_row().unwrap()].2.timestamp_ms,Some(16));
    assert_eq!(app.body_text(),"Fixture body.");
    app.reload();
    assert_eq!(app.message_id,Some(10));
    assert_eq!(app.messages[app.open_reader_row().unwrap()].2.timestamp_ms,Some(16));
}

#[test]
fn physical_date_producer_is_rechecked_after_external_wal_changes_on_one_store() {
    let f=Fixture::new();
    f.populate();
    f.exec(c"PRAGMA journal_mode=WAL;
        UPDATE messages SET date='0x10tail' WHERE id=10;
        INSERT INTO messages(id,folder_id,date,deleted,empty) VALUES(20,1,2,0,0)");
    let store=crate::store::Store::open(&f.path()).unwrap();
    let page=|| store.message_page(1,crate::store::PageRequest::Newest).unwrap().rows
        .into_iter().map(|r|(r.0,r.2.timestamp_ms)).collect::<Vec<_>>();
    assert_eq!(page(),[(10,Some(16)),(20,Some(2))]);
    f.exec(c"PRAGMA application_id=77");
    assert_eq!(page(),[(20,Some(2)),(10,Some(0))]);
    f.exec(c"PRAGMA application_id=0; ALTER TABLE folders RENAME COLUMN server_id TO unowned");
    assert_eq!(page(),[(20,Some(2)),(10,Some(0))]);
    f.exec(c"ALTER TABLE folders RENAME COLUMN unowned TO server_id");
    assert_eq!(page(),[(10,Some(16)),(20,Some(2))]);
}

#[test]
fn physical_flags_keep_their_cursorwindow_values_across_display_paging_and_reader_visits() {
    use crate::store::{InboxSort, SortField::{Date, Starred, Unread}};
    let f=Fixture::new(); f.populate();
    f.exec(c"ALTER TABLE messages ADD read; ALTER TABLE messages ADD flagged; ALTER TABLE messages ADD uid;
        UPDATE messages SET read='0x100000001tail',flagged=-4294967295,uid='selected' WHERE id=10;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1199)
        INSERT INTO messages(id,folder_id,subject,date,empty,deleted,read,flagged,uid)
        SELECT x,1,'case',x,0,0,
            CASE x%4 WHEN 0 THEN '0x1tail' WHEN 1 THEN NULL WHEN 2 THEN 2 ELSE 1.9 END,
            CASE x%4 WHEN 0 THEN 4294967297 WHEN 1 THEN '0100000000001tail' WHEN 2 THEN -1 ELSE 0 END,
            'uid-'||x FROM n");
    let mut app=App::open(&f.path());
    for field in [Date,Starred,Unread] {
        let sort=if field==Date { InboxSort::default() } else { InboxSort::default().choose(field) };
        app.set_inbox_sort_with(sort,None,||Ok(())).unwrap();
        assert!(app.select_folder(1));
        let mut expected=(100..=1199).chain([10]).collect::<Vec<i64>>();
        let bits=|id:i64| (id==10 || matches!(id%4,0|3), id==10 || matches!(id%4,0|1));
        expected.sort_by_key(|&id| {
            let (read,starred)=bits(id);
            (match field { Unread=>read, Starred=>!starred, _=>false }, if id==10 {-1700000000} else {-id})
        });
        for (i,chunk) in expected.chunks(500).enumerate() {
            if i>0 { assert!(app.turn_display_page(true)); }
            assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(),chunk);
            for row in &app.messages {
                let (read,starred)=bits(row.0);
                assert_eq!((row.2.read,row.2.starred),(Some(read),Some(starred)));
            }
        }
        assert!(app.turn_display_page(false));
        assert_eq!(app.messages[0].0,expected[500]);
    }
    let starred=InboxSort::default().choose(Starred);
    app.set_inbox_sort_with(starred,None,||Ok(())).unwrap();
    app.select_message(10);
    f.exec(c"UPDATE messages SET flagged=0 WHERE id=10");
    app.reload();
    assert_eq!(app.messages[0].0,10);
    assert_eq!(app.messages[0].2.starred,Some(false));
    assert_eq!(app.body_text(),"Fixture body.");
    // A BLOB is undecodable even when its bytes spell '1'. It can't inherit a
    // previously known star on this visit or disable sorting by the valid read bit.
    f.exec(c"UPDATE messages SET flagged=x'31' WHERE id=10");
    app.reload();
    assert_eq!(app.message_id,Some(10));
    assert_eq!(app.inbox_sort().field(),Date);
    assert!(!app.sort_field_available(Starred) && app.sort_field_available(Unread));
    assert_eq!(app.messages[app.open_reader_row().unwrap()].2.starred,None);
    assert!(app.set_inbox_sort_with(starred,None,||panic!("invalid star persisted")).is_err());
    app.set_inbox_sort_with(InboxSort::default().choose(Unread),None,||Ok(())).unwrap();
    assert_eq!(app.body_text(),"Fixture body.");
    f.exec(c"UPDATE messages SET flagged='0x1!' WHERE id=10");
    app.reload();
    assert!(app.sort_field_available(Starred));
    app.set_inbox_sort_with(starred,None,||Ok(())).unwrap();
    assert_eq!(app.messages[app.open_reader_row().unwrap()].2.starred,Some(true));
}

#[test]
fn sender_order_uses_complete_visible_names_and_transactionally_reanchors_context_changes() {
    use crate::store::{DateOrder::*, InboxSort, SenderContext, SortField::{Date,Sender}};
    let f=Fixture::new(); f.populate();
    f.exec(c"ALTER TABLE messages ADD sender_list TEXT;
        UPDATE messages SET sender_list='z@test.invalid;'||char(1)||'Alpha',date='0x10tail' WHERE id=10;
        WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<1299)
        INSERT INTO messages(id,folder_id,subject,date,empty,deleted,sender_list)
        SELECT x,1,'row',x%3,0,0,CASE x%4 WHEN 0 THEN NULL WHEN 1 THEN 'a@test.invalid;'||char(1)||'Zulu'
            WHEN 2 THEN 'z@test.invalid;'||char(1)||'Alpha' ELSE 'b@test.invalid' END FROM n");
    let mut app=App::open(&f.path());
    let names=SenderContext{show_names:true,unknown_sender:"Omega"};
    let plain=SenderContext{show_names:false,unknown_sender:"Omega"};
    assert!(!app.set_sender_context_with(names,None,||Ok(())).unwrap());
    let sort=InboxSort::default().choose(Sender);
    assert_eq!(sort.encode(),1024);
    assert_eq!(sort.with_order(EarliestFirst).encode(),3072);
    assert_eq!(InboxSort::decode(3072),Some(sort.with_order(EarliestFirst)));
    if !verify_subject_support(&mut app) {
        assert!(!app.sort_field_available(Sender));
        assert!(app.set_inbox_sort_with(sort,None,||panic!("unavailable save")).is_err());
        return;
    }
    for ctx in [names,plain] {
        app.set_sender_context_with(ctx,None,||Ok(())).unwrap();
        for order in [LatestFirst,EarliestFirst] {
            app.set_inbox_sort_with(sort.with_order(order),None,||Ok(())).unwrap();
            assert!(app.select_folder(1));
            let mut expected=(100..=1299).chain([10]).collect::<Vec<i64>>();
            let key=|id:i64| if id==10 || id%4==2 { if ctx.show_names {"alpha"} else {"z@test.invalid"} }
                else if id%4==1 { if ctx.show_names {"zulu"} else {"a@test.invalid"} }
                else if id%4==0 {"omega"} else {"b@test.invalid"};
            let date=|id:i64| if id==10 {16} else {id%3};
            expected.sort_by(|&a,&b| {
                let primary=key(a).cmp(key(b));
                (if order==LatestFirst {primary} else {primary.reverse()}).then_with(||date(b).cmp(&date(a))).then_with(||b.cmp(&a))
            });
            for (i,want) in expected.chunks(500).enumerate() {
                if i>0 { assert!(app.turn_display_page(true)); }
                assert_eq!(app.messages.iter().map(|r|r.0).collect::<Vec<_>>(),want);
            }
            assert!(app.turn_display_page(false));
            assert_eq!(app.messages[0].0,expected[500]);
        }
    }
    app.set_sender_context_with(names,None,||Ok(())).unwrap();
    app.set_inbox_sort_with(sort,None,||Ok(())).unwrap();
    app.select_message(10);
    let before=(app.messages.clone(),app.reader_header_key());
    assert!(app.set_sender_context_with(plain,None,||Err("refused".into())).is_err());
    assert_eq!((app.messages.clone(),app.reader_header_key()),before);
    assert!(app.set_sender_context_with(plain,None,||Ok(())).unwrap());
    assert_eq!(app.message_id,Some(10));
    assert_eq!(app.body_text(),"Fixture body.");
    app.reload();
    assert_eq!((app.inbox_sort(),app.message_id,app.sender_context),(sort,Some(10),Some(plain)));
    assert!(app.select_folder(2));
    assert_eq!(app.inbox_sort().field(),Date);
    assert!(!app.sort_field_available(Sender));
    assert!(app.select_folder(1));
    assert_eq!(app.inbox_sort(),sort);
    // Under the size cap, a malformed later tuple can still suppress the entire
    // displayed From. It must refuse the folder even beyond the first 500 rows.
    f.exec(c"UPDATE messages SET sender_list='x@test.invalid,'||char(1)||'bad'||char(0)||'tail' WHERE id=1299");
    app.reload();
    assert_eq!(app.inbox_sort().field(),Date);
    assert!(!app.sort_field_available(Sender));
    assert!(app.set_inbox_sort_with(sort,None,||panic!("unsupported write")).is_err());
    f.exec(c"UPDATE messages SET sender_list=NULL WHERE id=1299");
    app.reload();
    assert_eq!(app.inbox_sort(),sort);
}

fn sender_intent_fixture() -> Fixture {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD sender_list TEXT;
        UPDATE messages SET sender_list='alpha@example.invalid',date=1 WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,date,empty,deleted,sender_list) VALUES
        (20,1,'Later Zulu',15,0,0,'zulu@example.invalid'),(21,1,'Earlier Zulu',10,0,0,'zulu@example.invalid'),
        (31,2,'Archived',7,0,0,'elsewhere@example.invalid');
        INSERT INTO message_parts(id,root,parent,mime_type,encoding,charset,data_location,data,seq) VALUES
        (30,30,-1,'text/plain','8bit','utf-8',1,CAST('Archive message.' AS BLOB),0);
        UPDATE messages SET message_part_id=30 WHERE id=31");
    f
}

#[test]
fn saved_sender_waits_for_the_same_accounts_unique_visible_inbox() {
    use crate::store::{DateOrder::EarliestFirst, InboxSort, SenderContext, SortField::Sender};
    let fixture = sender_intent_fixture();
    // A hidden second claimant still makes the visible Inbox ambiguous.
    fixture.exec(c"INSERT INTO folders VALUES(3,'Duplicate','inbox',0,'regular')");
    let mut app = App::open(&fixture.path());
    let context = SenderContext { show_names: true, unknown_sender: "<Unknown Sender>" };
    app.set_sender_context_with(context, None, || Ok(())).unwrap();
    let saved = InboxSort::default().with_order(EarliestFirst).choose(Sender).with_order(EarliestFirst);
    assert!(!app.sort_field_available(Sender));
    app.set_inbox_sort(saved).unwrap(); // preference restore, not an unavailable menu command
    assert_eq!((app.inbox_sort(), app.deferred_inbox_sort), (saved.for_source(false), Some(saved)));
    assert!(app.select_folder(2));
    app.select_message(31);
    assert_eq!(app.body_text(), "Archive message.");
    fixture.exec(c"DELETE FROM folders WHERE id=3; UPDATE folders SET visible=0 WHERE id=1");
    app.reload();
    assert_eq!((app.folder_id, app.message_id, app.deferred_inbox_sort), (Some(2), Some(31), Some(saved)));
    fixture.exec(c"UPDATE folders SET visible=1 WHERE id=1");
    app.reload();
    assert_eq!((app.folder_id, app.message_id, app.inbox_sort()), (Some(2), Some(31), saved.for_source(false)));
    assert!(!app.sort_field_available(Sender)); // recovery does not retarget Archive or its reader
    assert!(app.select_folder(1));
    if crate::store::subject_mapping_available() {
        assert_eq!((app.inbox_sort(), app.deferred_inbox_sort), (saved, None));
        // Reverse alphabetical, then earliest Date on the equal senders.
        assert_eq!(app.messages.iter().map(|row| row.0).collect::<Vec<_>>(), [21,20,10]);
    } else {
        assert_eq!((app.inbox_sort(), app.deferred_inbox_sort), (saved.for_source(false), Some(saved)));
    }
}

#[test]
fn explicit_date_choice_replaces_deferred_sender_even_when_no_folder_is_visible() {
    use crate::store::{DateOrder::EarliestFirst, InboxSort, SenderContext, SortField::Sender};
    let fixture = sender_intent_fixture();
    fixture.exec(c"UPDATE folders SET visible=0");
    let mut app = App::open(&fixture.path());
    let context = SenderContext { show_names: true, unknown_sender: "<Unknown Sender>" };
    app.set_sender_context_with(context, None, || Ok(())).unwrap();
    let saved = InboxSort::default().with_order(EarliestFirst).choose(Sender).with_order(EarliestFirst);
    app.set_inbox_sort(saved).unwrap();
    app.reload();
    let date = saved.for_source(false);
    assert_eq!((app.folder_id, app.inbox_sort(), app.deferred_inbox_sort), (None, date, Some(saved)));
    let key = app.inbox_order_pref_key().unwrap();
    assert!(!app.sort_is_committed(date));
    assert!(app.commit_inbox_sort(date, None, Some("other-account"), |_, _| panic!("stale preference write")).is_err());
    assert_eq!(app.deferred_inbox_sort, Some(saved));
    let mut writes = 0;
    // Choosing the same visible Date is a real change of intent. A failed
    // preference write may not cancel the deferred Sender order.
    assert!(app.set_inbox_sort_with(date, None, || Err("write refused".into())).is_err());
    assert_eq!(app.deferred_inbox_sort, Some(saved));
    assert!(app.commit_inbox_sort(date, None, Some(&key), |bound, sort| {
        assert_eq!(bound, key.as_str());
        assert_eq!(sort, date);
        writes += 1;
        Ok(())
    }).unwrap());
    assert!(!app.commit_inbox_sort(date, None, Some(&key), |_, _| panic!("no-op wrote a setting")).unwrap());
    assert_eq!(writes, 1);
    fixture.exec(c"UPDATE folders SET visible=1 WHERE id=1");
    app.reload();
    assert_eq!((app.folder_id, app.inbox_sort(), app.deferred_inbox_sort), (Some(1), date, None));
    assert_eq!(app.messages.iter().map(|row| row.0).collect::<Vec<_>>(), [10,21,20]);
}

#[cfg(unix)]
#[test]
fn displaced_account_with_matching_ids_does_not_inherit_deferred_sender() {
    use crate::store::{DateOrder::EarliestFirst, InboxSort, SenderContext, SortField::Sender};
    let original = sender_intent_fixture();
    let replacement = sender_intent_fixture();
    original.exec(c"UPDATE folders SET visible=0 WHERE id=1");
    let mut app = App::open(&original.path());
    let context = SenderContext { show_names: true, unknown_sender: "<Unknown Sender>" };
    app.set_sender_context_with(context, None, || Ok(())).unwrap();
    let saved = InboxSort::default().choose(Sender).with_order(EarliestFirst);
    app.set_inbox_sort(saved).unwrap();
    assert_eq!((app.folder_id, app.deferred_inbox_sort), (Some(2), Some(saved)));
    std::fs::rename(replacement.path(), original.path()).unwrap();
    assert_eq!(app.reload_comparing_rows(true), FeedChange::OtherMailbox);
    app.set_sender_context_with(context, None, || Ok(())).unwrap();
    assert!(app.select_folder(1));
    assert_eq!((app.inbox_sort(), app.deferred_inbox_sort), (InboxSort::default(), None));
    assert_eq!(app.messages.iter().map(|row| row.0).collect::<Vec<_>>(), [20,21,10]);
}

#[test]
fn sort_shortcuts_cycle_in_stock_enum_order_and_remember_each_reversal() {
    use crate::{reader_navigation::SortShortcut::{Cycle, Reverse},
        store::{DateOrder::{EarliestFirst, LatestFirst}, InboxSort, SenderContext, SortField::*}};
    let f = sender_intent_fixture();
    f.exec(c"ALTER TABLE messages ADD internal_date INTEGER DEFAULT 0;
        ALTER TABLE messages ADD read INTEGER DEFAULT 0; ALTER TABLE messages ADD flagged INTEGER DEFAULT 0;
        ALTER TABLE messages ADD uid TEXT; UPDATE messages SET uid='uid-'||id;
        ALTER TABLE messages ADD attachment_count INTEGER DEFAULT 0");
    let mut app = App::open(&f.path());
    app.set_sender_context_with(SenderContext { show_names: true, unknown_sender: "Unknown" }, None, || Ok(())).unwrap();
    let seed = InboxSort::default().choose(Arrival).with_order(EarliestFirst).choose(Unread).with_order(EarliestFirst).choose(Date);
    app.set_inbox_sort_with(seed, None, || Ok(())).unwrap();
    app.select_message(10);

    // This is SortType.entries, not the order of menu entries (Star precedes Unread there).
    let has_text_order = crate::store::subject_mapping_available();
    let cycle: Vec<_> = [Arrival, Subject, Sender, Unread, Starred, Attachment, Date].into_iter()
        .filter(|&field| has_text_order || !matches!(field, Subject | Sender)).collect();
    for &field in &cycle {
        let current = app.inbox_sort();
        let proposed = app.inbox_shortcut_sort(Cycle).unwrap();
        let remembered = if matches!(field, Arrival | Unread) { EarliestFirst } else { LatestFirst };
        assert_eq!((proposed.field(), proposed.order()), (field, remembered));
        assert_eq!(app.inbox_sort(), current); // A proposal neither commits nor disturbs the open row.
        app.set_inbox_sort_with(proposed, None, || Ok(())).unwrap();
        let reversed = app.inbox_shortcut_sort(Reverse).unwrap();
        let opposite = if remembered == LatestFirst { EarliestFirst } else { LatestFirst };
        assert_eq!(reversed, proposed.with_order(opposite));
        app.set_inbox_sort_with(reversed, None, || Ok(())).unwrap();
        assert_eq!(app.message_id, Some(10));
    }
    for &field in &cycle {
        let proposed = app.inbox_shortcut_sort(Cycle).unwrap();
        let reversed = if matches!(field, Arrival | Unread) { LatestFirst } else { EarliestFirst };
        assert_eq!((proposed.field(), proposed.order()), (field, reversed));
        app.set_inbox_sort_with(proposed, None, || Ok(())).unwrap();
    }
}

#[test]
fn explicit_sort_shortcuts_from_archive_supersede_unavailable_saved_sender() {
    use crate::{reader_navigation::SortShortcut::{Cycle, Reverse},
        store::{DateOrder::EarliestFirst, InboxSort, SenderContext, SortField::*}};
    let f = sender_intent_fixture();
    f.exec(c"ALTER TABLE messages ADD attachment_count INTEGER DEFAULT 0");
    for shortcut in [Cycle, Reverse] {
        let mut app = App::open(&f.path());
        app.set_sender_context_with(SenderContext { show_names: false, unknown_sender: "Unknown" }, None, || Ok(())).unwrap();
        assert!(app.select_folder(2));
        let saved = InboxSort::default().choose(Sender).with_order(EarliestFirst);
        app.set_inbox_sort(saved).unwrap();
        assert_eq!((app.inbox_sort().field(), app.deferred_inbox_sort), (Date, Some(saved)));
        let explicit = app.inbox_shortcut_sort(shortcut).unwrap();
        let displayed = saved.for_source(false);
        let first_available = if crate::store::subject_mapping_available() { Subject } else { Attachment };
        assert_eq!(explicit, displayed.choose(if shortcut == Reverse { Date } else { first_available }));
        assert_eq!(app.deferred_inbox_sort, Some(saved));
        app.set_inbox_sort_with(explicit, None, || Ok(())).unwrap();
        if shortcut == Cycle {
            // From Subject in Archive, skip Sender (wrong role) and both unavailable flags;
            // without text comparison the Attachment choice instead wraps straight to Date.
            let next = if first_available == Subject { Attachment } else { Date };
            assert_eq!(app.inbox_shortcut_sort(Cycle), Some(explicit.choose(next)));
        }
        assert!(app.select_folder(1));
        assert_eq!((app.inbox_sort(), app.deferred_inbox_sort), (explicit, None));
    }
}

#[test]
fn sort_shortcuts_distinguish_a_real_date_only_account_from_welcome_and_first_scan() {
    use crate::{reader_navigation::SortShortcut::{Cycle, Reverse}, store::{DateOrder::EarliestFirst, InboxSort}};
    let f = Fixture::new();
    let welcome = App::open(&f.path());
    assert_eq!((welcome.inbox_shortcut_sort(Cycle), welcome.inbox_shortcut_sort(Reverse)), (None, None));
    f.populate();
    // Removing the PK proof makes text order unavailable without depending on system ICU.
    f.exec(c"ALTER TABLE messages RENAME TO original; CREATE TABLE messages AS SELECT * FROM original WHERE 0;
        UPDATE folders SET visible=0");
    let empty = App::open(&f.path());
    assert!(empty.store.is_some() && empty.folders.is_empty());
    assert_eq!(empty.inbox_shortcut_sort(Cycle), None); // don't wrap to Date and reverse it
    assert_eq!(empty.inbox_shortcut_sort(Reverse), Some(InboxSort::default().with_order(EarliestFirst)));

    let mirror = Fixture::new();
    let source = mirror.path().with_file_name("maildir");
    for part in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(part)).unwrap(); }
    crate::sync::configure_maildir(&mirror.path(), &source).unwrap();
    let pending = App::open(&mirror.path());
    assert!(pending.maildir_first_scan_pending() && pending.messages.is_empty());
    assert_eq!((pending.inbox_shortcut_sort(Cycle), pending.inbox_shortcut_sort(Reverse)), (None, None));
}

#[cfg(unix)]
#[test]
fn sort_shortcut_proposed_before_a_file_swap_cannot_save_on_the_new_account() {
    use crate::reader_navigation::SortShortcut::Reverse;
    let f = sender_intent_fixture();
    let other = sender_intent_fixture();
    let mut app = App::open(&f.path());
    let before = app.inbox_sort();
    let proposed = app.inbox_shortcut_sort(Reverse).unwrap();
    std::fs::rename(other.path(), f.path()).unwrap();
    assert!(app.set_inbox_sort_with(proposed, None, || panic!("displaced shortcut persisted")).is_err());
    assert_eq!(app.inbox_sort(), before);
    assert_eq!(app.reload_comparing_rows(true), FeedChange::OtherMailbox);
    assert_eq!(app.inbox_sort(), before);
}

#[test]
fn folder_epoch_scopes_the_physical_reader_even_before_the_first_flag_visit() {
    use crate::store::SortField::{Date, Unread};
    for field in [Date, Unread] {
        let f = Fixture::new();
        f.populate();
        f.exec(c"PRAGMA journal_mode=WAL;
            ALTER TABLE messages ADD uid TEXT;
            ALTER TABLE messages ADD read INTEGER DEFAULT 0;
            UPDATE messages SET uid='42' WHERE id=10;
            CREATE TABLE folder_extra_values(folder_id INTEGER NOT NULL,name TEXT NOT NULL,
                value_text TEXT,value_integer INTEGER,PRIMARY KEY(folder_id,name));
            INSERT INTO folder_extra_values(folder_id,name,value_integer)
                VALUES(1,'imapUidValidity',217),(2,'imapUidValidity',71),(1,'other',58)");
        let mut app = App::open(&f.path());
        if field != Date { app.set_inbox_sort(app.inbox_sort().choose(field)).unwrap(); }
        app.select_message(10);
        assert_eq!(app.body_text(), "Fixture body.");
        // A write in another folder is not a change to this mailbox generation.
        f.exec(c"UPDATE folder_extra_values SET value_integer=72 WHERE folder_id=2");
        app.reload_local_account(true).unwrap();
        assert_eq!(app.message_id, Some(10));
        assert_eq!(app.body_text(), "Fixture body.");
        let request = app.begin_reader(10).unwrap();
        let late = || ReaderDocument::from_plain("Old mailbox generation");
        let old_file = app.source_file.clone();
        f.exec(c"UPDATE folder_extra_values SET value_integer=4294967295
            WHERE folder_id=1 AND name='imapUidValidity'");
        assert!(app.finish_reader(ReadResult { request, source: old_file.clone(), scene: Ok(late()), forward: None, recipients: None, reply: None }));
        assert!(app.body_text().is_empty());
        app.reload_local_account(true).unwrap();
        assert_eq!(app.messages[0].0, 10); // The SQLite row, server UID, header and payload still exist.
        assert!(app.message_id.is_none() && app.reader_header_key().is_none());
        assert!(!app.finish_reader(ReadResult { request, source: old_file, scene: Ok(late()), forward: None, recipients: None, reply: None }));
        assert!(!app.store.as_ref().unwrap().has_flag_visits());
        // An explicit activation may open the current message at the recycled identity.
        app.select_message(10);
        assert_eq!(app.body_text(), "Fixture body.");
    }
}

#[test]
fn first_visible_page_restores_the_exact_start_folder_after_an_empty_launch() {
    use crate::startup_folder::RestoreOutcome::FolderNotFound;
    let f=Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only INTEGER DEFAULT 0;
        INSERT INTO messages(id,folder_id,subject,empty,deleted) VALUES(42,2,'Saved folder message',0,0)");
    let mut setup=App::open(&f.path());
    let mut token=String::new();
    setup.set_startup_folder_with(Some(2),|_,v| { token=v.unwrap().to_owned(); Ok(()) }).unwrap();

    f.exec(c"UPDATE folders SET visible=0");
    let empty=|| {
        let mut app=App::open(&f.path());
        assert!(app.store.is_some() && app.folder_id.is_none());
        assert_eq!(app.restore_startup_folder(Some(&token)).unwrap(),FolderNotFound);
        app
    };
    let mut recovered=empty();
    let mut reused=empty();
    let mut already_reading=empty();

    // A previous empty refresh must not consume the saved choice.
    recovered.reload();
    assert!(recovered.folder_id.is_none());
    f.exec(c"UPDATE folders SET visible=1 WHERE id=1");
    already_reading.reload();
    already_reading.select_message(10);
    f.exec(c"UPDATE folders SET visible=1 WHERE id=2");
    assert_eq!(recovered.reload_local_account(true).unwrap(),FeedChange::OtherFolder);
    assert_eq!((recovered.folders[0].id,recovered.folder_id,recovered.startup_folder_id()),(1,Some(2),Some(2)));
    assert_eq!(recovered.messages[0].1,"Saved folder message");
    already_reading.reload();
    assert_eq!((already_reading.folder_id,already_reading.message_id),(Some(1),Some(10)));
    assert_eq!(already_reading.body_text(),"Fixture body.");

    f.exec(c"UPDATE folders SET server_id='Different remote' WHERE id=2");
    reused.reload();
    assert_eq!(reused.folder_id,Some(1));
    assert!(reused.startup_folder_unavailable());
}

#[test]
fn compact_recipients_follow_the_accepted_body_and_complete_original_roles() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET header=CAST(
        'To: One <one@example.invalid>, One <one@example.invalid>'||char(13,10)||
        'Cc: Two <two@example.invalid>, ME <three@example.invalid>'||char(13,10)||
        'Bcc: four@example.invalid, five@example.invalid'||char(13,10) AS BLOB)");
    let mut app = App::open(&f.path());
    app.select_message(10);
    let summary = app.compact_reader_recipients().unwrap();
    assert_eq!(summary.total(), 6);
    assert_eq!(summary.names(true, "me").collect::<Vec<_>>(), ["One", "One", "Two", "three@example.invalid", "four@example.invalid"]);
    assert_eq!(summary.names(false, "me").collect::<Vec<_>>(), ["one@example.invalid", "one@example.invalid", "two@example.invalid", "three@example.invalid", "four@example.invalid"]);
    let old = app.reader_header_key().unwrap();
    let next = app.begin_reader(10).unwrap();
    assert!(app.compact_reader_recipients().is_none());
    assert!(!app.finish_reader(ReadResult { request: old, source: None, scene: Err("late".into()), reply: None, forward: None, recipients: None }));
    assert!(app.finish_reader(ReadResult { request: next, source: None, scene: Err("unavailable".into()), reply: None, forward: None, recipients: None }));
    assert!(app.compact_reader_recipients().is_none());

    f.exec(c"UPDATE message_parts SET header=CAST('To: valid@example.invalid'||char(13,10)||'Bcc: incomplete <'||char(13,10) AS BLOB)");
    app.reload();
    app.select_message(10);
    assert_eq!(app.body_text(), "Fixture body.");
    assert!(app.compact_reader_recipients().is_none());

    f.exec(c"UPDATE message_parts SET header=NULL;
        ALTER TABLE messages ADD COLUMN to_list TEXT;
        UPDATE messages SET to_list='packed@example.invalid' WHERE id=10");
    app.reload();
    app.select_message(10);
    assert!(app.compact_reader_recipients().is_none());
    // An unrelated oversized Content-ID doesn't invalidate real recipient columns.
    f.exec(c"ALTER TABLE messages ADD COLUMN cc_list TEXT; ALTER TABLE messages ADD COLUMN bcc_list TEXT;
        UPDATE message_parts SET content_id=hex(zeroblob(513)) WHERE id=20");
    app.reload();
    app.select_message(10);
    assert_eq!(app.compact_reader_recipients().unwrap().names(false, "me").collect::<Vec<_>>(), ["packed@example.invalid"]);

    f.exec(c"UPDATE messages SET bcc_list=CAST('unverified@example.invalid' AS BLOB) WHERE id=10");
    app.reload();
    app.select_message(10);
    assert!(app.compact_reader_recipients().is_none());

    f.exec(c"ALTER TABLE messages RENAME COLUMN bcc_list TO old_bcc;
        ALTER TABLE messages ADD COLUMN bcc_list TEXT GENERATED ALWAYS AS ('derived@example.invalid') VIRTUAL");
    app.reload();
    app.select_message(10);
    assert_eq!(app.body_text(), "Fixture body.");
    assert!(app.compact_reader_recipients().is_none());

    f.exec(c"ALTER TABLE messages RENAME TO physical_messages;
        CREATE VIEW messages AS SELECT id,folder_id,subject,deleted,empty,date,message_part_id,encryption_type,
            to_list,cc_list,'fabricated@example.invalid' AS bcc_list FROM physical_messages");
    app.reload();
    app.select_message(10);
    assert_eq!(app.body_text(), "Fixture body.");
    assert!(app.compact_reader_recipients().is_none());
}
