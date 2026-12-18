mod startup_folder;
use super::{
    api::*, body, GetActiveWindow, feed as feed_input, fonts::MessageFont, locale::Catalogs, participants, prefs,
    rail, reader::ReaderControl, rows, service, source, splitters, theme::Theme,
};
use crate::{pane_drag::DividerDrag, App, FolderChoiceState, reply::QuoteStyle, calendar::InboxDateFormat, store::{DateOrder, InboxAppearance, InboxSort, PreviewLines, SortField}};
use smallthingz_native_ui::mail::adaptive_layout::{
    Divider, Layout, PaneState, Platform, Rect as Area, SinglePane, Viewport,
};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::{cell::Cell, ptr, time::{Duration, Instant}};

pub(super) const RAIL: u16 = 100;
const FOLDERS: u16 = 101;
pub(super) const FEED: u16 = 102;
const READER: u16 = 103;
const BACK: u16 = 104;
const STATUS: u16 = 105;
const SUBJECT: u16 = 106;
pub(super) const SENDER: u16 = 107;
pub(super) const REPLY: u16 = 0x7311;
pub(super) const FORWARD: u16 = 0x7316;
const HEADER_DATE: u16 = 0x7310;
const SENDER_ADDRESS: u16 = 0x7312;
pub(super) const RECIPIENT_NAMES: u16 = 0x7320;
pub(super) const RECIPIENT_COUNT: u16 = 0x7321;
const NOTICE: u16 = 108;
pub(super) const SERVICE: u16 = 110;
pub(super) const SERVICE_STATUS: u16 = 111;
pub(super) const RETRY: u16 = 112;
pub(super) const RECHECK: u16 = 113;
const CHOOSE: u16 = 114;
pub(super) const OPEN_ACCOUNT: u16 = 120;
pub(super) const ADD_IMAP: u16 = 121;
pub(super) const SWITCH_ACCOUNT: u16 = 257;
const MANAGE_IMAP: u16 = 122;
const BS_MULTILINE: u32 = 0x2000;
const OPEN_MAILBOX: &str = "&Open mailbox folder…";
const REFRESH: u16 = 115;
const NEXT_PAGE: u16 = 116;
const PREVIOUS_PAGE: u16 = 117;
pub(super) const NEW_DRAFT: u16 = 118;
const LOCAL_DRAFTS: u16 = 119;
const STORAGE:u16=231;
pub(super) const SENDER_FIRST: u16 = 232;
pub(super) const PREVIEW_MENU: u16 = 233;
pub(super) const PREVIEW_0: u16 = 234;
const PREVIEW_6: u16 = PREVIEW_0 + 6;
pub(super) const DATE_MENU: u16 = 241;
pub(super) const DATE_CONTEXT: u16 = 242;
const DATE_ISO: u16 = DATE_CONTEXT + 2;
pub(super) const SHOW_NAMES: u16 = 245;
pub(super) const ORDER_MENU: u16 = 246;
pub(super) const ORDER_LATEST: u16 = 247;
pub(super) const ORDER_EARLIEST: u16 = 248;
pub(super) const SORT_DATE: u16 = 249;
pub(super) const SORT_ARRIVAL: u16 = 250;
pub(super) const SORT_STARRED: u16 = 251;
pub(super) const SORT_UNREAD: u16 = 252;
pub(super) const STAR_FIRST: u16 = 253;
pub(super) const STAR_LAST: u16 = 254;
pub(super) const UNREAD_FIRST: u16 = 255;
pub(super) const UNREAD_LAST: u16 = 256;
// 257 belongs to Switch Account; keep its admission independent of sorting.
pub(super) const SORT_SUBJECT: u16 = 258;
pub(super) const SUBJECT_ALPHA: u16 = 259;
pub(super) const SUBJECT_REVERSE: u16 = 260;
pub(super) const SORT_ATTACHMENT: u16 = 261;
pub(super) const ATTACHED_FIRST: u16 = 262;
pub(super) const UNATTACHED_FIRST: u16 = 263;
pub(super) const SORT_SENDER: u16 = 264;
pub(super) const SENDER_ALPHA: u16 = 265;
pub(super) const SENDER_REVERSE: u16 = 266;
pub(super) const QUOTE_MENU: u16 = 267;
pub(super) const QUOTE_PREFIX: u16 = 268;
pub(super) const QUOTE_HEADER: u16 = 269;

fn field_command(field: SortField) -> u16 {
    match field { SortField::Date => SORT_DATE, SortField::Arrival => SORT_ARRIVAL,
        SortField::Starred => SORT_STARRED, SortField::Unread => SORT_UNREAD, SortField::Subject => SORT_SUBJECT,
        SortField::Attachment => SORT_ATTACHMENT, SortField::Sender => SORT_SENDER }
}
fn direction_commands(field: SortField) -> [u16; 2] {
    match field { SortField::Date | SortField::Arrival => [ORDER_LATEST, ORDER_EARLIEST],
        SortField::Starred => [STAR_FIRST, STAR_LAST], SortField::Unread => [UNREAD_FIRST, UNREAD_LAST],
        SortField::Subject => [SUBJECT_ALPHA, SUBJECT_REVERSE],
        SortField::Attachment => [ATTACHED_FIRST, UNATTACHED_FIRST], SortField::Sender => [SENDER_ALPHA, SENDER_REVERSE] }
}

pub(super) fn grain_chrome(id: i32) -> bool {
    matches!(
        u16::try_from(id),
        Ok(RAIL | FEED | STATUS | SUBJECT | SENDER | SENDER_ADDRESS | RECIPIENT_NAMES | RECIPIENT_COUNT | NOTICE | HEADER_DATE)
    )
}

pub(super) enum Modal {
    Pick(source::Pick),
    Storage(std::path::PathBuf),
    Participants(participants::Details),
    SenderMenu(participants::SenderMenu),
    SubjectMenu(super::subject::Menu),
    Compose(crate::draft::DraftTarget, Option<crate::draft::DraftSession>),
    Drafts(crate::draft::DraftTarget),
}
const CB_GETCOUNT: u32 = 0x146;
const CB_SHOWDROPDOWN: u32 = 0x14f;
const CB_GETDROPPEDSTATE: u32 = 0x157;
const CB_GETCURSEL: u32 = 0x147;
const CB_SETCURSEL: u32 = 0x14e;
const CB_GETTOPINDEX: u32 = 0x15b;
const CB_SETTOPINDEX: u32 = 0x15c;
const LB_GETCOUNT: u32 = 0x018b;
const POPUP: u32 = 0x10;
const DISABLED: u32 = 3;
const WS_DISABLED: u32 = 0x0800_0000;
const WM_INITMENUPOPUP: u32 = 0x117;
const SORT_NOTICE_TIMER: usize = 0x534f;
const SORT_NOTICE_MS: u32 = 2000;
#[link(name = "user32")]
unsafe extern "system" {
    fn SetTimer(window: Hwnd, id: usize, millis: u32, callback: Option<unsafe extern "system" fn(Hwnd, u32, usize, u32)>) -> usize;
    fn KillTimer(window: Hwnd, id: usize) -> i32;
}

/// Proof of one accepted native text import, not a completed paint.
/// The worker handle and the UI store handle are intentionally distinct.
struct ImportedBody {
    visit: crate::reader_navigation::ReaderVisit,
    source: std::sync::Arc<std::fs::File>,
    publication: u64,
    painted: Option<u64>,
    page: i64,
}

impl ImportedBody {
    fn capture(app: &App, source: std::sync::Arc<std::fs::File>) -> Option<Self> {
        if app.body_publication == 0 || app.reader_owns_status { return None; }
        Some(Self {
            visit: app.drawn_reader_visit()?, source, publication: app.body_publication,
            painted: None,
            page: app.store.as_ref()?.published_page_version(),
        })
    }

    fn matches(&self, app: &App) -> bool {
        !app.reader_owns_status && self.publication == app.body_publication
            && app.drawn_reader_visit().as_ref() == Some(&self.visit)
            && app.store.as_ref().is_some_and(|store| store.published_page_version() == self.page)
    }
}

pub(super) struct View {
    root: Hwnd,
    rows: std::rc::Rc<std::cell::RefCell<rows::Rows>>,
    bodies: body::Bodies,
    imported_body: Option<ImportedBody>,
    pub(super) find_dialog: std::rc::Rc<std::cell::Cell<Hwnd>>,
    inline_job: Option<super::reader::images::Job>,
    loading: bool,
    folders: rail::FolderNavigation,
    folder_descriptions: super::folder_descriptions::Popup,
    chooser_area: Option<Area>,
    feed: Hwnd,
    compose: Hwnd,
    reader: ReaderControl,
    back_btn: Hwnd,
    open_mailbox: Hwnd,
    open_account: Hwnd,
    add_imap: Hwnd,
    welcome_icons: super::welcome_icons::WelcomeIcons,
    subject: Hwnd,
    sender: Hwnd,
    sender_address: Hwnd,
    recipients: participants::recipients::Line,
    reply: participants::activation::PublishedButton<crate::reader_navigation::ReaderVisit>,
    forward: participants::activation::PublishedButton<crate::reader_navigation::ReaderVisit>,
    denied_forward: Option<crate::reader_navigation::ReaderVisit>,
    date: participants::date::Date,
    notice: Hwnd,
    show_notice: bool,
    notice_text: Option<String>,
    sort_notice_until: Cell<Option<Instant>>,
    show_sender: bool,
    show_address: bool,
    show_title: bool,
    painted_header: Option<Option<crate::reader_load::ReadRequest>>,
    status: Hwnd,
    menu: isize,
    worker_action: Option<u16>,
    worker_toggle: bool,
    preview_menu: isize,
    date_menu: isize,
    quote: QuoteMenu,
    order_menu: isize,
    order_fields: Option<(u8, SortField)>, // offered field mask + active direction labels, after complete native bind
    startup_menu: startup_folder::Menu,
    order_key: Option<String>,
    mail: isize,
    source_menus: SourceMenus,
    font: MessageFont,
    labels: Catalogs,
    actions: source::Actions,
    modal: Option<Modal>,
    handles: splitters::Splitters,
    pane: PaneState,
    single: SinglePane,
    split: bool,
    drag_start: Option<DividerDrag>,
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
// Set just the caption: replacing the popup would destroy its live submenu.
#[repr(C)]
#[derive(Default)]
struct MenuItem {
    size: u32,
    mask: u32,
    kind: u32,
    state: u32,
    id: u32,
    submenu: isize,
    checked: isize,
    unchecked: isize,
    data: usize,
    text: *mut u16,
    length: u32,
    bitmap: isize,
}
const _: () = assert!(
    std::mem::size_of::<MenuItem>()
        == if cfg!(target_pointer_width = "64") {
            80
        } else {
            48
        }
);
#[link(name = "user32")]
unsafe extern "system" {
    fn EnableWindow(window: Hwnd, enabled: i32) -> i32;
    fn SetMenuItemInfoW(menu: isize, item: u32, by_position: i32, info: *const MenuItem) -> i32;
    pub(super) fn DrawMenuBar(window: Hwnd) -> i32;
}
unsafe fn menu_text(menu: isize, item: u32, position: i32, text: &str) -> bool {
    menu_text_kind(menu, item, position, text, None)
}
pub(super) unsafe fn menu_text_kind(menu: isize, item: u32, position: i32, text: &str, kind: Option<u32>) -> bool {
    let mut text = wide(text);
    let spec = MenuItem { size: std::mem::size_of::<MenuItem>() as u32, mask: if kind.is_some() { 0x140 } else { 0x40 },
        kind: kind.unwrap_or(0), text: text.as_mut_ptr(), ..Default::default() }; // MIIM_STRING [+ MIIM_FTYPE]
    SetMenuItemInfoW(menu, item, position, &spec) != 0
}
unsafe fn relabel_menus(window: Hwnd, mail: isize, menu: isize, quote: isize, labels: &Catalogs) {
    let [compose, drafts] = labels.draft_menu();
    let [prev,next] = labels.page_menu();
    let [contextual, full, iso] = labels.date_menu();
    ModifyMenuW(mail, NEW_DRAFT as u32, 0, NEW_DRAFT as usize, wide(&compose).as_ptr());
    ModifyMenuW(mail, LOCAL_DRAFTS as u32, 0, LOCAL_DRAFTS as usize, wide(&drafts).as_ptr());
    use super::locale::menu_caption;
    for (parent, item, position, text) in [
        (mail, REFRESH as u32, 0, labels.refresh_menu()),
        (mail, PREVIOUS_PAGE.into(), 0, prev),
        (mail, NEXT_PAGE.into(), 0, next),
        (GetMenu(window), 1, 1, menu_caption(labels.pane(PaneLabel::Settings), 's')),
        (menu, SWITCH_ACCOUNT as u32, 0, super::locale::mnemonic(labels.choose_account, 'o')),
        (menu, STORAGE as u32, 0, menu_caption(labels.storage_title(), 't')),
        (menu, SHOW_NAMES as u32, 0, menu_caption(labels.show_names, 'n')),
        (menu, SENDER_FIRST as u32, 0, menu_caption(labels.sender_above_subject, 'a')),
        (menu, PREVIEW_MENU as u32, 0, menu_caption(labels.preview_lines, 'p')),
        (menu, DATE_MENU as u32, 0, menu_caption(labels.date_format, 'd')),
        (menu, DATE_CONTEXT as u32, 0, contextual),
        (menu, u32::from(DATE_CONTEXT + 1), 0, full),
        (menu, DATE_ISO as u32, 0, iso),
        (menu, QUOTE_MENU.into(), 0, menu_caption(labels.quote_style[0], 'q')),
        (quote, QUOTE_PREFIX.into(), 0, menu_caption(labels.quote_style[1], 'p')),
        (quote, QUOTE_HEADER.into(), 0, menu_caption(labels.quote_style[2], 'h')),
        (
            menu,
            SERVICE as u32,
            0,
            menu_caption(labels.pane(PaneLabel::BackgroundService), 'b'),
        ),
    ] {
        if parent != 0 { menu_text(parent, item, position, &text); }
    }
    DrawMenuBar(window);
}

unsafe fn check_radio(menu: isize, first: u16, last: u16, index: u8) {
    CheckMenuRadioItem(menu, u32::from(first), u32::from(last), u32::from(first) + u32::from(index), 0);
}

unsafe fn preference_submenu(parent: isize, id: u16, title: &str, choices: &[(u16, &str)]) -> Result<isize, String> {
    let position = GetMenuItemCount(parent);
    if position < 0 { return Err(last_error("Read settings menu")); }
    let menu = sub_menu(parent, title, choices)?;
    // Stable identities let a locale change relabel nested menus by command.
    let spec = MenuItem { size: std::mem::size_of::<MenuItem>() as u32,
        mask: 0x2, id: u32::from(id), ..Default::default() };
    if SetMenuItemInfoW(parent, position as u32, 1, &spec) == 0 { return Err(last_error("Identify settings menu")); }
    Ok(menu)
}

// The window owns an attached menu. A candidate owns all of its unattached
// descendants until SetMenu succeeds, including on native staging failure.
struct MenuBar(isize);
impl Drop for MenuBar {
    fn drop(&mut self) { if self.0 != 0 { unsafe { DestroyMenu(self.0); } } }
}
impl MenuBar {
    unsafe fn attach(mut self, root: Hwnd) -> Result<(),String> {
        let old = GetMenu(root);
        if SetMenu(root,self.0) == 0 { return Err(last_error("Attach menu bar")); }
        self.0 = 0;
        if old != 0 { DestroyMenu(old); }
        Ok(())
    }
}
#[derive(Clone, Copy, PartialEq, Eq)]
enum SourceMenus { Original, Bound, Withdrawn }
struct NewButton(Hwnd);
impl Drop for NewButton {
    fn drop(&mut self) { if self.0 != 0 { unsafe { DestroyWindow(self.0); } } }
}
// Owned by the same native menu bar / account visit as the rest of Settings.
struct QuoteMenu {
    handle:isize, key:Option<String>, style:QuoteStyle, error:Option<String>,
    offered:Option<(crate::startup_folder::PreferenceVisit, prefs::QuoteValue)>,
}
const QUOTE_KEY: &str = "reply-quote-style-";
impl QuoteMenu {
    unsafe fn attach(parent:isize, labels:&Catalogs, app:&App) -> Result<Self,String> {
        let mut q = Self { handle:0, key:None, style:QuoteStyle::default(), offered:None, error:None };
        if app.store.is_none() { return Ok(q); } // no account setting on Welcome
        use super::locale::menu_caption;
        let [title,prefix,header] = labels.quote_style;
        q.handle = preference_submenu(parent,QUOTE_MENU,&menu_caption(title,'q'),
            &[(QUOTE_PREFIX,&menu_caption(prefix,'p')), (QUOTE_HEADER,&menu_caption(header,'h'))])?;
        startup_folder::notify_by_position(q.handle)?; // never accept an unscoped bare command ID
        match app.admitted_preference_name(QUOTE_KEY) {
            Ok(key) => { q.bind_value(prefs::quote_value(&key)); q.key = Some(key); }
            Err(e) => {
                check_radio(q.handle,QUOTE_PREFIX,QUOTE_HEADER,QuoteStyle::Prefix as u8);
                q.error = Some(e);
            }
        }
        Ok(q)
    }
    fn current_key(&self,app:&App) -> Result<&str,String> {
        let bound = self.key.as_deref().ok_or(crate::store::SOURCE_CHANGED)?;
        if app.admitted_preference_name(QUOTE_KEY)? != bound { return Err(crate::store::SOURCE_CHANGED.into()); }
        Ok(bound)
    }
    unsafe fn bind_value(&mut self, raw:Result<prefs::QuoteValue,String>) {
        let style = raw.and_then(prefs::QuoteValue::style);
        self.error = style.as_ref().err().cloned();
        self.style = style.unwrap_or_default(); // an invalid value must never keep a previous Header
        check_radio(self.handle,QUOTE_PREFIX,QUOTE_HEADER,self.style as u8);
    }
    unsafe fn reread(&mut self,app:&App,present:bool) -> Result<(),String> {
        if present { self.offered = None; }
        let raw = prefs::quote_value(self.current_key(app)?); // identity failures are not a Prefix fallback
        if present { self.offered = app.preference_visit().zip(raw.as_ref().ok().copied()); }
        self.bind_value(raw);
        Ok(())
    }
}

type MenuParts = (isize, isize, isize, isize, isize, QuoteMenu, startup_folder::Menu);
unsafe fn menus(labels: &Catalogs, scoped: bool, app: &App) -> Result<(MenuBar,MenuParts), String> {
    let owner = MenuBar(CreateMenu());
    let bar = owner.0;
    if bar == 0 { return Err(last_error("Create menu bar")); }
    let [compose, drafts] = labels.draft_menu();
    let [prev,next] = labels.page_menu();
    let mail = sub_menu(
        bar,
        "&Mail",
        &[
            (NEW_DRAFT, &compose),
            (LOCAL_DRAFTS, &drafts),
            (0, ""),
            (CHOOSE, OPEN_MAILBOX),
            (REFRESH, &labels.refresh_menu()),
            (0, ""),
            (PREVIOUS_PAGE, &prev),
            (NEXT_PAGE, &next),
        ],
    )?;
    let settings = sub_menu(
        bar,
        &super::locale::menu_caption(labels.pane(PaneLabel::Settings), 's'),
        &[
            (STORAGE, &super::locale::menu_caption(labels.storage_title(), 't')),
            (
                SERVICE,
                &super::locale::menu_caption(labels.pane(PaneLabel::BackgroundService), 'b'),
            ),
            (SERVICE_STATUS, labels.pane(PaneLabel::Checking)),
            (
                RETRY,
                &super::locale::menu_caption(labels.pane(PaneLabel::Retry), 'r'),
            ),
            (0, ""),
            (SHOW_NAMES, &super::locale::menu_caption(labels.show_names, 'n')),
            (SENDER_FIRST, &super::locale::menu_caption(labels.sender_above_subject, 'a')),
        ],
    )?;
    let digits = ["0", "1", "2", "3", "4", "5", "6"];
    let choices: [_; 7] = std::array::from_fn(|i| (PREVIEW_0 + i as u16, digits[i]));
    let preview = preference_submenu(settings, PREVIEW_MENU,
        &super::locale::menu_caption(labels.preview_lines, 'p'), &choices)?;
    let date_labels = labels.date_menu();
    let choices: [_; 3] = std::array::from_fn(|i| (DATE_CONTEXT + i as u16, date_labels[i].as_str()));
    let dates = preference_submenu(settings, DATE_MENU,
        &super::locale::menu_caption(labels.date_format, 'd'), &choices)?;
    let [latest, earliest] = labels.sort_options[0].directions();
    let order = preference_submenu(settings, ORDER_MENU, &super::locale::menu_caption(labels.sort_options[0].name, 'e'),
        &[(ORDER_LATEST, &latest), (ORDER_EARLIEST, &earliest)])?;
    let quote = QuoteMenu::attach(settings,labels,app)?;
    let startup = startup_folder::Menu::attach(settings,labels)?;
    if scoped {
        for menu in [mail,settings,preview,dates,order] { startup_folder::notify_by_position(menu)?; }
    }
    Ok((owner,(mail,settings,preview,dates,order,quote,startup)))
}
impl View {
    #[cfg(test)]
    pub(super) unsafe fn check_welcome_icon_failure(&mut self, side: i32) {
        super::welcome_icons::fixture::check_failed_resize(&mut self.welcome_icons, [self.open_mailbox, self.open_account], side);
        self.layout(); // Restore the normal application DPI/placement.
    }

    #[cfg(test)]
    pub(super) fn bind_fixture_body_source(&mut self, path: &std::path::Path) {
        self.bodies.bind_first_profile(path).unwrap();
    }

    pub(super) fn reader_link_offer(&self,index:usize)
        ->Option<(crate::reader_link_copy::LinkCopyOffer,&'static str,[Option<&'static str>;2],bool)> {
        let body = self.imported_body.as_ref()?;
        if !body.matches(&self.app) || self.app.check_reader_source(Some(body.source.as_ref())).is_err() {
            return None;
        }
        let offer = self.app.offer_reader_link(index)?;
        let (open, copy) = if offer.is_email() {
            (self.labels.compose, offer.has_copy_action().then_some(self.labels.copy_email_link))
        } else {
            (self.labels.pane(PaneLabel::OpenLink), Some(self.labels.copy_link))
        };
        Some((offer, open, [copy, self.app.offers_link_text(index).then_some(self.labels.copy_link_text)], self.rtl))
    }
    pub(super) fn reader_link_action(&self, offer:&crate::reader_link_copy::LinkCopyOffer)
        ->Option<(crate::reader_link_copy::ReaderLinkAction,crate::draft::DraftTarget)> {
        Some((self.app.reader_link_action(offer)?, self.app.draft_target()))
    }
    pub(super) fn copy_reader_link(&self, offer: &crate::reader_link_copy::LinkCopyOffer, text: bool) -> Option<String> {
        if text { self.app.link_text_to_copy(offer).map(str::to_owned) }
        else { self.app.link_to_copy(offer).map(std::borrow::Cow::into_owned) }
    }
    pub(super) fn reader_control(&self) -> &ReaderControl { &self.reader }
    pub(super) fn find_visit(&self, body: Hwnd) -> Option<crate::reader_navigation::FindVisit> {
        if self.reader.hwnd() != body || self.reader.fallback_font_target().is_some()
            || !self.reader_body_current() || unsafe { !offered(body) } { return None; }
        self.app.find_visit()
    }
    pub(super) fn reader_body_current(&self) -> bool {
        // The menu pumps a nested event loop. At dispatch, recheck the
        // imported worker file too, not just the page and visit numbers.
        self.imported_body.as_ref().is_some_and(|body| {
            body.matches(&self.app) && self.app.check_reader_source(Some(body.source.as_ref())).is_ok()
        })
    }

    pub(super) unsafe fn new(
        root: Hwnd,
        mut app: App,
        theme: Theme,
        rows: std::rc::Rc<std::cell::RefCell<rows::Rows>>,
    ) -> Result<Self, String> {
        let labels = Catalogs::current();
        rows.borrow_mut().set_labels(&labels);
        let folders = rail::FolderNavigation::new(root, RAIL, FOLDERS, labels.pane(PaneLabel::Folders))?;
        feed_input::attach_rail(folders.rail())?;
        let compose = participants::activation::create(root, NEW_DRAFT)?;
        SetWindowTextW(compose, wide(labels.compose).as_ptr());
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
        let open_mailbox = control(root, "BUTTON", OPEN_MAILBOX, CHOOSE, WS_TABSTOP | BS_MULTILINE)?;
        let open_account = control(root, "BUTTON", &super::locale::mnemonic(crate::catalog::OPEN_ACCOUNT_FILE, 'e'),
            OPEN_ACCOUNT, WS_TABSTOP | BS_MULTILINE)?;
        let add_imap = control(root, "BUTTON", &super::locale::mnemonic(crate::catalog::ADD_IMAP, 'i'),
            ADD_IMAP, WS_TABSTOP | BS_MULTILINE)?;
        let subject = control(root, "STATIC", "", SUBJECT, WS_TABSTOP | 0x100 | 0x80 | 0x4000 | 0x200)?; // SS_NOTIFY
        super::subject::bind_focus_cue(subject);
        let sender = participants::activation::create(root, SENDER)?;
        // SS_NOTIFY makes this read-only line hit-testable for the sender's
        // context menu without adding a button or another tab stop.
        let sender_address = control(root, "STATIC", "", SENDER_ADDRESS, 0x80 | 0x4000 | 0x200 | 0x100)?;
        // Passive STATICs expose literal captions without sender actions or an extra tab stop.
        let recipients = participants::recipients::Line::new(
            control(root, "STATIC", "", RECIPIENT_NAMES, 0x80 | 0x4000 | 0x200)?,
            control(root, "STATIC", "", RECIPIENT_COUNT, 0x80 | 0x200)?,
        );
        let reply = participants::activation::PublishedButton::new(root, REPLY, labels.reply)?;
        let forward = participants::activation::PublishedButton::new(root, FORWARD, labels.forward)?;
        let date = participants::date::Date::new(root, HEADER_DATE)?;
        let notice = control(root, "STATIC", "", NOTICE, 0x80)?;
        let (bar,(mail,menu,preview_menu,date_menu,order_menu,quote,startup_menu)) = menus(&labels,false,&app)?;
        bar.attach(root)?;
        let sender_first = prefs::sender_first();
        let appearance = InboxAppearance { sender_first, show_correspondent_names: prefs::show_correspondent_names(),
            preview_lines: prefs::preview_lines(), date_format: prefs::date_format() };
        let (order_key, order_error) = Self::restore_inbox_prefs(&mut app, &labels, appearance.show_correspondent_names);
        rows.borrow_mut().appearance = appearance;
        CheckMenuItem(menu, SHOW_NAMES as u32, if appearance.show_correspondent_names { 8 } else { 0 });
        CheckMenuItem(menu, SENDER_FIRST as u32, if sender_first { 8 } else { 0 });
        check_radio(preview_menu, PREVIEW_0, PREVIEW_6, appearance.preview_lines.get());
        check_radio(date_menu, DATE_CONTEXT, DATE_ISO, appearance.date_format.index());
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
            imported_body: None,
            find_dialog: Default::default(),
            inline_job: None,
            loading: false,
            app,
            folders,
            folder_descriptions: Default::default(),
            chooser_area: None,
            feed,
            compose,
            reader,
            back_btn,
            open_mailbox,
            open_account,
            add_imap,
            welcome_icons: Default::default(),
            subject,
            sender,
            sender_address,
            recipients,
            reply,
            forward, denied_forward: None,
            date,
            notice,
            show_notice: false,
            notice_text: None,
            sort_notice_until: Cell::new(None),
            show_sender: false,
            show_address: false,
            show_title: false,
            painted_header: None,
            status,
            mail,
            source_menus: SourceMenus::Original,
            menu,
            worker_action: None,
            worker_toggle: false,
            preview_menu,
            date_menu,
            quote,
            order_menu,
            order_fields: Some((0, SortField::Date)),
            startup_menu,
            order_key,
            handles,
            pane,
            labels,
            font: MessageFont::default(),
            actions: source::Actions::new(root),
            modal: None,
            single: SinglePane::Feed,
            split: false,
            drag_start: None,
            scale_text: prefs::text_scale(),
            rtl: prefs::rtl(),
            theme,
            error: order_error,
        };
        if v.app.maildir_first_scan_pending() { v.label_source_button(); }
        v.refresh_font();
        v.refresh_folders()?;
        v.refresh_feed(None)?;
        v.mail_status();
        Ok(v)
    }
    unsafe fn refresh_font(&mut self) {
        let dpi = GetDpiForWindow(self.root).max(96);
        let targets = [
            self.folders.chooser(),
            self.feed,
            self.back_btn,
            self.subject,
            self.sender,
            self.sender_address,
            self.recipients.name,
            self.recipients.count,
            self.date.hwnd(),
            self.notice,
            self.status,
            self.open_mailbox,
            self.open_account,
            self.add_imap,
            self.reader.fallback_font_target().unwrap_or(0),
        ];
        let count = targets.len() - usize::from(targets.last() == Some(&0));
        self.font.refresh(dpi, &targets[..count]);
        self.date.remeasure();
        self.recipients.remeasure();
        self.rows.borrow_mut().font_changed(self.feed);
        self.reader
            .set_presentation(&self.theme, dpi, self.scale_text);
    }
    pub(super) unsafe fn refresh_labels(&mut self, labels: Catalogs) {
        if labels == self.labels {
            return;
        }
        let context = labels.sender_context(self.rows.borrow().appearance.show_correspondent_names);
        let changed = self.labels.unknown_sender != labels.unknown_sender;
        let rekey = changed && self.app.inbox_sort().field() == SortField::Sender;
        if rekey {
            if !self.rekey_sender(context, || Ok(()), |rows| rows.set_labels(&labels)) { return; }
        } else if changed {
            if let Err(e) = self.app.set_sender_context_with(context, None, || Ok(())) { self.error = Some(e); return; }
        }
        self.startup_menu.relabel(self.menu, &labels);
        let rail = self.folders.rail();
        let chooser = self.folders.chooser();
        let positions = (self.labels.folder_names != labels.folder_names && self.app.folders.iter()
            .any(|r| r.display_name(&self.labels.folder_names) != r.display_name(&labels.folder_names)))
            .then(|| (SendMessageW(rail, LB_GETTOPINDEX, 0, 0), SendMessageW(chooser, CB_GETTOPINDEX, 0, 0),
                (SendMessageW(chooser, CB_GETDROPPEDSTATE, 0, 0) == 0)
                    .then(|| SendMessageW(chooser, CB_GETCURSEL, 0, 0))));
        self.labels = labels;
        let hid_sort = self.clear_sort_notice();
        self.label_source_button();
        self.painted_header = None;
        let label = |key| self.labels.pane(key);
        use PaneLabel::*;
        SetWindowTextW(self.back_btn, wide(label(BackToList)).as_ptr());
        SetWindowTextW(self.compose, wide(self.labels.compose).as_ptr());
        self.folders.set_label(label(Folders));
        SetWindowTextW(self.reply.hwnd(), wide(self.labels.reply).as_ptr());
        SetWindowTextW(self.forward.hwnd(), wide(self.labels.forward).as_ptr());
        SetWindowTextW(self.feed, wide(label(Messages)).as_ptr());
        self.handles
            .set_labels(label(ResizeFolders), label(ResizeMessages));
        self.order_fields = None; // rebind native field and direction captions on this locale snapshot
        self.sync_order_menu();
        relabel_menus(self.root, self.mail, self.menu, self.quote.handle, &self.labels);
        if let Some((top, chooser_top, browsed)) = positions {
            match self.refresh_folders() {
                Ok(()) => {
                    // A relabel closes an open popup. Keep the committed folder
                    // installed by set_rows, not the retired popup's tentative highlight.
                    if let Some(index) = browsed.filter(|&i| i >= 0) { SendMessageW(chooser, CB_SETCURSEL, index as usize, 0); }
                    if chooser_top >= 0 { SendMessageW(chooser, CB_SETTOPINDEX, chooser_top as usize, 0); }
                    if top >= 0 { SendMessageW(rail, LB_SETTOPINDEX, top as usize, 0); }
                }
                Err(e) => self.error = Some(e),
            }
        }
        if !rekey {
            self.rows.borrow_mut().set_labels(&self.labels);
            if let Err(error) = self.reproject_feed(self.feed_position()) { self.error = Some(error); }
        }
        if self.app.message_id.is_none() {
            self.refresh_reader();
        } else {
            self.refresh_header();
            if self.denied_forward.is_some() { self.refresh_notice(); }
        }
        if SendMessageW(chooser,CB_GETDROPPEDSTATE,0,0)!=0 { self.describe_folder_options(false); }
        if hid_sort { self.layout(); }
    }
    unsafe fn feed_position(&self) -> (Option<i64>, isize) {
        // Preserve both the highlighted row (which can differ from the open
        // message) and the scroll anchor while replacing native accessible names.
        let selected = SendMessageW(self.feed, LB_GETCURSEL, 0, 0);
        let top = SendMessageW(self.feed, LB_GETTOPINDEX, 0, 0);
        let selected = usize::try_from(selected)
            .ok()
            .and_then(|i| self.app.messages.get(i))
            .map(|m| m.0);
        (selected, top)
    }
    unsafe fn reproject_feed(&self, (selected, top): (Option<i64>, isize)) -> Result<(), String> {
        self.rows.borrow_mut().populate(self.feed, &self.app.messages, selected)?;
        if top >= 0 { SendMessageW(self.feed, LB_SETTOPINDEX, top as usize, 0); }
        Ok(())
    }
    pub(super) unsafe fn change_appearance(&mut self, next: InboxAppearance, save: impl FnOnce() -> Result<(), String>) {
        let prior = self.rows.borrow().appearance;
        if prior == next { return; }
        let names = next.show_correspondent_names != prior.show_correspondent_names;
        let context = self.labels.sender_context(next.show_correspondent_names);
        if names && self.app.inbox_sort().field() == SortField::Sender {
            if !self.rekey_sender(context, save, |rows| rows.appearance = next) { return; }
        } else {
            let rows_change = next.sender_first != prior.sender_first || next.preview_lines != prior.preview_lines
                || names;
            let needs_bind = SendMessageW(self.feed, LB_GETCOUNT, 0, 0) != self.app.messages.len() as isize;
            let position = (rows_change || needs_bind).then(|| self.feed_position());
            let project = |view: &Self| match position {
                Some(position) => view.reproject_feed(position),
                None => view.refresh_dates(), // only changed native dates and their spoken names
            };
            self.rows.borrow_mut().appearance = next;
            // A failed list publication or preference write must leave the old choice
            // checked. Restore its accessible rows, native height and original cursor.
            if let Err(error) = project(self).and_then(|()| if names {
                self.app.set_sender_context_with(context, None, save).map(|_| ())
            } else { save() }) {
                self.rows.borrow_mut().appearance = prior;
                self.error = Some(match project(self) {
                    Ok(()) => error,
                    Err(restore) => format!("{error}\n{restore}"),
                });
                return;
            }
        }
        if names {
            self.refresh_header();
            self.layout();
            self.sync_order_menu();
            CheckMenuItem(self.menu, SHOW_NAMES as u32, if next.show_correspondent_names { 8 } else { 0 });
        }
        if next.sender_first != prior.sender_first {
            CheckMenuItem(self.menu, SENDER_FIRST as u32, if next.sender_first { 8 } else { 0 });
        }
        if next.preview_lines != prior.preview_lines {
            check_radio(self.preview_menu, PREVIEW_0, PREVIEW_6, next.preview_lines.get());
        }
        if next.date_format != prior.date_format {
            check_radio(self.date_menu, DATE_CONTEXT, DATE_ISO, next.date_format.index());
        }
    }
    fn has_feed(app: &App) -> bool {
        app.store.is_some() && !(app.maildir_first_scan_pending() && app.messages.is_empty())
    }

    // A start folder is a launch preference, not navigation on every in-place refresh.
    fn restore_inbox_prefs(app: &mut App, labels: &Catalogs, show_names: bool) -> (Option<String>, Option<String>) {
        let order = Self::has_feed(app).then_some(prefs::inbox_sort);
        app.restore_inbox_presentation(
            labels.sender_context(show_names), labels.missing_folder, prefs::startup_folder, order,
        )
    }

    pub(super) unsafe fn prepare_startup_menu(&mut self) {
        if let Err(error) = self.startup_menu.prepare(self.menu, &self.labels, self.app.startup_folder_available()) {
            self.startup_menu.enable(self.menu, false);
            self.error = Some(error);
        }
    }

    fn restore_order(app: &mut App) -> (Option<String>, Option<String>) {
        let order = Self::has_feed(app).then_some(prefs::inbox_sort);
        app.restore_inbox_order(order)
    }

    fn order_available(&self) -> bool {
        self.order_key.is_some() && Self::has_feed(&self.app)
    }

    // The native list still contains the prior order at entry. Capture its ID
    // anchors via the normal publication path before changing any Sender key.
    unsafe fn rekey_sender(&mut self, context: crate::store::SenderContext, save: impl FnOnce() -> Result<(),String>,
        publish: impl FnOnce(&mut rows::Rows)) -> bool {
        let rows = self.rows.clone();
        let mut accepted = false;
        self.reload_view(self.notice_text.clone(), None, false, None, |app, highlight| {
            app.set_sender_context_with(context, highlight, save)?;
            publish(&mut rows.borrow_mut());
            accepted = true;
            Ok(crate::FeedChange::SameFolder)
        });
        accepted
    }

    pub(super) unsafe fn choose_quote_style(&mut self, position:usize,
        save: impl FnOnce(&str,QuoteStyle)->Result<(),String>) -> Result<(),String> {
        if self.source_menus == SourceMenus::Withdrawn || self.actions.busy() || !Self::has_feed(&self.app)
            || GetWindowLongPtrW(self.root,-16) as u32 & WS_DISABLED != 0 || self.quote.handle == 0
            || GetMenuState(self.menu,QUOTE_MENU.into(),0) & DISABLED != 0 { return Ok(()); }
        let Ok(p) = i32::try_from(position) else { return Ok(()) };
        if GetMenuState(self.quote.handle,p as u32,0x400) & (DISABLED | POPUP | 0x800) != 0 { return Ok(()); }
        let style = match GetMenuItemID(self.quote.handle,p) {
            id if id==u32::from(QUOTE_PREFIX) => QuoteStyle::Prefix,
            id if id==u32::from(QUOTE_HEADER) => QuoteStyle::Header,
            _ => return Ok(()),
        };
        let Some((visit, offered)) = self.quote.offered.take() else { return Ok(()) };
        if !visit.current(&self.app) { return Ok(()); }
        let key = self.quote.current_key(&self.app)?;
        // Detect another writer since this particular submenu was shown. Registry
        // reads and writes are separate operations, not a claimed atomic CAS.
        let current = prefs::quote_value(key)?;
        if current != offered {
            self.quote.bind_value(Ok(current));
            return Err("The reply quoting style changed. Reopen the setting and try again.".into());
        }
        save(key,style)?;
        self.quote.error = None;
        self.quote.style = style;
        check_radio(self.quote.handle,QUOTE_PREFIX,QUOTE_HEADER,style as u8);
        Ok(())
    }

    pub(super) unsafe fn change_sort(&mut self, sort: InboxSort, save: impl FnOnce(&str, InboxSort) -> Result<(), String>) {
        use crate::catalog::InboxSortFeedback as _;
        let previous = self.app.inbox_sort();
        if !self.order_available() || self.app.sort_is_committed(sort) { return; }
        let Some(key) = self.order_key.clone() else { return; };
        let reader_error = self.app.reader_owns_status;
        let primary = self.app.sort_foreground_notice();
        self.reload_view(self.notice_text.clone(), None, false, primary, |app, highlight| {
            app.commit_inbox_sort(sort, highlight, Some(&key), save)?;
            Ok(crate::FeedChange::SameFolder) // only the order/page changed
        });
        // A full-folder proof may have withdrawn the advertised field. Keep
        // the old rows and reader on refusal, but retire its native menu slot.
        if self.app.inbox_sort() != sort {
            if self.clear_sort_notice() { self.layout(); }
            self.sync_order_menu();
        } else if !reader_error && self.error.is_none() && !self.show_notice && self.app.status.is_empty()
            && !self.actions.busy() && sort.direction_feedback_after(previous).is_some() {
            if let Some(option) = self.labels.sort_options.iter().find(|o| o.field == sort.field()) {
                self.announce_sort(option.feedback(sort.order()));
            }
        }
    }

    // A low-priority indication on the existing native notice, never App status
    // and never tied to keyboard focus or to the asynchronous reader delivery.
    unsafe fn announce_sort(&mut self, label: &'static str) {
        if SetTimer(self.root, SORT_NOTICE_TIMER, SORT_NOTICE_MS, None) == 0 { return; }
        self.sort_notice_until.set(Some(Instant::now() + Duration::from_millis(u64::from(SORT_NOTICE_MS))));
        if SetWindowTextW(self.notice, wide(label).as_ptr()) == 0 {
            self.end_sort_notice();
            return;
        }
        self.show_notice = true;
        self.layout();
        if offered(self.notice) { NotifyWinEvent(0x8019, self.notice, -4, 0); }
    }
    unsafe fn end_sort_notice(&self) {
        if self.sort_notice_until.take().is_some() { KillTimer(self.root, SORT_NOTICE_TIMER); }
    }
    unsafe fn clear_sort_notice(&mut self) -> bool {
        if self.sort_notice_until.get().is_none() { return false; }
        self.end_sort_notice();
        self.refresh_notice();
        true
    }
    pub(super) unsafe fn expire_sort_notice(&mut self, now: Instant) {
        // An old WM_TIMER may already be queued when a newer explicit sort replaces it.
        if self.sort_notice_until.get().is_some_and(|deadline| now >= deadline) {
            self.clear_sort_notice();
            self.layout();
        }
    }

    unsafe fn warn_folder_descriptions(&mut self) {
        // A failed cleanup must not expose stale state on a different option.
        // Only the popup is withheld; the rail and feed still bind normally.
        EnableWindow(self.folders.chooser(), 0);
        self.error.get_or_insert_with(|| "Unable to retire the previous folder descriptions. Refresh the folder list.".into());
    }
    unsafe fn retire_folder_options(&mut self) {
        if !self.folder_descriptions.clear() { self.warn_folder_descriptions(); }
    }
    unsafe fn describe_folder_options(&mut self, opening:bool) {
        let combo=self.folders.chooser();
        if GetWindowLongPtrW(self.folders.rail(),GWLP_USERDATA)==0 || !offered(combo)
            || self.app.folder_choice_state()!=FolderChoiceState::Alternatives
            || (!opening && SendMessageW(combo,CB_GETDROPPEDSTATE,0,0)==0) {
            self.retire_folder_options();
            return;
        }
        self.app.prepare_folder_counts();
        if !self.folder_descriptions.publish(combo,&self.app.folders,self.labels.folder_counts,self.labels.count_numbers,!opening) {
            // An old annotation could not be retired. Never let the user browse
            // a new occupant of its index until the next successful clear.
            self.warn_folder_descriptions();
            SendMessageW(combo,CB_SHOWDROPDOWN,0,0);
        }
    }
    unsafe fn refresh_folders(&mut self) -> Result<(), String> {
        feed_input::unbind(self.folders.rail());
        // Retire a browsed choice before replacing both native index maps.
        let chooser = self.folders.chooser();
        if SendMessageW(chooser, CB_GETDROPPEDSTATE, 0, 0) != 0 {
            SendMessageW(chooser, CB_SHOWDROPDOWN, 0, 0);
        }
        self.retire_folder_options();
        self.folders.set_rows(self.app.folders.iter().map(|row| row.item(self.app.folder_id, &self.labels.folder_names)))?;
        feed_input::bind(self.folders.rail())
    }
    unsafe fn refresh_dates(&self) -> Result<(), String> {
        self.rows.borrow_mut().refresh_dates(self.feed, &self.app.messages, &mut rows::Dates::now())
    }
    pub(super) unsafe fn refresh_clock(&mut self, dates: &mut rows::Dates) {
        if let Err(error) = self.rows.borrow_mut().refresh_dates(self.feed, &self.app.messages, dates) {
            self.error = Some(error);
        }
        let date = self.app.reader_timestamp_ms().map(|ms| dates.reader_date(ms)).unwrap_or_default();
        if self.date.set(&date) { self.layout(); }
    }
    unsafe fn refresh_feed(&mut self, highlight: Option<i64>) -> Result<(), String> {
        self.painted_header = None;
        self.rows
            .borrow_mut()
            .populate(self.feed, &self.app.messages, highlight.or(self.app.message_id))?;
        self.refresh_reader();
        Ok(())
    }
    unsafe fn refresh_header(&mut self) {
        // An accepted body can publish original recipients on the same header key.
        self.recipients.bind(self.app.compact_reader_recipients(),
            self.rows.borrow().appearance.show_correspondent_names, &self.labels);
        // Body completion cannot change the envelope. Don't scan the page,
        // rebuild native strings, or remeasure the date for the same header.
        let current = self.header_key();
        if self.painted_header != Some(current) {
            let selected = self
                .app
                .message_id
                .and_then(|id| self.app.messages.iter().position(|row| row.0 == id));
            let row = selected.map(|index| &self.app.messages[index]);
            let heading = row.map(|r| self.app.heading_for(r, self.labels.no_subject));
            let subject = heading.as_deref().unwrap_or("");
            let (sender, mailbox) = current.and(row).map(|r| r.2.reader_sender(self.labels.pane(PaneLabel::DetailsFrom)))
                .unwrap_or_default();
            self.show_sender = !sender.is_empty();
            self.show_address = !mailbox.is_empty();
            self.show_title = row.is_some();
            // A single real button opens details from the sender, or from the
            // subject when no sender was stored. Never repeat the visible title.
            let button = if self.show_sender { sender.as_ref() } else { subject };
            SetWindowTextW(
                self.subject,
                wide(if self.show_sender { subject } else { "" }).as_ptr(),
            );
            SetWindowTextW(self.sender, wide(button).as_ptr());
            SetWindowTextW(self.sender_address, wide(&mailbox).as_ptr());
            let date = current.and(row).and_then(|r| r.2.timestamp_ms).map(|ms| rows::Dates::now().reader_date(ms)).unwrap_or_default();
            self.date.set(&date);
            self.painted_header = Some(current);
        }
    }
    unsafe fn refresh_reader(&mut self) {
        let prior = self.imported_body.take().filter(|body| body.matches(&self.app));
        self.publish_reader(prior);
    }
    unsafe fn publish_reader(&mut self, candidate: Option<ImportedBody>) {
        super::reader_find::retire(&self.find_dialog);
        self.imported_body = None;
        self.refresh_header();
        let dpi = GetDpiForWindow(self.root).max(96);
        let status = self.app.status.localized(&self.labels.empty);
        if self.app.message_id.is_none() {
            let empty = if status.is_empty() || !self.app.messages.is_empty() {
                self.labels.pane(PaneLabel::SelectMessage)
            } else {
                ""
            };
            self.reader.set_placeholder(empty, &self.theme, dpi);
        } else if self.app.reader_owns_status {
            self.reader
                .set_placeholder(status, &self.theme, dpi);
        } else if self.loading && self.app.reader.text.is_empty() {
            self.reader.set_placeholder("", &self.theme, dpi);
        } else if self.reader.set_document(&self.app.reader, &self.theme, dpi) {
            self.imported_body = candidate.filter(|body| body.matches(&self.app));
        }
        self.show_notice = self.publish_notice(status);
    }
    unsafe fn refresh_notice(&mut self) {
        self.show_notice = self.publish_notice(self.app.status.localized(&self.labels.empty));
    }
    unsafe fn publish_notice(&self, status: &str) -> bool {
        let page_notice = !self.app.reader_owns_status
            && !self.app.messages.is_empty()
            && !status.is_empty();
        let refused = self.denied_forward.is_some() && self.denied_forward == self.app.drawn_forward_visit();
        let note = refused.then_some(self.labels.source_unavailable).or(self.notice_text.as_deref())
            .or_else(|| page_notice.then_some(status));
        self.publish_status(status);
        if self.sort_notice_until.get().is_some() {
            if note.is_none() && status.is_empty() && self.error.is_none() && !self.actions.busy() {
                return true; // Same live text: no repeated WM_SETTEXT or live-region event on body delivery.
            }
            self.end_sort_notice(); // A real status supersedes the transient notice.
        }
        SetWindowTextW(self.notice, wide(note.unwrap_or("")).as_ptr());
        note.is_some()
    }
    unsafe fn label_source_button(&self) {
        let label = if self.app.maildir_first_scan_pending() { self.labels.pane(PaneLabel::Retry) } else { OPEN_MAILBOX };
        SetWindowTextW(self.open_mailbox, wide(label).as_ptr());
    }
    unsafe fn publish_status(&self, status: &str) {
        let mut text = if self.app.reader_owns_status { "" } else { status };
        if self.app.profile_missing || self.app.can_choose_initial_account() || self.app.maildir_first_scan_pending() {
            let busy = self.actions.busy();
            if busy {
                text = "Refreshing mail…";
                if [self.open_mailbox, self.open_account, self.add_imap].contains(&GetFocus()) {
                    // Return focus to the active pane after the setup action finishes.
                    SetFocus(self.root);
                }
            }
            EnableWindow(self.open_mailbox, i32::from(self.source_menus != SourceMenus::Withdrawn && !busy && (self.app.profile_missing || self.app.maildir_first_scan_pending())));
            EnableWindow(self.open_account, i32::from(!busy && self.app.can_choose_initial_account()));
            EnableWindow(self.add_imap, i32::from(!busy && self.app.offers_imap_setup()));
        }
        SetWindowTextW(self.status, wide(text).as_ptr());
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
    fn finish_pane_drag(&mut self) {
        if let Some(drag) = self.drag_start.take() {
            if let Some(width) = drag.changed_width(&self.pane) { prefs::save_width(drag.divider(), width); }
        }
    }
    pub(super) unsafe fn layout(&mut self) {
        let raw = self.viewport();
        let mut viewport = raw;
        if viewport.width <= 0 || viewport.height <= 0 {
            self.handles.sync_receipt(raw, false);
            self.finish_pane_drag();
            return;
        }
        let previous_focus = GetFocus(); // before native placement can hide the focused HWND
        let was_offered = previous_focus != 0 && offered(previous_focus);
        let was_action = previous_focus == self.reply.hwnd() || previous_focus == self.forward.hwnd();
        let bar_height = ((32. * self.scale_text * viewport.scale).ceil() as i32).max(28);
        let retry_height = if self.app.maildir_first_scan_pending() { bar_height.min(viewport.height / 3) } else { 0 };
        viewport.height -= retry_height;
        let retry_row = Area { x: 0, y: viewport.height, width: viewport.width, height: retry_height };
        let notice_h = if self.show_notice {
            ((54. * viewport.scale * self.scale_text).ceil() as i32).min(viewport.height / 3)
        } else {
            0
        };
        viewport.height -= notice_h;
        let Layout {
            folders,
            folder_divider,
            feed,
            feed_divider,
            reader,
            split,
            ..
        } = self.pane.layout(viewport, self.single);
        // An initial source error has no folder or reader to navigate, even on a wide screen.
        let offers_account = self.app.can_choose_initial_account();
        let welcome = self.app.profile_missing || offers_account;
        let split = split && !welcome;
        let was_split = self.split;
        // Commit the old gesture and publish new pointer ownership before
        // any native sizing that could dispatch or enqueue another message.
        if self.handles.sync_receipt(raw, split) {
            self.finish_pane_drag();
        }
        self.split = split;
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
        let rail = self.folders.rail();
        if was_split != split && GetWindowLongPtrW(rail, GWLP_USERDATA) != 0 {
            if let Err(error) = feed_input::bind(rail) { self.error = Some(error); }
        }
        let zero = Area::default();
        let bar = bar_height.min(viewport.height);
        let top = Area {
            x: 0,
            y: 0,
            width: viewport.width,
            height: bar,
        };
        let in_feed = self.single == SinglePane::Feed;
        let choice = self.app.folder_choice_state();
        // Welcome and compact Reader/Back own their own top row; Compose
        // belongs to the feed column, including an admitted empty account.
        let buttons = [self.open_mailbox, self.open_account];
        let side = ((16. * viewport.scale).round() as i32).clamp(1, 256);
        let pad = (8. * viewport.scale).ceil() as i32;
        let wanted = [self.app.profile_missing, offers_account].into_iter().zip(buttons);
        let mut placements = [None; 2];
        for (out, (visible, button)) in placements.iter_mut().zip(wanted) {
            if visible {
                // CALCRECT expands a one-pixel word-wrapped rect to its longest word.
                // When it won't fit next to the icon, keep both and stack the icon above.
                let word = super::fonts::wrapped_label(button, 1, true)[0];
                *out = Some(if word > viewport.width - 2 * pad - super::welcome_icons::icon_width(side) {
                    2 // BUTTON_IMAGELIST_ALIGN_TOP
                } else { u32::from(self.rtl) }); // leading: LEFT or RIGHT
            }
        }
        let icons = self.welcome_icons.set(buttons, placements, side);
        let (primary, secondary, setup) = if welcome {
            let height = |button, [before, glyph_height]: [i32; 2]| {
                let [_, ideal] = super::fonts::button_ideal_size(button, viewport.width);
                let measured = if ideal > 0 && glyph_height == 0 { ideal } else {
                    let wrap = super::fonts::wrapped_label_height(button, viewport.width - 2 * pad - before, true);
                    let content = if before > 0 { wrap.max(glyph_height) } else { wrap.saturating_add(glyph_height) };
                    ideal.max(content.saturating_add(pad))
                };
                measured.max(bar_height)
            };
            let a = if self.app.profile_missing { height(buttons[0], icons[0]) } else { 0 };
            let b = if offers_account { height(buttons[1], icons[1]) } else { 0 };
            let c = if self.app.offers_imap_setup() { height(self.add_imap, [0, 0]) } else { 0 };
            // Keep some status space in a very short window. Shorter captions
            // return any unused space to the other action rather than forcing equal rows.
            let status = super::fonts::wrapped_label_height(self.status, viewport.width, false);
            let reserve = if status > 0 { status } else { bar };
            let count = [a, b, c].into_iter().filter(|&h| h > 0).count() as i32;
            let room = viewport.height - reserve.min(viewport.height / (1 + count));
            let first = a.min(((room + count - 1) / count.max(1)).max(room - b - c));
            let rest = room - first;
            let second = b.min((rest - rest / 2).max(rest - c));
            (first, second, c.min(rest - second))
        } else { (0, 0, 0) };
        let compose_offered = self.app.offers_feed_compose();
        let toolbar = if !welcome && (compose_offered || choice != FolderChoiceState::Hidden) {
            if split && feed.height > bar { Area { height: bar, ..feed } }
            else if !split && in_feed && (choice != FolderChoiceState::Hidden || viewport.height > bar) { top }
            else { zero }
        } else { zero };
        let top_height = if welcome { primary + secondary + setup } else if in_feed { toolbar.height } else { bar };
        let page = Area { x: 0, y: top_height, width: viewport.width, height: viewport.height - top_height };
        self.folders.place_rail(if split { folders } else { zero });
        self.handles.place(
            if split { folder_divider } else { zero },
            if split { feed_divider } else { zero },
        );
        // The selected folder name is the same native drop-down in both layouts.
        // In split view keep it in the feed column; neither rail nor reader moves.
        let slot = if compose_offered {
            toolbar.height.min(if choice == FolderChoiceState::Hidden { toolbar.width } else { toolbar.width / 2 })
        } else { 0 };
        let compose = Area { x: toolbar.x + if self.rtl { 0 } else { toolbar.width - slot },
            width: slot, ..toolbar };
        let chooser = if choice == FolderChoiceState::Hidden { zero } else {
            Area { x: toolbar.x + if self.rtl { slot } else { 0 }, width: toolbar.width - slot, ..toolbar }
        };
        place(self.compose, compose, false);
        let actionable = choice == FolderChoiceState::Alternatives && !self.folder_descriptions.blocked();
        let hwnd = self.folders.chooser();
        if (!actionable || chooser.width <= 0 || chooser.height <= 0) && offered(hwnd) {
            self.retire_folder_options();
            if SendMessageW(hwnd, CB_GETDROPPEDSTATE, 0, 0) != 0 {
                SendMessageW(hwnd, CB_SHOWDROPDOWN, 0, 0);
            }
            self.restore_folder_choice(); // a withdrawn dropdown is not an acceptance
        }
        let actionable = actionable && !self.folder_descriptions.blocked(); // withdrawal itself may have failed
        if (GetWindowLongPtrW(hwnd, -16) as u32 & WS_DISABLED == 0) != actionable {
            EnableWindow(hwnd, i32::from(actionable));
        }
        // A dropdown's HWND is shorter than its requested expanded bounds.
        // Don't resize an already-open popup just because the feed repainted.
        if self.chooser_area != Some(chooser) || SendMessageW(hwnd, CB_GETDROPPEDSTATE, 0, 0) == 0 {
            place(hwnd, chooser, true);
            self.chooser_area = Some(chooser);
        }
        place(self.open_mailbox, if self.app.profile_missing { Area { height: primary, ..top } } else { retry_row }, false);
        place(self.open_account, if offers_account { Area { y: primary, height: secondary, ..top } } else { zero }, false);
        place(self.add_imap, if setup > 0 { Area { y: primary + secondary, height: setup, ..top } } else { zero }, false);
        place(
            self.back_btn,
            if !split && !in_feed { top } else { zero },
            false,
        );
        let feed = if split {
            Area { y: feed.y + toolbar.height, height: feed.height - toolbar.height, ..feed }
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
        let heading = if self.show_title {
            bar.min(reader.height)
        } else {
            0
        };
        // Equal leading/trailing margins for reader chrome; never inset the body.
        let inset = ((16.0 * viewport.scale).round() as i32).min(reader.width / 4);
        let chrome = Area { x: reader.x + inset, width: reader.width - 2 * inset, ..reader };
        let title = Area { height: heading, ..chrome };
        let rest = Area {
            y: reader.y + heading,
            height: reader.height - heading,
            ..chrome
        };
        let key = self.app.drawn_reply_visit();
        let can_reply = self.reply.bind(self.root, REPLY, self.labels.reply, key)
            .unwrap_or_else(|e| { self.error = Some(e); false });
        let visit = self.app.drawn_forward_visit();
        if visit != self.denied_forward { self.denied_forward = None; }
        let published = if self.denied_forward.is_none() { visit } else { None };
        let can_forward = self.forward.bind(self.root, FORWARD, self.labels.forward, published)
            .unwrap_or_else(|e| { self.error = Some(e); false });
        let (actions, header) = action_strip(rest, bar, viewport.scale, self.rtl, [can_reply, can_forward]);
        place(self.reply.hwnd(), actions[0], false);
        place(self.forward.hwnd(), actions[1], false);
        let lines = u8::from(self.show_sender || actions.iter().any(|a| a.width > 0)) + u8::from(self.show_address);
        let parts = self.date.layout(header, bar, lines, viewport.scale, self.rtl);
        place(
            self.subject,
            if self.show_sender { title } else { zero },
            false,
        );
        place(
            self.sender,
            if self.show_sender {
                parts.sender
            } else {
                title
            },
            false,
        );
        place(self.date.hwnd(), parts.date, false);
        place(self.sender_address, parts.address, false);
        let available = parts.body;
        let line_height = if self.recipients.has_names() { bar.min(available.height) } else { 0 };
        let [names, count] = self.recipients.present(Area { height: line_height, ..available },
            (4.0 * viewport.scale).round() as i32, self.rtl);
        place(self.recipients.name, names, false);
        place(self.recipients.count, count, false);
        place(self.reader.hwnd(), Area { x: reader.x, width: reader.width,
            y: available.y + line_height, height: available.height - line_height }, false);
        // Height/visibility can change after delivery (compact reader,
        // restored window). Park the worker until the actual control paints.
        if let Some(body) = self.imported_body.as_mut() {
            let key = body.visit.key;
            if body.painted.is_none() && self.bodies.needs_paint(key) {
                if !self.reader.can_paint_images() || !body.matches(&self.app)
                    || !self.app.accepts_inline_cids(key) {
                    self.bodies.abandon_paint(key);
                } else if let Some(generation) = self.reader.paint_for_images(self.root) {
                    body.painted = Some(generation);
                    self.bodies.ack_painted(key);
                }
            }
        }
        // Only repair focus that belonged to a withdrawn control of this
        // window. The same live chooser (or feed/editor) keeps its own focus.
        let transition = was_split != split;
        let folder_focus = previous_focus == hwnd || previous_focus == rail;
        let reader_focus = self.is_reader_control(previous_focus);
        // The open compact reader can also disappear on a same-width refresh
        // (e.g. its folder's UIDVALIDITY changed while the list ID survived).
        let reader_withdrawn = self.app.message_id.is_none() && (reader_focus || previous_focus == self.back_btn);
        let pane_focus = reader_withdrawn || transition && (self.handles.contains(previous_focus) ||
            previous_focus == self.back_btn || previous_focus == self.feed || reader_focus);
        if was_offered && (pane_focus || folder_focus || was_action || previous_focus == self.compose)
            && !offered(previous_focus) && GetActiveWindow() == self.root
        {
            // Showing/hiding HWNDs can synchronously transfer focus. Honor a
            // live new owner instead of overwriting its choice after layout.
            let now = GetFocus();
            if now != 0 && now != self.root && now != previous_focus &&
                (super::IsChild(self.root, now) == 0 || offered(now)) { return; }
            let other = if previous_focus == rail { hwnd } else { rail };
            if folder_focus && choice != FolderChoiceState::Hidden
                && GetWindowLongPtrW(rail, GWLP_USERDATA) != 0 && offered(other) {
                SetFocus(other); // focus only; never accept the browsed folder
            } else {
                self.focus();
            }
        }
    }
    pub(super) unsafe fn focus(&self) {
        SetFocus(self.focus_target());
    }
    pub(super) unsafe fn focus_target(&self) -> Hwnd {
        let choice = self.app.folder_choice_state();
        let h = if self.app.profile_missing || (self.app.maildir_first_scan_pending() && self.app.messages.is_empty()) {
            if self.actions.busy() { self.root } else { self.open_mailbox }
        } else if self.app.can_choose_initial_account() {
            if self.actions.busy() { self.root } else { self.open_account }
        } else if self.single == SinglePane::Reader {
            self.reader.hwnd()
        } else if !self.app.messages.is_empty() {
            self.feed
        } else if self.split && choice != FolderChoiceState::Hidden {
            self.folders.rail()
        } else if choice == FolderChoiceState::Alternatives {
            self.folders.chooser()
        } else {
            self.root
        };
        if h == self.root || offered(h) { h } else { self.root }
    }
    fn is_reader_control(&self, hwnd: Hwnd) -> bool {
        [self.reader.hwnd(), self.sender, self.reply.hwnd(), self.forward.hwnd(), self.subject,
            self.sender_address, self.date.hwnd()].contains(&hwnd)
    }
    pub(super) unsafe fn escape(&mut self, origin: Hwnd) -> bool {
        if !self.shortcut_input_offered(origin) { return false; }
        if !self.split { return self.back(); }
        if !self.is_reader_control(origin) { return false; }
        let Some(index) = self.app.open_reader_row() else { return false };
        if SendMessageW(self.feed, LB_GETCOUNT, 0, 0) != self.app.messages.len() as isize {
            return false;
        }
        if let Err(error) = feed_input::bind(self.feed) { self.error = Some(error); return false; }
        self.bodies.cancel();
        self.loading = false;
        let id = self.app.messages[index].0;
        let reordered = self.app.dismiss_reader();
        self.single = SinglePane::Feed;
        self.painted_header = None;
        if reordered {
            // Releasing the reader's pinned flag may move this ID or remove it
            // from the page. Let the real list select it only if it still exists.
            self.bind_regrouped_rows(Some(id));
            self.mail_status();
        } else {
            SendMessageW(self.feed, LB_SETCURSEL, index, 0);
        }
        self.refresh_reader();
        self.layout();
        self.focus();
        true
    }
    pub(super) unsafe fn back(&mut self) -> bool {
        if self.split
            || self.single != SinglePane::Reader
            || SendMessageW(self.folders.chooser(), CB_GETDROPPEDSTATE, 0, 0) != 0
        {
            return false;
        }
        self.single = SinglePane::Feed;
        // Wide-list browsing can move the native selection away from the open reader.
        if let Some(index) = self.app.open_reader_row() {
            SendMessageW(self.feed, LB_SETCURSEL, index, 0);
        }
        // Retire activations queued during the previous visit.
        if let Err(error) = feed_input::bind(self.feed) { self.error = Some(error); }
        self.layout();
        self.focus();
        true
    }
    unsafe fn restore_folder_choice(&self) {
        let active = self.app.folder_id.and_then(|id| self.app.folders.iter().position(|r| r.id == id));
        SendMessageW(self.folders.chooser(), CB_SETCURSEL, active.unwrap_or(usize::MAX), 0);
    }
    unsafe fn select_folder(&mut self, index: usize) {
        let Some(id) = self.app.folders.get(index).map(|row| row.id) else {
            return;
        };
        let same = self.app.folder_id == Some(id);
        if let Err(error) = feed_input::bind(self.folders.rail()) { self.error = Some(error); return; }
        let bound = self.app.select_folder(id);
        if !same { self.clear_sort_notice(); }
        self.sync_order_menu(); // Sender is a property of the published folder, not just its account.
        if !bound && same {
            self.refresh_notice();
            self.layout();
            return;
        }
        self.bodies.cancel();
        self.loading = false;
        self.single = SinglePane::Feed;
        self.folders.select(index);
        if let Err(e) = self.refresh_feed(None) {
            self.app.set_notice(e);
            self.refresh_reader();
        }
        self.layout();
    }
    // GetFocus alone can retain a child HWND across a disabled owner or picker.
    pub(super) unsafe fn shortcut_input_offered(&self, focus: Hwnd) -> bool {
        GetActiveWindow() == self.root && offered(self.root) && offered(focus)
    }

    pub(super) unsafe fn reader_key_owner(&self, focus: Hwnd, arrow: bool) -> bool {
        let body = self.reader.hwnd();
        // Horizontal arrows in an EDIT/RichEdit belong to its native text caret.
        let compact = !self.split && self.single == SinglePane::Reader;
        let owner = (focus == body && !arrow && (self.split || compact)) || (focus == self.back_btn && compact);
        if !owner { return false; }
        let (mut start, mut end) = (0u32, 0u32);
        SendMessageW(body, 0x00b0, (&mut start as *mut u32) as usize, (&mut end as *mut u32) as isize); // EM_GETSEL
        start == end
    }
    pub(super) unsafe fn compose_shortcut_target(&self, focus: Hwnd) -> Option<Hwnd> {
        (focus == self.feed || self.reader_key_owner(focus, false)).then_some(self.root)
    }

    pub(super) unsafe fn reader_action_target(&self, id: u16) -> Option<(Hwnd, u16, Hwnd)> {
        let (button, visit) = match id {
            REPLY => (&self.reply, self.app.drawn_reply_visit()?),
            FORWARD => (&self.forward, self.app.drawn_forward_visit()?),
            _ => return None,
        };
        let h = button.hwnd();
        if !offered(h) || GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED != 0
            || self.painted_header != Some(Some(visit.key)) || !button.accepts(h, Some(&visit)) { return None; }
        Some((self.root, id, h))
    }
    unsafe fn bind_regrouped_rows(&mut self, selected: Option<i64>) {
        if let Err(error) = self.rows.borrow_mut().populate(self.feed, &self.app.messages, selected) {
            self.error = Some(error);
        }
    }

    pub(super) fn search_app(&self, focus: Hwnd) -> Option<&App> {
        (focus == self.feed && self.source_menus != SourceMenus::Withdrawn
            && self.modal.is_none() && (self.split || self.single == SinglePane::Feed)).then_some(&self.app)
    }

    pub(super) unsafe fn adjacent(&mut self, step: crate::reader_navigation::Step) -> bool {
        if usize::try_from(SendMessageW(self.feed, LB_GETCOUNT, 0, 0)) != Ok(self.app.messages.len()) { return false; }
        let before = self.app.flag_page_generation();
        if let Some(index) = self.app.adjacent_row(step) {
            if !self.app.admit_reader_row(index, |req| self.bodies.request(req).is_ok()) { return false; }
            if before != self.app.flag_page_generation() {
                self.bind_regrouped_rows(self.app.message_id);
                self.mail_status();
            } else { SendMessageW(self.feed, LB_SETCURSEL, index, 0); }
            self.show_adjacent_reader();
            return true;
        }
        self.open_target(step.into())
    }

    pub(super) unsafe fn open_target(&mut self, target: crate::reader_navigation::Target<'_>) -> bool {
        let before = self.app.flag_page_generation();
        let feed = self.feed;
        let mut cursor = None;
        let flags = matches!(self.app.inbox_sort().field(), SortField::Unread | SortField::Starred);
        let mut prepared_ids = Vec::new();
        let (mut draw_error, mut load_error) = (None, None);
        let moved = self.app.cross_reader_page(target, |page, req| {
            cursor = Some((SendMessageW(feed, LB_GETCURSEL, 0, 0), SendMessageW(feed, 0x018e, 0, 0)));
            draw_error = self.rows.borrow_mut().populate(feed, page, Some(req.id)).err();
            if flags && draw_error.is_none() { prepared_ids.extend(page.iter().map(|row| row.0)); }
            draw_error.is_none()
        }, |req| {
            load_error = self.bodies.request(req).err();
            load_error.is_none()
        });
        if moved.is_none() {
            let Some((selected, top)) = cursor else { return false };
            // Native list publication is fallible. Restore the drawn page and rebind its
            // activation generation before returning control to the still-open reader.
            let restored = self.rows.borrow_mut().populate(feed, &self.app.messages, self.app.message_id);
            if restored.is_ok() {
                SendMessageW(feed, LB_SETCURSEL, selected as usize, 0);
                SendMessageW(feed, 0x0197, top as usize, 0); // LB_SETTOPINDEX
            }
            if let Some(error) = restored.err().or(draw_error).or(load_error) { self.error = Some(error); }
            return false;
        }
        // Prepare already installed this source/revision's rows and selected req.id.
        // An eviction can change only cursors; don't reset the native list again then.
        if before != self.app.flag_page_generation() && !prepared_ids.into_iter().eq(self.app.messages.iter().map(|r| r.0)) {
            self.bind_regrouped_rows(self.app.message_id);
        }
        self.mail_status();
        self.show_adjacent_reader();
        true
    }
    unsafe fn show_adjacent_reader(&mut self) {
        self.single = SinglePane::Reader;
        self.loading = true;
        self.refresh_reader();
        self.layout();
    }
    unsafe fn select_message(&mut self, index: usize) {
        let Some(id) = self.app.messages.get(index).map(|r| r.0) else {
            return;
        };
        if self.app.message_id != Some(id) || !self.app.status.is_empty() {
            let before = self.app.flag_page_generation();
            self.request_reader(id);
            if before != self.app.flag_page_generation() {
                self.bind_regrouped_rows(self.app.message_id);
                self.mail_status();
            }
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
                    source: None, // Dispatch failed; the worker supplied no body.
                    reply: None,
                    recipients: None,
                    forward: None,
                    request,
                    scene: Err(error),
                });
                self.loading = false;
            }
            self.refresh_reader();
        }
    }
    unsafe fn menu_status(&mut self) {
        let state = service::state(&self.app.profile);
        self.present_worker_state(state.as_ref().ok());
    }
    pub(super) unsafe fn present_worker_state(&mut self, state: Option<&service::State>) {
        self.worker_toggle = state.is_some();
        self.worker_action = None; // Withdraw the old permission before any native mutation.
        let enabled = state.is_some_and(|s| s.enabled);
        EnableMenuItem(
            self.menu,
            SERVICE as u32,
            if state.is_some() { 0 } else { DISABLED },
        );
        CheckMenuItem(self.menu, SERVICE as u32, if enabled { 8 } else { 0 });
        let (label, action) = super::locale::worker_menu(state);
        let status_ok = ModifyMenuW(
            self.menu,
            SERVICE_STATUS as u32,
            DISABLED,
            SERVICE_STATUS as usize,
            wide(self.labels.pane(label)).as_ptr(),
        ) != 0;
        // Only the action changes identity: a failed read offers a read-only
        // recheck, never a worker wake. The disabled status has its own ID.
        let current = if GetMenuState(self.menu, u32::from(RETRY), 0) != u32::MAX { RETRY } else { RECHECK };
        let next = if state.is_none() { RECHECK } else { RETRY };
        let actionable = enabled || state.is_none();
        let action_ok = ModifyMenuW(
            self.menu,
            u32::from(current),
            if actionable { 0 } else { DISABLED }, // MF_BYCOMMAND
            usize::from(next),
            wide(&super::locale::menu_caption(
                self.labels.pane(action),
                match action {
                    PaneLabel::Retry => 'r',
                    PaneLabel::ContinueSync => 'l',
                    _ => 'c',
                },
            ))
            .as_ptr(),
        ) != 0;
        if status_ok && action_ok {
            self.worker_action = actionable.then_some(next);
        } else {
            // A native failure can leave the old wake visibly enabled. Disabling
            // it is best effort; permission stays withdrawn even if that fails.
            EnableMenuItem(self.menu, u32::from(if action_ok { next } else { current }), DISABLED);
        }
    }
    pub(super) fn take_worker_action(&mut self, id: u16) -> bool {
        if self.worker_action != Some(id) { return false; }
        self.worker_action = None;
        true
    }
    unsafe fn can_click_compose(&self, sender: Hwnd) -> bool {
        sender == self.compose && self.app.offers_feed_compose() && (self.split || self.single == SinglePane::Feed)
            && GetWindowLongPtrW(sender, -16) as u32 & (WS_VISIBLE | WS_DISABLED) == WS_VISIBLE
            && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED == 0
    }
    pub(super) unsafe fn should_restore_compose_focus(&self, sender: Hwnd) -> bool {
        let now = GetFocus();
        (now == self.root || now == 0) && GetActiveWindow() == self.root && self.can_click_compose(sender)
    }
    fn can_refresh(&self, busy: bool) -> bool {
        // Act on the published Mail view. A database appearing at its path
        // does not grant a missing-account screen a new refresh target.
        self.app.can_foreground_refresh() && !busy
    }
    unsafe fn bind_order_fields(&mut self, mask: u8, active: SortField) -> bool {
        use super::locale::menu_caption;
        // Positional WM_MENUCOMMAND names this precise publication. Never give
        // an old direction or field position a different meaning in-place.
        let mut next = MenuBar(CreatePopupMenu());
        if next.0 == 0 || (self.source_menus == SourceMenus::Bound && startup_folder::notify_by_position(next.0).is_err()) {
            return false;
        }
        for (i, option) in self.labels.sort_options.iter().enumerate() {
            if mask & (1 << i) == 0 { continue; }
            let name = menu_caption(option.name, option.mnemonic);
            if AppendMenuW(next.0,0,usize::from(field_command(option.field)),wide(&name).as_ptr()) == 0 { return false; }
        }
        let Some(option) = self.labels.sort_options.iter().find(|opt| opt.field == active) else { return false };
        for (id, caption) in direction_commands(active).into_iter().zip(option.directions()) {
            if AppendMenuW(next.0,0,usize::from(id),wide(&caption).as_ptr()) == 0 { return false; }
        }
        let title = if mask != 0 { self.labels.sort_by } else { self.labels.sort_options[0].name };
        let mut text = wide(&menu_caption(title,'e'));
        // Swap submenu and caption only: the Settings command ID is unchanged.
        let spec = MenuItem { size: std::mem::size_of::<MenuItem>() as u32, mask: 0x4 | 0x40,
            submenu: next.0, text: text.as_mut_ptr(), ..Default::default() };
        if SetMenuItemInfoW(self.menu,ORDER_MENU.into(),0,&spec) == 0 { return false; }
        std::mem::swap(&mut self.order_menu,&mut next.0); // drop the now-detached old popup
        true
    }

    unsafe fn sync_order_menu(&mut self) {
        let available = self.order_available();
        let sort = self.app.inbox_sort();
        let mut mask = 0u8;
        if available {
            for (i, option) in self.labels.sort_options.iter().enumerate() {
                if self.app.sort_field_available(option.field) { mask |= 1 << i; }
            }
        }
        if mask.count_ones() <= 1 { mask = 0; } // no one-choice field selector on a Date-only store
        let publication = (mask, sort.field());
        if self.order_fields != Some(publication) {
            self.order_fields = None;
            if self.bind_order_fields(mask, sort.field()) { self.order_fields = Some(publication); }
            else { self.error.get_or_insert_with(|| last_error("Publish Inbox sort menu")); }
        }
        if self.order_fields.is_some() {
            if mask != 0 {
                // Native positions are contiguous even when an intermediate field is absent.
                let i = self.labels.sort_options.iter().position(|o| o.field == sort.field());
                if let Some(i) = i.filter(|&i| mask & (1 << i) != 0) {
                    let selected = (mask & ((1 << i) - 1)).count_ones();
                    CheckMenuRadioItem(self.order_menu, 0, mask.count_ones() - 1, selected, 0x400);
                }
            }
            let [first,last] = direction_commands(sort.field());
            check_radio(self.order_menu, first, last, u8::from(sort.order() == DateOrder::EarliestFirst));
        }
        EnableMenuItem(self.menu, ORDER_MENU as u32, if available && self.order_fields.is_some() { 0 } else { DISABLED });
    }

    pub(super) unsafe fn feed_key_target(&self, focus: Hwnd, key: super::FeedKey) -> Option<(Hwnd,isize,usize)> {
        if focus != self.feed || !self.shortcut_input_offered(focus) || self.source_menus == SourceMenus::Withdrawn {
            return None;
        }
        let (menu,id) = match key {
            super::FeedKey::CheckMail if self.can_refresh(self.actions.busy()) && Self::has_feed(&self.app) =>
                (self.mail,REFRESH),
            super::FeedKey::Sort(action) if self.order_available() && self.order_fields.is_some() => {
                let next = self.app.inbox_shortcut_sort(action)?;
                let id = if next.field() == self.app.inbox_sort().field() {
                    direction_commands(next.field())[usize::from(next.order() == DateOrder::EarliestFirst)]
                } else { field_command(next.field()) };
                (self.order_menu,id)
            }
            _ => return None,
        };
        let pos = (0..GetMenuItemCount(menu)).find(|&p| GetMenuItemID(menu,p) == u32::from(id))? as usize;
        (self.menu_command(menu,pos) == Some(id)).then_some((self.root,menu,pos))
    }

    unsafe fn mail_status(&mut self) {
        if let Some(error) = self.quote.error.take() { self.error.get_or_insert(error); }
        if self.source_menus == SourceMenus::Withdrawn {
            for menu in [self.mail,self.menu] {
                for pos in 0..GetMenuItemCount(menu) { EnableMenuItem(menu,pos as u32,0x400 | DISABLED); }
            }
            EnableWindow(self.open_mailbox,0);
            return;
        }
        let busy = self.actions.busy();
        if self.quote.handle != 0 {
            let enabled = !busy && Self::has_feed(&self.app) && self.quote.key.is_some();
            if !enabled { self.quote.offered = None; }
            EnableMenuItem(self.menu,QUOTE_MENU.into(),if enabled { 0 } else { DISABLED });
        }
        let present = GetMenuState(self.menu, SWITCH_ACCOUNT.into(), 0) != u32::MAX;
        if self.account_switch_source().is_some() {
            if !present {
                let title = wide(&super::locale::mnemonic(self.labels.choose_account, 'o'));
                if InsertMenuW(self.menu, STORAGE.into(), 0, SWITCH_ACCOUNT.into(), title.as_ptr()) == 0 {
                    self.error.get_or_insert_with(|| last_error("Publish account choice"));
                }
            }
            EnableMenuItem(self.menu, SWITCH_ACCOUNT.into(), if busy { DISABLED } else { 0 });
        } else if present {
            EnableMenuItem(self.menu, SWITCH_ACCOUNT.into(), DISABLED);
            DeleteMenu(self.menu, SWITCH_ACCOUNT.into(), 0);
        }
        let manage = GetMenuState(self.menu, MANAGE_IMAP.into(), 0) != u32::MAX;
        if self.app.manages_imap_password() {
            if !manage {
                let title = wide(crate::catalog::IMAP_MANAGE);
                if InsertMenuW(self.menu, STORAGE.into(), 0, MANAGE_IMAP.into(), title.as_ptr()) == 0 {
                    self.error.get_or_insert_with(|| last_error("Publish IMAP settings"));
                }
            }
            EnableMenuItem(self.menu, MANAGE_IMAP.into(), if busy { DISABLED } else { 0 });
        } else if manage {
            DeleteMenu(self.menu, MANAGE_IMAP.into(), 0);
        }
        self.startup_menu.enable(self.menu, self.app.startup_folder_available());
        self.sync_order_menu();
        for (id, enabled) in [
            (CHOOSE, self.can_pick(source::Pick::Maildir)),
            (REFRESH, self.can_refresh(busy)),
            (PREVIOUS_PAGE, self.app.has_display_page(false)),
            (NEXT_PAGE, self.app.has_display_page(true)),
        ] {
            EnableMenuItem(self.mail, id as u32, if enabled { 0 } else { DISABLED });
        }
    }
    pub(super) fn header_key(&self) -> Option<crate::reader_load::ReadRequest> {
        self.app.reader_header_key()
    }
    unsafe fn subject_host(&self,h:Hwnd)->bool {
        self.show_title && h == (if self.show_sender { self.subject } else { self.sender })
            && offered(h) && GetWindowLongPtrW(self.root,-16) as u32 & WS_DISABLED == 0
    }
    pub(super) unsafe fn subject_offer(&self,h:Hwnd)->Option<super::subject::Offer> {
        if !self.subject_host(h) || GetActiveWindow()!=self.root { return None; }
        let visit=self.app.drawn_reader_visit()?;
        if self.painted_header!=Some(Some(visit.key)) { return None; }
        let row=self.app.messages.iter().find(|r|r.0==visit.key.id)?;
        let text=self.app.heading_for(row, self.labels.no_subject).into_owned();
        super::subject::caption_matches(h,&text).then_some(super::subject::Offer {visit,host:h,text})
    }
    pub(super) fn matches_detail_visit(&self, visit:&crate::reader_navigation::ReaderVisit) -> bool {
        self.app.drawn_reader_visit().as_ref() == Some(visit)
    }
    pub(super) unsafe fn subject_headers(&self, offer:&super::subject::Offer) -> Option<participants::Details> {
        let now = self.subject_offer(offer.host)?;
        if now.visit != offer.visit || now.text != offer.text { return None; }
        participants::Details::headers(&self.app, &offer.visit, &self.labels)
    }
    pub(super) unsafe fn subject_text(&self,offer:&super::subject::Offer)->Option<String> {
        if !self.subject_host(offer.host) || self.painted_header!=Some(Some(offer.visit.key)) { return None; }
        let text=self.app.reader_subject_for_copy(&offer.visit,self.labels.no_subject)?;
        (text==offer.text && super::subject::caption_matches(offer.host,&text)).then_some(text)
    }
    unsafe fn sender_card_visit(&self) -> Option<crate::reader_navigation::ReaderVisit> {
        const DISABLED: u32 = 0x0800_0000;
        let visit = self.app.drawn_reader_visit()?;
        (GetActiveWindow() == self.root && self.painted_header == Some(Some(visit.key)) && self.show_sender
            && GetWindowLongPtrW(self.sender, -16) as u32 & (WS_VISIBLE | DISABLED) == WS_VISIBLE
            && GetWindowLongPtrW(self.root, -16) as u32 & DISABLED == 0).then_some(visit)
    }
    pub(super) unsafe fn sender_compose(&self, menu: &participants::SenderMenu)
        -> Option<(crate::draft::DraftTarget, crate::draft::DraftSession)> {
        if self.sender_card_visit()? != menu.visit { return None; }
        Some((self.app.draft_target(), self.app.sender_draft(menu.visit.key, &menu.offered)?))
    }
    pub(super) unsafe fn sender_copy(&self, menu: &participants::SenderMenu, copy: crate::reader_envelope::SenderCopy)
        -> Option<String> {
        if self.sender_card_visit()? != menu.visit { return None; }
        self.app.sender_copy(menu.visit.key, menu.offer(), copy)
    }
    pub(super) fn take_modal(&mut self) -> Option<Modal> {
        self.modal.take()
    }
    #[cfg(test)]
    pub(super) unsafe fn reserve_source_for_fixture(&mut self) {
        self.actions.reserve_without_worker();
        self.mail_status();
    }
    fn account_switch_source(&self) -> Option<crate::store::AccountSwitchSource> {
        self.app.account_switch_source()
    }
    pub(super) fn maildir_picker_origin(&self) -> Option<crate::store::MaildirPickerOrigin> {
        self.app.maildir_picker_origin()
    }
    pub(super) fn maildir_picker_current(&self, origin: &crate::store::MaildirPickerOrigin) -> Result<bool, &'static str> {
        self.app.maildir_picker_current(origin)
    }
    // Filesystem state is sampled only on explicit admission before the picker.
    // A menu repaint must neither follow a replacement nor arm recovery.
    pub(super) fn account_picker_origin(&self) -> Option<crate::store::AccountPickerOrigin> {
        self.app.account_picker_origin()
    }
    pub(super) unsafe fn can_pick(&self, request: source::Pick) -> bool {
        !self.actions.busy() && match request {
            // The Maildir writer may create a missing profile, or validate one
            // already admitted in this window. Never offer it an occupied, rejected file.
            source::Pick::Maildir => self.source_menus != SourceMenus::Withdrawn && (self.app.profile_missing || self.app.store.is_some()),
            // The shell dialog pumps messages. Recheck the actual Welcome button, not
            // just its generation, before launching and before accepting its result.
            source::Pick::Manage { visit } => self.app.manages_imap_password() && self.app.reader_generation == visit
                && offered(self.root) && self.source_menus != SourceMenus::Withdrawn
                && GetMenuState(self.menu, MANAGE_IMAP.into(), 0) & DISABLED == 0,
            source::Pick::Imap { visit } => self.app.offers_imap_setup()
                && self.app.reader_generation == visit && offered(self.root)
                && super::IsChild(self.root, self.add_imap) != 0 && offered(self.add_imap),
            source::Pick::ExistingAccount { visit } => self.app.can_choose_initial_account()
                && self.app.reader_generation == visit && offered(self.root)
                && super::IsChild(self.root, self.open_account) != 0 && offered(self.open_account),
            source::Pick::SwitchAccount { visit, .. } => self.source_menus != SourceMenus::Withdrawn && self.app.reader_generation == visit && self.account_switch_source().is_some(),
        }
    }
    pub(super) unsafe fn setup_imap(&mut self, origin: &crate::store::MaildirPickerOrigin,
        entry: crate::store::login::Entry) -> Result<bool, String> {
        let setup = match entry {
            crate::store::login::Entry::Preauth(setup) => setup,
            crate::store::login::Entry::Password(change) => {
                let job = self.app.sign_in_job(origin, change)?;
                if self.actions.sign_in(job)? {
                    self.mail_status();
                    self.publish_status(self.app.status.localized(&self.labels.empty));
                }
                return Ok(false);
            }
        };
        let Some(next) = self.app.stage_imap_setup(origin, setup)? else { return Ok(false); };
        self.publish_account(next, None).map(|()| true)
    }

    pub(super) unsafe fn picked_account(&mut self, choice: Result<Option<std::path::PathBuf>, String>) -> Result<bool, String> {
        let Some(path) = choice? else { return Ok(false); };
        let next = self.app.open_existing_account(&path)?;
        self.publish_account(next, None).map(|()| true)
    }

    pub(super) unsafe fn picked_another(&mut self, expected: &crate::store::AccountPickerOrigin,
        choice: Result<Option<std::path::PathBuf>,String>) -> Result<bool,String> {
        let Some(path) = choice? else { return Ok(false); };
        let Some(next) = self.app.open_picked_account(expected, &path)? else { return Ok(false); };
        self.publish_account(next, Some(expected)).map(|()| true)
    }

    unsafe fn stage_source_commands(&self, app:&App) -> Result<(MenuBar,MenuParts,NewButton),String> {
        let (bar,parts) = menus(&self.labels,true,app)?;
        let retry = NewButton(control(self.root,"BUTTON",OPEN_MAILBOX,CHOOSE,WS_TABSTOP | BS_MULTILINE)?);
        let font = SendMessageW(self.open_mailbox,0x31,0,0); // WM_GETFONT
        SendMessageW(retry.0,WM_SETFONT,font as usize,0);
        if SetWindowPos(retry.0,self.open_mailbox,0,0,0,0,0x1 | 0x2 | SWP_NOACTIVATE) == 0 {
            return Err(last_error("Place account action"));
        }
        Ok((bar,parts,retry))
    }
    unsafe fn install_source_commands(&mut self,(bar,parts,mut retry):(MenuBar,MenuParts,NewButton)) -> Result<(),String> {
        bar.attach(self.root)?; // no fallible native ownership transfer after this
        (self.mail,self.menu,self.preview_menu,self.date_menu,self.order_menu,self.quote,self.startup_menu) = parts;
        self.source_menus = SourceMenus::Bound;
        self.order_fields = None;
        std::mem::swap(&mut self.open_mailbox,&mut retry.0);
        drop(retry); // old child no longer borrows its image list
        self.welcome_icons.primary_replaced();
        let appearance = self.rows.borrow().appearance;
        CheckMenuItem(self.menu,SHOW_NAMES.into(),if appearance.show_correspondent_names {8} else {0});
        CheckMenuItem(self.menu,SENDER_FIRST.into(),if appearance.sender_first {8} else {0});
        check_radio(self.preview_menu,PREVIEW_0,PREVIEW_6,appearance.preview_lines.get());
        check_radio(self.date_menu,DATE_CONTEXT,DATE_ISO,appearance.date_format.index());
        self.worker_action = None;
        self.worker_toggle = false;
        for id in [SERVICE, RETRY, RECHECK] { EnableMenuItem(self.menu, id.into(), DISABLED); }
        CheckMenuItem(self.menu, SERVICE.into(), 0);
        ModifyMenuW(self.menu, SERVICE_STATUS.into(), DISABLED, SERVICE_STATUS.into(), wide(self.labels.pane(PaneLabel::Checking)).as_ptr());
        self.label_source_button();
        Ok(())
    }

    unsafe fn publish_account(&mut self, mut next: App, expected: Option<&crate::store::AccountPickerOrigin>) -> Result<(), String> {
        let target = next.account_switch_source().ok_or(crate::store::SOURCE_CHANGED)?;
        let (order_key, order_error) = Self::restore_inbox_prefs(&mut next, &self.labels, self.rows.borrow().appearance.show_correspondent_names);
        let commands = self.stage_source_commands(&next)?;
        let reader = if expected.is_some() { Some(body::Bodies::for_switch(self.root,next.profile.clone())?) } else { None };
        let owner = GetWindowLongPtrW(self.root, GWLP_USERDATA);
        let feed_position = self.feed_position();
        let (rail,chooser) = (self.folders.rail(),self.folders.chooser());
        let old_folder_positions = [(rail, LB_SETCURSEL, SendMessageW(rail,LB_GETCURSEL,0,0)),
            (rail,LB_SETTOPINDEX,SendMessageW(rail,LB_GETTOPINDEX,0,0)),
            (chooser,CB_SETCURSEL,SendMessageW(chooser,CB_GETCURSEL,0,0)),
            (chooser,CB_SETTOPINDEX,SendMessageW(chooser,CB_GETTOPINDEX,0,0))];
        let original = std::mem::replace(&mut self.app, next);
        // Stage only the folder and feed projections. The old reader, request,
        // focus, status and scroll/caret stay live until both sources are rechecked.
        let staged = self.refresh_folders().and_then(|_| self.rows.borrow_mut().populate(self.feed,&self.app.messages,None))
            .and_then(|_| {
                if owner == 0 || GetWindowLongPtrW(self.root,GWLP_USERDATA) != owner
                    || expected.is_some_and(|source| !original.picker_origin_current(source))
                    || !self.app.switch_target_current(&target) {
                    Err(String::from(crate::store::SOURCE_CHANGED))
                } else {
                    if reader.is_none() { self.bodies.bind_first_profile(&self.app.profile)?; }
                    if let Err(error) = self.install_source_commands(commands) {
                        if reader.is_none() {
                            self.bodies.bind_first_profile(&original.profile).map_err(|e| format!("{error} {e}"))?;
                        }
                        return Err(error);
                    }
                    Ok(())
                }
            });
        if let Err(error) = staged {
            self.app = original;
            if owner == 0 || GetWindowLongPtrW(self.root,GWLP_USERDATA) != owner { return Err(error); }
            let folders = self.refresh_folders();
            for (hwnd,msg,pos) in old_folder_positions {
                if pos >= 0 || matches!(msg, LB_SETCURSEL | CB_SETCURSEL) {
                    SendMessageW(hwnd,msg,pos as usize,0); // -1 restores an unselected list
                }
            }
            let rows = self.reproject_feed(feed_position);
            return Err(match folders.and(rows) { Ok(()) => error, Err(other) => format!("{error} {other}") });
        }
        if let Some(reader) = reader { self.bodies = reader; }
        self.loading = false;
        self.order_key = order_key;
        self.clear_sort_notice();
        self.notice_text = None;
        self.error = order_error;
        self.single = SinglePane::Feed;
        self.painted_header = None;
        self.refresh_reader();
        self.mail_status();
        self.layout();
        // The chooser caller decides whether input still belongs to this window.
        Ok(())
    }
    pub(super) unsafe fn picked(&mut self, choice: Result<Option<std::path::PathBuf>, String>) {
        let result = choice.and_then(|path| match path {
            Some(path) => self.actions.choose(&self.app, path),
            None => Ok(false),
        });
        self.source_started(result);
    }
    unsafe fn source_started(&mut self, result: Result<bool, String>) {
        match result {
            Ok(true) => {
                self.mail_status();
                if self.app.profile_missing || self.app.maildir_first_scan_pending() { self.publish_status(self.app.status.localized(&self.labels.empty)); }
            }
            Err(e) => self.error = Some(e),
            _ => {}
        }
    }
    unsafe fn complete(&mut self, token: usize) {
        let reply = match self.actions.finish(token) {
            Some(source::Reply::SignIn(receipt)) => {
                self.mail_status();
                self.publish_status(self.app.status.localized(&self.labels.empty));
                match self.app.finish_sign_in(receipt) {
                    Ok(crate::store::login::Applied::New(next)) => {
                        if let Err(e) = self.publish_account(next, None) { self.error = Some(e); }
                        else if GetActiveWindow() == self.root && GetFocus() == self.root { SetFocus(self.focus_target()); }
                    }
                    Ok(crate::store::login::Applied::Message(note)) => self.publish_status(note),
                    Ok(crate::store::login::Applied::Retired) => {}
                    Err(e) => self.error = Some(e),
                }
                return;
            }
            reply => reply,
        };
        if let Some(source::Reply::Refresh(receipt)) = reply {
            let crate::sync::desktop::Receipt { owner, result, retry } = receipt;
            let restore_focus = (self.app.profile_missing || self.app.maildir_first_scan_pending()) && GetFocus() == self.root;
            // Even a failed first scan can offer Retry, but only on its own file.
            let setup_failure = result.as_ref().err()
                .filter(|e| retry || (self.app.profile_missing && e.maildir_registered))
                .map(|e| e.message.clone());
            let notice = match result {
                Ok(note) => note,
                Err(failure) => {
                    let e = failure.message;
                    if setup_failure.is_none() {
                        let error = match self.refresh_dates() { Ok(()) => e, Err(labels) => format!("{e} {labels}") };
                        if self.app.maildir_first_scan_pending() {
                            self.app.set_notice(error.clone());
                            self.refresh_notice();
                            self.layout();
                        } else {
                            self.publish_status(self.app.status.localized(&self.labels.empty));
                        }
                        self.error = Some(error);
                        self.mail_status();
                        if restore_focus { SetFocus(self.open_mailbox); }
                        return;
                    }
                    self.error = Some(e);
                    None
                }
            };
            self.reload_view(notice, setup_failure, restore_focus, None, |app, _| app.publish_refresh(owner.as_ref()));
            if self.error.is_some() {
                self.mail_status();
                self.publish_status(self.app.status.localized(&self.labels.empty));
            }
        }
    }
    #[cfg(test)]
    pub(super) unsafe fn reload_published_profile(&mut self) {
        self.reload_view(None,None,true,None,|app,_| Ok(app.reload_comparing_rows(true)));
    }
    unsafe fn recover_source_commands(&mut self) {
        if let Err(error) = self.stage_source_commands(&self.app).and_then(|parts| self.install_source_commands(parts)) {
            self.error.get_or_insert(error);
        }
    }
    unsafe fn reload_view(&mut self, notice: Option<String>, setup_failure: Option<String>, restore_focus: bool,
        sort_primary: Option<String>, reload: impl FnOnce(&mut App, Option<i64>) -> Result<crate::FeedChange, String>) {
        let row_at = |index: isize| usize::try_from(index).ok()
            .and_then(|i| self.app.messages.get(i)).map(|row| row.0);
        let cursor = SendMessageW(self.feed, LB_GETCURSEL, 0, 0);
        let highlighted = row_at(cursor);
        let visible_caret = highlighted.is_some() && GetActiveWindow() == self.root && offered(self.feed)
            && feed_input::focused_row_bounds(self.feed, cursor as usize)
                .is_some_and(|(row, client)| row.bottom > client.top && row.top < client.bottom);
        let top = SendMessageW(self.feed, LB_GETTOPINDEX, 0, 0);
        // A list already at the top should show arrivals there.
        let anchor = if top > 0 { row_at(top) } else { None };
        let was_pending = self.app.maildir_first_scan_pending();
        let had_store = self.app.store.is_some();
        let mut change = match reload(&mut self.app, highlighted) {
            Ok(change) => change,
            Err(error) => { self.error = Some(error); return; }
        };
        if self.source_menus == SourceMenus::Withdrawn
            || (change == crate::FeedChange::OtherMailbox && (had_store || self.app.store.is_some())) {
            // The model already accepted a different source. Old native actions
            // must stay withdrawn even when their replacement cannot be staged.
            self.source_menus = SourceMenus::Withdrawn;
            self.quote.key = None;
            self.quote.offered = None;
            self.quote.style = QuoteStyle::default(); // no inheritance if native menu staging itself fails
            self.worker_action = None;
            self.worker_toggle = false;
            self.recover_source_commands();
        }
        // A newly admitted Maildir/replacement cannot inherit the prior account's
        // check or write key. A failed preference read never blocks mailbox recovery.
        if change == crate::FeedChange::OtherMailbox || self.order_key.is_none() || !Self::has_feed(&self.app) {
            let before = self.app.inbox_sort();
            let (key, error) = if change == crate::FeedChange::OtherMailbox {
                Self::restore_inbox_prefs(&mut self.app, &self.labels, self.rows.borrow().appearance.show_correspondent_names)
            } else { Self::restore_order(&mut self.app) };
            self.order_key = key;
            if let Some(error) = error { self.error.get_or_insert(error); }
            if before != self.app.inbox_sort() && change == crate::FeedChange::Unchanged {
                change = crate::FeedChange::SameFolder;
            }
        }
        self.clear_sort_notice(); // A new publication never inherits the former sort's confirmation.
        self.notice_text = notice;
        self.bodies.cancel();
        self.loading = false;
        if self.app.maildir_first_scan_pending() {
            if let Some(error) = setup_failure { self.app.set_notice(error); }
        }
        if self.app.maildir_first_scan_pending() != was_pending { self.label_source_button(); }
        if let Some(id) = self.app.message_id {
            let before = self.app.flag_page_generation();
            self.request_reader(id);
            if before != self.app.flag_page_generation() && change == crate::FeedChange::Unchanged {
                change = crate::FeedChange::SameFolder;
            }
        }
        // Reordering the same folder is not a dismissal of an existing notice.
        // Reader re-admission above normally clears it; newer errors/empty states take precedence.
        if let Some(prior) = sort_primary {
            if self.app.status.is_empty() { self.app.set_notice(prior); }
        }
        if self.app.message_id.is_none() {
            self.single = SinglePane::Feed;
        }
        let rail = self.folders.rail();
        let count = self.app.folders.len() as isize;
        let folders = if change.keeps_folder_rows() && GetWindowLongPtrW(rail, GWLP_USERDATA) != 0
            && SendMessageW(rail, LB_GETCOUNT, 0, 0) == count
            && SendMessageW(self.folders.chooser(), CB_GETCOUNT, 0, 0) == count {
            if self.folder_descriptions.blocked() { self.retire_folder_options(); }
            if SendMessageW(self.folders.chooser(),CB_GETDROPPEDSTATE,0,0)!=0 { self.describe_folder_options(false); }
            Ok(()) // Both native index maps are current; keep the in-progress choice.
        } else { self.refresh_folders() };
        // Rebind the feed independently even if folder controls failed.
        let refresh = if change == crate::FeedChange::Unchanged && SendMessageW(self.feed, LB_GETCOUNT, 0, 0) == self.app.messages.len() as isize {
            // Existing native selection can differ from the open message. Keep it,
            // the top row, and the list's activation binding on an unchanged page.
            if self.app.message_id.is_none() { self.refresh_reader(); }
            self.refresh_dates()
        } else {
            let highlight = change.position(&self.app.messages, highlighted);
            let feed = self.refresh_feed(highlight.map(|i| self.app.messages[i].0));
            if feed.is_ok() && change.keeps_folder() {
                let anchor = if top == 0 { Some(0) } else { change.position(&self.app.messages, anchor) };
                if let Some(mut first) = anchor {
                    // Keep the normal viewport unless it would hide the surviving,
                    // previously visible keyboard caret. Never scroll for the open reader.
                    if let Some(i) = highlight.filter(|_| visible_caret && GetActiveWindow() == self.root && offered(self.feed)) {
                        if let Some((row, client)) = feed_input::focused_row_bounds(self.feed, i) {
                            let h = (row.bottom - row.top) as usize;
                            let height = (client.bottom - client.top) as usize;
                            if i < first { first = i; }
                            else if i - first >= height.div_ceil(h) { first = i + 1 - (height / h).max(1); }
                        }
                    }
                    SendMessageW(self.feed, LB_SETTOPINDEX, first, 0);
                }
            }
            feed
        };
        if let Err(e) = folders.and(refresh) {
            self.error.get_or_insert(e);
        }
        self.mail_status();
        self.layout();
        if restore_focus {
            if self.app.maildir_first_scan_pending() && offered(self.open_mailbox) { SetFocus(self.open_mailbox); } else { self.focus(); }
        }
    }
    pub(super) fn retire(&self) {
        self.folder_descriptions.clear();
        self.bodies.retire();
        self.actions.retire()
    }
    pub(super) fn take_error(&mut self) -> Option<String> {
        self.error.take()
    }
    unsafe fn accept_body(&mut self, cookie: usize) {
        let (body, images) = self.bodies.take(cookie);
        if let Some(scene) = body {
            let key = scene.request;
            let source = scene.source.clone();
            if self.app.finish_reader(scene) {
                self.loading = false;
                let candidate = source.and_then(|file| ImportedBody::capture(&self.app, file));
                self.publish_reader(candidate);
                if self.imported_body.is_none() { self.bodies.abandon_paint(key); }
                self.layout();
            } else {
                self.bodies.abandon_paint(key);
            }
        } else if let Some(batch) = images {
            let Some(generation) = self.imported_body.as_ref().and_then(|body| body.painted) else { return };
            if self.image_source_current(generation, &batch) {
                self.inline_job = super::reader::images::Job::new(&self.reader, generation, &self.app.reader, batch);
            }
        }
    }

    pub(super) fn take_images(&mut self) -> Option<super::reader::images::Job> {
        self.inline_job.take()
    }

    pub(super) fn image_source_current(&self, generation: u64, batch: &crate::reader_load::CidResult) -> bool {
        self.reader.image_generation() == generation
            && self.imported_body.as_ref().is_some_and(|body| {
                body.painted == Some(generation) && body.visit.key == batch.request
                    && std::sync::Arc::ptr_eq(&body.source, &batch.source)
                    && body.matches(&self.app) && self.app.accepts_inline_batch(batch)
            })
    }

    pub(super) unsafe fn restore_image_text(&mut self, generation: u64) {
        if self.reader.image_generation() != generation { return; }
        // Never rely on a second import clearing a partially modified child.
        // Retire that child even when the OS has no resources for another.
        let next = ReaderControl::new(self.root, READER);
        self.reader.retire_failed_import();
        match next {
            Ok(replacement) => self.reader = replacement,
            Err(error) => {
                self.imported_body = None;
                self.error = Some(error);
                return;
            }
        }
        self.refresh_font();
        self.refresh_reader();
        self.layout();
    }
    pub(super) unsafe fn menu_command(&self, handle: isize, position: usize) -> Option<u16> {
        if ![self.mail,self.menu,self.preview_menu,self.date_menu,self.order_menu].contains(&handle)
            || GetWindowLongPtrW(self.root,-16) as u32 & WS_DISABLED != 0 { return None; }
        let pos = i32::try_from(position).ok()?;
        if GetMenuState(handle,pos as u32,0x400) & (DISABLED | POPUP | 0x800) != 0 { return None; }
        u16::try_from(GetMenuItemID(handle,pos)).ok().filter(|&id| id != 0)
    }

    pub(super) unsafe fn retry_from(&self, child:Hwnd) -> Option<crate::sync::FirstMaildirScan> {
        if self.source_menus == SourceMenus::Withdrawn || child != self.open_mailbox || !offered(child) || self.actions.busy()
            || GetWindowLongPtrW(self.root,-16) as u32 & WS_DISABLED != 0 { return None; }
        self.app.first_scan_target()
    }

    pub(super) unsafe fn menu_input(&self,m:u32,w:usize,l:isize) -> Option<(u32,usize,isize)> {
        // A modal disables its owner but continues pumping the owner's queue.
        // Ignore late button/menu activation and accelerators there, not child
        // selection/focus notifications, paint, or a background completion.
        // Check positional commands before translating the HMENU. Do not initialize a
        // popup under the dialog either: initialization can read preferences and arm choices.
        if (matches!(m, WM_INITMENUPOPUP | 0x126)
            || m == WM_COMMAND && (w >> 16 == 0 || (l == 0 && w >> 16 == 1)))
            && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED != 0 { return None; }
        // A receipt-less posted command/popup from the former account must not
        // query or scan this one. Fresh Menu/AT actions carry the actual HMENU;
        // Ctrl accelerators carry notification 1, real buttons their own HWND.
        if self.source_menus == SourceMenus::Withdrawn && (matches!(m, WM_INITMENUPOPUP | 0x126)
            || m == WM_COMMAND && (l == 0 && w >> 16 == 0 || w as u16 == CHOOSE)) { return None; }
        if m == 0x126 && l != self.startup_menu.handle && l != self.quote.handle {
            let id = self.menu_command(l,w)?;
            Some((WM_COMMAND,usize::from(id),0))
        } else if self.source_menus != SourceMenus::Original && ((m == WM_COMMAND && l == 0 && w >> 16 == 0)
            || (m == WM_INITMENUPOPUP && ![self.mail,self.menu,self.preview_menu,self.date_menu,
                self.order_menu,self.quote.handle,self.startup_menu.handle].contains(&(w as isize)))) { None }
        else { Some((m,w,l)) }
    }

    pub(super) unsafe fn message(
        &mut self,
        m: u32,
        w: usize,
        l: isize,
        palette: Theme,
    ) -> Option<isize> {
        if m == 0x113 && w == SORT_NOTICE_TIMER { // WM_TIMER, owned by this HWND
            self.expire_sort_notice(Instant::now());
            return Some(0);
        }
        if m == 0x212 && self.source_menus == SourceMenus::Withdrawn { // WM_EXITMENULOOP: natural retry, never a scan
            let focus = GetFocus();
            self.recover_source_commands();
            self.mail_status();
            self.refresh_notice();
            self.layout();
            if self.source_menus == SourceMenus::Bound && focus == self.root && GetActiveWindow() == self.root
                && GetFocus() == self.root { self.focus(); }
            return Some(0);
        }
        let (m,w,l) = self.menu_input(m,w,l)?;
        // Recover a retained worker result if the native message queue was full.
        if matches!(m, 0x7 | WM_SIZE | WM_COMMAND | WM_INITMENUPOPUP | 0xf) {
            if let Some(cookie) = self.bodies.missed_wake() {
                self.accept_body(cookie);
            }
        }
        // WM_SETTINGCHANGE includes the OS display-language preference. Most
        // such broadcasts leave the resolved catalog unchanged.
        if m == 0x001a {
            let labels = Catalogs::current();
            if labels != self.labels {
                self.refresh_labels(labels); // already reprojects the dates
            } else {
                self.refresh_clock(&mut rows::Dates::now()); // Regional clock/calendar can change without a UI language change.
            }
        } else if m == 0x001e { // WM_TIMECHANGE (including a changed time zone)
            self.refresh_clock(&mut rows::Dates::now());
            return Some(0);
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
                self.folders.rail(),
                self.feed,
                self.reader.hwnd(),
                self.folders.chooser(),
                self.compose,
                self.open_mailbox,
                self.open_account,
                self.add_imap,
                self.subject,
                self.sender,
                self.reply.hwnd(),
                self.forward.hwnd(),
                self.recipients.name,
                self.recipients.count,
                self.date.hwnd(),
                self.notice,
                self.status,
            ] {
                InvalidateRect(child, ptr::null(), 1);
            }
            return None;
        }
        match m {
            0x007b if self.subject_host(w as Hwnd) => {
                let offer=self.subject_offer(w as Hwnd)?;
                let point=participants::context_point(offer.host,l,self.rtl)?;
                self.modal=Some(Modal::SubjectMenu(super::subject::Menu { offer,point,labels:[self.labels.copy_action,self.labels.headers[0]],rtl:self.rtl }));
            }
            0x007b if w as Hwnd == self.sender || (w as Hwnd == self.sender_address && self.show_address) => {
                let visit = self.sender_card_visit()?;
                let participant = self.app.sender_offer(visit.key)?;
                self.modal = participants::SenderMenu::new(visit, participant,
                    self.labels.sender_actions, self.sender, l, self.rtl).map(Modal::SenderMenu);
            }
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
            feed_input::ACTIVATE if self.split && feed_input::is_current(self.folders.rail(), w, l) => self.select_folder(w),
            feed_input::ACTIVATE if feed_input::is_current(self.feed, w, l) => self.select_message(w),
            body::READY => self.accept_body(w),
            source::COMPLETED => self.complete(w),
            WM_INITMENUPOPUP if w as isize == self.menu => {
                self.prepare_startup_menu();
                self.menu_status();
            }
            WM_INITMENUPOPUP if self.quote.handle != 0 && w as isize == self.quote.handle && !self.actions.busy() => {
                if let Err(e) = self.quote.reread(&self.app,true) { self.error.get_or_insert(e); }
            }
            0x126 if l != 0 && l == self.quote.handle => {
                if let Err(e) = self.choose_quote_style(w,prefs::save_quote_style) { self.error.get_or_insert(e); }
            }
            WM_INITMENUPOPUP if w as isize == self.startup_menu.handle => {
                if let Err(error) = self.startup_menu.present(&mut self.app, &self.labels) {
                    self.startup_menu.dismiss_failure(self.menu);
                    self.error = Some(error);
                }
            }
            0x126 if l == self.startup_menu.handle => {
                // WM_MENUCOMMAND: unlike WM_COMMAND, an old popup cannot retarget a new folder.
                if let Err(error) = self.startup_menu.choose(&mut self.app, self.menu, l, w, prefs::save_startup_folder) {
                    self.error = Some(error);
                }
            }
            WM_INITMENUPOPUP if w as isize == self.mail => {
                if let Some(token) = self.actions.ready_token() {
                    self.complete(token);
                }
                self.mail_status();
            }
            WM_COMMAND => match ((w & 0xffff) as u16, (w >> 16) as u16, l) {
                (REPLY, 0, h) if self.reply.accepts(h, self.app.drawn_reply_visit().as_ref()) && offered(h)
                    && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED == 0 => {
                    if let Err(e) = self.quote.reread(&self.app,false) {
                        self.error.get_or_insert(e);
                        self.app.reply = None;
                        self.layout();
                        return Some(0);
                    }
                    if let Some(e) = self.quote.error.take() { self.error.get_or_insert(e); }
                    if let Some(seed) = self.app.drawn_reply().and_then(|drawn| {
                        let ids = super::locale::preferred_ids();
                        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
                        self.app.reply_draft_styled(drawn, self.quote.style, &ids, super::quote_date::format)
                    }) {
                        self.modal = Some(Modal::Compose(self.app.draft_target(), Some(seed)));
                    } else {
                        self.app.reply = None;
                        self.layout();
                    }
                }
                (FORWARD, 0, h) if h == self.forward.hwnd() && offered(h)
                    && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED == 0 => {
                    if let Some(visit) = self.app.drawn_forward_visit().filter(|v|
                        self.painted_header == Some(Some(v.key)) && self.forward.accepts(h, Some(v))) {
                        let ids = super::locale::preferred_ids();
                        let ids: Vec<_> = ids.iter().map(String::as_str).collect();
                        if let Some(seed) = self.app.forward_draft(&visit, &ids, super::quote_date::format) {
                            self.modal = Some(Modal::Compose(self.app.draft_target(), Some(seed)));
                        } else {
                            self.denied_forward = Some(visit);
                            self.refresh_notice();
                            self.layout();
                            NotifyWinEvent(0x8019, self.notice, -4, 0); // LIVE_REGION_CHANGED, OBJID_CLIENT
                        }
                    }
                }
                (SUBJECT, 0, h) if h == self.subject && self.subject_host(h) => { SetFocus(h); }
                (SENDER, 0, h) if h == self.sender => {
                    if let Some(key) = self.header_key() {
                        self.modal =
                            participants::Details::for_selection(&self.app, key, &self.labels)
                                .map(Modal::Participants);
                    }
                }
                (RAIL, LBN_SELCHANGE, h) if h == self.folders.rail() && GetWindowLongPtrW(h, GWLP_USERDATA) != 0 => {
                    if let Some(idx) = self.folders.selected().filter(|&i|
                        self.app.folders.get(i).is_some_and(|row| Some(row.id) != self.app.folder_id)) {
                        self.select_folder(idx);
                    }
                }
                (FOLDERS, 7, h) if h == self.folders.chooser() => { self.describe_folder_options(true); } // CBN_DROPDOWN
                (FOLDERS, 8, h) if h == self.folders.chooser() => { self.retire_folder_options(); } // CBN_CLOSEUP
                (FOLDERS, 9, h) if h == self.folders.chooser() => {
                    let style = GetWindowLongPtrW(h, -16) as u32;
                    if style & (WS_VISIBLE | WS_DISABLED) == WS_VISIBLE
                        && self.app.folder_choice_state() == FolderChoiceState::Alternatives
                        && GetWindowLongPtrW(self.folders.rail(), GWLP_USERDATA) != 0
                    {
                        self.select_folder(SendMessageW(h, CB_GETCURSEL, 0, 0) as usize);
                    } else {
                        // A delayed CBN_SELENDOK may carry a staged native choice.
                        // Keep the published folder when this field reappears.
                        self.restore_folder_choice();
                    }
                }
                (FEED, LBN_SELCHANGE, h) if h == self.feed && self.split => {
                    self.select_message(SendMessageW(h, LB_GETCURSEL, 0, 0) as usize)
                }
                (BACK, 0, h) if h == self.back_btn => {
                    self.back();
                }
                (NEW_DRAFT, notify, h) if (h == 0 && matches!(notify, 0 | 1))
                    || (notify == 0 && self.can_click_compose(h)) => {
                    self.modal = Some(Modal::Compose(self.app.draft_target(), None))
                }
                (id @ (ORDER_LATEST..=UNREAD_LAST | SORT_SUBJECT..=SENDER_REVERSE), 0, 0)
                    if self.order_available() && self.order_fields.is_some()
                    && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED == 0
                    && GetMenuState(self.menu, u32::from(ORDER_MENU), 0) & DISABLED == 0
                    && GetMenuState(self.order_menu, u32::from(id), 0) & DISABLED == 0 => {
                    let current = self.app.inbox_sort();
                    let [first,last] = direction_commands(current.field());
                    let next = if id == first || id == last {
                        if !self.app.sort_field_available(current.field()) { return Some(0); }
                        current.with_order(if id == first { DateOrder::LatestFirst } else { DateOrder::EarliestFirst })
                    } else {
                        let Some((i, option)) = self.labels.sort_options.iter().enumerate().find(|(_,o)| field_command(o.field) == id)
                            else { return Some(0) };
                        if !self.order_fields.is_some_and(|(mask, _)| mask & (1 << i) != 0)
                            || !self.app.sort_field_available(option.field) { return Some(0); }
                        current.choose(option.field)
                    };
                    self.change_sort(next, prefs::save_inbox_sort);
                }
                (SHOW_NAMES, 0, 0) => {
                    let old = self.rows.borrow().appearance;
                    let show = !old.show_correspondent_names;
                    self.change_appearance(InboxAppearance { show_correspondent_names: show, ..old },
                        || prefs::save_correspondent_names(show));
                }
                (SENDER_FIRST, 0, 0) => {
                    let old = self.rows.borrow().appearance;
                    let next = !old.sender_first;
                    self.change_appearance(InboxAppearance { sender_first: next, ..old },
                        || prefs::save_sender_first(next));
                }
                (id @ PREVIEW_0..=PREVIEW_6, 0, 0) => {
                    if let Some(lines) = PreviewLines::new((id - PREVIEW_0) as u8) {
                        let old = self.rows.borrow().appearance;
                        self.change_appearance(InboxAppearance { preview_lines: lines, ..old },
                            || prefs::save_preview_lines(lines));
                    }
                }
                (id @ DATE_CONTEXT..=DATE_ISO, 0, 0) => {
                    if let Some(mode) = InboxDateFormat::from_index((id - DATE_CONTEXT) as u8) {
                        let old = self.rows.borrow().appearance;
                        self.change_appearance(InboxAppearance { date_format: mode, ..old },
                            || prefs::save_date_format(mode));
                    }
                }
                (STORAGE, 0, 0) => self.modal = Some(Modal::Storage(self.app.profile.clone())),
                (LOCAL_DRAFTS, 0 | 1, 0) => {
                    self.modal = Some(Modal::Drafts(self.app.draft_target()))
                }
                (CHOOSE, 0, h) if self.can_pick(source::Pick::Maildir)
                    && (h == 0 || (h == self.open_mailbox && self.app.profile_missing)) => {
                    self.modal = Some(Modal::Pick(source::Pick::Maildir))
                }
                (SWITCH_ACCOUNT, 0, 0) if self.modal.is_none() && !self.actions.busy() && self.account_switch_source().is_some()
                    && GetMenuState(self.menu, SWITCH_ACCOUNT.into(), 0) & DISABLED == 0
                    && GetWindowLongPtrW(self.root, -16) as u32 & WS_DISABLED == 0 => {
                    self.modal = Some(Modal::Pick(source::Pick::SwitchAccount {
                        visit: self.app.reader_generation, title: self.labels.choose_account,
                    }));
                }
                (MANAGE_IMAP, 0, 0) if self.modal.is_none() => {
                    let request = source::Pick::Manage { visit: self.app.reader_generation };
                    if self.can_pick(request) { self.modal = Some(Modal::Pick(request)); }
                }
                (ADD_IMAP, 0, h) if h == self.add_imap && self.modal.is_none() => {
                    let request = source::Pick::Imap { visit: self.app.reader_generation };
                    if self.can_pick(request) { self.modal = Some(Modal::Pick(request)); }
                }
                (OPEN_ACCOUNT, 0, h) if h == self.open_account => {
                    let request = source::Pick::ExistingAccount { visit: self.app.reader_generation };
                    if self.can_pick(request) { self.modal = Some(Modal::Pick(request)); }
                }
                (CHOOSE, 0, h) if h == self.open_mailbox => {
                    if let Some(target) = self.retry_from(h) {
                        let result = self.actions.retry(&self.app.profile, target);
                        self.source_started(result);
                    }
                }
                (REFRESH, 0, 0) if self.can_refresh(self.actions.busy()) => {
                    match self.app.foreground_refresh() {
                        Ok(crate::ForegroundRefresh::LocalAccount) => {
                            let focus = GetFocus();
                            self.reload_view(None, None, false, None, |app, _| app.reload_local_account(true));
                            // Rebinding a deleted row can hide the focused control.
                            // Never take focus back from another live control/window.
                            if focus != 0 && super::IsChild(self.root, focus) != 0 && GetActiveWindow() == self.root {
                                let now = GetFocus();
                                let still_offered = GetWindowLongPtrW(focus, -16) as u32 & (WS_VISIBLE | WS_DISABLED) == WS_VISIBLE;
                                if (now == self.root || now == 0) && still_offered {
                                    SetFocus(focus);
                                } else if !still_offered && (now == focus || now == self.root || now == 0) {
                                    self.focus();
                                }
                            }
                        }
                        Ok(crate::ForegroundRefresh::Registered) => {
                            let result = self.app.manual_request()
                                .and_then(|target| self.actions.refresh(&self.app.profile, target));
                            self.source_started(result);
                        }
                        Ok(crate::ForegroundRefresh::Unavailable) => {}
                        Err(error) => self.error = Some(error),
                    }
                }
                (PREVIOUS_PAGE | NEXT_PAGE, 0, 0) => {
                    let advance = w as u16 == NEXT_PAGE;
                    if self.app.has_display_page(advance) {
                        if !self.app.turn_display_page(advance) {
                            // Keep the current reader, pending body and feed binding.
                            // A primary page error supersedes any prior sync summary.
                            self.notice_text = None;
                            self.refresh_notice();
                            self.layout();
                            return Some(0);
                        }
                        self.bodies.cancel();
                        self.loading = false;
                        self.single = SinglePane::Feed;
                        if let Err(e) = self.refresh_feed(None) {
                            self.error = Some(e);
                        }
                        self.mail_status();
                        self.layout();
                        self.focus();
                    }
                }
                (RECHECK, 0, 0) if self.take_worker_action(RECHECK) => {
                    // Retrying a failed settings read never starts a worker.
                    if let Err(e) = service::state(&self.app.profile) {
                        self.error = Some(e);
                    }
                }
                (RETRY, 0, 0) if self.take_worker_action(RETRY) => {
                    if let Err(e) = service::wake(&self.app.profile) {
                        self.error = Some(e);
                    }
                }
                (SERVICE, 0, 0) if self.worker_toggle && GetMenuState(self.menu, SERVICE.into(), 0) & DISABLED == 0 => {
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
                if self.split =>
            {
                let vp = self.viewport();
                let index = if splitters::pointer_message(m) {
                    let Some(index) = self.handles.drag_index(w, vp) else { return Some(0); };
                    index
                } else {
                    if w >= 2 { return Some(0); }
                    w
                };
                let d = if index == 0 {
                    Divider::Folders
                } else {
                    Divider::Feed
                };
                let before = self.pane.remembered_widths();
                match m {
                    splitters::BEGIN_DRAG => {
                        self.finish_pane_drag();
                        self.drag_start = DividerDrag::from_pointer(self.pane, vp, d, l as i32);
                    }
                    splitters::DRAG_TO => {
                        if let Some(drag) = self.drag_start.filter(|drag| drag.divider() == d) {
                            match drag.follow_pointer(&self.pane, vp, l as i32) {
                                Some(next) => self.pane = next,
                                None => self.finish_pane_drag(),
                            }
                        }
                    }
                    splitters::END_DRAG => {
                        if self.drag_start.is_some_and(|drag| drag.divider() == d) { self.finish_pane_drag(); }
                    }
                    _ => {
                        let delta = if m == splitters::SET_TO {
                            let bounds = self.pane.layout(vp, self.single);
                            (l as i32).saturating_sub(if index == 0 {
                                bounds.folder_divider.x
                            } else {
                                bounds.feed_divider.x
                            })
                        } else {
                            l as i32
                        };
                        self.pane.nudge(vp, d, delta);
                        if before != self.pane.remembered_widths() {
                            // An explicit key/AT change supersedes the pointer on this divider.
                            // Finish any other active divider before retiring its stale snapshot.
                            if self.drag_start.is_some_and(|drag| drag.divider() == d) { self.drag_start = None; }
                            self.finish_pane_drag();
                            prefs::save_width(d, prefs::width(&self.pane, d));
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
/// Return disjoint targets in logical order and the remaining metadata area.
fn action_strip(rest: Area, row: i32, density: f32, rtl: bool, visible: [bool; 2]) -> ([Area; 2], Area) {
    let n = i32::from(visible[0]) + i32::from(visible[1]);
    let height = row.clamp(0, rest.height.max(0));
    let reply_only = visible == [true, false];
    let slot = if reply_only {
        height.min(rest.width.max(0)) // preserve the existing Reply-only slot
    } else {
        ((44.0 * density).round() as i32).max(1).min(rest.width.max(0) / (n + 1)).min(height)
    };
    let mut header = rest;
    let areas = visible.map(|show| {
        if !show || slot == 0 { return Area::default(); }
        header.width -= slot;
        let x = if rtl { header.x + header.width } else { let x = header.x; header.x += slot; x };
        Area { x, y: header.y, width: slot, height: if reply_only { slot } else { height } }
    });
    (areas, header)
}

unsafe fn offered(h: Hwnd) -> bool {
    GetWindowLongPtrW(h, -16) as u32 & (WS_VISIBLE | WS_DISABLED) == WS_VISIBLE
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
