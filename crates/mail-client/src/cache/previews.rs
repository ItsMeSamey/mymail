use super::*;
use mail_backend::pimalaya::live::{cached_preview, prefix_preview, LONG_PEEK};
use std::cell::RefCell;
use std::collections::VecDeque;
use std::time::SystemTime;

// Repeated offline merges can revisit the same old pages without ever
// saving them. Remember only the short result, including genuinely empty
// bodies. Never reuse it after an original has been removed or replaced.
#[derive(PartialEq)]
struct Original {
    path: PathBuf,
    size: u64,
    mid: Option<String>,
    modified: SystemTime,
    #[cfg(unix)]
    identity: (u64, u64, i64, i64),
}

thread_local! {
    static RECENT: RefCell<VecDeque<(Original, Option<String>)>> = const { RefCell::new(VecDeque::new()) };
}

pub(super) fn missing(row: &Value) -> bool {
    row["preview"].as_str().is_none_or(|s| {
        let text = s.trim();
        text.is_empty()
            || row["subject"]
                .as_str()
                .is_some_and(|subject| text == subject.trim())
    })
}

pub(super) fn extract(
    path: PathBuf,
    size: u64,
    mid: Option<&str>,
    budget: &mut usize,
) -> Option<String> {
    let mut file = open_snapshot(&path).ok()?;
    let meta = file.metadata().ok()?;
    if !meta.is_file() || !valid_length(&path, size, meta.len()) {
        return None;
    }
    #[cfg(unix)]
    if !private_snapshot_metadata(&meta, effective_uid()) {
        return None;
    }
    let size = meta.len();
    let len = usize::try_from(size).ok().filter(|n| *n > 0)?;
    let stamp = Original {
        path,
        size,
        mid: mid.map(str::to_owned),
        modified: meta.modified().ok()?,
        #[cfg(unix)]
        identity: {
            use std::os::unix::fs::MetadataExt;
            (meta.dev(), meta.ino(), meta.ctime(), meta.ctime_nsec())
        },
    };
    if let Some(text) = RECENT.with(|recent| {
        recent
            .borrow()
            .iter()
            .find(|(old, _)| old == &stamp)
            .map(|(_, text)| text.clone())
    }) {
        return text;
    }
    // Don't charge the entire shared page budget for a short body followed
    // by a large attachment. Oversized originals only admit a bounded peek.
    let first = len.min(LONG_PEEK as usize);
    *budget = budget.checked_sub(first)?;
    let mut raw = vec![0; first];
    file.read_exact(&mut raw).ok()?;
    let mut text = if first == len {
        cached_preview(&raw, size, mid)
    } else {
        prefix_preview(&raw, size, mid)
    };
    if text.is_none() && first < len && len <= MAX_BYTES {
        *budget = budget.checked_sub(len - first)?;
        raw.resize(len, 0);
        file.read_exact(&mut raw[first..]).ok()?;
        text = cached_preview(&raw, size, mid);
    }
    RECENT.with(|recent| {
        let mut recent = recent.borrow_mut();
        if recent.len() == 256 {
            recent.pop_front();
        }
        recent.push_back((stamp, text.clone()));
    });
    text
}

// Offline loads are projections only. A normal live save will persist
// recovered previews without a competing writer racing the mailbox.
pub(super) fn restore(dir: &Path, owner: &Value, page: &mut Value, budget: &mut usize) {
    if page["owner"] != *owner {
        return;
    }
    let Some(epoch) = page["uidValidity"]
        .as_u64()
        .and_then(|v| u32::try_from(v).ok())
    else {
        return;
    };
    if epoch == 0 || page.get("revision").is_some_and(|r| r[0] != epoch) {
        return;
    }
    let Some(index) = page["folder"].as_u64() else {
        return;
    };
    let Some(folder) = page["folders"][index as usize]["key"]
        .as_str()
        .map(str::to_owned)
    else {
        return;
    };
    let Some(rows) = page["rows"].as_array_mut() else {
        return;
    };
    let prefix = format!("imap:{epoch}:");
    for row in rows
        .iter_mut()
        .filter(|row| row.is_object() && missing(row))
    {
        row["preview"] = json!("");
        let Some(uid) = row["key"].as_str().and_then(|s| s.strip_prefix(&prefix)) else {
            continue;
        };
        if !uid
            .parse::<u32>()
            .is_ok_and(|n| n > 0 && n.to_string() == uid)
        {
            continue;
        }
        let Some(size) = row["bytes"].as_u64() else {
            continue;
        };
        if !matches!(row.get("mid"), Some(Value::String(_) | Value::Null)) {
            continue;
        }
        let mid = row["mid"].as_str().map(str::to_owned);
        let doc = document_key(owner, &folder, uid, &mid, size, Some(epoch));
        if row["doc"] != doc {
            continue;
        }
        if let Some(text) = extract(dir.join(doc), size, mid.as_deref(), budget) {
            row["preview"] = Value::String(text);
        }
    }
}
