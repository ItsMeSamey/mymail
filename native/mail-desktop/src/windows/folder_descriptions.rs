//! Optional MSAA descriptions on the system combo's popup list items. The
//! compact value, rail, item names, focus and selection belong to FolderNavigation.
use super::api::*;
use crate::{catalog::FolderCountLabels, store::FolderRow};
use std::{cell::{Cell, RefCell}, ffi::c_void, ptr::{self, NonNull}};

const CLIENT: u32 = (-4i32) as u32;
const CLASS: Guid = Guid(0xb5f8350b,0x0548,0x48b1,[0xa6,0xee,0x88,0xbd,0x00,0xb4,0xa5,0xe7]);
const INTERFACE: Guid = Guid(0x6e26e776,0x04f0,0x495d,[0x80,0xe4,0x33,0x30,0x35,0x2e,0x31,0x69]);
const DESCRIPTION: Guid = Guid(0x4d48dfe4,0xbd3f,0x491f,[0xa6,0x48,0x49,0x2d,0x6f,0x20,0xc5,0x88]);

#[repr(C)]
#[derive(Default)]
struct ComboInfo { size: u32, item: Rect, button: Rect, state: u32, combo: Hwnd, edit: Hwnd, list: Hwnd }
const _: () = assert!(std::mem::size_of::<ComboInfo>() == 40 + 3*std::mem::size_of::<Hwnd>());
#[link(name="user32")]
unsafe extern "system" { fn GetComboBoxInfo(combo: Hwnd, info: *mut ComboInfo) -> i32; }
#[link(name="ole32")]
unsafe extern "system" { fn CoTaskMemFree(p: *mut c_void); }
#[link(name="kernel32")]
unsafe extern "system" { fn GetLocaleInfoEx(locale: *const u16, field:u32, out:*mut u16, n:i32)->i32; }

pub(super) unsafe fn list(combo: Hwnd) -> Option<Hwnd> {
    let mut info = ComboInfo { size: std::mem::size_of::<ComboInfo>() as u32, ..Default::default() };
    (GetComboBoxInfo(combo, &mut info) != 0 && info.combo == combo && info.list != 0 && info.list != combo)
        .then_some(info.list)
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) struct Numbers([char;10]);
impl Numbers {
    pub(super) fn from_ids(ids:&[&str]) -> Self {
        const LATIN:[char;10] = ['0','1','2','3','4','5','6','7','8','9'];
        for id in ids.iter().copied().map(Some).chain(std::iter::once(None)) {
            let locale = id.map(wide);
            let mut buf = [0u16; 32];
            let n = unsafe { GetLocaleInfoEx(locale.as_ref().map_or(ptr::null(), |s| s.as_ptr()),
                0x13, buf.as_mut_ptr(), buf.len() as i32) }; // LOCALE_SNATIVEDIGITS
            if n < 11 || n as usize > buf.len() { continue; }
            let mut chars = char::decode_utf16(buf[..n as usize-1].iter().copied());
            let mut digits = LATIN;
            if digits.iter_mut().all(|d| chars.next().and_then(Result::ok).is_some_and(|c| { *d=c; c.is_numeric() }))
                && chars.next().is_none() { return Self(digits); }
        }
        Self(LATIN)
    }
    fn format(self, n:u64) -> String { n.to_string().bytes().map(|b| self.0[(b-b'0') as usize]).collect() }
}

// IAccPropServices, oleacc.h. SetHwndPropStr takes MSAAPROPID by value.
// ClearProps uses the exact original identity, not a possibly recycled HWND/index.
type Raw = *mut c_void;
#[repr(C)]
struct Methods {
    unknown: [usize;2], release: unsafe extern "system" fn(Raw)->u32,
    set_value_server: [usize;2], clear: unsafe extern "system" fn(Raw,*const u8,u32,*const Guid,i32)->i32,
    set_hwnd:usize, set_string:unsafe extern "system" fn(Raw,Hwnd,u32,u32,Guid,*const u16)->i32,
    set_server_clear_hwnd:[usize;2], identity:unsafe extern "system" fn(Raw,Hwnd,u32,u32,*mut *mut u8,*mut u32)->i32,
}
struct Service(NonNull<*const Methods>);
impl Service {
    unsafe fn new() -> Option<Self> {
        if CoInitializeEx(ptr::null_mut(), 6) < 0 { return None; }
        let mut raw=ptr::null_mut();
        if CoCreateInstance(&CLASS,ptr::null_mut(),1,&INTERFACE,&mut raw)>=0 {
            if let Some(p)=NonNull::new(raw.cast()) { return Some(Self(p)); }
        }
        CoUninitialize(); None
    }
    fn raw(&self)->Raw { self.0.as_ptr().cast() }
    fn table(&self)->&Methods { unsafe { &**self.0.as_ptr() } }
}
impl Drop for Service {
    fn drop(&mut self) { unsafe { (self.table().release)(self.raw()); CoUninitialize(); } }
}
struct Identity(NonNull<u8>,u32);
impl Drop for Identity { fn drop(&mut self) { unsafe { CoTaskMemFree(self.0.as_ptr().cast()); } } }
struct Applied { id:i64, unread:Option<u64>, starred:Option<u64>, identity:Identity }
struct Visit {
    svc:Service, list:Hwnd, labels:FolderCountLabels, numbers:Numbers, slots:Vec<Option<Applied>>,
}
impl Visit {
    fn clear_slot(&mut self,i:usize)->bool {
        if let Some(a)=&self.slots[i] {
            if unsafe { (self.svc.table().clear)(self.svc.raw(),a.identity.0.as_ptr(),a.identity.1,&DESCRIPTION,1) } < 0 { return false; }
            self.slots[i]=None;
        }
        true
    }
    fn clear(&mut self)->bool {
        let mut ok=true;
        for i in 0..self.slots.len() { ok &= self.clear_slot(i); }
        ok
    }
    unsafe fn update(&mut self,rows:&[FolderRow],labels:FolderCountLabels,numbers:Numbers,live:bool)->bool {
        let mut changed=Vec::new();
        let relabel=(labels,numbers)!=(self.labels,self.numbers);
        for (i,r) in rows.iter().enumerate() {
            if !relabel && self.slots[i].as_ref().is_some_and(|a|
                (a.id,a.unread,a.starred)==(r.id,r.unread_count,r.starred_count)) { continue; }
            let had=self.slots[i].is_some();
            if !self.clear_slot(i) { return false; }
            if live && (had || r.unread_count.unwrap_or(0)>0 || r.starred_count.unwrap_or(0)>0) { changed.push(i as i32+1); }
            let Some(text)=labels.description(r.unread_count,r.starred_count,|n|numbers.format(n)) else { continue };
            let child=i as u32+1; // native popup SystemIAccessible uses one-based child IDs.
            let (mut p, mut len)=(ptr::null_mut(),0);
            let api=self.svc.table();
            let hr=(api.identity)(self.svc.raw(),self.list,CLIENT,child,&mut p,&mut len);
            let Some(p)=NonNull::new(p) else { return false };
            let identity=Identity(p,len);
            if hr<0 || len==0 { return false; }
            if (api.set_string)(self.svc.raw(),self.list,CLIENT,child,DESCRIPTION,wide(&text).as_ptr())<0 { return false; }
            self.slots[i]=Some(Applied {id:r.id,unread:r.unread_count,starred:r.starred_count,identity});
        }
        self.labels=labels; self.numbers=numbers;
        for child in changed { NotifyWinEvent(0x800d,self.list,CLIENT as i32,child); } // DESCRIPTIONCHANGE
        true
    }
}
impl Drop for Visit { fn drop(&mut self) { self.clear(); } }

#[derive(Default)]
pub(super) struct Popup {
    visit: RefCell<Option<Visit>>,
    blocked: Cell<bool>,
}
impl Popup {
    pub(super) fn blocked(&self) -> bool { self.blocked.get() }
    // WM_DESTROY may run with only a shared borrow of View. If COM itself
    // re-enters, the outer cleanup (or Visit::drop) owns the original identities.
    pub(super) fn clear(&self)->bool {
        let Ok(mut slot)=self.visit.try_borrow_mut() else { return false };
        let ok=!slot.as_mut().is_some_and(|v| !v.clear());
        if ok { slot.take(); }
        self.blocked.set(!ok);
        ok
    }
    pub(super) unsafe fn publish(&self,combo:Hwnd,rows:&[FolderRow],labels:FolderCountLabels,numbers:Numbers,live:bool) -> bool {
        let ok=self.install(combo,rows,labels,numbers,live);
        self.blocked.set(!ok);
        ok
    }
    unsafe fn install(&self,combo:Hwnd,rows:&[FolderRow],labels:FolderCountLabels,numbers:Numbers,live:bool) -> bool {
        let Some(hwnd)=list(combo) else { return self.clear() };
        if rows.len()>2048 || SendMessageW(hwnd,0x18b,0,0)!=rows.len() as isize { return self.clear(); }
        let Ok(mut slot)=self.visit.try_borrow_mut() else { return false };
        if slot.as_ref().is_some_and(|v| v.list!=hwnd || v.slots.len()!=rows.len()) {
            if !slot.as_mut().unwrap().clear() { return false; }
            slot.take();
        }
        if slot.is_none() {
            if !rows.iter().any(|r| r.unread_count.unwrap_or(0)>0 || r.starred_count.unwrap_or(0)>0) { return true; }
            let Some(svc)=Service::new() else { return true }; // optional system facility
            *slot=Some(Visit { svc, list:hwnd, labels,numbers,slots:(0..rows.len()).map(|_|None).collect() });
        }
        let v=slot.as_mut().unwrap();
        if !v.update(rows,labels,numbers,live) {
            if !v.clear() { return false; }
            slot.take();
        }
        true
    }
}

#[cfg(test)]
pub(super) mod probe {
    use super::*;
    #[repr(C)]
    #[derive(Clone,Copy)]
    union Payload { id:i32, align:u64, record:[Raw;2] }
    #[repr(C)]
    #[derive(Clone,Copy)]
    struct Variant { vt:u16, reserved:[u16;3], value:Payload }
    const _: () = assert!(std::mem::size_of::<Variant>() == 8 + 2*std::mem::size_of::<Raw>());
    type Text = unsafe extern "system" fn(Raw,Variant,*mut *mut u16)->i32;
    #[repr(C)]
    struct Accessible { unknown:[usize;2], release:unsafe extern "system" fn(Raw)->u32,
        dispatch_parent_count_child:[usize;7], name:Text, value:Text, description:Text }
    #[link(name="oleacc")]
    unsafe extern "system" { fn AccessibleObjectFromWindow(h:Hwnd,obj:u32,iid:*const Guid,p:*mut Raw)->i32; }
    #[link(name="oleaut32")]
    unsafe extern "system" { fn SysStringLen(s:*mut u16)->u32; fn SysFreeString(s:*mut u16); }
    // Read the real system object without selecting, focusing, or supplying a provider.
    pub(in crate::windows) unsafe fn get(h:Hwnd, child:i32)->(Option<String>,Option<String>) {
        let iid=Guid(0x618736e0,0x3c3d,0x11cf,[0x81,0x0c,0x00,0xaa,0x00,0x38,0x9b,0x71]);
        assert!(CoInitializeEx(ptr::null_mut(),6)>=0);
        let mut p=ptr::null_mut();
        let hr=AccessibleObjectFromWindow(h,CLIENT,&iid,&mut p);
        if hr<0 || p.is_null() { CoUninitialize(); panic!("real MSAA list object unavailable ({hr:#x})"); }
        let methods=&**p.cast::<*const Accessible>();
        let mut arg: Variant=std::mem::zeroed();
        arg.vt=3; arg.value.id=child; // VT_I4
        let text=|get:Text| {
            let mut b=ptr::null_mut();
            let hr=get(p,arg,&mut b);
            if b.is_null() { return None; }
            let s=(hr>=0).then(||String::from_utf16_lossy(std::slice::from_raw_parts(b,SysStringLen(b) as usize)));
            SysFreeString(b); s
        };
        let result=(text(methods.name),text(methods.description));
        (methods.release)(p); CoUninitialize(); result
    }
}
