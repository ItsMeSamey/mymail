use super::Store;
use crate::{tests::Fixture, App};
use mail_backend::folder_roles::Role;
#[cfg(feature = "legacy-ui")]
use smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph as Glyph;

fn labels() -> crate::catalog::FolderNames { crate::catalog::FolderNames::from_ids(&["fr"]) }

#[cfg(feature = "legacy-ui")]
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
        (9,"Deleted Items",None,Glyph::Folder), (10,"Starred",None,Glyph::Folder), (11,"Draft",None,Glyph::Folder),
        (12,"Boîte",Some(Role::Inbox),Glyph::Inbox), (13,"Trash",Some(Role::Regular),Glyph::Folder),
    ] {
        app.select_folder(id);
        let row = app.folders.iter().find(|r| r.id == id).unwrap();
        let item = row.item(app.folder_id, &labels());
        assert_eq!((item.label, row.role, item.glyph, item.selected), (name, role, glyph, true));
        assert!(!row.item(None, &labels()).selected);
    }
    // Changing a stored title cannot change its glyph or redirect selection;
    // only later evidence of a role changes the glyph.
    f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date) VALUES(501,11,'Selected',0,0,1)");
    app.select_folder(11);
    for (sql, expected_name, expected_glyph) in [
        (c"UPDATE folders SET name='Corbeille' WHERE id=11", "Corbeille", Glyph::Folder),
        (c"UPDATE folders SET name='Inbox' WHERE id=11", "Inbox", Glyph::Folder),
        (c"UPDATE folders SET type='archive' WHERE id=11", "Inbox", Glyph::Archive),
    ] {
        f.exec(sql);
        app.reload();
        let row = app.folders.iter().find(|r| r.id == 11).unwrap();
        let item = row.item(app.folder_id, &labels());
        assert_eq!((item.label, item.glyph, item.selected), (expected_name, expected_glyph, true));
        assert_eq!((app.folder_id, app.messages[0].0), (Some(11), 501));
    }
}

#[cfg(feature = "legacy-ui")]
#[test]
fn absent_type_and_synthetic_imap_regular_do_not_infer_glyphs_from_names() {
    let f = Fixture::new();
    crate::sync::configure_imap(&f.path(), "example.invalid", 993, "synthetic", "Deleted Items").unwrap();
    let first = || Store::open(&f.path()).unwrap().folder_list().unwrap().0.remove(0);
    let row = first();
    assert_eq!((row.role, row.item(None, &labels()).glyph), (None, Glyph::Folder));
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
    assert_eq!((row.role, row.item(None, &labels()).glyph), (None, Glyph::Folder));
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
    #[cfg(feature = "legacy-ui")]
    assert_eq!(app.folders[0].item(app.folder_id, &labels()).glyph, Glyph::Inbox);
    assert!(app.select_folder(1));
    app.reload();
    assert_eq!(app.folder_id, Some(1));
    #[cfg(feature = "legacy-ui")]
    assert_eq!(app.folders[2].item(app.folder_id, &labels()).glyph, Glyph::Trash);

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

#[test]
fn stock_outbox_name_requires_its_local_flag_and_unambiguous_physical_owner() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE folders ADD COLUMN local_only;
        UPDATE folders SET local_only=0;
        INSERT INTO folders(id,name,server_id,visible,type,local_only) VALUES
            (-9223372036854775808,'Queue importée','retained-server-id',1,'outbox',1),
            (3,'Réception personnalisée','INBOX',1,'inbox',0),
            (4,'Draft chosen elsewhere',NULL,1,'drafts',1),(5,'Old sent',NULL,1,'sent',1),
            (6,'Archive imported',NULL,1,'trash',1),(7,'Boîte d’envoi',NULL,1,'regular',1)");
    let store = Store::open(&f.path()).unwrap();
    let label = |id| {
        let rows = store.folder_list().unwrap().0;
        let row = rows.iter().find(|r| r.id == id).unwrap();
        #[cfg(feature = "legacy-ui")]
        if id == i64::MIN { assert_eq!(row.item(Some(id), &labels()).glyph, Glyph::Outbox); }
        row.display_name(&labels()).to_owned()
    };
    assert_eq!(label(i64::MIN), "Boîte d’envoi");
    for (id, raw) in [(3,"Réception personnalisée"), (4,"Draft chosen elsewhere"), (5,"Old sent"), (6,"Archive imported"), (7,"Boîte d’envoi")] {
        assert_eq!(label(id), raw);
    }
    f.exec(c"UPDATE folders SET id=0 WHERE type='outbox'");
    assert_eq!(label(0), "Boîte d’envoi");
    f.exec(c"INSERT INTO folders(id,name,visible,type,local_only) VALUES(8,'Hidden remote queue',0,'outbox',0)");
    assert_eq!(label(0), "Queue importée"); // Owner lookup is not visibility-filtered.
    f.exec(c"DELETE FROM folders WHERE id=8; UPDATE folders SET local_only=NULL WHERE id=0");
    assert_eq!(label(0), "Queue importée");
    for sql in [c"UPDATE folders SET local_only=0 WHERE id=0", c"UPDATE folders SET local_only='1junk' WHERE id=0",
        c"UPDATE folders SET local_only=1,type='OUTBOX' WHERE id=0", c"UPDATE folders SET id=-1,type='outbox' WHERE id=0"] {
        f.exec(sql);
        // -1 is OutboxFolderStorage's not-found sentinel, not the row chosen by the drawer.
        let row = store.folder_list().unwrap().0.into_iter().find(|r| r.name == "Queue importée").unwrap();
        assert_eq!(row.display_name(&labels()), row.name);
    }
    f.exec(c"UPDATE folders SET id=9 WHERE id=-1; ALTER TABLE folders RENAME TO original;
        CREATE VIEW folders AS SELECT * FROM original");
    assert_eq!(label(9), "Queue importée"); // A lookalike foreign view is not Android's owner.
}

#[test]
fn intrinsic_imap_inbox_uses_its_registration_not_just_view_or_mailbox_spelling() {
    let f = Fixture::new();
    crate::sync::configure_imap(&f.path(), "example.invalid", 993, "account", "inBoX").unwrap();
    let store = Store::open(&f.path()).unwrap();
    let first = || store.folder_list().unwrap().0.remove(0);
    assert_eq!(first().display_name(&labels()), "Boîte de réception");
    assert_eq!(first().name, "inBoX");
    f.exec(c"ALTER TABLE imap_messages ADD COLUMN custom_payload INTEGER"); // No copied MIME/body schema dependency.
    assert_eq!(first().display_name(&labels()), "Boîte de réception");
    f.exec(c"UPDATE remote SET mailbox='Sent'");
    assert_eq!(first().display_name(&labels()), "Sent");
    f.exec(c"UPDATE remote SET mailbox='inBoX',host='not a host'");
    assert_eq!(first().display_name(&labels()), "inBoX");
    f.exec(c"UPDATE remote SET host='example.invalid'; PRAGMA user_version=100");
    assert_eq!(first().display_name(&labels()), "inBoX");
    f.exec(c"PRAGMA user_version=1; ALTER TABLE remote ADD COLUMN custom INTEGER");
    assert_eq!(first().display_name(&labels()), "inBoX");
}

#[test]
fn intrinsic_maildir_inbox_is_read_only_offline_and_legacy_bad_registration_falls_back() {
    let f = Fixture::new();
    let source = f.path().with_file_name("local-source");
    for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
    crate::sync::configure_maildir(&f.path(), &source).unwrap();
    std::fs::remove_dir_all(&source).unwrap();
    let store = Store::open(&f.path()).unwrap();
    let first = || store.folder_list().unwrap().0.remove(0);
    assert_eq!(first().name, "Inbox");
    assert_eq!(first().display_name(&labels()), "Boîte de réception");
    f.exec(c"ALTER TABLE mirror DROP COLUMN first_scan_pending; PRAGMA user_version=1; DROP TABLE mail_authors");
    assert_eq!(first().display_name(&labels()), "Boîte de réception");
    f.exec(c"INSERT INTO mirror SELECT source FROM mirror");
    assert_eq!(first().display_name(&labels()), "Inbox");
    f.exec(c"DELETE FROM mirror WHERE rowid=2; UPDATE mirror SET source=x'01'");
    assert_eq!(first().display_name(&labels()), "Inbox");
}

#[test]
fn registered_imap_displays_decoded_folder_names_without_changing_the_mailbox_identity() {
    let f = Fixture::new();
    let wire = "R&-D/&U,BTFw-";
    crate::sync::configure_imap(&f.path(), "example.invalid", 993, "synthetic", "R&D/台北").unwrap();
    let app = App::open(&f.path());
    let row = &app.folders[0];
    assert_eq!((row.id, row.display_name(&labels())), (1, "R&D/台北"));
    assert_eq!((row.display_name(&labels()), app.folder_id), ("R&D/台北", Some(1)));
    assert!(matches!(app.refresh_source, Some(crate::sync::RefreshSource::Imap { ref mailbox, .. }) if mailbox.mailbox == wire));

    let store = Store::open(&f.path()).unwrap();
    let label = || store.folder_list().unwrap().0.remove(0).name;
    // A shifted character straddles the old wire-prefix boundary.
    f.exec(c"UPDATE remote SET mailbox=replace(hex(zeroblob(255)),'0','a')||'&U,BTFw-tail'");
    assert_eq!(label(), format!("{}台北", "a".repeat(510)));
    f.exec(c"UPDATE remote SET mailbox='R&bad'");
    assert_eq!(label(), "R&bad");
    f.exec(c"UPDATE remote SET mailbox='R&-D',host='invalid host'");
    assert_eq!(label(), "R&-D");
    f.exec(c"UPDATE remote SET host='example.invalid'; DROP VIEW folders;
        CREATE VIEW folders AS SELECT id,mailbox AS name,mailbox AS server_id,1 AS visible,'regular' AS type FROM remote");
    assert_eq!(label(), "R&-D");
    let physical = Fixture::new();
    physical.populate();
    physical.exec(c"UPDATE folders SET name='R&-D' WHERE id=1");
    assert_eq!(App::open(&physical.path()).folders[0].name, "R&-D");
}

#[test]
fn chooser_counts_cover_the_whole_included_folder_with_stock_sql_flag_predicates() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER;
        ALTER TABLE messages ADD COLUMN flagged INTEGER;
        ALTER TABLE folders ADD COLUMN local_only;
        UPDATE folders SET local_only=0;
        INSERT INTO folders VALUES (3,'Queue',NULL,1,'outbox',1),(4,'Hidden','H',0,'regular',0);
        DELETE FROM messages;
        CREATE TABLE threads(message_id INTEGER);
        WITH RECURSIVE ids(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM ids WHERE n<520)
        INSERT INTO messages(id,folder_id,empty,deleted,read,flagged) SELECT n,1,0,0,0,1 FROM ids;
        INSERT INTO messages(id,folder_id,empty,deleted,read,flagged) VALUES
        (600,1,0,1,0,1),(601,1,1,0,0,1),(602,1,0,0,'0x0','0x1'),
        (603,1,0,0,NULL,4294967297),(604,3,0,0,1,1),(605,3,0,0,0,0),(606,4,0,0,0,1)");
    let store = Store::open(&f.path()).unwrap();
    let counts = |id| {
        let (mut rows,limited) = store.folder_list().unwrap();
        assert!(rows.iter().all(|r| r.unread_count.is_none() && r.starred_count.is_none()));
        store.read_folder_counts(&mut rows,store.data_version().unwrap()).unwrap();
        assert!(!limited && rows.iter().all(|r| r.id != 4));
        let row = rows.into_iter().find(|r| r.id==id).unwrap();
        (row.unread_count,row.starred_count)
    };
    assert_eq!(counts(1),(Some(520),Some(520)));
    assert_eq!(counts(2),(Some(0),Some(0)));
    assert_eq!(counts(3),(Some(2),Some(1)));
    f.exec(c"UPDATE folders SET type='outbox' WHERE id=4");
    assert_eq!(counts(3),(None,Some(1)));
    f.exec(c"UPDATE folders SET type='regular' WHERE id=4; ALTER TABLE messages RENAME COLUMN read TO unavailable_read");
    assert_eq!(counts(1),(None,Some(520)));
    assert_eq!(counts(3),(Some(2),Some(1)));
    f.exec(c"ALTER TABLE messages RENAME COLUMN flagged TO unavailable_star;
        ALTER TABLE messages ADD COLUMN flagged GENERATED ALWAYS AS (abs(-9223372036854775808)) VIRTUAL");
    assert_eq!(counts(3),(Some(2),None));
    f.exec(c"PRAGMA application_id=12345");
    assert_eq!(counts(3),(None,None));
}

#[test]
fn count_updates_keep_the_same_native_choices_at_the_folder_limit() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN flagged INTEGER DEFAULT 0;
        WITH RECURSIVE n(id) AS (VALUES(3) UNION ALL SELECT id+1 FROM n WHERE id<2050)
        INSERT INTO folders(id,name,server_id,visible,type) SELECT id,'Other',id,1,'regular' FROM n");
    let store = Store::open(&f.path()).unwrap();
    let (mut before, limited) = store.folder_list().unwrap();
    let prior_version = store.data_version().unwrap();
    store.read_folder_counts(&mut before,prior_version).unwrap();
    assert!(limited && before.len() == 2048);
    assert_eq!((before[0].id,before[0].unread_count,before[0].starred_count),(1,Some(1),Some(0)));
    f.exec(c"UPDATE messages SET read=1,flagged=1 WHERE id=10");
    let (mut after, limited) = store.folder_list().unwrap();
    assert!(store.read_folder_counts(&mut after,prior_version).is_err());
    assert!(after.iter().all(|r| r.unread_count.is_none() && r.starred_count.is_none()));
    store.read_folder_counts(&mut after,store.data_version().unwrap()).unwrap();
    assert!(limited && after.len() == before.len());
    assert!(before.iter().zip(&after).all(|(a,b)| a.same_choice(b)));
    assert_eq!((after[0].id,after[0].unread_count,after[0].starred_count),(1,Some(0),Some(1)));
}

#[test]
fn optional_flag_collation_failure_leaves_the_original_folder_and_reader_available() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read TEXT DEFAULT '0';
        ALTER TABLE messages ADD COLUMN flagged INTEGER DEFAULT 1;
        PRAGMA writable_schema=ON;
        UPDATE sqlite_master SET sql=replace(sql,'read TEXT','read TEXT COLLATE missing_account_collation')
            WHERE name='messages';
        PRAGMA writable_schema=OFF; PRAGMA schema_version=100");
    let mut app = App::open(&f.path());
    assert_eq!(app.folder_id,Some(1));
    let store = app.store.as_ref().unwrap();
    let version = store.data_version().unwrap();
    assert!(store.read_folder_counts(&mut app.folders,version).is_err());
    assert_eq!(app.folders.len(),2);
    assert!(app.folders.iter().all(|r| r.unread_count.is_none() && r.starred_count.is_none()));
    app.select_message(10);
    assert_eq!(app.body_text(),"Fixture body.");
}

#[test]
fn incomplete_count_batch_does_not_publish_its_successful_prefix() {
    let f = Fixture::new();
    f.populate();
    f.exec(c"ALTER TABLE messages ADD COLUMN read INTEGER DEFAULT 0;
        ALTER TABLE messages ADD COLUMN flagged INTEGER DEFAULT 1");
    let store = Store::open(&f.path()).unwrap();
    let (mut rows,_) = store.folder_list().unwrap();
    rows[1].id = 999; // First aggregate succeeds, second requested row has no result.
    let version = store.data_version().unwrap();
    assert!(store.read_folder_counts(&mut rows,version).is_err());
    assert!(rows.iter().all(|r| r.unread_count.is_none() && r.starred_count.is_none()));
    rows[1].id = 2;
    store.read_folder_counts(&mut rows,version).unwrap();
    assert_eq!(rows[0].unread_count,Some(1));
}
