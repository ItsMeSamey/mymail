//! Per-profile Mail login registration for the current Windows user.
use std::ffi::c_void;
use std::{io, ptr};

type HKey = *mut c_void;
const CURRENT_USER: HKey = -2_147_483_647isize as HKey;
const RUN: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
const REG_SZ: u32 = 1;
const RRF_RT_REG_SZ: u32 = 2;
const RRF_NOEXPAND: u32 = 0x1000_0000;
const MAX_COMMAND_UNITS: usize = 260;

#[cfg_attr(windows, link(name = "advapi32"))]
unsafe extern "system" {
    fn RegGetValueW(key: HKey, subkey: *const u16, value: *const u16, flags: u32,
                    kind: *mut u32, data: *mut c_void, bytes: *mut u32) -> i32;
    fn RegSetKeyValueW(key: HKey, subkey: *const u16, value: *const u16, kind: u32,
                       data: *const c_void, bytes: u32) -> i32;
    fn RegDeleteKeyValueW(key: HKey, subkey: *const u16, value: *const u16) -> i32;
}

fn key_path() -> Vec<u16> {
    RUN.encode_utf16().chain(std::iter::once(0)).collect()
}

fn check_name(name: &[u16]) -> Result<(), String> {
    const PREFIX: &[u8] = b"SmallThingz.Mail.";
    let is_hex = |&c: &u16| (u16::from(b'0')..=u16::from(b'9')).contains(&c)
                            || (u16::from(b'a')..=u16::from(b'f')).contains(&c);
    if name.len() == PREFIX.len() + 17 && name.last() == Some(&0)
        && name.iter().zip(PREFIX).all(|(&c, &p)| c == u16::from(p))
        && name[PREFIX.len()..name.len() - 1].iter().all(is_hex)
    {
        Ok(())
    } else {
        Err("Invalid Mail background profile key.".into())
    }
}

fn check_text(command: &[u16]) -> Result<(), String> {
    if command.len() < 2 || command.len() > MAX_COMMAND_UNITS + 1
        || command.last() != Some(&0) || command[..command.len() - 1].contains(&0)
    {
        Err("Invalid Windows background command.".into())
    } else {
        Ok(())
    }
}

fn failure(status: i32) -> String {
    format!("Windows background settings: {}", io::Error::from_raw_os_error(status))
}

pub(super) fn read(name: &[u16]) -> Result<Option<Vec<u16>>, String> {
    check_name(name)?;
    let mut buffer = [0u16; MAX_COMMAND_UNITS + 1];
    let mut bytes = std::mem::size_of_val(&buffer) as u32;
    let status = unsafe {
        RegGetValueW(CURRENT_USER, key_path().as_ptr(), name.as_ptr(), RRF_RT_REG_SZ | RRF_NOEXPAND,
                     ptr::null_mut(), buffer.as_mut_ptr().cast(), &mut bytes)
    };
    match status {
        2 | 3 => Ok(None), // missing value or key
        0 => {
            if bytes % 2 != 0 || bytes as usize > std::mem::size_of_val(&buffer) {
                return Err("Invalid Windows background setting length.".into());
            }
            let value = &buffer[..bytes as usize / 2];
            check_text(value)?;
            Ok(Some(value.to_vec()))
        }
        other => Err(failure(other)),
    }
}

pub(super) fn write(name: &[u16], command: &[u16]) -> Result<(), String> {
    check_name(name)?;
    check_text(command)?;
    let status = unsafe {
        RegSetKeyValueW(CURRENT_USER, key_path().as_ptr(), name.as_ptr(), REG_SZ,
                        command.as_ptr().cast(), std::mem::size_of_val(command) as u32)
    };
    if status == 0 { Ok(()) } else { Err(failure(status)) }
}

pub(super) fn remove(name: &[u16]) -> Result<(), String> {
    check_name(name)?;
    let status = unsafe { RegDeleteKeyValueW(CURRENT_USER, key_path().as_ptr(), name.as_ptr()) };
    match status {
        0 | 2 | 3 => Ok(()),
        other => Err(failure(other)),
    }
}
