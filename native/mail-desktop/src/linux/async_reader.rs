//! A worker wakes GTK through a datagram, never through a borrowed window pointer.
use super::{gtk::g_unix_fd_add_full, Window};
use crate::reader_load::{ReadRequest, ReaderLoader};
use std::{
    cell::{Cell, RefCell},
    ffi::c_void,
    io::ErrorKind,
    os::{fd::AsRawFd, unix::net::UnixDatagram},
    path::Path,
};

pub(super) struct AsyncReader {
    rx: UnixDatagram,
    source: Cell<u32>,
    loader: RefCell<ReaderLoader>,
}

impl AsyncReader {
    pub(super) fn new(profile: &Path) -> Result<Self, String> {
        let setup = || {
            "Cannot start the message reader. Close unused applications and reopen Mail.".to_owned()
        };
        let (rx, tx) = UnixDatagram::pair().map_err(|_| setup())?;
        rx.set_nonblocking(true)
            .and_then(|_| tx.set_nonblocking(true))
            .map_err(|_| setup())?;
        let loader = ReaderLoader::new(profile.to_owned(), move || loop {
            match tx.send(&[1]) {
                Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                // WouldBlock means there is already a wake queued.
                _ => break,
            }
        });
        Ok(Self {
            rx,
            source: Cell::new(0),
            loader: RefCell::new(loader),
        })
    }

    pub(super) fn bind_first_profile(&self, profile: &Path) -> Result<(), String> {
        self.loader.try_borrow_mut().map_err(|_| "The message reader is busy.")?.bind_first_profile(profile)
    }

    pub(super) fn replace_profile(&self, profile: &Path) -> Result<(), String> {
        self.loader.try_borrow_mut().map_err(|_| "The message reader is busy.")?.replace_profile(profile);
        Ok(())
    }

    /// The boxed window must outlive this watch; remove it before destroying widgets.
    pub(super) unsafe fn connect(&self, window: *mut c_void) -> Result<(), String> {
        if self.source.get() == 0 {
            let source =
                unsafe { g_unix_fd_add_full(0, self.rx.as_raw_fd(), 1, ready, window, None) };
            if source == 0 {
                return Err("Cannot connect the message reader. Reopen Mail.".into());
            }
            self.source.set(source);
        }
        Ok(())
    }

    pub(super) fn request(&self, request: ReadRequest) -> Result<(), String> {
        if self.source.get() == 0 {
            return Err("Message reader is disconnected. Reopen Mail.".into());
        }
        self.loader.borrow_mut().request(request)
    }
    pub(super) fn needs_paint(&self, req: ReadRequest) -> bool {
        self.loader.borrow().needs_paint(req)
    }
    pub(super) fn ack_painted(&self, req: ReadRequest) {
        self.loader.borrow().ack_painted(req);
    }
    pub(super) fn abandon_paint(&self, req: ReadRequest) {
        // Requests and acknowledgements originate on this GTK thread only.
        let loader = self.loader.borrow();
        if loader.needs_paint(req) { loader.cancel(); }
    }
    pub(super) fn cancel(&self) {
        self.loader.borrow().cancel();
    }
    pub(super) fn close(&self) {
        let source = self.source.replace(0);
        if source != 0 {
            unsafe {
                super::g_source_remove(source);
            }
        }
        self.cancel();
    }
}

impl Drop for AsyncReader {
    fn drop(&mut self) {
        self.close();
    }
}

unsafe extern "C" fn ready(_: i32, _: u32, data: *mut c_void) -> i32 {
    let window = unsafe { &*data.cast::<Window>() };
    let adapter = &window.async_reader;
    loop {
        match adapter.rx.recv(&mut [0]) {
            Ok(_) => continue,
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            _ => break,
        }
    }
    let (body, cids) = adapter.loader.borrow().take_events();
    if let Some(result) = body {
        let req = result.request;
        let offered_slots = result.scene.as_ref().is_ok_and(|doc| !doc.inline_cids.is_empty());
        let (applied, has_slots) = {
            let mut app = window.app.borrow_mut();
            let applied = app.finish_reader(result);
            (applied, applied && !app.reader.inline_cids.is_empty())
        };
        // A result can have a worker-local image plan even though this window
        // rejected its body/source. No GTK frame will acknowledge that plan.
        if offered_slots && !has_slots { adapter.abandon_paint(req); }
        if applied {
            unsafe { window.publish_body_for(Some(req)) };
        }
    }
    if let Some(cids) = cids {
        unsafe { window.inline_cids.attach(window, cids) };
    }
    1
}

#[cfg(test)]
mod tests;
