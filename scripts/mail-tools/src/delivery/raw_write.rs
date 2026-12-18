// SPDX-License-Identifier: Apache-2.0
//! Exact fresh-archive projection of Zipflinger 9.5.1's two-argument
//! ZipSource.select: no recompression and no source-level alignment.
//! Behavior transcribed from static inspection of Android's
//! `com.android:zipflinger:9.5.1` JAR, SHA-256
//! `0a1984d14cc8070f734ddcc5a947f122dfee364cdbe18595afb691aa803890e0`.
use std::{collections::HashSet, fs::OpenOptions, io::{BufWriter, Write}, path::Path};

use crate::Result;
use super::raw_read::{RawArchive, RawEntry};

const MAX32: u64 = u32::MAX as u64;
const MAX16: u64 = u16::MAX as u64;
const ZIP64_VERSION: u16 = 45;
const DOS_TIME: u16 = 2081;
const DOS_DATE: u16 = 545;

#[derive(Default)]
struct Header(Vec<u8>);
impl Header {
    fn word(&mut self, number: u16) { self.0.extend_from_slice(&number.to_le_bytes()); }
    fn int(&mut self, number: u32) { self.0.extend_from_slice(&number.to_le_bytes()); }
    fn long(&mut self, number: u64) { self.0.extend_from_slice(&number.to_le_bytes()); }
    fn write(&mut self, output: &mut impl Write) -> Result<()> {
        output.write_all(&self.0)?;
        self.0.clear();
        Ok(())
    }

    fn sizes(&mut self, entry: &RawEntry, zip64: bool) {
        self.word(if zip64 { ZIP64_VERSION } else { 0 });
        self.word(0); // Zipflinger regenerates flags, always outputting 0.
        self.word(entry.method);
        self.word(DOS_TIME);
        self.word(DOS_DATE);
        self.int(entry.crc32);
        self.int(if zip64 { u32::MAX } else { entry.compressed_size as u32 });
        self.int(if zip64 { u32::MAX } else { entry.size as u32 });
    }

    fn zip64_entry(&mut self, entry: &RawEntry, offset: Option<u64>) {
        self.word(1);
        self.word(if offset.is_some() { 24 } else { 16 });
        self.long(entry.size);
        self.long(entry.compressed_size);
        if let Some(offset) = offset { self.long(offset); }
    }
}

struct Selected<'a> {
    entry: &'a RawEntry,
    name_len: u16,
    offset: u64,
}
impl Selected<'_> {
    fn local_zip64(&self) -> bool { self.entry.size > MAX32 || self.entry.compressed_size > MAX32 }
    fn central_zip64(&self) -> bool { self.local_zip64() || self.offset > MAX32 }

    fn local_len(&self) -> u64 {
        30 + u64::from(self.name_len) + if self.local_zip64() { 20 } else { 0 }
    }
    fn central_len(&self) -> u64 {
        46 + u64::from(self.name_len) + if self.central_zip64() { 28 } else { 0 }
    }

    fn local(&self, output: &mut impl Write, header: &mut Header) -> Result<()> {
        let zip64 = self.local_zip64();
        header.int(0x0403_4b50);
        header.sizes(self.entry, zip64);
        header.word(self.name_len);
        header.word(if zip64 { 20 } else { 0 });
        header.write(output)?;
        output.write_all(self.entry.name.as_bytes())?;
        if zip64 { header.zip64_entry(self.entry, None); }
        header.write(output)
    }

    fn central(&self, output: &mut impl Write, header: &mut Header) -> Result<()> {
        let zip64 = self.central_zip64();
        header.int(0x0201_4b50);
        header.word(self.entry.made_by);
        header.sizes(self.entry, zip64);
        header.word(self.name_len);
        header.word(if zip64 { 28 } else { 0 });
        header.word(0); // Entry comment is not selected.
        header.word(0); // Disk start.
        header.word(0); // Internal attributes are not selected.
        header.int(self.entry.external_attributes);
        header.int(if zip64 { u32::MAX } else { self.offset as u32 });
        header.write(output)?;
        output.write_all(self.entry.name.as_bytes())?;
        if zip64 { header.zip64_entry(self.entry, Some(self.offset)); }
        header.write(output)
    }
}

fn footer(output: &mut impl Write, header: &mut Header, count: u64, offset: u64, size: u64, comment: &[u8]) -> Result<()> {
    let zip64 = count > MAX16 || offset > MAX32 || size > MAX32;
    if zip64 {
        header.int(0x0606_4b50);
        header.long(44);
        header.word(0);
        header.word(ZIP64_VERSION);
        header.int(0);
        header.int(0);
        header.long(count);
        header.long(count);
        header.long(size);
        header.long(offset);
        header.int(0x0706_4b50);
        header.int(0);
        header.long(offset + size);
        header.int(1);
    }
    header.int(0x0605_4b50);
    header.word(0);
    header.word(0);
    let count = if zip64 { u16::MAX } else { count as u16 };
    header.word(count);
    header.word(count);
    header.int(if zip64 { u32::MAX } else { size as u32 });
    header.int(if zip64 { u32::MAX } else { offset as u32 });
    header.word(u16::try_from(comment.len())?);
    header.write(output)?;
    output.write_all(comment)?;
    Ok(())
}

/// Stage an exact selected-entry archive at a new scratch path. The caller
/// gives the ordered selections made by successive ZipArchive.add calls. SDK
/// zipalign is a later operation; the original selection passes alignment 0.
pub(super) fn write_projection<'a>(
    path: &Path,
    comment: &[u8],
    selected: impl IntoIterator<Item = (&'a RawArchive, &'a RawEntry)>,
) -> Result<()> {
    let _ = u16::try_from(comment.len())?;
    let mut entries = Vec::new();
    let mut names = HashSet::new();
    let mut offset = 0u64;
    let mut central_size = 0u64;
    for (archive, entry) in selected {
        if !names.insert(entry.name.as_str()) {
            if entry.name.ends_with('/') { continue; }
            return Err(format!("Duplicate projected entry: {}", entry.name).into());
        }
        // Source constructs nameBytes with UTF_8, not raw central-directory bytes.
        let name_len = u16::try_from(entry.name.len())?;
        let selected = Selected { entry, name_len, offset };
        offset = offset.checked_add(selected.local_len())
            .and_then(|position| position.checked_add(entry.compressed_size))
            .filter(|position| *position <= i64::MAX as u64 - 30)
            .ok_or("Zipflinger projection exceeds the ZIP file address space")?;
        central_size = central_size.checked_add(selected.central_len())
            .filter(|size| *size <= i32::MAX as u64)
            .ok_or("Zipflinger projection exceeds its central directory buffer size")?;
        entries.push((archive, selected));
    }
    offset.checked_add(central_size).and_then(|end| end.checked_add(98 + comment.len() as u64))
        .filter(|end| *end <= i64::MAX as u64)
        .ok_or("Zipflinger projection footers exceed the ZIP file address space")?;

    let file = OpenOptions::new().write(true).create_new(true).open(path)?;
    let mut output = BufWriter::with_capacity(64 * 1024, file);
    let mut header = Header(Vec::with_capacity(98));
    for (archive, selected) in &entries {
        selected.local(&mut output, &mut header)?;
        archive.copy_payload(selected.entry, &mut output)?;
    }
    for (_, selected) in &entries {
        selected.central(&mut output, &mut header)?;
    }
    footer(&mut output, &mut header, entries.len() as u64, offset, central_size, comment)?;
    output.flush()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zip64_footer_thresholds_are_strict_and_mark_all_classic_fields() {
        let mut output = Vec::new();
        let mut header = Header::default();
        footer(&mut output, &mut header, MAX16, MAX32, MAX32, b"raw").unwrap();
        assert_eq!(output.len(), 25);
        assert_eq!(&output[..4], b"PK\x05\x06");
        assert_eq!(&output[8..20], &[0xff; 12]);
        assert_eq!(&output[22..], b"raw");
        for (count, offset, size) in [(MAX16 + 1, 1, 1), (1, MAX32 + 1, 1), (1, 1, MAX32 + 1)] {
            output.clear();
            footer(&mut output, &mut header, count, offset, size, b"").unwrap();
            assert_eq!(output.len(), 98);
            assert_eq!(&output[..16], b"PK\x06\x06\x2c\0\0\0\0\0\0\0\0\0\x2d\0");
            assert_eq!(&output[24..32], &count.to_le_bytes());
            assert_eq!(&output[32..40], &count.to_le_bytes());
            assert_eq!(&output[40..48], &size.to_le_bytes());
            assert_eq!(&output[48..56], &offset.to_le_bytes());
            assert_eq!(&output[56..64], b"PK\x06\x07\0\0\0\0");
            assert_eq!(&output[64..72], &(offset + size).to_le_bytes());
            assert_eq!(&output[72..80], b"\x01\0\0\0PK\x05\x06");
            assert_eq!(&output[84..96], &[0xff; 12]);
        }
    }
}

#[cfg(test)]
#[test]
fn selected_headers_regenerate_the_pinned_fields() {
    let entry = RawEntry {
        name: "é".into(), name_raw: b"original".to_vec(),
        made_by: 0x313, needed: 20, flags: 0x808, method: 8, dos_time: 0,
        crc32: 0x12345678, compressed_size: 17, size: 23,
        internal_attributes: 1, external_attributes: 0x81a4_0000,
        central_extra: b"not copied".to_vec(), comment: b"also not copied".to_vec(),
        local_offset: 10, payload_offset: 73,
    };
    let mut header = Header::default();
    let mut output = Vec::new();
    let ordinary = Selected { entry: &entry, name_len: 2, offset: 0x25 };
    ordinary.local(&mut output, &mut header).unwrap();
    assert_eq!(output, [
        0x50, 0x4b, 3, 4, 0, 0, 0, 0, 8, 0, 0x21, 8, 0x21, 2, 0x78, 0x56, 0x34, 0x12,
        17, 0, 0, 0, 23, 0, 0, 0, 2, 0, 0, 0, 0xc3, 0xa9,
    ]);
    output.clear();
    ordinary.central(&mut output, &mut header).unwrap();
    assert_eq!(output, [
        0x50, 0x4b, 1, 2, 0x13, 3, 0, 0, 0, 0, 8, 0, 0x21, 8, 0x21, 2, 0x78, 0x56, 0x34, 0x12,
        17, 0, 0, 0, 23, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xa4, 0x81,
        0x25, 0, 0, 0, 0xc3, 0xa9,
    ]);
    let offset_only = Selected { offset: MAX32 + 1, ..ordinary };
    assert!(!offset_only.local_zip64() && offset_only.central_zip64());
    output.clear();
    offset_only.central(&mut output, &mut header).unwrap();
    assert_eq!(&output[6..10], &[ZIP64_VERSION as u8, 0, 0, 0]);
    assert_eq!(&output[20..28], &[0xff; 8]);
    assert_eq!(&output[42..46], &[0xff; 4]);
    assert_eq!(&output[48..52], &[1, 0, 24, 0]);
    assert_eq!(&output[52..60], &entry.size.to_le_bytes());
    assert_eq!(&output[60..68], &entry.compressed_size.to_le_bytes());
    assert_eq!(&output[68..76], &offset_only.offset.to_le_bytes());
}
