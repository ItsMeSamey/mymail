use crate::{reader_load::ReadResult, tests::Fixture, App, FeedChange, ReaderDocument};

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
    assert!(!app.finish_reader(ReadResult { source: None, request: old, scene: Err("late".into()), reply: None }));
    let current = app.begin_reader(10).unwrap();
    f.exec(c"UPDATE message_parts SET data=CAST('Changed meanwhile' AS BLOB) WHERE id=20");
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request: current, scene: Ok(ReaderDocument::from_plain("Changed meanwhile")), reply: None }));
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
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), request: pending, reply: None, scene: Ok(ReaderDocument::from_plain("stale")) }));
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
    app.turn_page(true);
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
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: old, scene: Ok(ReaderDocument::from_plain("old"))}));
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: fresh, scene: Ok(ReaderDocument::from_plain("new"))}));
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
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: old,scene:Ok(ReaderDocument::from_plain("stale"))}));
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
    assert!(!inbox.finish_reader(ReadResult { source: inbox.source_file.clone(), request: pending, scene: Ok(ReaderDocument::from_plain("stale")), reply: None }));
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
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: first, scene: Ok(ReaderDocument::from_plain("late")) }));
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: second, scene: Ok(ReaderDocument::from_plain("current")) }));
    assert_eq!(app.reader_header_key(), Some(second));
    let details = app.reader_details(second).unwrap();
    assert_eq!(details.groups[0][0].address, "next@example.test");
    assert!(details.groups[3].is_empty());
    app.reload();
    assert!(app.reader_details(second).is_err());
    assert!(app.reader_header_key().is_none(), "old body must not expose new details");
    let refreshed = app.begin_reader(second.id).unwrap();
    assert!(app.reader_header_key().is_none());
    assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), reply: None, request: refreshed, scene: Ok(ReaderDocument::from_plain("refreshed")) }));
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
        assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request, scene: Ok(body), reply: None }));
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
        assert!(app.finish_reader(ReadResult { source: app.source_file.clone(), request: third, scene: Ok(ReaderDocument::from_plain("text only")), reply: None }));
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
    assert!(!app.finish_reader(ReadResult { source: app.source_file.clone(), request: old, scene: Err("stale".into()), reply: None }));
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
