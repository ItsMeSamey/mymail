use crate::{reader_load::ReadResult, tests::Fixture, App, ReaderDocument};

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
    assert!(!app.finish_reader(ReadResult { reply: None, request: old, scene: Ok(ReaderDocument::from_plain("old"))}));
    assert!(app.finish_reader(ReadResult { reply: None, request: fresh, scene: Ok(ReaderDocument::from_plain("new"))}));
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
    assert!(!app.finish_reader(ReadResult { reply: None, request: old,scene:Ok(ReaderDocument::from_plain("stale"))}));
    app.select_message(10);
    assert_eq!(app.body_text(),"Changed body");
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
    assert!(!app.finish_reader(ReadResult { reply: None, request: first, scene: Ok(ReaderDocument::from_plain("late")) }));
    assert!(app.finish_reader(ReadResult { reply: None, request: second, scene: Ok(ReaderDocument::from_plain("current")) }));
    assert_eq!(app.reader_header_key(), Some(second));
    let details = app.reader_details(second).unwrap();
    assert_eq!(details.groups[0][0].address, "next@example.test");
    assert!(details.groups[3].is_empty());
    app.reload();
    assert!(app.reader_details(second).is_err());
    assert!(app.reader_header_key().is_none(), "old body must not expose new details");
    let refreshed = app.begin_reader(second.id).unwrap();
    assert!(app.reader_header_key().is_none());
    assert!(app.finish_reader(ReadResult { reply: None, request: refreshed, scene: Ok(ReaderDocument::from_plain("refreshed")) }));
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
        assert!(app.finish_reader(ReadResult { request, scene: Ok(body), reply: None }));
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
        assert!(app.finish_reader(ReadResult { request: third, scene: Ok(ReaderDocument::from_plain("text only")), reply: None }));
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
