// SPDX-License-Identifier: MIT OR Apache-2.0

use crate::{
    Result, TempDir, env_path,
    prepare::blitz::{PREFIX, prepare_from, verified_tree},
};
use std::{
    fs,
    os::unix::fs::MetadataExt,
    path::{Path, PathBuf},
};

const PATCH: &[u8] = include_bytes!("../upstream/blitz.patch");

struct Fixture {
    root: TempDir,
    output: PathBuf,
}

impl Fixture {
    fn new() -> Result<Self> {
        let root = TempDir::new(&std::env::temp_dir())?;
        let output = root.path().join("output");
        fs::create_dir(&output)?;
        fs::create_dir(root.path().join("producer"))?;
        fs::write(
            root.path().join("producer/blitz.rs"),
            include_bytes!("blitz.rs"),
        )?;
        fs::create_dir(root.path().join("upstream"))?;
        fs::write(root.path().join("upstream/blitz.patch"), PATCH)?;
        fs::write(root.path().join("upstream/blitz.rev"), include_bytes!("../upstream/blitz.rev"))?;
        Ok(Self { root, output })
    }

    fn offline(&self, source: Option<&Path>) -> Result<()> {
        prepare_from(self.root.path(), &self.output, source, true)
    }

    fn assert_empty(&self) -> Result<()> {
        assert!(fs::read_dir(&self.output)?.next().is_none());
        Ok(())
    }
}

fn expect_error(result: Result<()>, expected: &str) {
    let error = result.expect_err("Blitz preparation should fail");
    assert!(error.to_string().contains(expected), "{error}");
}

#[test]
fn offline_cache_miss_does_not_publish() -> Result<()> {
    let fixture = Fixture::new()?;
    expect_error(fixture.offline(None), "Offline");
    fixture.assert_empty()
}

#[test]
fn wrong_blob_does_not_publish() -> Result<()> {
    let fixture = Fixture::new()?;
    let first = fixture.root.path().join(PREFIX).join("node/stylo_data.rs");
    fs::create_dir_all(first.parent().expect("Blitz input has a parent"))?;
    fs::write(first, b"wrong")?;
    expect_error(fixture.offline(Some(fixture.root.path())), "blob");
    fixture.assert_empty()
}

#[test]
fn cold_warm_and_damaged_cache() -> Result<()> {
    let Some(source) = env_path("MAIL_BLITZ_SOURCE") else {
        eprintln!("Skipping: MAIL_BLITZ_SOURCE must contain the four original pinned Blitz files");
        return Ok(());
    };
    let fixture = Fixture::new()?;
    fixture.offline(Some(&source))?;
    let link = fixture.output.join("blitz");
    let mut modules = fs::read_dir(&link)?
        .map(|entry| entry.map(|entry| entry.path()))
        .collect::<std::io::Result<Vec<_>>>()?;
    modules.sort_unstable();
    let stamp = || -> Result<Vec<(u64, i64, i64)>> {
        std::iter::once(&link)
            .chain(&modules)
            .map(|path| {
                let metadata = fs::symlink_metadata(path)?;
                Ok((metadata.ino(), metadata.mtime(), metadata.mtime_nsec()))
            })
            .collect()
    };
    let before = stamp()?;
    // With no publisher source and no cached upstream inputs, the warm call
    // can only succeed by reusing the existing tree without invoking patch.
    fixture.offline(None)?;
    assert_eq!(stamp()?, before);
    let extra = link.join("unexpected.rs");
    fs::write(&extra, [])?;
    expect_error(fixture.offline(None), "inventory");
    fs::remove_file(extra)?;
    fs::write(modules.last().expect("published tree contains modules"), b"bad")?;
    expect_error(fixture.offline(None), "module");
    Ok(())
}

#[test]
fn failed_update_preserves_published_tree() -> Result<()> {
    let Some(source) = env_path("MAIL_BLITZ_SOURCE") else {
        eprintln!("Skipping: MAIL_BLITZ_SOURCE must contain the four original pinned Blitz files");
        return Ok(());
    };
    let fixture = Fixture::new()?;
    fixture.offline(Some(&source))?;
    let link = fixture.output.join("blitz");
    let prior = fs::read_link(&link)?;

    // Keep the diff valid, but change its postimage so it cannot qualify.
    let original = b"+use std::";
    let start = PATCH
        .windows(original.len())
        .position(|window| window == original)
        .expect("patch has expected added Rust import");
    let mut changed = PATCH.to_vec();
    changed.splice(start..start + original.len(), b"+use changed::".iter().copied());
    fs::write(fixture.root.path().join("upstream/blitz.patch"), changed)?;
    expect_error(fixture.offline(Some(&source)), "module");
    assert_eq!(fs::read_link(&link)?, prior);
    verified_tree(&link.canonicalize()?)
}
