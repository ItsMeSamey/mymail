//! Native link notifications contain text ranges, not destinations. Resolve
//! against the still-selected document, and leave copying/dragging untouched.
use super::super::{api::*, locale::Catalogs, Slot};
use super::{
    gestures::{self, Controller},
    links::NativeLink,
    ReaderControl,
};
use crate::reader_link_copy::{LinkCopyOffer, ReaderLinkAction};
use crate::windows::{view::View, participants::clipboard};
use smallthingz_native_ui::mail::pane_labels::PaneLabel;
use std::{
    cell::{Cell, RefCell},
    ptr,
};

#[derive(Default)]
pub(super) struct LinkState {
    ranges: RefCell<Vec<NativeLink>>,
    press: RefCell<Controller>,
    pub(super) generation: Cell<u64>,
    right: RefCell<Controller>,
    serial: Cell<usize>,
    pending: RefCell<Option<(usize, Menu)>>,

}
impl LinkState {
    pub(super) fn clear(&self) -> u64 {
        self.press.borrow_mut().cancel();
        self.right.borrow_mut().cancel();
        self.pending.borrow_mut().take();
        self.generation.set(self.generation.get().wrapping_add(1));
        self.ranges.borrow_mut().clear();
        self.generation.get()
    }
    pub(super) fn replace(&self, generation: u64, ranges: Vec<NativeLink>) -> bool {
        if self.generation.get() != generation { return false; }
        self.ranges.replace(ranges);
        true
    }
}

#[repr(C)]
#[derive(Default, Copy, Clone, PartialEq, Eq)]
struct Range {
    start: i32,
    end: i32,
}
#[repr(C)]
#[derive(Copy, Clone)]
struct Header {
    window: Hwnd,
    id: usize,
    code: u32,
}
#[repr(C, packed(4))]
#[derive(Copy, Clone)]
struct EnLink {
    header: Header,
    message: u32,
    wp: usize,
    lp: isize,
    range: Range,
}
const _: () = assert!(size_of::<EnLink>() == if size_of::<usize>() == 8 { 52 } else { 32 });

#[link(name = "user32")]
unsafe extern "system" {
    fn GetKeyState(key: i32) -> i16;
    fn GetSystemMetricsForDpi(index: i32, dpi: u32) -> i32;
    fn GetCaretPos(point: *mut Point) -> i32;
    fn PostMessageW(h:Hwnd,m:u32,w:usize,l:isize)->i32;
    fn ClientToScreen(window: Hwnd, point: *mut Point) -> i32;
}
const DOWN: u32 = 0x201;
const UP: u32 = 0x202;
const MOVE: u32 = 0x200;
const DOUBLE: u32 = 0x203;
const RIGHT_DOWN:u32=0x204;
const RIGHT_UP:u32=0x205;
pub(in crate::windows) const POINTER_MENU:u32=0x8065;
fn point(p: isize) -> Point {
    Point {
        x: i32::from(p as i16),
        y: i32::from((p >> 16) as i16),
    }
}

unsafe fn selected(hwnd: Hwnd) -> Range {
    let mut range = Range::default();
    SendMessageW(hwnd, 0x434, 0, (&mut range as *mut Range) as isize); // EM_EXGETSEL
    range
}

pub(super) unsafe fn selection_matches(hwnd: Hwnd, link: &NativeLink) -> bool {
    let range = selected(hwnd);
    range.start == link.start && range.end == link.end
}

enum Action {
    Pass,
    Handled,
    Select(Target),
    Link(Target),
}
#[derive(Clone,Copy)]
struct Target {
    hwnd:Hwnd, generation:u64, link:NativeLink, point:Point, selection:Range, keyboard:bool, context:bool,
}
struct Menu {
    target:Target, offer:LinkCopyOffer, open_label:&'static str, copy_labels:[Option<&'static str>;2], rtl:bool,
}
fn modified(key: i32) -> bool {
    unsafe { GetKeyState(key) < 0 }
}

fn input(reader: &ReaderControl, msg: &Msg) -> Action {
    let state = &reader.links;
    let hwnd = reader.hwnd();
    match msg.message {
        DOWN | DOUBLE | RIGHT_DOWN | 0x206 | 0x1f | 0x215 => {
            if matches!(msg.message, DOWN | DOUBLE | RIGHT_DOWN | 0x206) { state.pending.borrow_mut().take(); }
            state.press.borrow_mut().cancel();
            state.right.borrow_mut().cancel();
        }
        MOVE => {
            if state.right.borrow().is_armed() {
                if msg.hwnd != hwnd || msg.w_param & 2 == 0 { state.right.borrow_mut().cancel(); }
                else { unsafe {
                    let dpi=GetDpiForWindow(hwnd).max(96);
                    let p=point(msg.l_param);
                    state.right.borrow_mut().moved(p.x,p.y,GetSystemMetricsForDpi(68,dpi),GetSystemMetricsForDpi(69,dpi));
                } }
            }
            if !state.press.borrow().is_armed() {
                return Action::Pass;
            }
            if msg.hwnd != hwnd || msg.w_param & 1 == 0 {
                state.press.borrow_mut().cancel();
            } else {
                let p = point(msg.l_param);
                unsafe {
                    let dpi = GetDpiForWindow(hwnd).max(96);
                    state.press.borrow_mut().moved(
                        p.x,
                        p.y,
                        GetSystemMetricsForDpi(68, dpi),
                        GetSystemMetricsForDpi(69, dpi),
                    );
                }
            }
        }
        WM_KEYDOWN if msg.hwnd == hwnd && unsafe { GetFocus() } == hwnd => {
            state.press.borrow_mut().cancel();
            let key = msg.w_param;
            let tab = key == 9 && !modified(0x11) && !modified(0x12);
            let enter = key == 0x0d && !modified(0x10) && !modified(0x12);
            let menu = (key == 0x5d || (key == 0x79 && modified(0x10)))
                && !modified(0x11)
                && !modified(0x12);
            if !tab && !enter && !menu {
                return Action::Pass;
            }
            let range = unsafe { selected(hwnd) };
            let links = state.ranges.borrow();
            if tab {
                if let Some(next) =
                    gestures::tab_link(&links, range.start, range.end, modified(0x10)).copied()
                {
                    return Action::Select(Target { hwnd, generation: state.generation.get(), link: next,
                        point: Point::default(), selection: range, keyboard: true, context: false });
                }
            } else if menu || modified(0x11) || range.start != range.end {
                // Ctrl+Enter at a caret, or Enter on an explicitly selected link.
                if let Some(link) = gestures::keyboard_link(&links, range.start, range.end).copied()
                {
                    return if msg.l_param & (1 << 30) != 0 {
                        Action::Handled
                    } else {
                        let mut point = Point::default();
                        if menu { unsafe {
                            GetCaretPos(&mut point);
                            ClientToScreen(hwnd, &mut point);
                        } }
                        Action::Link(Target {hwnd,generation:state.generation.get(),link,point,
                            selection:range,keyboard:true,context:menu})
                    };
                }
            }
        }
        _ => {}
    }
    Action::Pass
}

// Consume only a recognized keyboard gesture. Return ordinary mouse messages
// to RichEdit, so the native caret, clipboard, and text selection keep working.
pub(in super::super) fn dispatch_input(slot: &Slot, root: Hwnd, msg: &Msg) -> bool {
    dispatch_input_with(slot,root,msg,|url| unsafe {clipboard::publish(root,url)})
}
pub(in crate::windows) fn dispatch_input_with(slot:&Slot,root:Hwnd,msg:&Msg,
    write:impl FnOnce(&str)->std::io::Result<()>) -> bool {
    if slot.link_popup.get() || !matches!(
        msg.message,
        DOWN | DOUBLE | RIGHT_DOWN | 0x206 | MOVE | WM_KEYDOWN | 0x1f | 0x215
    ) {
        return false;
    }
    let action = {
        let Ok(view) = slot.view.try_borrow() else {
            return false;
        };
        let Some(view) = view.as_ref() else {
            return false;
        };
        let reader = view.reader_control();
        let action = input(reader, msg);
        // GetKeyState describes the thread queue at this key message. Consume
        // only an actual link shortcut, not normal RichEdit/dialog navigation.
        if msg.message == WM_KEYDOWN && !matches!(action, Action::Pass)
            && [0x01, 0x02, 0x04, 0x05, 0x06].into_iter().any(modified) {
            reader.links.right.borrow_mut().cancel();
            Action::Handled
        } else { action }
    };
    finish_with(slot,root,action,write)
}

unsafe fn notification(reader: &ReaderControl, lp: isize) -> Option<Action> {
    if lp == 0 {
        return None;
    }
    let header = ptr::read_unaligned(lp as *const Header);
    let hwnd = reader.hwnd();
    if header.window != hwnd || header.code != 0x70b {
        return None;
    }
    let event = ptr::read_unaligned(lp as *const EnLink);
    let state = &reader.links;
    if !matches!(event.message,DOWN|UP|RIGHT_DOWN|RIGHT_UP) {
        if event.message == DOUBLE {
            state.press.borrow_mut().cancel();
        }
        return Some(Action::Pass);
    }
    let p = point(event.lp);
    let cp = SendMessageW(hwnd, 0xd7, 0, (&p as *const Point) as isize) as i32;
    let bound = event.range;
    let link = if cp >= bound.start && cp < bound.end {
        gestures::at(&state.ranges.borrow(), cp).copied()
    } else {
        None
    };
    let Some(link) = link else {
        state.press.borrow_mut().cancel();
        state.right.borrow_mut().cancel();
        return Some(Action::Pass);
    };
    if modified(0x10) || modified(0x11) || modified(0x12) {
        state.press.borrow_mut().cancel();
        state.right.borrow_mut().cancel();
        return Some(Action::Pass);
    }
    if event.message == RIGHT_DOWN {
        let range=selected(hwnd);
        state.pending.borrow_mut().take();
        let mut right=state.right.borrow_mut();
        right.cancel();
        if range.start==range.end || (range.start,range.end)==(link.start,link.end) {
            right.press(link.index,p.x,p.y);
        }
        return Some(Action::Pass); // let RichEdit keep its native pointer/caret handling
    }
    if event.message == RIGHT_UP {
        let dpi=GetDpiForWindow(hwnd).max(96);
        let mut right=state.right.borrow_mut();
        right.moved(p.x,p.y,GetSystemMetricsForDpi(68,dpi),GetSystemMetricsForDpi(69,dpi));
        if !right.release(link.index) { return Some(Action::Pass); }
        let selection=selected(hwnd);
        if selection.start!=selection.end && (selection.start,selection.end)!=(link.start,link.end) {
            return Some(Action::Pass); // a selection spanning ordinary text still owns right-click
        }
        let mut point=p;
        if ClientToScreen(hwnd,&mut point)==0 { return Some(Action::Pass); }
        return Some(Action::Link(Target {hwnd,generation:state.generation.get(),link,point,selection,keyboard:false,context:true}));
    }
    if event.message == DOWN {
        state.pending.borrow_mut().take();
        state.press.borrow_mut().press(link.index, p.x, p.y);
        return Some(Action::Pass);
    }
    let range = selected(hwnd);
    let dpi = GetDpiForWindow(hwnd).max(96);
    state.press.borrow_mut().moved(
        p.x,
        p.y,
        GetSystemMetricsForDpi(68, dpi),
        GetSystemMetricsForDpi(69, dpi),
    );
    let selection_ok =
        range.start == range.end || (range.start == link.start && range.end == link.end);
    if state.press.borrow_mut().release(link.index) && selection_ok {
        Some(Action::Link(Target {hwnd,generation:state.generation.get(),link,point:p,
            selection:range,keyboard:false,context:false}))
    } else {
        Some(Action::Pass)
    }
}

pub(in super::super) unsafe fn dispatch_notify(slot: &Slot, root: Hwnd, lp: isize) -> Option<isize> {
    if slot.link_popup.get() { return None; }
    let action = {
        let view=slot.view.try_borrow().ok()?;
        notification(view.as_ref()?.reader_control(),lp)?
    };
    if let Action::Link(target)=action {
        // Menus and local editors must not run a nested loop inside EN_LINK.
        // Leave ordinary left-button/caret handling to RichEdit.
        let Some(menu)=capture(slot,root,target) else {return Some(0)};
        let view=slot.view.try_borrow().ok()?;
        let state=&view.as_ref()?.reader_control().links;
        let ticket=state.serial.get().wrapping_add(1);
        state.serial.set(ticket);
        if PostMessageW(root,POINTER_MENU,ticket,target.hwnd)==0 { return Some(0); }
        state.pending.replace(Some((ticket,menu)));
        Some(if target.context { 1 } else { 0 })
    } else {
        Some(0) // original left-click/caret handling proceeds
    }
}

pub(in super::super) fn dispatch_popup(slot:&Slot,root:Hwnd,ticket:usize,h:Hwnd) {
    dispatch_popup_with(slot,root,ticket,h,|url|unsafe{clipboard::publish(root,url)});
}
pub(in crate::windows) fn dispatch_popup_with(slot:&Slot,root:Hwnd,ticket:usize,h:Hwnd,
    write:impl FnOnce(&str)->std::io::Result<()>) {
    let menu=slot.view.try_borrow().ok().and_then(|v| {
        let state=&v.as_ref()?.reader_control().links;
        let mut pending=state.pending.borrow_mut();
        (pending.as_ref().is_some_and(|(id,m)|*id==ticket && m.target.hwnd==h)).then(||pending.take().unwrap().1)
    });
    if let Some(menu)=menu { popup(slot,root,menu,write); }
}

fn owner(slot:&Slot,root:Hwnd)->bool {
    unsafe { !slot.picking_source.get() && super::super::GetActiveWindow()==root
        && GetWindowLongPtrW(root,GWLP_USERDATA)==slot as *const Slot as isize
        && GetWindowLongPtrW(root,-16) as u32 & 0x0800_0000==0 }
}
fn current(v:&View,t:Target)->bool {
    let reader=v.reader_control();
    let state=&reader.links;
    v.reader_body_current() && reader.hwnd()==t.hwnd && state.generation.get()==t.generation
        && gestures::at(&state.ranges.borrow(),t.link.start)==Some(&t.link)
        && unsafe { GetWindowLongPtrW(t.hwnd,-16) as u32 & (WS_VISIBLE|0x0800_0000)==WS_VISIBLE
            && (!t.keyboard || GetFocus()==t.hwnd) && selected(t.hwnd)==t.selection }
}
fn capture(slot:&Slot,root:Hwnd,target:Target)->Option<Menu> {
    if !owner(slot,root) || slot.link_popup.get() {return None;}
    let v=slot.view.try_borrow().ok()?; let v=v.as_ref()?;
    if !current(v,target) { return None; }
    let (offer,open_label,copy_labels,rtl)=v.reader_link_offer(target.link.index)?;
    Some(Menu { target,offer,open_label,copy_labels,rtl })
}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Choice {Open,CopyAddress,CopyText}
impl Menu {
    unsafe fn choose(&self,root:Hwnd)->Option<Choice> {
        let menu=CreatePopupMenu();
        if menu==0 {return None;}
        let append=|id,text:&str|AppendMenuW(menu,0,id,wide(text).as_ptr())!=0;
        let opened = if self.offer.is_email() {
            // Only the authored path may distinguish mail addresses. Do not turn
            // its literal ampersands into menu access keys or expose URI headers.
            match crate::reader_link_copy::compose_link_caption(self.open_label, &self.offer.target) {
                std::borrow::Cow::Borrowed(compose) => append(1, compose),
                std::borrow::Cow::Owned(caption) => append(1, &caption.replace('&', "&&")),
            }
        } else { append(1, self.open_label) };
        let [address, text] = self.copy_labels;
        let ready = opened && address.is_none_or(|s| append(2, s)) && text.is_none_or(|s| append(3, s));
        let p=self.target.point;
        let choice=if ready { TrackPopupMenuEx(menu,0x102|if self.rtl{0x8008}else{0},p.x,p.y,root,ptr::null()) }else{0};
        DestroyMenu(menu);
        match choice {1=>Some(Choice::Open),2 if address.is_some()=>Some(Choice::CopyAddress),3 if text.is_some()=>Some(Choice::CopyText),_=>None}
    }
}
fn popup(slot:&Slot,root:Hwnd,menu:Menu,write:impl FnOnce(&str)->std::io::Result<()>) {
    let result=run_menu(slot,root,&menu,write);
    if let Err(e)=result {
        if owner(slot,root) { unsafe { MessageBoxW(root,wide(&e.to_string()).as_ptr(),
            wide(Catalogs::current().pane(PaneLabel::Link)).as_ptr(),0x10); } }
    }
}
fn run_menu(slot:&Slot,root:Hwnd,menu:&Menu,write:impl FnOnce(&str)->std::io::Result<()>) -> std::io::Result<()> {
    if !owner(slot,root) || slot.link_popup.get()
        || !slot.view.try_borrow().ok().is_some_and(|v|v.as_ref().is_some_and(|v|current(v,menu.target))) {return Ok(());}
    slot.link_popup.set(true);
    struct Active<'a>(&'a Cell<bool>);
    impl Drop for Active<'_>{fn drop(&mut self){self.0.set(false);}}
    let _active=Active(&slot.link_popup);
    let pick = if menu.target.context {
        let Some(choice) = (unsafe { menu.choose(root) }) else { return Ok(()) };
        choice
    } else { Choice::Open };
    if !owner(slot,root) {return Ok(());}
    match pick {
        Choice::CopyAddress | Choice::CopyText => {
            let text = slot.view.try_borrow().ok().and_then(|v| {
                let v = v.as_ref()?;
                if !current(v,menu.target) { return None; }
                v.copy_reader_link(&menu.offer, pick == Choice::CopyText)
            });
            if let Some(text) = text { write(&text)?; }
        }
        Choice::Open => {
            let action = slot.view.try_borrow().ok().and_then(|v| {
                let v = v.as_ref()?;
                if !current(v,menu.target) { return None; }
                v.reader_link_action(&menu.offer)
            });
            match action {
                Some((ReaderLinkAction::Web(uri), _)) => launch(root, &uri),
                Some((ReaderLinkAction::Compose(seed), profile)) =>
                    super::super::drafts::compose(root, &profile, Some(seed)).map_err(std::io::Error::other)?,
                None => {}
            }
        }
    }
    Ok(())
}
fn finish_with(slot:&Slot,root:Hwnd,act:Action,write:impl FnOnce(&str)->std::io::Result<()>) -> bool {
    match act {
        Action::Pass => false,
        Action::Handled => true,
        Action::Select(mut target) => {
            // RichEdit can notify the host synchronously as the selection changes.
            // Never hold the View borrow through EM_SETSEL or scroll a replacement.
            let owns = |t| owner(slot, root) && !slot.link_popup.get()
                && slot.view.try_borrow().is_ok_and(|v| v.as_ref().is_some_and(|v| current(v, t)));
            if owns(target) {
                let link = target.link;
                unsafe { SendMessageW(target.hwnd, 0xb1, link.start as usize, link.end as isize); }
                target.selection = Range { start: link.start, end: link.end };
                if owns(target) { unsafe { SendMessageW(target.hwnd, 0xb7, 0, 0); } }
            }
            true
        }
        Action::Link(t) => { if let Some(menu)=capture(slot,root,t) {popup(slot,root,menu,write);} true }
    }
}

fn launch(root:Hwnd,uri:&str) {
    if !open_web(root,uri) {
        unsafe {
            MessageBoxW(root, wide("Windows could not open this web link.").as_ptr(),
                wide(Catalogs::current().pane(PaneLabel::Link)).as_ptr(), 0x10);
        }
    }
}
#[cfg(not(test))]
fn open_web(root: Hwnd, uri: &str) -> bool {
    #[link(name = "shell32")]
    unsafe extern "system" {
        fn ShellExecuteW(
            parent: Hwnd,
            operation: *const u16,
            file: *const u16,
            parameters: *const u16,
            dir: *const u16,
            show: i32,
        ) -> isize;
    }
    unsafe {
        let hr = CoInitializeEx(ptr::null_mut(), 6);
        if hr < 0 && hr != 0x80010106u32 as i32 {
            return false;
        }
        let result = ShellExecuteW(
            root,
            wide("open").as_ptr(),
            wide(uri).as_ptr(),
            ptr::null(),
            ptr::null(),
            1,
        );
        if hr >= 0 {
            CoUninitialize();
        }
        result > 32
    }
}
#[cfg(test)]
fn open_web(_root: Hwnd, _uri: &str) -> bool {
    true
} // Never start another program from a test.
