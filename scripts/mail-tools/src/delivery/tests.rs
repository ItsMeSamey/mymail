use super::{labels, order};
use crate::Result;
use std::collections::BTreeSet;
use std::fs;

fn entry(name: &str, compressed_size: u64, compression_method: u16, payload_offset: u64) -> order::Entry {
    order::Entry { name: name.into(), compressed_size, compression_method, payload_offset }
}

#[test]
fn fills_alignment_gap_largest_first_with_equal_lengths_in_physical_order() -> Result<()> {
    let original = [
        entry("res/second", 1960, 8, 80_000),
        entry("res/large", 11_961, 8, 40_000),
        entry("res/big", 4_963, 8, 59_000),
        entry("resources.arsc", 16, 0, 30_000),
        entry("other.bin", 1, 8, 90_000),
        entry("lib/x/a.so", 100, 0, 20_000),
        entry("res/first", 1961, 8, 70_000),
        entry("res/stored", 4, 0, 60_000),
    ];
    // The 40-byte library header leaves 16,344 bytes before the first
    // boundary. After moving 12,000 bytes, the 5,000-byte candidate is
    // too large; the two 2,000-byte candidates fit in their input order.
    assert_eq!(order::plan(&original, 16)?, [
        "res/large", "res/first", "res/second", "lib/x/a.so", "resources.arsc",
        "res/big", "res/stored", "other.bin",
    ]);
    Ok(())
}

#[test]
fn uses_substituted_table_size_and_utf8_header_bytes_for_exact_fit() -> Result<()> {
    let original = [
        entry("resources.arsc", 1, 8, 100),
        entry("lib/x/a.so", 100, 0, 200),
        entry("res/larger", 305, 8, 300),
        entry("res/é", 308, 8, 500),
    ];
    // The replacement table occupies exactly 16,000 bytes including its
    // 44-byte header. The resource's six UTF-8 name bytes give it a
    // 36-byte header, so its total 344 bytes exactly fill the gap.
    assert_eq!(order::plan(&original, 15_956)?, [
        "resources.arsc", "res/é", "lib/x/a.so", "res/larger",
    ]);
    Ok(())
}

#[test]
fn rejects_ambiguous_or_impossible_alignment_inputs() {
    assert!(order::plan(&[entry("res/a", 55, 8, 0)], 1).is_err());
    assert!(order::plan(&[
        entry("resources.arsc", 1, 0, 0), entry("resources.arsc", 1, 0, 50)
    ], 1).is_err());
    assert!(order::plan(&[entry("resources.arsc", 1, 0, 0)], u64::MAX).is_err());
}

#[test]
fn translated_labels_use_only_immediate_unprefixed_translatable_entries() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let first = dir.path().join("first.xml");
    let second = dir.path().join("second.xml");
    fs::write(&first, br#"<resources xmlns:x="urn:fixture">
        <string name="ordinary">public fixture</string>
        <string name="non_translatable" translatable="false">skip</string>
        <x:string name="prefixed">skip</x:string>
        <section><string name="nested">skip</string></section>
        <plurals name="counter"><item quantity="other">public fixtures</item></plurals>
        <string-array name="array"><item>skip</item></string-array>
    </resources>"#)?;
    let other = r#"<resources xmlns="urn:default">
        <string name="ordinary"/>
        <string name="other_locale"/>
    </resources>"#;
    let mut utf16 = vec![0xff, 0xfe];
    utf16.extend(other.encode_utf16().flat_map(u16::to_le_bytes));
    fs::write(&second, utf16)?;
    assert_eq!(labels::translated_labels(&[first, second])?, BTreeSet::from([
        "plurals/counter".to_owned(), "string/ordinary".to_owned(), "string/other_locale".to_owned(),
    ]));
    Ok(())
}

#[test]
fn rejects_dtd_labels_and_non_exact_native_keep_entries() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let xml = dir.path().join("fixture.xml");
    fs::write(&xml, br#"<!DOCTYPE resources [<!ENTITY fixture "text">]>
        <resources><string name="sample">&fixture;</string></resources>"#)?;
    assert!(labels::translated_labels(&[xml.clone()]).is_err());

    let template = |keep: &str| format!(r#"<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="{keep}"/>"#);
    fs::write(&xml, template("@string/time, @drawable/toolbar.icon, @string/time"))?;
    assert_eq!(labels::native_lookup_names(&xml)?, BTreeSet::from([
        "drawable/toolbar.icon".to_owned(), "string/time".to_owned(),
    ]));
    for invalid in ["@string/*", "@package:string/name", "", "@string/name, @layout/*"] {
        fs::write(&xml, template(invalid))?;
        assert!(labels::native_lookup_names(&xml).is_err(), "{invalid}");
    }
    Ok(())
}

fn unhex(source: &str) -> Vec<u8> {
    source.split_ascii_whitespace().map(|byte| u8::from_str_radix(byte, 16).unwrap()).collect()
}

#[test]
fn projects_central_attributes_and_compressed_spans_without_reusing_input_headers() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let source = dir.path().join("old.zip");
    let projected = dir.path().join("fresh.zip");
    // Single stored file a = "abc"; source has custom times, extras,
    // per-entry comment, and internal attributes. Central attributes and
    // the archive comment are distinct from those discarded input fields.
    fs::write(&source, unhex("
        50 4b 03 04 14 00 00 00 00 00 08 31 ef 56 c2 41 24 35
        03 00 00 00 03 00 00 00 01 00 04 00 61 fe ca 00 00 61 62 63
        50 4b 01 02 1e 03 14 00 00 00 00 00 08 31 ef 56 c2 41 24 35
        03 00 00 00 03 00 00 00 01 00 04 00 01 00 00 00 01 00
        44 33 22 11 00 00 00 00 61 fe ca 00 00 7a
        50 4b 05 06 00 00 00 00 01 00 01 00 34 00 00 00 26 00 00 00
        01 00 78
    "))?;
    super::project_complete_archive(&source, &projected)?;
    // Source-derived Zipflinger contract, not a newly run Java witness:
    // fresh local/CEN records use fixed DOS date/time, omit source-only
    // extras and comments, and retain CRC, raw payload and mode metadata.
    let expected = unhex("
        50 4b 03 04 00 00 00 00 00 00 21 08 21 02 c2 41 24 35
        03 00 00 00 03 00 00 00 01 00 00 00 61 61 62 63
        50 4b 01 02 1e 03 00 00 00 00 00 00 21 08 21 02 c2 41 24 35
        03 00 00 00 03 00 00 00 01 00 00 00 00 00 00 00 00 00
        44 33 22 11 00 00 00 00 61
        50 4b 05 06 00 00 00 00 01 00 01 00 2f 00 00 00 22 00 00 00
        01 00 78
    ");
    assert_eq!(fs::read(&projected)?, expected);
    Ok(())
}

fn zip_fixture(path: &std::path::Path, entries: &[(&str, &[u8])]) -> Result<()> {
    use std::io::Write;
    let mut zip = zip::ZipWriter::new(fs::File::create(path)?);
    for &(name, data) in entries {
        zip.start_file(name, zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated))?;
        zip.write_all(data)?;
    }
    zip.finish()?;
    Ok(())
}

#[test]
fn donor_reuse_uses_selected_content_and_releases_both_projections_on_failure() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let current = dir.path().join("current.zip");
    let donor = dir.path().join("donor.zip");
    let scratch = dir.path().join("scratch");
    fs::create_dir(&scratch)?;
    zip_fixture(&current, &[("classes.dex", b"same"), ("lib/a/jni.so", b"fixture")])?;
    zip_fixture(&donor, &[("lib/b/jni.so", b"other ABI"), ("lib/a/jni.so", b"fixture"), ("classes.dex", b"same")])?;
    assert!(super::matches_previous_input(&current, &donor, &scratch)?);
    assert!(fs::read_dir(&scratch)?.next().is_none());

    zip_fixture(&donor, &[("classes.dex", b"diff"), ("lib/a/jni.so", b"fixture")])?;
    assert!(!super::matches_previous_input(&current, &donor, &scratch)?);
    assert!(fs::read_dir(&scratch)?.next().is_none());
    zip_fixture(&donor, &[("classes.dex", b"same"), ("lib/a/jni.so", b"fixture"), ("bad.txt", b"extra")])?;
    assert!(!super::matches_previous_input(&current, &donor, &scratch)?);
    assert!(fs::read_dir(&scratch)?.next().is_none());

    zip_fixture(&donor, &[("classes.dex", b"same"), ("lib/a/jni.so", b"fixture")])?;
    let blocked = scratch.join("previous-entries.zip");
    fs::create_dir(&blocked)?;
    let marker = blocked.join("keep");
    fs::write(&marker, b"keep")?;
    assert!(super::matches_previous_input(&current, &donor, &scratch).is_err());
    assert!(!scratch.join("current-entries.zip").exists());
    assert_eq!(fs::read(marker)?, b"keep");
    Ok(())
}
