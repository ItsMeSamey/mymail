//! Publish only admitted user-requested text, as standard Unicode clipboard data.
use crate::windows::api::Hwnd;
use std::io;

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GlobalAlloc(flags: u32, size: usize) -> isize;
    fn GlobalFree(memory: isize) -> isize;
    fn GlobalLock(memory: isize) -> *mut u16;
    fn GlobalUnlock(memory: isize) -> i32;
}
#[link(name = "user32")]
unsafe extern "system" {
    fn OpenClipboard(owner: Hwnd) -> i32;
    fn EmptyClipboard() -> i32;
    fn SetClipboardData(format: u32, memory: isize) -> isize;
    fn CloseClipboard() -> i32;
}
struct Block(isize);
impl Drop for Block {
    fn drop(&mut self) { unsafe { GlobalFree(self.0); } }
}

impl Block {
    unsafe fn text(text: &str) -> io::Result<Self> {
        if text.is_empty() || text.contains('\0') { return Err(io::ErrorKind::InvalidInput.into()); }
        let bytes = (text.encode_utf16().count() + 1).checked_mul(2).ok_or(io::ErrorKind::InvalidInput)?;
        let h = GlobalAlloc(2, bytes); // GMEM_MOVEABLE is required by SetClipboardData.
        if h == 0 { return Err(io::Error::last_os_error()); }
        let block = Self(h);
        let dest = GlobalLock(h);
        if dest.is_null() { return Err(io::Error::last_os_error()); }
        for (i, unit) in text.encode_utf16().chain([0]).enumerate() { dest.add(i).write(unit); }
        GlobalUnlock(h);
        Ok(block)
    }
}

pub(in crate::windows) unsafe fn publish(owner: Hwnd, text: &str) -> io::Result<()> {
    // Allocate before opening/emptying; busy clipboard or allocation failure leaves it untouched.
    let block = Block::text(text)?;
    if OpenClipboard(owner) == 0 { return Err(io::Error::last_os_error()); }
    let result = if EmptyClipboard() != 0 && SetClipboardData(13, block.0) != 0 { // CF_UNICODETEXT
        std::mem::forget(block); // Ownership transferred to Windows on success only.
        Ok(())
    } else { Err(io::Error::last_os_error()) };
    let closed = CloseClipboard();
    if closed == 0 && result.is_ok() { return Err(io::Error::last_os_error()); }
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn global_unicode_text_is_exact_and_terminated_without_touching_the_clipboard() {
        unsafe {
            assert!(Block::text("a\0b").is_err());
            let text = "É 📨 <fixture@example.invalid>";
            let block = Block::text(text).unwrap();
            let ptr = GlobalLock(block.0);
            assert!(!ptr.is_null());
            let expected: Vec<_> = text.encode_utf16().chain([0]).collect();
            assert_eq!(std::slice::from_raw_parts(ptr, expected.len()), expected.as_slice());
            GlobalUnlock(block.0);
        }
    }
}
