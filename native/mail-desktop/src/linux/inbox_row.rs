//! Project stored message metadata through the shared InboxRow contract.
use crate::calendar::InboxDateFormat;
use super::{captions::caption, gtk::*};
use crate::{catalog::StockLabel, store::{InboxAppearance, InboxPresentation, MessageRow}};
use smallthingz_native_ui::mail::inbox_row as sdk;
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ffi::{c_char, CStr, CString};
use std::sync::OnceLock;
mod cards;
pub(super) use cards::Cards;
mod summary;
mod date;
mod status;
pub(super) use status::{compose_icon, reader_arrow};
#[cfg(test)]
mod outgoing_tests;
#[cfg(test)]
mod order_tests;
pub(super) use date::Dates;

#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_list_box_get_adjustment(list: Widget) -> Widget;
    fn gtk_list_box_get_row_at_y(list: Widget, y: i32) -> Widget;
    fn gtk_adjustment_get_value(adj: Widget) -> f64;
    fn gtk_adjustment_get_lower(adj: Widget) -> f64;
    fn gtk_adjustment_get_page_size(adj: Widget) -> f64;
    fn gtk_adjustment_set_value(adj: Widget, value: f64);
    fn gtk_widget_get_allocation(w: Widget, out: *mut Allocation);
    fn gtk_widget_get_parent(w: Widget) -> Widget;
    fn gtk_container_check_resize(w: Widget);
    fn gtk_label_set_single_line_mode(label: Widget, single: i32);
}
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
    fn g_object_set_data(object: Widget, key: *const c_char, data: Widget);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
}
const TITLE: &CStr = c"mail-inbox-title-label";
const SUMMARY: &CStr = c"mail-inbox-summary-band";
const DATE_LABEL: &CStr = c"mail-inbox-date-label";

unsafe fn label(text: &CStr, dim: bool) -> Widget {
    unsafe {
        let w = gtk_label_new(text.as_ptr());
        gtk_label_set_single_line_mode(w, 1);
        gtk_label_set_xalign(w, 0.);
        gtk_label_set_ellipsize(w, 3);
        if dim {
            gtk_style_context_add_class(
                gtk_widget_get_style_context(w),
                c"mail-secondary".as_ptr(),
            );
        }
        w
    }
}

pub(super) fn detail_date(millis: i64) -> Option<String> { date::detail(millis) }
impl Dates {
    pub(super) fn reader_date(&self, ms: i64) -> Option<CString> {
        self.with(ms, InboxDateFormat::Contextual, CStr::to_owned)
    }
}
unsafe fn bold_prefix(widget: Widget, end: u32) {
    let attrs = pango_attr_list_new();
    let bold = pango_attr_weight_new(700);
    (*bold).end_index = end;
    pango_attr_list_insert(attrs, bold);
    gtk_label_set_attributes(widget, attrs);
    pango_attr_list_unref(attrs);
}

unsafe fn pack_date(item: Widget, line: Widget, millis: i64, unread: bool, dates: &Dates, mode: InboxDateFormat) {
    unsafe {
        let (date, visible) = dates.with(millis, mode, |text| (label(text, true), !text.to_bytes().is_empty()))
            .unwrap_or_else(|| (label(c"", true), false));
        if unread { bold_prefix(date, u32::MAX); }
        gtk_box_pack_end(line, date, 0, 0, 0);
        gtk_widget_set_no_show_all(date, 1);
        gtk_widget_set_visible(date, i32::from(visible));
        g_object_set_data(item, DATE_LABEL.as_ptr(), date);
    }
}

pub(super) unsafe fn refresh_dates(feed: Widget, messages: &[MessageRow], dates: &Dates, appearance: InboxAppearance) {
    for (index, message) in messages.iter().enumerate() {
        let Some(ms) = message.2.timestamp_ms else { continue };
        let row = gtk_list_box_get_row_at_index(feed, index as i32);
        if row.is_null() { continue; }
        let label = g_object_get_data(row, DATE_LABEL.as_ptr());
        if label.is_null() { continue; }
        let update = |text: &CStr| {
            if CStr::from_ptr(gtk_label_get_text(label)) != text {
                gtk_label_set_text(label, text.as_ptr());
                gtk_widget_set_visible(label, i32::from(!text.to_bytes().is_empty()));
                describe(row, message, &presentation(message, false, appearance));
            }
        };
        if dates.with(ms, appearance.date_format, &update).is_none() { update(c""); }
    }
}

fn status_description(read: Option<bool>, starred: bool) -> Option<&'static CStr> {
    let Some(read) = read else {
        return starred.then(|| caption(PaneLabel::Starred));
    };
    let state = caption(if read {
        PaneLabel::Read
    } else {
        PaneLabel::Unread
    });
    if !starred {
        return Some(state);
    }
    static COMBINED: [OnceLock<CString>; 2] = [OnceLock::new(), OnceLock::new()];
    Some(COMBINED[usize::from(read)].get_or_init(|| {
        let star = caption(PaneLabel::Starred);
        let bytes = [state.to_bytes(), b", ", star.to_bytes()].concat();
        CString::new(bytes).expect("captions are NUL-free")
    }))
}

unsafe fn describe(item: Widget, row: &MessageRow, presented: &InboxPresentation<'_>) {
    let state = status_description(row.2.read, presented.plan & sdk::FILLED_STAR != 0)
        .and_then(|s| s.to_str().ok()).unwrap_or("");
    let (lead, excerpt) = presented.spoken_summary();
    let date = g_object_get_data(item, DATE_LABEL.as_ptr());
    let date = if date.is_null() { "" } else { CStr::from_ptr(gtk_label_get_text(date)).to_str().unwrap_or("") };
    let mut description = String::new();
    for field in [state, lead, excerpt, date].into_iter().filter(|s| !s.is_empty()) {
        if !description.is_empty() { description.push_str(", "); }
        description.push_str(field);
    }
    accessible_description(item, &cstring(&description));
}

fn presentation(row: &MessageRow, selected: bool, appearance: InboxAppearance) -> InboxPresentation<'_> {
    static LABELS: OnceLock<(&str, &str, &str, &str, &str)> = OnceLock::new();
    let &(subject, to, unknown_recipient, unknown_sender, encrypted_preview) = LABELS.get_or_init(|| {
        let ids = super::captions::catalogs();
        (super::captions::no_subject(), StockLabel::MessageTo.label(ids),
            StockLabel::UnknownRecipient.label(ids), StockLabel::UnknownSender.label(ids), StockLabel::EncryptedPreview.label(ids))
    });
    row.inbox_presentation_with(subject, to, unknown_recipient, unknown_sender, encrypted_preview, selected, appearance)
}

unsafe fn bind_text(item: Widget, content: Widget, title: Widget, row: &MessageRow, view: &InboxPresentation<'_>) {
    let headline = cstring(view.headline());
    gtk_label_set_text(title, headline.as_ptr());
    let band = summary::pack(content, title, view);
    g_object_set_data(item, SUMMARY.as_ptr(), band);
    if !band.is_null() { gtk_widget_show_all(band); }
    accessible_name(item, &headline);
    describe(item, row, view);
}

// A subject can gain or lose its secondary band. Preserve the first visible
// message and the clipped pixels within it, not a stale absolute scroll value.
pub(super) struct ScrollAnchor { index: i32, offset: f64 }
unsafe fn allocation(row: Widget) -> Allocation {
    let mut a = std::mem::MaybeUninit::uninit();
    gtk_widget_get_allocation(row, a.as_mut_ptr());
    a.assume_init()
}
fn intersects(a: &Allocation, top: f64, height: f64) -> bool {
    height > 0. && f64::from(a.y) < top + height && f64::from(a.y) + f64::from(a.height) > top
}
pub(super) unsafe fn row_in_view(feed: Widget, index: usize) -> bool {
    let row = gtk_list_box_get_row_at_index(feed, index as i32);
    let adj = gtk_list_box_get_adjustment(feed);
    let focus = gtk_window_get_focus(gtk_widget_get_toplevel(feed));
    !row.is_null() && !adj.is_null() && !focus.is_null() && gtk_widget_has_focus(focus) != 0
        && gtk_widget_get_mapped(row) != 0 && intersects(&allocation(row), gtk_adjustment_get_value(adj), gtk_adjustment_get_page_size(adj))
}
impl ScrollAnchor {
    pub(super) unsafe fn capture(feed: Widget) -> Option<Self> {
        if gtk_widget_get_mapped(feed) == 0 { return None; }
        let adj = gtk_list_box_get_adjustment(feed);
        if adj.is_null() { return None; }
        let value = gtk_adjustment_get_value(adj);
        let row = gtk_list_box_get_row_at_y(feed, value as i32);
        if row.is_null() { return None; }
        Some(Self { index: gtk_list_box_row_get_index(row), offset: value - f64::from(allocation(row).y) })
    }

    pub(super) unsafe fn restore(self, feed: Widget) {
        if gtk_widget_get_mapped(feed) == 0 { return; }
        if let Some(row) = ViewportRow::bind(feed, self.index, Some(self.offset)) {
            row.restore(feed, None);
        }
    }
}

// The old ordinal is meaningful only on its original page. Retain an ID across
// a same-folder data refresh, except at the actual scroll origin: arrivals
// belong at the top there, even if the previous first message survives.
pub(super) enum ArrivalAnchor { Top, Message(i64, f64) }
impl ArrivalAnchor {
    pub(super) unsafe fn capture(feed: Widget, messages: &[MessageRow]) -> Option<Self> {
        if gtk_widget_get_mapped(feed) == 0 { return None; }
        let adj = gtk_list_box_get_adjustment(feed);
        if adj.is_null() { return None; }
        if gtk_adjustment_get_value(adj) == gtk_adjustment_get_lower(adj) { return Some(Self::Top); }
        let anchor = ScrollAnchor::capture(feed)?;
        Some(Self::Message(messages.get(usize::try_from(anchor.index).ok()?)?.0, anchor.offset))
    }

    pub(super) unsafe fn bind(self, feed: Widget, messages: &[MessageRow]) -> Option<ViewportRow> {
        let (index, offset) = match self {
            Self::Top => (0, None),
            Self::Message(id, offset) => (messages.iter().position(|m| m.0 == id)? as i32, Some(offset)),
        };
        ViewportRow::bind(feed, index, offset)
    }
}

// Hold this exact mounted successor through native focus/size notifications.
// A nested rebuild cannot turn its former index into another scroll target.
pub(super) struct ViewportRow { row: Widget, offset: Option<f64> }
impl ViewportRow {
    unsafe fn bind(feed: Widget, index: i32, offset: Option<f64>) -> Option<Self> {
        let row = gtk_list_box_get_row_at_index(feed, index);
        (!row.is_null()).then(|| Self { row: g_object_ref(row), offset })
    }

    pub(super) unsafe fn restore(self, feed: Widget, focused: Option<usize>) {
        let mounted = || gtk_widget_get_mapped(self.row) != 0 && gtk_widget_get_parent(self.row) == feed;
        if !mounted() { return; }
        gtk_container_check_resize(gtk_widget_get_toplevel(feed));
        if !mounted() { return; }
        let adj = gtk_list_box_get_adjustment(feed);
        if adj.is_null() { return; }
        let mut value = match self.offset {
            None => gtk_adjustment_get_lower(adj),
            Some(offset) => {
                let a = allocation(self.row);
                if a.y < 0 || a.height <= 0 { return; }
                f64::from(a.y) + offset.clamp(0., f64::from(a.height - 1))
            }
        };
        if let Some(index) = focused {
            let row = gtk_list_box_get_row_at_index(feed, index as i32);
            let focus = gtk_window_get_focus(gtk_widget_get_toplevel(feed));
            if !row.is_null() && !focus.is_null() && gtk_widget_has_focus(focus) != 0
                && (focus == row || gtk_widget_is_ancestor(focus, row) != 0) {
                let a = allocation(row);
                let page = gtk_adjustment_get_page_size(adj);
                if page > 0. && !intersects(&a, value, page) {
                    // Small prepends can leave a focused row in view. Only a
                    // real conflict moves the viewport enough to reveal it.
                    let start = f64::from(a.y);
                    value = if start < value { start } else { start + f64::from(a.height).min(page) - page };
                }
            }
        }
        gtk_adjustment_set_value(adj, value);
    }
}
impl Drop for ViewportRow {
    fn drop(&mut self) { unsafe { g_object_unref(self.row); } }
}

pub(super) unsafe fn reproject(feed: Widget, messages: &[MessageRow], open: Option<i64>, appearance: InboxAppearance) {
    for (index, msg) in messages.iter().enumerate() {
        let item = gtk_list_box_get_row_at_index(feed, index as i32);
        if item.is_null() { continue; }
        let band = g_object_get_data(item, SUMMARY.as_ptr());
        if !band.is_null() {
            g_object_set_data(item, SUMMARY.as_ptr(), std::ptr::null_mut());
            gtk_widget_destroy(band);
        }
        let title = g_object_get_data(item, TITLE.as_ptr());
        bind_text(item, gtk_bin_get_child(item), title, msg, &presentation(msg, open == Some(msg.0), appearance));
    }
}

pub(super) unsafe fn new(row: &MessageRow, selected: bool, dates: &Dates, appearance: InboxAppearance) -> Widget {
    let meta = &row.2;
    let presented = presentation(row, selected, appearance);
    let unread = presented.plan & sdk::BOLD != 0;
    unsafe {
        let item = gtk_list_box_row_new(); // GTK supplies the native ATK list-item role and selection.
        let style = gtk_widget_get_style_context(item);
        gtk_style_context_add_class(style, c"mail-inbox-row".as_ptr());
        let content = gtk_box_new(1, 3);
        gtk_widget_set_margin_start(content, 12);
        gtk_widget_set_margin_end(content, 12);
        gtk_widget_set_margin_top(content, 8);
        gtk_widget_set_margin_bottom(content, 8);
        gtk_container_add(item, content);
        let headline = gtk_box_new(0, 6);
        gtk_box_pack_start(content, headline, 0, 0, 0);
        let title_widget = label(c"", false);
        g_object_set_data(item, TITLE.as_ptr(), title_widget);
        status::pack_title(headline, title_widget, presented.plan);
        if unread {
            gtk_style_context_add_class(style, c"mail-unread".as_ptr());
            bold_prefix(title_widget, u32::MAX);
        }
        if presented.plan & sdk::ATTACHMENT != 0 {
            gtk_box_pack_start(headline, status::attachment_icon(), 0, 0, 0);
        }
        if let Some(ms) = meta.timestamp_ms {
            pack_date(item, headline, ms, unread, dates, appearance.date_format);
        }
        bind_text(item, content, title_widget, row, &presented);
        item
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn window_refresh_retains_selection_until_visible_rows_change() {
    use super::{async_reader::AsyncReader, combo_changed, message_chosen, Window};
    use crate::{tests::Fixture, App};
    use std::{env, process::Command, ptr};
    const CHILD: &str = "MAIL_GTK_REFRESH_TEST_CHILD";
    if env::var_os(CHILD).is_none() {
        let sandbox = Fixture::new();
        let base = sandbox.path().with_file_name("config");
        let module = module_path!().split_once("::").unwrap().1;
        let test = format!("{module}::window_refresh_retains_selection_until_visible_rows_change");
        let status = Command::new(env::current_exe().unwrap())
            .args(["--ignored", "--exact", &test])
            .env(CHILD, "1").env("XDG_CONFIG_HOME", &base)
            .env("XDG_DATA_HOME", base.with_file_name("data"))
            .env("XDG_CACHE_HOME", base.with_file_name("cache"))
            .env("DBUS_SESSION_BUS_ADDRESS", "unix:path=/dev/null")
            .env("GSETTINGS_BACKEND", "memory").env("NO_AT_BRIDGE", "1")
            .env("LANGUAGE", "fr")
            .status().unwrap();
        assert!(status.success());
        return;
    }
    unsafe extern "C" {
        fn gtk_grab_add(owner: Widget);
        fn gtk_grab_remove(owner: Widget);
        fn gtk_window_set_focus(window: Widget, focus: Widget);
        fn g_free(ptr: Widget);
        fn g_object_ref(object: Widget) -> Widget;
        fn g_object_unref(object: Widget);
        fn atk_object_get_description(object: Widget) -> *const c_char;
        fn atk_object_get_name(object: Widget) -> *const c_char;
    }
    let f = Fixture::new();
    f.populate();
    f.exec(c"UPDATE folders SET name='Boîte & 📨' WHERE id=1;
        UPDATE messages SET subject=NULL WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
        VALUES(12,1,'(No subject)',0,0,1000),
              (13,1,'  '||char(160),0,0,999),
              (14,1,'  Fold'||char(0,13,10,9)||'body ',0,0,998);");
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let mut window = Box::new(Window::new(App::open(&f.path()), root, AsyncReader::new(&f.path()).unwrap()));
        let data = ptr::from_mut(&mut *window).cast();
        window.async_reader.connect(data).unwrap();
        let chooser = window.folders.chooser();
        connect(chooser, c"changed", combo_changed as *const (), data);
        window.publish(None);
        gtk_widget_show_all(root);
        let feed = window.feed;
        let second = || gtk_list_box_get_row_at_index(feed, 1);
        assert_ne!(gtk_widget_get_mapped(second()), 0);
        let first = gtk_list_box_get_row_at_index(feed, 0);
        let spoken = |row| {
            let name = atk_object_get_name(gtk_widget_get_accessible(row));
            assert!(!name.is_null());
            CStr::from_ptr(name)
        };
        let check_title = |name: &CStr, actionable: bool| {
            unsafe extern "C" {
                fn atk_action_get_name(action: Widget, index: i32) -> *const c_char;
                fn atk_action_do_action(action: Widget, index: i32) -> i32;
                fn atk_selection_ref_selection(selection: Widget, index: i32) -> Widget;
            }
            assert_ne!(gtk_widget_get_mapped(chooser), 0);
            assert_eq!(gtk_widget_is_sensitive(chooser) != 0, actionable);
            let a = gtk_widget_get_accessible(chooser);
            assert_eq!(spoken(chooser), caption(PaneLabel::Folders));
            let press = atk_action_get_name(a, 0);
            assert!(!press.is_null());
            assert_eq!(CStr::from_ptr(press), c"press");
            if !actionable { assert_eq!(atk_action_do_action(a, 0), 0); }
            let selected = atk_selection_ref_selection(a, 0);
            assert!(!selected.is_null());
            let value = atk_object_get_name(selected);
            assert!(!value.is_null());
            assert_eq!(CStr::from_ptr(value), name);
            g_object_unref(selected);
        };
        let check_folder = |index: i32, name: &CStr, expected_icon: &CStr| {
            #[repr(C)]
            struct TreeIter { stamp: i32, slots: [Widget; 3] }
            unsafe extern "C" {
                fn gtk_image_get_icon_name(image: Widget, name: *mut *const c_char, size: *mut i32);
                fn gtk_widget_get_tooltip_text(widget: Widget) -> *mut c_char;
                fn gtk_combo_box_get_model(combo: Widget) -> Widget;
                fn gtk_tree_model_iter_nth_child(model: Widget, iter: *mut TreeIter, parent: *const TreeIter, n: i32) -> i32;
                fn gtk_tree_model_get(model: Widget, iter: *const TreeIter, ...);
            }
            let row = gtk_list_box_get_row_at_index(window.folders.rail(), index);
            assert_eq!(spoken(row), name);
            let tooltip = gtk_widget_get_tooltip_text(row);
            assert!(!tooltip.is_null());
            assert_eq!(CStr::from_ptr(tooltip), name);
            g_free(tooltip.cast());
            let mut icon = ptr::null();
            gtk_image_get_icon_name(gtk_bin_get_child(row), &mut icon, ptr::null_mut());
            assert!(!icon.is_null());
            assert_eq!(CStr::from_ptr(icon), expected_icon);
            let model = gtk_combo_box_get_model(window.folders.chooser());
            let mut iter = std::mem::MaybeUninit::uninit();
            assert_ne!(gtk_tree_model_iter_nth_child(model, iter.as_mut_ptr(), ptr::null(), index), 0);
            let (mut label, mut chooser_icon) = (ptr::null_mut::<c_char>(), ptr::null_mut::<c_char>());
            gtk_tree_model_get(model, iter.as_ptr(), 0i32, &mut label as *mut *mut c_char,
                1i32, &mut chooser_icon as *mut *mut c_char, -1i32);
            assert!(!label.is_null() && !chooser_icon.is_null());
            assert_eq!(CStr::from_ptr(label), name);
            assert_eq!(CStr::from_ptr(chooser_icon), expected_icon);
            g_free(label.cast());
            g_free(chooser_icon.cast());
        };
        check_folder(0, c"Boîte & 📨", c"smallthingz-mail-inbox-symbolic");
        let fallback = smallthingz_native_ui::mail::draft_labels::DraftLabel::NoSubject.label(&["fr"]);
        assert_ne!(fallback, "(No subject)");
        assert_eq!(spoken(first).to_bytes(), fallback.as_bytes());
        assert_eq!(spoken(second()), c"(No subject)");
        for (index, expected) in [(2, c"  \u{a0}"), (3, c"  Fold body ")] {
            let row = gtk_list_box_get_row_at_index(feed, index);
            assert_eq!(spoken(row), expected);
            message_chosen(feed, row, data);
            assert_eq!(CStr::from_ptr(gtk_label_get_text(window.title)), expected);
        }
        message_chosen(feed, first, data);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.title)).to_bytes(), fallback.as_bytes());
        // Hold each row across rebuild so its address cannot be recycled.
        let before = g_object_ref(second());
        gtk_widget_grab_focus(before);
        gtk_list_box_select_row(feed, before);
        window.refresh_loaded();
        assert_eq!(second(), before);
        assert_eq!(gtk_window_get_focus(root), before);
        assert_eq!(gtk_list_box_get_selected_row(feed), before);
        assert_eq!(window.app.borrow().message_id, Some(10));

        let date = g_object_get_data(before, DATE_LABEL.as_ptr());
        assert!(!date.is_null());
        let key = window.app.borrow().reader_header_key();
        let app = window.app.borrow();
        let ms = app.messages[1].2.timestamp_ms.unwrap();
        let seconds = ms.div_euclid(1000);
        for now in [seconds, seconds + 86_400] {
            let dates = Dates::at(now);
            refresh_dates(feed, &app.messages, &dates, InboxAppearance::default());
            let expected = dates.with(ms, InboxDateFormat::Contextual, CStr::to_owned).unwrap();
            assert_eq!(CStr::from_ptr(gtk_label_get_text(date)), expected.as_c_str());
            let info = atk_object_get_description(gtk_widget_get_accessible(before));
            assert!(!info.is_null());
            assert!(CStr::from_ptr(info).to_bytes().ends_with(expected.to_bytes()));
            assert_eq!(second(), before);
        }
        drop(app);
        window.refresh_dates();
        let rebound = g_object_ref(second());
        assert_eq!(rebound, before);
        assert_eq!(gtk_window_get_focus(root), rebound);
        assert_eq!(gtk_list_box_get_selected_row(feed), rebound);
        assert_eq!(window.app.borrow().reader_header_key(), key);
        g_object_unref(before);
        message_chosen(feed, rebound, data);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(window.title)), c"(No subject)");

        f.exec(c"PRAGMA busy_timeout=5000; UPDATE messages SET subject='Updated' WHERE id=12;");
        window.refresh_loaded();
        assert_ne!(second(), rebound);
        assert_eq!(window.app.borrow().messages[1].1, "Updated");
        g_object_unref(rebound);
        f.exec(c"PRAGMA busy_timeout=5000; UPDATE folders SET type='sent' WHERE id=1");
        window.refresh_loaded();
        assert_eq!(window.app.borrow().folder_id, Some(1));
        check_folder(0, c"Boîte & 📨", c"smallthingz-mail-sent-symbolic");

        // Move the keyboard cursor off the open reader. An arrival changes both row indices.
        let by_id = |id| {
            let index = window.app.borrow().messages.iter().position(|m| m.0 == id).unwrap();
            gtk_list_box_get_row_at_index(feed, index as i32)
        };
        let cursor = by_id(10);
        gtk_widget_grab_focus(cursor);
        gtk_list_box_select_row(feed, cursor);
        let focus = crate::linux::refresh_focus::RowFocus::capture(&window, root).unwrap();
        f.exec(c"INSERT INTO messages(id,folder_id,subject,deleted,empty,date)
            SELECT 4294967401,1,'Latest',0,0,MAX(date)+1000 FROM messages;");
        let change = window.refresh_loaded();
        assert_eq!(change, crate::FeedChange::SameFolder);
        focus.restore(&window, window.account.refresh(), change);
        assert_eq!(gtk_list_box_row_get_index(by_id(10)), 1);
        assert_eq!(gtk_list_box_get_selected_row(feed), by_id(10));
        assert_eq!(gtk_window_get_focus(root), by_id(10));
        assert_eq!(window.app.borrow().message_id, Some(12));
        assert_eq!(window.open_index.get(), gtk_list_box_row_get_index(by_id(12)));

        // A popup can take the GTK grab without taking the old keyboard focus.
        // It can also appear after capture while GTK is replacing rows.
        gtk_grab_add(window.settings);
        assert!(crate::linux::refresh_focus::RowFocus::capture(&window, root).is_none());
        gtk_window_set_focus(root, ptr::null_mut());
        gtk_list_box_select_row(feed, by_id(12));
        focus.restore(&window, window.account.refresh(), change);
        assert!(gtk_window_get_focus(root).is_null());
        assert_eq!(gtk_list_box_get_selected_row(feed), by_id(12));
        gtk_grab_remove(window.settings);
        focus.restore(&window, window.account.refresh(), change);
        assert_eq!(gtk_window_get_focus(root), by_id(10));
        assert_eq!(gtk_list_box_get_selected_row(feed), by_id(12));

        // Losing the highlighted row leaves the surviving reader selected.
        f.exec(c"UPDATE messages SET deleted=1 WHERE id=10;");
        window.refresh_loaded();
        assert_eq!(gtk_list_box_get_selected_row(feed), by_id(12));
        assert_eq!(window.app.borrow().message_id, Some(12));

        // Android owns one local Outbox. The account's ordinary folder can
        // literally be named the same as its localized caption. Neither glyph
        // nor activation can be keyed by display text.
        f.exec(c"PRAGMA busy_timeout=5000; ALTER TABLE folders ADD COLUMN local_only INTEGER;
            INSERT INTO folders(id,name,server_id,visible,type,local_only) VALUES
            (42,'K9MAIL_INTERNAL_OUTBOX',NULL,1,'outbox',1),
            (57,'Boîte d’envoi','remote-copy',1,'regular',0);");
        window.refresh_loaded();
        for (id, raw, glyph) in [
            (42, "K9MAIL_INTERNAL_OUTBOX", c"smallthingz-mail-outbox-symbolic"),
            (57, "Boîte d’envoi", c"smallthingz-mail-folder-symbolic"),
            (42, "K9MAIL_INTERNAL_OUTBOX", c"smallthingz-mail-outbox-symbolic"),
        ] {
            let index = window.app.borrow().folders.iter().position(|row| row.id == id && row.name == raw).unwrap() as i32;
            gtk_combo_box_set_active(chooser, index); // through the mapped changed handler, not a text lookup
            let name = c"Boîte d’envoi";
            check_folder(index, name, glyph);
            assert_eq!(window.app.borrow().folder_id, Some(id));
            assert_eq!(gtk_list_box_get_row_at_index(window.folders.rail(), index), gtk_list_box_get_selected_row(window.folders.rail()));
            assert_eq!(gtk_combo_box_get_active(window.folders.chooser()), index);
            check_title(name, true);
        }
        // The synthetic Maildir mirror, unlike an account's similarly named
        // folder, owns its one Inbox. Full publication must use the same caption.
        let mirror = f.path().with_file_name("mirror.db");
        let source = f.path().with_file_name("maildir");
        for dir in ["cur", "new", "tmp"] { std::fs::create_dir_all(source.join(dir)).unwrap(); }
        crate::sync::configure_maildir(&mirror, &source).unwrap();
        gtk_widget_grab_focus(chooser);
        std::fs::rename(mirror, f.path()).unwrap();
        window.refresh_loaded();
        let inbox = c"Boîte de réception";
        check_folder(0, inbox, c"smallthingz-mail-inbox-symbolic");
        check_title(inbox, false);
        assert_eq!(gtk_window_get_focus(root), window.account.choose());
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}
