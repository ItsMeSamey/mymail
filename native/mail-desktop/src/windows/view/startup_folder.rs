//! Account-scoped native submenu. Only the mounted folder publication can supply a target.
use super::*;
use std::{fs::File, sync::{Arc, Weak}};

const BY_POSITION: u32 = 0x400;
const CHOICE: usize = 0x5000; // None + up to 2048 folders + optional disabled notice; no WM_COMMAND dispatch
#[repr(C)]
#[derive(Default)]
struct MenuInfo { size: u32, mask: u32, style: u32, max_height: u32, brush: isize, help: u32, data: usize }
#[link(name="user32")]
unsafe extern "system" {
    fn EndMenu() -> i32;
    fn SetMenuInfo(menu: isize, info: *const MenuInfo) -> i32;
    fn GetSubMenu(menu: isize, position: i32) -> isize;
}

struct Offer {
    source: Weak<File>,
    key: String,
    revision: i64,
    prior: Option<i64>,
    seen: Option<String>,
    unavailable: bool,
    ids: Vec<i64>,
}

pub(super) struct Menu {
    pub(super) handle: isize, // attached to the native Settings parent; owned by the window
    populated: bool,
    offer: Option<Offer>,
}

pub(super) unsafe fn notify_by_position(menu: isize) -> Result<(),String> {
    let info = MenuInfo { size: std::mem::size_of::<MenuInfo>() as u32, mask: 0x10, style: 0x0800_0000, ..Default::default() };
    if SetMenuInfo(menu,&info) != 0 { Ok(()) } else { Err(last_error("Bind Mail menu notifications")) }
}

unsafe fn blank(labels: &Catalogs) -> Result<isize, String> {
    let menu = CreatePopupMenu();
    if menu == 0 { return Err(last_error("Create folder preference menu")); }
    if let Err(error) = notify_by_position(menu) {
        DestroyMenu(menu);
        return Err(error);
    }
    // A real disabled row keeps the lazy native submenu discoverable even
    // before WM_INITMENUPOPUP. It cannot dispatch until a full offer is bound.
    if AppendMenuW(menu, DISABLED, CHOICE, wide(&super::super::locale::menu_caption(labels.no_folder, 'n')).as_ptr()) == 0 {
        let error = last_error("Create empty folder preference row");
        DestroyMenu(menu);
        return Err(error);
    }
    Ok(menu)
}

impl Menu {
    pub(super) unsafe fn attach(parent: isize, labels: &Catalogs) -> Result<Self, String> {
        let handle = blank(labels)?;
        if AppendMenuW(parent, POPUP | DISABLED, handle as usize, wide(&super::super::locale::menu_caption(labels.auto_folder, 'u')).as_ptr()) == 0 {
            let error = last_error("Attach folder preference menu");
            DestroyMenu(handle);
            return Err(error);
        }
        Ok(Self { handle, populated: false, offer: None })
    }

    unsafe fn position(&self, parent: isize) -> Option<u32> {
        (0..GetMenuItemCount(parent)).find(|&i| GetSubMenu(parent, i) == self.handle).map(|i| i as u32)
    }

    pub(super) unsafe fn enable(&self, parent: isize, active: bool) {
        if let Some(pos) = self.position(parent) {
            EnableMenuItem(parent, pos, BY_POSITION | if active { 0 } else { DISABLED });
        }
    }

    pub(super) unsafe fn relabel(&mut self, parent: isize, labels: &Catalogs) {
        self.offer = None;
        if let Some(pos) = self.position(parent) {
            let mut text = wide(&super::super::locale::menu_caption(labels.auto_folder, 'u'));
            let spec = MenuItem { size: std::mem::size_of::<MenuItem>() as u32, mask: 0x40, text: text.as_mut_ptr(), ..Default::default() };
            SetMenuItemInfoW(parent, pos, 1, &spec);
        }
    }

    // Before Settings opens, retire an earlier actionable handle. Do not allocate
    // folder rows for someone who is just opening Settings to change another option.
    pub(super) unsafe fn prepare(&mut self, parent: isize, labels: &Catalogs, active: bool) -> Result<(),String> {
        self.offer = None;
        if self.populated {
            let pos = self.position(parent).ok_or("The folder preference menu changed.")?;
            let next = blank(labels)?;
            let title = wide(&super::super::locale::menu_caption(labels.auto_folder, 'u'));
            if ModifyMenuW(parent, pos, BY_POSITION | POPUP | if active { 0 } else { DISABLED }, next as usize, title.as_ptr()) == 0 {
                let error = last_error("Replace folder preference menu");
                DestroyMenu(next);
                self.enable(parent, false);
                return Err(error);
            }
            // ModifyMenuW destroys the replaced popup, never the newly attached one.
            self.handle = next;
            self.populated = false;
        } else { self.enable(parent, active); }
        Ok(())
    }

    pub(super) unsafe fn present(&mut self, app: &mut App, labels: &Catalogs) -> Result<(),String> {
        if self.populated || !app.startup_folder_available() { return Ok(()); }
        let (key, seen) = app.inspect_startup_folder(prefs::startup_folder)?;
        let Some(file) = app.source_file.as_ref() else { return Ok(()); };
        self.populated = true; // partial native fills never receive an actionable offer
        let prior = app.startup_folder_id();
        let mut ids = Vec::new();
        let unavailable = app.startup_folder_unavailable();
        let mut selected = (prior.is_none() && !unavailable).then_some(0);
        if ModifyMenuW(self.handle, 0, BY_POSITION, CHOICE, wide(&super::super::locale::menu_caption(labels.no_folder, 'n')).as_ptr()) == 0 {
            return Err(last_error("Populate folder preference menu"));
        }
        for row in app.folders.iter().take(2048).filter(|r| r.can_set_startup_folder()) {
            let pos = ids.len() + 1;
            // Real folder names are data, not mnemonics or tab-delimited menu shortcuts.
            let name = row.display_name(&labels.folder_names).replace('&', "&&").replace(['\t', '\r', '\n'], " ");
            if AppendMenuW(self.handle, 0, CHOICE + pos, wide(&name).as_ptr()) == 0 {
                return Err(last_error("Populate folder preference menu"));
            }
            ids.push(row.id);
            if prior == Some(row.id) { selected = Some(pos); }
        }
        if let Some(pos) = selected {
            if CheckMenuRadioItem(self.handle, 0, ids.len() as u32, pos as u32, BY_POSITION) == 0 {
                return Err(last_error("Check folder preference menu"));
            }
        } else {
            // The saved target is not Automatic or one of the offered folders.
            // Its notice is outside the actionable position range; None remains a reset.
            let text = wide(&labels.missing_folder.replace('&', "&&"));
            if AppendMenuW(self.handle, DISABLED, CHOICE + ids.len() + 1, text.as_ptr()) == 0 {
                return Err(last_error("Show unavailable folder preference"));
            }
        }
        self.offer = Some(Offer { source: Arc::downgrade(file), key, revision: app.startup_folder_revision(), seen, prior, unavailable, ids });
        Ok(())
    }

    pub(super) unsafe fn dismiss_failure(&mut self, parent: isize) {
        // Do not display (or accept a positional command from) a partial native
        // list if appending/checking its children failed. Next Settings visit retries.
        self.offer = None;
        self.enable(parent, false);
        EndMenu();
    }

    pub(super) unsafe fn choose(&mut self, app: &mut App, parent: isize, menu: isize, position: usize,
        save: impl FnOnce(&str, Option<&str>)->Result<(),String>) -> Result<(),String> {
        if self.handle != menu || self.offer.as_ref().is_none_or(|offer| position > offer.ids.len()) { return Ok(()); }
        let Some(slot) = self.position(parent) else { return Ok(()) };
        if GetMenuState(parent, slot, BY_POSITION) & DISABLED != 0
            || GetMenuState(menu, position as u32, BY_POSITION) & (DISABLED | POPUP | 0x800) != 0
            || GetMenuItemID(menu, position as i32) != (CHOICE + position) as u32 { return Ok(()); }
        let Some(offer) = self.offer.take() else { return Ok(()); };
        if !app.startup_folder_available() || !app.source_file.as_ref().is_some_and(|f| Weak::ptr_eq(&offer.source, &Arc::downgrade(f)))
            || app.startup_folder_revision() != offer.revision || app.startup_folder_id() != offer.prior
            || app.startup_folder_unavailable() != offer.unavailable { return Ok(()); }
        let id = match position.checked_sub(1) {
            None => None,
            Some(i) => match offer.ids.get(i).copied().filter(|&id| app.can_set_startup_folder(id)) {
                Some(id) => Some(id), None => return Ok(()),
            },
        };
        app.set_startup_folder_with(id, |key, token| {
            if key != offer.key { return Err("The folder preference account changed.".into()); }
            // Registry reads/writes are separate, as for QuoteStyle. Refuse an observed
            // intervening edit, even when both raw values resolve to "Folder not found".
            if prefs::startup_folder(key)? != offer.seen {
                return Err("The startup folder changed. Reopen the setting and try again.".into());
            }
            save(key, token)
        })
    }
}
