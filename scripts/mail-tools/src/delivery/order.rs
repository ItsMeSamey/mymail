//! Select already-compressed resources to fill estimated native-library padding.

use crate::Result;
use std::collections::{BTreeMap, BTreeSet, VecDeque};

pub const TABLE_NAME: &str = "resources.arsc";
const STORED: u16 = 0;
const DEFLATED: u16 = 8;

#[derive(Debug)]
pub struct Entry {
    pub name: String,
    pub compressed_size: u64,
    pub compression_method: u16,
    pub payload_offset: u64,
}

struct Selection<'a> {
    entry: &'a Entry,
    header: u64,
    size: u64,
    movable: bool,
}

fn take_resource(resources: &mut BTreeMap<u64, VecDeque<usize>>, size: u64) -> Result<usize> {
    let std::collections::btree_map::Entry::Occupied(mut bucket) = resources.entry(size) else {
        return Err("Delivery resource order lost an entry".into());
    };
    let index = bucket.get_mut().pop_front().ok_or("Empty delivery resource order bucket")?;
    if bucket.get().is_empty() {
        bucket.remove();
    }
    Ok(index)
}

/// Return names in staging order, with the resource table marking the split
/// between the two selections from the payload archive. Sizes and physical
/// order are from the original APK, even when a reuse donor supplies payloads.
pub fn plan(original: &[Entry], table_compressed_size: u64) -> Result<Vec<String>> {
    let mut source = original.iter().collect::<Vec<_>>();
    source.sort_by_key(|entry| entry.payload_offset);
    let mut names = BTreeSet::new();
    let mut resources = BTreeMap::<u64, VecDeque<usize>>::new();
    let mut selections = Vec::with_capacity(source.len());
    for entry in source {
        if !names.insert(entry.name.as_str()) {
            return Err(format!("Duplicate APK entry: {}", entry.name).into());
        }
        let header = 30 + entry.name.len() as u64;
        let compressed = if entry.name == TABLE_NAME { table_compressed_size } else { entry.compressed_size };
        let size = header.checked_add(compressed).ok_or("Delivery resource entry size overflow")?;
        let movable = entry.compression_method == DEFLATED && entry.name.starts_with("res/");
        if movable {
            resources.entry(size).or_default().push_back(selections.len());
        }
        selections.push(Selection { entry, header, size, movable });
    }
    if !names.contains(TABLE_NAME) {
        return Err("Missing APK resource table".into());
    }

    let mut ordered = Vec::with_capacity(selections.len());
    let mut offset = 0_u64;
    let mut moved = vec![false; selections.len()];
    for (index, item) in selections.iter().enumerate() {
        if moved[index] { continue; }
        let alignment = if item.entry.compression_method != STORED { 1 }
            else if item.entry.name.ends_with(".so") { 16_384 }
            else { 4 };
        let padding = |offset: u64| (alignment - (offset % alignment + item.header % alignment) % alignment) % alignment;
        if item.movable {
            if take_resource(&mut resources, item.size)? != index {
                return Err("Delivery resource order changed within an equal-length bucket".into());
            }
        } else if alignment == 16_384 {
            // Estimate SDK padding from AGP-compressed bytes. SDK Zopfli may
            // change these lengths; final zipalign verification is authoritative.
            let mut gap = padding(offset);
            while let Some((&length, _)) = resources.range(..=gap).next_back() {
                let resource = take_resource(&mut resources, length)?;
                ordered.push(selections[resource].entry.name.clone());
                moved[resource] = true;
                offset = offset.checked_add(length).ok_or("Delivery APK offset overflow")?;
                gap -= length;
            }
        }
        ordered.push(item.entry.name.clone());
        offset = offset.checked_add(item.size).and_then(|offset_after_entry| {
            offset_after_entry.checked_add(padding(offset))
        }).ok_or("Delivery APK offset overflow")?;
    }
    Ok(ordered)
}
