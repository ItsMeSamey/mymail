//! Thin GTK host for the portable Mail model and adaptive pane policy.
mod account;
use smallthingz_native_ui::mail::gtk_appearance as appearance;
mod async_reader;
mod captions;
mod drafts;
mod folder_descriptions;
#[cfg(test)]
mod first_launch_tests;
mod gtk;
mod inbox_row;
mod inline_cids;
mod pane_prefs;
mod pane_gesture;
mod splitter;
mod reader_back;
mod reader_find;
mod folder_search;
mod reader_subject;
mod reader_details;
mod reply_button;
mod quote_date;
mod reader_link_hit;
mod reader_links;
use smallthingz_native_ui::mail::linux::reader_body as reader_text;
mod reader_transition;
mod refresh_focus;
mod service_ui;
mod settings_choice;
mod sort_feedback;
mod storage_ui;

use crate::App;
use captions::caption;
use gtk::*;
use smallthingz_native_ui::{gtk_split_panes::SplitPanes, mail::linux::feed_pager::FeedPager};
use smallthingz_native_ui::mail::adaptive_layout::{
    Divider, PaneState, Platform, SinglePane, Viewport,
};
use smallthingz_native_ui::mail::{
    linux::folder_rail::FolderNavigation, pane_labels::PaneLabel,
};
use std::{
    cell::{Cell, RefCell},
    ffi::{c_void, CStr},
    ptr,
};

// Toolbar actions sample this window's published account once, on admission.
// The action/worker then owns that path even if the welcome visit ends.
type AccountRef = std::rc::Weak<RefCell<App>>;
fn action_profile(account: &AccountRef) -> Option<std::path::PathBuf> {
    let owner = account.upgrade()?;
    let profile = owner.try_borrow().ok()?.profile.clone();
    Some(profile)
}

struct FeedBefore { highlighted: Option<i64>, missing: bool, open_offered: bool }

struct Window {
    details: reader_details::Controls,
    reader_links: reader_links::Controls,
    link_hit: reader_link_hit::Hit,
    drafts: drafts::Controls,
    prefs: pane_prefs::PanePrefs,
    inbox_settings: service_ui::InboxControls,
    shown_sort: Cell<crate::store::InboxSort>,
    shown_alternatives: Cell<[bool; settings_choice::ALTERNATIVES.len()]>,
    sort_keys: [Cell<gtk::KeyLatch>; 2],
    check_key: Cell<gtk::KeyLatch>,
    startup_visit: Cell<u64>,
    sort_visit: Cell<u64>,
    quote_visit: Cell<u64>,
    inbox_cards: inbox_row::Cards,
    async_reader: async_reader::AsyncReader,
    inline_cids: inline_cids::Presentation,
    account: account::Controls,
    app: std::rc::Rc<RefCell<App>>,
    panes: RefCell<PaneState>,
    single: Cell<SinglePane>,
    viewport: Cell<Option<Viewport>>,
    publishing: Cell<bool>,
    arranging: Cell<bool>,
    divider_bounds: [Cell<Option<splitter::Bounds>>; 2],
    gesture: Cell<Option<pane_gesture::Start>>,
    pending_layout: Cell<u32>,
    pending_focus: refresh_focus::PendingRow,
    column: Widget,
    bar: Widget,
    settings: Widget,
    compact_spacing: Cell<bool>,
    back: Widget,
    folders: FolderNavigation,
    folder_counts: folder_descriptions::Counts,
    rail_scroll: Widget,
    feed: Widget,
    feed_publication: Cell<u64>,
    open_index: Cell<i32>,
    pager: FeedPager,
    reader: Widget,
    find: reader_find::Bar,
    folder_search: RefCell<Option<std::rc::Rc<folder_search::Form>>>,
    folder_search_retired: Cell<bool>,
    reader_scroll: Widget,
    title: Widget,
    subject_scroll: Widget,
    shell: SplitPanes,
    status: Widget,
    reader_described_by_status: Cell<bool>,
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
impl Window {
    unsafe fn root(&self) -> Widget { gtk_widget_get_toplevel(self.column) }

    unsafe fn new(mut app: App, root: Widget, async_reader: async_reader::AsyncReader) -> Self {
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
            let folders = FolderNavigation::new(caption(PaneLabel::Folders));
            // The chooser is the title at both widths. Its selected menu item
            // already exposes the full value to AT; keep the visual tooltip.
            let chooser = folders.chooser();
            accessible_description(chooser, c"");
            gtk_widget_show_all(chooser);
            gtk_widget_set_no_show_all(chooser, 1);
            gtk_box_pack_start(bar, chooser, 0, 0, 0);
            let mut panes = PaneState::default();
            let prefs = pane_prefs::PanePrefs::prime(&mut panes);
            prefs.restore_account(&mut app);
            let app = std::rc::Rc::new(RefCell::new(app));
            let account_ref = std::rc::Rc::downgrade(&app);
            // Compose follows the current folder in logical order, even when
            // a wide reader shares the window. Account actions stay at the end.
            let drafts = drafts::Controls::new(root, bar, account_ref.clone());
            let (settings, inbox_settings) = service_ui::button(root, account_ref, prefs.appearance());
            for button in [settings, back] {
                gtk_style_context_add_class(gtk_widget_get_style_context(button), c"flat".as_ptr());
            }
            gtk_box_pack_end(bar, settings, 0, 0, 0);
            let account = account::Controls::new(root, bar, inbox_settings.switch, inbox_settings.manage);
            let feed = gtk_list_box_new();
            gtk_widget_set_name(feed, c"mail-feed".as_ptr());
            let inbox_cards = inbox_row::Cards::new(root, settings, feed);
            accessible_name(feed, caption(PaneLabel::Messages));
            gtk_list_box_set_selection_mode(feed, 1);
            gtk_list_box_set_activate_on_single_click(feed, 1);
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
            let subject_scroll = reader_subject::viewport::new(title);
            gtk_box_pack_start(reader_header, subject_scroll, 1, 1, 0);
            gtk_box_pack_end(reader_header, reader_links.button, 0, 0, 0);
            gtk_box_pack_start(article, reader_header, 0, 1, 0);
            let details = reader_details::Controls::new();
            gtk_box_pack_start(article, details.root, 0, 1, 0);
            let find = reader_find::Bar::new(article);
            gtk_box_pack_start(article, scroll(reader), 1, 1, 0);
            let rail_scroll = scroll(folders.rail());
            use crate::catalog::StockLabel::{PreviousPage, NextPage};
            let pager = FeedPager::new(scroll(feed), &cstring(PreviousPage.label(captions::catalogs())),
                &cstring(NextPage.label(captions::catalogs())));
            let reader_scroll = article;
            let shell = SplitPanes::new(
                rail_scroll, pager.root(), reader_scroll,
                caption(PaneLabel::ResizeFolders), caption(PaneLabel::ResizeMessages),
            );
            gtk_box_pack_start(column, shell.root(), 1, 1, 0);
            let status = gtk_label_new(ptr::null());
            sort_feedback::bind(status);
            gtk_label_set_line_wrap(status, 1);
            gtk_label_set_xalign(status, 0.0);
            margins(status, 12, 8);
            // The expanding mail panes push normal notices to the bottom. During
            // setup, keep the guidance directly below the toolbar that contains Choose.
            gtk_box_pack_start(column, status, 0, 1, 0);
            gtk_box_pack_start(column, account.open, 0, 0, 0);
            gtk_box_pack_start(column, account.imap, 0, 0, 0);
            Self {
                details,
                reader_links,
                link_hit: Default::default(),
                drafts,
                prefs,
                inbox_settings,
                shown_sort: Cell::default(),
                shown_alternatives: Cell::default(),
                sort_keys: Default::default(),
                check_key: Cell::default(),
                startup_visit: Cell::new(0),
                sort_visit: Cell::new(0),
                quote_visit: Cell::new(0),
                inbox_cards,
                async_reader,
                inline_cids: Default::default(),
                account,
                app,
                panes: RefCell::new(panes),
                single: Cell::new(SinglePane::Feed),
                viewport: Cell::new(None),
                publishing: Cell::new(false),
                arranging: Cell::new(false),
                divider_bounds: Default::default(),
                gesture: Cell::new(None),
                pending_layout: Cell::new(0),
                pending_focus: Default::default(),
                column,
                bar,
                settings,
                compact_spacing: Cell::new(true),
                back,
                folders,
                folder_counts: Default::default(),
                rail_scroll,
                feed,
                feed_publication: Cell::new(0),
                open_index: Cell::new(-1),
                pager,
                reader,
                find,
                folder_search: Default::default(),
                folder_search_retired: Cell::new(false),
                reader_scroll,
                title, subject_scroll,
                shell,
                status,
                reader_described_by_status: Cell::new(false),
            }
        }
    }
    fn request_reader(&self, id: i64) -> bool {
        let Some(request) = self.app.borrow_mut().begin_reader(id) else {
            return false;
        };
        unsafe { sort_feedback::cancel(self.status); }
        self.inline_cids.retire();
        if let Err(error) = self.async_reader.request(request) {
            self.app
                .borrow_mut()
                .finish_reader(crate::reader_load::ReadResult {
                    source: None,
                    recipients: None,
                    forward: None,
                    reply: None,
                    request,
                    scene: Err(error),
                });
        }
        true
    }
    unsafe fn open_row(&self, index: usize) -> bool {
        if self.publishing.get() { return false; }
        let Some(id) = self.app.borrow().messages.get(index).map(|row| row.0) else { return false };
        let row = gtk_list_box_get_row_at_index(self.feed, index as i32);
        let before = self.app.borrow().flag_page_generation();
        if row.is_null() || !self.request_reader(id) { return false; }
        self.show_open_row(row, index, before);
        true
    }
    unsafe fn show_open_row(&self, row: Widget, index: usize, previous_page: u64) {
        self.single.set(SinglePane::Reader);
        if self.app.borrow().flag_page_generation() != previous_page {
            // The fourth distinct visit may release an older flag group and
            // move this message. Resolve its native mark and cursor by ID.
            let root = gtk_widget_get_toplevel(self.feed);
            let focus = gtk_window_get_focus(root);
            let owned = !focus.is_null() && (focus == row || gtk_widget_is_ancestor(focus, row) != 0);
            self.publish_messages(None);
            let selected = gtk_list_box_get_selected_row(self.feed);
            if owned && !selected.is_null() && gtk_widget_get_mapped(selected) != 0 && gtk_window_get_focus(root).is_null() {
                gtk_widget_grab_focus(selected);
            }
        } else {
            gtk_list_box_select_row(self.feed, row);
            self.mark_open(index as i32);
            self.publish_body();
        }
        gtk_label_select_region(self.title, 0, 0);
    }
    unsafe fn refresh_dates(&self) {
        let dates = inbox_row::Dates::now();
        inbox_row::refresh_dates(self.feed, &self.app.borrow().messages, &dates, self.prefs.appearance());
        let stamp = self.app.borrow().reader_timestamp_ms();
        self.details.refresh_date(stamp, &dates);
    }
    unsafe fn refresh_loaded(&self) -> crate::FeedChange {
        self.refresh_using(|a| Ok::<_, std::convert::Infallible>(a.reload_comparing_rows(true))).unwrap()
    }
    unsafe fn refresh_using<E>(&self, reload: impl FnOnce(&mut App) -> Result<crate::FeedChange, E>) -> Result<crate::FeedChange, E> {
        let publication = self.feed_publication.get();
        let viewport = inbox_row::ArrivalAnchor::capture(self.feed, &self.app.borrow().messages);
        let focus = refresh_focus::RowFocus::capture(self, gtk_widget_get_toplevel(self.feed));
        let visible_focus = focus.as_ref().and_then(|f| f.visible_feed_id(self.feed));
        let change = self.refresh_prepared(|a, _| {
            let change = reload(a)?;
            if change == crate::FeedChange::OtherMailbox { self.prefs.restore_account(a); }
            Ok(change)
        })?;
        // A nested GTK publication supersedes both the saved focus and the viewport.
        let expected = publication.wrapping_add(u64::from(change != crate::FeedChange::Unchanged));
        if self.feed_publication.get() != expected { return Ok(change); }
        let target = viewport.filter(|_| change.keeps_folder() && change != crate::FeedChange::Unchanged)
            .and_then(|anchor| {
                let app = self.app.borrow();
                let target = anchor.bind(self.feed, &app.messages)?;
                let focused = visible_focus.and_then(|id| app.messages.iter().position(|m| m.0 == id));
                Some((target, focused))
            });
        if let Some(focus) = focus {
            let fallback = if self.app.borrow().profile_missing { self.account.choose() } else { self.account.refresh() };
            focus.restore(self, fallback, change);
        }
        // Giving the keyboard back to a surviving row can itself scroll the
        // list. Apply the visual anchor last unless it would hide that previously
        // visible, still-focused message. Never select or activate to scroll.
        if let Some((target, focused)) = target { target.restore(self.feed, focused); }
        Ok(change)
    }
    unsafe fn feed_row_id(&self, row: Widget) -> Option<i64> {
        if row.is_null() { return None; }
        let index = usize::try_from(gtk_list_box_row_get_index(row)).ok()?;
        self.app.borrow().messages.get(index).map(|message| message.0)
    }
    unsafe fn feed_before(&self) -> FeedBefore {
        let highlighted = self.feed_row_id(gtk_list_box_get_selected_row(self.feed));
        let app = self.app.borrow();
        FeedBefore { highlighted, missing: app.profile_missing, open_offered: app.can_choose_initial_account() }
    }
    unsafe fn refresh_prepared<E>(&self, reload: impl FnOnce(&mut App, Option<i64>) -> Result<crate::FeedChange, E>) -> Result<crate::FeedChange, E> {
        let before = self.feed_before();
        let change = reload(&mut self.app.borrow_mut(), before.highlighted)?;
        Ok(self.publish_change(before, change, None))
    }
    unsafe fn publish_change(&self, before: FeedBefore, mut change: crate::FeedChange,
        sort_notice: Option<String>) -> crate::FeedChange {
        sort_feedback::cancel(self.status);
        let FeedBefore { highlighted, missing: was_missing, open_offered: was_offer } = before;
        self.publishing.set(true);
        let mailbox = change == crate::FeedChange::OtherMailbox;
        let (available, pending) = {
            let a = self.app.borrow();
            (a.can_foreground_refresh(), a.maildir_first_scan_pending())
        };
        let command_focus = self.account.replace_commands(mailbox, available, pending);
        if mailbox {
            // No menu or queued choice may outlive the displayed account.
            gtk_toggle_button_set_active(self.settings, 0);
            self.inbox_settings.sort_by.dismiss(self);
            self.inbox_settings.quoting.dismiss(self);
            gtk_combo_box_popdown(self.inbox_settings.date_order);
        }
        // A rejected bound reload must not retire the reader on the old screen.
        self.inline_cids.retire();
        self.async_reader.cancel();
        let (missing, offer) = {
            let a = self.app.borrow();
            (a.profile_missing, a.can_choose_initial_account())
        };
        if missing != was_missing || (mailbox && missing) { self.describe_with_status(self.account.choose(), missing); }
        if offer != was_offer { self.describe_with_status(self.account.open, offer); }
        let still_selected = self.app.borrow().message_id;
        if let Some(id) = still_selected {
            let before = self.app.borrow().flag_page_generation();
            self.request_reader(id);
            if change == crate::FeedChange::Unchanged && self.app.borrow().flag_page_generation() != before {
                change = crate::FeedChange::SameFolder;
            }
        }
        // Rebinding the same page/reader normally resets its status. A sort is not a
        // dismissal of an outstanding notice. Newly produced diagnostics take priority.
        if let Some(notice) = sort_notice {
            let mut app = self.app.borrow_mut();
            if app.status.is_empty() { app.set_notice(notice); }
        }
        unsafe {
            if change == crate::FeedChange::Unchanged {
                self.refresh_dates();
                // Keep the native keyboard selection and ATK relation on the live row.
                self.publish_feed_state();
            } else if change.keeps_folder_rows() {
                // Message arrivals do not withdraw a live folder chooser or
                // replace a focused rail row on the same folder publication.
                self.publish_messages(highlighted);
            } else {
                self.publish(highlighted.filter(|_| change.keeps_folder()));
            }
        }
        if change.keeps_folder_rows() { folder_descriptions::sync(self, true); }
        self.account.restore_command_focus(command_focus);
        if missing && !was_missing && !was_offer && gtk_window_get_focus(gtk_widget_get_toplevel(self.column)).is_null() {
            // GTK clears focus when an occupied source withdraws its last
            // action. Restore the now-available Maildir action, not a new file offer.
            self.account.recover_focus(self.account.choose());
        }
        change
    }
    unsafe fn publish(&self, highlight: Option<i64>) {
        unsafe {
            self.publishing.set(true);
            self.folder_counts.retire();
            self.inbox_settings.startup.dismiss(self);
            {
                let a = self.app.borrow();
                let chooser = self.folders.chooser();
                let state = a.folder_choice_state();
                let visible = state != crate::FolderChoiceState::Hidden;
                let actionable = state == crate::FolderChoiceState::Alternatives;
                // Withdraw an open menu before replacing its model. When no
                // alternatives remain, leave focus on the existing account action.
                if gtk_widget_get_mapped(chooser) != 0 {
                    let focus = gtk_window_get_focus(gtk_widget_get_toplevel(chooser));
                    let redirect = !actionable && !focus.is_null() && (focus == chooser || gtk_widget_is_ancestor(focus, chooser) != 0);
                    gtk_combo_box_popdown(chooser);
                    if redirect {
                        self.account.recover_focus(self.account.choose());
                    }
                }
                gtk_widget_set_sensitive(chooser, i32::from(actionable));
                gtk_widget_set_visible(chooser, i32::from(visible));
                let names = captions::folder_names();
                let current = self.folders.set_rows(a.folders.iter().map(|row| row.item(a.folder_id, names)));
                self.bind_folder(current);
            }
            self.publishing.set(false);
            self.publish_messages(highlight);
        }
    }
    unsafe fn select_current_folder(&self) {
        unsafe {
            let a = self.app.borrow();
            self.bind_folder(a.folders.iter().enumerate().find_map(|(i, row)|
                (Some(row.id) == a.folder_id).then(|| (i as i32, row.display_name(captions::folder_names())))));
        }
    }
    unsafe fn bind_folder(&self, current: Option<(i32, &str)>) {
        unsafe {
            let (idx, title) = current.unwrap_or((-1, ""));
            self.folders.select(idx, &cstring(title));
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
    unsafe fn publish_messages(&self, highlight: Option<i64>) {
        folder_search::close(self);
        self.feed_publication.set(self.feed_publication.get().wrapping_add(1));
        sort_feedback::cancel(self.status);
        unsafe {
            self.publishing.set(true);
            self.pending_focus.cancel();
            self.mark_open(-1);
            clear(self.feed);
            {
                let a = self.app.borrow();
                let mut open = ptr::null_mut();
                let mut selected = ptr::null_mut();
                let dates = inbox_row::Dates::now();
                for message in &a.messages {
                    let active = Some(message.0) == a.message_id;
                    let row = inbox_row::new(message, active, &dates, self.prefs.appearance());
                    self.inbox_cards.bind(row);
                    gtk_list_box_insert(self.feed, row, -1);
                    if active { open = row; }
                    if Some(message.0) == highlight { selected = row; }
                }
                gtk_widget_show_all(self.feed);
                if !open.is_null() { self.mark_open(gtk_list_box_row_get_index(open)); }
                let cursor = if selected.is_null() { open } else { selected };
                if !cursor.is_null() {
                    gtk_list_box_select_row(self.feed, cursor);
                }
            }
            self.publish_feed_state();
        }
    }
    unsafe fn publish_feed_state(&self) {
        unsafe {
            self.publishing.set(true);
            let (available, pending, open, maildir, switch, imap, manage) = {
                let a = self.app.borrow();
                (a.can_foreground_refresh(), a.maildir_first_scan_pending(),
                    a.can_choose_initial_account(), a.profile_missing || a.store.is_some(), a.account_switch_source().is_some(),
                    a.offers_imap_setup(), a.manages_imap_password())
            };
            self.account.bind_sources(open, maildir, switch, imap, manage);
            self.account.bind_refresh(available, pending);
            {
                let a = self.app.borrow();
                self.inbox_settings.startup.bind(&a);
                self.inbox_settings.bind_sort(&a, self);
                self.pager.update(a.has_display_page(false), a.has_display_page(true));
                if a.message_id.is_none() { self.single.set(SinglePane::Feed); }
            }
            self.publishing.set(false);
            self.publish_body();
        }
    }
    unsafe fn publish_body(&self) {
        unsafe { self.publish_body_for(None) }
    }
    unsafe fn publish_body_for(&self, finished: Option<crate::reader_load::ReadRequest>) {
        unsafe {
            if self.inline_cids.defer_publication(finished) { return; }
            self.find.retire();
            {
                let a = self.app.borrow();
                self.link_hit.scene.take(); // Never act on coordinates while replacing the native buffer.
                self.link_hit.dismiss_menu(self.reader);
                self.reader_links.update(&a);
                let changed_visit = self.details.update(&a);
                self.details.update_recipients(&a, self.prefs.appearance().show_correspondent_names);
                let subject = a
                    .message_id
                    .and_then(|id| a.messages.iter().find(|r| r.0 == id))
                    .map(|r| a.heading_for(r, captions::no_subject()));
                if let Some(subject) = subject.as_deref() {
                    let subject = cstring(subject);
                    // Async body publication must not reset a deliberate heading selection.
                    if CStr::from_ptr(gtk_label_get_text(self.title)) != subject.as_c_str() {
                        gtk_label_set_text(self.title, subject.as_ptr());
                    }
                } else if !CStr::from_ptr(gtk_label_get_text(self.title)).to_bytes().is_empty() {
                    gtk_label_set_text(self.title, c"".as_ptr());
                }
                if changed_visit { reader_subject::viewport::rewind(self.subject_scroll); }
                gtk_widget_set_visible(self.subject_scroll, i32::from(subject.is_some()));
                let installed = if a.message_id.is_none() && !a.messages.is_empty() {
                    self.inline_cids.retire();
                    reader_text::clear(self.reader, caption(PaneLabel::SelectMessage));
                    false
                } else {
                    let image_plan = finished.filter(|&req| {
                        !a.reader.inline_cids.is_empty() && self.async_reader.needs_paint(req)
                    }).and_then(|req| {
                        let plan = crate::reader_image_slots::plan(&a.reader)
                            .filter(|cells| cells.iter().any(Option::is_some));
                        if plan.is_none() { self.async_reader.abandon_paint(req); }
                        plan.map(|cells| (req, cells))
                    });
                    if let Some((req, cells)) = image_plan {
                        self.inline_cids.bind(self, req, &a.reader, cells);
                        self.inline_cids.matches(self.reader, Some(req))
                    } else if finished.is_some() || !self.inline_cids.matches(self.reader, a.reader_header_key()) {
                        self.inline_cids.retire();
                        reader_text::set(self.reader, &a.reader.text, &a.reader.spans);
                        true
                    } else { true }
                };
                if installed { self.link_hit.scene.replace(a.drawn_link_scene()); }
                self.publish_status(&a);
            }
            self.layout();
        }
    }
    unsafe fn choose_folder(&self, idx: i32, activated: bool) {
        unsafe {
            if self.publishing.get() || idx < 0 {
                return;
            }
            let selected = self.app.borrow().folders.get(idx as usize).map(|row| row.id);
            if let Some(id) = selected {
                let changed = self.app.borrow().folder_id != Some(id);
                if !changed && !activated {
                    self.single.set(SinglePane::Feed);
                    self.layout();
                    return;
                }
                let loaded = self.app.borrow_mut().select_folder(id);
                if !loaded && !changed {
                    let a = self.app.borrow();
                    self.publish_status(&a);
                    return;
                }
                self.inline_cids.retire();
                self.async_reader.cancel();
                self.single.set(SinglePane::Feed);
                self.publishing.set(true);
                self.select_current_folder();
                self.publishing.set(false);
                self.publish_messages(None);
            }
        }
    }
    unsafe fn publish_status(&self, app: &App) {
        let error = app.message_id.is_some() && app.reader_owns_status;
        let was_error = self.reader_described_by_status.replace(error);
        if was_error && !error { self.describe_with_status(self.reader, false); }
        if app.status.is_empty() && sort_feedback::source(self.status) != 0 { return; }
        sort_feedback::cancel(self.status);
        let text = app.status.text(captions::catalogs());
        let text_c = cstring(text);
        if CStr::from_ptr(gtk_label_get_text(self.status)) != text_c.as_c_str() {
            gtk_label_set_text(self.status, text_c.as_ptr());
        }
        gtk_widget_set_visible(self.status, i32::from(!text.is_empty()));
        if error && !was_error { self.describe_with_status(self.reader, true); }
    }
    unsafe fn set_notice(&self, message: &str) {
        self.app.borrow_mut().set_notice(message.to_owned());
        self.publish_status(&self.app.borrow());
    }
    unsafe fn describe_with_status(&self, widget: Widget, enabled: bool) {
        let owner = gtk_widget_get_accessible(widget);
        let status = gtk_widget_get_accessible(self.status);
        let relation = atk_relation_type_for_name(c"described-by".as_ptr());
        if enabled {
            atk_object_add_relationship(owner, relation, status);
        } else {
            atk_object_remove_relationship(owner, relation, status);
        }
    }
    unsafe fn present_launch(&self, root: Widget, compose: Option<crate::draft::DraftSession>) {
        self.present(root);
        if let Some(draft) = compose {
            if !drafts::open_editor(&self.drafts, Some(draft)) {
                use smallthingz_native_ui::mail::draft_labels::DraftLabel;
                self.set_notice(DraftLabel::CannotDisplay.label(captions::catalogs()));
            }
        }
    }

    unsafe fn present(&self, root: Widget) {
        // Resolve the account's visibility before GTK maps or focuses any child.
        gtk_widget_show_all(self.column);
        self.publish(None);
        let (missing, open) = {
            let a = self.app.borrow();
            (a.profile_missing, a.can_choose_initial_account())
        };
        if missing || open {
            if missing { self.describe_with_status(self.account.choose(), true); }
            if open { self.describe_with_status(self.account.open, true); }
            gtk_widget_grab_focus(if missing { self.account.choose() } else { self.account.open });
        } else if self.app.borrow().maildir_first_scan_pending() {
            gtk_widget_grab_focus(self.account.refresh());
        }
        gtk_widget_set_visible(root, 1);
        self.layout();
    }
    fn in_setup(&self) -> bool {
        let a = self.app.borrow();
        a.profile_missing || a.can_choose_initial_account()
    }

    unsafe fn layout(&self) {
        unsafe {
            let setup = self.in_setup();
            let viewport = self.viewport.get();
            if viewport.is_none() && !setup { return; }
            if self.arranging.replace(true) {
                return;
            }
            let pane = self.single.get();
            let geo = viewport.filter(|_| !setup).map(|v| self.panes.borrow().layout(v, pane));
            let split = geo.as_ref().is_some_and(|g| g.split);
            let feed = !setup && (split || pane == SinglePane::Feed);
            let resize_focus = reader_transition::Withdrawn::capture(self, split, pane, setup);
            let (compose, fallback) = {
                let a = self.app.borrow();
                let admitted = a.offers_feed_compose();
                let next = if a.profile_missing { self.account.choose() } else if a.can_choose_initial_account() { self.account.open }
                    else if !admitted && a.maildir_first_scan_pending() { self.account.refresh() } else { self.back };
                (feed && admitted, next)
            };
            let compose_focus = self.drafts.bind_feed(compose);
            // AT can request focus directly on a child of an unmapped container.
            for w in [self.shell.root(), self.back] {
                gtk_widget_set_sensitive(w, i32::from(!setup));
            }
            // Reduce only exterior chrome, never icon targets or text size.
            let tight = viewport.is_none_or(|v| !split && compact_chrome(v));
            if self.compact_spacing.replace(tight) != tight {
                gtk_box_set_spacing(self.bar, if tight { 2 } else { 6 });
                let gutter = if tight { 2 } else { 8 };
                gtk_widget_set_margin_start(self.bar, gutter);
                gtk_widget_set_margin_end(self.bar, gutter);
            }
            if setup || (!split && pane != SinglePane::Reader) { self.find.retire(); }
            for (w, visible) in [
                (self.rail_scroll, split),
                (self.pager.root(), feed),
                (self.reader_scroll, !setup && (split || pane == SinglePane::Reader)),
                (self.back, !setup && !split && pane == SinglePane::Reader),
                (self.shell.inner(), !setup),
                (self.shell.root(), !setup),
            ] {
                gtk_widget_set_visible(w, i32::from(visible));
            }
            if let Some(focus) = resize_focus { focus.restore(self); }
            if compose_focus && gtk_window_get_focus(gtk_widget_get_toplevel(self.column)).is_null()
                && gtk_widget_get_mapped(fallback) != 0 && gtk_widget_is_sensitive(fallback) != 0 {
                gtk_widget_grab_focus(fallback);
            }
            if let Some(geo) = geo.filter(|g| g.split) {
                for (p, w) in [
                    (self.shell.root(), geo.folders.width),
                    (self.shell.inner(), geo.feed.width),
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

fn compact_chrome(v: Viewport) -> bool { v.width as f32 <= 360.0 * v.font_scale.max(1.0) }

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
        if changed {
            s.gesture.set(None);
            s.inbox_settings.fit(s.settings, v);
        }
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
// Most appearance options change only existing row labels. Sender order also
// depends on the correspondent names preference and can require a new page.
unsafe extern "C" fn appearance_changed(control: Widget, data: Widget) {
    let s = &*data.cast::<Window>();
    let previous = s.prefs.appearance();
    let blocked = s.publishing.get() || s.app.try_borrow_mut().is_err();
    let result = if control == s.inbox_settings.correspondent_names {
        let value = gtk_toggle_button_get_active(control) != 0;
        let prior = previous.show_correspondent_names;
        if prior == value { return; }
        if blocked { gtk_toggle_button_set_active(control, i32::from(prior)); return; }
        let context = pane_prefs::PanePrefs::sender_context(value);
        match reorder_feed(s, None, |app, highlighted| {
            app.set_sender_context_with(context, highlighted, || s.prefs.set_correspondent_names(value)
                .map_err(|e| format!("Could not save presentation setting: {e}")))
        }) {
            Ok(true) => return, // The newly published sorted page already uses the new display mode.
            Ok(false) => Some(Ok(())), // Preserve existing widgets, selection and scroll below.
            Err(e) => {
                gtk_toggle_button_set_active(control, i32::from(prior));
                s.set_notice(&e);
                return;
            }
        }
    } else if control == s.inbox_settings.sender_order {
        let value = gtk_toggle_button_get_active(control) != 0;
        if value == previous.sender_first { return; }
        let result = (!blocked).then(|| s.prefs.set_sender_first(value));
        if !matches!(result, Some(Ok(()))) { gtk_toggle_button_set_active(control, i32::from(previous.sender_first)); }
        result
    } else if control == s.inbox_settings.preview_lines {
        let value = u8::try_from(gtk_combo_box_get_active(control)).ok().and_then(crate::store::PreviewLines::new);
        if value == Some(previous.preview_lines) { return; }
        let result = value.filter(|_| !blocked).map(|v| s.prefs.set_preview_lines(v));
        if !matches!(result, Some(Ok(()))) {
            gtk_combo_box_set_active(control, i32::from(previous.preview_lines.get()));
        }
        result
    } else {
        let value = u8::try_from(gtk_combo_box_get_active(control)).ok().and_then(crate::calendar::InboxDateFormat::from_index);
        if value == Some(previous.date_format) { return; }
        let result = value.filter(|_| !blocked).map(|v| s.prefs.set_date_format(v));
        if !matches!(result, Some(Ok(()))) { gtk_combo_box_set_active(control, i32::from(previous.date_format.index())); }
        result
    };
    let Some(result) = result else { return };
    if let Err(e) = result {
        s.set_notice(&format!("Could not save presentation setting: {e}"));
        return;
    }
    s.publishing.set(true);
    let anchor = inbox_row::ScrollAnchor::capture(s.feed);
    if control == s.inbox_settings.date_format {
        s.refresh_dates();
    } else {
        let app = s.app.borrow();
        let appearance = s.prefs.appearance();
        inbox_row::reproject(s.feed, &app.messages, app.message_id, appearance);
        if control == s.inbox_settings.correspondent_names {
            s.details.update_recipients(&app, appearance.show_correspondent_names);
        }
    }
    if let Some(anchor) = anchor { anchor.restore(s.feed); }
    s.publishing.set(false);
}

// The hidden combo is not a shortcut route. Both actual input owners call the
// same account-bound transaction, then accept its republished control values.
unsafe extern "C" fn date_order_changed(control: Widget, data: Widget) {
    use crate::store::DateOrder;
    let s = &*data.cast::<Window>();
    // A native model rebind can emit changed with no selected row mid-update.
    if s.publishing.get() { return; }
    let selected = gtk_combo_box_get_active(control);
    let previous = s.shown_sort.get();
    let before = i32::from(previous.order() == DateOrder::EarliestFirst);
    if selected == before { return; }
    if !matches!(selected, 0 | 1) || s.app.try_borrow_mut().is_err()
        || gtk_widget_get_mapped(control) == 0 || gtk_widget_is_sensitive(control) == 0
    {
        gtk_combo_box_set_active(control, before);
        return;
    }
    let next = previous.with_order(if selected == 1 { DateOrder::EarliestFirst } else { DateOrder::LatestFirst });
    if let Err(error) = change_inbox_sort(s, next, None) {
        gtk_combo_box_set_active(control, before);
        s.set_notice(&error);
    }
}

unsafe fn change_inbox_sort(s: &Window, next: crate::store::InboxSort, offered_key: Option<&str>) -> Result<(), String> {
    use crate::catalog::InboxSortFeedback as _;
    let (previous, was_reader_error, notice) = {
        let a = s.app.borrow();
        (a.inbox_sort(), a.reader_owns_status, a.sort_foreground_notice())
    };
    let result = reorder_feed(s, notice, |app, highlighted| {
        app.commit_inbox_sort(next, highlighted, offered_key, |key, sort| {
            s.prefs.save_sort(&format!("{key}="), sort)
        })
    });
    if !was_reader_error && matches!(result, Ok(true)) {
        let caption = {
            let app = s.app.borrow();
            if app.status.is_empty() && app.inbox_sort() == next {
                next.direction_feedback_after(previous)
            } else { None }
        };
        if let Some(caption) = caption {
            sort_feedback::show(s.status, &cstring(caption.label(captions::catalogs())));
        }
    }
    if result.is_err() {
        // A full-folder check can withdraw one criterion without changing the
        // current page. Retire that menu visit, not the rows or the reader.
        let app = s.app.borrow();
        if s.shown_alternatives.get() != settings_choice::ALTERNATIVES.map(|f| app.sort_field_available(f)) {
            let was_publishing = s.publishing.replace(true);
            s.inbox_settings.bind_sort(&app, s);
            s.publishing.set(was_publishing);
        }
    }
    result.map(|_| ())
}

unsafe fn reorder_feed(s: &Window, sort_notice: Option<String>, update: impl FnOnce(&mut App, Option<i64>) -> Result<bool, String>) -> Result<bool, String> {
    let root = gtk_widget_get_toplevel(s.feed);
    let focus = gtk_window_get_focus(root);
    let focused_row = gtk_container_get_focus_child(s.feed);
    let focused_id = if !focus.is_null() && !focused_row.is_null()
        && (focus == focused_row || gtk_widget_is_ancestor(focus, focused_row) != 0)
    { s.feed_row_id(focused_row) } else { None };
    let before = s.feed_before();
    if !update(&mut s.app.borrow_mut(), before.highlighted)? { return Ok(false); }
    s.publish_change(before, crate::FeedChange::SameFolder, sort_notice);
    if let Some(id) = focused_id.filter(|_| gtk_window_get_focus(root).is_null()) {
        // Never focus the new occupant of a prior index or activate a message.
        let index = s.app.borrow().messages.iter().position(|row| row.0 == id);
        let row = index.map(|i| gtk_list_box_get_row_at_index(s.feed, i as i32));
        if let Some(row) = row.filter(|&w| !w.is_null() && gtk_widget_get_mapped(w) != 0) {
            let cursor = gtk_list_box_get_selected_row(s.feed);
            gtk_widget_grab_focus(row);
            if gtk_list_box_get_selected_row(s.feed) != cursor { gtk_list_box_select_row(s.feed, cursor); }
        } else { gtk_widget_grab_focus(s.settings); }
    }
    Ok(true)
}

unsafe extern "C" fn combo_changed(w: Widget, data: *mut c_void) {
    unsafe {
        if gtk_widget_get_mapped(w) != 0 && gtk_widget_is_sensitive(w) != 0 {
            (&*data.cast::<Window>()).choose_folder(gtk_combo_box_get_active(w), false);
        }
    }
}
unsafe extern "C" fn folder_chosen(rail: Widget, row: Widget, data: *mut c_void) {
    unsafe {
        if !row.is_null() && gtk_widget_get_mapped(rail) != 0 {
            (&*data.cast::<Window>()).choose_folder(gtk_list_box_row_get_index(row), true);
        }
    }
}
unsafe extern "C" fn turn_page<const ADVANCE: bool>(_: Widget, state: *mut c_void) {
    let s = &*state.cast::<Window>();
    if s.publishing.get() { return; }
    let (loaded, cleared) = {
        let Ok(mut a) = s.app.try_borrow_mut() else { return };
        if !a.has_display_page(ADVANCE) { return; }
        let previous = a.message_id;
        let loaded = a.turn_display_page(ADVANCE);
        (loaded, previous.is_some() && a.message_id != previous)
    };
    if !loaded {
        // A stale boundary did not publish a page. Leave the mounted rows,
        // focus, reader request and its pane alone; only expose the reason.
        s.publish_status(&s.app.borrow());
        return;
    }
    if cleared {
        s.inline_cids.retire();
        s.async_reader.cancel();
    }
    s.single.set(SinglePane::Feed);
    s.publish_messages(None);
}

unsafe extern "C" fn message_chosen(_: Widget, row: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        let Ok(index) = usize::try_from(gtk_list_box_row_get_index(row)) else { return };
        if s.open_row(index) && s.viewport.get().is_some_and(|v| !v.uses_split()) {
            gtk_widget_grab_focus(s.back);
        }
    }
}
unsafe extern "C" fn back_clicked(_: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        let root = s.root();
        let compact_reader = || s.single.get() == SinglePane::Reader && gtk_widget_get_mapped(s.back) != 0;
        if s.publishing.get() || s.arranging.get() || !compact_reader() || gtk_widget_is_sensitive(s.back) == 0
            || !window_accepts_input(root, Some(s.back)) { return; }
        let visit = s.app.borrow().reader_header_key();
        s.details.dismiss();
        if !compact_reader() || s.app.borrow().reader_header_key() != visit || !window_accepts_input(root, Some(s.back)) { return; }
        // Back hides this pane but keeps its selection for a later split view.
        // Unmap disarms its frame gate; a new selection or reload cancels its work.
        let departed = gtk_window_get_focus(root);
        s.single.set(SinglePane::Feed);
        s.layout();
        let row_for_visit = || {
            let app = s.app.try_borrow().ok()?;
            if visit.is_none() || app.reader_header_key() != visit || s.single.get() != SinglePane::Feed { return None; }
            let row = gtk_list_box_get_row_at_index(s.feed, app.open_reader_row()? as i32);
            (!row.is_null() && gtk_widget_get_mapped(row) != 0 && gtk_widget_is_sensitive(row) != 0).then_some(row)
        };
        let Some(row) = row_for_visit() else { return };
        if !window_accepts_input(root, None) { return; }
        let before = gtk_window_get_focus(root);
        gtk_list_box_select_row(s.feed, row);
        // row-selected runs synchronously: selection, focus, or the row itself
        // may already belong to a different visit. Never dereference the old row.
        let Some(current) = row_for_visit() else { return };
        let focus = gtk_window_get_focus(root);
        if current == row && gtk_list_box_get_selected_row(s.feed) == current
            && (before.is_null() || before == departed || before == current)
            && (focus.is_null() || focus == before) && window_accepts_input(root, None) {
            gtk_widget_grab_focus(current);
        }
    }
}
unsafe extern "C" fn position_changed(pane: Widget, _: Widget, data: *mut c_void) {
    unsafe {
        let s = &*data.cast::<Window>();
        if s.arranging.get() || s.in_setup() {
            return;
        }
        let Some(v) = s.viewport.get() else { return };
        if !v.uses_split() {
            return;
        }
        let Some(index) = s.shell.dividers().iter().position(|&p| p == pane) else { return };
        let event = gtk_get_current_event();
        let pointer = if event.is_null() {
            if !splitter::admits_value(s, pane, index) { return; }
            false // Native AtkValue setters run without a GDK event.
        } else {
            let kind = gdk_event_get_event_type(event);
            let pointer = matches!(kind, 3..=7 | 37..=39);
            let owned = (pointer && gdk_event_get_window(event) == gtk_paned_get_handle_window(pane))
                || (kind == 8 && gtk_widget_has_focus(pane) != 0);
            gdk_event_free(event);
            if !owned { return; }
            pointer
        };
        if !pointer { s.gesture.set(None); }
        let layout = s.panes.borrow().layout(v, s.single.get());
        let (div, old) = if index == 0 {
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
        folder_search::shutdown(state);
        let pending = state.pending_layout.replace(0);
        if pending != 0 {
            g_source_remove(pending);
        }
        state.inline_cids.shutdown();
        state.async_reader.close();
        state.drafts.close();
        if let Err(e) = state.prefs.close(&state.panes.borrow()) {
            eprintln!("Could not save mail pane widths: {e}");
        }
        state.account.close();
        gtk_main_quit()
    }
}

pub(super) fn reader_image_label() -> &'static str {
    smallthingz_native_ui::mail::image_label(captions::catalogs())
}

pub(super) fn run(app: App, compose: Option<crate::draft::DraftSession>) -> Result<(), String> {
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
        // Keep the existing editor veto first, even during inline image insertion.
        connect(root, c"delete-event", inline_cids::defer_close as *const (), data);
        connect(root, c"set-focus", refresh_focus::focus_changed as *const (), data);
        state.account.connect(data);
        connect(state.inbox_settings.sender_order, c"toggled", appearance_changed as *const (), data);
        connect(state.inbox_settings.correspondent_names, c"toggled", appearance_changed as *const (), data);
        connect(state.inbox_settings.preview_lines, c"changed", appearance_changed as *const (), data);
        connect(state.inbox_settings.date_format, c"changed", appearance_changed as *const (), data);
        connect(state.inbox_settings.date_order, c"changed", date_order_changed as *const (), data);
        state.inbox_settings.sort_by.connect(data);
        state.inbox_settings.startup.connect(data);
        settings_choice::connect_quote(&state, data);
        let [previous, next] = state.pager.buttons();
        connect(previous, c"clicked", turn_page::<false> as *const (), data);
        connect(next, c"clicked", turn_page::<true> as *const (), data);
        connect(root, c"configure-event", reader_transition::configured as *const (), data);
        // The content column keeps tracking resizes while setup hides the split panes.
        connect(state.column, c"size-allocate", allocated as *const (), data);
        for pane in state.shell.dividers() {
            splitter::connect(pane, data);
            pane_gesture::connect(pane, data);
        }
        folder_descriptions::connect_to(&state, data);
        connect(state.folders.chooser(), c"changed", combo_changed as *const (), data);
        connect(
            state.folders.rail(),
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
        reader_back::connect(root, data);
        connect(state.back, c"clicked", back_clicked as *const (), data);
        state.present_launch(root, compose);
        gtk_main();
        // No callback can remain on this UI stack after the loop unwinds.
        // Retire the dialog and its idle source before dropping their Window data.
        folder_search::shutdown(&state);
        service_ui::finish_changes();
        Ok(())
    }
}
