//! Deferred, local-only CID image reads. A single worker owns both this Store and its plan.
use super::{Paint, ReadRequest, ReadResult, ReaderLoader, Shared, Store};
use smallthingz_native_ui::mail::linux::reader_body::{decode_inline_png, InlineRaster};
use std::{borrow::Cow, fs::File, path::Path};

pub(crate) struct CidResult {
    pub request: ReadRequest,
    pub images: Vec<(String, InlineRaster)>,
}

struct Opened {
    store: Store,
    file: File,
}

impl Opened {
    fn current(&self, path: &Path) -> bool {
        crate::draft::still_at(&self.file, path).unwrap_or(false)
    }
    fn read_current<T>(
        slot: &mut Option<Self>, path: &Path, read: impl FnOnce(&Store) -> Result<T, String>,
    ) -> Result<T, String> {
        if slot.is_none() {
            let file = File::open(path).map_err(|_| "Unable to open the mail database.".to_owned())?;
            let opened = Self { store: Store::open(path)?, file };
            if !opened.current(path) { return Err("The account database changed.".into()); }
            *slot = Some(opened);
        }
        let opened = slot.as_ref().unwrap();
        let result = read(&opened.store);
        // One closing check for a retained handle, even for unillustrated mail and read failures.
        if !opened.current(path) {
            *slot = None;
            return Err("The account database changed.".into());
        }
        result
    }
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
    /// Only the after-paint handler for the matching mapped GTK body can call this.
    pub fn ack_painted(&self, key: ReadRequest) {
        let mut state = self.shared.lock();
        if state.phase == Some((key, Paint::WaitingForFrame)) {
            state.phase = Some((key, Paint::Painted));
            self.shared.changed.notify_one();
        }
    }
}

pub(super) fn run(shared: &Shared, path: &Path) {
    shared.drive(&mut None, |slot, key| {
        Opened::read_current(slot, path, |store| {
            let (doc, plan) = store.read_scene_with_cids_while(key.folder, key.id, || shared.check_active())?;
            let reply = shared.hint_if_active(|| {
                store.direct_reply(key.folder, key.id, false).ok().flatten()
                    .map(|pair| crate::reply::Offer::new(key, pair))
            });
            Ok((doc, reply, plan))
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
            if let Some(image) = decode_inline_png(&png) {
                images.push((cid.to_owned(), image));
            }
        });
        // All payloads are discarded if the closing snapshot/revision check failed.
        if !opened.current(path) { *slot = None; return; }
        if read.is_err() || images.is_empty() { return; }
        let mut state = shared.lock();
        if state.phase != Some((key, Paint::Painted)) { return; }
        state.images = Some(CidResult { request: key, images });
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
        loader.worker = Some(std::thread::spawn(move || shared.drive(&mut (), |_, key| {
            Ok((ReaderDocument::from_plain("body"), None, (key.generation != 5).then_some(key)))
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
        assert!(opens.try_recv().is_err());
        loader.cancel();
        loader.ack_painted(second);
        let live = ReadRequest { generation: 3, ..first };
        loader.request(live).unwrap();
        next(&wakes);
        assert!(loader.take_events().0.is_some() && loader.needs_paint(live));
        assert!(opens.try_recv().is_err());
        loader.ack_painted(live);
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
        f.populate();
        f.exec(c"UPDATE message_parts SET mime_type='multipart/related', data=NULL, data_location=0 WHERE id=20;
            INSERT INTO message_parts VALUES
            (21,20,20,'text/html',NULL,'8bit','utf-8',1,CAST('<p>Notice</p><img src=cid:badge@example.invalid alt=Badge><img src=cid:badge@example.invalid alt=Repeat>' AS BLOB),0,NULL,NULL),
            (22,20,20,'image/png',NULL,'base64',NULL,1,CAST('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOQD9zzHwAD6wIsXbn0GAAAAABJRU5ErkJggg==' AS BLOB),1,NULL,'<badge@example.invalid>');");
        let (woken, wakes) = mpsc::channel();
        let mut loader = ReaderLoader::new(f.path(), move || woken.send(()).unwrap());
        let key = req(10);
        loader.request(key).unwrap();
        next(&wakes);
        let (body, batch) = loader.take_events();
        let doc = body.unwrap().scene.unwrap();
        assert!(doc.text.contains("Notice") && doc.text.contains("Badge"));
        assert_eq!(doc.inline_cids.len(), 2);
        assert!(batch.is_none() && loader.needs_paint(key));
        loader.ack_painted(key);
        next(&wakes);
        let (body, batch) = loader.take_events();
        assert!(body.is_none()); // no replacement text or resulting selection reset
        let batch = batch.unwrap();
        assert_eq!(batch.request, key);
        assert_eq!(batch.images.len(), 1);
        assert_eq!(batch.images[0].0, "badge@example.invalid");
        let thread = loader.worker.take().unwrap();
        drop(loader);
        thread.join().unwrap();
        assert!(wakes.try_recv().is_err());
    }
}
