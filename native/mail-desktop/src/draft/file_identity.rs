use std::{io, path::Path};

fn if_present<T>(result: io::Result<T>) -> io::Result<Option<T>> {
    match result {
        Ok(value) => Ok(Some(value)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

#[cfg(unix)]
pub(crate) fn is_same_file(store: &Path, source: &Path) -> io::Result<bool> {
    use std::{fs::metadata, os::unix::fs::MetadataExt};
    match (if_present(metadata(store))?, if_present(metadata(source))?) {
        (Some(a), Some(b)) => Ok(a.dev() == b.dev() && a.ino() == b.ino()),
        _ => Ok(false),
    }
}

#[cfg(windows)]
pub(crate) fn is_same_file(store: &Path, source: &Path) -> io::Result<bool> {
    use std::fs::File;
    match (if_present(File::open(store))?, if_present(File::open(source))?) {
        (Some(a), Some(b)) => Ok(file_id(&a)? == file_id(&b)?),
        _ => Ok(false),
    }
}

#[cfg(windows)]
#[repr(C)]
#[derive(Default, PartialEq)]
struct FileIdInfo {
    volume_serial: u64,
    file_id: [u8; 16],
}

#[cfg(windows)]
fn file_id(file: &std::fs::File) -> io::Result<FileIdInfo> {
    use std::os::windows::io::{AsRawHandle, RawHandle};
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetFileInformationByHandleEx(handle: RawHandle, class: i32, info: *mut FileIdInfo, size: u32) -> i32;
    }
    const FILE_ID_INFO: i32 = 18; // FILE_INFO_BY_HANDLE_CLASS::FileIdInfo
    let mut id = FileIdInfo::default();
    // Both files stay open during comparison. The writable buffer matches Win32 FILE_ID_INFO.
    let ok = unsafe {
        GetFileInformationByHandleEx(file.as_raw_handle(), FILE_ID_INFO, &mut id, std::mem::size_of::<FileIdInfo>() as u32)
    };
    if ok == 0 { Err(io::Error::last_os_error()) } else { Ok(id) }
}

#[cfg(test)]
mod tests {
    use super::is_same_file;
    use crate::tests::Fixture;
    use std::fs;

    #[test]
    fn distinguishes_aliases_from_separate_or_missing_files() {
        let fixture = Fixture::new();
        let store = fixture.path();
        let source = store.with_file_name("source.db");
        fs::write(&store, b"fixture").unwrap();
        assert!(!is_same_file(&store, &source).unwrap());
        assert!(!is_same_file(&source, &store).unwrap());
        fs::hard_link(&store, &source).unwrap();
        assert!(is_same_file(&store, &source).unwrap());
        fs::remove_file(&source).unwrap();
        fs::write(&source, b"fixture").unwrap();
        assert!(!is_same_file(&store, &source).unwrap());
    }
}
