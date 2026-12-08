use super::Store;
use crate::{tests::Fixture, App};
use mail_backend::folder_roles::Role;
use smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph as Glyph;

#[test]
fn stored_roles_select_glyphs_independently_of_labels_and_folder_ids() {
    let f = Fixture::new();
    f.exec(c"PRAGMA encoding='UTF-16le'; CREATE TABLE marker(id)");
    f.populate();
    f.exec(c"UPDATE folders SET name='Réception' WHERE id=1;
        UPDATE folders SET name='Sent' WHERE id=2;
        INSERT INTO folders VALUES (3,'Sent','INBOX',1,'tRaSh'),(4,'送信',NULL,1,'SENT'),
            (5,'Archivio',NULL,1,'archive'),(6,'作成中',NULL,1,'drafts'),(7,'Salida',NULL,1,'outbox'),
            (8,'Courrier indésirable',NULL,1,'spam'),(9,NULL,'Deleted Items',1,NULL),
            (10,'Starred',NULL,1,X'726567756c6172'),(11,'Draft',NULL,1,'unknown'),
            (12,'Boîte','inBoX',1,NULL),(13,'Trash','INBOX',1,'regular');");
    let mut app = App::open(&f.path());
    for (id, name, role, glyph) in [
        (1,"Réception",Some(Role::Inbox),Glyph::Inbox), (2,"Sent",Some(Role::Regular),Glyph::Folder),
        (3,"Sent",Some(Role::Trash),Glyph::Trash), (4,"送信",Some(Role::Sent),Glyph::Sent),
        (5,"Archivio",Some(Role::Archive),Glyph::Archive), (6,"作成中",Some(Role::Drafts),Glyph::Drafts),
        (7,"Salida",Some(Role::Outbox),Glyph::Outbox), (8,"Courrier indésirable",Some(Role::Spam),Glyph::Spam),
        (9,"Deleted Items",None,Glyph::Trash), (10,"Starred",None,Glyph::Star), (11,"Draft",None,Glyph::Drafts),
        (12,"Boîte",Some(Role::Inbox),Glyph::Inbox), (13,"Trash",Some(Role::Regular),Glyph::Folder),
    ] {
        app.select_folder(id);
        let row = app.folders.iter().find(|r| r.id == id).unwrap();
        let item = row.item(app.folder_id);
        assert_eq!((item.label, row.role, item.glyph, item.selected), (name, role, glyph, true));
        assert!(!row.item(None).selected);
    }
    app.select_folder(3);
    f.exec(c"UPDATE folders SET type='archive' WHERE id=3");
    app.reload();
    let row = app.folders.iter().find(|r| r.id == 3).unwrap();
    assert_eq!(app.folder_id, Some(3));
    assert_eq!((row.item(app.folder_id).glyph, row.name.as_str()), (Glyph::Archive, "Sent"));
}

#[test]
fn absent_role_and_synthetic_imap_regular_allow_name_fallback() {
    let f = Fixture::new();
    crate::sync::configure_imap(&f.path(), "example.invalid", 993, "synthetic", "Deleted Items").unwrap();
    let first = || Store::open(&f.path()).unwrap().folder_list().unwrap().0.remove(0);
    let row = first();
    assert_eq!((row.role, row.item(None).glyph), (None, Glyph::Trash));
    f.exec(c"UPDATE remote SET mailbox='inBoX'");
    assert_eq!(first().role, Some(Role::Inbox));
    f.exec(c"UPDATE remote SET mailbox='Deleted Items'; PRAGMA application_id=0");
    assert_eq!(first().role, Some(Role::Regular));
    f.exec(c"PRAGMA application_id=0x4D494D50; DROP VIEW folders;
        CREATE VIEW folders AS SELECT id,mailbox AS name,mailbox AS server_id,1 AS visible,'regular' AS type FROM remote");
    assert_eq!(first().role, Some(Role::Regular));
    f.exec(c"DROP VIEW folders;
        CREATE VIEW folders AS SELECT id,mailbox AS name,mailbox AS server_id,1 AS visible FROM remote");
    let row = first();
    assert_eq!((row.role, row.item(None).glyph), (None, Glyph::Trash));
}

#[test]
fn a_conflicting_server_name_does_not_open_trash_as_the_inbox() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"DELETE FROM folders;
        INSERT INTO folders VALUES
            (1,'A Trash','INBOX',1,'trash'),
            (2,'Custom folder','Inbox',1,'regular'),
            (3,'Z Inbox','iNbOx',1,NULL),
            (4,'Local queue',NULL,1,'outbox'),
            (5,'Hidden','INBOX',0,'inbox');
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            VALUES (41,3,'Inbox message',0,0,1),(42,1,'Trash message',0,0,2)");
    let mut app = App::open(&f.path());
    let ids = |app: &App| app.folders.iter().map(|row| row.id).collect::<Vec<_>>();
    assert_eq!(ids(&app), [3,4,1,2]);
    assert_eq!(app.folder_id, Some(3));
    assert_eq!(app.messages[0].0, 41);
    assert_eq!(app.folders[0].item(app.folder_id).glyph, Glyph::Inbox);
    assert!(app.select_folder(1));
    app.reload();
    assert_eq!(app.folder_id, Some(1));
    assert_eq!(app.folders[2].item(app.folder_id).glyph, Glyph::Trash);

    f.exec(c"UPDATE folders SET visible=0 WHERE id IN (1,3)");
    app.reload();
    assert_eq!(ids(&app), [4,2]);
    assert_eq!(app.folder_id, Some(4));
}

#[test]
fn launch_ranks_declared_roles_and_top_groups_before_the_visible_folder_limit() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE folders ADD COLUMN top_group INTEGER;
        UPDATE folders SET name='Posteingang' WHERE id=1;
        UPDATE folders SET name='Outbox',server_id='Sent',type=NULL WHERE id=2;
        INSERT INTO folders(id,name,server_id,visible,type,top_group) VALUES
            (3,'Another inbox','local',1,'Inbox',1),(4,'Server inbox','inBOX',1,NULL,0),
            (5,'Ausgang',NULL,1,'OUTBOX',0),(6,'Local queue',NULL,1,'outbox',1),
            (7,'Sent',NULL,1,'sent',0),(8,'ZZZ Archive',NULL,1,'archive',1),
            (9,'DRAFT',NULL,1,'drafts',1),(10,'DRAFT',NULL,1,'trash',1),
            (11,'AA Spam',NULL,1,'spam',0),(12,'ZZZ Top',NULL,1,'regular',1),
            (13,'000 Unknown',NULL,1,'custom',2),(14,'Hidden queue',NULL,0,'outbox',1);
        WITH RECURSIVE x(n) AS (VALUES(100) UNION ALL SELECT n+1 FROM x WHERE n<2150)
        INSERT INTO folders(id,name,visible,type) SELECT n,'A filler',1,'regular' FROM x;");
    let path = fixture.path();
    let store = Store::open(&path).unwrap();
    let (folders, more) = store.folder_list().unwrap();
    assert!(more);
    assert_eq!(folders.len(), 2048);
    let first: Vec<_> = folders.iter().take(14).map(|row| row.id).collect();
    assert_eq!(first, [1,3,4,6,5,9,10,8,11,7,12,13,100,101]);
    assert!(folders.iter().all(|row| row.id != 2 && row.id != 14));

    let mut app = App::open(&path);
    assert_eq!(app.folder_id, Some(1));
    app.select_folder(8);
    fixture.exec(c"UPDATE folders SET top_group=0 WHERE id=8");
    app.reload();
    assert_eq!(app.folder_id, Some(8));
    assert_eq!(app.folders[9].id, 8);
}

#[test]
fn folder_view_without_top_group_still_orders_by_declared_role() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE folders RENAME TO source_folders;
        CREATE VIEW folders AS SELECT id,name,server_id,visible,type FROM source_folders;
        INSERT INTO source_folders VALUES (3,'ZZZ',NULL,1,'trash'),(4,'ZZZ queue',NULL,1,'outbox');");
    let (folders, more) = Store::open(&fixture.path()).unwrap().folder_list().unwrap();
    assert!(!more);
    assert_eq!(folders.iter().map(|row| row.id).collect::<Vec<_>>(), [1,4,3,2]);
}

#[test]
fn equivalent_folder_names_use_id_before_the_launch_limit() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"DELETE FROM folders;
        INSERT INTO folders VALUES(1,'é',NULL,1,'regular');
        WITH RECURSIVE x(n) AS (VALUES(2) UNION ALL SELECT n+1 FROM x WHERE n<2049)
        INSERT INTO folders SELECT n,'e' || char(769),NULL,1,'regular' FROM x;");
    let store = Store::open(&fixture.path()).unwrap();
    let (folders, more) = store.folder_list().unwrap();
    assert!(more);
    assert_eq!(folders.len(), 2048);
    // Some installations have no usable OS sorting locale. Their SQLite
    // NOCASE fallback places the decomposed spelling first.
    let locale_available = super::folder_collation::FolderCollator::new()
        .and_then(|c| c.sort_key("é")).is_some();
    let first = if locale_available { 1 } else { 2 };
    assert!(folders.iter().map(|row| row.id).eq(first..first+2048));
}

#[test]
fn malformed_folder_names_remain_visible_with_bounded_titles() {
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"INSERT INTO folders VALUES
        (3,CAST(X'FF' || replace(hex(zeroblob(550000)),'0',X'80') AS TEXT),NULL,1,'regular'),
        (4,'','Empty title',1,'regular'),(5,NULL,'Server title',1,'regular'),
        (6,X'410042',NULL,1,'regular');");
    let (rows, more) = Store::open(&fixture.path()).unwrap().folder_list().unwrap();
    assert!(!more);
    assert_eq!(rows.len(), 6);
    let invalid = &rows.iter().find(|row| row.id == 3).unwrap().name;
    assert!(invalid.starts_with(char::REPLACEMENT_CHARACTER));
    assert!(invalid.chars().count() <= 2048);
    for (id, title) in [(4, "Empty title"), (5, "Server title"), (6, "A B")] {
        assert!(rows.iter().any(|row| row.id == id && row.name == title));
    }
    let position = |id| rows.iter().position(|row| row.id == id).unwrap();
    assert!(position(5) < position(4)); // A missing name sorts before an empty name.
}
