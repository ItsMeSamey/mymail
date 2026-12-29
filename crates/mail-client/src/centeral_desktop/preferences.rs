use super::*;

const RESOURCE: &str = "account-only-v1:bettermail-settings";

fn valid(key: &str, value: &Value) -> bool {
    match key {
        "theme" => matches!(value.as_i64(), Some(-1 | 1 | 2)),
        "names" => value.is_boolean(),
        "lines" => matches!(value.as_i64(), Some(2 | 3)),
        _ if key.starts_with("folders.") => {
            valid(&key.replacen("folders.", "refresh.", 1), &json!(0))
                && value.as_array().is_some_and(|ids| {
                    ids.len() <= 480 && ids.iter().all(|id| id.as_str().is_some_and(account))
                })
        }
        "textSize" => matches!(value.as_i64(), Some(80..=160)),
        _ => key.strip_prefix("refresh.").is_some_and(|id| {
            use base64::Engine;
            base64::engine::general_purpose::STANDARD
                .decode(id)
                .is_ok_and(|v| v.len() == 32)
                && matches!(value.as_i64(), Some(0 | 1 | 5 | 15 | 30 | 60))
        }),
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

impl DesktopCenteral {
    pub(crate) fn sync_preferences(&self, request: &Value) -> Result<Value, &'static str> {
        let check = || {
            if request["account"] != self.owner.account_public_key
                || identity(&self.endpoint.request(ReadOperation::Identity)?)?
                    != self.owner.account_public_key
            {
                return Err(CHANGED);
            }
            Ok(())
        };
        let keys = request["keys"]
            .as_array()
            .filter(|v| v.len() <= 132)
            .ok_or(BAD)?;
        check()?;
        data(
            &self
                .endpoint
                .request_json(json!({"operation":"register_resource",
            "id":RESOURCE,"display_name":"BetterMail settings","kind":"key_value",
            "metadata":{"centeral.access_scope":"account_only_v1"}}))?,
            "resource",
        )?;
        let mut values = json!({});
        for item in keys {
            let key = item.as_str().ok_or(BAD)?;
            if !matches!(key, "theme" | "names" | "textSize" | "lines")
                && !valid(key, &json!(0))
                && !valid(key, &json!([]))
            {
                return Err(BAD);
            }
            check()?;
            let reply = self.endpoint.request_json(json!({"operation":"kv_get",
                "resource_id":RESOURCE,"key":key}))?;
            let remote = match data(&reply, "value")? {
                Value::Null => Value::Null,
                bytes => {
                    let bytes: Vec<u8> = serde_json::from_value(bytes.clone()).map_err(|_| BAD)?;
                    if bytes.len() > 32768 {
                        continue;
                    }
                    match serde_json::from_slice(&bytes) {
                        Ok(value) if valid(key, &value) => value,
                        _ => continue,
                    }
                }
            };
            let local = &request["local"][key];
            let previous = &request["previous"][key];
            let merged = if key.starts_with("folders.") && valid(key, local) && valid(key, previous)
            {
                merge_hidden(local, previous, &remote)
            } else {
                None
            };
            let value = merged
                .as_ref()
                .unwrap_or_else(|| choose(local, previous, &remote));
            if !valid(key, value) {
                continue;
            }
            if value != &remote {
                check()?;
                let reply = self.endpoint.request_json(json!({"operation":"kv_put",
                    "resource_id":RESOURCE,"key":key,"value":value.to_string().as_bytes()}))?;
                if reply["result"] != "applied" {
                    return Err(BAD);
                }
            }
            values[key] = value.clone();
        }
        check()?;
        Ok(json!({"preferences":values,"account":request["account"]}))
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
    assert!(valid(
        "refresh.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        &json!(0)
    ));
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
