use super::{
    api::*, body, feed as feed_input, fonts::MessageFont, locale::Catalogs, prefs, rail,
    reader::ReaderControl, rows, service, source, splitters, theme::Theme,
};
use crate::App;
use smallthingz_native_ui::mail::adaptive_layout::{
    Divider, Layout, PaneState, Platform, Rect as Area, SinglePane, Viewport,
};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::ptr;

pub(super) const RAIL: u16 = 100;
const FOLDERS: u16 = 101;
pub(super) const FEED: u16 = 102;
const READER: u16 = 103;
const BACK: u16 = 104;
const STATUS: u16 = 105;
const SUBJECT: u16 = 106;
const SENDER: u16 = 107;
const NOTICE: u16 = 108;
const SERVICE: u16 = 110;
const SERVICE_STATUS: u16 = 111;
const RETRY: u16 = 112;
const CHOOSE: u16 = 114;
const REFRESH: u16 = 115;
const OLDER: u16 = 116;
const NEWER: u16 = 117;
const CB_ADDSTRING: u32 = 0x143;
const CB_GETCURSEL: u32 = 0x147;
const CB_SETCURSEL: u32 = 0x14e;
const POPUP: u32 = 0x10;
const DISABLED: u32 = 3;
const WM_INITMENUPOPUP: u32 = 0x117;

pub(super) struct View {
    root: Hwnd,
    rows: std::rc::Rc<std::cell::RefCell<rows::Rows>>,
    bodies: body::Bodies,
    loading: bool,
    rail: rail::Rail,
    folders: Hwnd,
    feed: Hwnd,
    reader: ReaderControl,
    back_btn: Hwnd,
    subject: Hwnd,
    sender: Hwnd,
    notice: Hwnd,
    show_notice: bool,
    notice_text: Option<String>,
    show_sender: bool,
    status: Hwnd,
    menu: isize,
    mail: isize,
    font: MessageFont,
    labels: Catalogs,
    actions: source::Actions,
    open_picker: bool,
    handles: splitters::Splitters,
    pane: PaneState,
    single: SinglePane,
    split: bool,
    changed_by_drag: bool,
    scale_text: f32,
    rtl: bool,
    theme: Theme,
    error: Option<String>,
    app: App,
}
unsafe fn control(
    root: Hwnd,
    class: &str,
    name: &str,
    id: u16,
    style: u32,
) -> Result<Hwnd, String> {
    let hwnd = CreateWindowExW(
        0,
        wide(class).as_ptr(),
        wide(name).as_ptr(),
        style | WS_CHILD,
        0,
        0,
        1,
        1,
        root,
        id as isize,
        GetModuleHandleW(ptr::null()),
        ptr::null_mut(),
    );
    if hwnd == 0 {
        return Err(last_error("Create Mail control"));
    }
    SendMessageW(
        hwnd,
        WM_SETFONT,
        GetStockObject(DEFAULT_GUI_FONT) as usize,
        0,
    );
    Ok(hwnd)
}
unsafe fn sub_menu(bar: isize, title: &str, items: &[(u16, &str)]) -> Result<isize, String> {
    let menu = CreatePopupMenu();
    if menu == 0 {
        return Err(last_error("Create menu"));
    }
    for &(id, text) in items {
        let ok = if id == 0 {
            AppendMenuW(menu, 0x800, 0, ptr::null())
        } else {
            AppendMenuW(menu, 0, id as usize, wide(text).as_ptr())
        };
        if ok == 0 {
            DestroyMenu(menu);
            return Err(last_error("Populate menu"));
        }
    }
    if AppendMenuW(bar, POPUP, menu as usize, wide(title).as_ptr()) == 0 {
        DestroyMenu(menu);
        return Err(last_error("Attach submenu"));
    }
    Ok(menu)
}
unsafe fn menus(root: Hwnd) -> Result<(isize, isize), String> {
    let bar = CreateMenu();
    if bar == 0 {
        return Err(last_error("Create menu bar"));
    }
    let result = (|| {
        let mail = sub_menu(
            bar,
            "&Mail",
            &[
                (CHOOSE, "&Open mailbox folder…"),
                (REFRESH, "&Refresh mailbox"),
                (0, ""),
                (NEWER, "&Newer messages"),
                (OLDER, "&Older messages"),
            ],
        )?;
        let settings = sub_menu(
            bar,
            "&Settings",
            &[
                (SERVICE, "Run Mail in &background"),
                (SERVICE_STATUS, "Not running"),
                (RETRY, "&Retry background sync"),
            ],
        )?;
        if SetMenu(root, bar) == 0 {
            return Err(last_error("Attach menu bar"));
        }
        Ok((mail, settings))
    })();
    if result.is_err() {
        DestroyMenu(bar);
    }
    result
}
impl View {
    pub(super) unsafe fn new(
        root: Hwnd,
        app: App,
        theme: Theme,
        rows: std::rc::Rc<std::cell::RefCell<rows::Rows>>,
    ) -> Result<Self, String> {
        let labels = Catalogs::current();
        let rail = rail::Rail::new(root, RAIL, labels.pane(PaneLabel::Folders))?;
        let folders = control(
            root,
            "COMBOBOX",
            labels.pane(PaneLabel::Folders),
            FOLDERS,
            WS_TABSTOP | WS_VSCROLL | 3,
        )?;
        let feed = control(
            root,
            "LISTBOX",
            labels.pane(PaneLabel::Messages),
            FEED,
            WS_TABSTOP | WS_VSCROLL | LBS_NOTIFY | LBS_NOINTEGRALHEIGHT | rows::STYLE,
        )?;
        feed_input::attach(feed)?;
        let reader = ReaderControl::new(root, READER)?;
        let back_btn = control(
            root,
            "BUTTON",
            labels.pane(PaneLabel::BackToList),
            BACK,
            WS_TABSTOP,
        )?;
        let status = control(root, "STATIC", "", STATUS, 0x80)?;
        let subject = control(root, "STATIC", "", SUBJECT, 0x80 | 0x4000 | 0x200)?;
        let sender = control(root, "STATIC", "", SENDER, 0x80 | 0x4000 | 0x200)?;
        let notice = control(root, "STATIC", "", NOTICE, 0x80)?;
        let (mail, menu) = menus(root)?;
        let handles = splitters::Splitters::new(
            root,
            labels.pane(PaneLabel::ResizeFolders),
            labels.pane(PaneLabel::ResizeMessages),
        )?;
        let mut pane = PaneState::default();
        prefs::load(&mut pane);
        theme.apply_title_bar(root);
        let mut v = Self {
            root,
            rows,
            bodies: body::Bodies::new(root, app.profile.clone()),
            loading: false,
            app,
            rail,
            folders,
            feed,
            reader,
            back_btn,
            subject,
            sender,
            notice,
            show_notice: false,
            notice_text: None,
            show_sender: false,
            status,
            mail,
            menu,
            handles,
            pane,
            labels,
            font: MessageFont::default(),
            actions: source::Actions::new(root),
            open_picker: false,
            single: SinglePane::Feed,
            split: false,
            changed_by_drag: false,
            scale_text: prefs::text_scale(),
            rtl: prefs::rtl(),
            theme,
            error: None,
        };
        v.refresh_font();
        v.refresh_folders()?;
        v.refresh_feed()?;
        Ok(v)
    }
    unsafe fn refresh_font(&mut self) {
        let dpi = GetDpiForWindow(self.root).max(96);
        let mut targets = [
            self.folders,
            self.feed,
            self.back_btn,
            self.subject,
            self.sender,
            self.notice,
            self.status,
            0,
        ];
        let count = if let Some(edit) = self.reader.fallback_font_target() {
            targets[7] = edit;
            8
        } else {
            7
        };
        self.font.refresh(dpi, &targets[..count]);
        self.rows.borrow_mut().font_changed(self.feed);
        self.reader
            .set_presentation(&self.theme, dpi, self.scale_text);
    }
    unsafe fn refresh_folders(&mut self) -> Result<(), String> {
        self.rail
            .set_folders(&self.app.folders, self.app.folder_id)?;
        SendMessageW(self.folders, 0x14b, 0, 0);
        for (i, (id, name)) in self.app.folders.iter().enumerate() {
            if SendMessageW(self.folders, CB_ADDSTRING, 0, wide(name).as_ptr() as isize) < 0 {
                return Err("Unable to show folders".into());
            }
            if Some(*id) == self.app.folder_id {
                SendMessageW(self.folders, CB_SETCURSEL, i, 0);
            }
        }
        Ok(())
    }
    unsafe fn refresh_feed(&mut self) -> Result<(), String> {
        self.rows
            .borrow_mut()
            .populate(self.feed, &self.app.messages, self.app.message_id)?;
        self.refresh_reader();
        Ok(())
    }
    unsafe fn refresh_reader(&mut self) {
        let dpi = GetDpiForWindow(self.root).max(96);
        let row = self
            .app
            .message_id
            .and_then(|id| self.app.messages.iter().find(|r| r.0 == id));
        SetWindowTextW(
            self.subject,
            wide(row.map_or("", |r| r.1.as_str())).as_ptr(),
        );
        let sender = row.map_or("", |r| r.2.address.as_str());
        SetWindowTextW(self.sender, wide(sender).as_ptr());
        self.show_sender = !sender.is_empty();
        if self.app.message_id.is_none() {
            let empty = if self.app.status.is_empty() || !self.app.messages.is_empty() {
                self.labels.pane(PaneLabel::SelectMessage)
            } else {
                ""
            };
            self.reader.set_placeholder(empty, &self.theme, dpi);
        } else if !self.app.status.is_empty() {
            self.reader
                .set_placeholder(&self.app.status, &self.theme, dpi);
        } else if self.loading && self.app.reader.text.is_empty() {
            self.reader.set_placeholder("", &self.theme, dpi);
        } else if self.app.reader.text.is_empty() {
            self.reader
                .set_placeholder("No message body", &self.theme, dpi);
        } else {
            self.reader.set_document(&self.app.reader, &self.theme, dpi);
        }
        let page_notice = self.app.message_id.is_none()
            && !self.app.messages.is_empty()
            && !self.app.status.is_empty();
        let note = self
            .notice_text
            .as_deref()
            .or_else(|| page_notice.then_some(self.app.status.as_str()));
        self.show_notice = note.is_some();
        SetWindowTextW(self.notice, wide(note.unwrap_or("")).as_ptr());
        SetWindowTextW(self.status, wide(&self.app.status).as_ptr());
    }
    unsafe fn viewport(&self) -> Viewport {
        let mut r = Rect::default();
        GetClientRect(self.root, &mut r);
        Viewport {
            width: r.right,
            height: r.bottom,
            scale: GetDpiForWindow(self.root).max(96) as f32 / 96.,
            font_scale: self.scale_text,
            rtl: self.rtl,
            platform: Platform::Desktop,
        }
    }
    pub(super) unsafe fn layout(&mut self) {
        let mut viewport = self.viewport();
        if viewport.width <= 0 || viewport.height <= 0 {
            return;
        }
        let notice_h = if self.show_notice {
            ((54. * viewport.scale * self.scale_text).ceil() as i32).min(viewport.height / 3)
        } else {
            0
        };
        viewport.height -= notice_h;
        place(
            self.notice,
            Area {
                x: 0,
                y: viewport.height,
                width: viewport.width,
                height: notice_h,
            },
            false,
        );
        let Layout {
            folders,
            folder_divider,
            feed,
            feed_divider,
            reader,
            split,
            ..
        } = self.pane.layout(viewport, self.single);
        let previous_focus = GetFocus();
        let was_split = self.split;
        self.split = split;
        if was_split && !split {
            self.pane.end_drag();
            if self.changed_by_drag {
                prefs::save(&self.pane);
                self.changed_by_drag = false;
            }
        }
        let zero = Area::default();
        let bar =
            (((32. * self.scale_text * viewport.scale).ceil() as i32).max(28)).min(viewport.height);
        let top = Area {
            x: 0,
            y: 0,
            width: viewport.width,
            height: bar,
        };
        let page = Area {
            x: 0,
            y: bar,
            width: viewport.width,
            height: viewport.height - bar,
        };
        let in_feed = self.single == SinglePane::Feed;
        self.rail.place(if split { folders } else { zero });
        self.handles.place(
            if split { folder_divider } else { zero },
            if split { feed_divider } else { zero },
        );
        place(
            self.folders,
            if !split && in_feed { top } else { zero },
            true,
        );
        place(
            self.back_btn,
            if !split && !in_feed { top } else { zero },
            false,
        );
        let feed = if split {
            feed
        } else if in_feed {
            page
        } else {
            zero
        };
        let reader = if split {
            reader
        } else if !in_feed {
            page
        } else {
            zero
        };
        let show_status = self.app.messages.is_empty()
            && !self.app.status.is_empty()
            && self.app.message_id.is_none();
        place(self.feed, if show_status { zero } else { feed }, false);
        place(self.status, if show_status { feed } else { zero }, false);
        let heading = if self.app.message_id.is_some() {
            bar.min(reader.height)
        } else {
            0
        };
        place(
            self.subject,
            Area {
                height: heading,
                ..reader
            },
            false,
        );
        let subtitle = if self.show_sender {
            bar.min(reader.height - heading)
        } else {
            0
        };
        place(
            self.sender,
            Area {
                y: reader.y + heading,
                height: subtitle,
                ..reader
            },
            false,
        );
        place(
            self.reader.hwnd(),
            Area {
                y: reader.y + heading + subtitle,
                height: reader.height - heading - subtitle,
                ..reader
            },
            false,
        );
        if was_split != split && previous_focus != 0 {
            let hidden = if split {
                previous_focus == self.back_btn || previous_focus == self.folders
            } else {
                previous_focus == self.rail.hwnd()
                    || self.handles.contains(previous_focus)
                    || (!in_feed && previous_focus == self.feed)
                    || (in_feed && previous_focus == self.reader.hwnd())
            };
            if hidden {
                self.focus();
            }
        }
    }
    pub(super) unsafe fn focus(&self) {
        let h = if self.single == SinglePane::Reader {
            self.reader.hwnd()
        } else if !self.app.messages.is_empty() {
            self.feed
        } else if self.split {
            self.rail.hwnd()
        } else {
            self.folders
        };
        SetFocus(h);
    }
    pub(super) unsafe fn back(&mut self) -> bool {
        if self.split
            || self.single != SinglePane::Reader
            || SendMessageW(self.folders, 0x157, 0, 0) != 0
        {
            return false;
        }
        self.single = SinglePane::Feed;
        self.layout();
        self.focus();
        true
    }
    unsafe fn select_folder(&mut self, index: usize) {
        let Some(&(id, _)) = self.app.folders.get(index) else {
            return;
        };
        self.bodies.cancel();
        self.loading = false;
        self.app.select_folder(id);
        self.single = SinglePane::Feed;
        SendMessageW(self.rail.hwnd(), LB_SETCURSEL, index, 0);
        SendMessageW(self.folders, CB_SETCURSEL, index, 0);
        if let Err(e) = self.refresh_feed() {
            self.app.status = e;
            self.refresh_reader();
        }
        self.layout();
    }
    unsafe fn select_message(&mut self) {
        let index = SendMessageW(self.feed, LB_GETCURSEL, 0, 0);
        let Some(id) = self.app.messages.get(index as usize).map(|r| r.0) else {
            return;
        };
        if self.app.message_id != Some(id) || !self.app.status.is_empty() {
            self.request_reader(id);
        }
        self.single = SinglePane::Reader;
        self.layout();
        if !self.split {
            self.focus();
        }
    }
    unsafe fn request_reader(&mut self, id: i64) {
        if let Some(request) = self.app.begin_reader(id) {
            self.loading = true;
            if let Err(error) = self.bodies.request(request) {
                self.app.finish_reader(crate::reader_load::ReadResult {
                    request,
                    scene: Err(error),
                });
                self.loading = false;
            }
            self.refresh_reader();
        }
    }
    unsafe fn menu_status(&self) {
        let state = service::state(&self.app.profile);
        let enabled = state.as_ref().is_ok_and(|s| s.enabled);
        EnableMenuItem(
            self.menu,
            SERVICE as u32,
            if state.is_ok() { 0 } else { DISABLED },
        );
        CheckMenuItem(self.menu, SERVICE as u32, if enabled { 8 } else { 0 });
        let (label, action, allow) = match state {
            Ok(s) if s.failed => (
                "Last background sync failed",
                "&Retry background sync",
                s.enabled,
            ),
            Ok(s) if s.more => (
                "More mail available",
                "&Continue background sync",
                s.enabled,
            ),
            Ok(s) if s.running => ("Running", "Sync in &background", s.enabled),
            Ok(s) => ("Not running", "&Start background sync", s.enabled),
            Err(_) => (
                "Background setting unavailable",
                "&Retry background sync",
                false,
            ),
        };
        ModifyMenuW(
            self.menu,
            SERVICE_STATUS as u32,
            DISABLED,
            SERVICE_STATUS as usize,
            wide(label).as_ptr(),
        );
        ModifyMenuW(
            self.menu,
            RETRY as u32,
            if allow { 0 } else { DISABLED },
            RETRY as usize,
            wide(action).as_ptr(),
        );
    }
    unsafe fn mail_status(&self) {
        let busy = self.actions.busy();
        for (id, enabled) in [
            (CHOOSE, !busy),
            (REFRESH, !busy),
            (NEWER, self.app.has_newer()),
            (OLDER, self.app.has_older()),
        ] {
            EnableMenuItem(self.mail, id as u32, if enabled { 0 } else { DISABLED });
        }
    }
    pub(super) fn take_picker(&mut self) -> bool {
        std::mem::take(&mut self.open_picker)
    }
    pub(super) fn picked(&mut self, choice: Result<Option<std::path::PathBuf>, String>) {
        let result = choice.and_then(|path| match path {
            Some(path) => self.actions.choose(&self.app.profile, path),
            None => Ok(false),
        });
        if let Err(e) = result {
            self.error = Some(e)
        }
    }
    unsafe fn complete(&mut self, token: usize) {
        if let Some(result) = self.actions.finish(token) {
            match result {
                Ok(note) => {
                    self.notice_text = note;
                    self.bodies.cancel();
                    self.loading = false;
                    self.app.reload();
                    if let Some(id) = self.app.message_id {
                        self.request_reader(id);
                    }
                    if self.app.message_id.is_none() {
                        self.single = SinglePane::Feed;
                    }
                    if let Err(e) = self.refresh_folders().and_then(|_| self.refresh_feed()) {
                        self.error = Some(e);
                    }
                    self.layout();
                }
                Err(e) => self.error = Some(e),
            }
        }
    }
    pub(super) fn retire(&self) {
        self.bodies.retire();
        self.actions.retire()
    }
    pub(super) fn take_error(&mut self) -> Option<String> {
        self.error.take()
    }
    unsafe fn accept_body(&mut self, cookie: usize) {
        if let Some(scene) = self.bodies.take(cookie) {
            if self.app.finish_reader(scene) {
                self.loading = false;
                self.refresh_reader();
                self.layout();
            }
        }
    }
    pub(super) unsafe fn message(
        &mut self,
        m: u32,
        w: usize,
        l: isize,
        palette: Theme,
    ) -> Option<isize> {
        // Recover a retained worker result if the native message queue was full.
        if matches!(m, 0x7 | WM_SIZE | WM_COMMAND | WM_INITMENUPOPUP | 0xf) {
            if let Some(cookie) = self.bodies.missed_wake() {
                self.accept_body(cookie);
            }
        }
        if Theme::is_change_message(m) {
            self.theme = palette;
            self.theme.apply_title_bar(self.root);
            self.scale_text = prefs::text_scale();
            self.rtl = prefs::rtl();
            self.refresh_font();
            self.layout();
            for child in [
                self.root,
                self.rail.hwnd(),
                self.feed,
                self.reader.hwnd(),
                self.folders,
                self.subject,
                self.sender,
                self.notice,
                self.status,
            ] {
                InvalidateRect(child, ptr::null(), 1);
            }
            return None;
        }
        match m {
            WM_SIZE => self.layout(),
            WM_DPICHANGED => {
                if let Some(r) = (l as *const Rect).as_ref() {
                    SetWindowPos(
                        self.root,
                        0,
                        r.left,
                        r.top,
                        r.right - r.left,
                        r.bottom - r.top,
                        SWP_NOZORDER | SWP_NOACTIVATE,
                    );
                    self.refresh_font();
                    self.layout();
                }
            }
            feed_input::ACTIVATE
                if l == self.feed && SendMessageW(self.feed, LB_GETCURSEL, 0, 0) == w as isize =>
            {
                self.select_message()
            }
            body::READY => self.accept_body(w),
            source::COMPLETED => self.complete(w),
            WM_INITMENUPOPUP if w as isize == self.menu => self.menu_status(),
            WM_INITMENUPOPUP if w as isize == self.mail => {
                if let Some(token) = self.actions.ready_token() {
                    self.complete(token);
                }
                self.mail_status();
            }
            WM_COMMAND => match ((w & 0xffff) as u16, (w >> 16) as u16, l) {
                (RAIL, LBN_SELCHANGE, h) if h == self.rail.hwnd() => {
                    if let Some(idx) = self.rail.selected() {
                        self.select_folder(idx);
                    }
                }
                (FOLDERS, 9, h) if h == self.folders => {
                    self.select_folder(SendMessageW(h, CB_GETCURSEL, 0, 0) as usize)
                }
                (FEED, LBN_SELCHANGE, h) if h == self.feed && self.split => self.select_message(),
                (BACK, 0, h) if h == self.back_btn => {
                    self.back();
                }
                (CHOOSE, 0, 0) if !self.actions.busy() => self.open_picker = true,
                (REFRESH, 0, 0) if !self.actions.busy() => {
                    if let Err(e) = self.actions.refresh(&self.app.profile) {
                        self.error = Some(e);
                    }
                }
                (NEWER | OLDER, 0, 0) => {
                    let older = w as u16 == OLDER;
                    if (older && self.app.has_older()) || (!older && self.app.has_newer()) {
                        self.bodies.cancel();
                        self.loading = false;
                        self.app.turn_page(older);
                        self.single = SinglePane::Feed;
                        if let Err(e) = self.refresh_feed() {
                            self.error = Some(e);
                        }
                        self.layout();
                        self.focus();
                    }
                }
                (RETRY, 0, 0) => {
                    if let Err(e) = service::wake(&self.app.profile) {
                        self.error = Some(e);
                    }
                }
                (SERVICE, 0, 0) => {
                    if let Err(e) = service::state(&self.app.profile)
                        .and_then(|state| service::set_enabled(&self.app.profile, !state.enabled))
                    {
                        self.error = Some(e);
                    }
                    self.menu_status();
                }
                _ => return None,
            },
            splitters::BEGIN_DRAG
            | splitters::DRAG_TO
            | splitters::END_DRAG
            | splitters::NUDGE
            | splitters::SET_TO
                if self.split && w < 2 =>
            {
                let vp = self.viewport();
                let d = if w == 0 {
                    Divider::Folders
                } else {
                    Divider::Feed
                };
                let before = self.pane.remembered_widths();
                match m {
                    splitters::BEGIN_DRAG => {
                        self.changed_by_drag = false;
                        self.pane.begin_drag(d, l as i32);
                    }
                    splitters::DRAG_TO => {
                        self.pane.drag_to(vp, l as i32);
                        self.changed_by_drag |= before != self.pane.remembered_widths();
                    }
                    splitters::END_DRAG => {
                        self.pane.end_drag();
                        if self.changed_by_drag {
                            prefs::save(&self.pane);
                            self.changed_by_drag = false;
                        }
                    }
                    _ => {
                        let delta = if m == splitters::SET_TO {
                            let bounds = self.pane.layout(vp, self.single);
                            (l as i32).saturating_sub(if w == 0 {
                                bounds.folder_divider.x
                            } else {
                                bounds.feed_divider.x
                            })
                        } else {
                            l as i32
                        };
                        self.pane.nudge(vp, d, delta);
                        if before != self.pane.remembered_widths() {
                            prefs::save(&self.pane);
                        }
                    }
                }
                if before != self.pane.remembered_widths() {
                    self.layout();
                }
            }
            _ => return None,
        }
        Some(0)
    }
}
unsafe fn place(h: Hwnd, r: Area, combo: bool) {
    if r.width <= 0 || r.height <= 0 {
        ShowWindow(h, SW_HIDE);
        return;
    }
    let height = if combo {
        r.height.saturating_mul(9)
    } else {
        r.height
    };
    SetWindowPos(
        h,
        0,
        r.x,
        r.y,
        r.width,
        height,
        SWP_NOZORDER | SWP_NOACTIVATE | 0x40,
    );
}
