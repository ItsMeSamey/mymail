//! A real native wake is queued before restoring the visible account. No
//! alternate event loop, worker, or injected body completion supplies the read.
use super::*;
use crate::{linux::{gtk::*, reader_back}, reader_load::CidResult, tests::Fixture, App};
use std::{borrow::Cow, ffi::{CStr, c_char}, fs, ptr, sync::Arc, time::{Duration, Instant}};

unsafe extern "C" {
    fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_buffer_get_has_selection(buffer: Widget) -> i32;
    fn g_signal_emit_by_name(widget: Widget, name: *const c_char, ...);
    fn atk_text_get_character_count(text: Widget) -> i32;
    fn atk_object_get_name(object: Widget) -> *const c_char;
}

unsafe fn until(ready: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(8);
    while !ready() {
        assert!(Instant::now() < end, "GTK did not publish the expected reader state");
        if g_main_context_iteration(ptr::null_mut(), 0) == 0 { std::thread::sleep(Duration::from_millis(2)); }
    }
}

unsafe fn pictures(reader: Widget) -> usize {
    unsafe extern "C" fn child(w: Widget, data: Widget) {
        let name = atk_object_get_name(gtk_widget_get_accessible(w));
        if !name.is_null() && CStr::from_ptr(name) == c"Badge" { *data.cast::<usize>() += 1; }
    }
    let mut count = 0usize;
    gtk_container_foreach(reader, child, ptr::from_mut(&mut count).cast());
    count
}

#[test]
#[ignore = "requires a private GTK display"]
fn restored_account_rejects_a_queued_foreign_reader_and_wrong_source_pixels() {
    let original = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::restored_account_rejects_a_queued_foreign_reader_and_wrong_source_pixels"), &original) { return; }
    original.populate();
    original.exec(c"UPDATE message_parts SET mime_type='multipart/related',data=NULL,data_location=0,
            header=CAST('From: Buoy <buoy@example.invalid>' || char(13,10) ||
            'To: Ada <a@example.invalid>, Bo <b@example.invalid>, Cy <c@example.invalid>' || char(13,10) ||
            'Cc: Di <d@example.invalid>, Eli <e@example.invalid>, Fay <f@example.invalid>' || char(13,10) AS BLOB) WHERE id=20;
        INSERT INTO message_parts VALUES
        (21,20,20,'text/html',NULL,'8bit','utf-8',1,CAST('<p>Original account</p><img src=cid:badge@local alt=Badge>' AS BLOB),0,NULL,NULL),
        (22,20,20,'image/png',NULL,'base64',NULL,1,CAST('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOQD9zzHwAD6wIsXbn0GAAAAABJRU5ErkJggg==' AS BLOB),1,NULL,'<badge@local>');");
    let other = Fixture::new();
    let profile = original.path();
    fs::copy(&profile, other.path()).unwrap(); // Distinct inode, same folder, row, parts and CID.
    other.exec(c"UPDATE message_parts SET data=CAST('<p>Foreign account</p><img src=cid:badge@local alt=Badge>' AS BLOB) WHERE id=21;
        UPDATE message_parts SET header=CAST('From: Other <other@example.invalid>' || char(13,10) || 'To: Wrong <wrong@example.invalid>' || char(13,10) AS BLOB) WHERE id=20;");
    let saved = profile.with_extension("original");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        gtk_window_set_default_size(root, 1100, 580);
        let mut w = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        connect(w.column, c"size-allocate", crate::linux::allocated as *const (), data);
        w.details.connect(data);
        w.async_reader.connect(data).unwrap();
        w.present(root);
        fs::rename(&profile, &saved).unwrap();
        fs::rename(other.path(), &profile).unwrap();
        assert!(w.open_row(0)); // Cold worker can open only the other physical account.
        let stale = w.app.borrow().reader_header_key().unwrap();
        let mut wake = libc::pollfd { fd: w.async_reader.rx.as_raw_fd(), events: libc::POLLIN, revents: 0 };
        let end = Instant::now() + Duration::from_secs(8);
        loop {
            let remaining = end.saturating_duration_since(Instant::now()).as_millis() as i32;
            let n = libc::poll(&mut wake, 1, remaining);
            if n < 0 && remaining > 0 && std::io::Error::last_os_error().kind() == ErrorKind::Interrupted { continue; }
            assert_eq!(n, 1);
            break;
        }
        assert_ne!(wake.revents & libc::POLLIN, 0); // Do not consume or dispatch the datagram.
        fs::rename(&profile, other.path()).unwrap();
        fs::rename(&saved, &profile).unwrap();
        until(|| w.app.borrow().reader_owns_status);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(w.status)).to_bytes(), crate::store::ACCOUNT_FILE_CHANGED.as_bytes());
        assert_eq!(atk_text_get_character_count(gtk_widget_get_accessible(w.reader)), 0);
        assert_eq!(w.app.borrow().reader_header_key(), Some(stale));
        assert!(w.app.borrow().drawn_reply().is_none());
        assert_eq!(w.details.recipient_labels(), (c"", c""));
        assert!(!w.async_reader.needs_paint(stale) && pictures(w.reader) == 0);

        assert!(w.open_row(0));
        assert_eq!(w.details.recipient_labels(), (c"", c"")); // new visit, no accepted envelope yet
        let requested = w.app.borrow().reader_header_key();
        until(|| w.app.borrow().body_text().contains("Original account"));
        assert_eq!(w.app.borrow().reader_header_key(), requested);
        let ids = crate::linux::captions::catalogs();
        let full = crate::catalog::reader_to(ids, "Ada, Bo, Cy, Di, Eli");
        let tail = format!("{}1", crate::catalog::StockLabel::ReaderExtraPrefix.label(ids));
        let (names, count) = w.details.recipient_labels();
        assert_eq!(names.to_str().unwrap(), full);
        assert_eq!(count.to_str().unwrap(), tail); // total includes Cc, displayed names capped at five
        let key = w.app.borrow().reader_header_key().unwrap();
        assert!(w.inline_cids.matches(w.reader, Some(key)));
        let buffer = gtk_text_view_get_buffer(w.reader);
        g_signal_emit_by_name(w.reader, c"select-all".as_ptr(), 1i32);
        assert_ne!(gtk_text_buffer_get_has_selection(buffer), 0);
        // Same published key, same named slot, real local decoded pixels, wrong
        // account. Exercise the mounted batch consumer before receiving the
        // normal after-paint batch from our one worker.
        let mut images = Vec::new();
        let db = crate::store::Store::open(&other.path()).unwrap();
        let (_, plan) = db.read_scene_with_cids(1, 10).unwrap();
        db.read_cids(plan.unwrap(), || true, |cid, encoding, wire| {
            let png = crate::body_decode::transfer(encoding, Cow::Borrowed(wire)).unwrap();
            images.push((cid.to_owned(), crate::linux::reader_text::decode_inline_png(&png).unwrap()));
        }).unwrap();
        assert_eq!(images.len(), 1);
        w.inline_cids.attach(&w, CidResult { request: key, images, source: Arc::new(fs::File::open(other.path()).unwrap()) });
        assert_eq!(pictures(w.reader), 0);
        until(|| pictures(w.reader) == 1); // Only the physical original's worker batch is admitted.
        assert_eq!(gtk_text_view_get_buffer(w.reader), buffer);
        assert_ne!(gtk_text_buffer_get_has_selection(buffer), 0);
        assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        // Width changes only reproject this visit: no cropped numeric badge, stale
        // accessible text, replacement body, or lost selection on recovery.
        for (width, expected_name, expected_tail) in [
            (1, crate::catalog::reader_to(ids, "Ada"), ""),
            (0, String::new(), ""),
            (2048, full.clone(), tail.as_str()),
        ] {
            w.details.update_recipients_at(&w.app.borrow(), true, width);
            let (name, count) = w.details.recipient_labels();
            assert_eq!(name.to_str().unwrap(), expected_name);
            assert_eq!(count.to_str().unwrap(), expected_tail);
            assert_eq!(gtk_text_view_get_buffer(w.reader), buffer);
            assert_ne!(gtk_text_buffer_get_has_selection(buffer), 0);
            assert_eq!(w.app.borrow().reader_header_key(), Some(key));
        }
        w.details.update_recipients(&w.app.borrow(), false);
        assert!(w.details.recipient_labels().0.to_str().unwrap().contains("a@example.invalid"));
        assert_ne!(gtk_text_buffer_get_has_selection(buffer), 0);
        assert!(w.app.borrow_mut().select_folder(2));
        w.publish_messages(None);
        assert_eq!(w.details.recipient_labels(), (c"", c""));
        w.inline_cids.retire();
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}
