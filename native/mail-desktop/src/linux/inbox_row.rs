//! Project stored message metadata through the shared InboxRow contract.
use super::{captions::caption, gtk::*};
use crate::store::MessageRow;
use smallthingz_native_ui::mail::inbox_row as sdk;
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ffi::{c_char, CStr, CString};
use std::sync::OnceLock;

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

pub(super) unsafe fn local_date(millis: i64) -> Option<CString> {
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
        let result = CStr::from_ptr(text).to_owned();
        g_free(text.cast());
        Some(result)
    }
}
unsafe fn pack_date(line: Widget, millis: i64) {
    unsafe {
        if let Some(text) = local_date(millis) {
            gtk_box_pack_end(line, label(&text, true), 0, 0, 0);
        }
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

pub(super) unsafe fn new(row: &MessageRow, selected: bool) -> Widget {
    let meta = &row.2;
    let sender = if meta.sender.is_empty() {
        &meta.address
    } else {
        &meta.sender
    };
    let title = row.1.trim();
    let sender = sender.trim();
    let preview = meta.preview.trim();
    let flag = |yes, value| if yes { value } else { 0 };
    let flags = flag(meta.read != Some(false), sdk::READ)
        | flag(selected, sdk::SELECTED)
        | flag(meta.starred == Some(true), sdk::STARRED)
        | flag(!title.is_empty(), sdk::HAS_SUBJECT)
        | flag(
            !preview.is_empty() && preview != title && preview != sender,
            sdk::HAS_PREVIEW,
        );
    let plan = sdk::stui_mail_inbox_row_v1_project(flags, 1, 1) as u32;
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
        let subject = if plan & sdk::NO_SUBJECT != 0 {
            "(No subject)"
        } else {
            title
        };
        let title_widget = label(&cstring(subject), false);
        gtk_box_pack_start(headline, title_widget, 1, 1, 0);
        if plan & sdk::BOLD != 0 {
            gtk_style_context_add_class(style, c"mail-unread".as_ptr());
            let attrs = pango_attr_list_new();
            pango_attr_list_insert(attrs, pango_attr_weight_new(700));
            gtk_label_set_attributes(title_widget, attrs);
            pango_attr_list_unref(attrs);
        }
        if let Some(ms) = meta.timestamp_ms {
            pack_date(headline, ms);
        }
        if plan & sdk::FILLED_STAR != 0 {
            let star = gtk_image_new_from_icon_name(c"starred-symbolic".as_ptr(), 1);
            // The row owns the spoken status; this image is decorative.
            accessible_name(star, c"");
            gtk_box_pack_end(headline, star, 0, 0, 0);
        }
        if !sender.is_empty() && sender != subject {
            gtk_box_pack_start(content, label(&cstring(sender), false), 0, 0, 0);
        }
        if plan & sdk::APPEND_EXCERPT != 0 {
            gtk_box_pack_start(content, label(&cstring(preview), true), 0, 0, 0);
        }
        accessible_name(item, &cstring(subject));
        if let Some(description) = status_description(meta.read, plan & sdk::FILLED_STAR != 0) {
            accessible_description(item, description);
        }
        item
    }
}
