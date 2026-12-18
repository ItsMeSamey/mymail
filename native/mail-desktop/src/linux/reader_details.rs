//! GTK disclosure for the selected reader. No envelope query or detail content on first paint.
mod action;
mod recipients;
mod sender_menu;
use sender_menu::SenderMenu;
use super::{captions::caption, gtk::*, inbox_row, margins, Window};
use crate::{reader_envelope::inline_date, catalog::StockLabel, reader_headers::HeaderDisclosure, reader_navigation::ReaderVisit, App};
use smallthingz_native_ui::mail::{
    desktop_details::{details_text, Disclosure},
    linux::reader_details::DetailsPopover, pane_labels::PaneLabel,
};
use std::{cell::{Cell, RefCell}, ffi::{c_char, c_void, CStr}, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_label_set_lines(label: Widget, lines: i32);
    fn g_object_ref(object: Widget) -> Widget;
    fn g_object_unref(object: Widget);
    fn gtk_widget_queue_resize(widget: Widget);
    fn gtk_grid_new() -> Widget;
    fn gtk_grid_attach(grid: Widget, child: Widget, column: i32, row: i32, width: i32, height: i32);
    fn gtk_grid_set_column_spacing(grid: Widget, spacing: u32);
    fn gtk_container_child_set(container: Widget, child: Widget, first: *const c_char, ...);
    fn gtk_widget_set_hexpand(widget: Widget, expand: i32);
    fn gtk_widget_get_preferred_width(widget: Widget, minimum: *mut i32, natural: *mut i32);
    fn gtk_widget_get_ancestor(widget: Widget, ty: usize) -> Widget;
    fn gtk_window_get_type() -> usize;
    fn g_object_get(object: Widget, name: *const c_char, ...);
    #[cfg(test)]
    fn gtk_widget_get_visible(w: Widget) -> i32;
    fn gtk_label_get_layout(label: Widget) -> Widget;
    fn gtk_label_get_text(label: Widget) -> *const c_char;
    fn gtk_widget_get_allocated_width(widget: Widget) -> i32;
    fn pango_layout_get_pixel_size(layout: Widget, width: *mut i32, height: *mut i32);
}

pub(super) struct Controls {
    pub(super) root: Widget,
    actions: Widget,
    recipients: recipients::Line,
    sender: Widget,
    address: Widget,
    sender_menu: SenderMenu,
    date: Widget,
    date_inline: Cell<bool>,
    disclosure: DetailsPopover,
    reply: action::Slot<crate::reader_navigation::ReaderVisit>,
    forward: action::Slot<crate::reader_navigation::ReaderVisit>,
    selection: RefCell<Option<ReaderVisit>>,
    headers: Rc<RefCell<Option<ReaderVisit>>>,
    heading_range: Cell<Option<(i32, i32)>>,
}

impl Controls {
    pub(super) unsafe fn new() -> Self {
        use PaneLabel::DetailsTitle;
        let root = gtk_grid_new();
        gtk_grid_set_column_spacing(root, 6);
        margins(root, 16, 4);
        let actions = gtk_box_new(0, 6);
        let recipients = recipients::Line::new();
        let sender = gtk_label_new(ptr::null());
        gtk_label_set_xalign(sender, 0.);
        gtk_label_set_ellipsize(sender, 3);
        let address = gtk_label_new(ptr::null());
        gtk_label_set_xalign(address, 0.);
        gtk_label_set_ellipsize(address, 2); // PANGO_ELLIPSIZE_MIDDLE keeps both mailbox ends.
        gtk_style_context_add_class(gtk_widget_get_style_context(address), c"mail-secondary".as_ptr());
        // GTK already exposes the complete label as its accessible name.
        // Keep the visible tooltip from repeating it as the description.
        for label in [sender, address] { accessible_description(label, c""); }
        let sender_menu = SenderMenu::new(sender, address);
        let date = gtk_label_new(ptr::null());
        gtk_label_set_xalign(date, 0.);
        gtk_label_set_line_wrap(date, 1);
        gtk_label_set_line_wrap_mode(date, 2); // PANGO_WRAP_WORD_CHAR
        gtk_label_set_ellipsize(date, 3);
        gtk_label_set_lines(date, 2); // Same two-line bound as the original reader.
        gtk_style_context_add_class(gtk_widget_get_style_context(date), c"mail-secondary".as_ptr());
        let disclosure = DetailsPopover::new(caption(DetailsTitle));
        gtk_box_pack_start(actions, sender_menu.slot, 1, 1, 0);
        gtk_widget_set_hexpand(actions, 1);
        gtk_grid_attach(root, actions, 0, 0, 1, 1);
        gtk_grid_attach(root, disclosure.button(), 2, 0, 1, 1);
        gtk_grid_attach(root, recipients.root, 0, 1, 3, 1);
        gtk_grid_attach(root, date, 0, 2, 3, 1);
        let reply = action::Slot::new(super::reply_button::new, activate_reply as *const ());
        let forward = action::Slot::new(super::reply_button::forward, activate_forward as *const ());
        gtk_widget_show_all(root);
        gtk_widget_set_no_show_all(address, 1);
        gtk_widget_set_visible(address, 0);
        gtk_widget_set_no_show_all(date, 1);
        gtk_widget_set_visible(date, 0);
        gtk_widget_set_no_show_all(root, 1);
        gtk_widget_set_visible(root, 0);
        Self { root, actions, recipients, sender, address, sender_menu, date, date_inline: Cell::new(false), disclosure, reply, forward, selection: RefCell::default(), headers: Rc::default(), heading_range: Cell::new(None) }
    }

    pub(super) unsafe fn connect(&self, state: *mut c_void) {
        self.sender_menu.connect(state);
        self.reply.connect(state);
        self.forward.connect(state);
        connect(self.root, c"size-allocate", allocate as *const (), state);
        connect(self.disclosure.popover(), c"show", expand as *const (), state);
        connect(self.disclosure.popover(), c"hide", hidden as *const (), state);
    }

    pub(super) fn header_action(&self, visit: &ReaderVisit) -> Option<(Widget, Rc<RefCell<Option<ReaderVisit>>>)> {
        (self.selection.borrow().as_ref() == Some(visit)).then(|| (self.disclosure.button(), self.headers.clone()))
    }

    pub(super) unsafe fn dismiss(&self) {
        self.heading_range.set(None); // Back or a different reader owns focus now.
        self.sender_menu.dismiss();
        self.disclosure.dismiss();
    }

    pub(super) unsafe fn reply_from_keyboard(&self, window: &Window) -> bool {
        open_reply(window, self.reply.widget())
    }

    pub(super) unsafe fn forward_from_keyboard(&self, window: &Window) -> bool {
        open_forward(window, self.forward.widget())
    }

    pub(super) unsafe fn update_recipients(&self, app: &App, show_names: bool) {
        self.update_recipients_at(app, show_names, gtk_widget_get_allocated_width(self.root));
    }

    pub(super) unsafe fn update_recipients_at(&self, app: &App, show_names: bool, width: i32) {
        self.recipients.bind(app.compact_reader_recipients(), show_names, width);
    }

    /// True only when the published reader visit changed, never for a same-visit body refresh.
    pub(super) unsafe fn update(&self, app: &App) -> bool {
        self.bind_reply(app);
        self.bind_forward(app);
        let key = app.reader_header_key();
        let visit = app.drawn_reader_visit();
        if *self.selection.borrow() == visit { return false; }
        self.selection.replace(visit.clone());
        self.dismiss();
        let row = key.and_then(|k| app.messages.iter().find(|r| r.0 == k.id));
        let (name, mailbox) = row.map(|r| r.2.reader_sender(label_text(PaneLabel::DetailsFrom))).unwrap_or_default();
        let offered = visit.and_then(|v| app.sender_offer(v.key).map(|participant| (v, participant)));
        for (widget, text) in [(self.sender, name.as_ref()), (self.address, mailbox.as_ref())] {
            let caption = cstring(text);
            gtk_label_set_text(widget, caption.as_ptr());
            gtk_widget_set_tooltip_text(widget, if text.is_empty() { ptr::null() } else { caption.as_ptr() });
        }
        gtk_widget_set_visible(self.address, i32::from(!mailbox.is_empty()));
        self.sender_menu.bind(offered, &name);
        self.refresh_date(row.and_then(|r| r.2.timestamp_ms), &inbox_row::Dates::now());
        gtk_widget_set_visible(self.root, i32::from(row.is_some()));
        true
    }

    fn fallback(&self, app: &App) -> Widget {
        if app.reader_header_key().is_some() { self.disclosure.button() } else { ptr::null_mut() }
    }

    unsafe fn bind_reply(&self, app: &App) {
        self.reply.bind(self.actions, 0, self.fallback(app), app.drawn_reply_visit());
    }

    unsafe fn bind_forward(&self, app: &App) {
        self.forward.bind(self.actions, i32::from(!self.reply.widget().is_null()), self.fallback(app), app.drawn_forward_visit());
    }

    #[cfg(test)]
    pub(super) fn forward_button(&self) -> Widget { self.forward.widget() }

    #[cfg(test)]
    pub(super) unsafe fn recipient_labels(&self) -> (&CStr, &CStr) { self.recipients.text() }

    #[cfg(test)]
    pub(super) fn reply_button(&self) -> Widget { self.reply.widget() }

    #[cfg(test)]
    pub(super) fn sender_button(&self) -> Widget { self.sender_menu.button }

    pub(super) unsafe fn refresh_date(&self, stamp: Option<i64>, dates: &inbox_row::Dates) {
        let text = stamp.and_then(|ms| dates.reader_date(ms));
        let text = text.as_deref().unwrap_or(c"");
        if CStr::from_ptr(gtk_label_get_text(self.date)) != text {
            gtk_label_set_text(self.date, text.as_ptr());
        }
        self.place_date(gtk_widget_get_allocated_width(self.root));
    }

    unsafe fn place_date(&self, width: i32) {
        let present = !CStr::from_ptr(gtk_label_get_text(self.date)).to_bytes().is_empty();
        gtk_widget_set_visible(self.date, i32::from(present));
        if !present { return; }
        // Use the natural single-line width, not the previously wrapped layout.
        let mut date_width = 0;
        gtk_widget_get_preferred_width(self.date, ptr::null_mut(), &mut date_width);
        let arrows: i32 = [self.reply.widget(), self.forward.widget()].into_iter()
            .filter(|b| !b.is_null()).map(|b| gtk_widget_get_allocated_width(b) + 6).sum();
        let available = width - gtk_widget_get_allocated_width(self.disclosure.button()) - arrows - 12;
        let inline = inline_date(available, date_width, (10. * 96. / 72.) * font_scale(self.sender), 1.);
        if self.date_inline.replace(inline) != inline {
            let (col, row, span) = if inline { (1i32, 0i32, 1i32) } else { (0, 2, 3) };
            // Keep the same native label, accessible and action widgets throughout resize.
            gtk_container_child_set(self.root, self.date, c"left-attach".as_ptr(), col,
                c"top-attach".as_ptr(), row, c"width".as_ptr(), span, ptr::null::<c_char>());
            // A resize requested by child-set inside size-allocate can be consumed
            // by that same allocation. Invalidate once after the transition.
            super::g_idle_add_full(200, resize_grid, g_object_ref(self.root), Some(g_object_unref));
        }
    }
}

unsafe extern "C" fn resize_grid(grid: Widget) -> i32 {
    gtk_widget_queue_resize(grid);
    0
}

unsafe extern "C" fn allocate(_: Widget, allocation: *const Allocation, state: *mut c_void) {
    let w = &*state.cast::<Window>();
    w.details.place_date((*allocation).width);
    if let Ok(app) = w.app.try_borrow() {
        w.details.update_recipients_at(&app, w.prefs.appearance().show_correspondent_names, (*allocation).width);
    }
}

fn label_text(key: PaneLabel) -> &'static str {
    caption(key).to_str().expect("SDK captions are UTF-8")
}

unsafe extern "C" fn hidden(popover: Widget, state: Widget) {
    let w = &*state.cast::<Window>();
    let ui = &w.details;
    if ui.headers.take().is_some() {
        accessible_name(popover, caption(PaneLabel::DetailsTitle));
    }
    // GTK may emit hide before *and* after returning focus (reduced motion).
    // Only undo its automatic select-all on a normal return to this subject;
    // never grab focus or change another input's selection.
    if ui.heading_range.get().is_none() { return; }
    let root = gtk_widget_get_ancestor(popover, gtk_window_get_type());
    if !root.is_null() && gtk_window_get_focus(root) == w.title && gtk_widget_get_mapped(w.title) != 0 {
        let (anchor, cursor) = ui.heading_range.take().unwrap();
        let (mut start, mut end) = (0, 0);
        if gtk_label_get_selection_bounds(w.title, &mut start, &mut end) != 0 && start == 0
            && CStr::from_ptr(gtk_label_get_text(w.title)).to_str().is_ok_and(|s| s.chars().count() == end as usize) {
            gtk_label_select_region(w.title, anchor, cursor);
        }
    }
}

unsafe extern "C" fn expand(popover: Widget, state: *mut c_void) {
    let w = &*state.cast::<Window>();
    let ui = &w.details;
    ui.heading_range.set(None);
    let Some(visit) = ui.selection.borrow().clone() else { ui.dismiss(); return };
    let headers = ui.headers.borrow().clone();
    if let Some(offered) = headers {
        if w.publishing.get() || offered != visit { ui.dismiss(); return; }
        let result = w.app.try_borrow().ok().map(|app| app.stored_reader_headers(&offered));
        let text = match result {
            Some(HeaderDisclosure::Text(text)) => text,
            Some(HeaderDisclosure::Unavailable) => StockLabel::HeaderLoadError.label(super::captions::catalogs()).to_owned(),
            _ => { ui.dismiss(); return; }
        };
        let (mut anchor, mut cursor) = (0i32, 0i32);
        g_object_get(w.title, c"selection-bound".as_ptr(), &mut anchor as *mut i32,
            c"cursor-position".as_ptr(), &mut cursor as *mut i32, ptr::null::<c_char>());
        ui.heading_range.set(Some((anchor, cursor)));
        accessible_name(popover, &cstring(StockLabel::ShowHeaders.label(super::captions::catalogs())));
        // AT notification may synchronously withdraw the reader or close this disclosure.
        if ui.headers.borrow().as_ref() == Some(&offered) && ui.selection.borrow().as_ref() == Some(&offered) {
            ui.disclosure.present(text);
        }
        return;
    }
    let key = visit.key;
    let result = {
        let Ok(app) = w.app.try_borrow() else { ui.dismiss(); return };
        if app.drawn_reader_visit().as_ref() != Some(&visit) { drop(app); ui.dismiss(); return; }
        app.reader_details(key)
    };
    let date = result.as_ref().ok().and_then(|envelope| envelope.details_date(inbox_row::detail_date))
        .unwrap_or_else(|| CStr::from_ptr(gtk_label_get_text(ui.date)).to_string_lossy());
    let text = details_text(result.as_ref().ok().map(|e| e.presentation()),
        Disclosure::Popover { date: &date }, label_text);
    ui.disclosure.present(text);
}

unsafe extern "C" fn activate_forward(button: Widget, state: Widget) {
    open_forward(&*state.cast::<Window>(), button);
}

unsafe fn open_forward(w: &Window, button: Widget) -> bool {
    let Some(visit) = w.details.forward.offered(button) else { return false };
    let result = {
        let Ok(app) = w.app.try_borrow_mut() else { return false };
        if app.drawn_forward_visit().as_ref() != Some(&visit) { return false; }
        app.forward_draft(&visit, super::captions::catalogs(), super::quote_date::local)
    };
    if let Some(session) = result {
        super::drafts::open_editor(&w.drafts, Some(session))
    } else {
        w.details.forward.deny(visit.clone());
        w.details.bind_forward(&w.app.borrow());
        if w.app.try_borrow().is_ok_and(|app| app.drawn_forward_visit().as_ref() == Some(&visit)) {
            w.set_notice(crate::catalog::StockLabel::SourceUnavailable.label(super::captions::catalogs()));
        }
        false
    }
}

unsafe extern "C" fn activate_reply(button: Widget, state: Widget) {
    open_reply(&*state.cast::<Window>(), button);
}

unsafe fn open_reply(w: &Window, button: Widget) -> bool {
    let Some(key) = w.details.reply.offered(button) else { return false };
    let (session, notice) = {
        let Ok(app) = w.app.try_borrow_mut() else { return false };
        if app.drawn_reply_visit().as_ref() != Some(&key) { return false; }
        let pref = match super::pane_prefs::PanePrefs::quote_key(&app) {
            Ok(pref) => pref,
            Err(e) => { drop(app); w.set_notice(&e); return false; }
        };
        let (style, notice) = w.prefs.effective_quote(&pref);
        (app.drawn_reply().and_then(|drawn| app.reply_draft_styled(drawn, style,
            super::captions::catalogs(), super::quote_date::local)), notice)
    };
    if let Some(e) = notice {
        w.set_notice(&e);
        if !w.app.try_borrow().is_ok_and(|app| app.drawn_reply_visit().as_ref() == Some(&key)) { return false; }
    }
    if let Some(session) = session {
        super::drafts::open_editor(&w.drafts, Some(session))
    } else {
        if let Ok(app) = w.app.try_borrow() {
            if app.drawn_reply_visit().as_ref() == Some(&key) {
                w.details.reply.deny(key);
                w.details.bind_reply(&app);
            }
        }
        false
    }
}

#[cfg(test)]
#[test]
#[ignore = "requires a private GTK display"]
fn selected_sender_mailbox_binds_and_clears_its_native_label() {
    use crate::tests::Fixture;
    unsafe extern "C" {
        fn atk_object_get_name(object: Widget) -> *const c_char;
        fn atk_object_get_description(object: Widget) -> *const c_char;
        fn gtk_container_child_get(container: Widget, child: Widget, first: *const c_char, ...);
    }
    let fixture = Fixture::new();
    fixture.populate();
    fixture.exec(c"ALTER TABLE messages ADD COLUMN sender_list;
        UPDATE messages SET sender_list='a&b@example.invalid;'||char(1)||'Équipe' WHERE id=10;
        INSERT INTO messages(id,folder_id,subject,deleted,empty,sender_list)
            VALUES (12,1,'Bare mailbox',0,0,'other@example.invalid'),(13,1,'No author',0,0,NULL)");
    let mut app = App::open(&fixture.path());
    unsafe {
        assert_ne!(gtk_init_check(ptr::null_mut(), ptr::null_mut()), 0);
        let root = gtk_window_new(0);
        let details = Controls::new();
        gtk_container_add(root, details.root);
        gtk_widget_show_all(root);
        for (id, name, mailbox) in [
            (10, c"Équipe", c"a&b@example.invalid"),
            (12, caption(PaneLabel::DetailsFrom), c"other@example.invalid"),
            (13, c"", c""),
        ] {
            app.begin_reader(id).unwrap();
            details.update(&app);
            assert_eq!(CStr::from_ptr(gtk_label_get_text(details.sender)), name);
            assert_eq!(CStr::from_ptr(gtk_label_get_text(details.address)), mailbox);
            assert_eq!(gtk_widget_get_mapped(details.address) != 0, !mailbox.to_bytes().is_empty());
            if id == 10 {
                let ms = app.reader_timestamp_ms().unwrap();
                let accessible = gtk_widget_get_accessible(details.date);
                let mut prior = None;
                for now in [ms, ms + 2 * 86_400_000] {
                    let dates = inbox_row::Dates::at(now.div_euclid(1000));
                    details.refresh_date(Some(ms), &dates);
                    let stamp = CStr::from_ptr(gtk_label_get_text(details.date));
                    assert_eq!(Some(stamp), dates.reader_date(ms).as_deref());
                    assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)), stamp);
                    assert_ne!(Some(stamp), prior.as_deref()); // time today, weekday two days later
                    prior = Some(stamp.to_owned());
                }
                let stamp = prior.unwrap();
                assert!(!stamp.to_bytes().is_empty());
                for (width, row, span) in [(2048, 0, 1), (96, 2, 3), (2048, 0, 1)] {
                    details.place_date(width);
                    let (mut actual_row, mut actual_span) = (-1i32, -1i32);
                    gtk_container_child_get(details.root, details.date, c"top-attach".as_ptr(), &mut actual_row as *mut i32,
                        c"width".as_ptr(), &mut actual_span as *mut i32, ptr::null::<c_char>());
                    assert_eq!((actual_row, actual_span), (row, span));
                    assert_ne!(gtk_widget_get_mapped(details.date), 0);
                    assert_eq!(gtk_widget_get_accessible(details.date), accessible);
                    assert_eq!(CStr::from_ptr(atk_object_get_name(accessible)), stamp.as_c_str());
                }
            }
            let actionable = !mailbox.to_bytes().is_empty();
            assert_eq!(gtk_widget_get_mapped(details.sender_button()) != 0, actionable);
            for label in [details.sender, details.address] {
                assert_eq!(gtk_widget_is_ancestor(label, details.sender_button()) != 0, actionable);
            }
            if !mailbox.to_bytes().is_empty() {
                for (label, expected) in [(details.sender, name), (details.address, mailbox)] {
                    let object = gtk_widget_get_accessible(label);
                    let spoken = atk_object_get_name(object);
                    assert!(!spoken.is_null());
                    assert_eq!(CStr::from_ptr(spoken), expected);
                    let description = atk_object_get_description(object);
                    assert!(description.is_null() || CStr::from_ptr(description).to_bytes().is_empty());
                }
            }
        }
        app.begin_reader(10).unwrap();
        details.update(&app);
        app.select_folder(2);
        details.update(&app);
        assert_eq!(CStr::from_ptr(gtk_label_get_text(details.address)), c"");
        assert_eq!(gtk_widget_get_visible(details.root), 0);
        assert_eq!(gtk_widget_get_visible(details.date), 0);
        gtk_widget_destroy(root);
    }
}
