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
    exercise_worker_batch(original, false);
}

#[test]
#[ignore = "requires a private GTK display"]
fn parenting_first_picture_defers_buffer_replacement_and_close() {
    let original = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::parenting_first_picture_defers_buffer_replacement_and_close"), &original) { return; }
    exercise_worker_batch(original, true);
}

#[test]
#[ignore = "requires a private GTK display"]
fn unmountable_image_cells_keep_the_normal_text_and_link_scene() {
    use crate::linux::reader_text::Iter;
    use mail_reader_document::ReaderLink;
    use std::mem::MaybeUninit;

    unsafe extern "C" {
        fn gtk_text_buffer_get_bounds(buffer: Widget, start: *mut Iter, end: *mut Iter);
        fn gtk_text_buffer_get_text(buffer: Widget, start: *const Iter, end: *const Iter, include_hidden: i32) -> *mut c_char;
        fn g_free(p: Widget);
    }

    let fixture = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::unmountable_image_cells_keep_the_normal_text_and_link_scene"), &fixture) { return; }
    fixture.populate_inline_png();
    let profile = fixture.path();
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut w = Box::new(Window::new(App::open(&profile), root, AsyncReader::new(&profile).unwrap()));
        let data = ptr::from_mut(&mut *w).cast();
        w.async_reader.connect(data).unwrap();
        w.present(root);

        for linked in [false, true] {
            assert!(w.open_row(0));
            let req = w.app.borrow().reader_header_key().unwrap();
            // Hold the genuine local worker publication at the adapter
            // boundary, then supply a synthetic projection the producer would
            // normally reject. Do not consume a GTK frame before publication.
            let deadline = Instant::now() + Duration::from_secs(8);
            let mut body = loop {
                if let Some(body) = w.async_reader.loader.borrow().take_events().0 { break body; }
                assert!(Instant::now() < deadline);
                std::thread::sleep(Duration::from_millis(2));
            };
            assert_eq!(body.request, req);
            assert!(w.async_reader.needs_paint(req));
            let doc = body.scene.as_mut().unwrap();
            doc.inline_cids.truncate(1);
            let at = doc.inline_cids[0].at;
            if !linked { doc.inline_cids[0].label_end = at; }
            let link = if linked { at..at + 1 } else { 0..6 }; // a reserved space, or “Notice”
            assert!(doc.text.get(link.clone()).is_some());
            doc.links.push(ReaderLink { start: link.start, end: link.end, target: "https://example.invalid/".into() });
            let expected = doc.text.clone();
            assert!(w.app.borrow_mut().finish_reader(body));
            w.publish_body_for(Some(req));

            assert!(!w.async_reader.needs_paint(req));
            assert!(!w.inline_cids.matches(w.reader, Some(req)));
            assert_eq!(*w.link_hit.scene.borrow(), w.app.borrow().drawn_link_scene());
            assert!(w.link_hit.scene.borrow().is_some());
            assert!(w.app.borrow().offer_reader_link_at(link.start).is_some());
            let buffer = gtk_text_view_get_buffer(w.reader);
            let (mut start, mut end) = (MaybeUninit::<Iter>::uninit(), MaybeUninit::<Iter>::uninit());
            gtk_text_buffer_get_bounds(buffer, start.as_mut_ptr(), end.as_mut_ptr());
            let mounted = gtk_text_buffer_get_text(buffer, start.as_ptr(), end.as_ptr(), 1);
            assert!(!mounted.is_null());
            assert_eq!(CStr::from_ptr(mounted).to_bytes(), expected.as_bytes());
            g_free(mounted.cast());
            assert_eq!(pictures(w.reader), 0);
        }
        w.async_reader.close();
        let pending = w.pending_layout.replace(0);
        if pending != 0 { crate::linux::g_source_remove(pending); }
        gtk_widget_destroy(root);
    }
}

unsafe fn retire_on_first_picture(w: &Window, closes: &Cell<usize>) {
    unsafe extern "C" {
        fn gtk_widget_get_type() -> usize;
        fn gtk_widget_get_parent(widget: Widget) -> Widget;
        fn gdk_event_new(kind: i32) -> Widget;
        fn g_signal_lookup(name: *const c_char, ty: usize) -> u32;
        fn g_signal_add_emission_hook(id: u32, detail: u32,
            hook: unsafe extern "C" fn(Widget, u32, Widget, Widget) -> i32, data: Widget,
            destroy: Option<unsafe extern "C" fn(Widget)>) -> std::ffi::c_ulong;
        fn g_signal_remove_emission_hook(id: u32, hook: std::ffi::c_ulong);
        fn g_value_get_object(value: Widget) -> Widget;
    }
    struct Probe<'a> {
        window: &'a Window, closes: &'a Cell<usize>,
        seen: Cell<bool>, writable: Cell<bool>, deferred: Cell<bool>,
    }
    unsafe extern "C" fn parented(_: Widget, _: u32, values: Widget, data: Widget) -> i32 {
        let probe = &*data.cast::<Probe<'_>>();
        let child = g_value_get_object(values);
        if probe.seen.get() || gtk_widget_get_parent(child) != probe.window.reader { return 1; }
        let accessible = gtk_widget_get_accessible(child);
        if accessible.is_null() { return 1; }
        let name = atk_object_get_name(accessible);
        if !name.is_null() && CStr::from_ptr(name) == c"Badge" && !probe.seen.replace(true) {
            probe.writable.set(probe.window.app.try_borrow_mut().is_ok());
            let w = probe.window;
            let before = gtk_text_view_get_buffer(w.reader);
            w.inline_cids.retire();
            w.publish_body();
            let event = gdk_event_new(0); // GDK_DELETE
            let mut handled = 0i32;
            g_signal_emit_by_name(w.root(), c"delete-event".as_ptr(), event, ptr::from_mut(&mut handled));
            gdk_event_free(event);
            probe.deferred.set(handled != 0 && probe.closes.get() == 0
                && gtk_text_view_get_buffer(w.reader) == before && gtk_widget_get_parent(child) == w.reader);
        }
        1
    }
    struct Hook(u32, std::ffi::c_ulong);
    impl Drop for Hook {
        fn drop(&mut self) { unsafe { g_signal_remove_emission_hook(self.0, self.1); } }
    }
    assert_eq!(w.app.borrow().reader.inline_cids.len(), 2);
    let probe = Probe { window: w, closes, seen: Cell::new(false), writable: Cell::new(false), deferred: Cell::new(false) };
    let id = g_signal_lookup(c"parent-set".as_ptr(), gtk_widget_get_type());
    let hook = g_signal_add_emission_hook(id, 0, parented, ptr::from_ref(&probe).cast_mut().cast(), None);
    assert_ne!(hook, 0);
    let _hook = Hook(id, hook);
    until(|| closes.get() != 0);
    assert!(probe.seen.get() && probe.writable.get() && probe.deferred.get());
    assert_eq!(closes.get(), 1);
    assert_eq!(pictures(w.reader), 0);
    assert!(!w.inline_cids.matches(w.reader, w.app.borrow().reader_header_key()));
}

fn exercise_worker_batch(original: Fixture, retire: bool) {
    unsafe extern "C" fn observe_close(_: Widget, _: Widget, data: Widget) -> i32 {
        let closes = &*data.cast::<Cell<usize>>();
        closes.set(closes.get() + 1);
        1 // Keep the fixture mounted for assertions.
    }
    original.populate();
    original.exec(c"UPDATE message_parts SET mime_type='multipart/related',data=NULL,data_location=0,
            header=CAST('From: Buoy <buoy@example.invalid>' || char(13,10) ||
            'To: Ada <a@example.invalid>, Bo <b@example.invalid>, Cy <c@example.invalid>' || char(13,10) ||
            'Cc: Di <d@example.invalid>, Eli <e@example.invalid>, Fay <f@example.invalid>' || char(13,10) AS BLOB) WHERE id=20;
        INSERT INTO message_parts VALUES
        (21,20,20,'text/html',NULL,'8bit','utf-8',1,CAST('<p>Original account</p><img src=cid:badge@local alt=Badge>' AS BLOB),0,NULL,NULL),
        (22,20,20,'image/png',NULL,'base64',NULL,1,CAST('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOQD9zzHwAD6wIsXbn0GAAAAABJRU5ErkJggg==' AS BLOB),1,NULL,'<badge@local>');");
    if retire {
        original.exec(c"UPDATE message_parts SET data=CAST('<p>Original account</p><img src=cid:badge@local alt=Badge> <img src=cid:badge@local alt=Badge>' AS BLOB) WHERE id=21;");
    }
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
        let closes = Cell::new(0usize);
        if retire {
            w.drafts.connect();
            connect(root, c"delete-event", crate::linux::inline_cids::defer_close as *const (), data);
            connect(root, c"delete-event", observe_close as *const (), ptr::from_ref(&closes).cast_mut().cast());
        }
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
        // Only the physical original's worker batch is admitted.
        let buffer = if retire {
            retire_on_first_picture(&w, &closes);
            let replaced = gtk_text_view_get_buffer(w.reader);
            assert_ne!(replaced, buffer);
            g_signal_emit_by_name(w.reader, c"select-all".as_ptr(), 1i32);
            replaced
        } else {
            until(|| pictures(w.reader) == 1);
            buffer
        };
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
