//! Admit offline pixels only after the selected text window has drawn a completed frame.
use super::{gtk::{self, Widget}, reader_text::{self, BodySlots}, Window};
use crate::{reader_image_slots, reader_load::{CidResult, ReadRequest}};
use mail_reader_document::ReaderDocument;
use std::{cell::{Cell, RefCell}, ffi::{c_int, c_ulong, c_void, CStr}, rc::Rc};

unsafe extern "C" {
    fn gtk_widget_get_mapped(view: Widget) -> c_int;
    fn gtk_window_close(window: Widget);
    fn gtk_widget_get_frame_clock(view: Widget) -> Widget;
    fn gtk_text_view_get_window(view: Widget, kind: c_int) -> Widget;
    fn gtk_cairo_should_draw_window(cr: Widget, window: Widget) -> c_int;
    fn gdk_frame_clock_get_frame_counter(clock: Widget) -> i64;
    fn g_signal_handler_disconnect(object: Widget, id: c_ulong);
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
}

// The boxed window outlives its subscriptions. Hold the emitting object while
// subscribed; the root destroy handler retires signals before freeing the box.
struct Signal { object: Widget, id: c_ulong }
impl Signal {
    unsafe fn new(object: Widget, name: &CStr, cb: *const (), window: &Window, after: bool) -> Option<Self> {
        unsafe {
            let id = gtk::g_signal_connect_data(object, name.as_ptr(),
                std::mem::transmute::<*const (), unsafe extern "C" fn()>(cb),
                (window as *const Window).cast_mut().cast(), None, u32::from(after));
            (id != 0).then(|| Self { object: g_object_ref(object), id })
        }
    }
}
impl Drop for Signal {
    fn drop(&mut self) {
        unsafe { g_signal_handler_disconnect(self.object, self.id); g_object_unref(self.object); }
    }
}

struct Watches {
    _draw: Signal,
    _unmap: Signal,
    frame: Option<(Signal,i64)>,
}
struct Bound {
    req: ReadRequest,
    slots: BodySlots,
    watch: RefCell<Option<Watches>>,
}
// A pin protects lifetime, not parenting. GTK3 requires the child to stay
// parented until add_child_at_anchor returns. Defer both app-owned paths
// that can detach it; raw external destroy/unparent is not a supported hook.
struct HeldView(Widget);
impl Drop for HeldView {
    fn drop(&mut self) { unsafe { g_object_unref(self.0); } }
}
#[derive(Default, Clone, Copy)]
struct Deferred {
    close: bool,
    publish: bool,
    finished: Option<ReadRequest>,
}
#[derive(Default)]
pub(super) struct Presentation {
    bound: RefCell<Option<Rc<Bound>>>,
    inserting: Cell<Option<Deferred>>,
}

pub(super) unsafe extern "C" fn defer_close(_: Widget, _: Widget, data: Widget) -> c_int {
    let w = unsafe { &*data.cast::<Window>() };
    let gate = &w.inline_cids.inserting;
    let Some(mut pending) = gate.get() else { return 0 };
    pending.close = true;
    gate.set(Some(pending));
    1
}

impl Presentation {
    pub(super) fn defer_publication(&self, finished: Option<ReadRequest>) -> bool {
        let Some(mut pending) = self.inserting.get() else { return false };
        pending.publish = true;
        pending.finished = finished.or(pending.finished);
        self.inserting.set(Some(pending));
        true
    }
    pub(super) fn shutdown(&self) {
        self.inserting.take();
        self.retire();
    }
    fn current(&self) -> Option<Rc<Bound>> { self.bound.borrow().clone() }
    pub(super) fn retire(&self) -> bool {
        let bound = self.bound.borrow_mut().take();
        if let Some(bound) = bound {
            let old = bound.watch.borrow_mut().take();
            drop(old);
            true
        } else { false }
    }
    pub(super) unsafe fn matches(&self, view: Widget, req: Option<ReadRequest>) -> bool {
        self.bound.borrow().as_ref().is_some_and(|b| Some(b.req) == req && unsafe { b.slots.is_current(view) })
    }

    pub(super) unsafe fn bind(&self, w: &Window, req: ReadRequest, doc: &ReaderDocument,
        cells: [Option<reader_image_slots::Cell<'_>>; reader_image_slots::MAX_CELLS]) {
        self.retire();
        unsafe {
            let markers = cells.into_iter().flatten().map(|cell| cell.at);
            let slots = reader_text::set_with_slots(w.reader, &doc.text, &doc.spans, markers);
            if !slots.is_current(w.reader) { w.async_reader.abandon_paint(req); return; }
            let Some(draw) = Signal::new(w.reader, c"draw", drawn as *const (), w, true) else { w.async_reader.abandon_paint(req); return };
            let Some(unmap) = Signal::new(w.reader, c"unmap", unmapped as *const (), w, false) else { w.async_reader.abandon_paint(req); return };
            self.bound.replace(Some(Rc::new(Bound { req, slots,
                watch: RefCell::new(Some(Watches { _draw: draw, _unmap: unmap, frame: None })) })));
        }
    }

    pub(super) unsafe fn attach(&self, w: &Window, result: CidResult) {
        if self.inserting.get().is_some() { return; }
        let Some(b) = self.current().filter(|b| b.req == result.request) else { return };
        let (visit, publication, targets) = {
            let Ok(app) = w.app.try_borrow() else { return };
            let Some(visit) = app.drawn_reader_visit() else { return };
            let Some(cells) = reader_image_slots::plan(&app.reader) else { return };
            let targets = cells.map(|cell| {
                let cell = cell?;
                let image = result.images.iter().position(|(id, _)| id.as_str() == cell.cid)?;
                Some((image, cell.at, cell.at + 1 + cell.label.len()))
            });
            (visit, app.body_publication, targets)
        };
        let view = HeldView(unsafe { g_object_ref(w.reader) });
        let root = unsafe { w.root() };
        for (decoded, (_, image)) in result.images.iter().enumerate() {
            // Keep the existing native attachment order and share one decoded image
            // allocation across repeated occurrences of the same key.
            for &(_, at, end) in targets.iter().flatten().filter(|(index, _, _)| *index == decoded) {
                // Never hold the app or presentation borrow across GTK/ATK.
                // A previous child can retire even a same-key, same-buffer visit.
                if !self.current().is_some_and(|active| Rc::ptr_eq(&active, &b)) { return; }
                let name = {
                    let Ok(app) = w.app.try_borrow() else { return };
                    if app.body_publication != publication || app.drawn_reader_visit().as_ref() != Some(&visit)
                        || !app.accepts_inline_batch(&result) { return; }
                    let Some(alt) = reader_image_slots::caption(&app.reader.text, at, end) else { return };
                    gtk::cstring(alt)
                };
                if !unsafe { b.slots.is_current(view.0) } { return; }
                self.inserting.set(Some(Deferred::default()));
                unsafe { b.slots.attach(view.0, at, &name, image) };
                let Some(pending) = self.inserting.take() else { return };
                if unsafe { gtk::gtk_widget_get_toplevel(view.0) } != root { return; }
                if pending.publish {
                    let finished = pending.finished.filter(|r| w.app.borrow().reader_header_key() == Some(*r));
                    unsafe { w.publish_body_for(finished) };
                }
                if pending.close {
                    // Re-enter the normal close path, including any new draft veto.
                    if unsafe { gtk::gtk_widget_get_toplevel(view.0) } == root {
                        unsafe { gtk_window_close(root) };
                    }
                    return;
                }
            }
        }
    }
}
unsafe extern "C" fn drawn(view: Widget, cr: Widget, data: *mut c_void) -> c_int {
    unsafe {
        let w = &*data.cast::<Window>();
        let Some(b) = w.inline_cids.current() else { return 0 };
        if gtk_widget_get_mapped(view) == 0 || !b.slots.is_current(view) { return 0; }
        const GTK_TEXT_WINDOW_TEXT: c_int = 2;
        let window = gtk_text_view_get_window(view, GTK_TEXT_WINDOW_TEXT);
        if window.is_null() || gtk_cairo_should_draw_window(cr, window) == 0 { return 0; }
        let clock = gtk_widget_get_frame_clock(view);
        if clock.is_null() { return 0; }
        let counter = gdk_frame_clock_get_frame_counter(clock);
        let mut watching = b.watch.borrow_mut();
        if let Some(watch) = watching.as_mut() {
            if watch.frame.as_ref().is_some_and(|(s, n)| s.object == clock && *n == counter) { return 0; }
            let Some(signal) = Signal::new(clock, c"after-paint", painted as *const (), w, true) else {
                drop(watching);
                let old = b.watch.borrow_mut().take();
                drop(old);
                w.async_reader.abandon_paint(b.req);
                return 0;
            };
            watch.frame = Some((signal, counter));
        }
        0
    }
}

unsafe extern "C" fn unmapped(_: Widget, data: *mut c_void) {
    let w = unsafe { &*data.cast::<Window>() };
    if let Some(b) = w.inline_cids.current() {
        let frame = b.watch.borrow_mut().as_mut().and_then(|watch| watch.frame.take());
        drop(frame);
    }
}

unsafe extern "C" fn painted(clock: Widget, data: *mut c_void) {
    unsafe {
        let w = &*data.cast::<Window>();
        let Some(b) = w.inline_cids.current() else { return };
        let frame = b.watch.borrow_mut().as_mut().and_then(|watch| watch.frame.take());
        let Some((subscription, counter)) = frame else { return };
        let is_current_frame = subscription.object == clock
            && counter == gdk_frame_clock_get_frame_counter(clock)
            && gtk_widget_get_frame_clock(w.reader) == clock;
        drop(subscription);
        if !is_current_frame || gtk_widget_get_mapped(w.reader) == 0 || !b.slots.is_current(w.reader) { return; }
        // Check source metadata after paint; the worker alone can read image bytes.
        let watch = b.watch.borrow_mut().take();
        drop(watch);
        if w.app.borrow().accepts_inline_cids(b.req) { w.async_reader.ack_painted(b.req); }
        else { w.async_reader.abandon_paint(b.req); }
    }
}
