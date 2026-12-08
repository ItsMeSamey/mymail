//! Project stored message metadata through the shared InboxRow contract.
use super::{captions::caption, gtk::*};
use crate::store::MessageRow;
use smallthingz_native_ui::mail::inbox_row as sdk;
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ffi::{c_char, CStr, CString};
use std::sync::OnceLock;
mod summary;

#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_date_time_new_from_unix_local(seconds: i64) -> Widget;
    fn g_date_time_format(date: Widget, format: *const c_char) -> *mut c_char;
    fn g_date_time_unref(date: Widget);
    fn g_free(ptr: Widget);
}
#[link(name = "libgtk-3.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn gtk_label_set_single_line_mode(label: Widget, single: i32);
}
#[link(name = "libgobject-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_object_set_data(object: Widget, key: *const c_char, data: Widget);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
}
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

unsafe fn with_local_date<T>(millis: i64, read: impl FnOnce(&CStr) -> T) -> Option<T> {
    unsafe {
        let date = g_date_time_new_from_unix_local(millis.div_euclid(1000));
        if date.is_null() {
            return None;
        }
        let text = g_date_time_format(date, c"%x".as_ptr());
        g_date_time_unref(date);
        if text.is_null() {
            return None;
        }
        let result = read(CStr::from_ptr(text));
        g_free(text.cast());
        Some(result)
    }
}
pub(super) unsafe fn local_date(millis: i64) -> Option<CString> {
    unsafe { with_local_date(millis, CStr::to_owned) }
}
unsafe fn bold_prefix(widget: Widget, end: u32) {
    let attrs = pango_attr_list_new();
    let bold = pango_attr_weight_new(700);
    (*bold).end_index = end;
    pango_attr_list_insert(attrs, bold);
    gtk_label_set_attributes(widget, attrs);
    pango_attr_list_unref(attrs);
}

unsafe fn pack_date(item: Widget, line: Widget, millis: i64, unread: bool) {
    unsafe {
        if let Some(date) = with_local_date(millis, |text| label(text, true)) {
            if unread { bold_prefix(date, u32::MAX); }
            gtk_box_pack_end(line, date, 0, 0, 0);
            // This child lives with its row and is only read while the row is mounted.
            g_object_set_data(item, DATE_LABEL.as_ptr(), date);
        }
    }
}

pub(super) unsafe fn dates_match(feed: Widget, messages: &[MessageRow]) -> bool {
    messages.iter().enumerate().all(|(index, message)| unsafe {
        let Some(ms) = message.2.timestamp_ms else { return true };
        let row = gtk_list_box_get_row_at_index(feed, index as i32);
        if row.is_null() { return false; }
        let label = g_object_get_data(row, DATE_LABEL.as_ptr());
        let painted = (!label.is_null()).then(|| CStr::from_ptr(gtk_label_get_text(label)));
        with_local_date(ms, |text| Some(text) == painted).unwrap_or(painted.is_none())
    })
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

pub(super) unsafe fn new(row: &MessageRow, selected: bool) -> Widget {
    let meta = &row.2;
    let presented = row.inbox_presentation(super::captions::no_subject(), selected);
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
        let subject_text = cstring(&presented.subject);
        let title_widget = label(&subject_text, false);
        gtk_box_pack_start(headline, title_widget, 1, 1, 0);
        if unread {
            gtk_style_context_add_class(style, c"mail-unread".as_ptr());
            bold_prefix(title_widget, u32::MAX);
        }
        if let Some(ms) = meta.timestamp_ms {
            pack_date(item, headline, ms, unread);
        }
        summary::pack(content, title_widget, &presented);
        accessible_name(item, &subject_text);
        let state = status_description(meta.read, presented.plan & sdk::FILLED_STAR != 0)
            .and_then(|s| s.to_str().ok()).unwrap_or("");
        let (sender, excerpt) = presented.spoken_summary();
        let date = g_object_get_data(item, DATE_LABEL.as_ptr());
        let date = if date.is_null() { "" } else { CStr::from_ptr(gtk_label_get_text(date)).to_str().unwrap_or("") };
        let mut description = String::new();
        for field in [state, sender, excerpt, date].into_iter().filter(|s| !s.is_empty()) {
            if !description.is_empty() { description.push_str(", "); }
            description.push_str(field);
        }
        if !description.is_empty() {
            accessible_description(item, &cstring(&description));
        }
        item
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn window_refresh_retains_selection_until_visible_rows_change() {
    use super::{async_reader::AsyncReader, message_chosen, Window};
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
        fn g_object_ref(object: Widget) -> Widget;
        fn g_object_unref(object: Widget);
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
        window.publish();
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
        let check_folder = |expected_icon: &CStr| {
            #[repr(C)]
            struct TreeIter { stamp: i32, slots: [Widget; 3] }
            unsafe extern "C" {
                fn gtk_bin_get_child(bin: Widget) -> Widget;
                fn gtk_image_get_icon_name(image: Widget, name: *mut *const c_char, size: *mut i32);
                fn gtk_widget_get_tooltip_text(widget: Widget) -> *mut c_char;
                fn gtk_combo_box_get_model(combo: Widget) -> Widget;
                fn gtk_tree_model_get_iter_first(model: Widget, iter: *mut TreeIter) -> i32;
                fn gtk_tree_model_get(model: Widget, iter: *const TreeIter, ...);
            }
            let row = gtk_list_box_get_row_at_index(window.folders.rail(), 0);
            let name = c"Boîte & 📨";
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
            assert_ne!(gtk_tree_model_get_iter_first(model, iter.as_mut_ptr()), 0);
            let (mut label, mut chooser_icon) = (ptr::null_mut::<c_char>(), ptr::null_mut::<c_char>());
            gtk_tree_model_get(model, iter.as_ptr(), 0i32, &mut label as *mut *mut c_char,
                1i32, &mut chooser_icon as *mut *mut c_char, -1i32);
            assert!(!label.is_null() && !chooser_icon.is_null());
            assert_eq!(CStr::from_ptr(label), name);
            assert_eq!(CStr::from_ptr(chooser_icon), expected_icon);
            g_free(label.cast());
            g_free(chooser_icon.cast());
        };
        check_folder(c"smallthingz-mail-inbox-symbolic");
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
        gtk_label_set_text(date, c"Previous locale's date".as_ptr());
        window.refresh_loaded();
        let rebound = g_object_ref(second());
        assert_ne!(rebound, before);
        g_object_unref(before);
        assert!(dates_match(feed, &window.app.borrow().messages));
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
        check_folder(c"smallthingz-mail-sent-symbolic");
        window.async_reader.close();
        gtk_widget_destroy(root);
    }
}
