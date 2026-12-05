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
        assert!(profile_key(&dir.join("absent/../profile.db")).is_err());
        fs::remove_dir_all(dir).unwrap();
    }
}
