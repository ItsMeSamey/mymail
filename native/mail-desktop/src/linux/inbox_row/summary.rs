use super::{g_object_get_data, g_object_set_data, gtk_label_set_single_line_mode, label};
use crate::linux::gtk::*;
use crate::store::InboxPresentation;
use smallthingz_native_ui::core_ui::gtk3::{style_label_prefix, PrefixStyle};
use smallthingz_native_ui::mail::inbox_row as sdk;
use std::ffi::{c_char, c_ulong, CStr};
use std::ptr::NonNull;

unsafe extern "C" {
    fn gtk_label_set_lines(label: Widget, lines: i32);
    fn gtk_widget_set_valign(widget: Widget, align: i32);
    fn g_signal_connect_object(object: Widget, signal: *const c_char,
        callback: unsafe extern "C" fn(Widget, Widget), target: Widget, flags: u32) -> c_ulong;
}

const LEAD_END: &CStr = c"mail-summary-lead-end";

// The label inherits secondary ink from the Mail theme. Give the lead the
// primary label's live ink, including selection, hover and high contrast.
unsafe extern "C" fn primary_ink(title: Widget, summary: Widget) {
    let Some(title) = NonNull::new(title) else { return };
    let end = g_object_get_data(summary, LEAD_END.as_ptr()) as usize;
    // The object-bound signal keeps the target alive. Don't replay a write
    // superseded by a synchronous observer, or replace unrelated attributes.
    let _ = style_label_prefix(summary, Some(end), PrefixStyle::InkFrom(title));
}

pub(super) unsafe fn pack(content: Widget, title: Widget, row: &InboxPresentation<'_>) -> Widget {
    let (lead, excerpt) = (row.summary_lead(), row.excerpt);
    let starred = row.plan & sdk::FILLED_STAR != 0;
    let has_text = !lead.is_empty() || !excerpt.is_empty();
    if !starred && !has_text { return std::ptr::null_mut(); }
    let band = gtk_box_new(0, 8);
    gtk_box_pack_start(content, band, 0, 0, 0);
    if has_text {
        let text = cstring(&[lead, row.separator, excerpt].concat());
        let summary = label(&text, !excerpt.is_empty());
        gtk_label_set_single_line_mode(summary, 0);
        gtk_label_set_line_wrap_mode(summary, 2); // PANGO_WRAP_WORD_CHAR
        gtk_label_set_line_wrap(summary, 1);
        gtk_label_set_lines(summary, row.lines);
        gtk_box_pack_start(band, summary, 1, 1, 0);
        if !lead.is_empty() {
            // Pango counts displayed UTF-8 bytes, including any NUL replacements.
            let end = if text.as_bytes().len() == lead.len() + row.separator.len() + excerpt.len() {
                lead.len()
            } else {
                cstring(lead).as_bytes().len()
            };
            let bold = row.plan & sdk::BOLD != 0;
            if excerpt.is_empty() {
                if bold { let _ = style_label_prefix(summary, Some(end), PrefixStyle::Bold); }
            } else if let Some(source) = NonNull::new(title) {
                let style = if bold {
                    PrefixStyle::BoldInkFrom(source)
                } else {
                    PrefixStyle::InkFrom(source)
                };
                g_object_set_data(summary, LEAD_END.as_ptr(), end as Widget);
                let _ = style_label_prefix(summary, Some(end), style);
                g_signal_connect_object(title, c"style-updated".as_ptr(), primary_ink, summary, 0);
            }
        }
    }
    if starred {
        let star = gtk_image_new_from_icon_name(c"starred-symbolic".as_ptr(), 1);
        accessible_name(star, c""); // The list row announces the status.
        gtk_widget_set_valign(star, 1); // GTK_ALIGN_START
        gtk_box_pack_end(band, star, 0, 0, 0);
    }
    band
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn mounted_inbox_summary_preserves_text_and_limits_unread_weight_to_sender() {
    use crate::store::{MessageRow, RowMeta, RowStatus};
    use std::ptr;
    unsafe extern "C" {
        fn gtk_widget_set_direction(widget: Widget, direction: i32);
        fn gtk_widget_get_can_focus(widget: Widget) -> i32;
        fn atk_object_get_role(object: Widget) -> i32;
        fn atk_role_get_name(role: i32) -> *const c_char;
        fn atk_object_get_name(object: Widget) -> *const c_char;
        fn gtk_label_get_lines(label: Widget) -> i32;
        fn gtk_label_get_attributes(label: Widget) -> *mut PangoAttrList;
        fn atk_object_get_description(object: Widget) -> *const c_char;
        fn pango_attr_list_get_iterator(list: *mut PangoAttrList) -> Widget;
        fn pango_attr_iterator_get(iterator: Widget, kind: i32) -> *mut PangoAttribute;
        fn pango_attr_iterator_destroy(iterator: Widget);
        fn gtk_image_get_icon_name(image: Widget, name: *mut *const c_char, size: *mut i32);
    }
    unsafe fn children(widget: Widget) -> Vec<Widget> {
        unsafe extern "C" fn push(child: Widget, out: Widget) { (*out.cast::<Vec<Widget>>()).push(child); }
        let mut result = Vec::new();
        gtk_container_foreach(widget, push, ptr::from_mut(&mut result).cast());
        result
    }
    let sender = "Zoë 文";
    let excerpt = "<5 & ready";
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let list = gtk_list_box_new();
        gtk_container_add(root, list);
        let dates = super::Dates::now();
        for (i, read) in [Some(false), Some(true), None].into_iter().enumerate() {
            let row = MessageRow(i as i64, "Plans".into(), RowMeta {
                sender: sender.into(), preview: excerpt.into(), read, timestamp_ms: Some(0),
                starred: Some(i == 0), has_attachments: i != 1,
                status: [RowStatus::Answered, RowStatus::Forwarded, RowStatus::Both][i], ..Default::default()
            });
            let item = super::new(&row, false, &dates, Default::default());
            let headline = children(gtk_bin_get_child(item))[0];
            gtk_widget_set_direction(headline, if i == 2 { 2 } else { 1 }); // RTL / LTR
            if i != 1 { gtk_widget_set_direction(children(headline)[1], if i == 2 { 2 } else { 1 }); }
            let group = children(headline)[0];
            gtk_widget_set_direction(group, if i == 2 { 2 } else { 1 });
            gtk_widget_set_direction(children(group)[0], if i == 2 { 2 } else { 1 });
            gtk_list_box_insert(list, item, -1);
        }
        let star_only = MessageRow(3, "Saved".into(), RowMeta { starred: Some(true), ..Default::default() });
        gtk_list_box_insert(list, super::new(&star_only, false, &dates, Default::default()), -1);
        let excerpt_only = MessageRow(4, "Plans".into(), RowMeta { preview: excerpt.into(), ..Default::default() });
        gtk_list_box_insert(list, super::new(&excerpt_only, false, &dates, Default::default()), -1);
        gtk_widget_show_all(root);
        let mut masks: Vec<[u32; 20]> = Vec::new();
        let mut first_clip = None;
        for i in 0..5 {
            let row = gtk_list_box_get_row_at_index(list, i);
            let bands = children(gtk_bin_get_child(row));
            assert_eq!(bands.len(), 2);
            let headline = children(bands[0]);
            let attached = i == 0 || i == 2;
            assert_eq!(headline.len(), 1 + usize::from(i < 3) + usize::from(attached));
            if i < 3 {
                let prefix = children(headline[0]);
                assert_eq!(prefix.len(), 2);
                let (icon, subject) = (prefix[0], prefix[1]);
                assert_eq!(CStr::from_ptr(gtk_label_get_text(subject)), c"Plans");
                assert_eq!(CStr::from_ptr(atk_object_get_name(gtk_widget_get_accessible(row))), c"Plans");
                assert_eq!(gtk_widget_get_can_focus(icon), 0);
                let role = atk_role_get_name(atk_object_get_role(gtk_widget_get_accessible(icon)));
                assert!(!role.is_null());
                assert_eq!(CStr::from_ptr(role), c"redundant object");
                let mask = super::status::mounted_mask::<18,20>(icon, true);
                assert!(mask.iter().any(|&bits| bits != 0));
                assert!(masks.iter().all(|old| old.iter().zip(mask)
                    .map(|(a, b)| (a ^ b).count_ones()).sum::<u32>() > 12),
                    "reply, forward and both must differ by more than antialiased edges");
                masks.push(mask);
            } else {
                // Neutral rows have a direct title label: no icon or empty prefix group.
                assert_eq!(CStr::from_ptr(gtk_label_get_text(headline[0])), if i == 3 { c"Saved" } else { c"Plans" });
            }
            if attached {
                let clip = headline[1];
                // Stock Inbox uses a short horizontal clip in the center of a
                // 24dp square. It keeps its physical orientation in both directions.
                let ink = super::status::mounted_mask::<24,24>(clip, false);
                assert!(ink[..6].iter().chain(&ink[18..]).all(|&row| row == 0));
                assert!(ink.iter().filter(|&&row| row != 0).count() >= 10);
                assert!(ink.iter().any(|row| row.count_ones() >= 16));
                if let Some(previous) = first_clip { assert_eq!(ink, previous); }
                first_clip = Some(ink);
                assert_ne!(gtk_widget_get_mapped(clip), 0);
                assert_eq!(gtk_widget_get_can_focus(clip), 0);
                let role = atk_role_get_name(atk_object_get_role(gtk_widget_get_accessible(clip)));
                assert!(!role.is_null());
                assert_eq!(CStr::from_ptr(role), c"redundant object");
                assert_eq!(headline[2], g_object_get_data(row, super::DATE_LABEL.as_ptr()));
                let bounds = |child| {
                    let a = super::allocation(child);
                    assert!(a.width > 0);
                    (a.x, a.x + a.width)
                };
                let (title, icon, date) = (bounds(headline[0]), bounds(clip), bounds(headline[2]));
                if i == 2 { assert!(date.1 <= icon.0 && icon.1 <= title.0); }
                else { assert!(title.1 <= icon.0 && icon.1 <= date.0); }
                gtk_list_box_select_row(list, row);
                gtk_widget_grab_focus(row);
                assert_eq!(gtk_window_get_focus(root), row);
                assert_eq!(gtk_list_box_get_selected_row(list), row);
            }
            let items = children(bands[1]);
            if i == 0 || i == 3 {
                assert_eq!(items.len(), if i == 0 { 2 } else { 1 });
                let mut name = ptr::null();
                gtk_image_get_icon_name(*items.last().unwrap(), &mut name, ptr::null_mut());
                assert!(!name.is_null());
                assert_eq!(CStr::from_ptr(name), c"starred-symbolic");
            } else { assert_eq!(items.len(), 1); }
            if i == 3 { continue; }
            let summary = items[0];
            assert!(!summary.is_null() && gtk_widget_get_mapped(summary) != 0);
            if i == 4 {
                assert_eq!(CStr::from_ptr(gtk_label_get_text(summary)), c"<5 & ready");
                let description = atk_object_get_description(gtk_widget_get_accessible(row));
                assert!(!description.is_null());
                assert_eq!(CStr::from_ptr(description), c"<5 & ready");
                continue;
            }
            assert_eq!(CStr::from_ptr(gtk_label_get_text(summary)), c"Zoë 文 – <5 & ready");
            assert_eq!(gtk_label_get_lines(summary), 2);
            let attrs = gtk_label_get_attributes(summary);
            assert!(!attrs.is_null());
            let iter = pango_attr_list_get_iterator(attrs);
            let weight = pango_attr_iterator_get(iter, 4); // PANGO_ATTR_WEIGHT
            assert_eq!(!weight.is_null(), i == 0);
            if !weight.is_null() { assert_eq!((*weight).end_index as usize, sender.len()); }
            for kind in [9, 24] { // PANGO_ATTR_FOREGROUND, PANGO_ATTR_FOREGROUND_ALPHA
                let ink = pango_attr_iterator_get(iter, kind);
                assert!(!ink.is_null());
                assert_eq!((*ink).end_index as usize, sender.len());
            }
            pango_attr_iterator_destroy(iter);
            let date = g_object_get_data(row, super::DATE_LABEL.as_ptr());
            assert!(!date.is_null());
            let date = CStr::from_ptr(gtk_label_get_text(date)).to_str().unwrap();
            let description = atk_object_get_description(gtk_widget_get_accessible(row));
            assert!(!description.is_null());
            assert!(CStr::from_ptr(description).to_str().unwrap().ends_with(&format!("{sender}, {excerpt}, {date}")));
        }
        gtk_widget_destroy(root);
    }
}
