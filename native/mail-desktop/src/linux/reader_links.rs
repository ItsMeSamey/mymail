//! Accessible native chooser of explicit links. Its model exists only while
//! opened; displaying a message or moving a cursor never opens a URI.
#[path = "reader_links_copy.rs"]
mod copy;
pub(super) use copy::{clear_menu, gdk_event_triggers_context_menu, show_inline, InlineOrigin};
use super::{gtk::*, Window};
use crate::{reader_link_copy::{LinkCopyOffer, ReaderLinkAction}, App};
use mail_reader_document::{ReaderDocument, ReaderLink};
use std::cell::{Cell, RefCell};
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::ptr;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Selection { folder: i64, message: i64, generation: u64 }

impl Selection {
    fn current(app: &App) -> Option<Self> {
        Some(Self { folder: app.folder_id?, message: app.message_id?, generation: app.reader_generation })
    }
}

// Scan the entire authored suffix, not just the retained 64 characters. A
// control can be invisible (or dropped when painted/spoken) inside the scheme.
// Don't alter ordinary Unicode captions or treat the words "mail to:" as a URI.
fn contains_mailto(label: &str) -> bool {
    const SCHEME: &[u8] = b"mailto:";
    let mut matched = 0;
    for c in label.chars() {
        if c.eq_ignore_ascii_case(&char::from(SCHEME[matched])) {
            matched += 1;
            if matched == SCHEME.len() { return true; }
        } else if matched != 0 && !c.is_whitespace() && (c.is_control()
            || (!c.is_ascii() && c.escape_debug().ne(std::iter::once(c)))) {
            continue;
        } else {
            matched = usize::from(c.eq_ignore_ascii_case(&'m'));
        }
    }
    false
}

fn row_title(doc: &ReaderDocument, link: &ReaderLink) -> String {
    // Keep the local action or web authority ahead of the ellipsized author
    // text. The shared compose caption discloses only a safe path recipient.
    let label = doc.text.get(link.start..link.end).unwrap_or_default().trim();
    let mut title = if let Some(uri) = link.mailto_target() {
        let action = smallthingz_native_ui::mail::draft_labels::DraftLabel::Compose.label(super::captions::catalogs());
        let caption = crate::reader_link_copy::compose_link_caption(action, uri);
        let recipient = caption.strip_prefix(action).and_then(|s| s.strip_prefix(" — "));
        if recipient == Some(label) || label.eq_ignore_ascii_case(action) {
            return caption.into_owned();
        }
        caption.into_owned()
    } else {
        let authority = link.target.split_once("://")
            .and_then(|(_, rest)| rest.split(['/', '?', '#']).next()).unwrap_or("");
        let title = authority.chars().take(96).collect();
        if label.eq_ignore_ascii_case(authority) { return title; }
        title
    };
    if label.is_empty() || label == link.target || contains_mailto(label) { return title; }
    let label = if label.get(..7).is_some_and(|s| s.eq_ignore_ascii_case("http://"))
        || label.get(..8).is_some_and(|s| s.eq_ignore_ascii_case("https://"))
    { label.split(['?', '#']).next().unwrap_or(label) } else { label };
    let mut space = false;
    let mut kept = 0;
    for c in label.chars() {
        if c.is_whitespace() || c.is_control() { space = true; continue; }
        if matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}') { continue; }
        if kept == 64 { title.push('…'); break; }
        if kept == 0 { title.push_str(" — "); } else if space { title.push(' '); }
        space = false;
        title.push(c);
        kept += 1;
    }
    title
}

#[repr(C)]
struct Iter { stamp: c_int, slots: [Widget; 3] }

unsafe extern "C" {
    fn gtk_menu_button_new() -> Widget;
    fn gtk_button_set_image(button: Widget, image: Widget);
    fn gtk_button_set_always_show_image(button: Widget, show: c_int);
    fn gtk_menu_button_set_popover(button: Widget, popover: Widget);
    fn gtk_popover_new(relative: Widget) -> Widget;
    fn gtk_popover_popdown(popover: Widget);
    fn gtk_scrolled_window_set_min_content_height(scroll: Widget, height: c_int);
    fn gtk_list_store_new(cols: c_int, ...) -> Widget;
    fn gtk_list_store_clear(store: Widget);
    fn gtk_list_store_insert_with_values(store: Widget, iter: Widget, pos: c_int, ...);
    fn gtk_tree_view_new_with_model(model: Widget) -> Widget;
    fn gtk_tree_view_set_headers_visible(view: Widget, visible: c_int);
    fn gtk_tree_view_set_activate_on_single_click(view: Widget, flag: c_int);
    fn gtk_tree_view_set_fixed_height_mode(view: Widget, fixed: c_int);
    fn gtk_tree_view_get_model(view: Widget) -> Widget;
    fn gtk_tree_view_column_new_with_attributes(title: *const c_char, cell: Widget, ...) -> Widget;
    fn gtk_tree_view_column_set_expand(column: Widget, expand: c_int);
    fn gtk_tree_view_column_set_sizing(column: Widget, sizing: c_int);
    fn gtk_tree_view_append_column(view: Widget, column: Widget) -> c_int;
    fn gtk_cell_renderer_text_new() -> Widget;
    fn gtk_tree_view_set_cursor(view: Widget, path: Widget, focus_column: Widget, edit: c_int);
    fn gtk_tree_path_new_first() -> Widget;
    fn gtk_tree_path_free(path: Widget);
    fn gtk_tree_path_get_indices_with_depth(path: Widget, depth: *mut c_int) -> *const c_int;
    fn gtk_tree_model_get_iter(model: Widget, iter: *mut Iter, path: Widget) -> c_int;
    fn gtk_tree_model_get(model: Widget, iter: *const Iter, ...);
    fn gtk_widget_is_ancestor(widget: Widget, ancestor: Widget) -> c_int;
    fn gtk_widget_in_destruction(widget: Widget) -> c_int;
    fn gtk_window_has_toplevel_focus(window: Widget) -> c_int;
    fn gdk_event_get_keyval(event: Widget, key: *mut u32) -> c_int;
    fn gtk_show_uri_on_window(window: Widget, uri: *const c_char, time: u32, error: *mut Widget) -> c_int;
    fn gtk_get_current_event_time() -> u32;
    fn g_error_free(error: Widget);
    fn g_free(data: Widget);
    fn g_object_set(obj: Widget, property: *const c_char, ...);
    fn g_object_unref(obj: Widget);
}

pub(super) struct Controls {
    pub(super) button: Widget,
    popover: Widget,
    scroll: Widget,
    tree: Widget,
    offered: Cell<Option<Selection>>,
    escape: Cell<Option<Selection>>,
    copy: copy::Context,
    opening: RefCell<Option<(LinkCopyOffer, u32)>>,
}

impl Controls {
    pub(super) unsafe fn new() -> Self {
        let button = gtk_menu_button_new();
        gtk_button_set_image(button, gtk_image_new_from_icon_name(c"insert-link-symbolic".as_ptr(), 1));
        gtk_button_set_always_show_image(button, 1);
        accessible_name(button, super::caption(super::PaneLabel::OpenLink));
        gtk_widget_set_tooltip_text(button, super::caption(super::PaneLabel::OpenLink).as_ptr());
        gtk_widget_set_no_show_all(button, 1);
        let popover = gtk_popover_new(button);
        let store = gtk_list_store_new(2, 16usize << 2, 16usize << 2); // G_TYPE_STRING
        let tree = gtk_tree_view_new_with_model(store);
        g_object_unref(store); // tree owns the model
        gtk_tree_view_set_headers_visible(tree, 0);
        gtk_tree_view_set_activate_on_single_click(tree, 1);
        accessible_name(tree, super::caption(super::PaneLabel::OpenLink));
        let cell = gtk_cell_renderer_text_new();
        g_object_set(cell, c"ellipsize".as_ptr(), 3i32, ptr::null::<c_char>());
        let col = gtk_tree_view_column_new_with_attributes(super::caption(super::PaneLabel::Link).as_ptr(), cell, c"text".as_ptr(), 0i32, ptr::null::<c_char>());
        gtk_tree_view_column_set_sizing(col, 2); // GTK_TREE_VIEW_COLUMN_FIXED
        gtk_tree_view_column_set_expand(col, 1);
        gtk_tree_view_append_column(tree, col);
        gtk_tree_view_set_fixed_height_mode(tree, 1);
        let scroll = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
        // GTK_POLICY_NEVER ignores the scrolled child's minimum content width.
        // EXTERNAL keeps the horizontal bar hidden without discarding that request.
        gtk_scrolled_window_set_policy(scroll, 3, 1);
        gtk_container_add(scroll, tree);
        gtk_container_add(popover, scroll);
        gtk_widget_show_all(scroll);
        gtk_menu_button_set_popover(button, popover);
        Self { button, popover, scroll, tree, offered: Cell::new(None), escape: Cell::new(None), copy: Default::default(), opening: Default::default() }
    }

    pub(super) unsafe fn connect(&self, window: *mut c_void) {
        smallthingz_native_ui::mail::linux::reader_popover::fit(self.scroll, self.button);
        copy::connect(self, window);
        connect(self.tree, c"key-press-event", dismiss as *const (), window);
        connect(self.popover, c"map", opened as *const (), window);
        connect(self.popover, c"unmap", closed as *const (), window);
        connect(self.tree, c"row-activated", activated as *const (), window);
    }

    pub(super) unsafe fn update(&self, app: &App) {
        let scene = app.drawn_link_scene();
        let changed = self.copy.scene.borrow().as_ref().is_some_and(|s| scene.as_ref() != Some(s));
        let key = Selection::current(app);
        let visible = scene.is_some();
        if self.offered.get().is_some() && (self.offered.get() != key || !visible || changed) {
            self.opening.take();
            self.offered.set(None);
            self.escape.set(None);
            let epoch = self.copy.reset(self.tree);
            if self.copy.epoch.get() == epoch { gtk_popover_popdown(self.popover); }
        }
        gtk_widget_set_visible(self.button, i32::from(visible));
    }
}

unsafe extern "C" fn opened(_: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let c = &w.reader_links;
    c.escape.set(None);
    c.opening.take();
    let epoch = c.copy.reset(c.tree);
    if c.copy.epoch.get() != epoch { return; }
    c.offered.set(None);
    let store = gtk_tree_view_get_model(c.tree);
    gtk_list_store_clear(store);
    let Some((key, scene, count)) = w.app.try_borrow().ok().and_then(|app|
        Some((Selection::current(&app)?, app.drawn_link_scene()?, app.reader.links.len()))) else { return };
    if count == 0 { return; }
    for i in 0..count {
        if c.copy.epoch.get() != epoch { return; }
        let (title, target) = {
            let Ok(app) = w.app.try_borrow() else { return };
            let Some(link) = app.reader.links.get(i) else { return };
            (cstring(&row_title(&app.reader, link)), cstring(&link.target))
        };
        // GtkTreeModel insertion signals can synchronously close/reopen the chooser.
        gtk_list_store_insert_with_values(store, ptr::null_mut(), -1, 0i32, title.as_ptr(),
            1i32, target.as_ptr(), -1i32);
    }
    if c.copy.epoch.get() != epoch || !w.app.try_borrow().is_ok_and(|app|
        Selection::current(&app) == Some(key) && app.drawn_link_scene().as_ref() == Some(&scene)) { return; }
    c.offered.set(Some(key));
    c.copy.scene.replace(Some(scene));
    gtk_scrolled_window_set_min_content_height(c.scroll, (count.min(7) as i32 * 32).max(40));
    if c.copy.epoch.get() != epoch { return; }
    let first = gtk_tree_path_new_first();
    gtk_tree_view_set_cursor(c.tree, first, ptr::null_mut(), 0);
    gtk_tree_path_free(first);
    // Mapping precedes GTK's modal focus snapshot. Taking the tree's focus
    // here records a disappearing widget as the opener. GtkPopover handles
    // initial child focus after saving the real window focus.
}

unsafe extern "C" fn dismiss(_: Widget, event: Widget, data: Widget) -> c_int {
    let mut key = 0;
    if gdk_event_get_keyval(event, &mut key) == 0 || key != 0xff1b { return 0; }
    let w = &*data.cast::<Window>();
    let c = &w.reader_links;
    let current = w.app.try_borrow().ok().and_then(|a| Selection::current(&a));
    if current.is_none() || current != c.offered.get() { return 0; }
    c.opening.take();
    c.escape.set(current);
    gtk_popover_popdown(c.popover); // retain GTK's native closing transition
    1
}

fn return_after_escape(escape: Option<Selection>, opened: Option<Selection>,
                       current: Option<Selection>, eligible: bool) -> bool {
    eligible && escape.is_some() && escape == opened && escape == current
}

unsafe extern "C" fn closed(_: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let c = &w.reader_links;
    let opened = c.offered.take();
    let escape = c.escape.take();
    let opening = c.opening.take();
    let epoch = c.copy.reset(c.tree);
    if c.copy.epoch.get() != epoch { return; }
    gtk_list_store_clear(gtk_tree_view_get_model(c.tree));
    if c.copy.epoch.get() != epoch || gtk_widget_get_mapped(c.button) == 0 || gtk_widget_is_sensitive(c.button) == 0 { return; }
    if let Some((offer, time)) = opening {
        let root = gtk_widget_get_toplevel(c.button);
        if gtk_widget_get_mapped(c.popover) == 0 && gtk_window_has_toplevel_focus(root) != 0
            && gtk_widget_in_destruction(root) == 0 {
            activate_offer(w, &offer, time);
        }
        return;
    }
    if escape.is_none() { return; }
    let root = gtk_widget_get_toplevel(c.button);
    if gtk_window_has_toplevel_focus(root) == 0 { return; }
    let focus = gtk_window_get_focus(root);
    let within = focus.is_null() || focus == c.button || focus == c.popover
        || gtk_widget_is_ancestor(focus, c.popover) != 0;
    let current = w.app.try_borrow().ok().and_then(|a| Selection::current(&a));
    if return_after_escape(escape, opened, current, within) { gtk_widget_grab_focus(c.button); }
}

unsafe extern "C" fn activated(view: Widget, path: Widget, _: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let c = &w.reader_links;
    if view != c.tree || c.opening.borrow().is_some() { return; }
    let Some((_, offer)) = copy::model_offer(w, path, App::offer_reader_link) else { return };
    c.opening.replace(Some((offer, gtk_get_current_event_time())));
    c.escape.set(None);
    gtk_popover_popdown(c.popover); // unmap delivers this offer, never a fresh row lookup
}

/// Deliberate inline gesture or an activated chooser row after popdown.
pub(super) unsafe fn activate_offer(w: &Window, offer: &LinkCopyOffer, time: u32) -> bool {
    if w.publishing.get() { return false; }
    let action = w.app.try_borrow_mut().ok().and_then(|app| app.reader_link_action(offer));
    match action {
        Some(ReaderLinkAction::Compose(session)) => super::drafts::open_link_editor(&w.drafts, session, time),
        Some(ReaderLinkAction::Web(target)) => {
            let Ok(url) = CString::new(target) else { return false };
            launch(w, &url, time);
            true
        }
        None => false,
    }
}

unsafe fn launch(w: &Window, url: &CStr, time: u32) {
    let parent = gtk_widget_get_toplevel(w.reader_links.button);
    let mut error = ptr::null_mut();
    if gtk_show_uri_on_window(parent, url.as_ptr(), time, &mut error) == 0 {
        w.set_notice("Unable to open this link in a browser.");
    }
    if !error.is_null() { g_error_free(error); }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escape_only_returns_to_the_current_opener_not_after_replacement_or_other_focus() {
        let key = Selection { folder: 3, message: 4, generation: 5 };
        assert!(return_after_escape(Some(key), Some(key), Some(key), true));
        assert!(!return_after_escape(None, Some(key), Some(key), true)); // outside click or activation
        assert!(!return_after_escape(Some(key), None, Some(key), true)); // programmatic dismissal
        assert!(!return_after_escape(Some(key), Some(key), None, true)); // cleared selection
        assert!(!return_after_escape(Some(key), Some(key), Some(Selection { generation: 6, ..key }), true));
        assert!(!return_after_escape(Some(key), Some(key), Some(key), false)); // moved focus or hidden
    }

    #[test]
    fn embedded_mailto_in_authored_text_is_not_promoted_to_either_kind_of_menu_item() {
        let compose = smallthingz_native_ui::mail::draft_labels::DraftLabel::Compose.label(super::super::captions::catalogs());
        for (target, safe) in [("https://catalog.invalid/r?q=actual", "catalog.invalid".to_owned()),
                               ("mailto:team@example.invalid?body=actual", format!("{compose} — team@example.invalid"))] {
            for label in ["Contact (MaIlTo:?bcc=hidden)", "prefix &#x202e;MAILTO:elsewhere?body=secret",
                          "Contact: mai&#x2066;lto:?cc=private", "Contact: ma&#x200b;ilto:?to=private",
                          "prefix mMailTo:elsewhere?subject=private"] {
                let doc = ReaderDocument::from_html(&format!("<a href='{target}'>{label}</a>")).unwrap();
                assert_eq!(row_title(&doc, &doc.links[0]), safe);
                // Omit the authored suffix, not the destination of a later explicit activation.
                assert_eq!(doc.links[0].web_target().or_else(|| doc.links[0].mailto_target()), Some(target));
            }
        }
        assert!(contains_mailto("mAI\u{007f}LtO:?bcc=hidden"));
        assert!(!contains_mailto("mail\tto: Taylor"));
        let long = ReaderDocument::from_html(&format!(
            "<a href='https://catalog.invalid'>{} mailto:?bcc=hidden</a>", "ø".repeat(70))).unwrap();
        assert_eq!(row_title(&long, &long.links[0]), "catalog.invalid");
        for label in ["Mail to: Élodie", "Airmail tomorrow", "Use the mailto scheme"] {
            let doc = ReaderDocument::from_html(&format!("<a href='https://catalog.invalid'>{label}</a>")).unwrap();
            assert_eq!(row_title(&doc, &doc.links[0]), format!("catalog.invalid — {label}"));
        }
    }

    #[test]
    fn labels_show_readable_text_and_destination_not_the_request_query() {
        let doc = ReaderDocument::from_html("<a href='https://catalog.invalid/r?q=summary'>Read<br> Café</a>").unwrap();
        assert_eq!(row_title(&doc, &doc.links[0]), "catalog.invalid — Read Café");
        let plain_url = ReaderDocument::from_html("<a href='https://catalog.invalid/r?token=sample'>https://catalog.invalid/r?token=sample</a>").unwrap();
        assert_eq!(row_title(&plain_url, &plain_url.links[0]), "catalog.invalid");
        let long = ReaderDocument::from_html(&format!("<a href='https://catalog.invalid/r'>{}</a>", "ø".repeat(600))).unwrap();
        assert_eq!(row_title(&long, &long.links[0]), format!("catalog.invalid — {}…", "ø".repeat(64)));
        let mail = ReaderDocument::from_html("<a href='MAILTO:one@example.invalid?bcc=hidden@example.invalid'>Café</a>").unwrap();
        let compose = smallthingz_native_ui::mail::draft_labels::DraftLabel::Compose.label(super::super::captions::catalogs());
        assert_eq!(row_title(&mail, &mail.links[0]), format!("{compose} — one@example.invalid — Café"));
        let literal = ReaderDocument::from_html("<a href='mailto:?body=secret'>MAILTO:?body=other</a>").unwrap();
        assert_eq!(row_title(&literal, &literal.links[0]), compose);
        for (target, label, expected) in [
            ("one%2Btag%40example.invalid?to=secret&bcc=hidden", "Contact", " — one+tag@example.invalid — Contact"),
            ("other@example.invalid?body=private", "Contact", " — other@example.invalid — Contact"),
            ("?to=query@example.invalid&cc=copy&subject=private", "Contact", " — Contact"),
            ("r%E2%80%AEname@example.invalid", "Contact", " — Contact"), // decoded bidi override
            ("r%E2%80%8Bname@example.invalid", "Contact", " — Contact"), // zero-width space
            ("same@example.invalid", "same@example.invalid", " — same@example.invalid"),
        ] {
            let doc = ReaderDocument::from_html(&format!("<a href='mailto:{target}'>{label}</a>")).unwrap();
            assert_eq!(row_title(&doc, &doc.links[0]), format!("{compose}{expected}"));
        }
    }
}
