//! One lazy, read-only worker per window. Its single pending slot follows the latest selection.
use crate::store::Store;
use mail_reader_document::ReaderDocument;
use std::{fs::File, path::{Path, PathBuf}};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::thread;
#[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
mod cid;
#[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
pub(crate) use cid::CidResult;

#[derive(Clone, Copy, Eq, PartialEq)]
enum Paint { WaitingForDelivery, WaitingForFrame, Painted }


#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct ReadRequest {
    pub generation: u64,
    pub folder: i64,
    pub id: i64,
}

pub(crate) struct ReadResult {
    pub request: ReadRequest,
    /// File held by the checked worker connection, never reopened at delivery.
    pub source: Option<Arc<File>>,
    pub scene: Result<ReaderDocument, String>,
    pub reply: Option<crate::reply::Offer>,
    pub recipients: Option<crate::reader_envelope::CompactRecipients>,
    pub forward: Option<crate::store::ForwardSource>,
}

#[derive(Default)]
struct State {
    pending: Option<ReadRequest>,
    ready: Option<ReadResult>,
    active: bool, // still interested in the read already executing
    // Only set when the selected body produced an eligible storage plan.
    phase: Option<(ReadRequest, Paint)>,
    #[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
    images: Option<CidResult>,
    wake_queued: bool,
    notifying: bool,
    closed: bool,
}

struct Shared {
    state: Mutex<State>,
    changed: Condvar,
    notify: Arc<dyn Fn() + Send + Sync>,
}

impl Shared {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    // Only this worker starts reads. After a replacement, active stays false until
    // run() takes the next job, even when it selects the very same message.
    fn hint_if_active<T>(&self, lookup: impl FnOnce() -> Option<T>) -> Option<T> {
        let active = self.lock().active;
        if active { lookup() } else { None } // No mailbox lock during the query.
    }

    fn check_active(&self) -> Result<(), String> {
        if self.lock().active { Ok(()) } else { Err("The selected message changed.".into()) }
    }

    #[cfg(test)]
    fn run(&self, mut read: impl FnMut(ReadRequest) -> Result<(ReaderDocument, Option<crate::reply::Offer>), String>) {
        self.drive(&mut read, |_| None, |read, req| read(req).map(|(doc, reply)| (doc, reply, Default::default(), None::<()>)), |_, _, _| {});
    }

    fn drive<S, P>(
        &self,
        source: &mut S,
        witness: impl Fn(&S) -> Option<Arc<File>>,
        mut read: impl FnMut(&mut S, ReadRequest) -> Result<(ReaderDocument, Option<crate::reply::Offer>, crate::store::SelectedMetadata, Option<P>), String>,
        mut enrich: impl FnMut(&mut S, ReadRequest, P),
    ) {
        loop {
            let req = {
                let s = self.lock();
                let mut s = self.changed.wait_while(s, |s| !s.closed && s.pending.is_none())
                    .unwrap_or_else(|e| e.into_inner());
                if s.closed { return; }
                s.active = true;
                s.pending.take().unwrap()
            };
            let (scene, reply, metadata, plan, file) = match read(source, req) {
                Ok((doc, reply, metadata, plan)) => (Ok(doc), reply, metadata, plan, witness(source)),
                Err(err) => (Err(err), None, Default::default(), None, None),
            };
            let mut s = self.lock();
            if s.closed { return; }
            if !std::mem::take(&mut s.active) { continue; }
            s.phase = plan.as_ref().map(|_| (req, Paint::WaitingForDelivery));
            s.ready = Some(ReadResult { request: req, source: file, scene, reply, recipients: metadata.recipients, forward: metadata.forward });
            self.post(s);

            if let Some(plan) = plan {
                // A text wake alone is not a paint. A parked plan is worker-local and contains
                // no image payload. Replacement/cancel clears the phase and wakes this wait.
                let s = self.changed.wait_while(self.lock(), |s|
                    matches!(s.phase, Some((key, state)) if key == req && state != Paint::Painted)
                ).unwrap_or_else(|e| e.into_inner());
                let painted = s.phase == Some((req, Paint::Painted));
                drop(s);
                if painted {
                    enrich(source, req, plan);
                    self.lock().phase = None;
                }
            }
        }
    }

    fn post(&self, mut s: MutexGuard<'_, State>) {
        if !s.wake_queued {
            s.wake_queued = true;
            s.notifying = true;
            drop(s);
            let _finish = PostGuard(self);
            (self.notify)();
        }
    }

}

struct PostGuard<'a>(&'a Shared);
impl Drop for PostGuard<'_> {
    fn drop(&mut self) {
        self.0.lock().notifying = false;
        self.0.changed.notify_all();
    }
}

struct Opened {
    store: Store,
    file: Arc<File>,
}

impl Opened {
    fn witness(slot: &Option<Self>) -> Option<Arc<File>> { slot.as_ref().map(|o| Arc::clone(&o.file)) }
    fn current(&self, path: &Path) -> bool {
        crate::draft::reader_source_still_at(&self.file, path).unwrap_or(false)
    }
    fn read_current<T>(
        slot: &mut Option<Self>, path: &Path, read: impl FnOnce(&Store) -> Result<T, String>,
    ) -> Result<T, String> {
        if slot.as_ref().is_some_and(|opened| !opened.current(path)) { *slot = None; }
        if slot.is_none() {
            let file = crate::store::open_file_witness(path).map_err(|_| "Unable to open the mail database.".to_owned())?;
            let opened = Self { store: Store::open(path)?, file: Arc::new(file) };
            opened.store.check_worker_source(&opened.file, path)?;
            *slot = Some(opened);
        }
        let opened = slot.as_ref().unwrap();
        let result = read(&opened.store);
        // Discard the whole result if the source changed during the read.
        if !opened.current(path) {
            *slot = None;
            return Err(crate::store::ACCOUNT_FILE_CHANGED.into());
        }
        result
    }
}

#[cfg(any(test, not(all(feature = "legacy-ui", any(windows, target_os = "linux")))))]
fn run_body(shared: &Shared, path: &Path) {
    shared.drive(&mut None, Opened::witness, |opened, req| Opened::read_current(opened, path, |s| {
        let check = || shared.check_active();
        let (doc, metadata) = s.read_body_with_metadata(req.folder, req.id, check, |part| crate::reader::project_while(part, check))?;
        // This is only a presentation hint. Activation checks the published
        // feed's SQLite revision, open file identity, and exact offered route.
        let reply = shared.hint_if_active(|| {
            s.direct_reply(req.folder, req.id, false).ok().flatten()
                .map(|pair| crate::reply::Offer::new(req, pair))
        });
        Ok((doc, reply, metadata, None::<()>))
    }), |_, _, _| {});
}

pub(crate) struct ReaderLoader {
    profile: PathBuf,
    shared: Arc<Shared>,
    worker: Option<thread::JoinHandle<()>>,
}

impl ReaderLoader {
    /// The notifier only enqueues a payload-free native event; it must not run UI code or wait
    /// for the event thread. A delivery queued before teardown must validate the window incarnation.
    pub fn new(profile: PathBuf, notify: impl Fn() + Send + Sync + 'static) -> Self {
        Self::with_notifier(profile, Arc::new(notify))
    }

    fn with_notifier(profile: PathBuf, notify: Arc<dyn Fn() + Send + Sync>) -> Self {
        Self {
            profile,
            shared: Arc::new(Shared {
                state: Mutex::default(), changed: Condvar::new(), notify,
            }),
            worker: None,
        }
    }

    /// A welcome window may choose its first account before any body or CID request.
    /// Once started, the worker owns its captured path even between selections.
    pub(crate) fn bind_first_profile(&mut self, profile: &Path) -> Result<(), String> {
        if self.worker.is_some() { return Err("The message reader already has a profile.".into()); }
        profile.clone_into(&mut self.profile);
        Ok(())
    }

    /// Retire the complete old queue, including ready bodies and CID state.
    /// The lazy replacement shares only the native wake target.
    pub(crate) fn replace_profile(&mut self, profile: &Path) {
        *self = Self::with_notifier(profile.to_owned(), self.shared.notify.clone());
    }

    pub fn request(&mut self, req: ReadRequest) -> Result<(), String> {
        if self.worker.is_none() {
            let shared = Arc::clone(&self.shared);
            let path = self.profile.clone();
            self.worker = Some(thread::Builder::new().name("mail-reader".into()).spawn(move || {
                // The SQLite handle never crosses threads. Retry a failed open only when another
                // selection is explicitly requested (e.g. after initial account setup).
                #[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
                cid::run(&shared, &path);
                #[cfg(not(all(feature = "legacy-ui", any(windows, target_os = "linux"))))]
                run_body(&shared, &path);
            }).map_err(|_| "Unable to start the message reader.".to_owned())?);
        }
        let old = {
            let mut s = self.shared.lock();
            s.active = false;
            s.phase = None;
            #[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
            { s.images = None; }
            s.pending = Some(req);
            s.ready.take()
        };
        self.shared.changed.notify_one();
        drop(old);
        Ok(())
    }

    /// Called from the native event handler even when a former request was canceled.
    pub fn take(&self) -> Option<ReadResult> {
        let mut s = self.shared.lock();
        s.wake_queued = false;
        Self::deliver_body(&mut s)
    }

    fn deliver_body(s: &mut State) -> Option<ReadResult> {
        let result = s.ready.take()?;
        if s.phase == Some((result.request, Paint::WaitingForDelivery)) {
            s.phase = Some((result.request, Paint::WaitingForFrame));
        }
        Some(result)
    }

    pub fn cancel(&self) {
        let old = {
            let mut s = self.shared.lock();
            s.active = false;
            if s.phase.take().is_some() { self.shared.changed.notify_one(); }
            #[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
            { s.images = None; }
            s.pending = None;
            s.ready.take()
        };
        drop(old);
    }
}

impl Drop for ReaderLoader {
    fn drop(&mut self) {
        let mut s = self.shared.lock();
        s.closed = true;
        s.phase = None;
        #[cfg(all(feature = "legacy-ui", any(windows, target_os = "linux")))]
        { s.images = None; }
        s.pending = None;
        s.active = false;
        let ready = s.ready.take();
        self.shared.changed.notify_all();
        // Close before destroying native handles. Fence only a nonblocking post already in
        // progress; a slow body read is allowed to finish privately and will never notify.
        drop(self.shared.changed.wait_while(s, |s| s.notifying).unwrap_or_else(|e| e.into_inner()));
        drop(ready);
        // Dropping JoinHandle detaches instead of joining on the event thread.
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc::{self, Receiver};
    use std::time::Duration;

    pub(super) fn req(id: i64) -> ReadRequest { ReadRequest { generation: id as u64, folder: 1, id } }

    pub(super) fn next<T>(rx: &Receiver<T>) -> T { rx.recv_timeout(Duration::from_secs(8)).expect("worker signal") }

    #[cfg(unix)] // Replace an open SQLite database atomically at its original pathname.
    #[test]
    fn body_worker_reads_the_reloaded_file_on_the_first_matching_selection() {
        let original = crate::tests::Fixture::new();
        original.populate();
        original.exec(c"UPDATE message_parts SET header=CAST('From: author@example.invalid'||char(13,10)||'To: First <first@example.invalid>'||char(13,10) AS BLOB)");
        let replacement = crate::tests::Fixture::new();
        replacement.populate();
        replacement.exec(c"UPDATE message_parts SET data=CAST('Replacement body.' AS BLOB) WHERE id=20");
        let path = original.path();
        let mut app = crate::App::open(&path);
        let (tx, rx) = mpsc::channel();
        let mut loader = ReaderLoader::new(path.clone(), move || tx.send(()).unwrap());
        let shared = Arc::clone(&loader.shared);
        // Exercise the Windows body worker even on hosts with the GTK CID worker.
        loader.worker = Some(thread::spawn(move || run_body(&shared, &path)));
        let first = app.begin_reader(10).unwrap();
        loader.request(first).unwrap();
        next(&rx);
        assert!(app.finish_reader(loader.take().unwrap()));
        assert_eq!(app.body_text(), "Fixture body.");
        assert!(app.drawn_reply().is_some());
        assert_eq!(app.compact_reader_recipients().unwrap().names(true, "me").collect::<Vec<_>>(), ["First"]);

        loader.request(app.begin_reader(10).unwrap()).unwrap();
        next(&rx); // The worker has queued the successful read; the UI has not consumed it.
        std::fs::rename(replacement.path(), original.path()).unwrap();
        let queued = loader.take().unwrap();
        assert_eq!(queued.scene.as_ref().unwrap().text, "Fixture body.");
        assert!(queued.reply.is_some() && queued.recipients.is_some());
        assert!(app.finish_reader(queued));
        assert!(app.body_text().is_empty() && app.drawn_reply().is_none() && app.compact_reader_recipients().is_none());
        assert_eq!(app.status, crate::AppStatus::Notice("The account database changed. Reopen the intended profile.".into()));
        app.reload();
        let second = app.begin_reader(10).unwrap();
        assert_eq!((first.folder, first.id), (second.folder, second.id));
        loader.request(second).unwrap();
        next(&rx);
        assert!(app.finish_reader(loader.take().unwrap()));
        assert_eq!(app.body_text(), "Replacement body.");
        assert!(app.compact_reader_recipients().is_none());
        let worker = loader.worker.take().unwrap();
        drop(loader);
        worker.join().unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn worker_read_of_exchanged_file_is_not_delivered_after_original_path_returns() {
        let a = crate::tests::Fixture::new();
        a.populate();
        let b = crate::tests::Fixture::new();
        b.populate();
        b.exec(c"UPDATE message_parts SET data=CAST('Other mailbox body' AS BLOB),
            header=CAST('From: other@example.invalid'||char(13,10) AS BLOB) WHERE id=20");
        let path = a.path();
        let saved = path.with_file_name("held-original.db");
        let mut app = crate::App::open(&path);
        let request = app.begin_reader(10).unwrap();
        std::fs::rename(&path, &saved).unwrap();
        std::fs::rename(b.path(), &path).unwrap();
        let (tx, rx) = mpsc::channel();
        let mut loader = ReaderLoader::new(path.clone(), move || tx.send(()).unwrap());
        loader.request(request).unwrap();
        next(&rx);
        let from_b = loader.take().unwrap();
        assert_eq!(from_b.scene.as_ref().unwrap().text, "Other mailbox body");
        assert!(from_b.reply.is_some());
        std::fs::rename(&path, b.path()).unwrap();
        std::fs::rename(&saved, &path).unwrap();
        assert!(app.reader_page_current()); // The old path, row, and UI revision all match A.
        assert!(app.finish_reader(from_b));
        assert!(app.body_text().is_empty() && app.drawn_reply().is_none());
        assert_eq!(app.status.text(&[]), crate::store::ACCOUNT_FILE_CHANGED);

        loader.request(app.begin_reader(10).unwrap()).unwrap();
        next(&rx);
        assert!(app.finish_reader(loader.take().unwrap()));
        assert_eq!(app.body_text(), "Fixture body.");
        let worker = loader.worker.take().unwrap();
        drop(loader);
        worker.join().unwrap();
    }

    #[test]
    fn failed_open_can_recover_and_folder_is_rechecked_in_worker() {
        let fixture = crate::tests::Fixture::new();
        let (tx, rx) = mpsc::channel();
        let welcome = fixture.path().with_extension("missing");
        let mut loader = ReaderLoader::new(welcome.clone(), move || tx.send(()).unwrap());
        loader.bind_first_profile(&fixture.path()).unwrap();
        assert!(loader.worker.is_none());
        loader.request(req(10)).unwrap();
        next(&rx);
        assert!(loader.take().unwrap().scene.is_err());
        assert!(loader.bind_first_profile(&welcome).is_err());
        assert!(!fixture.path().exists());
        fixture.populate();
        loader.request(req(10)).unwrap();
        next(&rx);
        assert!(loader.take().unwrap().scene.unwrap().text.contains("Fixture body."));
        loader.request(ReadRequest { generation: 11, folder: 2, id: 10 }).unwrap();
        next(&rx);
        assert!(loader.take().unwrap().scene.is_err());
        let worker = loader.worker.take().unwrap();
        drop(loader);
        worker.join().unwrap(); // Release fixture file before temp-dir cleanup on Windows.
    }

    #[test]
    fn switching_profiles_retires_an_inflight_worker_before_reading_colliding_ids() {
        let fixture=crate::tests::Fixture::new();
        fixture.populate();
        let (notify,wakes)=mpsc::channel();
        let mut loader=ReaderLoader::new(PathBuf::new(),move || notify.send(()).unwrap());
        let old=loader.shared.clone();
        let (entered,started)=mpsc::channel();
        let (release,blocked)=mpsc::channel();
        let (done,closed)=mpsc::channel();
        loader.worker=Some(thread::spawn(move || {
            old.run(|_| {
                entered.send(()).unwrap();
                next(&blocked);
                Ok((ReaderDocument::from_plain("old account"),None))
            });
            done.send(()).unwrap();
        }));
        loader.request(req(10)).unwrap();
        next(&started);
        loader.replace_profile(&fixture.path());
        assert!(loader.worker.is_none() && loader.take().is_none());
        loader.request(req(10)).unwrap();
        next(&wakes);
        assert_eq!(loader.take().unwrap().scene.unwrap().text,"Fixture body.");
        release.send(()).unwrap();
        next(&closed);
        assert!(wakes.try_recv().is_err() && loader.take().is_none());
        let worker=loader.worker.take().unwrap();
        drop(loader);
        worker.join().unwrap();
    }

    #[test]
    fn unfinished_table_newsletter_never_replaces_newer_selection() {
        let (woken, wake) = mpsc::channel();
        let mut loader = ReaderLoader::new(PathBuf::new(), move || woken.send(()).unwrap());
        let shared = Arc::clone(&loader.shared);
        let (entered, started) = mpsc::channel();
        let (resume, wait) = mpsc::channel();
        let (looked, lookups) = mpsc::channel();
        let rows = "<tr><td>Earlier weekly newsletter</td><td>details</td></tr>".repeat(3300);
        assert!((100 * 1024..250 * 1024).contains(&rows.len()));
        let html = format!("<table>{rows}</table>");
        loader.worker = Some(thread::spawn(move || shared.run(|r| {
            entered.send(r).unwrap();
            next(&wait);
            assert_eq!(shared.check_active().is_ok(), r.generation != 1);
            if r.generation == 1 {
                ReaderDocument::from_html(&html).map_err(str::to_owned)
            } else {
                Ok(ReaderDocument::from_plain("Current selection"))
            }.map(|doc| (doc, shared.hint_if_active(|| { looked.send(r).unwrap(); None })))
        })));
        loader.request(req(1)).unwrap();
        assert_eq!(next(&started), req(1));
        loader.request(req(2)).unwrap();
        loader.cancel();
        loader.request(req(3)).unwrap();
        let last = ReadRequest { id: 1, ..req(4) }; // same message; a new selection generation
        loader.request(last).unwrap();
        resume.send(()).unwrap();
        assert_eq!(next(&started), last);
        assert!(lookups.try_recv().is_err()); // Old body finished, but its metadata query did not run.
        assert!(loader.take().is_none());
        assert!(wake.try_recv().is_err());
        resume.send(()).unwrap();
        next(&wake);
        let result = loader.take().unwrap();
        assert_eq!(next(&lookups), last);
        assert!(lookups.try_recv().is_err());
        assert_eq!(result.request, last);
        assert_eq!(result.scene.unwrap().text, "Current selection");
    }

    #[test]
    fn dropping_while_reading_neither_waits_for_decode_nor_notifies_dead_window() {
        let (woken, wake) = mpsc::channel();
        let mut loader = ReaderLoader::new(PathBuf::new(), move || woken.send(()).unwrap());
        let shared = Arc::clone(&loader.shared);
        let (entered, started) = mpsc::channel();
        let (resume, wait) = mpsc::channel();
        let (exited, exit) = mpsc::channel();
        let (looked, lookups) = mpsc::channel();
        loader.worker = Some(thread::spawn(move || {
            shared.run(|_| {
                entered.send(()).unwrap();
                next(&wait);
                Ok((ReaderDocument::default(), shared.hint_if_active(|| { looked.send(()).unwrap(); None })))
            });
            exited.send(()).unwrap();
        }));
        loader.request(req(1)).unwrap();
        next(&started);
        drop(loader);
        resume.send(()).unwrap();
        next(&exit);
        assert!(lookups.try_recv().is_err());
        assert!(wake.try_recv().is_err());
    }

    #[test]
    fn cancel_without_replacement_skips_the_hint_and_wake() {
        let (woken, wake) = mpsc::channel();
        let mut loader = ReaderLoader::new(PathBuf::new(), move || woken.send(()).unwrap());
        let shared = Arc::clone(&loader.shared);
        let (entered, started) = mpsc::channel();
        let (resume, wait) = mpsc::channel();
        let (finished, done) = mpsc::channel();
        loader.worker = Some(thread::spawn(move || shared.run(|_| {
            entered.send(()).unwrap();
            next(&wait);
            assert!(shared.check_active().is_err()); // First cancel, then drop.
            let hint = shared.hint_if_active(|| panic!("canceled read ran metadata lookup"));
            finished.send(()).unwrap();
            Ok((ReaderDocument::default(), hint))
        })));
        loader.request(req(1)).unwrap();
        next(&started);
        loader.cancel();
        resume.send(()).unwrap();
        next(&done);
        loader.request(req(2)).unwrap();
        next(&started); // The worker has passed the previous request's publication guard.
        assert!(loader.take().is_none());
        assert!(wake.try_recv().is_err());
        let worker = loader.worker.take().unwrap();
        drop(loader);
        resume.send(()).unwrap();
        worker.join().unwrap();
    }
}
