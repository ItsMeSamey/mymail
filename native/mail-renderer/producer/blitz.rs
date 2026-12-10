//! Materialize Mail's three Blitz-derived compiler inputs under the prepare lock.

use std::{
    fs::{self, File},
    io::{self, Read, Write},
    os::unix::fs::symlink,
    path::Path,
    process::{Command, Stdio},
};

use crate::{Result, TempDir, checked_digest, env_path, hex, openssl, raw_file_digest, run};

const REV: &str = include_str!("../upstream/blitz.rev").trim_ascii();
pub(crate) const PREFIX: &str = "packages/blitz-dom/src/";

struct Input {
    path: &'static str,
    size: usize,
    digest: &'static str,
}

struct Module {
    name: &'static str,
    size: usize,
    digest: &'static str,
    // Inputs for the combined module must be concatenated in this order.
    inputs: &'static [Input],
}

const OUTPUT: &[Module] = &[
    Module {
        name: "stylo_data.rs",
        size: 3779,
        digest: "0bec6d67829ddc61c28c3867eab60c75aec093ae93c9021b9eb1d8459e6eb65f",
        inputs: &[Input {
            path: "node/stylo_data.rs",
            size: 4516,
            digest: "e9813223b5f9b62473c57323fb91031429b9e77a85efd019682756624fd97776",
        }],
    },
    Module {
        name: "stylo_dom.rs",
        size: 19935,
        digest: "b894262c4fc79975f61644f2b45324f8b2b90d515d4175a3a8dddf5bf81e0fa3",
        inputs: &[Input {
            path: "stylo/dom.rs",
            size: 25017,
            digest: "c41f44e184c5f3973e45af7c18903864d3cb7ba2fa5ae62e3be840752c30ee80",
        }],
    },
    Module {
        name: "styling.rs",
        size: 18659,
        digest: "4badf52c9cad179ab61ae2db60accd057468e37d73eac188e31fef254f4f52b8",
        inputs: &[
            Input {
                path: "stylo/device.rs",
                size: 3808,
                digest: "65d4cca3db60c8c113feadc88aca0b447f1b09977a6a981efd8b75f5ef45460e",
            },
            Input {
                path: "stylo/traversal.rs",
                size: 18016,
                digest: "3724d9651b35dd7042f4b48aa6550fb81e18195dd7af1a4d1b0df17dbd7465b4",
            },
        ],
    },
];

fn bytes_digest(bytes: &[u8]) -> Result<String> {
    let mut child = openssl().stdin(Stdio::piped()).stdout(Stdio::piped()).spawn()?;
    let written = child.stdin.take().expect("piped OpenSSL input").write_all(bytes);
    let digest = checked_digest(child.wait_with_output()?)?;
    written?;
    Ok(hex(digest))
}

fn read_bounded(reader: impl Read, size: usize) -> io::Result<Vec<u8>> {
    let mut data = Vec::with_capacity(size + 1);
    reader.take((size + 1) as u64).read_to_end(&mut data)?;
    Ok(data)
}

pub(crate) fn verified_tree(tree: &Path) -> Result<()> {
    let inventory_error = || format!("Incorrect Blitz module inventory: {}", tree.display());
    if !tree.symlink_metadata()?.is_dir() {
        return Err(inventory_error().into());
    }
    let mut count = 0;
    for entry in fs::read_dir(tree)? {
        let name = entry?.file_name();
        if !OUTPUT.iter().any(|module| name == module.name) {
            return Err(inventory_error().into());
        }
        count += 1;
    }
    if count != OUTPUT.len() {
        return Err(inventory_error().into());
    }
    for module in OUTPUT {
        let path = tree.join(module.name);
        let metadata = path.symlink_metadata()?;
        if !metadata.is_file() || metadata.len() != module.size as u64 {
            return Err(format!("Incorrect Blitz module: {}", module.name).into());
        }
        let bytes = read_bounded(File::open(path)?, module.size)?;
        if bytes.len() != module.size || bytes_digest(&bytes)? != module.digest {
            return Err(format!("Incorrect Blitz module: {}", module.name).into());
        }
    }
    Ok(())
}

fn fetch(input: &Input) -> Result<Vec<u8>> {
    let url = format!("https://raw.githubusercontent.com/DioxusLabs/blitz/{REV}/{PREFIX}{}", input.path);
    let mut child = Command::new("curl")
        .args([
            "--disable", "--fail", "--silent", "--show-error", "--location",
            "--proto", "=https", "--proto-redir", "=https", "--max-time", "30",
        ])
        .arg(url)
        .stdout(Stdio::piped())
        .spawn()?;
    let data = read_bounded(child.stdout.take().expect("piped curl output"), input.size);
    if data.as_ref().map_or(true, |data| data.len() > input.size) {
        // Stop an oversized or failed response after reading no more than size + 1.
        let _ = child.kill();
    }
    let status = child.wait()?;
    let data = data?;
    if !status.success() && data.len() <= input.size {
        return Err(format!("Could not fetch upstream Blitz blob {}: {status}", input.path).into());
    }
    Ok(data)
}

pub fn prepare(root: &Path, generated: &Path, offline: bool) -> Result<()> {
    prepare_from(root, generated, env_path("MAIL_BLITZ_SOURCE").as_deref(), offline)
}

pub(crate) fn prepare_from(
    root: &Path,
    generated: &Path,
    source: Option<&Path>,
    offline: bool,
) -> Result<()> {
    let root = root.canonicalize()?;
    let patch = root.join("upstream/blitz.patch");
    let mut recipe_bytes = [0; 96];
    recipe_bytes[..32].copy_from_slice(&raw_file_digest(&root.join("producer/blitz.rs"))?);
    recipe_bytes[32..64].copy_from_slice(&raw_file_digest(&patch)?);
    recipe_bytes[64..].copy_from_slice(&raw_file_digest(&root.join("upstream/blitz.rev"))?);
    let name = format!("blitz-{}", bytes_digest(&recipe_bytes)?);
    let destination = generated.join(&name);
    let active = generated.join("blitz");
    let present = match destination.symlink_metadata() {
        Ok(_) => {
            verified_tree(&destination)?;
            if fs::read_link(&active).is_ok_and(|path| path.as_path() == Path::new(&name)) {
                return Ok(());
            }
            true
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => false,
        Err(error) => return Err(error.into()),
    };

    let work = TempDir::new(generated)?;
    if !present {
        let cache = generated.join(format!("blitz-input-{REV}"));
        let cached_download = work.path().join("download");
        let modules = work.path().join("modules");
        fs::create_dir(&modules)?;
        for module in OUTPUT {
            let mut output = File::create(modules.join(module.name))?;
            for input in module.inputs {
                let cached = cache.join(input.digest);
                let (data, downloaded) = if let Some(source) = source {
                    let file = File::open(source.join(PREFIX).join(input.path))?;
                    (read_bounded(file, input.size)?, false)
                } else if cached.try_exists()? {
                    (read_bounded(File::open(&cached)?, input.size)?, false)
                } else if offline {
                    return Err(format!(
                        "Offline build needs MAIL_BLITZ_SOURCE or cached Blitz {}", input.path
                    ).into());
                } else {
                    (fetch(input)?, true)
                };
                if data.len() != input.size || bytes_digest(&data)? != input.digest {
                    return Err(format!("Incorrect upstream Blitz blob: {}", input.path).into());
                }
                if downloaded {
                    fs::create_dir_all(&cache)?;
                    fs::write(&cached_download, &data)?;
                    fs::rename(&cached_download, cached)?;
                }
                output.write_all(&data)?;
            }
        }
        run(Command::new("patch")
            .args(["--batch", "--silent", "--forward", "--fuzz=0", "-p1", "-i"])
            .arg(&patch)
            .current_dir(&modules))?;
        verified_tree(&modules)?;
        fs::rename(modules, destination)?;
    }

    let replacement = work.path().join("link");
    symlink(&name, &replacement)?;
    fs::rename(replacement, active)?;
    Ok(())
}
