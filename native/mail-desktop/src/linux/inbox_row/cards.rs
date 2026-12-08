//! Place the existing GTK Mail materials on the feed page and unread cards.
//! These two local CSS rules do not create a texture or set any text, hover,
//! selection, focus or open-message paint.
use crate::linux::gtk::*;
use std::{cell::Cell, ffi::{c_char, c_ulong}, ptr};

unsafe extern "C" {
    fn gtk_menu_button_get_popover(button: Widget) -> Widget;
    fn gtk_css_provider_new() -> Widget;
    fn gtk_css_provider_load_from_data(provider: Widget, css: *const c_char, len: isize, error: *mut Widget) -> i32;
    fn gtk_style_context_add_provider(context: Widget, provider: Widget, priority: u32);
    fn gtk_style_context_get_background_color(context: Widget, state: u32, color: *mut [f64; 4]);
    fn gtk_style_context_lookup_color(context: Widget, name: *const c_char, color: *mut [f64; 4]) -> i32;
    fn gtk_style_context_has_class(context: Widget, name: *const c_char) -> i32;
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
    fn g_object_set_data_full(object: Widget, key: *const c_char, value: Widget, destroy: Option<unsafe extern "C" fn(Widget)>);
    fn g_signal_connect_object(object: Widget, signal: *const c_char,
        callback: unsafe extern "C" fn(Widget, Widget), target: Widget, flags: u32) -> c_ulong;
}

struct Sources { page: Widget, card: Widget, last: Cell<Option<(u32, u32)>> }
unsafe extern "C" fn release(p: Widget) {
    let sources = Box::from_raw(p.cast::<Sources>());
    g_object_unref(sources.page);
    g_object_unref(sources.card);
}

unsafe fn color(ctx: Widget) -> Option<u32> {
    let mut rgba = [0.; 4];
    gtk_style_context_get_background_color(ctx, 0, &mut rgba);
    let channel = |v: f64| (v * 255.).round() as u32;
    (rgba[3] == 1.).then(|| channel(rgba[0]) << 16 | channel(rgba[1]) << 8 | channel(rgba[2]))
}

unsafe extern "C" fn refresh(_: Widget, provider: Widget) {
    let sources = &*super::g_object_get_data(provider, c"mail-inbox-sources".as_ptr()).cast::<Sources>();
    let mut marker = [0.; 4];
    // The shared theme removes this named color for native/portal high contrast
    // (and when no grain tile is available). Leave GTK entirely in charge there.
    let pair = if gtk_style_context_lookup_color(sources.page, c"mail_storage_grain".as_ptr(), &mut marker) != 0 {
        color(sources.page).zip(color(sources.card))
    } else { None };
    if sources.last.replace(pair) == pair { return; }
    let css = pair.map_or_else(String::new, |(page, card)| format!(
        "#mail-feed {{ background-color: #{page:06x}; }}\n\
         #mail-feed row.mail-unread:not(:disabled):not(:hover):not(:selected) {{ background-color: #{card:06x}; background-image: inherit; background-repeat: repeat; }}"
    ));
    gtk_css_provider_load_from_data(provider, cstring(&css).as_ptr(), -1, ptr::null_mut());
}

pub(in crate::linux) struct Cards(Widget);
impl Cards {
    pub(in crate::linux) unsafe fn new(root: Widget, settings: Widget, feed: Widget) -> Self {
        let page = gtk_widget_get_style_context(root);
        let card = gtk_widget_get_style_context(gtk_menu_button_get_popover(settings));
        let provider = gtk_css_provider_new();
        let sources = Sources { page: g_object_ref(page), card: g_object_ref(card), last: Cell::new(None) };
        g_object_set_data_full(provider, c"mail-inbox-sources".as_ptr(), Box::into_raw(Box::new(sources)).cast(), Some(release));
        for ctx in [page, card] {
            g_signal_connect_object(ctx, c"changed".as_ptr(), refresh, provider, 0);
        }
        gtk_style_context_add_provider(gtk_widget_get_style_context(feed), provider, 601);
        refresh(page, provider);
        Self(provider)
    }

    pub(in crate::linux) unsafe fn bind(&self, row: Widget) {
        let style = gtk_widget_get_style_context(row);
        if gtk_style_context_has_class(style, c"mail-unread".as_ptr()) != 0 {
            gtk_style_context_add_provider(style, self.0, 601);
        }
    }
}
impl Drop for Cards {
    fn drop(&mut self) { unsafe { g_object_unref(self.0); } }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn live_card_roles_yield_to_system_selection_and_contrast() {
    use crate::{linux::{inbox_row, reader_back}, store::{MessageRow, RowMeta}, tests::Fixture};
    unsafe extern "C" {
        fn gtk_menu_button_new() -> Widget;
        fn gtk_menu_button_set_popover(button: Widget, popover: Widget);
        fn gtk_popover_new(relative: Widget) -> Widget;
        fn g_main_context_iteration(context: Widget, may_block: i32) -> i32;
    }
    let f = Fixture::new();
    if !reader_back::private_child(concat!(module_path!(), "::live_card_roles_yield_to_system_selection_and_contrast"), &f) { return; }
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let column = gtk_box_new(1, 0);
        gtk_container_add(root, column);
        let settings = gtk_menu_button_new();
        let pop = gtk_popover_new(ptr::null_mut());
        gtk_menu_button_set_popover(settings, pop);
        gtk_box_pack_start(column, settings, 0, 0, 0);
        let feed = gtk_list_box_new();
        gtk_widget_set_name(feed, c"mail-feed".as_ptr());
        gtk_box_pack_start(column, feed, 1, 1, 0);
        let paint = gtk_css_provider_new();
        let context = |w| gtk_widget_get_style_context(w);
        let style = |css: &std::ffi::CStr| assert_ne!(gtk_css_provider_load_from_data(paint, css.as_ptr(), -1, ptr::null_mut()), 0);
        // Distinct synthetic roles prove the adapter doesn't hardcode either palette.
        style(c"@define-color mail_storage_grain rgba(0,0,0,.24); window{background-color:#193047} popover,list{background-color:#365a77} row:not(:selected){background-color:transparent} row:selected{background-color:#7b1c88}");
        for w in [root, pop, feed] { gtk_style_context_add_provider(context(w), paint, 600); }
        let cards = Cards::new(root, settings, feed);
        let rows = [Some(true), Some(false), None].map(|read| {
            let row = inbox_row::new(&MessageRow(0, "Subject".into(), RowMeta { read, ..Default::default() }),
                false, &inbox_row::Dates::now(), Default::default());
            gtk_style_context_add_provider(context(row), paint, 600);
            cards.bind(row);
            gtk_list_box_insert(feed, row, -1);
            row
        });
        gtk_list_box_select_row(feed, rows[0]);
        gtk_widget_show_all(root);
        gtk_widget_grab_focus(rows[0]);
        let wait = |expected| {
            let end = std::time::Instant::now() + std::time::Duration::from_secs(3);
            while color(context(feed)) != Some(expected) {
                assert!(std::time::Instant::now() < end, "theme roles did not settle");
                g_main_context_iteration(ptr::null_mut(), 0);
            }
        };
        wait(0x193047);
        assert_eq!(color(context(rows[1])), Some(0x365a77));
        assert_eq!(color(context(rows[2])), None);
        style(c"window{background-color:white} popover,list{background-color:black} row:not(:selected){background-color:transparent} row:selected{background-color:#7b1c88}");
        wait(0);
        assert_eq!(color(context(rows[1])), None);
        assert_eq!(gtk_list_box_get_selected_row(feed), rows[0]);
        assert_eq!(gtk_window_get_focus(root), rows[0]);
        gtk_widget_destroy(root);
        g_object_unref(paint);
    }
}
