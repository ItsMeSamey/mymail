//! Full unread/starred counts on the expanded native chooser's ATK choices only.
use super::{captions, gtk::*, Window};
use crate::{catalog::FolderCountLabels, folder_counts::number};
use std::{cell::{Cell, RefCell}, ffi::{c_char, CStr}, ptr, rc::Rc};

unsafe extern "C" {
    fn gtk_combo_box_get_popup_accessible(combo: Widget) -> Widget;
    fn atk_object_get_n_accessible_children(object: Widget) -> i32;
    fn atk_object_ref_accessible_child(object: Widget, index: i32) -> Widget;
    fn atk_object_get_parent(object: Widget) -> Widget;
    fn atk_object_get_index_in_parent(object: Widget) -> i32;
    fn atk_object_get_name(object: Widget) -> *const c_char;
    fn atk_object_get_role(object: Widget) -> i32;
    fn atk_role_for_name(name: *const c_char) -> i32;
    fn atk_object_get_description(object: Widget) -> *const c_char;
    fn atk_object_set_description(object: Widget, text: *const c_char);
    fn g_object_get_data(object: Widget, key: *const c_char) -> Widget;
    fn g_object_set_data(object: Widget, key: *const c_char, value: Widget);
    fn g_object_unref(object: Widget);
}

const OWNER: &CStr = c"mail-folder-count-description";
struct Child { ax: Widget, id: i64, counts: Cell<(Option<u64>, Option<u64>)> }
impl Drop for Child { fn drop(&mut self) { unsafe { g_object_unref(self.ax); } } }
impl Child {
    unsafe fn describe(&self, text: Option<&str>) {
        let me = ptr::from_ref(self).cast_mut().cast();
        let owner = g_object_get_data(self.ax, OWNER.as_ptr());
        let old = atk_object_get_description(self.ax);
        let old = if old.is_null() { c"" } else { CStr::from_ptr(old) };
        if let Some(text) = text {
            // Leave unrelated toolkit descriptions alone.
            if owner.is_null() && !old.to_bytes().is_empty() { return; }
            if owner != me { g_object_set_data(self.ax, OWNER.as_ptr(), me); }
            if old.to_bytes() != text.as_bytes() { atk_object_set_description(self.ax, cstring(text).as_ptr()); }
        } else if owner == me {
            g_object_set_data(self.ax, OWNER.as_ptr(), ptr::null_mut());
            atk_object_set_description(self.ax, c"".as_ptr());
        }
    }
}

#[derive(Default)]
pub(super) struct Counts {
    // Only while the popup is open: native object and stable folder ID, not a second folder model.
    rows: RefCell<Option<Rc<[Child]>>>,
    generation: Cell<u64>,
    idle: Cell<u32>,
    connected: Cell<bool>,
    rejected: Cell<bool>,
}

impl Counts {
    unsafe fn mismatch(&self, visit: u64) {
        if self.generation.get() == visit { self.rejected.set(true); self.retire(); }
    }
    pub(super) unsafe fn retire(&self) {
        self.generation.set(self.generation.get().wrapping_add(1));
        let idle = self.idle.replace(0);
        if idle != 0 { super::g_source_remove(idle); }
        let old = self.rows.borrow_mut().take();
        if let Some(rows) = old { for row in rows.iter() { row.describe(None); } }
    }
}

pub(super) unsafe fn connect_to(w: &Window, data: Widget) {
    w.folder_counts.connected.set(true);
    let combo = w.folders.chooser();
    connect(combo, c"notify::popup-shown", shown as *const (), data);
    connect(combo, c"destroy", destroy as *const (), data);
}
unsafe extern "C" fn shown(_: Widget, _: Widget, data: Widget) {
    let w = &*data.cast::<Window>();
    w.folder_counts.rejected.set(false); // a new native popup visibility transition
    sync(w, true);
}
unsafe extern "C" fn destroy(_: Widget, data: Widget) {
    let counts = &(&*data.cast::<Window>()).folder_counts;
    counts.connected.set(false);
    counts.retire();
}
unsafe extern "C" fn later(data: Widget) -> i32 {
    let w = &*data.cast::<Window>();
    w.folder_counts.idle.set(0);
    sync(w, false);
    0
}

pub(super) unsafe fn sync(w: &Window, retry: bool) {
    let combo = w.folders.chooser();
    let counts = &w.folder_counts;
    if !counts.connected.get() || counts.rejected.get() { return; }
    let mut open = 0i32;
    g_object_get(combo, c"popup-shown".as_ptr(), ptr::from_mut(&mut open), ptr::null::<c_char>());
    if open == 0 || w.publishing.get() || gtk_widget_get_mapped(combo) == 0 || gtk_widget_is_sensitive(combo) == 0 {
        counts.retire();
        return;
    }
    let generation = counts.generation.get().wrapping_add(1);
    counts.generation.set(generation);
    let prior = counts.rows.borrow().clone();
    let names = captions::folder_names();
    let specs = {
        let Ok(mut a) = w.app.try_borrow_mut() else { counts.retire(); return };
        // One lazy, revision-bound batch per publication, only for a real opening.
        a.prepare_folder_counts();
        a.folders.iter().map(|r| (r.id, prior.is_none().then(|| cstring(r.display_name(names))),
            r.unread_count, r.starred_count)).collect::<Vec<_>>()
    }; // No per-child SQLite call or App borrow during native notifications.
    let popup = gtk_combo_box_get_popup_accessible(combo);
    let n = if popup.is_null() { -1 } else { atk_object_get_n_accessible_children(popup) };
    if counts.generation.get() != generation { return; }
    if prior.as_ref().is_some_and(|rows| rows.len() != specs.len()) { counts.mismatch(generation); return; }
    if n < 0 || n as usize != specs.len() {
        if prior.is_some() { counts.mismatch(generation); return; }
        counts.retire();
        // A theme may finish constructing the popup after popup-shown. Try once
        // after native publication, never poll and never use a partial ordinal map.
        if retry && counts.generation.get() == generation.wrapping_add(1) && counts.idle.get() == 0 {
            counts.idle.set(super::g_idle_add_full(0, later, ptr::from_ref(w).cast_mut().cast(), None));
        }
        return;
    }
    if atk_object_get_role(popup) != atk_role_for_name(c"menu".as_ptr()) { counts.mismatch(generation); return; }
    let item_role = atk_role_for_name(c"menu item".as_ptr());
    let mut new = Vec::new();
    for (i, (id, name, ..)) in specs.iter().enumerate() {
        let ax = atk_object_ref_accessible_child(popup, i as i32);
        if ax.is_null() { counts.mismatch(generation); return; }
        let child = Child { ax, id: *id, counts: Cell::default() };
        let valid = atk_object_get_role(ax) == item_role && atk_object_get_parent(ax) == popup
            && atk_object_get_index_in_parent(ax) == i as i32 && match &prior {
                // Same-source count-only publications preserve the mapped GTK objects.
                Some(rows) => rows.get(i).is_some_and(|r| r.id == *id && r.ax == ax),
                None => {
                    let actual = atk_object_get_name(ax);
                    !actual.is_null() && name.as_deref() == Some(CStr::from_ptr(actual))
                }
            };
        if !valid { counts.mismatch(generation); return; }
        if prior.is_none() { new.push(child); }
    }
    if counts.generation.get() != generation { return; }
    let rows = prior.unwrap_or_else(|| {
        let rows = Rc::<[Child]>::from(new);
        counts.rows.replace(Some(rows.clone()));
        rows
    });
    let labels = FolderCountLabels::from_ids(captions::catalogs());
    for (row, (_, _, unread, starred)) in rows.iter().zip(specs) {
        if counts.generation.get() != generation { return; }
        if row.counts.replace((unread, starred)) != (unread, starred) {
            row.describe(labels.description(unread, starred, number).as_deref());
        }
    }
}
