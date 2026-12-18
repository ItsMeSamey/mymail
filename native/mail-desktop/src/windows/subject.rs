//! Copy only the subject offered by the visible reader heading, never body selection.
use super::{api::*, participants, Slot};
use crate::reader_navigation::ReaderVisit;
use std::{io, ptr};

pub(super) struct Offer {
    pub visit: ReaderVisit,
    pub host: Hwnd,
    pub text: String,
}
pub(super) struct Menu {
    pub offer: Offer,
    pub point: Point,
    pub labels: [&'static str; 2],
    pub rtl: bool,
}
#[derive(Debug, PartialEq, Eq)]
pub(super) enum Choice { Copy, Headers }
impl Menu {
    pub(super) unsafe fn chosen(&self, root: Hwnd) -> Option<Choice> {
        let menu = CreatePopupMenu();
        if menu == 0 { return None; }
        let [copy, headers] = self.labels;
        let flags = 0x102 | if self.rtl { 0x8008 } else { 0 }; // RETURNCMD | RIGHTBUTTON; keep native menu init
        let append = |id, text, key| AppendMenuW(menu, 0, id,
            wide(&super::locale::mnemonic(text, key)).as_ptr()) != 0;
        let selected = if append(1, copy, 'c') && append(2, headers, 'h') {
            TrackPopupMenuEx(menu,flags,self.point.x,self.point.y,root,ptr::null())
        } else { 0 };
        DestroyMenu(menu);
        match selected { 1 => Some(Choice::Copy), 2 => Some(Choice::Headers), _ => None }
    }
}

pub(super) unsafe fn caption_matches(h:Hwnd,text:&str) -> bool {
    let n=text.encode_utf16().count();
    if n==0 || SendMessageW(h,0xe,0,0)!=n as isize { return false; } // WM_GETTEXTLENGTH
    let mut buf=vec![0u16;n+1];
    SendMessageW(h,0xd,buf.len(),buf.as_mut_ptr() as isize)==n as isize
        && text.encode_utf16().eq(buf[..n].iter().copied())
}

pub(super) unsafe fn publish(slot:&Slot, root:Hwnd, offer:&Offer,
    write:impl FnOnce(Hwnd,&str)->io::Result<()>) -> io::Result<()> {
    if slot.picking_source.get() || GetWindowLongPtrW(root,GWLP_USERDATA)!=slot as *const Slot as isize
        || super::GetActiveWindow()!=root { return Ok(()); }
    let text=slot.view.try_borrow().ok().and_then(|v|v.as_ref()?.subject_text(offer));
    // Opening the clipboard can re-enter the owner. Release all model borrows first.
    if let Some(text)=text { write(root,&text)?; }
    Ok(())
}
pub(super) unsafe fn key(slot:&Slot,root:Hwnd,msg:&Msg,ctrl_only:bool,
    write:impl FnOnce(Hwnd,&str)->io::Result<()>) -> Option<io::Result<()>> {
    if msg.message!=WM_KEYDOWN || msg.w_param!=0x43 || !ctrl_only || msg.l_param & (1<<29)!=0
        || GetFocus()!=msg.hwnd || super::GetActiveWindow()!=root || super::GetCapture()!=0
        || slot.picking_source.get() { return None; }
    let offer=slot.view.try_borrow().ok()?.as_ref()?.subject_offer(msg.hwnd)?;
    if super::ime_open(msg.hwnd) { return None; }
    Some(if msg.l_param & (1<<30)!=0 { Ok(()) } else { publish(slot,root,&offer,write) })
}
pub(super) unsafe fn dispatch_key(slot:&Slot,root:Hwnd,msg:&Msg)->bool {
    if msg.message!=WM_KEYDOWN || msg.w_param!=0x43 { return false; }
    let ctrl_only=super::GetKeyState(0x11)<0 && [0x10,0x12,0x5b,0x5c].iter().all(|&k|super::GetKeyState(k)>=0);
    let Some(result)=key(slot,root,msg,ctrl_only,|w,s|participants::clipboard::publish(w,s)) else {return false};
    if let Err(e)=result {
        if GetWindowLongPtrW(root,GWLP_USERDATA)==slot as *const Slot as isize {
            MessageBoxW(root,wide(&e.to_string()).as_ptr(),wide("Email").as_ptr(),0x10);
        }
    }
    true
}

// Keep the STATIC's text, wrapping, ellipsis and accessible role. A focusable
// STATIC has no native focus outline; draw just the system cue over its own paint.
type Sub=unsafe extern "system" fn(Hwnd,u32,usize,isize,usize,usize)->isize;
#[link(name="comctl32")]
unsafe extern "system" {
    fn SetWindowSubclass(h:Hwnd,proc:Sub,id:usize,data:usize)->i32;
    fn RemoveWindowSubclass(h:Hwnd,proc:Sub,id:usize)->i32;
    fn DefSubclassProc(h:Hwnd,m:u32,w:usize,l:isize)->isize;
}
#[link(name="user32")]
unsafe extern "system" {
    fn GetUpdateRect(h:Hwnd,r:*mut Rect,erase:i32)->i32;
    fn GetDC(h:Hwnd)->isize;
    fn ReleaseDC(h:Hwnd,dc:isize)->i32;
    fn DrawFocusRect(dc:isize,r:*const Rect)->i32;
}
#[link(name="gdi32")]
unsafe extern "system" {
    fn IntersectClipRect(dc:isize,l:i32,t:i32,r:i32,b:i32)->i32;
    fn SaveDC(dc:isize)->i32;
    fn RestoreDC(dc:isize,saved:i32)->i32;
}
pub(super) unsafe fn bind_focus_cue(h:Hwnd) {
    // Failure of this optional visual cue must not prevent the reader opening;
    // native tab traversal, keyboard copy and context actions need no subclass.
    SetWindowSubclass(h,focus,1,0);
}
unsafe extern "system" fn focus(h:Hwnd,m:u32,w:usize,l:isize,id:usize,_:usize)->isize{
    if m==0x82 { RemoveWindowSubclass(h,focus,id); }
    let mut dirty=Rect::default();
    let cue=m==0xf && GetFocus()==h && SendMessageW(h,0x129,0,0)&1==0 && GetUpdateRect(h,&mut dirty,0)!=0;
    let result=DefSubclassProc(h,m,w,l);
    if matches!(m,7|8|0x128) { InvalidateRect(h,ptr::null(),1); }
    if cue && GetFocus()==h {
        let mut r=Rect::default();
        if GetClientRect(h,&mut r)!=0 {
            let dc=GetDC(h);
            if dc!=0 {
                let saved=SaveDC(dc);
                if saved!=0 {
                    if IntersectClipRect(dc,dirty.left,dirty.top,dirty.right,dirty.bottom)>1 { DrawFocusRect(dc,&r); }
                    RestoreDC(dc,saved);
                }
                ReleaseDC(h,dc);
            }
        }
    }
    result
}
