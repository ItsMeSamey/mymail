//! Metadata-only discovery for Storage; a missing receipt is never repaired here.
use super::{file_identity, DRAFT_DB, DRAFT_DIR, DRAFT_RECEIPT};
use std::{
    fs::{self, Metadata},
    io,
    path::{Path, PathBuf},
};

fn optional(path: &Path) -> io::Result<Option<Metadata>> {
    match fs::symlink_metadata(path) {
        Ok(meta) => Ok(Some(meta)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

fn invalid() -> io::Error {
    io::Error::new(
        io::ErrorKind::InvalidData,
        "Cannot verify local draft storage.",
    )
}

fn validate(meta: &Metadata, directory: bool, private: bool) -> io::Result<()> {
    if (directory && !meta.is_dir()) || (!directory && !meta.is_file()) {
        return Err(invalid());
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x400;
        if meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT != 0 {
            return Err(invalid());
        }
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if private && meta.permissions().mode() & 0o077 != 0 {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "Local draft storage is not private.",
            ));
        }
    }
    #[cfg(not(unix))]
    let _ = private;
    Ok(())
}

pub(crate) fn registered_for_storage(root: &Path) -> io::Result<Option<PathBuf>> {
    if !root.is_absolute() {
        return Err(invalid());
    }
    let Some(app) = optional(root)? else {
        return Ok(None);
    };
    validate(&app, true, false)?;
    let folder = root.join(DRAFT_DIR);
    let Some(dir) = optional(&folder)? else {
        return Ok(None);
    };
    validate(&dir, true, true)?;
    let db = folder.join(DRAFT_DB);
    let receipt = folder.join(DRAFT_RECEIPT);
    match (optional(&db)?, optional(&receipt)?) {
        (None, None) => Ok(None),
        (Some(file), Some(owner)) => {
            validate(&file, false, true)?;
            validate(&owner, false, true)?;
            if !file_identity::is_same_file(&db, &receipt)? {
                return Err(invalid());
            }
            Ok(Some(db))
        }
        _ => Err(invalid()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{draft::Drafts, tests::Fixture};

    #[test]
    fn inspection_never_registers_repairs_or_creates_a_database() {
        let f = Fixture::new();
        let root = f.path().with_file_name("app-data");
        let folder = root.join(DRAFT_DIR);
        let db = folder.join(DRAFT_DB);
        let receipt = folder.join(DRAFT_RECEIPT);
        assert_eq!(registered_for_storage(&root).unwrap(), None);
        assert!(!root.exists());
        fs::create_dir(&root).unwrap();
        assert_eq!(registered_for_storage(&root).unwrap(), None);
        assert!(!folder.exists());

        drop(Drafts::in_app_data(&root, &f.path()).unwrap());
        let before = fs::read(&db).unwrap();
        assert_eq!(registered_for_storage(&root).unwrap(), Some(db.clone()));
        assert_eq!(fs::read(&db).unwrap(), before);

        let original = folder.join("fixture-original");
        fs::rename(&db, &original).unwrap();
        assert!(registered_for_storage(&root).is_err());
        assert!(!db.exists());
        fs::copy(&original, &db).unwrap();
        assert!(registered_for_storage(&root).is_err());
        assert!(file_identity::is_same_file(&original, &receipt).unwrap());
        assert_eq!(fs::read(&db).unwrap(), before);
        fs::remove_file(&receipt).unwrap();
        assert!(registered_for_storage(&root).is_err());
        assert!(!receipt.exists());
        fs::remove_file(&db).unwrap();
        assert_eq!(registered_for_storage(&root).unwrap(), None);
    }

    #[cfg(unix)]
    #[test]
    fn inspection_rejects_links_and_public_permissions() {
        use std::os::unix::fs::{symlink, PermissionsExt};
        let f = Fixture::new();
        let root = f.path().with_file_name("app");
        drop(Drafts::in_app_data(&root, &f.path()).unwrap());
        let folder = root.join(DRAFT_DIR);
        let db = folder.join(DRAFT_DB);
        let receipt = folder.join(DRAFT_RECEIPT);
        fs::set_permissions(&folder, fs::Permissions::from_mode(0o755)).unwrap();
        assert!(registered_for_storage(&root).is_err());
        fs::set_permissions(&folder, fs::Permissions::from_mode(0o700)).unwrap();
        fs::set_permissions(&db, fs::Permissions::from_mode(0o644)).unwrap();
        assert!(registered_for_storage(&root).is_err());
        fs::set_permissions(&db, fs::Permissions::from_mode(0o600)).unwrap();
        fs::remove_file(&receipt).unwrap();
        symlink(&db, &receipt).unwrap();
        assert!(registered_for_storage(&root).is_err());
        assert_eq!(fs::read_link(&receipt).unwrap(), db);
    }
}
