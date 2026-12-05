//! Thin GTK host for the portable Mail model and adaptive pane policy.
mod account;
mod appearance;
mod async_reader;
mod captions;
mod drafts;
mod folder_choice;
mod gtk;
mod inbox_row;
mod pager;
mod pane_prefs;
mod reader_details;
mod reader_link_hit;
mod reader_links;
mod reader_popover;
mod reader_text;
mod reader_transition;
mod refresh_focus;
mod service_ui;
mod storage_ui;

use crate::App;
use captions::caption;
use gtk::*;
use smallthingz_native_ui::mail::adaptive_layout::{
    Divider, PaneState, Platform, SinglePane, Viewport,
};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::{
    cell::{Cell, RefCell},
    ffi::{c_void, CStr},
    ptr,
};

struct Window {
    details: reader_details::Controls,
    reader_links: reader_links::Controls,
    link_hit: reader_link_hit::Hit,
    drafts: drafts::Controls,
    prefs: pane_prefs::PanePrefs,
    async_reader: async_reader::AsyncReader,
    account: account::Controls,
    app: RefCell<App>,
    panes: RefCell<PaneState>,
    single: Cell<SinglePane>,
    viewport: Cell<Option<Viewport>>,
    publishing: Cell<bool>,
    arranging: Cell<bool>,
    pending_layout: Cell<u32>,
    pending_focus: refresh_focus::PendingRow,
    bar: Widget,
    compact_spacing: Cell<bool>,
    folder_title: Widget,
    back: Widget,
    chooser: Widget,
    rail: Widget,
    rail_scroll: Widget,
    feed: Widget,
    open_index: Cell<i32>,
    pager: pager::Controls,
    reader: Widget,
    reader_scroll: Widget,
    title: Widget,
    outer: Widget,
    inner: Widget,
    status: Widget,
}

fn folder_icon(name: &str) -> &'static CStr {
    use smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph::*;
    match smallthingz_native_ui::mail::folder_glyph::MailFolderGlyph::from_display_name(name) {
        Folder => c"folder-symbolic",
        Inbox => c"mail-unread-symbolic",
        Outbox | Sent => c"mail-send-symbolic",
        Drafts => c"document-edit-symbolic",
        Archive => c"folder-documents-symbolic",
        Trash => c"user-trash-symbolic",
        Spam => c"mail-mark-junk-symbolic",
        Star => c"starred-symbolic",
    }
}

unsafe fn margins(w: Widget, h: i32, v: i32) {
    unsafe {
        gtk_widget_set_margin_start(w, h);
        gtk_widget_set_margin_end(w, h);
        gtk_widget_set_margin_top(w, v);
        gtk_widget_set_margin_bottom(w, v);
    }
}
unsafe fn scroll(child: Widget) -> Widget {
    unsafe {
        let sc = gtk_scrolled_window_new(ptr::null_mut(), ptr::null_mut());
        gtk_scrolled_window_set_policy(sc, 2, 1);
        gtk_container_add(sc, child);
        sc
    }
}
unsafe fn add_row(list: Widget, child: Widget, name: &CStr) -> Widget {
    unsafe {
        let row = gtk_list_box_row_new();
        gtk_container_add(row, child);
        accessible_name(row, name);
        gtk_list_box_insert(list, row, -1);
        row
    }
}
impl Window {
    unsafe fn new(app: App, root: Widget, async_reader: async_reader::AsyncReader) -> Self {
        unsafe {
            let column = gtk_box_new(1, 0);
            gtk_container_add(root, column);
            let bar = gtk_box_new(0, 2);
            margins(bar, 2, 4);
            gtk_box_pack_start(column, bar, 0, 1, 0);
            let back = gtk_button_new_from_icon_name(c"go-previous-symbolic".as_ptr(), 1);
            accessible_name(back, caption(PaneLabel::BackToList));
            gtk_widget_set_tooltip_text(back, caption(PaneLabel::BackToList).as_ptr());
            gtk_box_pack_start(bar, back, 0, 0, 0);
            let chooser = folder_choice::new();
            accessible_name(chooser, caption(PaneLabel::Folders));
            gtk_box_pack_start(bar, chooser, 0, 0, 0);
            let folder_title = gtk_label_new(ptr::null());
            heading(folder_title);
            gtk_widget_set_name(folder_title, c"mail-folder-title".as_ptr());
            gtk_label_set_xalign(folder_title, 0.0);
            gtk_label_set_ellipsize(folder_title, 3);
            margins(folder_title, 4, 0);
            gtk_box_pack_start(bar, folder_title, 1, 1, 0);
            let settings = service_ui::button(root, &app.profile);
            for button in [settings, back] {
                gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
            }
            gtk_box_pack_end(bar, settings, 0, 0, 0);
            let account = account::Controls::new(root, bar);
            let drafts = drafts::Controls::new(root, bar, &app.profile);
            let outer = gtk_paned_new(0);
            let inner = gtk_paned_new(0);
            for (pane, name) in [
                (outer, caption(PaneLabel::ResizeFolders)),
                (inner, caption(PaneLabel::ResizeMessages)),
            ] {
                gtk_paned_set_wide_handle(pane, 1);
                accessible_name(pane, name);
            }
            let rail = gtk_list_box_new();
            let feed = gtk_list_box_new();
            gtk_widget_set_name(rail, c"mail-folder-rail".as_ptr());
            gtk_widget_set_name(feed, c"mail-feed".as_ptr());
            for (list, name) in [
                (rail, caption(PaneLabel::Folders)),
                (feed, caption(PaneLabel::Messages)),
            ] {
                accessible_name(list, name);
                gtk_list_box_set_selection_mode(list, 1);
                gtk_list_box_set_activate_on_single_click(list, 1);
            }
            let reader = reader_text::new();
            accessible_name(reader, c"Message body");
            gtk_widget_set_name(reader, c"mail-reader-text".as_ptr());
            let article = gtk_box_new(1, 0);
            let title = gtk_label_new(ptr::null());
            heading(title);
            gtk_label_set_xalign(title, 0.0);
            gtk_label_set_line_wrap(title, 1);
            gtk_label_set_line_wrap_mode(title, 2);
            gtk_label_set_selectable(title, 1);
            gtk_widget_set_name(title, c"mail-subject".as_ptr());
            let style = gtk_widget_get_style_context(title);
            gtk_style_context_add_class(style, c"title".as_ptr());
            margins(title, 16, 8);
            let reader_header = gtk_box_new(0, 4);
            let reader_links = reader_links::Controls::new();
            gtk_style_context_add_class(
                gtk_widget_get_style_context(reader_links.button),
                c"flat".as_ptr(),
            );
            gtk_box_pack_start(reader_header, title, 1, 1, 0);
            gtk_box_pack_end(reader_header, reader_links.button, 0, 0, 0);
            gtk_box_pack_start(article, reader_header, 0, 1, 0);
            let details = reader_details::Controls::new();
            gtk_box_pack_start(article, details.root, 0, 1, 0);
            gtk_box_pack_start(article, scroll(reader), 1, 1, 0);
            let rail_scroll = scroll(rail);
            let pager = pager::Controls::new(scroll(feed));
            let reader_scroll = article;
            gtk_paned_pack1(outer, rail_scroll, 0, 1);
            gtk_paned_pack2(outer, inner, 1, 1);
            gtk_paned_pack1(inner, pager.root, 0, 1);
            gtk_paned_pack2(inner, reader_scroll, 1, 1);
            gtk_box_pack_start(column, outer, 1, 1, 0);
            let status = gtk_label_new(ptr::null());
            gtk_label_set_line_wrap(status, 1);
            gtk_label_set_xalign(status, 0.0);
            margins(status, 12, 8);
            gtk_box_pack_end(column, status, 0, 1, 0);
            let mut panes = PaneState::default();
            let prefs = pane_prefs::PanePrefs::prime(&mut panes);
            Self {
                details,
                reader_links,
                link_hit: Default::default(),
                drafts,
                prefs,
                async_reader,
                account,
                app: RefCell::new(app),
                panes: RefCell::new(panes),
                single: Cell::new(SinglePane::Feed),
                viewport: Cell::new(None),
                publishing: Cell::new(false),
                arranging: Cell::new(false),
                pending_layout: Cell::new(0),
                pending_focus: Default::default(),
                bar,
                compact_spacing: Cell::new(true),
                folder_title,
                back,
                chooser,
                rail,
                rail_scroll,
                feed,
                open_index: Cell::new(-1),
                pager,
                reader,
                reader_scroll,
                title,
                outer,
                inner,
                status,
            }
        }
    }
    fn request_reader(&self, id: i64) -> bool {
        let Some(request) = self.app.borrow_mut().begin_reader(id) else {
            return false;
        };
        if let Err(error) = self.async_reader.request(request) {
            self.app
                .borrow_mut()
                .finish_reader(crate::reader_load::ReadResult {
                    request,
                    scene: Err(error),
                });
        }
        true
    }
    unsafe fn refresh_loaded(&self) {
        self.app.borrow_mut().reload();
        let still_selected = self.app.borrow().message_id;
        if let Some(id) = still_selected {
            self.request_reader(id);
        }
        unsafe {
            self.publish();
        }
    }
    unsafe fn publish(&self) {
        unsafe {
            self.publishing.set(true);
            clear(self.rail);
            folder_choice::clear(self.chooser);
            {
                let a = self.app.borrow();
                for (_, name) in &a.folders {
                    let text = cstring(name);
                    folder_choice::append(self.chooser, &text, folder_icon(name));
                    let img = gtk_image_new_from_icon_name(folder_icon(name).as_ptr(), 3);
                    margins(img, 6, 9);
                    let row = add_row(self.rail, img, &text);
                    gtk_widget_set_tooltip_text(row, text.as_ptr());
                }
            }
            gtk_widget_show_all(self.rail);
            self.select_current_folder();
            self.publishing.set(false);
            self.publish_messages();
        }
    }
    unsafe fn select_current_folder(&self) {
        unsafe {
            let a = self.app.borrow();
            let idx = a
                .folders
                .iter()
                .position(|row| Some(row.0) == a.folder_id)
                .map_or(-1, |n| n as i32);
            let title = idx
                .try_into()
                .ok()
                .and_then(|i: usize| a.folders.get(i))
                .map_or("", |row| row.1.as_str());
            let title = cstring(title);
            gtk_label_set_text(self.folder_title, title.as_ptr());
            gtk_widget_set_tooltip_text(self.chooser, title.as_ptr());
            gtk_combo_box_set_active(self.chooser, idx);
            if idx >= 0 {
                gtk_list_box_select_row(self.rail, gtk_list_box_get_row_at_index(self.rail, idx));
            }
        }
    }
    // The native selection follows keyboard navigation; this marker follows activation only.
    unsafe fn mark_open(&self, index: i32) {
        let old = self.open_index.replace(index);
        if old == index {
            return;
        }
        unsafe {
            let target = gtk_widget_get_accessible(self.reader);
            let relation = atk_relation_type_for_name(c"controller-for".as_ptr());
            for (idx, open) in [(old, false), (index, true)] {
                if idx < 0 {
                    continue;
                }
                let row = gtk_list_box_get_row_at_index(self.feed, idx);
                if row.is_null() {
                    continue;
                }
                let style = gtk_widget_get_style_context(row);
                let name = c"mail-open-message".as_ptr();
                let accessible = gtk_widget_get_accessible(row);
                if open {
                    gtk_style_context_add_class(style, name);
                    atk_object_add_relationship(accessible, relation, target);
                } else {
                    gtk_style_context_remove_class(style, name);
                    atk_object_remove_relationship(accessible, relation, target);
                }
            }
        }
    }
    unsafe fn publish_messages(&self) {
        unsafe {
            self.publishing.set(true);
            self.pending_focus.cancel();
            self.mark_open(-1);
            clear(self.feed);
            {
                let a = self.app.borrow();
                self.pager.update(a.has_newer(), a.has_older());
                let mut selected = ptr::null_mut();
                for message in &a.messages {
                    let active = Some(message.0) == a.message_id;
                    let row = inbox_row::new(message, active);
                    gtk_list_box_insert(self.feed, row, -1);
                    if active {
                        selected = row;
                    }
                }
                gtk_widget_show_all(self.feed);
                if !selected.is_null() {
                    self.mark_open(gtk_list_box_row_get_index(selected));
                    gtk_list_box_select_row(self.feed, selected);
                } else {
                    self.single.set(SinglePane::Feed);
                }
            }
            self.publishing.set(false);
            self.publish_body();
        }
    }
    unsafe fn publish_body(&self) {
        unsafe {
            {
                let a = self.app.borrow();
                self.reader_links.update(&a);
                self.details.update(&a);
                let subject = a
                    .message_id
                    .and_then(|id| a.messages.iter().find(|r| r.0 == id))
                    .map(|r| r.1.as_str());
                if let Some(subject) = subject {
                    let subject = cstring(subject);
                    // Async body publication must not reset a deliberate heading selection.
                    if CStr::from_ptr(gtk_label_get_text(self.title)) != subject.as_c_str() {
                        gtk_label_set_text(self.title, subject.as_ptr());
                    }
                }
                gtk_widget_set_visible(self.title, i32::from(subject.is_some()));
                if a.message_id.is_none() && !a.messages.is_empty() {
                    reader_text::clear(self.reader, caption(PaneLabel::SelectMessage));
                } else {
                    reader_text::set(self.reader, &a.reader);
                }
                gtk_label_set_text(self.status, cstring(&a.status).as_ptr());
                gtk_widget_set_visible(self.status, i32::from(!a.status.is_empty()));
            }
            self.layout();
        }
    }
    unsafe fn choose_folder(&self, idx: i32) {
        unsafe {
            if self.publishing.get() || idx < 0 {
                return;
            }
            let selected = self.app.borrow().folders.get(idx as usize).map(|x| x.0);
            if let Some(id) = selected {
                let changed = self.app.borrow().folder_id != Some(id);
                self.single.set(SinglePane::Feed);
                if changed {
                    self.async_reader.cancel();
                    self.app.borrow_mut().select_folder(id);
                    self.publishing.set(true);
                    self.select_current_folder();
                    self.publishing.set(false);
                    self.publish_messages();
                } else {
                    self.layout();
                }
            }
        }
    }
    unsafe fn layout(&self) {
        unsafe {
            let Some(v) = self.viewport.get() else { return };
            if self.arranging.replace(true) {
                return;
            }
            let pane = self.single.get();
            let geo = self.panes.borrow().layout(v, pane);
            // Reduce only exterior chrome, never icon targets or text size.
            let tight = !geo.split && v.width as f32 <= 360.0 * v.font_scale.max(1.0);
            if self.compact_spacing.replace(tight) != tight {
                gtk_box_set_spacing(self.bar, if tight { 2 } else { 6 });
                let gutter = if tight { 2 } else { 8 };
                gtk_widget_set_margin_start(self.bar, gutter);
                gtk_widget_set_margin_end(self.bar, gutter);
            }
            for (w, visible) in [
                (self.rail_scroll, geo.split),
                (self.pager.root, geo.split || pane == SinglePane::Feed),
                (self.reader_scroll, geo.split || pane == SinglePane::Reader),
                (self.back, !geo.split && pane == SinglePane::Reader),
                (
                    self.chooser,
                    !geo.split && !self.app.borrow().folders.is_empty(),
                ),
                (self.folder_title, geo.split),
            ] {
                gtk_widget_set_visible(w, i32::from(visible));
            }
            if geo.split {
                for (p, w) in [
                    (self.outer, geo.folders.width),
                    (self.inner, geo.feed.width),
                ] {
                    if gtk_paned_get_position(p) != w {
                        gtk_paned_set_position(p, w);
                    }
                }
            }
            self.arranging.set(false);
        }
    }
}

unsafe extern "C" fn allocated(w: Widget, a: *const Allocation, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        let a = &*a;
        let v = Viewport {
            width: a.width,
            height: a.height,
            scale: 1.0,
            font_scale: gtk::font_scale(w),
            rtl: gtk_widget_get_direction(w) == 2,
            platform: Platform::Desktop,
        };
        let old = s.viewport.replace(Some(v));
        let changed = old.is_none_or(|o| {
            o.width != v.width
                || o.height != v.height
                || o.rtl != v.rtl
                || o.font_scale != v.font_scale
        });
        if changed && s.pending_layout.get() == 0 {
            // GTK is already allocating both GtkPaned children. Publish topology
            // from the next main-loop turn, after this allocation completes.
            s.pending_layout
                .set(g_idle_add_full(0, layout_pending, data, None));
        }
    }
}
#[link(name = "libglib-2.0.so.0", kind = "dylib", modifiers = "+verbatim")]
unsafe extern "C" {
    fn g_idle_add_full(
        priority: i32,
        callback: unsafe extern "C" fn(*mut c_void) -> i32,
        data: *mut c_void,
        notify: Option<unsafe extern "C" fn(*mut c_void)>,
    ) -> u32;
    fn g_source_remove(tag: u32) -> i32;
    fn g_set_prgname(name: *const std::ffi::c_char);
}
unsafe extern "C" fn layout_pending(data: *mut c_void) -> i32 {
    unsafe {
        let s = &*data.cast::<Window>();
        s.pending_layout.set(0);
        s.layout();
        0
    }
}
unsafe extern "C" fn combo_changed(w: Widget, data: *mut c_void) {
    unsafe {
        (&*data.cast::<Window>()).choose_folder(gtk_combo_box_get_active(w));
    }
}
unsafe extern "C" fn folder_chosen(_: Widget, row: Widget, data: *mut c_void) {
    unsafe {
        (&*data.cast::<Window>()).choose_folder(gtk_list_box_row_get_index(row));
    }
}
unsafe extern "C" fn message_chosen(_: Widget, row: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        if s.publishing.get() {
            return;
        }
        let idx = gtk_list_box_row_get_index(row);
        if idx < 0 {
            return;
        }
        let selected = s.app.borrow().messages.get(idx as usize).map(|x| x.0);
        if let Some(id) = selected {
            if !s.request_reader(id) {
                return;
            }
            s.mark_open(idx);
            s.single.set(SinglePane::Reader);
            s.publish_body();
            // A newly opened message must not inherit a previous heading selection.
            // Subsequent native Tab focus, drag selection and copy stay unchanged.
            gtk_label_select_region(s.title, 0, 0);
            if s.viewport.get().is_some_and(|v| !v.uses_split()) {
                gtk_widget_grab_focus(s.back);
            }
        }
    }
}
unsafe extern "C" fn back_clicked(_: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        s.details.dismiss();
        s.async_reader.cancel();
        s.single.set(SinglePane::Feed);
        s.layout();
        let a = s.app.borrow();
        let idx = a.messages.iter().position(|r| Some(r.0) == a.message_id);
        if let Some(idx) = idx {
            let row = gtk_list_box_get_row_at_index(s.feed, idx as i32);
            if !row.is_null() {
                gtk_widget_grab_focus(row);
            }
        }
    }
}
unsafe extern "C" fn position_changed(pane: Widget, _: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        if s.arranging.get() {
            return;
        }
        let Some(v) = s.viewport.get() else { return };
        if !v.uses_split() {
            return;
        }
        // GtkPaned also changes position during automatic allocation. Only
        // actual native handle input can replace the user's remembered width.
        let event = gtk_get_current_event();
        if event.is_null() {
            return;
        }
        let user = match gdk_event_get_event_type(event) {
            3..=7 | 37..=39 => gdk_event_get_window(event) == gtk_paned_get_handle_window(pane),
            8 => gtk_widget_has_focus(pane) != 0,
            _ => false,
        };
        gdk_event_free(event);
        if !user {
            return;
        }
        let layout = s.panes.borrow().layout(v, s.single.get());
        let (div, old) = if pane == s.outer {
            (Divider::Folders, layout.folders.width)
        } else {
            (Divider::Feed, layout.feed.width)
        };
        let delta = gtk_paned_get_position(pane) - old;
        s.panes
            .borrow_mut()
            .nudge(v, div, if v.rtl { -delta } else { delta });
        s.layout();
    }
}
unsafe extern "C" fn destroyed(_: Widget, data: *mut c_void) {
    unsafe {
        let state = &*data.cast::<Window>();
        let pending = state.pending_layout.replace(0);
        if pending != 0 {
            g_source_remove(pending);
        }
        state.async_reader.close();
        state.drafts.close();
        let _ = state.prefs.close(&state.panes.borrow());
        state.account.close();
        gtk_main_quit()
    }
}

pub(super) fn run(app: App) -> Result<(), String> {
    unsafe {
        let id = c"app.smallthings.email";
        g_set_prgname(id.as_ptr());
        gdk_set_program_class(id.as_ptr());
        if gtk_init_check(ptr::null_mut(), ptr::null_mut()) == 0 {
            return Err("No graphical display available.".into());
        }
        let loader = async_reader::AsyncReader::new(&app.profile)?;
        let root = gtk_window_new(0);
        gtk_window_set_icon_name(root, id.as_ptr());
        gtk_widget_set_name(root, c"smallthingz-mail".as_ptr());
        let _theme = appearance::ThemeBinding::start(root).map_err(|e| e.to_string())?;
        gtk_window_set_title(root, c"Email".as_ptr());
        gtk_window_set_default_size(root, 1040, 680);
        let mut state = Box::new(Window::new(app, root, loader));
        let data = (&mut *state as *mut Window).cast();
        connect(root, c"destroy", destroyed as *const (), data);
        state.async_reader.connect(data)?;
        state.details.connect(data);
        state.reader_links.connect(data);
        reader_link_hit::connect(state.reader, data);
        state.drafts.connect();
        connect(root, c"set-focus", refresh_focus::focus_changed as *const (), data);
        state.account.connect(data);
        state.pager.connect(data);
        connect(root, c"configure-event", reader_transition::configured as *const (), data);
        connect(state.outer, c"size-allocate", allocated as *const (), data);
        connect(
            state.outer,
            c"notify::position",
            position_changed as *const (),
            data,
        );
        connect(
            state.inner,
            c"notify::position",
            position_changed as *const (),
            data,
        );
        connect(state.chooser, c"changed", combo_changed as *const (), data);
        connect(
            state.rail,
            c"row-activated",
            folder_chosen as *const (),
            data,
        );
        connect(
            state.feed,
            c"row-activated",
            message_chosen as *const (),
            data,
        );
        connect(state.back, c"clicked", back_clicked as *const (), data);
        state.publish();
        gtk_widget_show_all(root);
        state.publish_body();
        gtk_main();
        service_ui::finish_changes();
        Ok(())
    }
}
