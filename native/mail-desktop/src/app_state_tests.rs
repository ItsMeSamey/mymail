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
    assert!(!app.finish_reader(ReadResult {request: old, scene: Ok(ReaderDocument::from_plain("old"))}));
    assert!(app.finish_reader(ReadResult {request: fresh, scene: Ok(ReaderDocument::from_plain("new"))}));
    assert_eq!(app.body_text(),"new");
}
