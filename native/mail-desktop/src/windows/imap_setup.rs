//! Owned, synchronous native form. Collect values here, not a database or
//! connection. The caller must revalidate its Welcome offer after modal return.
use super::{api::*, Theme};
use crate::{catalog, store::login::{Entry, Change}};
use std::{cell::Cell, ptr};

#[link(name = "user32")]
unsafe extern "system" {
    fn DialogBoxParamW(instance: isize, id: *const u16, owner: Hwnd, proc: WndProc, data: isize) -> isize;
    fn GetDlgItem(dialog: Hwnd, id: i32) -> Hwnd;
    fn EndDialog(dialog: Hwnd, result: isize) -> i32;
}

struct Form {
    value: Cell<Option<Entry>>,
    manage: bool,
    submitting: Cell<bool>,
}

pub(super) fn show(owner: Hwnd, manage: bool) -> Result<Option<Entry>, String> {
    let form = Form { value: Cell::new(None), submitting: Cell::new(false), manage };
    let id = if manage { 4301usize } else { 4300usize };
    let result = unsafe {
        DialogBoxParamW(GetModuleHandleW(ptr::null()), id as _, owner,
            dialog, &form as *const Form as isize)
    };
    match result {
        1 => Ok(form.value.take()),
        0 | 2 => Ok(None),
        _ => Err("Could not open IMAP setup.".into()),
    }
}

struct Units(Vec<u16>);
impl Drop for Units {
    fn drop(&mut self) { for unit in &mut self.0 { unsafe { ptr::write_volatile(unit, 0); } } }
}
struct Field(String);
impl Drop for Field {
    fn drop(&mut self) {
        unsafe { for b in self.0.as_bytes_mut() { ptr::write_volatile(b, 0); } }
    }
}

unsafe fn values(w: Hwnd, manage: bool) -> Result<Entry, &'static str> {
    let read = |id| {
        if manage && id < 306 { return Ok(Field(String::new())); }
        let field = GetDlgItem(w, id);
        let len = SendMessageW(field, 0x0e, 0, 0); // WM_GETTEXTLENGTH
        if field == 0 || !(0..=16384).contains(&len) { return Err("Check the length of each field."); }
        let mut text = Units(vec![0u16; len as usize + 1]);
        if SendMessageW(field, 0x0d, text.0.len(), text.0.as_mut_ptr() as isize) != len {
            return Err("Could not read the complete field.");
        }
        let mut field = Field(String::with_capacity(len as usize * 3));
        for ch in char::decode_utf16(text.0[..len as usize].iter().copied()) {
            field.0.push(ch.map_err(|_| "A field contains incomplete Unicode text.")?);
        }
        Ok(field)
    };
    Entry::parse(&read(301)?.0, &read(302)?.0, &read(303)?.0, &read(304)?.0,
        &read(306)?.0, &read(307)?.0, manage)
}

unsafe extern "system" fn dialog(w: Hwnd, msg: u32, wp: usize, lp: isize) -> isize {
    if msg == 0x110 { // WM_INITDIALOG
        SetWindowLongPtrW(w, GWLP_USERDATA, lp);
        Theme::read().apply_title_bar(w);
        let manage = (*(lp as *const Form)).manage;
        SetWindowTextW(w, wide(if manage { catalog::IMAP_MANAGE } else { catalog::ADD_IMAP }).as_ptr());
        SetWindowTextW(GetDlgItem(w, 300), wide(if manage { catalog::IMAP_CHANGE } else { catalog::IMAP_NOTICE }).as_ptr());
        if manage { return 1; }
        SetWindowTextW(GetDlgItem(w, 302), wide("993").as_ptr());
        SetWindowTextW(GetDlgItem(w, 304), wide("INBOX").as_ptr());
        return 1;
    }
    if msg == WM_CLOSE || (msg == WM_COMMAND && wp == 2) {
        EndDialog(w, 2);
        return 1;
    }
    if msg != WM_COMMAND || !matches!(wp, 1 | 308) || (lp != 0 && lp != GetDlgItem(w, wp as i32)) { return 0; }
    let Some(form) = (GetWindowLongPtrW(w, GWLP_USERDATA) as *const Form).as_ref() else { return 0; };
    if form.submitting.replace(true) { return 1; }
    if wp == 308 && !form.manage { form.submitting.set(false); return 1; }
    let result = if wp == 308 && form.manage { Ok(Entry::Password(Change::Forget)) } else { values(w, form.manage) };
    match result {
        Ok(setup) => {
            form.value.set(Some(setup));
            EndDialog(w, 1);
        }
        Err(error) => {
            SetWindowTextW(GetDlgItem(w, 305), wide(error).as_ptr());
            form.submitting.set(false);
        }
    }
    1
}
