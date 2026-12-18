//! Read compressed payload spans and central attributes without recompression.
use crate::Result;
use std::{collections::HashMap, fs::File, io::{self, Read, Seek, SeekFrom, Write}, path::Path, sync::Mutex};
use zip::{result::ZipError, HasZipMetadata, ZipArchive};

pub(super) struct RawEntry {
    pub name: String,
    pub name_raw: Vec<u8>,
    pub made_by: u16,
    pub needed: u16,
    pub flags: u16,
    pub method: u16,
    pub dos_time: u32,
    pub crc32: u32,
    pub compressed_size: u64,
    pub size: u64,
    pub internal_attributes: u16,
    pub external_attributes: u32,
    pub central_extra: Vec<u8>,
    pub comment: Vec<u8>,
    pub local_offset: u64,
    pub payload_offset: u64,
}

pub(super) struct RawArchive {
    file: Mutex<File>,
    indexes: HashMap<String, usize>,
    pub entries: Vec<RawEntry>,
    pub comment: Vec<u8>,
}

fn le16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes([bytes[offset], bytes[offset + 1]])
}
fn le32(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes(bytes[offset..offset + 4].try_into().unwrap())
}

fn zip_error(error: ZipError) -> Box<dyn std::error::Error> {
    match error {
        ZipError::Io(error) => error.into(),
        error => error.into(),
    }
}

impl RawArchive {
    pub fn open(path: &Path) -> Result<Self> {
        let mut file = File::open(path)?;
        let length = file.metadata()?.len();
        // ZipIterable preserves duplicates but does not expose the archive comment.
        let comment = ZipArchive::new(&mut file).map_err(zip_error)?.comment().to_vec();
        let mut archive = crate::archive::records(file.try_clone()?).map_err(zip_error)?;
        let mut entries = Vec::new();
        let mut indexes = HashMap::new();
        for record in archive.files().map_err(zip_error)? {
            let record = record.map_err(zip_error)?;
            file.seek(SeekFrom::Start(record.central_header_start()))?;
            let mut header = [0; 46];
            file.read_exact(&mut header)?;
            if !header.starts_with(b"PK\x01\x02") { return Err("Invalid ZIP central signature".into()); }
            let mut name_raw = vec![0; usize::from(le16(&header, 28))];
            let mut extra = vec![0; usize::from(le16(&header, 30))];
            let mut comment = vec![0; usize::from(le16(&header, 32))];
            file.read_exact(&mut name_raw)?;
            file.read_exact(&mut extra)?;
            file.read_exact(&mut comment)?;
            let local_offset = record.header_start();
            file.seek(SeekFrom::Start(local_offset))?;
            let mut local = [0; 30];
            file.read_exact(&mut local)?;
            if le16(&local, 26) != le16(&header, 28) {
                return Err("ZIP central and local name lengths differ".into());
            }
            let compressed_size = record.compressed_size();
            let payload_offset = *record.get_metadata().data_start.get()
                .ok_or("ZIP local payload offset was not verified")?;
            if le16(&header, 10) == 0 && compressed_size != record.size() {
                return Err("Stored ZIP entry has inconsistent sizes".into());
            }
            if payload_offset.checked_add(compressed_size).is_none_or(|end| end > length) {
                return Err("ZIP payload falls outside archive".into());
            }
            if name_raw.is_empty() { continue; }
            let name = java_utf8(&name_raw);
            let entry = RawEntry {
                name: name.clone(), name_raw, made_by: le16(&header, 4), needed: le16(&header, 6),
                flags: le16(&header, 8), method: le16(&header, 10), dos_time: le32(&header, 12),
                crc32: le32(&header, 16), compressed_size, size: record.size(),
                internal_attributes: le16(&header, 36), external_attributes: le32(&header, 38),
                central_extra: extra, comment, local_offset, payload_offset,
            };
            // ZipMap uses LinkedHashMap.put: duplicates replace in their original slot.
            if let Some(&index) = indexes.get(&name) {
                entries[index] = entry;
            } else {
                indexes.insert(name, entries.len());
                entries.push(entry);
            }
        }
        Ok(Self { file: Mutex::new(file), indexes, entries, comment })
    }

    pub fn entry(&self, name: &str) -> Option<&RawEntry> {
        self.indexes.get(name).map(|&index| &self.entries[index])
    }

    pub fn copy_payload(&self, entry: &RawEntry, out: &mut impl Write) -> Result<()> {
        let mut file = self.file.lock().map_err(|_| "ZIP file lock poisoned")?;
        file.seek(SeekFrom::Start(entry.payload_offset))?;
        let copied = io::copy(&mut (&mut *file).take(entry.compressed_size), out)?;
        if copied != entry.compressed_size {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "Truncated ZIP payload").into());
        }
        Ok(())
    }
}

// ZipMap decodes UTF-8 regardless of the language encoding flag. Java consumes
// malformed surrogate encodings as a unit, unlike Rust's UTF-8 decoder.
fn java_utf8(mut bytes: &[u8]) -> String {
    let mut name = String::new();
    loop {
        match std::str::from_utf8(bytes) {
            Ok(suffix) => {
                name.push_str(suffix);
                break;
            }
            Err(error) => {
                let valid = error.valid_up_to();
                name.push_str(std::str::from_utf8(&bytes[..valid]).expect("validated UTF-8 prefix"));
                bytes = &bytes[valid..];
                name.push('\u{fffd}');
                let length = match bytes {
                    [0xed, 0xa0..=0xbf, 0x80..=0xbf, ..] => 3,
                    [0xed, 0xa0..=0xbf, ..] => 2,
                    _ => error.error_len().unwrap_or(bytes.len()),
                };
                bytes = &bytes[length..];
            }
        }
    }
    name
}
