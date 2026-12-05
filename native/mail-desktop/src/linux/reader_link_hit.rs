//! Deliberate inline link activation; an unmodified gesture stays entirely with GtkTextView.
use super::{
    gtk::{self, Widget},
    reader_links,
    reader_text::Iter,
    Window,
};
use std::{cell::Cell, ffi::c_int, mem::MaybeUninit};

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
    fn gtk_text_buffer_get_insert(buffer: Widget) -> Widget;
    fn gtk_text_buffer_get_iter_at_mark(buffer: Widget, iter: *mut Iter, mark: Widget);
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

#[derive(PartialEq)]
struct Anchor {
    generation: u64,
    folder: i64,
    message: i64,
    start: usize,
    // Refresh may replace a retained document for this very same generation.
    target: String,
}

impl Anchor {
    fn matches(
        &self,
        generation: u64,
        folder: i64,
        message: i64,
        start: usize,
        target: &str,
    ) -> bool {
        (
            self.generation,
            self.folder,
            self.message,
            self.start,
            self.target.as_str(),
        ) == (generation, folder, message, start, target)
    }
}

struct Press {
    anchor: Anchor,
    point: (c_int, c_int),
}

#[derive(Default)]
pub(super) struct Hit {
    pointer: Cell<Option<Press>>,
    enter: Cell<KeyLatch>,
}

#[derive(Clone, Copy, Default)]
enum KeyLatch {
    #[default]
    Ready,
    Held,
    Released(u32),
}
impl KeyLatch {
    fn press(self, time: u32) -> (Self, bool) {
        // X11 may report key repeat as release+press with the same server time.
        let fresh = match self {
            Self::Held => false,
            Self::Released(t) => t != time,
            Self::Ready => true,
        };
        (Self::Held, fresh)
    }
}

/// Call only after the Window Box has its final address. All callbacks belong to this child widget.
pub(super) unsafe fn connect(view: Widget, state: Widget) {
    gtk::connect(view, c"button-press-event", press as *const (), state);
    gtk::connect(view, c"motion-notify-event", motion as *const (), state);
    gtk::connect(view, c"button-release-event", release as *const (), state);
    gtk::connect(view, c"key-press-event", key as *const (), state);
    gtk::connect(view, c"key-release-event", key_release as *const (), state);
    gtk::connect(view, c"focus-out-event", focus_out as *const (), state);
    for name in [c"scroll-event", c"leave-notify-event"] {
        gtk::connect(view, name, cancel as *const (), state);
    }
}

fn byte_index(text: &str, offset: c_int) -> Option<usize> {
    let n = usize::try_from(offset).ok()?;
    if n >= text.len() {
        return None;
    }
    if text.as_bytes()[..n].is_ascii() {
        return Some(n);
    }
    text.char_indices().nth(n).map(|(i, _)| i)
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
fn anchor(s: &Window, position: c_int) -> Option<Anchor> {
    let app = s.app.try_borrow().ok()?;
    let byte = byte_index(&app.reader.text, position)?;
    let link = app.reader.link_at(byte)?;
    Some(Anchor {
        generation: app.reader_generation,
        folder: app.folder_id?,
        message: app.message_id?,
        start: link.start,
        target: link.target.clone(),
    })
}
unsafe extern "C" fn cancel(_: Widget, _: Widget, state: Widget) -> c_int {
    (&*(state as *const Window)).link_hit.pointer.take();
    0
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
    if gtk::gdk_event_get_event_type(event) != 4
        || !left(event)
        || !modified(event)
        || gtk_text_buffer_get_has_selection(gtk_text_view_get_buffer(view)) != 0
    {
        return 0;
    }
    let Some(p) = point(view, event) else {
        return 0;
    };
    let Some(a) = hit_char(view, p).and_then(|off| anchor(window, off)) else {
        return 0;
    };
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
    let byte = window.app.try_borrow().ok().and_then(|app| {
        let byte = byte_index(&app.reader.text, off)?;
        let link = app.reader.link_at(byte)?;
        press
            .anchor
            .matches(
                app.reader_generation,
                app.folder_id?,
                app.message_id?,
                link.start,
                &link.target,
            )
            .then_some(byte)
    });
    i32::from(byte.is_some_and(|byte| reader_links::activate_at(window, byte)))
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
unsafe extern "C" fn key(view: Widget, event: Widget, state: Widget) -> c_int {
    if !enter_key(event) || !modified(event) {
        return 0;
    }
    let buffer = gtk_text_view_get_buffer(view);
    if gtk_text_buffer_get_has_selection(buffer) != 0 {
        return 0;
    }
    let mut it = MaybeUninit::<Iter>::uninit();
    gtk_text_buffer_get_iter_at_mark(buffer, it.as_mut_ptr(), gtk_text_buffer_get_insert(buffer));
    let window = &*(state as *const Window);
    let Some(byte) = window.app.try_borrow().ok().and_then(|app| {
        let byte = byte_index(&app.reader.text, gtk_text_iter_get_offset(it.as_ptr()))?;
        app.reader.link_at(byte).map(|_| byte)
    }) else {
        return 0;
    };
    let latch = &window.link_hit.enter;
    let (next, fresh) = latch.get().press(gdk_event_get_time(event));
    latch.set(next);
    i32::from(!fresh || reader_links::activate_at(window, byte))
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
    fn pointer_release_requires_original_document_and_exact_link() {
        let a = Anchor {
            generation: 3,
            folder: 10,
            message: 1,
            start: 8,
            target: "https://example.invalid/a".into(),
        };
        assert!(a.matches(3, 10, 1, 8, "https://example.invalid/a"));
        assert!(!a.matches(4, 10, 1, 8, "https://example.invalid/a"));
        assert!(!a.matches(3, 11, 1, 8, "https://example.invalid/a"));
        assert!(!a.matches(3, 10, 2, 8, "https://example.invalid/a"));
        assert!(!a.matches(3, 10, 1, 9, "https://example.invalid/a"));
        assert!(!a.matches(3, 10, 1, 8, "https://example.invalid/b"));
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
