use sha2::{Digest, Sha256};
use std::{
    error::Error,
    fs,
    io::{Read, Write},
    path::{Path, PathBuf},
    time::Duration,
};
use tempfile::NamedTempFile;

pub struct Inputs {
    pub cache: PathBuf,
    pub offline: bool,
}

impl Inputs {
    pub fn read(
        &self,
        url: &str,
        checksum: &str,
        local: &[PathBuf],
    ) -> Result<Vec<u8>, Box<dyn Error>> {
        if checksum.len() != 64
            || !checksum.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err(format!("Invalid SHA-256 for {url}").into());
        }
        let cached = self.cache.join(checksum);
        let candidate = local
            .iter()
            .chain(std::iter::once(&cached))
            .find(|path| path.is_file());
        let data = if let Some(path) = candidate {
            fs::read(path)?
        } else if self.offline {
            return Err(format!("Offline build needs {url} in {}", cached.display()).into());
        } else {
            if !url.starts_with("https://") {
                return Err(format!("Distribution input requires HTTPS: {url}").into());
            }
            let mut data = Vec::new();
            ureq::get(url)
                .timeout(Duration::from_secs(90))
                .call()?
                .into_reader()
                .read_to_end(&mut data)?;
            data
        };

        if format!("{:x}", Sha256::digest(&data)) != checksum {
            return Err(format!("Incorrect SHA-256 for {url}").into());
        }
        if !cached.exists() {
            write_atomic(&cached, &data)?;
        }
        Ok(data)
    }
}

pub fn write_atomic(path: &Path, data: &[u8]) -> Result<(), Box<dyn Error>> {
    let parent = path
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent)?;
    let mut temporary = NamedTempFile::new_in(parent)?;
    temporary.write_all(data)?;
    temporary.persist(path)?;
    Ok(())
}
