use super::*;
use super::receipt::{Kind,Receipt,digest,load_receipt,receipt_path,save_receipt,clear_receipt};
pub(super) fn valid_key(key: &str) -> bool {
    use base64::{engine::general_purpose::STANDARD, Engine};
    if matches!(key, "theme" | "names" | "textSize" | "lines" | "pageOrder") {
        return true;
    }
    key.split_once('.').is_some_and(|(kind, id)| {
        matches!(kind, "refresh" | "folders" | "label" | "avatar")
            && id.len() == 44
            && STANDARD.decode(id).is_ok_and(|v| v.len() == 32)
    })
}

fn valid_avatar(raw: &str) -> bool {
    use base64::{engine::general_purpose::STANDARD, Engine};
    raw.is_empty()
        || raw.strip_prefix("initials:").is_some_and(|s| {
            (1..=2).contains(&s.chars().count())
                && s.trim() == s
                && !s.chars().any(char::is_control)
        })
        || raw.strip_prefix("jpeg:").is_some_and(|s| {
            s.len() <= 31_336
                && STANDARD
                    .decode(s)
                    .is_ok_and(|v| mail_backend::is_mail_thumbnail(&v))
        })
}

fn valid(key: &str, value: &Value) -> bool {
    if !valid_key(key) {
        return false;
    }
    match key.split('.').next().unwrap_or_default() {
        "theme" => matches!(value.as_i64(), Some(-1 | 1 | 2)),
        "names" => value.is_boolean(),
        "pageOrder" => matches!(value.as_i64(), Some(0..=4)),
        "lines" => matches!(value.as_i64(), Some(2 | 3)),
        "folders" => value.as_array().is_some_and(|ids| {
            ids.len() <= 480 && ids.iter().all(|id| id.as_str().is_some_and(account))
        }),
        "textSize" => matches!(value.as_i64(), Some(80..=160)),
        "refresh" => matches!(value.as_i64(), Some(0..=1440)),
        "label" => value
            .as_str()
            .is_some_and(|s| s.encode_utf16().count() <= 60 && !s.chars().any(char::is_control)),
        "avatar" => value.as_str().is_some_and(valid_avatar),
        _ => false,
    }
}

fn choose<'a>(local: &'a Value, previous: &Value, remote: &'a Value) -> &'a Value {
    // New installations prefer existing settings. Only push a local edit
    // after the first read, or seed a key that has never been published.
    if !local.is_null() && (remote.is_null() || (!previous.is_null() && previous != local)) {
        local
    } else {
        remote
    }
}

// Merge additions and removals against the last common set, so unrelated
// folder choices made while offline survive either device reconnecting first.
fn merge_hidden(local: &Value, previous: &Value, remote: &Value) -> Option<Value> {
    fn keys(value: &Value) -> Option<std::collections::BTreeSet<&str>> {
        value.as_array()?.iter().map(Value::as_str).collect()
    }
    let (a, b, c) = (keys(local)?, keys(previous)?, keys(remote)?);
    let mut result = c;
    for removed in b.difference(&a) {
        result.remove(removed);
    }
    result.extend(a.difference(&b));
    Some(json!(result))
}

fn preference_value(key: &str, local: &Value, previous: &Value, remote: &Value) -> Value {
    if key.starts_with("folders.") && valid(key, local) && valid(key, previous) {
        if let Some(merged) = merge_hidden(local, previous, remote) {
            return merged;
        }
    }
    choose(local, previous, remote).clone()
}

impl DesktopCenteral {
    pub(crate) fn sync_preferences(&self, request: &Value) -> Result<Value, &'static str> {
        let check = || {
            if request["account"] != self.owner.account_public_key || request["localDevice"]!=self.client.local
            {
                return Err(CHANGED);
            }
            Ok(())
        };
        let keys = request["keys"]
            .as_array()
            .filter(|v| v.len() <= 5 + 4 * 64)
            .ok_or(BAD)?;
        check()?;
        // Same exclusion as credentials, including multiple GUI processes.
        let _lock=Self::lock_sync()?;
        let receipt_path=receipt_path(Kind::Preference)?;
        if let Some(r)=load_receipt(&receipt_path,Kind::Preference)?{
            if r.account!=self.client.account||r.local!=self.client.local{return Err(direct::UNKNOWN);}
            let actual=self.client.get(Resource::Settings,&r.key).map_err(|_|direct::UNKNOWN)?;
            if !actual.is_some_and(|v|digest(&v)==r.digest){return Err(direct::UNKNOWN);}
            self.verify_preference_owner().map_err(|_|direct::UNKNOWN)?;
            clear_receipt(&receipt_path)?;
            return Ok(json!({"preferences":{},"account":request["account"],"localDevice":self.client.local,"syncReconciled":true}));
        }
        self.client.register_resource(Resource::Settings)?;
        let mut values = json!({});
        for item in keys {
            let key = item.as_str().ok_or(BAD)?;
            if !valid_key(key) {
                return Err(BAD);
            }
            let read = || -> Result<Option<Value>, &'static str> {
                check()?;
                let Some(bytes)=self.client.get(Resource::Settings,key)? else{return Ok(Some(Value::Null));};
                if bytes.len() > 32768 {
                    return Ok(None);
                }
                Ok(serde_json::from_slice(&bytes)
                    .ok()
                    .filter(|v| valid(key, v)))
            };
            let Some(mut remote) = read()? else { continue };
            let local = &request["local"][key];
            let previous = &request["previous"][key];
            let mut value = preference_value(key, local, previous, &remote);
            // A folder value contains many independent choices. Check for
            // intervening edits before replacing the whole set.
            if key.starts_with("folders.") && value != remote {
                let Some(latest) = read()? else { continue };
                if latest != remote {
                    remote = latest;
                    value = preference_value(key, local, previous, &remote);
                }
            }
            if !valid(key, &value) {
                continue;
            }
            if value != remote {
                check()?;
                let bytes=value.to_string();
                let receipt=Receipt{account:self.client.account.clone(),local:self.client.local.clone(),key:key.into(),digest:digest(bytes.as_bytes())};
                save_receipt(&receipt_path,&receipt)?;
                if let Err(error)=self.client.put(Resource::Settings,key,bytes.as_bytes()){
                    if matches!(error,UNAVAILABLE|DENIED|"MySync operation cancelled"){clear_receipt(&receipt_path)?;}
                    return Err(error);
                }
                self.verify_preference_owner().map_err(|_|direct::UNKNOWN)?;
                clear_receipt(&receipt_path)?;
            }
            values[key] = value;
        }
        check()?;
        Ok(json!({"preferences":values,"account":request["account"],"localDevice":self.client.local}))
    }
    fn verify_preference_owner(&self)->Result<(),&'static str>{
        let (current,_)=devices(&self.client.devices(DeviceList::Own)?)?;
        if current.iter().any(|d|d.current&&!d.revoked&&d.id==self.client.local){Ok(())}else{Err(CHANGED)}
    }
}

#[test]
fn preference_changes_are_scoped_and_validated() {
    let (a, b, c, n) = (json!(90), json!(100), json!(110), Value::Null);
    assert_eq!(choose(&a, &n, &c), &c);
    assert_eq!(choose(&a, &a, &c), &c);
    assert_eq!(choose(&a, &b, &c), &a);
    assert_eq!(choose(&a, &n, &n), &a);
    assert!(valid("textSize", &b) && valid("names", &json!(false)));
    assert!((0..=4).all(|n| valid("pageOrder", &json!(n))));
    assert!(!valid("pageOrder", &json!(-1)) && !valid("pageOrder", &json!(5)));
    let interval = "refresh.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    for minutes in [0, 1, 15, 47, 300, 720, 1440] {
        assert!(valid(interval, &json!(minutes)));
    }
    assert!(!valid(interval, &json!(-1)) && !valid(interval, &json!(1441)));
    assert!(!valid("textSize", &json!(161)) && !valid("refresh.bad", &json!(1)));
    assert!(!valid("theme", &json!("1")) && !valid("server", &json!("example.org")));
}

#[test]
fn divergent_folder_preferences_preserve_edits_on_both_devices() {
    assert_eq!(
        merge_hidden(&json!(["new"]), &json!(["old"]), &json!(["old", "remote"])),
        Some(json!(["new", "remote"]))
    );
    assert!(valid("lines", &json!(2)) && valid("lines", &json!(3)) && !valid("lines", &json!(4)));
    assert!(valid(
        "folders.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        &json!(["0".repeat(64)])
    ));
    assert!(!valid("folders.bad", &json!([])));
}

#[test]
fn folder_edits_rebase_on_unseen_remote_changes() {
    let key = "folders.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    let (a, b, c, d) = (
        "a".repeat(64),
        "b".repeat(64),
        "c".repeat(64),
        "d".repeat(64),
    );
    let first = preference_value(key, &json!([b]), &json!([a]), &json!([a, c]));
    assert_eq!(first, json!([b, c]));
    let next = preference_value(key, &json!([b, d]), &json!([b]), &first);
    assert_eq!(next, json!([b, c, d]));
    assert_eq!(preference_value(key, &next, &next, &first), first);
    assert_eq!(preference_value(key, &next, &Value::Null, &first), first);
    assert!(!valid("profile", &json!("private")));
}

#[test]
fn profile_preferences_accept_explicit_reset_and_reject_malformed_images_and_keys() {
    let key = "avatar.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    let label = key.replace("avatar", "label");
    for v in ["", "initials:Δ", "initials:🥝B"] {
        assert!(valid(key, &json!(v)));
    }
    for v in [
        "initials:",
        "initials:ABC",
        "initials: ",
        "jpeg:YWJj",
        "jpeg:/9j/",
        "https://invalid",
    ] {
        assert!(!valid(key, &json!(v)));
    }
    assert!(!valid("avatar.bad", &json!("")));
    assert!(!valid("label.bad", &json!("")));
    assert!(valid(&label, &json!("家庭")));
    assert!(valid(&label, &json!("")));
    assert!(!valid(&label, &json!("a".repeat(61))));
    assert!(!valid(&label, &json!("bad\nlabel")));
}

#[test]
fn pending_preference_is_exact_and_nonoverwriting() {
    let root=std::env::temp_dir().join(format!("mymail-preference-receipt-{}-{}",std::process::id(),
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
    let path=root.join("pending.json");
    assert!(load_receipt(&path,Kind::Preference).unwrap().is_none());
    let r=Receipt{account:"a".repeat(64),local:"b".repeat(64),key:"theme".into(),digest:digest(b"2")};
    save_receipt(&path,&r).unwrap();
    assert!(save_receipt(&path,&Receipt{digest:digest(b"1"),..r}).is_err());
    let read=load_receipt(&path,Kind::Preference).unwrap().unwrap();
    assert_eq!(read.account,"a".repeat(64));
    assert_eq!(read.local,"b".repeat(64));
    assert_eq!(read.key,"theme");
    assert_eq!(read.digest,digest(b"2"));
    assert_ne!(read.digest,digest(b"1"));
    clear_receipt(&path).unwrap();
    assert!(load_receipt(&path,Kind::Preference).unwrap().is_none());
    std::fs::remove_dir(root).unwrap();
}
