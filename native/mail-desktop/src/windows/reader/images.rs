//! Inline, local-only RichEdit pictures. The worker has already decoded the
//! exact bounded stream with WIC. The UI imports no RTF, HTML, path or URL
//! from an image; TOM replaces only the one reserved space in each caption.
use super::{links, ReaderControl};
use crate::{reader_load::CidResult, windows::{api, Slot}};
use mail_reader_document::ReaderDocument;
use std::{cell::Cell, marker::PhantomData, ptr, rc::Rc};
use ::windows::{
    core::{BSTR, IUnknown, Interface},
    Win32::{
        Foundation::{HWND, LPARAM, POINT, RECT, WPARAM},
        Graphics::Gdi::{GetUpdateRect, InvalidateRect, TA_BASELINE, UpdateWindow},
        System::{Ole::{OleInitialize, OleUninitialize}, Threading::GetCurrentThreadId},
        UI::{
            Controls::{EM_GETFIRSTVISIBLELINE, EM_GETMODIFY, EM_SETMODIFY, EM_SETREADONLY,
                RichEdit::{ITextDocument, ITextRange2, EM_GETOLEINTERFACE, EM_GETSCROLLPOS, tomSelectionIP}},
            HiDpi::GetDpiForWindow, Input::KeyboardAndMouse::GetFocus, Shell::SHCreateMemStream,
            WindowsAndMessaging::{ES_READONLY, GetClientRect, GetParent, GetScrollInfo, GetWindowLongW,
                GetWindowThreadProcessId, GWL_STYLE, IsIconic, IsWindowVisible, PostMessageW, SCROLLINFO,
                SendMessageW, SB_VERT, SIF_POS, WM_CLOSE, WS_DISABLED},
        },
    },
};

thread_local! { static INITIALIZED: Cell<bool> = const { Cell::new(false) }; }

pub(in crate::windows) struct Apartment(PhantomData<Rc<()>>);
impl Apartment {
    pub(in crate::windows) fn start() -> Option<Self> {
        if INITIALIZED.get() { return None; }
        unsafe { OleInitialize(None).ok()?; }
        INITIALIZED.set(true);
        Some(Self(PhantomData))
    }
}
impl Drop for Apartment {
    fn drop(&mut self) {
        INITIALIZED.set(false);
        unsafe { OleUninitialize(); }
    }
}

fn visible(root: HWND, child: HWND) -> bool {
    let mut rect = RECT::default();
    unsafe {
        GetWindowThreadProcessId(child, None) == GetCurrentThreadId()
            && GetParent(child).ok() == Some(root) && IsWindowVisible(child).as_bool()
            && !IsIconic(root).as_bool() && GetClientRect(child, &raw mut rect).is_ok()
            && rect.right > rect.left && rect.bottom > rect.top
    }
}

impl ReaderControl {
    pub(in crate::windows) fn image_generation(&self) -> u64 { self.links.generation.get() }

    pub(in crate::windows) fn can_paint_images(&self) -> bool {
        INITIALIZED.get() && self.fallback_font_target().is_none()
    }

    pub(in crate::windows) fn paint_for_images(&self, root: isize) -> Option<u64> {
        let (root, hwnd) = (HWND(root as *mut _), HWND(self.hwnd() as *mut _));
        if !self.can_paint_images() || !visible(root, hwnd) { return None; }
        let generation = self.image_generation();
        // UpdateWindow sends WM_PAINT synchronously only for a nonempty region.
        // A posted wake, a minimized owner, or an unvalidated paint isn't enough.
        let painted = unsafe {
            InvalidateRect(Some(hwnd), None, false).as_bool()
                && GetUpdateRect(hwnd, None, false).as_bool() && UpdateWindow(hwnd).as_bool()
                && !GetUpdateRect(hwnd, None, false).as_bool()
        };
        (painted && self.image_generation() == generation && visible(root, hwnd)).then_some(generation)
    }
}

struct Target {
    start: i32,
    end: i32,
    image: usize,
    label: BSTR,
}

pub(in crate::windows) struct Job {
    hwnd: HWND,
    generation: u64,
    batch: CidResult,
    targets: Vec<Target>,
}

impl Job {
    pub(in crate::windows) fn new(reader: &ReaderControl, generation: u64,
        doc: &ReaderDocument, batch: CidResult) -> Option<Self> {
        if !INITIALIZED.get() || generation != reader.image_generation() { return None; }
        let mut targets = Vec::new();
        for slot in links::image_slots(doc)?.into_iter().flatten() {
            let Some(image) = batch.images.iter().position(|(id, _)| id.as_str() == slot.cell.cid) else { continue };
            targets.push(Target { start: slot.start, end: slot.end, image, label: slot.cell.label.into() });
        }
        (!targets.is_empty()).then(|| Self { hwnd: HWND(reader.hwnd() as *mut _), generation, batch, targets })
    }

    fn current(&self, slot: &Slot, root: HWND) -> bool {
        if slot.picking_source.get() || slot.link_popup.get() || slot.close_after_edit.get()
            || !visible(root, self.hwnd) { return false; }
        unsafe {
            if api::GetWindowLongPtrW(root.0 as isize, api::GWLP_USERDATA) != slot as *const Slot as isize
                || GetWindowLongW(root, GWL_STYLE) as u32 & WS_DISABLED.0 != 0 { return false; }
        }
        // Never retain a View borrow during TOM calls. Check both the body
        // worker's original Arc and the UI store's own page/file revision.
        slot.view.try_borrow().is_ok_and(|view| view.as_ref().is_some_and(|v| {
            v.reader_control().hwnd() == self.hwnd.0 as isize
                && v.image_source_current(self.generation, &self.batch)
        }))
    }

    unsafe fn insert(&self, slot: &Slot, root: HWND) -> Outcome {
        let hwnd = self.hwnd;
        if !self.current(slot, root) || !read_only(hwnd) || !at_origin(hwnd) { return Outcome::Skip; }
        let mut raw = ptr::null_mut();
        SendMessageW(hwnd, EM_GETOLEINTERFACE, None, Some(LPARAM((&raw mut raw) as isize)));
        if raw.is_null() { return Outcome::Skip; }
        // The control handed out one reference, even if the TOM query fails.
        let Ok(doc) = IUnknown::from_raw(raw).cast::<ITextDocument>() else { return Outcome::Skip };
        let Ok(selection) = doc.GetSelection() else { return Outcome::Skip };
        let Ok(flags) = selection.GetFlags() else { return Outcome::Skip };
        let untouched = || selection.GetType().ok() == Some(tomSelectionIP.0)
            && selection.GetStart().ok() == Some(0) && selection.GetEnd().ok() == Some(0)
            && selection.GetFlags().ok() == Some(flags) && at_origin(hwnd);
        let dpi = GetDpiForWindow(hwnd);
        if dpi == 0 || !untouched() || !self.current(slot, root) { return Outcome::Skip; }
        let himetric = |px: i32| ((i64::from(px) * 2540 + i64::from(dpi / 2))
            / i64::from(dpi)).max(1) as i32;
        let modified = SendMessageW(hwnd, EM_GETMODIFY, None, None).0 != 0;
        if doc.Freeze().is_err() { return Outcome::Skip; }
        // No early return past Freeze: balance it even when the first native
        // insert fails. A partial batch is never retained on a stale body.
        let complete = self.targets.iter().all(|target| {
            if !self.current(slot, root) || !untouched() { return false; }
            let (start, end) = (target.start, target.end);
            let Ok(range) = doc.Range(start, end) else { return false };
            let Ok(range) = range.cast::<ITextRange2>() else { return false };
            let Ok(length) = range.GetStoryLength() else { return false };
            if end > length || start.checked_add(1) != Some(end)
                || range.GetStart().ok() != Some(start) || range.GetEnd().ok() != Some(end)
                || range.GetText().ok().as_deref() != Some(&[32u16][..]) { return false; }
            let image = &self.batch.images[target.image].1;
            let (w, h) = image.size();
            let Some(stream) = SHCreateMemStream(Some(image.bytes())) else { return false };
            if !self.current(slot, root) || !untouched() { return false; }
            SendMessageW(hwnd, EM_SETREADONLY, Some(WPARAM(0)), None);
            let done = !read_only(hwnd) && range.InsertImage(himetric(w), himetric(h), 0,
                TA_BASELINE.0 as i32, &target.label, &stream).is_ok();
            SendMessageW(hwnd, EM_SETREADONLY, Some(WPARAM(1)), None);
            done && read_only(hwnd) && range.GetStoryLength().ok() == Some(length)
                && doc.Range(start, end).and_then(|r| r.GetText()).ok().as_deref() == Some(&[0xfffcu16][..])
                && self.current(slot, root)
        });
        SendMessageW(hwnd, EM_SETMODIFY, Some(WPARAM(usize::from(modified))), None);
        let committed = complete && read_only(hwnd) && untouched() && self.current(slot, root);
        if !committed { api::ShowWindow(hwnd.0 as isize, api::SW_HIDE); }
        if doc.Unfreeze().is_err() || !committed || !read_only(hwnd) || !untouched()
            || !self.current(slot, root) { return Outcome::Retire; }
        Outcome::Applied
    }
}

enum Outcome { Applied, Skip, Retire }

unsafe fn read_only(hwnd: HWND) -> bool { GetWindowLongW(hwnd, GWL_STYLE) & ES_READONLY != 0 }

unsafe fn at_origin(hwnd: HWND) -> bool {
    let mut origin = POINT::default();
    let mut scroll = SCROLLINFO {
        cbSize: size_of::<SCROLLINFO>() as u32,
        fMask: SIF_POS,
        ..Default::default()
    };
    // EM_GETSCROLLPOS alone truncates large scroll positions.
    GetFocus() != hwnd && GetScrollInfo(hwnd, SB_VERT, &raw mut scroll).is_ok() && scroll.nPos == 0
        && SendMessageW(hwnd, EM_GETFIRSTVISIBLELINE, None, None).0 == 0
        && SendMessageW(hwnd, EM_GETSCROLLPOS, None, Some(LPARAM((&raw mut origin) as isize))).0 == 1
        && origin.x == 0 && origin.y == 0
}

pub(in crate::windows) unsafe fn publish(slot: &Slot, root: isize, job: Job) {
    if slot.inline_edit.replace(true) { return; }
    let parent = HWND(root as *mut _);
    match job.insert(slot, parent) {
        Outcome::Retire => {
            if api::GetWindowLongPtrW(root, api::GWLP_USERDATA) == slot as *const Slot as isize
                && GetParent(job.hwnd).ok() == Some(parent) {
                api::ShowWindow(job.hwnd.0 as isize, api::SW_HIDE);
                if let Ok(mut v) = slot.view.try_borrow_mut() {
                    if let Some(v) = v.as_mut() { v.restore_image_text(job.generation); }
                }
            }
        }
        Outcome::Applied | Outcome::Skip => {}
    }
    slot.inline_edit.set(false);
    if let Some(cookie) = slot.deferred_reader.take() {
        let _ = PostMessageW(Some(parent), crate::windows::body::READY, WPARAM(cookie), LPARAM(0));
    }
    if slot.close_after_edit.replace(false) {
        let _ = PostMessageW(Some(parent), WM_CLOSE, WPARAM(0), LPARAM(0));
    }
}
