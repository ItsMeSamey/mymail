//! Compare AAPT2 resource tables by compiled ID, configuration and typed value.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::{Path, PathBuf};

use serde_json::{Value, json};

use crate::{Result, repo_root};

type Chunk<'a> = (u16, usize, &'a [u8]);

fn bytes(data: &[u8], at: usize, count: usize) -> Result<&[u8]> {
    data.get(at..at.saturating_add(count))
        .ok_or_else(|| "Truncated Android resource data".into())
}

fn u16_at(data: &[u8], at: usize) -> Result<u16> {
    Ok(u16::from_le_bytes(bytes(data, at, 2)?.try_into()?))
}

fn u32_at(data: &[u8], at: usize) -> Result<u32> {
    Ok(u32::from_le_bytes(bytes(data, at, 4)?.try_into()?))
}

fn require(condition: bool, detail: impl Into<String>) -> Result<()> {
    if condition { Ok(()) } else { Err(detail.into().into()) }
}

fn chunks(data: &[u8], mut at: usize) -> impl Iterator<Item = Result<Chunk<'_>>> {
    std::iter::from_fn(move || {
        if at >= data.len() { return None; }
        let result = (|| {
            let kind = u16_at(data, at)?;
            let header = usize::from(u16_at(data, at + 2)?);
            let size = u32_at(data, at + 4)? as usize;
            require(8 <= header && header <= size && size <= data.len() - at,
                "Malformed Android resource chunk")?;
            let chunk = &data[at..at + size];
            at += size;
            Ok((kind, header, chunk))
        })();
        if result.is_err() { at = data.len(); }
        Some(result)
    })
}

fn root_header(data: &[u8], kind: u16, minimum: usize) -> Result<usize> {
    let header = usize::from(u16_at(data, 2)?);
    require(u16_at(data, 0)? == kind && (minimum..=data.len()).contains(&header)
        && u32_at(data, 4)? as usize == data.len(), "Malformed Android resource root")?;
    Ok(header)
}

fn pool_length(pool: &[u8], at: &mut usize, utf8: bool) -> Result<usize> {
    let (mut value, step, marker) = if utf8 {
        (usize::from(bytes(pool, *at, 1)?[0]), 1, 128)
    } else {
        (usize::from(u16_at(pool, *at)?), 2, 32768)
    };
    *at += step;
    if value & marker != 0 {
        let low = if utf8 { usize::from(bytes(pool, *at, 1)?[0]) } else { usize::from(u16_at(pool, *at)?) };
        value = (value ^ marker) * (marker * 2) + low;
        *at += step;
    }
    Ok(value)
}

fn pool_strings(pool: &[u8]) -> Result<Vec<String>> {
    let count = u32_at(pool, 8)? as usize;
    let utf8 = u32_at(pool, 16)? & 0x100 != 0;
    let start = u32_at(pool, 20)? as usize;
    let header = usize::from(u16_at(pool, 2)?);
    require(header >= 28 && ((count == 0 && start == 0)
        || (start >= header + count * 4 && start <= pool.len())),
        "Malformed resource string pool")?;
    let offsets = bytes(pool, header, count * 4)?;
    offsets.chunks_exact(4).map(|offset| {
        let mut at = start + u32_at(offset, 0)? as usize;
        let size = pool_length(pool, &mut at, utf8)?;
        if utf8 {
            let size = pool_length(pool, &mut at, true)?;
            Ok(std::str::from_utf8(bytes(pool, at, size)?)?.to_owned())
        } else {
            let units = bytes(pool, at, size * 2)?.chunks_exact(2)
                .map(|x| u16::from_le_bytes([x[0], x[1]])).collect::<Vec<_>>();
            Ok(String::from_utf16(&units)?)
        }
    }).collect()
}

fn manifest_ids(manifest: &[u8]) -> Result<BTreeSet<u32>> {
    let mut found = BTreeSet::new();
    for chunk in chunks(manifest, root_header(manifest, 3, 8)?) {
        let (kind, header, data) = chunk?;
        if kind != 0x102 { continue; }
        let first = usize::from(u16_at(data, header + 8)?);
        let stride = usize::from(u16_at(data, header + 10)?);
        let count = usize::from(u16_at(data, header + 12)?);
        require(header >= 16 && first >= 20 && stride >= 20,
            "Malformed Android manifest attributes")?;
        bytes(data, header + first, stride * count)?;
        for index in 0..count {
            let at = header + first + stride * index;
            if matches!(bytes(data, at + 15, 1)?[0], 1 | 2 | 7 | 8) {
                found.insert(u32_at(data, at + 16)?);
            }
        }
    }
    Ok(found)
}

type MaskedBytes<'a> = (&'a [u8], &'a [u8]);

#[derive(Default)]
struct Package<'a> {
    metadata: Vec<MaskedBytes<'a>>,
    values: BTreeMap<(u32, &'a [u8]), MaskedBytes<'a>>,
    names: BTreeMap<u32, String>,
    public: BTreeSet<u32>,
    overlay: bool,
}

fn parse(table: &[u8]) -> Result<Package<'_>> {
    let header = root_header(table, 2, 12)?;
    let mut result = Package::default();
    result.metadata.push((bytes(table, 0, 4)?, bytes(table, 8, header.saturating_sub(8))?));
    for chunk in chunks(table, header) {
        let (kind, base, data) = chunk?;
        if kind != 0x200 {
            result.metadata.push((data, &[]));
            continue;
        }
        require(base >= 284, "Truncated Android resource package header")?;
        result.metadata.push((&data[..4], &data[8..base]));
        let package_prefix = u32_at(data, 8)? << 24;
        let mut children = chunks(data, base);
        let type_pool = children.next().transpose()?.ok_or("Missing resource type/key pools")?;
        let key_pool = children.next().transpose()?.ok_or("Missing resource type/key pools")?;
        require(type_pool.0 == 1 && key_pool.0 == 1, "Missing resource type/key pools")?;
        result.metadata.push((type_pool.2, &[]));
        let types = pool_strings(type_pool.2)?;
        let keys = pool_strings(key_pool.2)?;
        for child in children {
            let (kind, head, data) = child?;
            if kind != 0x201 {
                result.metadata.push((data, &[]));
                result.overlay |= matches!(kind, 0x204 | 0x205);
                if kind == 0x202 {
                    require(head >= 16, "Truncated Android resource type spec")?;
                    let prefix = package_prefix | (u32::from(bytes(data, 8, 1)?[0]) << 16);
                    require((data.len() - head) % 4 == 0, "Malformed resource type spec")?;
                    for (index, mask) in data[head..].chunks_exact(4).enumerate() {
                        if u32_at(mask, 0)? & 0x4000_0000 != 0 {
                            result.public.insert(prefix | index as u32);
                        }
                    }
                }
                continue;
            }
            let fields = bytes(data, 8, 2)?;
            let type_id = fields[0];
            require(fields[1] == 0, "Unexpected index encoding for a minimum-API-28 table")?;
            let count = u32_at(data, 12)? as usize;
            let entry_start = u32_at(data, 16)? as usize;
            result.metadata.push((&data[..4], &data[8..head]));
            let configuration = data.get(20..head).ok_or("Truncated resource configuration")?;
            require(entry_start >= head + count * 4 && entry_start <= data.len(),
                "Malformed resource value offsets")?;
            for (index, offset) in bytes(data, head, count * 4)?.chunks_exact(4).enumerate() {
                let offset = u32_at(offset, 0)?;
                if offset == u32::MAX { continue; }
                let begin = entry_start + offset as usize;
                let size = usize::from(u16_at(data, begin)?);
                let flags = u16_at(data, begin + 2)?;
                let key = u32_at(data, begin + 4)? as usize;
                require(flags & 8 == 0, "Unexpected compact resource encoding")?;
                let value = begin + size;
                let end = if flags & 1 != 0 {
                    require(size >= 16, "Truncated complex resource entry")?;
                    value + u32_at(data, begin + 12)? as usize * 12
                } else {
                    require(size >= 8, "Truncated resource entry")?;
                    let value_size = usize::from(u16_at(data, value)?);
                    require(value_size >= 8, "Truncated typed resource value")?;
                    value + value_size
                };
                require(end <= data.len() && end >= begin + 8, "Truncated typed resource value")?;
                let rid = package_prefix | (u32::from(type_id) << 16) | index as u32;
                let type_name = type_id.checked_sub(1).and_then(|id| types.get(usize::from(id)))
                    .ok_or("Invalid resource type index")?;
                let key_name = keys.get(key).ok_or("Invalid resource key index")?;
                let name = format!("{type_name}/{key_name}");
                let registered = result.names.entry(rid).or_insert_with(|| name.clone());
                require(*registered == name, "Inconsistent name across configurations")?;
                if flags & 2 != 0 { result.public.insert(rid); }
                // Omit only the physical index into the key string pool.
                require(result.values.insert((rid, configuration),
                    (&data[begin..begin + 4], &data[begin + 8..end])).is_none(),
                    format!("Duplicate resource value for ID {rid:#010x}"))?;
            }
        }
    }
    Ok(result)
}

fn values_xml(dir: &Path) -> Result<Vec<PathBuf>> {
    match fs::read_dir(dir) {
        Ok(entries) => Ok(entries.filter_map(|entry| match entry {
            Ok(entry) if entry.path().extension().is_some_and(|ext| ext == "xml") => Some(Ok(entry.path())),
            Ok(_) => None,
            Err(error) => Some(Err(error)),
        }).collect::<std::io::Result<Vec<_>>>()?),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(Vec::new()),
        Err(error) => Err(error.into()),
    }
}

pub fn verify(
    original: &[u8], optimized: &[u8], manifest: &[u8], app_values: Option<&Path>,
) -> Result<Value> {
    let app = repo_root().join("android/app");
    let mut paths = if let Some(dir) = app_values {
        values_xml(dir)?
    } else {
        values_xml(&app.join("src/main/res/values"))?
    };
    if app_values.is_none() {
        paths.push(app.join("build/generated/mail-native/bindings/res/values/mail_product_english.xml"));
    }
    let mut private = BTreeSet::new();
    for path in paths {
        let text = fs::read_to_string(path)?;
        let document = roxmltree::Document::parse(&text)?;
        for node in document.root_element().children().filter(|node| node.is_element()) {
            let tag = node.tag_name();
            if tag.namespace().is_none() && matches!(tag.name(), "string" | "plurals")
                && node.attribute("translatable") != Some("false")
            {
                if let Some(name) = node.attribute("name") {
                    private.insert(format!("{}/{name}", tag.name()));
                }
            }
        }
    }
    let before = parse(original)?;
    let after = parse(optimized)?;
    require(before.metadata == after.metadata && before.public == after.public && before.overlay == after.overlay,
        "Resource package metadata changed")?;
    require(before.values == after.values && before.names.keys().eq(after.names.keys()),
        "Resource IDs, configurations or values changed")?;
    let protected = manifest_ids(manifest)?;
    let mut collapsed = 0;
    for (rid, old) in &before.names {
        let new = &after.names[rid];
        if new == old { continue; }
        let resource_type = old.split('/').next().unwrap_or("");
        require(!before.overlay && private.contains(old) && !protected.contains(rid) && !before.public.contains(rid)
            && *new == format!("{resource_type}/0_resource_name_obfuscated"),
            format!("Published resource name changed: {old}"))?;
        collapsed += 1;
    }
    Ok(json!({"verifiedIds": before.names.len(), "configuredEntries": before.values.len(), "privateNamesCollapsed": collapsed}))
}
