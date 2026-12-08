//! Admit offline pixels only after the selected text window has drawn a completed frame.
use super::{gtk::{self, Widget}, reader_text::{self, BodySlots}, Window};
use crate::reader_load::{CidResult, ReadRequest};
use mail_reader_document::ReaderDocument;
use std::{cell::RefCell, ffi::{c_int, c_ulong, c_void, CStr}, rc::Rc};

unsafe extern "C" {
    fn gtk_widget_get_mapped(view: Widget) -> c_int;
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
#[derive(Default)]
pub(super) struct Presentation(RefCell<Option<Rc<Bound>>>);

impl Presentation {
    fn current(&self) -> Option<Rc<Bound>> { self.0.borrow().clone() }
    pub(super) fn retire(&self) -> bool {
        let bound = self.0.borrow_mut().take();
        if let Some(bound) = bound {
            let old = bound.watch.borrow_mut().take();
            drop(old);
            true
        } else { false }
    }
    pub(super) unsafe fn matches(&self, view: Widget, req: Option<ReadRequest>) -> bool {
        self.0.borrow().as_ref().is_some_and(|b| Some(b.req) == req && unsafe { b.slots.is_current(view) })
    }

    pub(super) unsafe fn bind(&self, w: &Window, req: ReadRequest, doc: &ReaderDocument) {
        self.retire();
        unsafe {
            let slots = reader_text::set_with_slots(w.reader, &doc.text, &doc.spans, doc.inline_cids.iter().map(|s| s.at));
            if !slots.is_current(w.reader) { w.async_reader.abandon_paint(req); return; }
            let Some(draw) = Signal::new(w.reader, c"draw", drawn as *const (), w, true) else { w.async_reader.abandon_paint(req); return };
            let Some(unmap) = Signal::new(w.reader, c"unmap", unmapped as *const (), w, false) else { w.async_reader.abandon_paint(req); return };
            self.0.replace(Some(Rc::new(Bound { req, slots,
                watch: RefCell::new(Some(Watches { _draw: draw, _unmap: unmap, frame: None })) })));
        }
    }

    pub(super) unsafe fn attach(&self, w: &Window, result: CidResult) {
        let Some(b) = self.current().filter(|b| b.req == result.request) else { return };
        let app = w.app.borrow();
        if !unsafe { b.slots.is_current(w.reader) } || !app.accepts_inline_batch(&result) { return; }
        for (cid, image) in &result.images {
            // Repeated occurrences of one CID share a single decoded allocation.
            for slot in app.reader.inline_cids.iter().filter(|s| &s.cid == cid) {
                if let Some(alt) = caption_at(&app.reader.text, slot.at, slot.label_end) {
                    unsafe { b.slots.attach(w.reader, slot.at, &gtk::cstring(alt), image) };
                }
            }
        }
    }
}
fn caption_at(text: &str, at: usize, end: usize) -> Option<&str> {
    if text.as_bytes().get(at) != Some(&b' ') { return None; }
    text.get(at + 1..end).filter(|s| !s.is_empty())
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

#[cfg(test)]
mod tests {
    use super::caption_at;
    #[test]
    fn caption_byte_indexes_preserve_rtl_non_bmp_and_adjacent_text() {
        let s = "קישור 📨  חלון 123|🖼️";
        let at = s.find(" חלון").unwrap();
        let end = s.find('|').unwrap();
        assert_eq!(caption_at(s, at, end), Some("חלון 123"));
        assert_eq!(caption_at(s, at, end+2), None); // inside the four-byte emoji
        assert_eq!(caption_at(s, at, at+1), None);
        assert_eq!(caption_at(s, 1, end), None);
        assert_eq!(caption_at(s, usize::MAX, end), None);
    }
}
