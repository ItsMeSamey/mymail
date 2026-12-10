//! The anchored Settings fields admit deliberate activation of a checked native
//! choice. Rebinding values, dismissing a popup and retiring its items do not commit.
use super::{captions, gtk::*, pane_prefs::PanePrefs, service_ui::wrap_caption, Window};
use crate::{catalog::{SortFieldLabels as _, StockLabel}, reply::QuoteStyle, store::{InboxSort, SortField}, App};
use std::{ffi::c_char, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_menu_button_new() -> Widget;
    fn gtk_menu_button_set_popup(button: Widget, menu: Widget);
    fn gtk_menu_new() -> Widget;
    fn gtk_menu_shell_append(menu: Widget, item: Widget);
    fn gtk_menu_shell_cancel(menu: Widget);
    fn gtk_check_menu_item_new_with_label(label: *const c_char) -> Widget;
    fn gtk_check_menu_item_set_draw_as_radio(item: Widget, radio: i32);
    fn gtk_check_menu_item_set_active(item: Widget, active: i32);
    fn gtk_widget_get_parent(widget: Widget) -> Widget;
    fn g_object_set_data_full(object: Widget, key: *const c_char, data: Widget, free: Option<unsafe extern "C" fn(Widget)>);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
}

#[derive(Clone, Copy)]
pub(super) struct Field { group: Widget, pub button: Widget, value: Widget, menu: Widget }
struct Visit { epoch: u64, key: String, revision: i64, seen: Option<String> }
#[derive(Clone, Copy, PartialEq, Eq)]
enum Target { Folder(Option<i64>), Sort(InboxSort, SortField), Quote(QuoteStyle) }
struct Choice { visit: Rc<Visit>, target: Target }
// Same relative order as the stock Sort by menu. Date is the base criterion.
pub(super) const ALTERNATIVES: [SortField; 6] = [SortField::Arrival, SortField::Subject, SortField::Sender, SortField::Starred, SortField::Unread, SortField::Attachment];
fn none() -> &'static str { StockLabel::NoFolderSelected.label(captions::catalogs()) }

impl Field {
    pub(super) unsafe fn new(actions: Widget, title: StockLabel) -> Self {
        let title = cstring(title.label(captions::catalogs()));
        let group = gtk_box_new(1, 4);
        let label = gtk_label_new(title.as_ptr());
        gtk_label_set_xalign(label, 0.);
        wrap_caption(label);
        gtk_box_pack_start(group, label, 0, 1, 0);
        let button = gtk_menu_button_new();
        let line = gtk_box_new(0, 4);
        let value = gtk_label_new(ptr::null());
        wrap_caption(value);
        gtk_label_set_xalign(value, 0.);
        gtk_box_pack_start(line, value, 1, 1, 0);
        let arrow = gtk_image_new_from_icon_name(c"pan-down-symbolic".as_ptr(), 1);
        accessible_role(arrow, c"redundant object");
        gtk_box_pack_end(line, arrow, 0, 0, 0);
        gtk_container_add(button, line);
        gtk_label_set_mnemonic_widget(label, button);
        accessible_name(button, &title);
        let menu = gtk_menu_new();
        gtk_menu_button_set_popup(button, menu);
        gtk_box_pack_start(group, button, 0, 1, 0);
        gtk_box_pack_start(actions, group, 0, 1, 0);
        gtk_widget_show_all(group);
        gtk_widget_set_no_show_all(group, 1);
        gtk_widget_set_visible(group, 0);
        Self { group, button, value, menu }
    }

    pub(super) unsafe fn connect(self, window: Widget) {
        connect(self.menu, c"show", show as *const (), window);
        connect(self.menu, c"map-event", mapped as *const (), window);
        connect(self.menu, c"selection-done", done as *const (), window);
    }
    fn startup_label(app: &App) -> &str {
        if app.startup_folder_unavailable() {
            StockLabel::FolderNotFound.label(captions::catalogs())
        } else {
            app.startup_folder_id().and_then(|id| app.folders.iter().find(|r| r.id == id))
                .map(|r| r.display_name(captions::folder_names())).unwrap_or_else(|| none())
        }
    }
    pub(super) unsafe fn bind(self, app: &App) {
        self.bind_value(Self::startup_label(app), app.startup_folder_available());
    }
    pub(super) unsafe fn bind_value(self, value: &str, visible: bool) {
        let value = cstring(value);
        gtk_label_set_text(self.value, value.as_ptr());
        accessible_description(self.button, &value);
        gtk_widget_set_tooltip_text(self.button, value.as_ptr());
        gtk_widget_set_visible(self.group, i32::from(visible));
    }
    pub(super) unsafe fn popup_mapped(self) -> bool { gtk_widget_get_mapped(self.menu) != 0 }
    pub(super) unsafe fn dismiss(self, w: &Window) {
        invalidate(w, self.menu);
        if self.popup_mapped() { gtk_menu_shell_cancel(self.menu); }
    }
}

fn quote_label(style: QuoteStyle) -> &'static str {
    match style { QuoteStyle::Prefix => StockLabel::QuotePrefix, QuoteStyle::Header => StockLabel::QuoteHeader }.label(captions::catalogs())
}

// Do not cache a style on the Window or a staged account. Each visit and
// actual Reply uses the current profile's preference, even across processes.
pub(super) unsafe fn connect_quote(w: &Window, data: Widget) {
    w.inbox_settings.quoting.connect(data);
    connect(super::service_ui::gtk_menu_button_get_popover(w.settings), c"map", quote_mapped as *const (), data);
}
unsafe extern "C" fn quote_mapped(_: Widget, data: Widget) {
    bind_quote(&*data.cast::<Window>());
}
unsafe fn bind_quote(w: &Window) {
    let result = {
        let Ok(app) = w.app.try_borrow_mut() else { return };
        app.store.is_some().then(|| PanePrefs::quote_key(&app).map(|key| w.prefs.effective_quote(&key)))
    };
    let (style, notice) = match result {
        None => (None, None),
        Some(Err(error)) => (None, Some(error)),
        Some(Ok((style, notice))) => (Some(style), notice),
    };
    w.inbox_settings.quoting.bind_value(style.map(quote_label).unwrap_or(""), style.is_some());
    if let Some(error) = notice { w.set_notice(&error); }
}

fn epoch(w: &Window, menu: Widget) -> &std::cell::Cell<u64> {
    if menu == w.inbox_settings.quoting.menu { &w.quote_visit }
    else if menu == w.inbox_settings.sort_by.menu { &w.sort_visit } else { &w.startup_visit }
}
fn invalidate(w: &Window, menu: Widget) -> u64 {
    let state = epoch(w, menu);
    let staging = (state.get() & !1).wrapping_add(2);
    state.set(staging);
    staging
}

// Odd tokens admit input only after all items have been appended. Rebinding,
// dismissal, or a reentrant new show revokes every old item.
unsafe extern "C" fn show(menu: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let staging = invalidate(w, menu);
    clear(menu);
    if epoch(w, menu).get() != staging || w.publishing.get() { return; }
    let (visit, current, rows, folder_label) = {
        let Ok(mut app) = w.app.try_borrow_mut() else { return };
        let sorting = menu == w.inbox_settings.sort_by.menu;
        let quoting = menu == w.inbox_settings.quoting.menu;
        let available = if quoting { app.store.is_some() } else if sorting { w.shown_alternatives.get().contains(&true) } else { app.startup_folder_available() };
        if !available { return; }
        let binding = if quoting {
            PanePrefs::quote_key(&app).and_then(|key| w.prefs.read_value(&key).map(|seen| (key, seen)))
        } else if sorting {
            PanePrefs::order_key(&app).map(|key| (key, None))
        } else {
            w.prefs.inspect_startup(&mut app)
        };
        let (key, seen) = match binding {
            Ok(binding) => binding,
            Err(error) => { drop(app); w.set_notice(&error); return; }
        };
        let (current, rows) = if quoting {
            let rows = [QuoteStyle::Prefix, QuoteStyle::Header].into_iter()
                .map(|style| (Target::Quote(style), cstring(quote_label(style)))).collect();
            (PanePrefs::parse_quote(seen.as_deref()).map(Target::Quote), rows)
        } else if sorting {
            let sort = app.inbox_sort();
            let rows = std::iter::once(SortField::Date).chain(ALTERNATIVES)
                .filter(|&field| app.sort_field_available(field))
                .map(|field| (Target::Sort(sort, field), cstring(field.label().label(captions::catalogs()))))
                .collect::<Vec<_>>();
            (Some(Target::Sort(sort, sort.field())), rows)
        } else {
            let names = captions::folder_names();
            let rows = std::iter::once((Target::Folder(None), cstring(none()))).chain(
                app.folders.iter().filter(|r| r.can_set_startup_folder())
                    .map(|r| (Target::Folder(Some(r.id)), cstring(r.display_name(names))))).collect();
            ((!app.startup_folder_unavailable()).then(|| Target::Folder(app.startup_folder_id())), rows)
        };
        let label = (!quoting && !sorting).then(|| Field::startup_label(&app).to_owned());
        (Rc::new(Visit { epoch: staging | 1, key, revision: app.startup_folder_revision(), seen }), current, rows, label)
    };
    if let Some(label) = folder_label { w.inbox_settings.startup.bind_value(&label, true); }
    for (target, name) in rows {
        if epoch(w, menu).get() != staging { return; }
        let item = gtk_check_menu_item_new_with_label(name.as_ptr());
        gtk_check_menu_item_set_draw_as_radio(item, 1);
        gtk_check_menu_item_set_active(item, i32::from(Some(target) == current));
        wrap_caption(gtk_bin_get_child(item));
        let choice = Box::new(Choice { visit: visit.clone(), target });
        g_object_set_data_full(item, c"mail-settings-choice".as_ptr(), Box::into_raw(choice).cast(), Some(free_choice));
        connect(item, c"activate", activate as *const (), data);
        gtk_widget_show_all(item);
        gtk_menu_shell_append(menu, item);
    }
    if epoch(w, menu).get() == staging { epoch(w, menu).set(visit.epoch); }
}

unsafe extern "C" fn free_choice(data: Widget) { drop(Box::from_raw(data.cast::<Choice>())); }
unsafe extern "C" fn mapped(menu: Widget, _: Widget, data: Widget) -> i32 {
    if epoch(&*data.cast::<Window>(), menu).get() & 1 == 0 { gtk_menu_shell_cancel(menu); }
    0
}
unsafe extern "C" fn done(menu: Widget, data: Widget) {
    // GtkMenuShell emits selection-done AFTER activation, including for AT.
    if gtk_widget_get_mapped(menu) == 0 { invalidate(&*data.cast::<Window>(), menu); clear(menu); }
}
unsafe extern "C" fn activate(item: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    let menu = gtk_widget_get_parent(item);
    let field = if menu == w.inbox_settings.quoting.menu { w.inbox_settings.quoting }
        else if menu == w.inbox_settings.sort_by.menu { w.inbox_settings.sort_by } else { w.inbox_settings.startup };
    // GtkMenuShell may unmap the popup *before* emitting activate. Check its still-mounted
    // anchor instead: the popup is a separate hierarchy and does not inherit anchor sensitivity.
    if menu != field.menu || w.publishing.get() || gtk_widget_get_mapped(field.button) == 0
        || gtk_widget_is_sensitive(field.button) == 0 || gtk_widget_is_sensitive(item) == 0
        || !window_accepts_any_input(w.root(), &[item, field.button]) { return; }
    let choice = g_object_get_data(item, c"mail-settings-choice".as_ptr()).cast::<Choice>();
    let Some(choice) = choice.as_ref() else { return };
    let (target, visit) = (choice.target, choice.visit.clone());
    if visit.epoch != epoch(w, menu).get() { return; }
    let id = match target {
        Target::Folder(id) => id,
        Target::Quote(style) => {
            let result = {
                let Ok(app) = w.app.try_borrow_mut() else { return };
                if app.store.is_none() || app.startup_folder_revision() != visit.revision {
                    Err(crate::store::SOURCE_CHANGED.to_owned())
                } else {
                    PanePrefs::quote_key(&app).and_then(|key| {
                        if key != visit.key { return Err(crate::store::SOURCE_CHANGED.to_owned()); }
                        w.prefs.save_quote(&key, visit.seen.as_deref(), style)
                    })
                }
            };
            bind_quote(w);
            if let Err(e) = result { w.set_notice(&e); }
            return;
        }
        Target::Sort(offered, chosen) => {
            let Ok(app) = w.app.try_borrow_mut() else { return };
            let current = app.inbox_sort() == offered && app.sort_field_available(chosen)
                && app.startup_folder_revision() == visit.revision;
            drop(app);
            if !current { return; }
            if let Err(e) = super::change_inbox_sort(w, offered.choose(chosen), Some(&visit.key)) { w.set_notice(&e); }
            return;
        }
    };
    let result = {
        let Ok(mut app) = w.app.try_borrow_mut() else { return };
        if !app.startup_folder_available() || app.startup_folder_revision() != visit.revision {
            Err(StockLabel::FolderNotFound.label(captions::catalogs()).to_owned())
        } else {
            let result = app.set_startup_folder_with(id, |key, token| {
                if key != visit.key { return Err(crate::store::SOURCE_CHANGED.into()); }
                w.prefs.save_startup_folder(key, visit.seen.as_deref(), token)
            });
            // A refused edit may have lost to a different window. Read its accepted value
            // for the label. This neither retries the write nor navigates to that folder.
            if result.is_err() { let _ = w.prefs.inspect_startup(&mut app); }
            result
        }
    };
    if let Err(error) = result { w.set_notice(&error); }
    // Only the setting changes; leave the folder, reader and scroll untouched.
    field.bind(&w.app.borrow());
}

#[cfg(test)]
impl Field {
    pub(super) unsafe fn choose_sort(self, fields: &[SortField], expected: SortField, next: SortField) {
        self.inspect_sort(fields, expected, Some(next));
    }
    pub(super) unsafe fn inspect_sort(self, fields: &[SortField], expected: SortField, next: Option<SortField>) {
        unsafe extern "C" {
            fn gtk_container_get_children(widget: Widget) -> *mut ListNode;
            fn gtk_menu_shell_activate_item(menu: Widget, item: Widget, unmap: i32);
            fn gtk_check_menu_item_get_active(item: Widget) -> i32;
        }
        gtk_toggle_button_set_active(self.button, 1);
        let children = gtk_container_get_children(self.menu);
        let mut item = children;
        let mut selected = ptr::null_mut();
        let mut offered = Vec::new();
        while !item.is_null() {
            let w = (*item).data;
            let Some(choice) = g_object_get_data(w, c"mail-settings-choice".as_ptr()).cast::<Choice>().as_ref() else { panic!("missing sort item") };
            let Target::Sort(_, field) = choice.target else { panic!("not a sort field") };
            offered.push(field);
            assert_eq!(gtk_check_menu_item_get_active(w) != 0, field == expected);
            if Some(field) == next { selected = w; }
            item = (*item).next;
        }
        g_list_free(children);
        assert_eq!(offered, fields);
        if next.is_some() {
            assert!(!selected.is_null());
            gtk_menu_shell_activate_item(self.menu, selected, 1);
        } else {
            gtk_menu_shell_cancel(self.menu);
        }
    }
}

#[cfg(test)]
#[path = "startup_folder_tests.rs"]
mod tests;

#[cfg(test)]
pub(super) use tests::choose_quote;
