//! The real selected reader, native action and existing unsaved editor.
use super::*;
use crate::{catalog::StockLabel, linux::{async_reader::AsyncReader, reader_back, Window}, tests::Fixture, App};

#[test]
#[ignore = "requires a private GTK display"]
fn forward_uses_the_verified_plain_source_in_the_existing_local_editor() {
    unsafe extern "C" { fn atk_object_get_name(object: Widget) -> *const c_char; }
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::forward_uses_the_verified_plain_source_in_the_existing_local_editor"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD flags TEXT; ALTER TABLE messages ADD preview_type TEXT;
        ALTER TABLE messages ADD attachment_count INTEGER; ALTER TABLE messages ADD mime_type TEXT;
        ALTER TABLE messages ADD message_id TEXT; ALTER TABLE message_parts ADD decoded_body_size INTEGER;
        UPDATE messages SET flags='X_DOWNLOADED_FULL', attachment_count=0, mime_type='text/plain',
           message_id='<original@source.invalid>' WHERE id=10;
        UPDATE message_parts SET data=CAST('Keep this line.' || char(10) || '-- ' || char(10) || 'Signature.' AS BLOB),
           header=CAST('From: Ada <ada@source.invalid>' || char(13,10) || 'To: Old <old@source.invalid>' ||
            char(13,10) || 'Subject: Fixture subject' || char(13,10) || 'Content-Type: text/plain; charset=UTF-8' ||
            char(13,10) || 'Message-ID: <original@source.invalid>' || char(13,10) ||
            'References: <ancestor@source.invalid>' || char(13,10) AS BLOB) WHERE id=20;
        UPDATE message_parts SET decoded_body_size=length(data) WHERE id=20");
    let path = fixture.path();
    let bytes = std::fs::read(&path).unwrap();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 640);
        let mut w = Box::new(Window::new(App::open(&path), root, AsyncReader::new(&path).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        reader_back::connect(root, data);
        w.details.connect(data);
        w.async_reader.connect(data).unwrap();
        crate::linux::gtk::connect(w.column, c"size-allocate", crate::linux::allocated as *const (), data);
        w.present(root);
        assert!(w.open_row(0));
        assert!(w.details.forward_button().is_null()); // No body or proof yet
        let button = await_action(|| w.details.forward_button());
        let old = HeldAction::new(button);
        assert_eq!(CStr::from_ptr(atk_object_get_name(old.0)).to_str().unwrap(), StockLabel::Forward.label(catalogs()));
        gtk_widget_grab_focus(button);
        w.details.update(&w.app.borrow());
        assert_eq!(gtk_window_get_focus(root), button);
        assert_eq!(gtk_widget_get_accessible(w.details.forward_button()), old.0);

        assert!(w.open_row(0)); // same ID/file, different reader incarnation
        assert!(!old.invoke());
        let current = HeldAction::new(await_action(|| w.details.forward_button()));
        assert_ne!(old.0, current.0);
        gtk_widget_grab_focus(w.reader);
        reader_back::emit_key(root, u32::from(b'f'), 4); // Ctrl-F is not Forward
        assert!(w.drafts.editor.borrow().is_none());
        reader_back::emit_key(root, u32::from(b'f'), 0);
        {
            let editors = w.drafts.editor.borrow();
            let ed = editors.as_ref().expect("reader f must open the ordinary editor");
            assert_editor_title(ed, StockLabel::ForwardTitle);
            let session = ed.session.borrow();
            let session = session.as_ref().unwrap();
            assert!(session.key().is_none() && !session.is_dirty());
            let fields = session.fields();
            assert_eq!(fields.subject, "Fwd: Fixture subject");
            assert!(fields.to.is_empty() && fields.cc.is_empty() && fields.bcc.is_empty() && fields.reply_to.is_empty());
            let threading = fields.in_reply_to.as_ref().unwrap();
            assert_eq!(threading.message_id(), "<original@source.invalid>");
            assert_eq!(threading.references().as_deref(), Some("<original@source.invalid>"));
            assert!(fields.body.starts_with(&format!("\n{}\n", StockLabel::QuoteSeparator.label(catalogs()))));
            assert!(fields.body.ends_with("Keep this line.\n-- \nSignature."));
            assert_eq!(gtk_window_get_focus(ed.window), ed.inputs[0]);
        }
        w.drafts.close();
        assert!(current.invoke() && w.drafts.editor.borrow().is_some());
        w.drafts.close();
        assert_eq!(std::fs::read(&path).unwrap(), bytes);

        // An unactivated edit to the physical source cannot transfer the new
        // attachment policy to the old native accessible or the keyboard path.
        fixture.exec(c"UPDATE messages SET attachment_count=1 WHERE id=10");
        gtk_widget_grab_focus(w.reader);
        current.invoke();
        assert!(w.drafts.editor.borrow().is_none() && w.details.forward_button().is_null());
        assert_eq!(gtk_window_get_focus(root), w.reader);
        assert!(!current.invoke());
        reader_back::emit_key(root, u32::from(b'f'), 0);
        assert!(w.drafts.editor.borrow().is_none());
        assert!(!crate::app_data_dir().unwrap().join("drafts/local.sqlite3").exists());
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
