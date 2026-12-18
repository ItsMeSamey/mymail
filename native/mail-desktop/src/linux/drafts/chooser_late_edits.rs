//! Inject a native change on either side of the real chooser's worker handoff.
use super::*;
use crate::draft::DraftFields;

#[derive(Clone, Copy, PartialEq)]
enum During { List, BeforeOpen, Resume, Back }

pub(super) unsafe fn check(profile: &std::path::Path) {
    let db = Drafts::open(profile).unwrap();
    let mut stored = DraftSession::unsaved(DraftFields {
        body: "Stored text".into(), subject: "Existing draft".into(), ..Default::default()
    });
    db.persist(&mut stored, SaveKind::Explicit).unwrap();
    let key = stored.key().unwrap();
    let root = gtk_window_new(0);
    gtk_widget_show_all(root);
    for during in [During::List, During::BeforeOpen, During::Resume, During::Back] {
        let (tx, rx) = mpsc::sync_channel(1);
        let (e, _) = Editor::new(root, tx, DraftSession::new()).unwrap();
        gtk_widget_show_all(e.window);
        e.page(Page::Edit);
        let finish = |expected| {
            let mut job = rx.try_recv().unwrap();
            assert!(job.op == expected);
            let result = job.run(&db);
            assert!(result.is_ok());
            e.complete(job, result);
        };
        let subject = e.inputs[3];
        gtk_button_clicked(e.browse);
        if during != During::List {
            finish(Op::List);
            assert!(e.screen.get() == Page::Choose);
            let index = e.rows.borrow().iter().position(|(row, _)| *row == key).unwrap();
            gtk_combo_box_set_active(e.list, index as i32);
            if during == During::Resume { gtk_button_clicked(e.open); }
        }
        // GTK can deliver committed text even while the form is hidden/insensitive.
        gtk_entry_set_text(subject, c"é界😀local".as_ptr());
        gtk_editable_select_region(subject, 5, 1);
        let selection = entry_selection(subject);
        match during {
            During::List => finish(Op::List),
            During::BeforeOpen => gtk_button_clicked(e.open),
            During::Resume => finish(Op::Resume(key)),
            During::Back => gtk_button_clicked(e.back),
        }
        assert!(e.screen.get() == Page::Edit && e.session.borrow().as_ref().unwrap().key().is_none());
        assert_eq!(CStr::from_ptr(gtk_entry_get_text(subject)), c"é界😀local");
        assert_eq!(entry_selection(subject), selection);
        assert!(rx.try_recv().is_err()); // No follow-up Resume or implicit write.
        gtk_button_clicked(e.save);
        let mut saving = rx.try_recv().unwrap();
        assert!(saving.op == Op::Save && saving.session.key().is_none());
        assert_eq!(saving.session.fields().subject, "é界😀local");
        assert!(saving.session.fields().body.is_empty());
        let result = saving.run(&db);
        assert!(result.is_ok() && saving.session.key().unwrap().id != key.id);
        e.complete(saving, result);
        assert!(!e.alive.load(Ordering::Acquire));
        let old = db.resume(key.id).unwrap();
        assert_eq!(old.key(), Some(key));
        assert_eq!(old.fields(), stored.fields());
    }
    gtk_widget_destroy(root);
}
