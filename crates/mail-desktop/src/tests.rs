// Downgrade a freshly created test cache before replaying historical schema
// fixtures. Keep each caller's original transaction and failure boundaries.
macro_rules! pre_forward_maildir {
    ($begin:literal, $tail:literal) => {
        std::ffi::CStr::from_bytes_with_nul(concat!(
            $begin,
            " ALTER TABLE maildir_reply DROP COLUMN recipient_count;",
            " DROP TRIGGER maildir_forward_parent_delete;",
            " DROP TRIGGER maildir_forward_parent_insert;",
            " DROP TRIGGER maildir_forward_parent_update;",
            " DROP TRIGGER maildir_forward_registration_delete;",
            " DROP TRIGGER maildir_forward_registration_insert;",
            " DROP TRIGGER maildir_forward_registration_update;",
            " DROP TRIGGER maildir_forward_revoke;",
            " ALTER TABLE maildir_bodies DROP COLUMN forward_headers; ",
            $tail, "\0",
        ).as_bytes()).expect("literal Maildir fixture SQL")
    };
}
pub(crate) use pre_forward_maildir;

use super::App;
use std::{
    ffi::{c_char, c_int, c_void, CString},
    fs,
    path::PathBuf,
    ptr,
    sync::atomic::{AtomicU64, Ordering},
};

pub(crate) struct Fixture(PathBuf);

pub(crate) const LINKED_MAILDIR_MESSAGE: &[u8] = concat!(
    "From: Buoy Tender <buoy@fixture.invalid>\r\n",
    "To: Desk <desk@fixture.invalid>\r\n",
    "Date: Tue, 8 Dec 2026 07:00:00 +0000\r\n",
    "Message-ID: <buoy-survey@fixture.invalid>\r\n",
    "Subject: Tide table for Thursday\r\n",
    "MIME-Version: 1.0\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n",
    "<p>Verify the blue marker. <a href=\"https://buoy.fixture.invalid/survey\">Tide schedule</a>.</p>\r\n",
).as_bytes();

impl Fixture {
    pub(crate) fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        loop {
            let name = format!("email-state-test-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed));
            let dir = std::env::temp_dir().join(name);
            match fs::create_dir(&dir) {
                Ok(()) => return Self(dir),
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("create temporary mail fixture: {e}"),
            }
        }
    }

    pub(crate) fn path(&self) -> PathBuf { self.0.join("mail.db") }

    pub(crate) fn selected_body_states(&self) -> App {
        self.populate();
        self.exec(c"INSERT INTO message_parts VALUES(21,21,-1,'text/plain',NULL,'8bit','utf-8',1,X'',0,
            CAST('From: Tender <tender@example.invalid>' || char(13,10) AS BLOB),NULL),
            (22,22,-1,'text/html',NULL,'8bit','utf-8',1,CAST('<html><body></body></html>' AS BLOB),0,NULL,NULL);
            INSERT INTO messages VALUES(12,1,'Empty plain',0,0,1699999999,21,NULL),
                (13,1,'Unreadable HTML',0,0,1699999998,22,NULL);");
        App::open(&self.path())
    }

    pub(crate) fn older_inbox(&self) -> App {
        self.populate();
        self.exec(c"INSERT INTO messages VALUES(12,1,'Other older row',0,0,1000,NULL,NULL);
            WITH RECURSIVE n(x) AS (VALUES(100) UNION ALL SELECT x+1 FROM n WHERE x<599)
            INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            SELECT x,1,'Newer row',0,0,1800000000 FROM n;");
        let mut app = App::open(&self.path());
        app.turn_page(true);
        assert_eq!(app.messages.iter().map(|r| r.0).collect::<Vec<_>>(), [10, 12]);
        app
    }

    pub(crate) fn populate_inline_png(&self) {
        self.populate();
        self.exec(c"UPDATE message_parts SET mime_type='multipart/related', data=NULL, data_location=0 WHERE id=20;
            INSERT INTO message_parts VALUES
            (21,20,20,'text/html',NULL,'8bit','utf-8',1,CAST('<p>Notice</p><img src=cid:badge@example.invalid alt=Badge><img src=cid:badge@example.invalid alt=Repeat>' AS BLOB),0,NULL,NULL),
            (22,20,20,'image/png',NULL,'base64',NULL,1,CAST('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOQD9zzHwAD6wIsXbn0GAAAAABJRU5ErkJggg==' AS BLOB),1,NULL,'<badge@example.invalid>');");
    }

    pub(crate) fn populate(&self) {
        self.exec(c"CREATE TABLE folders(id INTEGER PRIMARY KEY,name,server_id,visible,type);
            CREATE TABLE messages(id INTEGER PRIMARY KEY,folder_id,subject,deleted,empty,date,message_part_id,encryption_type);
            CREATE TABLE message_parts(id INTEGER PRIMARY KEY,root,parent,mime_type,display_name,encoding,charset,data_location,data,seq,header TEXT,content_id TEXT);
            INSERT INTO folders VALUES(1,'Inbox','INBOX',1,'inbox'),(2,'Archive','Archive',1,'regular');
            INSERT INTO messages VALUES(10,1,'Fixture subject',0,0,1700000000,20,NULL),
                (11,1,'Deleted fixture',1,0,1700000001,NULL,NULL);
            INSERT INTO message_parts VALUES(20,20,-1,'text/plain',NULL,'8bit','utf-8',1,CAST('Fixture body.' AS BLOB),0,NULL,NULL);");
    }

    pub(crate) fn exec(&self, sql: &std::ffi::CStr) {
        #[cfg_attr(target_os = "windows", link(name = "winsqlite3", kind = "raw-dylib"))]
        unsafe extern "C" {
            fn sqlite3_open(name: *const c_char, db: *mut *mut c_void) -> c_int;
            fn sqlite3_exec(db: *mut c_void, sql: *const c_char,
                callback: Option<unsafe extern "C" fn(*mut c_void, c_int, *mut *mut c_char, *mut *mut c_char) -> c_int>,
                arg: *mut c_void, err: *mut *mut c_char) -> c_int;
            fn sqlite3_close(db: *mut c_void) -> c_int;
        }
        let path = CString::new(self.path().to_str().unwrap()).unwrap();
        let mut db = ptr::null_mut();
        // SQLite borrows these NUL-terminated buffers for the synchronous call only.
        unsafe {
            assert_eq!(sqlite3_open(path.as_ptr(), &mut db), 0);
            let result = sqlite3_exec(db, sql.as_ptr(), None, ptr::null_mut(), ptr::null_mut());
            assert_eq!(sqlite3_close(db), 0);
            assert_eq!(result, 0);
        }
    }
}

impl Drop for Fixture {
    fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
}

#[test]
fn reopening_the_current_folder_commits_newest_only_after_a_successful_read() {
    let fixture = Fixture::new();
    let mut app = fixture.older_inbox();
    app.select_message(10);
    let old = app.reader_header_key().unwrap();
    assert!(app.select_folder(1));
    assert_eq!(app.messages.len(), 500);
    assert!(!app.has_newer() && app.has_older());
    assert!(app.reader_header_key().is_none() && app.reply.is_none() && app.body_text().is_empty());
    app.turn_page(true);
    app.select_message(10);
    let active = app.reader_header_key().unwrap();
    assert!(!app.finish_reader(crate::reader_load::ReadResult { source: None, request: old, scene: Err("late".into()), forward: None, recipients: None, reply: None }));
    fixture.exec(c"DROP TABLE messages");
    assert!(!app.select_folder(1));
    assert_eq!(app.reader_header_key(), Some(active));
    assert_eq!(app.messages.len(), 2);
    assert!(app.has_newer() && app.body_text().contains("Fixture body."));
}

#[test]
fn missing_profile_reports_status_without_creating_a_database() {
    let fixture = Fixture::new();
    let app = App::open(&fixture.path());
    assert!(app.profile_missing);
    assert!(app.folders.is_empty() && app.messages.is_empty());
    assert_eq!(app.status.text(&["fr"]), "No account database found.");
    assert!(matches!(app.status, crate::AppStatus::Notice(_)));
    assert!(!fixture.path().exists());
}

#[test]
fn malformed_profile_reports_status_and_preserves_bytes() {
    let fixture = Fixture::new();
    fs::write(fixture.path(), b"invalid mail database").unwrap();
    let app = App::open(&fixture.path());
    assert!(!app.profile_missing);
    assert!(app.folders.is_empty() && app.messages.is_empty());
    assert!(matches!(&app.status, crate::AppStatus::Notice(text) if !text.is_empty()));
    assert_eq!(fs::read(fixture.path()).unwrap(), b"invalid mail database");
}

#[test]
fn reload_recognizes_an_existing_account_without_visible_folders() {
    let fixture = Fixture::new();
    let mut app = App::open(&fixture.path());
    fixture.populate();
    fixture.exec(c"UPDATE folders SET visible=0");
    app.reload();
    assert!(!app.profile_missing);
    assert!(app.folders.is_empty());
    assert_eq!(app.status, crate::AppStatus::EmptyFolders);
}

#[test]
fn switching_folders_clears_an_open_reader() {
    let fixture = Fixture::new();
    fixture.populate();
    let mut app = App::open(&fixture.path());
    assert_eq!(app.folders.iter().map(|r| (r.id,r.name.as_str())).collect::<Vec<_>>(), [(1,"Inbox"), (2,"Archive")]);
    app.select_folder(1);
    assert_eq!(app.messages.len(),1);
    assert_eq!((app.messages[0].0,app.messages[0].1.as_str()), (10,"Fixture subject"));
    app.select_message(10);
    assert!(app.body_text().contains("Fixture body."));
    app.select_folder(2);
    assert!(app.messages.is_empty());
    assert!(!app.body_text().contains("Fixture body."));
}


#[test]
fn multipart_mixed_reads_html_alternative_and_not_enclosed_files() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE messages SET message_part_id=100 WHERE id=10;
        INSERT INTO message_parts VALUES
        (100,100,-1,'multipart/mixed',NULL,NULL,NULL,0,NULL,0,NULL,NULL),
        (101,100,100,'multipart/alternative',NULL,NULL,NULL,0,NULL,1,NULL,NULL),
        (102,100,101,'text/plain',NULL,'8bit',NULL,1,CAST('Chosen plain body.' AS BLOB),2,CAST('Content-Type: text/plain;
            charset=\"UTF-8\"' AS BLOB),NULL),
        (103,100,101,'text/html',NULL,'8bit',NULL,1,CAST('<p>other format</p>' AS BLOB),3,NULL,NULL),
        (104,100,100,'text/plain',NULL,'8bit',NULL,1,CAST('file payload' AS BLOB),4,NULL,NULL);");
    let s = super::store::Store::open(&f.path()).unwrap();
    assert_eq!(s.reader_text(1,10).unwrap(),"other format");
    // Multipart attachments don't always have display_name populated.
    f.exec(c"UPDATE message_parts SET header=CAST('Content-Disposition:
        attachment' AS BLOB) WHERE id=101;");
    assert!(s.reader_text(1,10).is_err());
}

#[test]
fn stored_charset_is_respected_and_unnamed_attachments_are_not_opened_as_mail() {
    let f = Fixture::new();
    f.populate();
    let s = super::store::Store::open(&f.path()).unwrap();
    f.exec(c"UPDATE message_parts SET charset=NULL,data=x'61006200',
        header=CAST('cOnTeNt-tYpE: text/plain;
            charset=UTF-16LE' AS BLOB);");
    assert_eq!(s.reader_text(1,10).unwrap(),"ab");
    f.exec(c"UPDATE message_parts SET data=CAST('file payload' AS BLOB),
        header=CAST('Content-Disposition: attachment' AS BLOB);");
    assert!(s.reader_text(1,10).is_err());
    f.exec(c"UPDATE message_parts SET header=NULL,data=x'EFBBBF41';");
    assert_eq!(s.reader_text(1,10).unwrap(),"A");
}

#[test]
fn selected_utf16_message_bodies_default_to_big_endian_only_without_a_bom() {
    let f = Fixture::new();
    f.populate();
    for (sql, expected) in [
        (c"UPDATE message_parts SET charset='UtF-16', data=x'0041d83ddc8c65e5' WHERE id=20", "A💌日"),
        // Same selection after reopening the profile. The stored MIME header, not
        // just the optional charset column, can declare a base64 HTML body.
        (c"UPDATE message_parts SET mime_type='text/html', encoding='base64', charset=NULL,
            header=CAST('Content-Type: text/html; charset=UTF-16' AS BLOB),
            data=CAST('ADwAYgA+AEHYPdyMZeUAPAAvAGIAPg==' AS BLOB) WHERE id=20", "A💌日"),
        (c"UPDATE message_parts SET data=CAST('//48AGIAPgBBAD3YjNzlZTwALwBiAD4A' AS BLOB) WHERE id=20", "A💌日"),
        (c"UPDATE message_parts SET mime_type='text/plain', header=NULL, charset='UTF-16',
            data=CAST('AEHA' AS BLOB) WHERE id=20", "A�"),
    ] {
        f.exec(sql);
        let mut app = App::open(&f.path());
        app.select_message(10);
        assert_eq!(app.message_id, Some(10));
        assert_eq!(app.body_text(), expected);
    }
}

#[test]
fn selected_plain_and_html_parts_keep_the_declared_mail_character_set() {
    let f = Fixture::new();
    f.populate();
    for (sql, expected) in [
        (c"UPDATE message_parts SET charset='ISO-8859-1', encoding='quoted-printable',
            data=CAST('Caf=E9=80' AS BLOB) WHERE id=20", "Café\u{80}"),
        (c"UPDATE message_parts SET charset='iSo-8859-9', data=CAST('=DD=FE=91' AS BLOB) WHERE id=20", "İş\u{91}"),
        (c"UPDATE message_parts SET charset='WINDOWS-1252', data=CAST('Cost =80' AS BLOB) WHERE id=20", "Cost €"),
        (c"UPDATE message_parts SET mime_type='text/html', charset='KoI8-U',
            data=CAST('<p><b>=AE=BE</b></p>' AS BLOB) WHERE id=20", "╝╬"),
    ] {
        f.exec(sql);
        let mut app = App::open(&f.path());
        app.select_message(10);
        assert_eq!(app.message_id, Some(10));
        assert_eq!(app.body_text(), expected);
    }
}

#[test]
fn selected_html_can_read_a_transfer_decoded_charset_hint_but_the_mime_header_wins() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='text/html', encoding='quoted-printable', charset=NULL,
        data=CAST('<meta http-equiv=3DContent-Type content=3D\"text/html; charset=3Dwindows-1251\"><p>=CF=E8=F1=FC=EC=EE</p>' AS BLOB)
        WHERE id=20");
    let read = || {
        let mut app = App::open(&f.path());
        app.select_message(10);
        assert_eq!(app.message_id, Some(10));
        app.body_text().to_owned()
    };
    assert_eq!(read(), "Письмо");
    f.exec(c"UPDATE message_parts SET header=CAST('Content-Type: text/html; charset=iso-8859-1' AS BLOB)
        WHERE id=20");
    assert_eq!(read(), "Ïèñüìî");
}

#[test]
fn stale_folder_move_delete_and_damaged_root_never_show_previous_text() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE messages SET id=4294967308, subject='O''Brien — ✓' WHERE id=10;");
    let s = super::store::Store::open(&f.path()).unwrap();
    const ID:i64 = 4_294_967_308;
    assert_eq!(s.messages(1).unwrap(),[(ID, "O'Brien — ✓".into())]);
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=4294967308;");
    assert!(s.reader_text(1,ID).is_err());
    assert_eq!(s.reader_text(2,ID).unwrap(), "Fixture body.");
    f.exec(c"UPDATE messages SET deleted=1;");
    assert!(s.reader_text(2,ID).is_err());
    f.exec(c"UPDATE messages SET deleted=0; UPDATE message_parts SET root=999;");
    assert!(s.reader_text(2,ID).is_err());
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2;");
    assert!(s.messages(2).unwrap().is_empty());
}

#[test]
fn html_renders_as_document_while_large_encrypted_and_noncached_bodies_fall_back() {
    let f = Fixture::new();
    f.populate();
    let s = super::store::Store::open(&f.path()).unwrap();
    f.exec(c"UPDATE message_parts SET mime_type='text/html',data=CAST('<p>Do not show markup.</p>' AS BLOB);");
    assert_eq!(s.reader_text(1,10).unwrap(),"Do not show markup.");
    f.exec(c"UPDATE message_parts SET mime_type='text/plain',data=zeroblob(1048577);");
    assert!(s.reader_text(1,10).is_err());
    f.exec(c"UPDATE message_parts SET data=CAST('text' AS BLOB),data_location=2;");
    assert!(s.reader_text(1,10).is_err());
    f.exec(c"UPDATE message_parts SET data_location=1; UPDATE messages SET encryption_type='pgp';");
    assert!(s.reader_text(1,10).is_err());
}

#[test]
fn unreadable_row_label_does_not_hide_a_folder_or_other_messages() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE folders SET name=' ',server_id='' WHERE id=2;
        INSERT INTO folders VALUES(3,'Hidden','Hidden',0,'regular');
        INSERT INTO messages VALUES(21,1,CAST(x'CEA9FF' AS TEXT),0,0,1700000003,NULL,NULL),
            (22,1,'  ',0,0,1700000002,NULL,NULL),
            (23,1,'Folded' || char(13,10,9) || 'subject',0,0,1700000004,NULL,NULL);");
    let s = super::store::Store::open(&f.path()).unwrap();
    assert_eq!(s.folders().unwrap(),[(1,"Inbox".into()),(2,"Unnamed folder".into())]);
    assert_eq!(s.messages(1).unwrap(),[(23,"Folded\r\n\tsubject".into()),(21,"Ω�".into()),
        (22,"  ".into()),(10,"Fixture subject".into())]);
}

#[test]
fn missing_and_literal_subjects_remain_distinct_across_reader_reload_and_reply() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE messages SET subject=NULL WHERE id=10;
        UPDATE message_parts SET header=CAST('From: Sender <sender@example.invalid>' || char(13,10) AS BLOB);");
    let mut app = App::open(&f.path());
    assert_eq!(app.messages[0].1, "");
    app.select_message(10);
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().subject, "Re: ");
    assert_eq!(draft.fields().to, "sender@example.invalid");
    assert_eq!(app.body_text(), "Fixture body.");

    f.exec(c"UPDATE messages SET subject='(No subject)' WHERE id=10;");
    app.reload();
    assert_eq!(app.messages[0].1, "(No subject)");
    assert!(app.body_text().is_empty());
    app.select_message(10);
    let draft = app.reply_draft(app.drawn_reply().unwrap()).unwrap();
    assert_eq!(draft.fields().subject, "Re: (No subject)");
    assert_eq!(draft.fields().to, "sender@example.invalid");

    f.exec(c"UPDATE messages SET subject='A B' WHERE id=10;");
    app.reload();
    app.select_message(10);
    let offer = app.reply_offer(app.reader_header_key().unwrap()).unwrap();
    assert_eq!(app.messages[0].display_subject("missing"), "A B");
    f.exec(c"UPDATE messages SET subject='A'||char(13,10,9)||'B' WHERE id=10;");
    assert!(app.reply_draft(&offer).is_none());
    app.reload();
    assert_eq!(app.messages[0].display_subject("missing"), "A B");
    assert!(app.body_text().is_empty());
    app.select_message(10);
    assert_eq!(app.body_text(), "Fixture body.");
    assert!(app.drawn_reply().is_none());
}

#[test]
fn role_beats_english_folder_label_and_unicode_titles_stay_on_one_line() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE folders SET name='Posteingang' WHERE id=1;
        UPDATE folders SET name='Inbox',server_id='Other' WHERE id=2;
        INSERT INTO folders VALUES (3,char(9,160),'Actual name',1,'regular'),
            (4,'One' || char(8232) || 'line','Line',1,'regular');");
    let app = App::open(&f.path());
    assert_eq!(app.folder_id,Some(1));
    assert!(app.folders.iter().any(|r| r.id == 3 && r.name == "Actual name"));
    assert!(app.folders.iter().any(|r| r.id == 4 && r.name == "One line"));
}

#[test]
fn startup_and_reload_prioritize_inbox_with_incomplete_folder_metadata() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE folders SET name='Posteingang',server_id='iNbOx',type=NULL WHERE id=1;
        UPDATE folders SET server_id=NULL WHERE id=2;
        INSERT INTO folders VALUES(3,'Boîte de réception',NULL,0,'INBOX');
        WITH RECURSIVE x(n) AS (VALUES(4) UNION ALL SELECT n+1 FROM x WHERE n<2051)
        INSERT INTO folders SELECT n,'Folder','Folder ' || n,1,'regular' FROM x;");
    let mut app = App::open(&f.path());
    assert!(app.folder_limit);
    assert_eq!(app.status, crate::AppStatus::Notice("Showing the first 2,048 folders.".into()));
    assert_eq!(app.folders.len(), 2048);
    assert_eq!(app.folder_id, Some(1));
    assert_eq!(app.messages[0].0, 10);
    assert_eq!(app.folders[..3].iter().map(|r| (r.id,r.name.as_str())).collect::<Vec<_>>(), [(1,"Posteingang"), (2,"Archive"), (4,"Folder")]);

    app.select_folder(2);
    f.exec(c"UPDATE folders SET visible=1 WHERE id=3;");
    app.reload();
    assert_eq!(app.folder_id, Some(2));
    f.exec(c"UPDATE folders SET visible=0 WHERE id=2;");
    app.reload();
    assert_eq!(app.folder_id, Some(3));
    assert_eq!(app.folders[1].id, 1);
}

#[test]
fn pages_tie_break_and_reach_null_dates_after_cursor_message_moves_or_disappears() {
    use super::store::PageRequest::*;
    let f = Fixture::new();
    f.populate();
    f.exec(c"DELETE FROM messages;
        WITH RECURSIVE x(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM x WHERE n<1002)
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        SELECT n,1,'Mail',0,0,CASE WHEN n<=2 THEN NULL ELSE 99 END FROM x;");
    let store = super::store::Store::open(&f.path()).unwrap();
    let first = store.message_page(1,Newest).unwrap();
    assert_eq!((first.rows.len(),first.rows[0].0,first.rows[499].0),(500,1002,503));
    assert!(first.newer.is_none());
    f.exec(c"UPDATE messages SET folder_id=2 WHERE id=503; UPDATE messages SET deleted=1 WHERE id=500;");
    let middle = store.message_page(1,Older(first.older.unwrap())).unwrap();
    assert_eq!((middle.rows.len(),middle.rows[0].0,middle.rows[499].0),(500,502,2));
    assert!(middle.rows.iter().all(|r| r.0!=500));
    let end = store.message_page(1,Older(middle.older.unwrap())).unwrap();
    assert_eq!(end.rows.len(),1);
    assert_eq!((end.rows[0].0,end.rows[0].1.as_str()),(1,"Mail"));
    assert!(end.older.is_none());
    let prior = store.message_page(1,Newer(end.newer.unwrap())).unwrap();
    assert_eq!(prior.rows,middle.rows);
    let newest = store.message_page(1,Newer(prior.newer.unwrap())).unwrap();
    assert_eq!((newest.rows.len(),newest.rows[0].0,newest.rows.last().unwrap().0),(499,1002,504));
    assert!(newest.newer.is_none());
}

#[test]
fn folder_cap_is_reported_only_when_an_extra_visible_row_exists() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"WITH RECURSIVE x(n) AS (VALUES(3) UNION ALL SELECT n+1 FROM x WHERE n<2049)
        INSERT INTO folders SELECT n,'Folder',NULL,CASE WHEN n=2049 THEN 0 ELSE 1 END,'regular' FROM x;");
    let store = super::store::Store::open(&f.path()).unwrap();
    assert!(!store.folder_list().unwrap().1);
    f.exec(c"UPDATE folders SET visible=1 WHERE id=2049;");
    let (folders,more)=store.folder_list().unwrap();
    assert!(more);
    assert_eq!(folders.len(),2048);
}

#[test]
fn feed_only_reports_metadata_actually_recorded_by_each_store() {
    let f = Fixture::new();
    f.populate();
    let basic=super::store::Store::open(&f.path()).unwrap();
    let page=basic.message_page(1,super::store::PageRequest::Newest).unwrap();
    let meta=&page.rows[0].2;
    assert!(meta.sender.is_empty() && meta.preview.is_empty());
    assert_eq!((meta.read,meta.starred,meta.timestamp_ms),(None,None,Some(1700000000)));
    drop(basic);
    f.exec(c"ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN preview TEXT; ALTER TABLE messages ADD COLUMN preview_type TEXT;
        ALTER TABLE messages ADD COLUMN read INTEGER; ALTER TABLE messages ADD COLUMN flagged INTEGER;
        UPDATE messages SET date=1700000000123,sender_list='sender@example.invalid;' || char(1) || 'Sender Name',
          preview='Stored preview',preview_type='text',read=0,flagged=1 WHERE id=10;");
    let s=super::store::Store::open(&f.path()).unwrap();
    let page=s.message_page(1,super::store::PageRequest::Newest).unwrap();
    let r=&page.rows[0].2;
    assert_eq!((&*r.sender,&*r.address,&*r.preview),("Sender Name","sender@example.invalid","Stored preview"));
    assert_eq!((r.timestamp_ms,r.read,r.starred),(Some(1700000000123),Some(false),Some(true)));
    f.exec(c"UPDATE messages SET preview_type='encrypted',date=NULL,read=NULL;");
    let page=s.message_page(1,super::store::PageRequest::Newest).unwrap();
    assert!(page.rows[0].2.preview.is_empty());
    assert_eq!((page.rows[0].2.timestamp_ms,page.rows[0].2.read),(None,None));
}

#[test]
fn unicode_sqlite_text_converts_to_utf8_without_transcoding_raw_mime_bytes() {
    let f = Fixture::new();
    f.exec(c"PRAGMA encoding='UTF-16le'; CREATE TABLE encoding_marker(n);");
    f.populate();
    f.exec(c"UPDATE folders SET name='郵件' WHERE id=1;
        UPDATE messages SET subject='新しい便り' WHERE id=10;
        UPDATE message_parts SET data=x'E4BDA0E5A5BD',charset='UTF-8' WHERE id=20;");
    let s = super::store::Store::open(&f.path()).unwrap();
    assert_eq!(s.folders().unwrap()[0].1,"郵件");
    assert_eq!(s.messages(1).unwrap()[0].1,"新しい便り");
    assert_eq!(s.reader_text(1,10).unwrap(),"你好");
}
