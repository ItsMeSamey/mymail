use super::*;

const STANDARD: &[(&str, &str)] = &[
    ("inbox", "Inbox"),
    ("starred", "Starred"),
    ("important", "Important"),
    ("drafts", "Drafts"),
    ("sent", "Sent"),
    ("archive", "Archive"),
    ("all", "All Mail"),
    ("spam", "Spam"),
    ("trash", "Trash"),
];

fn role(folder: &Value) -> Option<&'static str> {
    let name = folder["name"].as_str()?.trim().to_ascii_lowercase();
    if name == "inbox" {
        return Some("inbox");
    }
    if let Some((key, _)) = STANDARD.iter().find(|(key, _)| folder["role"] == *key) {
        return Some(key);
    }
    let base = name
        .strip_prefix("[gmail]/")
        .or_else(|| name.strip_prefix("[google mail]/"))
        .unwrap_or(&name);
    Some(match base {
        "sent" | "sent mail" | "sent items" | "sent messages" => "sent",
        "drafts" | "draft" => "drafts",
        "trash" | "deleted items" | "bin" | "deleted messages" => "trash",
        "junk" | "junk e-mail" | "spam" | "junk email" => "spam",
        "archive" | "archives" => "archive",
        "flagged" | "starred" => "starred",
        "important" => "important",
        "all mail" => "all",
        _ => return None,
    })
}

// A unified slot takes one folder per account. Prefer the declared role
// and keep other similarly named folders accessible by their exact keys.
pub(crate) fn label_folders(folders: &mut [Value]) {
    let mut chosen = std::collections::BTreeMap::new();
    for (i, f) in folders.iter().enumerate() {
        let Some(key) = role(f) else { continue };
        let rank = if f["role"] == key { 0 } else { 1 };
        let target = chosen.entry(key).or_insert((rank, i));
        if rank < target.0 {
            *target = (rank, i);
        }
    }
    // The role map has at most the nine standard slots. Avoid allocating
    // and folding every provider name a second time for custom folders.
    for (i, f) in folders.iter_mut().enumerate() {
        let Some(raw) = f["key"].as_str() else {
            continue;
        };
        let slot = chosen.iter().find_map(|(&key, &(_, index))| (index == i).then_some(key));
        f["unifiedFolder"] = Value::String(match slot {
            Some(key) => key.to_owned(),
            None => format!("custom:{raw}"),
        });
    }
}

fn metadata(dir: &Path, id: &Value) -> Option<Value> {
    let mut page = json_file(&dir.join("page"))?;
    if page["owner"] != *id || !page["rows"].is_array() {
        return None;
    }
    label_folders(page["folders"].as_array_mut()?);
    Some(page)
}

fn page_at(dir: &Path, id: &Value, latest: &mut Value, index: usize, number: u32) -> Option<Value> {
    let key = latest["folders"][index]["key"].as_str()?;
    if latest.get("revision").is_some()
        || latest["folder"] != index
        || latest["number"].as_u64().unwrap_or(1) != u64::from(number)
    {
        let mut page = stored_page(dir, id, key, number).or_else(|| {
            (number != 1)
                .then(|| stored_page(dir, id, key, 1))
                .flatten()
        })?;
        page["folders"] = latest["folders"].take();
        page["folder"] = json!(index);
        page["accountCounts"] = latest["accountCounts"].take();
        *latest = page;
    }
    Some(latest.take())
}

pub(super) fn snapshot(dir: &Path, id: &Value, source: &Value) -> Option<Value> {
    let inbox = source["inbox"] == true;
    let exact = source["folderKey"].as_str();
    let mut latest = metadata(dir, id)?;
    let (index, number) = if inbox || exact.is_some() {
        let index = latest["folders"]
            .as_array()?
            .iter()
            .position(|f| match exact {
                Some(key) => f["key"] == key,
                None => f["unifiedFolder"] == "inbox",
            })?;
        let number = u32::try_from(source["number"].as_u64().unwrap_or(1)).ok()?.max(1);
        (index, number)
    } else if latest.get("revision").is_some() {
        (
            latest["folder"].as_u64()? as usize,
            u32::try_from(latest["number"].as_u64()?).ok()?,
        )
    } else {
        return Some(latest);
    };
    page_at(dir, id, &mut latest, index, number)
}
pub fn unified(request: &Value) -> Result<Value, &'static str> {
    let root = cache_root(request)?;
    let accounts = request["id"].as_array().ok_or("Missing accounts")?;
    let mut rows = Vec::new();
    let mut account_counts = Vec::new();
    let mut preview_budget = MAX_BYTES;
    let selected = request["unifiedFolder"].as_str().unwrap_or("inbox");
    let mut available =
        std::collections::BTreeMap::from([("inbox".to_owned(), "Inbox".to_owned())]);
    for (index, record) in accounts.iter().enumerate() {
        let Some(id) = account(record) else { continue };
        let directory = root.join(key(&id));
        let mut latest = metadata(&directory, &id).unwrap_or_default();
        let hidden: std::collections::BTreeSet<_> = record["hiddenFolders"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(Value::as_str)
            .collect();
        let mut source_index = None;
        if let Some(folders) = latest["folders"].as_array() {
            for (i, f) in folders.iter().enumerate() {
                let Some(slot) = f["unifiedFolder"].as_str() else {
                    continue;
                };
                if slot != "inbox" && !hidden.is_empty() {
                    use sha2::{Digest, Sha256};
                    let raw = f["key"].as_str().unwrap_or_default();
                    if hidden.contains(format!("{:x}", Sha256::digest(raw)).as_str()) {
                        continue;
                    }
                }
                available
                    .entry(slot.to_owned())
                    .or_insert_with(|| f["name"].as_str().unwrap_or(slot).to_owned());
                if slot == selected {
                    source_index = Some(i);
                }
            }
        }
        let mut page = source_index.and_then(|i| page_at(&directory, &id, &mut latest, i, 1));
        // page_at moves the provider metadata only on success. A missing
        // page still needs the exact folder list and counts in the drawer.
        if let Some(view) = page.as_mut() {
            previews::restore(&directory, &id, view, &mut preview_budget);
        }
        let metadata = page.as_mut().unwrap_or(&mut latest);
        let mut entry = json!({"index":index,"owner":{"host":id[0],"user":id[1]},"folder":source_index});
        entry["folders"] = metadata["folders"].take();
        entry["counts"] = metadata["accountCounts"].take();
        let current = source_index.and_then(|i| entry["folders"][i]["key"].as_str())
            .is_some_and(|key| !pending_transfer(&directory, key).exists());
        // A cached header (even one with a snippet) is not proof of an offline body.
        entry["missingBodies"] = json!(page.as_ref().and_then(|p| p["rows"].as_array())
            .is_some_and(|rows| rows.iter().any(|row| {
                let (Some(doc), Some(bytes)) = (row["doc"].as_str(), row["bytes"].as_u64()) else { return false };
                doc.len() == 16 && doc.bytes().all(|b| b.is_ascii_hexdigit()) &&
                    row["key"].as_str().is_some_and(|k| k.starts_with("imap:")) &&
                    !complete_file(&directory.join(doc), bytes)
            })));
        entry["cached"] = json!(page.is_some());
        entry["refreshRequired"] = json!(page.is_some() && !current);
        account_counts.push(entry);
        let Some(mut page) = page else {
            continue;
        };
        let folder = page["folder"].take();
        if let Value::Array(mut source) = page["rows"].take() {
            source.retain(|row| row["id"].is_u64() && row["key"].is_string());
            for row in &mut source {
                row["sourceId"] = row["id"].take();
                row["folder"] = folder.clone();
                row["accountIndex"] = json!(index);
            }
            if rows.is_empty() {
                rows = source;
            } else {
                rows.append(&mut source);
            }
        }
    }
    let unread = order_rows(&mut rows);
    let server_unread = (!account_counts.is_empty())
        .then(|| {
            account_counts.iter().try_fold(0u64, |sum, entry| {
                let counts = &entry["counts"];
                if counts["scope"] != "inbox-and-declared-starred"
                    || !counts["observedAtMillis"].is_u64()
                {
                    return None;
                }
                sum.checked_add(counts["unread"].as_u64()?)
            })
        })
        .flatten();
    let mut folders = Vec::new();
    for &(key, name) in STANDARD {
        if available.remove(key).is_some() {
            folders.push(json!({"id":folders.len(),"key":key,"name":name}));
        }
    }
    for (key, name) in available {
        folders.push(json!({"id":folders.len(),"key":key,"name":name}));
    }
    let index = folders
        .iter()
        .position(|f| f["key"] == selected)
        .ok_or("Folder no longer available")?;
    let count = if selected == "inbox" {
        server_unread
    } else {
        None
    };
    // These trees are already JSON. Serializing them through json! again
    // duplicates every message, preview and account folder during refresh.
    let mut view = json!({"unified":true,"unifiedFolder":selected,"folder":index,
        "unread":count,"unreadOnPage":unread});
    view["folders"] = Value::Array(folders);
    view["rows"] = Value::Array(rows);
    view["accountCounts"] = Value::Array(account_counts);
    Ok(view)
}

fn order_rows(rows: &mut [Value]) -> usize {
    // Stable ordering preserves account and source order on tied or missing dates.
    rows.sort_by_cached_key(|row| std::cmp::Reverse(row["date"].as_i64()));
    let mut unread = 0;
    for (id, row) in rows.iter_mut().enumerate() {
        row["id"] = json!(id);
        unread += usize::from(row["read"] == false);
    }
    unread
}

#[test]
fn refresh_orders_ties_without_rebinding_sources() {
    let mut rows = [
        json!({"accountIndex":0,"sourceId":0,"date":null,"read":false}),
        json!({"accountIndex":0,"sourceId":1,"date":4,"read":true}),
        json!({"accountIndex":1,"sourceId":0,"date":6,"read":false}),
        json!({"accountIndex":1,"sourceId":1,"date":4}),
        json!({"accountIndex":1,"sourceId":2,"date":null,"read":true}),
    ];
    for _ in 0..2 {
        assert_eq!(order_rows(&mut rows), 2);
        for (id, (account, source)) in [(1,0),(0,1),(1,1),(0,0),(1,2)].into_iter().enumerate() {
            assert_eq!(rows[id]["id"], id);
            assert_eq!(rows[id]["accountIndex"], account);
            assert_eq!(rows[id]["sourceId"], source);
        }
    }
}

#[test]
fn unified_folders_keep_provider_paths_and_account_visibility() {
    use sha2::{Digest, Sha256};
    let root = std::env::temp_dir().join(format!("unified-folders-{}", std::process::id()));
    let mut owners = Vec::new();
    for (i, sent) in ["[Gmail]/Sent Mail", "Envoyés"].into_iter().enumerate() {
        let user = format!("owner{i}");
        let id = identity("example.org", &user);
        let dir = root.join("bettermail-v1").join(key(&id));
        fs::create_dir_all(&dir).unwrap();
        let mut folders = vec![
            json!({"key":"INBOX","name":"Inbox"}),
            json!({"key":sent,"name":sent}),
            json!({"key":"Expenses","name":"Expenses"}),
        ];
        if i == 1 {
            folders[1]["role"] = json!("sent");
            folders.insert(0, json!({"name":"Sent","key":"Sent"}));
        }
        let page = json!({"owner":id,"folders":folders,"folder":1+i,"number":1,"cached":true,
            "rows":[{"key":"imap:8:5","id":0,"subject":user,"date":i}]});
        write(&dir.join("page"), page.to_string().as_bytes()).unwrap();
        owners.push(json!({"host":"example.org","user":user}));
    }
    let mut req = json!({"path":root,"id":owners,"unifiedFolder":"sent"});
    let view = unified(&req).unwrap();
    assert_eq!(view["rows"].as_array().unwrap().len(), 2);
    assert_eq!(view["rows"][0]["folder"], 2);
    assert_eq!(view["rows"][1]["folder"], 1);
    assert_eq!(
        view["accountCounts"][1]["folders"][0]["unifiedFolder"],
        "custom:Sent"
    );
    assert_eq!(
        view["accountCounts"][1]["folders"][2]["unifiedFolder"],
        "sent"
    );
    let mut cache = Cache::default();
    let exact = cache
        .open(&json!({"path":root,"id":owners[1],"changes":{"folderKey":"Envoyés"}}))
        .unwrap();
    assert_eq!(exact["rows"][0]["subject"], "owner1");
    assert_eq!(exact["folder"], 2);
    assert_eq!(
        cache
            .open(&json!({"path":root,"id":owners[1],"changes":{"folderKey":"Envoyes"}}))
            .unwrap()["empty"],
        true
    );
    req["id"][1]["hiddenFolders"] = json!([format!("{:x}", Sha256::digest("Envoyés"))]);
    let filtered = unified(&req).unwrap();
    assert_eq!(filtered["rows"].as_array().unwrap().len(), 1);
    assert_eq!(filtered["rows"][0]["subject"], "owner0");
    assert!(filtered["accountCounts"][1]["folder"].is_null());
    req["unifiedFolder"] = json!("custom:Expenses");
    let uncached = unified(&req).unwrap();
    assert_eq!(uncached["accountCounts"][0]["cached"], false);
    assert_eq!(uncached["accountCounts"][0]["folder"], 2);
    assert!(uncached["rows"].as_array().unwrap().is_empty());
    fs::remove_dir_all(root).unwrap();
}

#[test]
fn partial_unified_view_retains_owner_counts_and_only_current_rows() {
    let root = std::env::temp_dir().join(format!("mymail-partial-folders-{}", std::process::id()));
    let mut records = Vec::new();
    for i in 0..4 {
        let user = format!("owner{i}");
        records.push(json!({"host":"mail.invalid","user":user}));
        if i == 3 { continue; } // No local mailbox for this account.
        let id = identity("mail.invalid", &user);
        let dir = root.join("bettermail-v1").join(key(&id));
        fs::create_dir_all(&dir).unwrap();
        let latest = json!({"owner":id, "folders":[
            {"key":"Sent","name":"Sent"},{"key":"INBOX","name":"Inbox"},
            {"key":"Out","name":"Outgoing","role":"sent"}],
            "folder":2, "number":1, "revision":[3,1,9], "rows":[],
            "accountCounts":{"scope":"inbox-and-declared-starred","observedAtMillis":42,"unread":i}});
        write(&dir.join("page"), &serde_json::to_vec(&latest).unwrap()).unwrap();
        if i == 2 { continue; } // Folder metadata only.
        let inbox = json!({"owner":id,"folders":[{"key":"INBOX","name":"Inbox"}],
            "folder":0,"number":1,"revision":[3,1,9],"accountCounts":{"unread":999},
            "rows":[{"key":"imap:3:8","id":0,"subject":user,"read":false}]});
        write(&page_file(&dir,"INBOX",1), &serde_json::to_vec(&inbox).unwrap()).unwrap();
        let state = if i == 0 { "[3,1,9]" } else { "[4,1,9]" }; // Stale UID epoch.
        write(&folder_state(&dir,"INBOX"), state.as_bytes()).unwrap();
        write(&pending_transfer(&dir,"INBOX"), b"1").unwrap();
    }
    let request = json!({"path":root,"id":records});
    let view = unified(&request).unwrap();
    assert_eq!(view, unified(&request).unwrap());
    assert_eq!(view["rows"].as_array().unwrap().len(), 1);
    assert_eq!(view["rows"][0]["subject"], "owner0");
    assert_eq!(view["rows"][0]["folder"], 1);
    assert_eq!(view["unreadOnPage"], 1);
    assert!(view["unread"].is_null());
    for i in 0..3usize {
        let entry = &view["accountCounts"][i];
        assert_eq!(entry["counts"]["unread"], i);
        assert_eq!(entry["folders"][0]["unifiedFolder"], "custom:Sent");
        assert_eq!(entry["folders"][2]["unifiedFolder"], "sent");
        assert_eq!(entry["folder"], 1);
        assert_eq!(entry["cached"], i == 0);
        assert_eq!(entry["refreshRequired"], i == 0);
    }
    assert!(view["accountCounts"][3]["folders"].is_null());
    assert!(view["accountCounts"][3]["counts"].is_null());
    fs::remove_dir_all(root).unwrap();
}
