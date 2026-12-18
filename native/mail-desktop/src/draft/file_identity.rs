use std::{fs::Metadata, io, path::Path};

#[cfg_attr(windows, repr(C))] // Win32 FILE_ID_INFO
#[derive(Clone, Copy, Default, Eq, Hash, PartialEq)]
pub(crate) struct StorageFileId {
    volume: u64,
    #[cfg(unix)]
    id: u64,
    #[cfg(windows)]
    id: [u8; 16],
}

/// Stable preference discriminator from the admitted handle.
pub(crate) fn preference_file_tag(file: &std::fs::File) -> io::Result<String> {
    let identity = file_id(file)?;
    #[cfg(unix)]
    { Ok(format!("{:016x}{:016x}", identity.volume, identity.id)) }
    #[cfg(windows)]
    {
        use std::fmt::Write;
        let mut tag = format!("{:016x}", identity.volume);
        for byte in identity.id { write!(tag, "{byte:02x}").unwrap(); }
        Ok(tag)
    }
}

fn if_present<T>(result: io::Result<T>) -> io::Result<Option<T>> {
    match result {
        Ok(value) => Ok(Some(value)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

#[cfg(unix)]
fn unix_file_id(meta: &Metadata) -> StorageFileId {
    use std::os::unix::fs::MetadataExt;
    StorageFileId { volume: meta.dev(), id: meta.ino() }
}

#[cfg(unix)]
pub(crate) fn file_id_for_storage(_: &Path, meta: &Metadata) -> io::Result<StorageFileId> {
    Ok(unix_file_id(meta))
}

#[cfg(unix)]
fn file_id(file: &std::fs::File) -> io::Result<StorageFileId> {
    Ok(unix_file_id(&file.metadata()?))
}

#[cfg(unix)]
pub(crate) fn is_same_file(store: &Path, source: &Path) -> io::Result<bool> {
    use std::fs::metadata;
    match (if_present(metadata(store))?, if_present(metadata(source))?) {
        (Some(a), Some(b)) => Ok(file_id_for_storage(store, &a)? == file_id_for_storage(source, &b)?),
        _ => Ok(false),
    }
}

#[cfg(windows)]
fn open_for_id(path: &Path, flags: u32) -> io::Result<std::fs::File> {
    use std::{fs::OpenOptions, os::windows::fs::OpenOptionsExt};
    const FILE_READ_ATTRIBUTES: u32 = 0x80;
    OpenOptions::new().access_mode(FILE_READ_ATTRIBUTES).custom_flags(flags).open(path)
}

#[cfg(windows)]
#[repr(C)]
#[derive(Default)]
struct HandleInfo {
    attributes: u32,
    _filetimes: [[u32; 2]; 3],
    volume: u32,
    size_high: u32,
    size_low: u32,
    links: u32,
    index: [u32; 2],
}

#[cfg(windows)]
fn handle_info(file: &impl std::os::windows::io::AsRawHandle) -> io::Result<HandleInfo> {
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetFileInformationByHandle(handle: std::os::windows::io::RawHandle, info: *mut HandleInfo) -> i32;
    }
    let mut info = HandleInfo::default();
    if unsafe { GetFileInformationByHandle(file.as_raw_handle(), &mut info) } == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(info)
}

#[cfg(windows)]
fn storage_handle(path: &Path, meta: &Metadata) -> io::Result<(std::fs::File, u32)> {
    const FILE_FLAG_OPEN_REPARSE_POINT: u32 = 0x0020_0000;
    const NON_REGULAR: u32 = 0x10 | 0x40 | 0x400; // directory, device or reparse point
    let file = open_for_id(path, FILE_FLAG_OPEN_REPARSE_POINT)?;
    let info = handle_info(&file)?;
    let size = (u64::from(info.size_high) << 32) | u64::from(info.size_low);
    if info.attributes & NON_REGULAR != 0 || info.links == 0 || size != meta.len() {
        return Err(io::ErrorKind::InvalidData.into());
    }
    Ok((file, info.links))
}

#[cfg(windows)]
pub(crate) fn file_id_for_storage(path: &Path, meta: &Metadata) -> io::Result<StorageFileId> {
    let (file, _) = storage_handle(path, meta)?;
    file_id(&file)
}

#[cfg(windows)]
pub(crate) fn part_id_if_linked(path: &Path, meta: &Metadata) -> io::Result<Option<StorageFileId>> {
    let (file, links) = storage_handle(path, meta)?;
    if links == 1 { Ok(None) } else { file_id(&file).map(Some) }
}

#[cfg(windows)]
pub(crate) fn is_same_file(store: &Path, source: &Path) -> io::Result<bool> {
    // Hold both handles through the comparison so IDs cannot be recycled between opens.
    match (if_present(open_for_id(store, 0))?, if_present(open_for_id(source, 0))?) {
        (Some(a), Some(b)) => Ok(file_id(&a)? == file_id(&b)?),
        _ => Ok(false),
    }
}

#[cfg(windows)]
fn file_id(file: &impl std::os::windows::io::AsRawHandle) -> io::Result<StorageFileId> {
    use std::os::windows::io::RawHandle;
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetFileInformationByHandleEx(handle: RawHandle, class: i32, info: *mut StorageFileId, size: u32) -> i32;
    }
    const FILE_ID_INFO: i32 = 18; // FILE_INFO_BY_HANDLE_CLASS::FileIdInfo
    let mut id = StorageFileId::default();
    let ok = unsafe {
        GetFileInformationByHandleEx(file.as_raw_handle(), FILE_ID_INFO, &mut id, std::mem::size_of::<StorageFileId>() as u32)
    };
    if ok == 0 { Err(io::Error::last_os_error()) } else { Ok(id) }
}

#[cfg(test)]
mod tests {
    use super::{file_id_for_storage, is_same_file};
    use crate::tests::Fixture;
    use std::fs;

    #[test]
    fn distinguishes_aliases_from_separate_or_missing_files() {
        let fixture = Fixture::new();
        let store = fixture.path();
        let source = store.with_file_name("source.db");
        fs::write(&store, b"fixture").unwrap();
        let identity = |path: &std::path::Path| file_id_for_storage(path, &fs::metadata(path).unwrap()).unwrap();
        let store_id = identity(&store);
        #[cfg(windows)]
        let linked_id = || super::part_id_if_linked(&store, &fs::metadata(&store).unwrap()).unwrap();
        #[cfg(windows)]
        assert!(linked_id().is_none());
        assert!(!is_same_file(&store, &source).unwrap());
        assert!(!is_same_file(&source, &store).unwrap());
        fs::hard_link(&store, &source).unwrap();
        assert!(is_same_file(&store, &source).unwrap());
        assert!(store_id == identity(&source));
        #[cfg(windows)]
        assert!(linked_id() == Some(store_id));
        fs::remove_file(&source).unwrap();
        fs::write(&source, b"fixture").unwrap();
        assert!(store_id != identity(&source));
        assert!(!is_same_file(&store, &source).unwrap());
    }
}

#[cfg(unix)]
pub(crate) fn same_open_file(a: &std::fs::File, b: &std::fs::File) -> io::Result<bool> {
    Ok(file_id(a)? == file_id(b)?)
}

#[cfg(windows)]
pub(crate) fn same_open_file(
    a: &std::fs::File, b: &impl std::os::windows::io::AsRawHandle,
) -> io::Result<bool> {
    Ok(file_id(a)? == file_id(b)?)
}

// Compare two live reader handles, including on older FAT/NTFS volumes. Unlike
// reader_still_at this must not infer equality from a pathname. ReFS requires
// the full FILE_ID_INFO; its legacy 64-bit file index need not be unique.
#[cfg(windows)]
pub(crate) fn same_reader_source(
    a: &std::fs::File, b: &impl std::os::windows::io::AsRawHandle,
) -> io::Result<bool> {
    fn legacy_id(file: &impl std::os::windows::io::AsRawHandle) -> io::Result<(u32, [u32; 2])> {
        use std::{os::windows::io::RawHandle, ptr::null_mut};
        #[link(name = "kernel32")]
        unsafe extern "system" {
            fn GetVolumeInformationByHandleW(file: RawHandle, name: *mut u16, name_len: u32,
                serial: *mut u32, component: *mut u32, flags: *mut u32, fs: *mut u16, fs_len: u32) -> i32;
        }
        let mut fs = [0u16; 32];
        if unsafe { GetVolumeInformationByHandleW(file.as_raw_handle(), null_mut(), 0, null_mut(),
            null_mut(), null_mut(), fs.as_mut_ptr(), fs.len() as u32) } == 0 {
            return Err(io::Error::last_os_error());
        }
        let fs = &fs[..fs.iter().position(|c| *c==0).unwrap_or(fs.len())];
        if !["FAT", "FAT32", "NTFS"].iter().any(|name| fs.iter().copied().eq(name.encode_utf16())) {
            return Err(io::ErrorKind::Unsupported.into());
        }
        let info = handle_info(file)?;
        if info.index == [0, 0] { return Err(io::ErrorKind::Unsupported.into()); }
        Ok((info.volume, info.index))
    }
    match same_open_file(a, b) {
        Err(e) if matches!(e.raw_os_error(), Some(1 | 50 | 87 | 124)) => Ok(legacy_id(a)? == legacy_id(b)?),
        result => result,
    }
}

#[cfg(windows)]
pub(crate) fn same_reader_file(
    a: &std::fs::File, b: &impl std::os::windows::io::AsRawHandle,
) -> io::Result<bool> {
    match same_open_file(a, b) {
        // INVALID_FUNCTION, NOT_SUPPORTED, INVALID_PARAMETER, or INVALID_LEVEL:
        // FAT and some network filesystems do not implement this information class.
        Err(e) if matches!(e.raw_os_error(), Some(1 | 50 | 87 | 124)) => {
            Ok(final_handle_path(a)? == final_handle_path(b)?)
        }
        result => result,
    }
}

#[cfg(windows)]
fn final_handle_path(file: &impl std::os::windows::io::AsRawHandle) -> io::Result<Vec<u16>> {
    use std::os::windows::io::RawHandle;
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetFinalPathNameByHandleW(file: RawHandle, name: *mut u16, size: u32, flags: u32) -> u32;
    }
    // Compare the normalized device path of the open file, including its volume.
    const VOLUME_NAME_NT: u32 = 2;
    let file = file.as_raw_handle();
    let size = unsafe { GetFinalPathNameByHandleW(file, std::ptr::null_mut(), 0, VOLUME_NAME_NT) };
    if size == 0 { return Err(io::Error::last_os_error()); }
    let mut name = vec![0; size as usize];
    let len = unsafe { GetFinalPathNameByHandleW(file, name.as_mut_ptr(), size, VOLUME_NAME_NT) };
    if len == 0 { return Err(io::Error::last_os_error()); }
    if len >= size { return Err(io::ErrorKind::WouldBlock.into()); }
    name.truncate(len as usize);
    Ok(name)
}

#[cfg(windows)]
pub(crate) fn reader_source_still_at(file: &std::fs::File, path: &Path) -> io::Result<bool> {
    same_reader_source(file, &open_for_id(path, 0)?)
}

#[cfg(windows)]
pub(crate) fn reader_still_at(file: &std::fs::File, path: &Path) -> io::Result<bool> {
    same_reader_file(file, &open_for_id(path, 0)?)
}

/// Compare a handle held since publication, rather than reopening both names
/// after a mailbox path was replaced.
pub(crate) fn still_at(file: &std::fs::File, path: &Path) -> io::Result<bool> {
    #[cfg(unix)] {
        Ok(file_id(file)? == unix_file_id(&std::fs::metadata(path)?))
    }
    #[cfg(windows)] {
        same_open_file(file, &open_for_id(path, 0)?)
    }
}
