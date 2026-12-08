use super::Store;
use crate::{tests::Fixture, App};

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
            (9,'DRAFT',NULL,1,'drafts',1),(10,'draft',NULL,1,'trash',1),
            (11,'AA Spam',NULL,1,'spam',0),(12,'ZZZ Top',NULL,1,'regular',1),
            (13,'000 Unknown',NULL,1,'custom',2),(14,'Hidden queue',NULL,0,'outbox',1);
        WITH RECURSIVE x(n) AS (VALUES(100) UNION ALL SELECT n+1 FROM x WHERE n<2150)
        INSERT INTO folders(id,name,visible,type) SELECT n,'A filler',1,'regular' FROM x;");
    let path = fixture.path();
    let store = Store::open(&path).unwrap();
    let (folders, more) = store.folder_list().unwrap();
    assert!(more);
    assert_eq!(folders.len(), 2048);
    let first: Vec<_> = folders.iter().take(14).map(|row| row.0).collect();
    assert_eq!(first, [1,3,4,6,5,9,10,8,11,7,12,13,100,101]);
    assert!(folders.iter().all(|row| row.0 != 2 && row.0 != 14));

    let mut app = App::open(&path);
    assert_eq!(app.folder_id, Some(1));
    app.select_folder(8);
    fixture.exec(c"UPDATE folders SET top_group=0 WHERE id=8");
    app.reload();
    assert_eq!(app.folder_id, Some(8));
    assert_eq!(app.folders[9].0, 8);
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
    assert_eq!(folders.iter().map(|row| row.0).collect::<Vec<_>>(), [1,4,3,2]);
}
