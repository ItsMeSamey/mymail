//! Stable profile identity, including before a newly selected database exists.
use std::{fs, io, path::{Path, PathBuf}};

pub(crate) fn profile_key(path: &Path) -> io::Result<PathBuf> {
    let path = std::path::absolute(path)?;
    for ancestor in path.ancestors() {
        match fs::canonicalize(ancestor) {
            Ok(mut key) => {
                let suffix = path.strip_prefix(ancestor).expect("same ancestor");
                if !suffix.as_os_str().is_empty() {
                    // Until these directories exist, ".." need not resolve to
                    // their syntactic parent: don't attach drafts to a guess.
                    if suffix.components().any(|p| p == std::path::Component::ParentDir) {
                        return Err(io::Error::new(io::ErrorKind::InvalidInput, "Cannot resolve the selected profile"));
                    }
                    key.push(suffix);
                }
                return Ok(key);
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => continue,
            Err(e) => return Err(e),
        }
    }
    Err(io::Error::new(io::ErrorKind::NotFound, "Cannot resolve the selected profile"))
}

impl crate::App {
    /// Bind a presentation value name to the file this window admitted. Once
    /// captured, the preference transaction must not resolve its alias again.
    pub(crate) fn inbox_order_pref_key(&self) -> Result<String, String> {
        self.admitted_preference_name("inbox-date-order-")
    }

    pub(crate) fn admitted_preference_name(&self, prefix: &str) -> Result<String, String> {
        use crate::store::{ACCOUNT_FILE_CHANGED, ACCOUNT_FILE_UNVERIFIED};
        let held = self.source_file.as_deref().ok_or(ACCOUNT_FILE_UNVERIFIED)?;
        let key = fs::canonicalize(&self.profile).map_err(|_| ACCOUNT_FILE_UNVERIFIED)?;
        if !crate::draft::still_at(held, &key).map_err(|_| ACCOUNT_FILE_UNVERIFIED)? {
            return Err(ACCOUNT_FILE_CHANGED.into());
        }
        preference_name(prefix, key.as_os_str()).map_err(|e| e.to_string())
    }
}

#[cfg(test)]
/// A value name shared by the per-user preference adapters (no delimiter).
/// Encode the existing profile identity, not its display text or mailbox name.
pub(crate) fn inbox_order_pref_key(path: &Path) -> io::Result<String> {
    preference_name("inbox-date-order-", profile_key(path)?.as_os_str())
}

fn preference_name(prefix: &str, key: &std::ffi::OsStr) -> io::Result<String> {
    #[cfg(unix)]
    let bytes = std::os::unix::ffi::OsStrExt::as_bytes(key).iter().copied();
    #[cfg(windows)]
    let bytes = std::os::windows::ffi::OsStrExt::encode_wide(key).flat_map(u16::to_le_bytes);
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut name = String::from(prefix);
    for byte in bytes {
        // Leave space for this byte and "=0\n" in the bounded 16 KiB preferences file.
        if name.len() > 16 * 1024 - 5 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "Profile key too long for presentation settings"));
        }
        name.push(char::from(HEX[(byte >> 4) as usize]));
        name.push(char::from(HEX[(byte & 15) as usize]));
    }
    Ok(name)
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;
    #[test]
    fn missing_database_and_directory_below_alias_retain_identity() {
        let dir = std::env::temp_dir().join(format!("mail-profile-key-{}",std::process::id()));
        fs::create_dir(&dir).unwrap();
        fs::create_dir(dir.join("real")).unwrap();
        std::os::unix::fs::symlink(dir.join("real"), dir.join("alias")).unwrap();
        let alias = dir.join("alias/new/mail.db");
        let key = profile_key(&alias).unwrap();
        fs::create_dir(dir.join("real/new")).unwrap();
        fs::File::create(&alias).unwrap();
        assert_eq!(key, profile_key(&alias).unwrap());
        assert_eq!(key, profile_key(&dir.join("real/new/mail.db")).unwrap());
        let pref = inbox_order_pref_key(&alias).unwrap();
        assert_eq!(pref, inbox_order_pref_key(&key).unwrap());
        assert!(inbox_order_pref_key(&dir.join("absent/../profile.db")).is_err());
        use std::os::unix::ffi::OsStrExt;
        let unusual = |bytes: &[u8]| inbox_order_pref_key(&dir.join(std::ffi::OsStr::from_bytes(bytes))).unwrap();
        let other = unusual(b"acc=\n\xff");
        assert!(other.ends_with("6163633d0aff") && other.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-'));
        assert_ne!(other, unusual(b"acc=\n\xfe"));
        assert_ne!(other, pref);
        assert!(profile_key(&dir.join("absent/../profile.db")).is_err());
        fs::remove_dir_all(dir).unwrap();
    }
}

#[cfg(all(test, windows))]
#[test]
fn inbox_preference_uses_canonical_windows_utf16_code_units() {
    let root = std::env::temp_dir();
    let path = root.join("reply-📬.db");
    let key = inbox_order_pref_key(&path).unwrap();
    assert_eq!(key, inbox_order_pref_key(&root.join(".").join("reply-📬.db")).unwrap());
    assert!(key.ends_with("7200650070006c0079002d003dd8ecdc2e0064006200"));
    assert_ne!(key, inbox_order_pref_key(&root.join("reply-📭.db")).unwrap());
}

#[cfg(test)]
#[test]
fn oversized_native_name_is_not_truncated_or_replaced_with_a_shared_setting() {
    let path = "x".repeat(8192);
    let error = preference_name("inbox-date-order-", std::ffi::OsStr::new(&path)).unwrap_err();
    assert_eq!(error.kind(), io::ErrorKind::InvalidInput);
}
