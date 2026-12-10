use crate::{TempDir, digest_file, prepare::prepare_pinned, run};
use std::collections::BTreeSet;
use std::error::Error;
use std::fs;
use std::os::unix::fs::symlink;
use std::process::Command;

#[test]
fn failed_patch_preserves_active_tree_and_retry_can_reuse_cached_recipe() -> Result<(), Box<dyn Error>>
{
    let fixture = TempDir::new(&std::env::temp_dir())?;
    let root = fixture.path().canonicalize()?;
    let vendor = root.join("vendor");
    fs::create_dir(&vendor)?;
    let notices: [(&str, &[u8]); 2] = [
        ("LICENSE-MPL-2.0", include_bytes!("../vendor/LICENSE-MPL-2.0")),
        ("MAIL-FORK.md", include_bytes!("../vendor/MAIL-FORK.md")),
    ];
    for (name, contents) in notices {
        fs::write(vendor.join(name), contents)?;
    }
    let producer = root.join("producer");
    fs::create_dir(&producer)?;
    fs::write(producer.join("prepare.rs"), include_bytes!("prepare.rs"))?;

    let archive = root.join("stylo-0.24.0.crate");
    let payload = TempDir::new(&root)?;
    let source = payload.path().join("stylo-0.24.0");
    fs::create_dir(&source)?;
    fs::write(source.join("profile"), b"default profile\ndefault tables\n")?;
    run(Command::new("tar")
        .arg("-czf")
        .arg(&archive)
        .arg("-C")
        .arg(payload.path())
        .arg("stylo-0.24.0/profile"))?;
    // The miniature offline crate has its own trusted digest.
    let digest = digest_file(&archive)?;

    let prepare = |profile: &str, old_tables: &str| -> Result<(), Box<dyn Error>> {
        fs::write(
            vendor.join("stylo.patch"),
            format!(
                "--- a/profile\n+++ b/profile\n@@ -1 +1 @@\n-default profile\n+{profile}\n\
                 @@ -2 +2 @@\n-{old_tables}\n+mail tables\n"
            ),
        )?;
        prepare_pinned(&root, Some(&archive), true, &digest)
    };

    let generated = root.join("third_party");
    let active = generated.join("stylo");
    prepare("first profile", "default tables")?;
    let first = active.canonicalize()?;
    assert_eq!(
        fs::read(first.join("profile"))?.as_slice(),
        b"first profile\nmail tables\n"
    );

    let error = prepare("second profile", "missing prerequisite")
        .expect_err("second patch hunk should fail");
    assert!(error.to_string().starts_with("patch:"), "{error}");
    assert_eq!(active.canonicalize()?, first);
    assert_eq!(
        fs::read(active.join("profile"))?.as_slice(),
        b"first profile\nmail tables\n"
    );
    let entries = fs::read_dir(&generated)?
        .map(|entry| entry.map(|entry| entry.path()))
        .collect::<Result<BTreeSet<_>, _>>()?;
    assert_eq!(
        entries,
        BTreeSet::from([first.clone(), active.clone(), generated.join(".stylo.lock")])
    );

    prepare("second profile", "default tables")?;
    let second = active.canonicalize()?;
    assert_ne!(first, second);
    assert_eq!(
        fs::read(second.join("profile"))?.as_slice(),
        b"second profile\nmail tables\n"
    );
    for (name, _) in notices {
        assert_eq!(fs::read(second.join(name))?, fs::read(vendor.join(name))?);
    }

    // Re-select the published recipe even when another tree is active and the
    // specified archive is no longer available.
    fs::remove_file(&active)?;
    symlink(first.file_name().expect("first tree has a name"), &active)?;
    fs::remove_file(&archive)?;
    prepare_pinned(&root, Some(&archive), true, &digest)?;
    assert_eq!(active.canonicalize()?, second);
    assert_eq!(
        fs::read(first.join("profile"))?.as_slice(),
        b"first profile\nmail tables\n"
    );
    Ok(())
}
