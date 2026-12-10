//! Inline keyboard traversal and deliberate link activation. Ordinary selection stays with GtkTextView.
use super::{
    gtk::{self, KeyLatch, Widget},
    reader_links,
    reader_text::Iter,
    Window,
};
use crate::reader_link_copy::LinkCopyOffer;
use std::{cell::{Cell, RefCell}, ffi::c_int, mem::MaybeUninit};

const TEXT_WINDOW: c_int = 2; // GtkTextWindowType::Text
const CONTROL: u32 = 1 << 2;
const META: u32 = 1 << 28;

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_text_view_get_window(view: Widget, kind: c_int) -> Widget;
    fn gtk_text_view_window_to_buffer_coords(
        view: Widget,
        kind: c_int,
        x: c_int,
        y: c_int,
        bx: *mut c_int,
        by: *mut c_int,
    );
    fn gtk_text_view_get_iter_at_position(
        view: Widget,
        iter: *mut Iter,
        trailing: *mut c_int,
        x: c_int,
        y: c_int,
    ) -> c_int;
    fn gtk_text_view_get_buffer(view: Widget) -> Widget;
    fn gtk_text_view_set_accepts_tab(view: Widget, accepts: c_int);
    fn gtk_text_buffer_get_selection_bounds(buffer: Widget, start: *mut Iter, end: *mut Iter) -> c_int;
    fn gtk_text_buffer_get_iter_at_offset(buffer: Widget, iter: *mut Iter, offset: c_int);
    fn gtk_text_buffer_select_range(buffer: Widget, insert: *const Iter, bound: *const Iter);
    fn gtk_text_view_get_iter_location(view: Widget, iter: *const Iter, rect: *mut gtk::Allocation);
    fn gtk_text_view_get_visible_rect(view: Widget, rect: *mut gtk::Allocation);
    fn gtk_text_view_buffer_to_window_coords(view: Widget, kind: c_int, x: c_int, y: c_int, wx: *mut c_int, wy: *mut c_int);
    fn gtk_text_view_scroll_mark_onscreen(view: Widget, mark: Widget);
    fn gtk_text_buffer_get_insert(buffer: Widget) -> Widget;
    fn gtk_text_buffer_get_has_selection(buffer: Widget) -> c_int;
    fn gtk_text_iter_get_offset(iter: *const Iter) -> c_int;
    fn gtk_drag_check_threshold(
        view: Widget,
        from_x: c_int,
        from_y: c_int,
        to_x: c_int,
        to_y: c_int,
    ) -> c_int;
    fn gtk_accelerator_get_default_mod_mask() -> u32;
}

#[link(name = "libgdk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gdk_event_get_coords(event: Widget, x: *mut f64, y: *mut f64) -> c_int;
    fn gdk_event_get_button(event: Widget, button: *mut u32) -> c_int;
    fn gdk_event_get_state(event: Widget, state: *mut u32) -> c_int;
    fn gdk_event_get_time(event: Widget) -> u32;
    fn gdk_event_get_keyval(event: Widget, keyval: *mut u32) -> c_int;
}

struct Press {
    anchor: LinkCopyOffer,
    point: (c_int, c_int),
}

#[derive(Default)]
pub(super) struct Hit {
    pub(super) scene: RefCell<Option<(crate::reader_navigation::ReaderVisit, u64)>>,
    pub(super) menu_epoch: Cell<u64>,
    pointer: Cell<Option<Press>>,
    enter: Cell<KeyLatch>,
}

impl Hit {
    pub(super) unsafe fn dismiss_menu(&self, view: Widget) -> u64 {
        let epoch = self.menu_epoch.get().wrapping_add(1);
        self.menu_epoch.set(epoch);
        reader_links::clear_menu(view);
        epoch
    }
}
unsafe extern "C" fn unmap(view: Widget, state: Widget) {
    let hit = &(&*state.cast::<Window>()).link_hit;
    hit.pointer.take();
    hit.dismiss_menu(view);
}
pub(super) unsafe fn has_selection(view: Widget) -> bool {
    gtk_text_buffer_get_has_selection(gtk_text_view_get_buffer(view)) != 0
}

/// Call only after the Window Box has its final address. All callbacks belong to this child widget.
pub(super) unsafe fn connect(view: Widget, state: Widget) {
    // At either end, let GTK move focus out of the read-only message.
    gtk_text_view_set_accepts_tab(view, 0);
    gtk::connect(view, c"unmap", unmap as *const (), state);
    gtk::connect(view, c"grab-notify", grab_changed as *const (), state);
    gtk::connect(view, c"button-press-event", press as *const (), state);
    gtk::connect(view, c"motion-notify-event", motion as *const (), state);
    gtk::connect(view, c"button-release-event", release as *const (), state);
    gtk::connect(view, c"popup-menu", popup as *const (), state);
    gtk::connect(view, c"key-press-event", key as *const (), state);
    gtk::connect(view, c"key-release-event", key_release as *const (), state);
    gtk::connect(view, c"focus-out-event", focus_out as *const (), state);
    for name in [c"scroll-event", c"leave-notify-event"] {
        gtk::connect(view, name, cancel as *const (), state);
    }
}

fn byte_boundary(text: &str, offset: c_int) -> Option<usize> {
    let n = usize::try_from(offset).ok()?;
    if text.as_bytes().get(..n)?.is_ascii() { return Some(n); }
    text.char_indices().map(|(i, _)| i).chain(std::iter::once(text.len())).nth(n)
}
fn byte_index(text: &str, offset: c_int) -> Option<usize> {
    byte_boundary(text, offset).filter(|&n| n < text.len())
}

fn activation_modifiers(state: u32, mask: u32) -> bool {
    matches!(state & mask, CONTROL | META)
}
unsafe fn modified(event: Widget) -> bool {
    let mut state = 0;
    gdk_event_get_state(event, &mut state) != 0
        && activation_modifiers(state, gtk_accelerator_get_default_mod_mask())
}
unsafe fn left(event: Widget) -> bool {
    let mut button = 0;
    gdk_event_get_button(event, &mut button) != 0 && button == 1
}
unsafe fn point(view: Widget, event: Widget) -> Option<(c_int, c_int)> {
    let win = gtk::gdk_event_get_window(event);
    let kind = if !win.is_null() && win == gtk_text_view_get_window(view, TEXT_WINDOW) {
        TEXT_WINDOW
    } else if !win.is_null() && win == gtk_text_view_get_window(view, 1) {
        1
    }
    // GTK_TEXT_WINDOW_WIDGET
    else {
        return None;
    };
    let (mut x, mut y) = (0., 0.);
    if gdk_event_get_coords(event, &mut x, &mut y) == 0 || !x.is_finite() || !y.is_finite() {
        return None;
    }
    let (mut bx, mut by) = (0, 0);
    gtk_text_view_window_to_buffer_coords(
        view,
        kind,
        x.floor() as c_int,
        y.floor() as c_int,
        &mut bx,
        &mut by,
    );
    Some((bx, by))
}
unsafe fn hit_char(view: Widget, (bx, by): (c_int, c_int)) -> Option<c_int> {
    let mut it = MaybeUninit::<Iter>::uninit();
    let mut trailing = 0;
    // Read the grapheme at this position, not its trailing insertion caret. A hit past
    // the final glyph of a line must not activate the nearest link.
    (gtk_text_view_get_iter_at_position(view, it.as_mut_ptr(), &mut trailing, bx, by) != 0)
        .then(|| gtk_text_iter_get_offset(it.as_ptr()))
}
fn anchor(s: &Window, position: c_int) -> Option<LinkCopyOffer> {
    if s.publishing.get() { return None; }
    let app = s.app.try_borrow().ok()?;
    if app.drawn_link_scene().as_ref()? != s.link_hit.scene.borrow().as_ref()? { return None; }
    app.offer_reader_link_at(byte_index(&app.reader.text, position)?)
}
unsafe extern "C" fn cancel(_: Widget, _: Widget, state: Widget) -> c_int {
    (&*(state as *const Window)).link_hit.pointer.take();
    0
}
// A grab can come and go without moving the text cursor or keyboard focus.
// Releasing the mouse later must not revive a gesture from before the grab.
unsafe extern "C" fn grab_changed(_: Widget, was_shadowed: c_int, state: Widget) {
    if was_shadowed == 0 { (&*state.cast::<Window>()).link_hit.pointer.take(); }
}

unsafe extern "C" fn focus_out(view: Widget, event: Widget, state: Widget) -> c_int {
    (&*(state as *const Window))
        .link_hit
        .enter
        .set(KeyLatch::Ready);
    cancel(view, event, state)
}
unsafe extern "C" fn press(view: Widget, event: Widget, state: Widget) -> c_int {
    let window = &*(state as *const Window);
    window.link_hit.pointer.take();
    if gtk::gdk_event_get_event_type(event) != 4 || has_selection(view) { return 0; }
    let context = reader_links::gdk_event_triggers_context_menu(event) != 0;
    if !context && (!left(event) || !modified(event)) {
        return 0;
    }
    if !gtk::window_accepts_input(window.root(), Some(view)) { return 1; }
    let Some(p) = point(view, event) else {
        return 0;
    };
    let Some(a) = hit_char(view, p).and_then(|off| anchor(window, off)) else {
        return 0;
    };
    if context { return i32::from(reader_links::show_inline(window, a, reader_links::InlineOrigin::Pointer(event))); }
    window.link_hit.pointer.set(Some(Press {
        anchor: a,
        point: p,
    }));
    gtk::gtk_widget_grab_focus(view);
    1
}
unsafe extern "C" fn motion(view: Widget, event: Widget, state: Widget) -> c_int {
    let window = &*(state as *const Window);
    if let Some(press) = window.link_hit.pointer.take() {
        if let Some((x, y)) = point(view, event) {
            if modified(event)
                && gtk_drag_check_threshold(view, press.point.0, press.point.1, x, y) == 0
            {
                window.link_hit.pointer.set(Some(press));
            }
        }
    }
    0
}
unsafe extern "C" fn release(view: Widget, event: Widget, state: Widget) -> c_int {
    let window = &*(state as *const Window);
    let Some(press) = window.link_hit.pointer.take() else {
        return 0;
    };
    if !gtk::window_accepts_input(window.root(), Some(view)) { return 0; }
    if !left(event)
        || !modified(event)
        || gtk_text_buffer_get_has_selection(gtk_text_view_get_buffer(view)) != 0
    {
        return 0;
    }
    let Some((x, y)) = point(view, event) else {
        return 0;
    };
    if gtk_drag_check_threshold(view, press.point.0, press.point.1, x, y) != 0 {
        return 0;
    }
    let Some(off) = hit_char(view, (x, y)) else {
        return 0;
    };
    if anchor(window, off).as_ref() != Some(&press.anchor) { return 0; }
    i32::from(reader_links::activate_offer(window, &press.anchor, gdk_event_get_time(event)))
}
unsafe fn enter_key(event: Widget) -> bool {
    let mut key = 0;
    gdk_event_get_keyval(event, &mut key) != 0 && matches!(key, 0xff0d | 0xff8d)
}
unsafe extern "C" fn key_release(_: Widget, event: Widget, state: Widget) -> c_int {
    let latch = &(&*(state as *const Window)).link_hit.enter;
    if enter_key(event) && matches!(latch.get(), KeyLatch::Held) {
        latch.set(KeyLatch::Released(gdk_event_get_time(event)));
    }
    0
}
// GTK initializes both bounds to the insert mark when there is no selection and sorts
// them when the selection runs backwards. They are character offsets, not byte indices.
unsafe fn bounds(buffer: Widget) -> (c_int, c_int) {
    let (mut a, mut b) = (MaybeUninit::<Iter>::uninit(), MaybeUninit::<Iter>::uninit());
    gtk_text_buffer_get_selection_bounds(buffer, a.as_mut_ptr(), b.as_mut_ptr());
    (gtk_text_iter_get_offset(a.as_ptr()), gtk_text_iter_get_offset(b.as_ptr()))
}

pub(super) unsafe fn selection(view: Widget) -> (c_int, c_int) {
    bounds(gtk_text_view_get_buffer(view))
}

// Menu/Shift+F10 belongs to the focused caret or one complete link. Partial
// selections and ordinary text keep GtkTextView's own context menu.
unsafe extern "C" fn popup(view: Widget, state: Widget) -> c_int {
    let w = &*state.cast::<Window>();
    // Returning false would allow the stock text menu to displace the grab too.
    if !gtk::window_accepts_input(w.root(), Some(view)) { return 1; }
    if w.publishing.get() || gtk::gtk_widget_has_focus(view) == 0 { return 0; }
    w.link_hit.pointer.take();
    let range = selection(view);
    let Ok(app) = w.app.try_borrow() else { return 0 };
    let Some(scene) = app.drawn_link_scene() else { return 0 };
    if w.link_hit.scene.borrow().as_ref() != Some(&scene) { return 0; }
    let Some(offer) = keyboard_anchor(&app.reader, range, true).and_then(|i| app.offer_link_copy(i)) else { return 0 };
    drop(app);
    let window = gtk_text_view_get_window(view, TEXT_WINDOW);
    if window.is_null() { return 0; }
    let (mut iter, mut rect, mut area) = (MaybeUninit::uninit(), MaybeUninit::uninit(), MaybeUninit::uninit());
    gtk_text_buffer_get_iter_at_offset(gtk_text_view_get_buffer(view), iter.as_mut_ptr(), range.0);
    gtk_text_view_get_iter_location(view, iter.as_ptr(), rect.as_mut_ptr());
    gtk_text_view_get_visible_rect(view, area.as_mut_ptr());
    let (rect, area) = (rect.assume_init(), area.assume_init());
    if area.width <= 0 || area.height <= 0 { return 0; }
    // Anchor under the start glyph, not the mouse. Scrolling a focused body
    // can leave its caret outside the viewport; do not move it to post a menu.
    let x = rect.x.clamp(area.x, area.x.saturating_add(area.width - 1));
    let y = rect.y.saturating_add(rect.height).clamp(area.y, area.y.saturating_add(area.height - 1));
    let mut spot = gtk::Allocation { x: 0, y: 0, width: 1, height: 1 };
    gtk_text_view_buffer_to_window_coords(view, TEXT_WINDOW, x, y, &mut spot.x, &mut spot.y);
    i32::from(reader_links::show_inline(w, offer, reader_links::InlineOrigin::Keyboard { range, window, spot }))
}

fn tab_range(doc: &mail_reader_document::ReaderDocument, (a, b): (c_int, c_int), back: bool) -> Option<(c_int, c_int)> {
    let (a, b) = (byte_boundary(&doc.text, a)?, byte_boundary(&doc.text, b)?);
    let link = crate::reader_navigation::tab_link(&doc.links, a, b, back, |l| (l.start, l.end))?;
    let prefix = doc.text.get(..link.start)?;
    let label = doc.text.get(link.start..link.end)?;
    if label.is_empty() { return None; }
    let start = c_int::try_from(prefix.chars().count()).ok()?;
    Some((start, start.checked_add(c_int::try_from(label.chars().count()).ok()?)?))
}

fn keyboard_anchor(doc: &mail_reader_document::ReaderDocument, (a, b): (c_int, c_int), modified: bool) -> Option<usize> {
    let start = byte_index(&doc.text, a)?;
    let i = doc.link_index_at(start)?;
    let link = &doc.links[i];
    ((modified && a == b) || (a != b && start == link.start && byte_boundary(&doc.text, b) == Some(link.end))).then_some(i)
}

unsafe extern "C" fn key(view: Widget, event: Widget, state: Widget) -> c_int {
    let (mut key, mut mods) = (0, 0);
    if gdk_event_get_keyval(event, &mut key) == 0 || gdk_event_get_state(event, &mut mods) == 0 { return 0; }
    let buttons = mods & 0x1f00; // GDK_BUTTON1_MASK through GDK_BUTTON5_MASK
    let mods = mods & gtk_accelerator_get_default_mod_mask();
    let tab = matches!(key, 0xff09 | 0xfe20 | 0xff89) && mods & !1 == 0; // Tab, ISO_Left_Tab, KP_Tab
    let modified = activation_modifiers(mods, u32::MAX);
    if !tab && !(matches!(key, 0xff0d | 0xff8d) && (mods == 0 || modified)) { return 0; }
    let window = &*(state as *const Window);
    if !gtk::window_accepts_input(window.root(), Some(view)) || gtk::gtk_widget_has_focus(view) == 0 { return 1; }
    // Only consume a chord that would act on a Mail link. Plain text and
    // either end of Tab traversal still have the platform's normal behavior.
    let pointer_owns_link = || {
        if buttons == 0 { return false; }
        window.link_hit.pointer.take();
        true
    };
    if window.publishing.get() { return 0; }
    let buffer = gtk_text_view_get_buffer(view);
    let range = bounds(buffer);
    let Ok(app) = window.app.try_borrow() else { return 0 };
    let Some(scene) = app.drawn_link_scene() else { return 0 };
    if window.link_hit.scene.borrow().as_ref() != Some(&scene) { return 0; }
    if tab {
        let Some((start, end)) = tab_range(&app.reader, range, mods == 1 || key == 0xfe20) else { return 0 };
        if pointer_owns_link() { return 1; }
        drop(app); // Selection/AT notifications may reenter Mail.
        let (mut a, mut b) = (MaybeUninit::<Iter>::uninit(), MaybeUninit::<Iter>::uninit());
        gtk_text_buffer_get_iter_at_offset(buffer, a.as_mut_ptr(), start);
        gtk_text_buffer_get_iter_at_offset(buffer, b.as_mut_ptr(), end);
        gtk_text_buffer_select_range(buffer, a.as_ptr(), b.as_ptr());
        // Selection notifications can synchronously redirect the caret, open a
        // dialog, or republish a different visit into the same GtkTextBuffer.
        if gtk::gtk_widget_has_focus(view) != 0 && gtk_text_view_get_buffer(view) == buffer
            && gtk::window_accepts_input(window.root(), Some(view)) && bounds(buffer) == (start, end)
            && !window.publishing.get() && window.link_hit.scene.borrow().as_ref() == Some(&scene)
            && window.app.try_borrow().is_ok_and(|app| app.drawn_link_scene().as_ref() == Some(&scene)) {
            gtk_text_view_scroll_mark_onscreen(view, gtk_text_buffer_get_insert(buffer));
        }
        return 1;
    }
    let Some(offer) = keyboard_anchor(&app.reader, range, modified).and_then(|i| app.offer_reader_link(i)) else { return 0 };
    if pointer_owns_link() { return 1; }
    drop(app);
    let latch = &window.link_hit.enter;
    let (next, fresh) = latch.get().press(gdk_event_get_time(event));
    latch.set(next);
    i32::from(!fresh || reader_links::activate_offer(window, &offer, gdk_event_get_time(event)))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn gtk_character_offsets_map_to_utf8_boundaries_not_utf16_or_graphemes() {
        let text = "aé🚀e\u{301}\nZ";
        assert_eq!(
            (0..7).map(|n| byte_index(text, n)).collect::<Vec<_>>(),
            vec![
                Some(0),
                Some(1),
                Some(3),
                Some(7),
                Some(8),
                Some(10),
                Some(11)
            ]
        );
        assert_eq!(byte_index(text, 7), None);
        assert_eq!(byte_index(text, -1), None);
    }
    #[test]
    fn keyboard_selection_indexes_the_drawn_unicode_anchor_not_a_neighbour() {
        use mail_reader_document::ReaderDocument;
        let doc = ReaderDocument::from_html("🎯<a href='mailto:a@example.invalid'>é</a><a href='mailto:b@example.invalid'>𝄞Z</a>尾").unwrap();
        let pos = |i: usize| c_int::try_from(doc.text[..i].chars().count()).unwrap();
        let first = &doc.links[0];
        let second = &doc.links[1];
        let a = (pos(first.start), pos(first.end));
        let b = (pos(second.start), pos(second.end));
        assert_eq!(tab_range(&doc, (0, 0), false), Some(a));
        assert_eq!(tab_range(&doc, a, false), Some(b));
        assert_eq!(tab_range(&doc, b, true), Some(a));
        assert_eq!(tab_range(&doc, a, true), None);
        assert_eq!(tab_range(&doc, b, false), None);
        let end = pos(doc.text.len());
        assert_eq!(tab_range(&doc, (end, end), true), Some(b));
        assert_eq!(keyboard_anchor(&doc, b, false), Some(1));
        assert_eq!(keyboard_anchor(&doc, (b.0, b.0), false), None);
        assert_eq!(keyboard_anchor(&doc, (b.0, b.0), true), Some(1));
        for partial in [(a.0, b.1), (b.0, b.1 - 1), (b.0 + 1, b.1)] {
            assert_eq!(keyboard_anchor(&doc, partial, true), None);
        }
    }

    #[test]
    #[ignore = "requires a private GTK display"]
    fn body_tab_selects_a_link_without_navigation_and_return_opens_its_unsent_editor() {
        use crate::{App, linux::{async_reader::AsyncReader, first_launch_tests, gtk::*, reader_back, SinglePane}, tests::Fixture};
        use std::ptr;
        unsafe extern "C" {
            fn gtk_grab_add(widget: Widget);
            fn gtk_grab_remove(widget: Widget);
            fn g_signal_handler_disconnect(instance: Widget, id: std::ffi::c_ulong);
            fn g_main_context_iteration(context: Widget, block: i32) -> i32;
        }
        unsafe extern "C" fn take_grab(_: Widget, _: Widget, button: Widget) { gtk_grab_add(button); }
        let f = Fixture::new();
        if !reader_back::private_child(concat!(module_path!(), "::body_tab_selects_a_link_without_navigation_and_return_opens_its_unsent_editor"), &f) { return; }
        f.populate();
        f.exec(cr#"WITH RECURSIVE lines(n,body) AS (VALUES(0,'') UNION ALL
            SELECT n+1,body||'Lead<br>' FROM lines WHERE n<150)
            UPDATE message_parts SET mime_type='text/html',data=CAST((SELECT body FROM lines WHERE n=150)||
            'Lead <a href="mailto:a@example.invalid">é</a> <a href="mailto:b@example.invalid">𝄞Z</a>' AS BLOB) WHERE id=20"#);
        unsafe {
            assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
            let root = gtk_window_new(0);
            gtk_window_set_default_size(root, 1000, 640);
            let mut w = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
            let state = ptr::from_mut(&mut *w).cast();
            super::connect(w.reader, state);
            w.drafts.connect();
            w.app.borrow_mut().select_message(10);
            w.single.set(SinglePane::Reader);
            w.present(root);
            first_launch_tests::resize(root, &w, 1000);
            reader_back::activate_test_window(root);
            gtk_widget_grab_focus(w.reader);
            let buffer = super::gtk_text_view_get_buffer(w.reader);
            let mut start = MaybeUninit::<Iter>::uninit();
            gtk_text_buffer_get_iter_at_offset(buffer, start.as_mut_ptr(), 0);
            gtk_text_buffer_select_range(buffer, start.as_ptr(), start.as_ptr());
            let first = tab_range(&w.app.borrow().reader, (0, 0), false).unwrap();
            let second = tab_range(&w.app.borrow().reader, first, false).unwrap();
            let viewport_y = || {
                let mut rect = MaybeUninit::uninit();
                gtk_text_view_get_visible_rect(w.reader, rect.as_mut_ptr());
                rect.assume_init().y
            };
            let y = viewport_y();
            let on_selection = g_signal_connect_data(buffer, c"notify::has-selection".as_ptr(),
                std::mem::transmute::<*const (), unsafe extern "C" fn()>(take_grab as *const ()),
                w.settings, None, 0);
            reader_back::emit_key(w.reader, 0xff09, 0);
            assert_eq!(bounds(buffer), first); // The selection itself was admitted.
            assert_eq!(window_grab(root), w.settings);
            while g_main_context_iteration(ptr::null_mut(), 0) != 0 {}
            assert_eq!(viewport_y(), y); // Do not follow it after the notification transferred input.
            g_signal_handler_disconnect(buffer, on_selection);
            gtk_grab_remove(w.settings);
            gtk_text_buffer_get_iter_at_offset(buffer, start.as_mut_ptr(), 0);
            gtk_text_buffer_select_range(buffer, start.as_ptr(), start.as_ptr());
            for (key, mods, target) in [(0xff09, 0, first), (0xff09, 0, second), (0xfe20, 1, first)] {
                reader_back::emit_key(w.reader, key, mods);
                assert_eq!(bounds(buffer), target);
                assert!(!w.drafts.has_live_editor());
            }
            for button in [0x100, 0x200, 0x400, 0x800, 0x1000] {
                for (key, mods) in [(0xff09, 0), (0xff0d, 0), (0xff8d, CONTROL)] {
                    reader_back::emit_key(w.reader, key, button | mods);
                    assert_eq!(bounds(buffer), first);
                    assert!(!w.drafts.has_live_editor());
                }
            }
            reader_back::emit_key(w.reader, 0xff09, 0);
            assert_eq!(bounds(buffer), second);
            reader_back::emit_key(w.reader, 0xfe20, 0x101);
            assert_eq!(bounds(buffer), second);
            reader_back::emit_key(w.reader, 0xfe20, 1);
            assert_eq!(bounds(buffer), first);
            // A directed Tab/Return/Menu can arrive while the reader retains
            // keyboard focus behind a grab. Do not select, compose, or post GTK's
            // default menu. Dismissing the grab leaves the same link selected.
            gtk_grab_add(w.settings);
            assert_eq!(window_grab(root), w.settings);
            assert_ne!(gtk_widget_has_focus(w.reader), 0);
            reader_back::emit_key(w.reader, 0xff09, 0);
            reader_back::emit_key(w.reader, 0xff0d, 0);
            let mut handled = 0i32;
            g_signal_emit_by_name(w.reader, c"popup-menu".as_ptr(), &raw mut handled);
            assert_ne!(handled, 0);
            assert_eq!(window_grab(root), w.settings);
            assert_eq!(bounds(buffer), first);
            assert!(!w.drafts.has_live_editor());
            gtk_grab_remove(w.settings);
            // Domain publication alone is not a new painted selection, even at the same coordinates.
            let painted = w.app.borrow().drawn_link_scene().unwrap();
            w.app.borrow_mut().select_message(10);
            assert_ne!(w.app.borrow().drawn_link_scene().as_ref(), Some(&painted));
            reader_back::emit_key(w.reader, 0xff0d, 0);
            assert!(!w.drafts.has_live_editor());
            w.publish_body();
            let buffer = super::gtk_text_view_get_buffer(w.reader);
            gtk_text_buffer_get_iter_at_offset(buffer, start.as_mut_ptr(), 0);
            gtk_text_buffer_select_range(buffer, start.as_ptr(), start.as_ptr());
            reader_back::emit_key(w.reader, 0xff09, 0);
            reader_back::emit_key(w.reader, 0xff0d, 0);
            assert!(w.drafts.has_live_editor());
            w.drafts.close();
            gtk_widget_destroy(root);
        }
    }

    #[test]
    fn held_return_only_activates_once_including_synthetic_repeat_pairs() {
        let (held, first) = KeyLatch::Ready.press(10);
        assert!(first);
        assert!(!held.press(20).1);
        assert!(!KeyLatch::Released(20).press(20).1);
        assert!(KeyLatch::Released(20).press(30).1);
    }
    #[test]
    fn ordinary_selection_accelerators_and_drag_modifiers_do_not_open_urls() {
        let mask = CONTROL | META | 1 | 8;
        assert!(!activation_modifiers(0, mask));
        assert!(activation_modifiers(CONTROL | 256, mask));
        assert!(activation_modifiers(META, mask));
        assert!(!activation_modifiers(CONTROL | 1, mask));
        assert!(!activation_modifiers(CONTROL | 8, mask));
    }
}
