//! Provider-independent account records for user-directed backup and device sync.
use serde_json::{json, Value};
use serde::de::{self, DeserializeSeed, MapAccess, SeqAccess, Visitor};
use std::{cell::Cell, fmt};
use ring::{aead, pbkdf2};
use std::num::NonZeroU32;
use ring::rand::{SecureRandom, SystemRandom};

const MAX_FILE: usize = 256 * 1024;
const MAX_ACCOUNTS: usize = 64;
// Existing Android portable JSON contract: root depth zero and at most
// 64 nested value edges. Bound both recursive reads and exports identically.
const PORTABLE_DEPTH: usize = 64;
const DUPLICATE_KEY: &str = "Credential backup contains duplicate JSON keys";
const TOO_DEEP: &str = "Credential backup exceeds supported JSON nesting depth";
const BAD_JSON: &str = "Invalid credential JSON file";

struct PortableSeed<'a> { depth: usize, reason: &'a Cell<Option<&'static str>> }
impl<'de> DeserializeSeed<'de> for PortableSeed<'_> {
    type Value = Value;
    fn deserialize<D: de::Deserializer<'de>>(self, d: D) -> Result<Value, D::Error> {
        if self.depth > PORTABLE_DEPTH {
            self.reason.set(Some(TOO_DEEP));
            return Err(de::Error::custom(TOO_DEEP));
        }
        d.deserialize_any(self)
    }
}
impl<'de> Visitor<'de> for PortableSeed<'_> {
    type Value = Value;
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result { f.write_str("a JSON value") }
    fn visit_bool<E: de::Error>(self, v: bool) -> Result<Value,E> { Ok(Value::Bool(v)) }
    fn visit_i64<E: de::Error>(self, v: i64) -> Result<Value,E> { Ok(v.into()) }
    fn visit_u64<E: de::Error>(self, v: u64) -> Result<Value,E> { Ok(v.into()) }
    fn visit_f64<E: de::Error>(self, v: f64) -> Result<Value,E> {
        serde_json::Number::from_f64(v).map(Value::Number).ok_or_else(|| E::custom(BAD_JSON))
    }
    fn visit_str<E: de::Error>(self, v: &str) -> Result<Value,E> { Ok(Value::String(v.into())) }
    fn visit_string<E: de::Error>(self, v: String) -> Result<Value,E> { Ok(Value::String(v)) }
    fn visit_unit<E: de::Error>(self) -> Result<Value,E> { Ok(Value::Null) }
    fn visit_none<E: de::Error>(self) -> Result<Value,E> { Ok(Value::Null) }
    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Value,A::Error> {
        let mut values = Vec::new();
        while let Some(value) = seq.next_element_seed(PortableSeed { depth:self.depth+1, reason:self.reason })? {
            values.push(value);
        }
        Ok(Value::Array(values))
    }
    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Value,A::Error> {
        let mut fields = serde_json::Map::new();
        while let Some(key) = map.next_key::<String>()? {
            if fields.contains_key(&key) {
                self.reason.set(Some(DUPLICATE_KEY));
                return Err(de::Error::custom(DUPLICATE_KEY));
            }
            let value = map.next_value_seed(PortableSeed { depth:self.depth+1, reason:self.reason })?;
            fields.insert(key,value);
        }
        Ok(Value::Object(fields))
    }
}
fn strict_portable_json(bytes: &[u8]) -> Result<Value,&'static str> {
    let reason = Cell::new(None);
    let mut parser = serde_json::Deserializer::from_slice(bytes);
    let root = PortableSeed { depth:0, reason:&reason }.deserialize(&mut parser)
        .map_err(|_| reason.get().unwrap_or(BAD_JSON))?;
    parser.end().map_err(|_| BAD_JSON)?;
    Ok(root)
}
fn portable_depth(value:&Value, depth:usize) -> Result<(),&'static str> {
    if depth > PORTABLE_DEPTH { return Err(TOO_DEEP); }
    match value {
        Value::Array(items) => { for v in items { portable_depth(v,depth+1)?; } }
        Value::Object(items) => { for v in items.values() { portable_depth(v,depth+1)?; } }
        _ => ()
    }
    Ok(())
}

fn field(value: &Value, name: &str) -> Result<(), &'static str> {
    let text = value[name].as_str().ok_or("Invalid credential record")?;
    if (name != "password" && text.trim().is_empty()) || text.is_empty() || text.len() > 4096 || text.chars().any(char::is_control) {
        return Err("Invalid credential record");
    }
    Ok(())
}

// Keep the exact existing wire identity/revision keys. The collision check
// must match the actual native cache/login identity, not a new provider
// normalization or a conversion of legacy stored credential fields.
type CredentialOwner = (String, String);
fn raw_owner(value: &Value) -> Result<CredentialOwner, &'static str> {
    field(value, "host")?;
    field(value, "user")?;
    Ok((value["host"].as_str().ok_or("Invalid credential owner")?.into(),
        value["user"].as_str().ok_or("Invalid credential owner")?.into()))
}
fn native_owner(value: &Value) -> Result<CredentialOwner, &'static str> {
    let (h,u) = raw_owner(value)?;
    let owner = crate::cache::identity(&h,&u);
    let h = owner[0].as_str().filter(|v| !v.is_empty()).ok_or("Invalid credential owner")?;
    let u = owner[1].as_str().filter(|v| !v.is_empty()).ok_or("Invalid credential owner")?;
    Ok((h.into(),u.into()))
}

/// Preserve the original provider registration and any account-specific fields.
/// Consumers decide whether a provider will accept an imported credential.
pub(crate) fn export(accounts: &[Value]) -> Result<Vec<u8>, &'static str> {
    encode_accounts(accounts, true)
}
fn encode_accounts(accounts: &[Value], portable:bool) -> Result<Vec<u8>, &'static str> {
    if accounts.len() > MAX_ACCOUNTS { return Err("Too many accounts"); }
    let mut seen = std::collections::HashSet::new();
    for account in accounts {
        field(account, "host")?;
        field(account, "user")?;
        if account.get("pending").is_some() || !seen.insert(native_owner(account)?) {
            return Err("Invalid or duplicate credential record");
        }
        if account.get("refresh").is_some() {
            field(account, "refresh")?;
            field(account, "clientId")?;
        } else {
            field(account, "password")?;
        }
    }
    let root = json!({"format":"bettermail-credentials","version":1,"accounts":accounts});
    if portable { portable_depth(&root,0)?; }
    let bytes = serde_json::to_vec(&root).map_err(|_| "Invalid credential record")?;
    if bytes.len() > MAX_FILE { return Err("Credential file too large"); }
    Ok(bytes)
}

pub(crate) fn import(bytes: &[u8]) -> Result<Vec<Value>, &'static str> {
    if bytes.len() > MAX_FILE { return Err("Credential file too large"); }
    let root = strict_portable_json(bytes)?;
    checked_accounts(&root, true)
}
// Legacy sync snapshots retain their previous exact parsing/validation; the
// strict portable file contract is only for an explicit backup or restore.
#[cfg(all(unix, not(target_os = "android")))]
fn import_snapshot(bytes: &[u8]) -> Result<Vec<Value>, &'static str> {
    if bytes.len() > MAX_FILE { return Err("Credential file too large"); }
    let root: Value = serde_json::from_slice(bytes).map_err(|_| "Invalid credential file")?;
    checked_accounts(&root, false)
}
fn checked_accounts(root:&Value, portable:bool) -> Result<Vec<Value>, &'static str> {
    if root["format"] != "bettermail-credentials" || root["version"] != 1 {
        return Err("Unsupported credential file");
    }
    let accounts = root["accounts"].as_array().ok_or("Invalid credential file")?;
    encode_accounts(accounts,portable)?;
    Ok(accounts.clone())
}

pub(crate) fn decrypt(file: &[u8], passphrase: &str) -> Result<Vec<Value>, &'static str> {
    import(&open(file, passphrase)?)
}

fn open(file: &[u8], passphrase: &str) -> Result<Vec<u8>, &'static str> {
    if passphrase.is_empty() || file.len() < 50 || file.len() > MAX_FILE + 49 || &file[..5] != b"BMCR1" {
        return Err("Invalid encrypted credential file");
    }
    let mut key = [0u8; 32];
    pbkdf2::derive(pbkdf2::PBKDF2_HMAC_SHA256, NonZeroU32::new(210_000).unwrap(),
        &file[5..21], passphrase.as_bytes(), &mut key);
    let cipher = aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &key)
        .map_err(|_| "Invalid encrypted credential file")?);
    key.fill(0);
    let mut nonce = [0u8; 12];
    nonce.copy_from_slice(&file[21..33]);
    let mut body = file[33..].to_vec();
    let plain = cipher.open_in_place(aead::Nonce::assume_unique_for_key(nonce),
        aead::Aad::from(&file[..33]), &mut body)
        .map_err(|_| "Wrong passphrase or damaged credential file")?;
    Ok(plain.to_vec())
}

pub(crate) fn encrypt(accounts: &[Value], passphrase: &str) -> Result<Vec<u8>, &'static str> {
    if passphrase.is_empty() { return Err("Missing passphrase"); }
    seal(export(accounts)?, passphrase)
}

fn seal(plain: Vec<u8>, passphrase: &str) -> Result<Vec<u8>, &'static str> {
    let mut header = [0u8; 33];
    header[..5].copy_from_slice(b"BMCR1");
    SystemRandom::new().fill(&mut header[5..]).map_err(|_| "Could not encrypt credentials")?;
    let mut key = [0u8; 32];
    pbkdf2::derive(pbkdf2::PBKDF2_HMAC_SHA256, NonZeroU32::new(210_000).unwrap(),
        &header[5..21], passphrase.as_bytes(), &mut key);
    let cipher = aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &key)
        .map_err(|_| "Could not encrypt credentials")?);
    key.fill(0);
    let mut nonce = [0u8; 12];
    nonce.copy_from_slice(&header[21..33]);
    let mut body = plain;
    cipher.seal_in_place_append_tag(aead::Nonce::assume_unique_for_key(nonce),
        aead::Aad::from(&header), &mut body).map_err(|_| "Could not encrypt credentials")?;
    Ok([header.as_slice(), body.as_slice()].concat())
}

// Each device owns one sealed snapshot. Resolve each account separately.
// Legacy rows have revision zero; sorted source order wins equal revisions.
#[cfg(all(unix, not(target_os = "android")))]
pub(crate) mod sync {
    use super::*;
    pub const ANDROID: &str = "vault-v1";
    pub const DESKTOP: &str = "vault-desktop-v1";
    pub const DEVICE_PREFIX: &str = "vault-device-v2:";
    const REV: &str = "_bmRevision";
    const BAD: &str = "Invalid MySync credential snapshot";

    fn revision(row: &Value) -> Result<i64, &'static str> {
        match row.get(REV) {
            None => Ok(0),
            Some(n) => n.as_i64().filter(|v| (1..i64::MAX).contains(v)).ok_or(BAD),
        }
    }

    fn same(a: &Value, b: &Value) -> bool {
        a["host"] == b["host"] && a["user"] == b["user"]
    }

    pub const CONFLICT: &str = "MySync has a newer account change.";

    pub struct Snapshot {
        rows: Vec<Value>,
    }

    impl Snapshot {
        pub fn read(files: &[Vec<u8>]) -> Result<Self, &'static str> {
            let mut rows = Vec::new();
            let mut original_owners = std::collections::HashMap::new();
            for file in files {
                let mut document_owners = std::collections::HashSet::new();
                let incoming = import_snapshot(file)?;
                let doc: Value = serde_json::from_slice(file).map_err(|_| BAD)?;
                let removed = doc.get("removed").map(|value| value.as_array().ok_or(BAD)).transpose()?
                    .into_iter().flatten().cloned();
                for row in incoming.into_iter().chain(removed) {
                    field(&row, "host")?;
                    field(&row, "user")?;
                    let wire = raw_owner(&row)?;
                    let native = native_owner(&row)?;
                    // Same exact legacy raw key may recur across independent
                    // writers; no duplicate inside a single document, and
                    // no differently spelled raw key for the same native
                    // owner (including an older/removed revision).
                    if !document_owners.insert(native.clone()) { return Err(BAD); }
                    if let Some(original) = original_owners.get(&native) {
                        if original != &wire { return Err("Ambiguous credential owner"); }
                    } else { original_owners.insert(native,wire); }
                    let rev = revision(&row)?;
                    if row.get("password").is_none() && row.get("refresh").is_none() && rev == 0 { return Err(BAD); }
                    match rows.iter_mut().find(|other| same(other, &row)) {
                        Some(old) if rev > revision(old)? => *old = row,
                        None => rows.push(row),
                        _ => (),
                    }
                }
            }
            Ok(Self { rows })
        }

        pub fn accounts(self) -> Vec<Value> {
            self.rows.into_iter().filter_map(|mut row| {
                row.as_object_mut()?.remove(REV);
                (row.get("password").is_some() || row.get("refresh").is_some()).then_some(row)
            }).collect()
        }

        fn check_alias(&self, row: &Value) -> Result<(), &'static str> {
            let native = native_owner(row)?;
            for old in &self.rows {
                if native_owner(old)? == native && !same(old,row) {
                    return Err("Ambiguous credential owner");
                }
            }
            Ok(())
        }

        pub fn check_origin(&self, row: &Value, origin: Option<&Value>) -> Result<(), &'static str> {
            self.check_alias(row)?;
            if let Some(original) = origin {
                if native_owner(original)? == native_owner(row)? && !same(original,row) {
                    return Err("Ambiguous original credential owner");
                }
            }
            if self.rows.is_empty() { return Err("MySync has not received an account yet."); }
            if let Some(old) = self.rows.iter().find(|r| same(r, row)) {
                let mut current = old.clone();
                current.as_object_mut().ok_or(BAD)?.remove(REV);
                if current != *row && (current.get("password").is_none() && current.get("refresh").is_none()
                    || origin.is_some_and(|previous| previous != &current)) {
                    return Err(CONFLICT);
                }
            }
            Ok(())
        }

        pub fn update(mut self, mut row: Value) -> Result<Option<Vec<u8>>, &'static str> {
            self.check_alias(&row)?;
            row.as_object_mut().ok_or(BAD)?.remove(REV);
            let mut rev = 0;
            if let Some(old) = self.rows.iter().find(|r| same(r, &row)) {
                rev = revision(old)?;
                let mut current = old.clone();
                current.as_object_mut().ok_or(BAD)?.remove(REV);
                if current == row { return Ok(None); }
            }
            if rev >= i64::MAX - 1 { return Err(BAD); }
            row[REV] = json!(rev + 1);
            self.rows.retain(|r| !same(r, &row));
            self.rows.push(row);
            let (accounts, removed):(Vec<_>,Vec<_>)=self.rows.iter().cloned()
                .partition(|item| item.get("password").is_some() || item.get("refresh").is_some());
            encode_accounts(&accounts,false)?;
            let bytes=serde_json::to_vec(&json!({"format":"bettermail-credentials","version":1,
                "accounts":accounts,"removed":removed})).map_err(|_|BAD)?;
            if bytes.len()>MAX_FILE{return Err(BAD);}
            Ok(Some(bytes))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(all(unix, not(target_os = "android")))]
    #[test]
    fn independent_writers_and_removals_converge() {
        use sync::Snapshot;
        let row = |user: &str, password: &str| json!({"host":"mail.invalid","user":user,"password":password});
        let initial = export(&[row("a","old"), row("b","old")]).unwrap();
        let desktop = Snapshot::read(&[initial.clone()]).unwrap()
            .update(row("b","desktop")).unwrap().unwrap();
        let mut phone = row("a","phone");
        phone["_bmRevision"] = json!(1);
        let android = export(&[phone.clone(),row("b","old")]).unwrap();
        let merged = Snapshot::read(&[android.clone(),desktop.clone()]).unwrap();
        assert_eq!(merged.accounts(), vec![row("a","phone"), row("b","desktop")]);
        let merged = Snapshot::read(&[android.clone(),desktop.clone()]).unwrap();
        assert!(merged.update(row("b","desktop")).unwrap().is_none());
        let mut doc: Value = serde_json::from_slice(&export(&[phone]).unwrap()).unwrap();
        doc["removed"] = json!([{"host":"mail.invalid","user":"b","_bmRevision":2}]);
        let removed = doc.to_string().into_bytes();
        let merged = Snapshot::read(&[removed,desktop]).unwrap();
        assert!(merged.check_origin(&row("b","desktop"), None).is_err());
        assert!(merged.check_origin(&row("a","old"), Some(&row("a","old"))).is_err());
        assert_eq!(merged.accounts(), vec![row("a","phone")]);
    }

    // Synthetic raw credential identities only. Keep legacy wire spelling;
    // native owner aliases must never become distinct durable credentials.
    fn collision_row(host: &str, user: &str, body: &str, rev: i64) -> Value {
        let mut row = json!({"host":host,"user":user,"password":body});
        if rev > 0 { row["_bmRevision"] = json!(rev); }
        row
    }
    fn collision_doc(accounts: Vec<Value>, removed: Vec<Value>) -> Vec<u8> {
        serde_json::to_vec(&json!({"format":"bettermail-credentials","version":1,
            "accounts":accounts,"removed":removed})).unwrap()
    }

    #[test]
    fn native_alias_portability_rejects_duplicate_and_preserves_unique_raw_wire() {
        let a = collision_row("mail.invalid","alice","fixture-a",0);
        let b = collision_row(" MAIL.INVALID "," alice ","fixture-b",0);
        assert!(export(&[a.clone(), a.clone()]).is_err());
        assert!(export(&[a.clone(), b.clone()]).is_err());
        assert!(import(&collision_doc(vec![a,b.clone()],vec![])).is_err());
        assert_eq!(import(&export(&[b.clone()]).unwrap()).unwrap(), vec![b]);
        // Rust uses ASCII lower only, not Unicode casefold, and White_Space,
        // not a zero width separator.
        assert!(export(&[collision_row("İ.invalid","alice","fixture",0),
            collision_row("i.invalid","alice","fixture",0)]).is_ok());
        assert!(export(&[collision_row("mail.invalid","alice","fixture",0),
            collision_row("\u{200b}mail.invalid","alice","fixture",0)]).is_ok());
    }

    #[cfg(all(unix, not(target_os = "android")))]
    #[test]
    fn native_alias_writers_tombstones_and_local_update_refused() {
        use sync::Snapshot;
        let a = collision_row("mail.invalid","alice","fixture-a",1);
        let b = collision_row("\u{2003}MAIL.INVALID\u{202f}","\u{a0}alice\u{3000}","fixture-b",7);
        let fa=collision_doc(vec![a.clone()],vec![]);
        let fb=collision_doc(vec![b.clone()],vec![]);
        let tomb=collision_doc(vec![],vec![json!({"host":"MAIL.INVALID","user":"alice","_bmRevision":9})]);
        assert!(Snapshot::read(&[fa.clone(),fb.clone()]).is_err());
        assert!(Snapshot::read(&[fb,fa.clone()]).is_err());
        assert!(Snapshot::read(&[fa.clone(),tomb.clone()]).is_err());
        assert!(Snapshot::read(&[tomb,fa.clone()]).is_err());
        let same_doc=collision_doc(vec![a.clone()],vec![json!({"host":"mail.invalid","user":"alice","_bmRevision":2})]);
        assert!(Snapshot::read(&[same_doc]).is_err());
        let snap=Snapshot::read(&[fa.clone()]).unwrap();
        assert!(snap.check_origin(&b,None).is_err());
        assert!(snap.update(b).is_err());
        let raw=collision_row(" MAIL.INVALID "," alice ","fixture",0);
        let raw_snapshot=Snapshot::read(&[collision_doc(vec![raw.clone()],vec![])]).unwrap();
        assert_eq!(raw_snapshot.accounts(),vec![raw]);
    }

    #[test]
    fn portable_password_and_oauth_records() {
        let accounts = vec![
            json!({"host":"mail.example.org","user":"a@example.org","password":"secret","smtp":{"host":"send.example.org"}}),
            json!({"host":"imap.gmail.com","user":"b@example.org","clientId":"original-registration","refresh":"opaque-token"}),
        ];
        assert_eq!(import(&export(&accounts).unwrap()).unwrap(), accounts);
    }

    #[test]
    fn rejects_missing_auth_and_oversized_file() {
        assert!(export(&[json!({"host":"mail.example.org","user":"a@example.org"})]).is_err());
        assert!(import(&vec![b'a'; MAX_FILE + 1]).is_err());
    }

    #[test]
    fn portable_json_rejects_ambiguous_keys_plain_and_authenticated_encrypted() {
        for bad in [
            br#"{"format":"bettermail-credentials","version":1,"version":1,"accounts":[]}"#.as_slice(),
            br#"{"format":"bettermail-credentials","version":1,"accounts":[{"host":"mail.invalid","user":"synthetic","password":"one","password":"two"}]}"#.as_slice(),
            br#"{"format":"bettermail-credentials","version":1,"accounts":[{"host":"mail.invalid","user":"synthetic","password":"one","metadata":{"a":1,"\u0061":2}}]}"#.as_slice(),
        ] {
            assert_eq!(import(bad),Err(DUPLICATE_KEY));
            let encrypted = seal(bad.to_vec(),"synthetic-only").unwrap();
            assert_eq!(decrypt(&encrypted,"synthetic-only"),Err(DUPLICATE_KEY));
        }
        assert_eq!(import(br#"{"format":"bettermail-credentials","version":1,"accounts":[]} trailing"#),Err(BAD_JSON));
    }

    #[test]
    fn portable_depth_matches_android_and_export_cannot_emit_unreadable_backup() {
        fn account(wrappers:usize) -> Value {
            let mut leaf = json!("synthetic-leaf");
            for _ in 0..wrappers { leaf = json!([leaf]); }
            json!({"host":"mail.invalid","user":"synthetic","password":"fixture","metadata":leaf})
        }
        let accepted=vec![account(61)];
        let raw=export(&accepted).unwrap();
        assert_eq!(import(&raw).unwrap(),accepted);
        assert_eq!(decrypt(&encrypt(&accepted,"synthetic-only").unwrap(),"synthetic-only").unwrap(),accepted);
        let refused=vec![account(62)];
        assert_eq!(export(&refused),Err(TOO_DEEP));
        assert_eq!(encrypt(&refused,"synthetic-only"),Err(TOO_DEEP));
        let invalid=serde_json::to_vec(&json!({"format":"bettermail-credentials","version":1,"accounts":refused})).unwrap();
        assert_eq!(import(&invalid),Err(TOO_DEEP));
        assert_eq!(decrypt(&seal(invalid,"synthetic-only").unwrap(),"synthetic-only"),Err(TOO_DEEP));
    }

    #[test]
    fn encrypted_round_trip_and_wrong_passphrase() {
        let accounts = vec![json!({"host":"mail.example.org","user":"a@example.org","password":"secret"})];
        let file = encrypt(&accounts, "phrase").unwrap();
        assert_eq!(decrypt(&file, "phrase").unwrap(), accounts);
        assert!(decrypt(&file, "different").is_err());
    }
}
