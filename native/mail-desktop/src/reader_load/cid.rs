//! Deferred, local-only CID image reads. A single worker owns both this Store and its plan.
use super::{Opened, Paint, ReadRequest, ReadResult, ReaderLoader, Shared};
mod gate;
#[cfg(windows)]
mod wic;
#[cfg(windows)]
use wic::InlineRaster;
#[cfg(target_os = "linux")]
use smallthingz_native_ui::mail::linux::reader_body::{decode_inline_png, InlineRaster};
use std::{borrow::Cow, path::Path};

pub(crate) struct CidResult {
    pub request: ReadRequest,
    pub source: std::sync::Arc<std::fs::File>,
    pub images: Vec<(String, InlineRaster)>,
}

impl ReaderLoader {
    /// Consume a single native wake atomically. An old wake may have no result.
    pub fn take_events(&self) -> (Option<ReadResult>, Option<CidResult>) {
        let mut state = self.shared.lock();
        state.wake_queued = false;
        (Self::deliver_body(&mut state), state.images.take())
    }
    pub fn needs_paint(&self, key: ReadRequest) -> bool {
        self.shared.lock().phase == Some((key, Paint::WaitingForFrame))
    }
    /// Only call after painting the matching mapped GTK or RichEdit body.
    pub fn ack_painted(&self, key: ReadRequest) {
        self.resolve_frame(key, Some((key, Paint::Painted)));
    }
    /// A rejected import has no frame to acknowledge. Only retire its own plan,
    /// never a newer selection or a worker that already received its frame.
    pub fn abandon_paint(&self, key: ReadRequest) {
        self.resolve_frame(key, None);
    }
    fn resolve_frame(&self, key: ReadRequest, next: Option<(ReadRequest, Paint)>) {
        let mut state = self.shared.lock();
        if state.phase == Some((key, Paint::WaitingForFrame)) {
            state.phase = next;
            self.shared.changed.notify_one();
        }
    }
}

pub(super) fn run(shared: &Shared, path: &Path) {
    shared.drive(&mut None, Opened::witness, |slot, key| {
        Opened::read_current(slot, path, |store| {
            let (doc, plan, metadata) = store.read_scene_with_cids_while(key.folder, key.id, || shared.check_active())?;
            let reply = shared.hint_if_active(|| {
                store.direct_reply(key.folder, key.id, false).ok().flatten()
                    .map(|pair| crate::reply::Offer::new(key, pair))
            });
            Ok((doc, reply, metadata, plan))
        })
    }, |slot, key, plan| {
        let Some(opened) = slot.as_ref() else { return };
        let live = || shared.lock().phase == Some((key, Paint::Painted));
        if !live() { return; }
        if !opened.current(path) { *slot = None; return; }
        let mut images = Vec::new();
        let mut remaining_wire = 256 * 1024usize;
        let read = opened.store.read_cids(plan, || live() && opened.current(path), |cid, encoding, wire| {
            if !live() || images.len() >= 4 || wire.len() > (128 * 1024).min(remaining_wire) { return; }
            remaining_wire -= wire.len();
            if images.iter().any(|(known, _): &(String, InlineRaster)| known == cid) { return; }
            let Ok(png) = crate::body_decode::transfer(encoding, Cow::Borrowed(wire)) else { return };
            if png.len() > 128 * 1024 || !live() { return; }
            let Some(_size) = gate::png_size(&png) else { return };
            #[cfg(target_os = "linux")]
            let decoded = decode_inline_png(&png);
            #[cfg(windows)]
            let decoded = wic::prepare(png, _size, live);
            if let Some(image) = decoded {
                images.push((cid.to_owned(), image));
            }
        });
        // All payloads are discarded if the closing snapshot/revision check failed.
        if !opened.current(path) { *slot = None; return; }
        if read.is_err() || images.is_empty() { return; }
        let mut state = shared.lock();
        if state.phase != Some((key, Paint::Painted)) { return; }
        state.images = Some(CidResult { request: key, source: opened.file.clone(), images });
        shared.post(state);
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::super::tests::{next, req};
    use mail_reader_document::ReaderDocument;
    use std::sync::{Arc, mpsc};

    #[test]
    fn image_source_waits_for_delivered_matching_frame_and_retires_replaced_plans() {
        let (woken, wakes) = mpsc::channel();
        let mut loader = ReaderLoader::new("not-a-profile".into(), move || woken.send(()).unwrap());
        let shared = Arc::clone(&loader.shared);
        let (opened, opens) = mpsc::channel();
        loader.worker = Some(std::thread::spawn(move || shared.drive(&mut (), |_| None, |_, key| {
            Ok((ReaderDocument::from_plain("body"), None, Default::default(), (key.generation != 5).then_some(key)))
        }, |_, key, plan| {
            assert_eq!(plan, key);
            opened.send(key).unwrap();
        })));
        let first = req(10);
        loader.request(first).unwrap();
        next(&wakes);
        loader.ack_painted(first); // queued but not delivered
        let (body, images) = loader.take_events();
        assert_eq!(body.unwrap().request, first);
        assert!(images.is_none() && loader.needs_paint(first));
        let second = ReadRequest { generation: 2, ..first };
        loader.request(second).unwrap();
        next(&wakes);
        loader.ack_painted(first); // late frame for the former selection of the very same ID
        assert_eq!(loader.take_events().0.unwrap().request, second);
        loader.abandon_paint(first);
        assert!(loader.needs_paint(second));
        loader.abandon_paint(second);
        assert!(!loader.needs_paint(second));
        assert!(opens.try_recv().is_err());
        loader.ack_painted(second);
        let live = ReadRequest { generation: 3, ..first };
        loader.request(live).unwrap();
        next(&wakes);
        assert!(loader.take_events().0.is_some() && loader.needs_paint(live));
        assert!(opens.try_recv().is_err());
        loader.ack_painted(live);
        loader.abandon_paint(live); // cannot withdraw an acknowledged frame
        assert_eq!(next(&opens), live);
        loader.ack_painted(live); // idempotent
        let plain = ReadRequest { generation: 5, ..first };
        loader.request(plain).unwrap();
        next(&wakes);
        assert_eq!(loader.take_events().0.unwrap().request, plain);
        assert!(!loader.needs_paint(plain));
        loader.ack_painted(plain);
        let closing = ReadRequest { generation: 4, ..first };
        loader.request(closing).unwrap();
        next(&wakes);
        assert!(loader.take_events().0.is_some() && loader.needs_paint(closing));
        let thread = loader.worker.take().unwrap();
        drop(loader);
        thread.join().unwrap();
        assert!(opens.try_recv().is_err() && wakes.try_recv().is_err());
    }

    #[cfg(unix)] // Windows SQLite holds the open database against replacement.
    #[test]
    fn replaced_profile_during_unillustrated_read_discards_body_and_releases_retired_handle() {
        let f = crate::tests::Fixture::new();
        f.populate();
        let next = crate::tests::Fixture::new();
        next.populate();
        next.exec(c"UPDATE message_parts SET data=CAST('Replacement body' AS BLOB) WHERE id=20");
        let path = f.path();
        let mut opened = None;
        let stale = Opened::read_current(&mut opened, &path, |s| {
            let (body, plan) = s.read_scene_with_cids(1, 10)?;
            assert!(plan.is_none());
            std::fs::rename(next.path(), &path).unwrap();
            Ok(body)
        });
        assert!(stale.is_err() && opened.is_none());
        let (body, plan) = Opened::read_current(&mut opened, &path, |s| s.read_scene_with_cids(1, 10)).unwrap();
        assert!(plan.is_none() && body.text.contains("Replacement body"));
        std::fs::remove_file(&path).unwrap();
        assert!(Opened::read_current(&mut opened, &path, |_| Ok(())).is_err());
        assert!(opened.is_none());
        assert!(Opened::read_current(&mut opened, &path, |_| Ok(())).is_err());
    }

    #[test]
    fn known_local_png_exposes_body_first_then_one_decoded_asset_for_both_cid_slots() {
        let f = crate::tests::Fixture::new();
        f.populate_inline_png();
        let (woken, wakes) = mpsc::channel();
        let mut loader = ReaderLoader::new(f.path(), move || woken.send(()).unwrap());
        let mut app = crate::App::open(&f.path());
        let key = app.begin_reader(10).unwrap();
        loader.request(key).unwrap();
        next(&wakes);
        let (body, batch) = loader.take_events();
        let body = body.unwrap();
        let doc = body.scene.as_ref().unwrap();
        assert!(doc.text.contains("Notice") && doc.text.contains("Badge"));
        assert_eq!(doc.inline_cids.len(), 2);
        assert!(app.finish_reader(body));
        assert!(batch.is_none() && loader.needs_paint(key));
        loader.ack_painted(key);
        next(&wakes);
        let (body, batch) = loader.take_events();
        assert!(body.is_none()); // no replacement text or resulting selection reset
        let batch = batch.unwrap();
        assert_eq!(batch.request, key);
        assert!(app.accepts_inline_batch(&batch));
        // Same IDs, same successful body/CID slots, and even byte-identical SQLite
        // contents do not authorize attaching a batch from a different file.
        let other = crate::tests::Fixture::new();
        std::fs::copy(f.path(), other.path()).unwrap();
        let mut impostor = crate::App::open(&other.path());
        impostor.select_message(10);
        assert!(impostor.accepts_inline_cids(key));
        assert!(!impostor.accepts_inline_batch(&batch));
        assert_eq!(batch.images.len(), 1);
        assert_eq!(batch.images[0].0, "badge@example.invalid");
        let thread = loader.worker.take().unwrap();
        drop(loader);
        thread.join().unwrap();
        assert!(wakes.try_recv().is_err());
    }
}
