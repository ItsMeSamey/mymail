fn main() {
    println!("cargo:rerun-if-changed=src/catalog_build.rs");
    #[cfg(feature = "mime-catalog")]
    generate_catalog();
}

#[cfg(feature = "mime-catalog")]
fn generate_catalog() {
    use std::{collections::BTreeMap, env, fs, path::PathBuf};

    println!("cargo:rerun-if-changed=src/mime_catalog.tsv");
    let mut forward = BTreeMap::new();
    let mut reverse = BTreeMap::new();
    for line in include_str!("mime_catalog.tsv").lines().filter(|line| !line.starts_with('#')) {
        let (extension, mime) = line.split_once('\t').unwrap();
        assert!(line.is_ascii() && !line.contains('\0'));
        forward.entry(extension).or_insert(mime);
        reverse.entry(mime).or_insert(extension);
    }

    // Intern strings once. The read-only indices contain offsets and need no relocations.
    let out = PathBuf::from(env::var_os("OUT_DIR").unwrap());
    let mut pool = Vec::new();
    let mut offsets = BTreeMap::new();
    let mut keys: Vec<_> = forward.keys().chain(reverse.keys()).copied().collect();
    // Compare from the end, longest match first, so a suffix can share the
    // preceding string's bytes and NUL terminator.
    keys.sort_unstable_by(|a, b| b.bytes().rev().cmp(a.bytes().rev()));
    let mut previous: Option<&str> = None;
    for key in keys {
        if !previous.is_some_and(|s| s.ends_with(key)) {
            pool.extend_from_slice(key.as_bytes());
            pool.push(0);
        }
        let offset = pool.len() - 1 - key.len();
        offsets.insert(key, u16::try_from(offset).unwrap());
        previous = Some(key);
    }
    fs::write(out.join("mime_pool"), pool).unwrap();
    for (file, entries) in [("mime_forward", forward), ("mime_reverse", reverse)] {
        let mut bytes = Vec::with_capacity(entries.len() * 4);
        for (key, value) in entries {
            bytes.extend(offsets[key].to_le_bytes());
            bytes.extend(offsets[value].to_le_bytes());
        }
        fs::write(out.join(file), bytes).unwrap();
    }
}
