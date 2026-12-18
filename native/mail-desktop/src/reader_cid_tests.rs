use crate::{store::Store, tests::Fixture};

// Real one-pixel PNG in transfer encoding. The store must pass the wire bytes
// through unchanged; image decoding and GTK placement are tested separately.
const PIXEL: &[u8] = b"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMDgAAAFUAQGOs9cCAAAAAElFTkSuQmCC";

fn related() -> Fixture {
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE message_parts SET mime_type='multipart/related',data=NULL,encoding=NULL,charset=NULL,
            header='Content-Type: multipart/related; start=\"<letter@local>\"' WHERE id=20;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,content_id,header,display_name,data_location,encoding,data)
        VALUES (21,20,20,1,'image/png','<Logo@local>','Content-Disposition: inline; filename=\"logo.png\"',
                    'logo.png',1,'base64',CAST('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGMQMDgAAAFUAQGOs9cCAAAAAElFTkSuQmCC' AS BLOB)),
               (22,20,20,2,'multipart/alternative','<letter@local>',NULL,NULL,0,NULL,NULL),
               (23,20,22,3,'text/plain',NULL,NULL,NULL,1,'8bit',CAST('Plain alternative' AS BLOB)),
               (24,20,22,4,'text/html',NULL,NULL,NULL,1,'8bit',CAST('<p>Selected letter</p><img src=\"cid:Logo@local\" alt=\"Blue logo\">' AS BLOB)),
               (25,20,20,5,'multipart/related',NULL,NULL,NULL,0,NULL,NULL),
               (26,20,25,6,'image/png','<Logo@local>',NULL,NULL,1,'binary',x'bad0'),
               (40,40,-1,0,'multipart/related',NULL,NULL,NULL,0,NULL,NULL),
               (41,40,40,1,'image/png','<Logo@local>',NULL,NULL,1,'binary',x'bad1');
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id,encryption_type)
        VALUES(50,2,'Other message',0,0,1700000000,40,NULL);");
    f
}

fn read_images(s: &Store) -> Vec<(String, String, Vec<u8>)> {
    let (doc, plan) = s.read_scene_with_cids(1, 10).unwrap();
    assert!(doc.text.contains("Selected letter"));
    let mut images = Vec::new();
    if let Some(plan) = plan {
        s.read_cids(plan, || true, |id, enc, data| {
            images.push((id.to_owned(),enc.to_owned(),data.to_vec()));
        }).unwrap();
    }
    images
}

#[test]
fn winning_related_branch_reads_only_its_named_inline_sibling() {
    let f = related();
    let s = Store::open(&f.path()).unwrap();
    assert_eq!(read_images(&s), [("Logo@local".to_owned(),"base64".to_owned(),PIXEL.to_vec())]);
    // Leave matching candidates in another subtree and another message but no
    // direct sibling. Neither may be substituted for the missing illustration.
    f.exec(c"DELETE FROM message_parts WHERE id=21");
    assert!(read_images(&s).is_empty());
}

#[test]
fn effective_image_width_selects_the_body_and_its_local_mime_part_together() {
    let f = related();
    let store = Store::open(&f.path()).unwrap();
    f.exec(cr#"UPDATE message_parts SET data=CAST('<img src="cid:Logo@local" alt="Badge" style="width:0!important;width:48px">' AS BLOB) WHERE id=24"#);
    let (plain, plan) = store.read_scene_with_cids(1, 10).unwrap();
    assert_eq!(plain.text, "Plain alternative");
    assert!(plan.is_none());

    f.exec(cr#"UPDATE message_parts SET data=CAST('<img src="cid:Logo@local" alt="Badge" style="width:48px!important;width:0">' AS BLOB) WHERE id=24"#);
    let (html, plan) = store.read_scene_with_cids(1, 10).unwrap();
    assert_eq!(html.text, " Badge");
    let mut deliveries = 0;
    store.read_cids(plan.unwrap(), || true, |cid, encoding, wire| {
        assert_eq!((cid, encoding, wire), ("Logo@local", "base64", PIXEL));
        deliveries += 1;
    }).unwrap();
    assert_eq!(deliveries, 1);
}

#[test]
fn quoted_related_root_keeps_its_selected_letter_and_own_image() {
    let f = related();
    let s = Store::open(&f.path()).unwrap();
    f.exec(cr#"UPDATE message_parts SET header='Content-Type: multipart/related; start="<letter\@local>"' WHERE id=20"#);
    assert_eq!(read_images(&s), [("Logo@local".to_owned(), "base64".to_owned(), PIXEL.to_vec())]);
    // Unquoting the parameter is not a case-insensitive CID lookup. Never
    // show the first sibling as a substitute for the explicitly named root.
    f.exec(cr#"UPDATE message_parts SET header='Content-Type: multipart/related; start="<Letter\@local>"' WHERE id=20"#);
    assert!(s.read_scene_with_cids(1, 10).is_err());
}

#[test]
fn ambiguous_related_root_is_not_displayed_even_without_images() {
    let f = related();
    let store = Store::open(&f.path()).unwrap();
    f.exec(c"UPDATE message_parts SET data=CAST('Selected letter' AS BLOB) WHERE id=24;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,content_id,data_location,encoding,data)
        VALUES(27,20,20,6,'text/plain','letter@local',1,'8bit',CAST('Other letter' AS BLOB))");
    assert!(store.read_scene(1, 10).is_err());
    f.exec(cr#"DELETE FROM message_parts WHERE id=27;
        UPDATE message_parts SET header='Content-Type: multipart/related; start="<wrong>"; start="<letter@local>"' WHERE id=20"#);
    assert!(store.read_scene(1, 10).is_err());
    f.exec(cr#"UPDATE message_parts SET header='Content-Type: multipart/related; start="<letter@local>"' WHERE id=20"#);
    assert_eq!(store.reader_text(1, 10).unwrap(), "Selected letter");
}

#[test]
fn report_under_a_related_root_resolves_only_images_referenced_by_the_human_branch() {
    let f = related();
    f.exec(c"UPDATE message_parts SET mime_type='multipart/report',data_location=3 WHERE id=22;
        UPDATE message_parts SET mime_type='text/html',data=CAST('<p>Selected letter</p><img src=\"cid:Logo@local\">' AS BLOB) WHERE id=23;
        UPDATE message_parts SET data=CAST('<p>Nonhuman data</p><img src=\"cid:machine\">' AS BLOB) WHERE id=24;
        INSERT INTO message_parts(id,root,parent,seq,mime_type,content_id,data_location,encoding,data)
        VALUES(28,20,20,7,'image/png','machine',1,'binary',x'bad2')");
    let store = Store::open(&f.path()).unwrap();
    assert_eq!(read_images(&store), [("Logo@local".to_owned(),"base64".to_owned(),PIXEL.to_vec())]);
    f.exec(c"DELETE FROM message_parts WHERE id=23");
    assert!(store.read_scene_with_cids(1,10).is_err());
}

#[test]
fn duplicate_sibling_attachment_and_offline_body_stay_labels() {
    let f = related();
    let s = Store::open(&f.path()).unwrap();
    f.exec(c"INSERT INTO message_parts(id,root,parent,seq,mime_type,content_id,encoding,data_location,data)
           VALUES(29,20,20,7,'image/png','Logo@local','binary',1,x'badd')");
    assert!(read_images(&s).is_empty());
    f.exec(c"DELETE FROM message_parts WHERE id=29;
        UPDATE message_parts SET header='Content-Disposition: attachment; filename=logo.png' WHERE id=21");
    assert!(read_images(&s).is_empty());
    f.exec(c"UPDATE message_parts SET header='Content-Disposition: inline',data_location=2,data=NULL WHERE id=21");
    assert!(read_images(&s).is_empty());
}

#[test]
fn plan_is_scoped_to_the_original_open_store_and_unchanged_revision() {
    let f = related();
    let s = Store::open(&f.path()).unwrap();
    let another_open = Store::open(&f.path()).unwrap();
    let resolve = |now: &Store| {
        let (_, plan) = s.read_scene_with_cids(1,10).unwrap();
        let plan = plan.expect("selected related image");
        now.read_cids(plan, || true, |_,_,_| panic!("plan from a different connection"))
    };
    assert!(resolve(&another_open).is_err());
    let (_, plan) = s.read_scene_with_cids(1,10).unwrap();
    f.exec(c"UPDATE message_parts SET data=CAST('changed PNG wire bytes' AS BLOB) WHERE id=21");
    assert!(s.read_cids(plan.unwrap(), || true, |_,_,_| panic!("invalidated publication")).is_err());
}

#[test]
fn unreadable_html_fallback_cannot_attach_image_to_plain_alternative() {
    let f = related();
    f.exec(c"UPDATE message_parts SET data=CAST('<script>ignored()</script>' AS BLOB) WHERE id=24");
    let s = Store::open(&f.path()).unwrap();
    let (doc, plan) = s.read_scene_with_cids(1,10).unwrap();
    assert_eq!(doc.text,"Plain alternative");
    assert!(plan.is_none());
}

#[test]
fn selection_exhausts_readable_html_before_plain_and_retains_the_winning_images() {
    let f = related();
    f.exec(c"INSERT INTO message_parts(id,root,parent,seq,mime_type,encoding,data_location,data,display_name) VALUES
        (27,20,22,5,'text/html','8bit',1,CAST('<p></p>' AS BLOB),NULL),
        (28,20,22,6,'text/html','base64',1,CAST('!!!!' AS BLOB),NULL),
        (29,20,22,7,'text/html','8bit',1,CAST('Named attachment' AS BLOB),'notes.html'),
        (30,20,22,8,'text/plain','8bit',1,x'200920',NULL)");
    let mut app = crate::App::open(&f.path());
    app.select_message(10);
    assert!(app.body_text().contains("Selected letter"));
    let store = Store::open(&f.path()).unwrap();
    assert_eq!(read_images(&store), [("Logo@local".to_owned(), "base64".to_owned(), PIXEL.to_vec())]);

    let active = std::cell::Cell::new(true);
    let mut attempts = 0;
    let stopped = store.read_body_while(1, 10,
        || if active.get() { Ok(()) } else { Err("selection changed".into()) },
        |p| {
            attempts += 1;
            if attempts == 2 { active.set(false); }
            crate::reader::project(p)
        });
    assert_eq!(stopped.unwrap_err(), "selection changed");
    assert_eq!(attempts, 2);
    f.exec(c"UPDATE message_parts SET data=NULL WHERE id=24");
    let (doc, images) = store.read_scene_with_cids(1, 10).unwrap();
    assert_eq!(doc.text, "Plain alternative");
    assert!(images.is_none());
}
