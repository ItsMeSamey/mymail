// SPDX-License-Identifier: Apache-2.0
//! Exercise the production delivery projection without an Android or Gradle build.
use crate::delivery::{matches_previous_input, project_complete_archive};
use crate::Result;
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::Path;
use zip::{write::SimpleFileOptions, CompressionMethod, DateTime, ZipWriter};

fn archive(path: &Path, entries: &[(&str, CompressionMethod, &[u8])], comment: &str) -> Result<()> {
    let mut output = ZipWriter::new(File::create(path)?);
    output.set_comment(comment)?;
    for &(name, method, contents) in entries {
        let options = SimpleFileOptions::default()
            .compression_method(method)
            .last_modified_time(DateTime::default());
        output.start_file(name, options)?;
        output.write_all(contents)?;
    }
    output.finish()?;
    Ok(())
}

fn require(condition: bool, message: &str) -> Result<()> {
    if condition { Ok(()) } else { Err(message.into()) }
}

fn check_projection() -> Result<()> {
    use CompressionMethod::{Deflated, Stored};

    let root = tempfile::tempdir()?;
    let current = root.path().join("current.apk");
    let donor = root.path().join("donor.apk");
    let scratch = root.path().join("scratch");
    fs::create_dir(&scratch)?;
    let dex: (&str, CompressionMethod, &[u8]) = ("classes.dex", Deflated, &[1]);
    archive(&current, &[dex], "fixture")?;
    let compare = |expected, message| -> Result<()> {
        require(matches_previous_input(&current, &donor, &scratch)? == expected, message)?;
        require(fs::read_dir(&scratch)?.next().is_none(), "Projection scratch was not cleaned")
    };

    fs::copy(&current, &donor)?;
    compare(true, "Identical delivery inputs did not match")?;

    archive(&donor, &[("classes.dex", Deflated, &[2])], "fixture")?;
    compare(false, "Changed compressed payload matched")?;

    archive(&donor, &[("classes.dex", Stored, &[1])], "fixture")?;
    compare(false, "Changed compression method matched")?;

    archive(&donor, &[dex], "different archive comment")?;
    compare(false, "Changed archive comment matched")?;

    let native = ("lib/arm64-v8a/libfixture.so", Stored, &[3][..]);
    archive(&donor, &[native, dex], "fixture")?;
    compare(true, "A donor-only native library should not invalidate reuse")?;

    archive(&donor, &[dex, ("assets/fixture", Stored, &[3])], "fixture")?;
    compare(false, "A donor-only non-library should invalidate reuse")?;

    // First projection can be written; the second output is blocked. Compare
    // its error with the same underlying writer called directly, not an
    // approximation using different flags or a different ZIP implementation.
    fs::copy(&current, &donor)?;
    let here = scratch.join("current-entries.zip");
    let blocked = scratch.join("previous-entries.zip");
    fs::create_dir(&blocked)?;
    let marker = blocked.join("keep");
    fs::write(&marker, b"owned by fixture")?;
    let reference = project_complete_archive(&donor, &blocked)
        .err().ok_or("Direct projection unexpectedly replaced blocked output")?;
    let failure = matches_previous_input(&current, &donor, &scratch)
        .err().ok_or("Delivery comparison unexpectedly replaced blocked output")?;
    let reference = reference.downcast_ref::<io::Error>().ok_or("Direct projection did not return the expected I/O error")?;
    let failure = failure.downcast_ref::<io::Error>().ok_or("Delivery comparison did not preserve the expected I/O error")?;
    require(reference.kind() == failure.kind() && reference.raw_os_error() == failure.raw_os_error(),
        "Delivery comparison changed the projection error")?;
    require(!here.try_exists()?, "Delivery comparison retained the first projection after failure")?;
    require(fs::read(marker)? == b"owned by fixture", "Delivery comparison changed the blocked output")
}

pub fn run(args: &[String]) -> Result<()> {
    match args {
        [] => check_projection(),
        [flag] if flag == "-h" || flag == "--help" => {
            println!("Usage: mail-tools check-delivery-projection");
            Ok(())
        }
        _ => Err("Usage: mail-tools check-delivery-projection".into()),
    }
}

#[cfg(test)]
#[test]
fn rust_delivery_projection_preserves_match_and_cleanup_behavior() -> Result<()> {
    check_projection()
}
