// Only explicit user requests may contact image hosts. The document itself never has network access.
use crate::cache;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::Read,
    net::{IpAddr, ToSocketAddrs},
    path::Path,
    time::{Duration, Instant},
};

const MARK: &str = "<!--bm-image:";
const MAX: usize = 2 * 1024 * 1024;

fn public(ip: IpAddr) -> bool {
    match ip.to_canonical() {
        IpAddr::V4(v) => {
            !v.is_private()
                && !v.is_loopback()
                && !v.is_link_local()
                && !v.is_documentation()
                && !matches!(
                    v.octets(),
                    [0 | 224..=255, ..] | [100, 64..=127, ..] | [198, 18..=19, ..] | [192, 0, 0, _]
                )
        }
        IpAddr::V6(v) => {
            (0x2000..0x4000).contains(&v.segments()[0])
                && !matches!(v.segments(), [0x2001, 0 | 0xdb8, ..] | [0x2002, ..])
        }
    }
}

fn allowed(src: &str) -> bool {
    src.len() <= 4096 && url::Url::parse(src).is_ok_and(|u|
        u.scheme()=="https" && u.port().is_none() && u.username().is_empty() && u.password().is_none()
        && matches!(u.host(), Some(url::Host::Domain(name)) if name.contains('.') && !name.ends_with(".local")))
}

pub fn marker(src: &str) -> Option<String> {
    allowed(src).then(|| format!("{MARK}{}-->", STANDARD.encode(src)))
}

pub fn raster(bytes: &[u8]) -> Option<String> {
    if bytes.len() > MAX {
        return None;
    }
    let kind = if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "png"
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        "jpeg"
    } else if bytes.starts_with(b"GIF89a") || bytes.starts_with(b"GIF87a") {
        "gif"
    } else if bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP") {
        "webp"
    } else {
        return None;
    };
    Some(format!(
        "<img src=\"data:image/{kind};base64,{}\">",
        STANDARD.encode(bytes)
    ))
}

fn fetch(agent: &ureq::Agent, src: &str) -> Option<Vec<u8>> {
    let r = agent.get(src).call().ok()?;
    if r.status() != 200 {
        return None;
    }
    let mut bytes = vec![];
    r.into_reader()
        .take((MAX + 1) as u64)
        .read_to_end(&mut bytes)
        .ok()?;
    (bytes.len() <= MAX).then_some(bytes)
}

fn trim(dir: &Path) {
    let Ok(files) = fs::read_dir(dir) else { return };
    let mut files: Vec<_> = files
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            (e.path().extension()? == "img").then_some((m.modified().ok()?, m.len(), e.path()))
        })
        .collect();
    files.sort_unstable();
    let mut used = 0;
    for (i, (_, size, path)) in files.into_iter().rev().enumerate() {
        used += size;
        if i >= 512 || used > 64 * 1024 * 1024 {
            let _ = fs::remove_file(path);
        }
    }
}

pub fn load(request: &Value) -> Result<Value, &'static str> {
    let dir = Path::new(request["path"].as_str().ok_or("Missing image directory")?);
    if !dir.is_absolute() {
        return Err("Invalid image directory");
    }
    cache::private_dir(dir).map_err(|_| "Image cache unavailable")?;
    let rich = request["id"].as_str().ok_or("Missing document")?;
    let fetch_allowed = request["enabled"] == true;
    let agent = ureq::AgentBuilder::new()
        .redirects(0)
        .try_proxy_from_env(false)
        .timeout(Duration::from_secs(4))
        .resolver(|addr: &str| {
            Ok(addr
                .to_socket_addrs()?
                .filter(|a| public(a.ip()))
                .collect::<Vec<_>>())
        })
        .build();
    let start = Instant::now();
    let mut chunks = rich.split(MARK);
    let mut html = chunks.next().unwrap_or_default().to_owned();
    let mut changed = false;
    let mut missing = false;
    for (i, chunk) in chunks.enumerate() {
        let Some((token, tail)) = chunk.split_once("-->") else {
            continue;
        };
        if i < 32 && token.len() < 5600 && html.len() < 6 * 1024 * 1024 {
            let path = dir.join(format!("{:x}.img", Sha256::digest(token)));
            let image = cache::read(&path)
                .and_then(|bytes| raster(&bytes))
                .or_else(|| {
                    if !fetch_allowed || start.elapsed() > Duration::from_secs(10) {
                        return None;
                    }
                    let src = String::from_utf8(STANDARD.decode(token).ok()?).ok()?;
                    if !allowed(&src) {
                        return None;
                    }
                    let bytes = fetch(&agent, &src)?;
                    let image = raster(&bytes)?;
                    if cache::write(&path, &bytes).is_ok() {
                        changed = true;
                    }
                    Some(image)
                });
            if let Some(image) = image {
                html.push_str(&image)
            } else {
                missing = true
            }
        }
        html.push_str(tail);
    }
    if changed {
        trim(dir)
    }
    Ok(json!({"html":html,"missing":missing}))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn remote_images_require_consent_and_cached_images_work_offline() {
        for s in [
            "file:///tmp/x",
            "http://example.org",
            "https://127.0.0.1",
            "https://a:b@example.org",
        ] {
            assert!(marker(s).is_none())
        }
        for s in [
            "127.0.0.1",
            "::1",
            "::ffff:169.254.169.254",
            "10.1.2.3",
            "fd00::1",
        ] {
            assert!(!public(s.parse().unwrap()))
        }
        let dir = std::env::temp_dir().join(format!("bm-img-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let src = "https://example.invalid/photo.png";
        let request = json!({"path":dir,"id":marker(src).unwrap()});
        assert_eq!(load(&request).unwrap()["html"], "");
        let path = dir.join(format!("{:x}.img", Sha256::digest(STANDARD.encode(src))));
        cache::write(&path, b"\x89PNG\r\n\x1a\n").unwrap();
        assert!(load(&request).unwrap()["html"]
            .as_str()
            .unwrap()
            .contains("data:image/png"));
        fs::remove_dir_all(dir).unwrap();
    }
}
