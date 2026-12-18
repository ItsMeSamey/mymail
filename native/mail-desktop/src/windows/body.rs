//! Wakes the UI thread for a completed reader request. Bodies remain owned by
//! the shared loader: queued window messages never contain a Rust pointer.
use super::api::Hwnd;
use crate::reader_load::{CidResult, ReadRequest, ReadResult, ReaderLoader};
use std::{
    cell::Cell,
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc, Mutex,
    },
};

pub(super) const READY: u32 = 0x8060;
static NEXT_COOKIE: AtomicUsize = AtomicUsize::new(1);

fn next_cookie(counter: &AtomicUsize) -> usize {
    let mut current = counter.load(Ordering::Relaxed);
    while let Some(next) = current.checked_add(1) {
        match counter.compare_exchange_weak(current, next, Ordering::Relaxed, Ordering::Relaxed) {
            Ok(_) => return current,
            Err(observed) => current = observed,
        }
    }
    0 // Exhaustion disables new requests rather than aliasing an old window.
}

#[link(name = "user32")]
unsafe extern "system" {
    fn PostMessageW(h: Hwnd, message: u32, w: usize, l: isize) -> i32;
}

struct Wake {
    window: Mutex<Hwnd>,
    cookie: usize,
    missed: AtomicBool,
}

impl Wake {
    fn post(&self) {
        let window = self.window.lock().unwrap_or_else(|e| e.into_inner());
        // Hold the lock across the nonblocking post. Once retired, a worker
        // cannot post to this HWND, including after handle recycling.
        if *window != 0 && unsafe { PostMessageW(*window, READY, self.cookie, 0) } == 0 {
            self.missed.store(true, Ordering::Release);
        }
    }
}

pub(super) struct Bodies {
    loader: ReaderLoader,
    wake: Arc<Wake>,
    expected: Cell<Option<ReadRequest>>,
}

impl Bodies {
    pub(super) fn new(window: Hwnd, profile: PathBuf) -> Self {
        let cookie = next_cookie(&NEXT_COOKIE);
        let wake = Arc::new(Wake { window: Mutex::new(window), cookie, missed: AtomicBool::new(false) });
        let notify = Arc::clone(&wake);
        let loader = ReaderLoader::new(profile, move || notify.post());
        Self { loader, wake, expected: Cell::new(None) }
    }

    pub(super) fn for_switch(window: Hwnd, profile: PathBuf) -> Result<Self, String> {
        let next = Self::new(window, profile); // lazy; no worker starts during account selection
        if next.wake.cookie == 0 { Err("Message reader is unavailable.".into()) } else { Ok(next) }
    }

    pub(super) fn bind_first_profile(&mut self, profile: &Path) -> Result<(), String> {
        self.loader.bind_first_profile(profile)
    }

    pub(super) fn request(&mut self, request: ReadRequest) -> Result<(), String> {
        if self.wake.cookie == 0 || *self.wake.window.lock().unwrap_or_else(|e| e.into_inner()) == 0 {
            return Err("Message reader is unavailable.".into());
        }
        self.loader.request(request)?;
        self.expected.set(Some(request));
        Ok(())
    }

    pub(super) fn take(&self, cookie: usize) -> (Option<ReadResult>, Option<CidResult>) {
        if cookie == 0 || cookie != self.wake.cookie { return (None, None); }
        self.wake.missed.store(false, Ordering::Release);
        let (body, images) = self.loader.take_events();
        let body = body.filter(|b| {
            let current = self.expected.get() == Some(b.request);
            if !current { self.loader.abandon_paint(b.request); }
            current
        });
        if body.is_some() { self.expected.set(None); }
        (body, images.filter(|_| self.expected.get().is_none()))
    }

    pub(super) fn needs_paint(&self, key: ReadRequest) -> bool {
        self.loader.needs_paint(key)
    }
    pub(super) fn abandon_paint(&self, key: ReadRequest) {
        self.loader.abandon_paint(key);
    }
    pub(super) fn ack_painted(&self, key: ReadRequest) {
        self.loader.ack_painted(key);
    }

    // If the OS queue was full, the next ordinary UI event can drain the
    // stored result without a timer, another worker, or decoding it twice.
    pub(super) fn missed_wake(&self) -> Option<usize> {
        self.wake.missed.load(Ordering::Acquire).then_some(self.wake.cookie)
    }

    pub(super) fn cancel(&self) {
        self.expected.set(None);
        self.loader.cancel();
    }

    pub(super) fn retire(&self) {
        let was_live = {
            let mut window = self.wake.window.lock().unwrap_or_else(|e| e.into_inner());
            std::mem::take(&mut *window) != 0
        };
        if was_live { self.cancel(); }
    }
}

impl Drop for Bodies {
    fn drop(&mut self) { self.retire(); }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exhausted_cookie_space_never_reuses_an_identity() {
        let seq = AtomicUsize::new(usize::MAX - 1);
        assert_eq!(next_cookie(&seq), usize::MAX - 1);
        assert_eq!(next_cookie(&seq), 0);
        assert_eq!(next_cookie(&seq), 0);
    }
}
