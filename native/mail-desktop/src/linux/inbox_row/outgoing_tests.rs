//! An actual selected outgoing folder, not recipients injected into a mock row.
use super::*;
use crate::{linux::{async_reader::AsyncReader, reader_back, Window}, reader_envelope::SenderCopy, tests::Fixture, App};
use std::ptr;

unsafe extern "C" {
    fn gtk_bin_get_child(widget: Widget) -> Widget;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn atk_object_get_description(object: Widget) -> *const c_char;
}
unsafe fn children(widget: Widget) -> Vec<Widget> {
    unsafe extern "C" fn collect(child: Widget, out: Widget) { (*out.cast::<Vec<Widget>>()).push(child); }
    let mut out = Vec::new();
    gtk_container_foreach(widget, collect, ptr::from_mut(&mut out).cast());
    out
}

#[test]
#[ignore = "requires a private GTK display"]
fn sent_rows_show_or_announce_to_and_unknown_but_open_the_original_from() {
    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::sent_rows_show_or_announce_to_and_unknown_but_open_the_original_from"), &fixture) { return; }
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN to_list TEXT;
        ALTER TABLE messages ADD COLUMN sender_list TEXT;
        ALTER TABLE messages ADD COLUMN bcc_list TEXT;
        INSERT INTO folders VALUES(3,'Filed','Copies',1,'sent');
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date,message_part_id,to_list) VALUES
           (60,3,'Receipt',0,0,3000,20,'ada@example.invalid;'||char(1)||'Zoë,'||char(1)||'two@example.invalid'),
           (61,3,'Blind copy',0,0,2000,20,NULL),(62,3,'Empty To',0,0,1000,20,'');
        UPDATE messages SET sender_list='author@example.invalid;'||char(1)||'Author',
            bcc_list='private@example.invalid' WHERE folder_id=3;
        UPDATE message_parts SET header=CAST('From: Author <author@example.invalid>'||char(13,10)||
            'Reply-To: reply@example.invalid'||char(13,10) AS BLOB) WHERE id=20");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let profile = fixture.path();
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1200, 640);
        let mut window = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let state = ptr::from_mut(&mut *window).cast();
        window.details.connect(state);
        window.present(root);
        let idx = window.app.borrow().folders.iter().position(|f| f.id == 3).unwrap();
        window.choose_folder(idx as i32, true);
        let ids = crate::linux::captions::catalogs();
        let to = format!("{} Zoë,two@example.invalid", StockLabel::MessageTo.label(ids));
        let unknown = StockLabel::UnknownRecipient.label(ids);
        for (index, expected) in [to.as_str(), unknown, unknown].into_iter().enumerate() {
            let row = gtk_list_box_get_row_at_index(window.feed, index as i32);
            let content = children(gtk_bin_get_child(row));
            let label = children(content[1])[0];
            assert_eq!(CStr::from_ptr(gtk_label_get_text(label)).to_str().unwrap(), expected);
            let description = || CStr::from_ptr(atk_object_get_description(gtk_widget_get_accessible(row))).to_str().unwrap();
            for now in [3, 86_403] {
                refresh_dates(window.feed, &window.app.borrow().messages, &Dates::at(now));
                assert!(description().contains(expected));
                assert!(!description().contains("Author") && !description().contains("private@example.invalid"));
            }
            assert!(window.open_row(index));
            assert_eq!(gtk_list_box_get_selected_row(window.feed), row);
            let button = window.details.sender_button();
            assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(button))), c"Author, author@example.invalid");
            let app = window.app.borrow();
            let key = app.reader_header_key().unwrap();
            assert_eq!((key.folder, key.id), (3, 60 + index as i64));
            let offer = app.sender_offer(key).unwrap();
            assert_eq!(app.sender_copy(key, offer, SenderCopy::Address).as_deref(), Some("author@example.invalid"));
            assert_eq!(app.sender_draft(key, offer.address).unwrap().fields().to, "author@example.invalid");
        }
        window.async_reader.close();
        let pending = window.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
