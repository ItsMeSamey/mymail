//! A single session and request protocol for Kotlin and Qt.
#[cfg(target_os = "android")]
mod android;
mod cache;
mod credential_portability;
#[cfg(not(target_os = "android"))]
mod logins;
#[cfg(all(unix,not(target_os="android")))]
mod centeral_desktop;
#[cfg(all(unix,not(target_os="android")))]
mod mysync_pass_policy;
#[cfg(unix)]
mod centeral_peer_admission;
#[cfg(unix)]
mod centeral_records;
mod drafts;
mod engine;
mod images;
mod mailto;
mod provider_identity;
#[cfg(not(target_os = "android"))]
pub mod stdio_bridge;
use engine::{live, oauth, submission};
use mail_backend::pimalaya::live::Account;
use serde_json::{json, Value};

fn compose_link(link: &str) -> Result<Value, &'static str> {
    let fields = mailto::parse(link)?;
    for header in [&fields.to, &fields.cc, &fields.bcc, &fields.subject] {
        if header.encode_utf16().count() > 32767 {
            return Err("Message header too long");
        }
    }
    let parent = fields.in_reply_to;
    Ok(
        json!({"editor":{"to":fields.to,"cc":fields.cc,"bcc":fields.bcc,
        "subject":fields.subject,"body":fields.body,"parent":parent}}),
    )
}

#[cfg(test)]
#[test]
fn raw_attachment_requires_same_mailbox_admission_as_json() {
    let mut client = Client::default();
    let item = client.files.add("synthetic.bin", vec![0, 7].into());
    let id = item["id"].as_i64().unwrap();
    assert_eq!(client.attachment_bytes(id, 2).unwrap_err(), "Open a mailbox");
    assert_eq!(client.request_value(&json!({"action":"attachment","id":id}).to_string())["error"], "Open a mailbox");
}

#[cfg(test)]
#[test]
fn mailto_only_prefills_the_editor() {
    let reply =
        compose_link("mailto:user@example.org?subject=Hello%20there&body=A%0AB&server=ignored")
            .unwrap();
    assert_eq!(reply["editor"]["subject"], "Hello there");
    assert_eq!(reply["editor"]["body"], "A\nB");
    assert!(reply["editor"].get("server").is_none());
    assert!(compose_link("mailto:x@example.org?subject=A%0AB").is_err());
}

#[cfg(test)]
#[test]
fn provider_copy_requires_the_admitted_drafts_owner_folder_and_original() {
    let root = std::env::temp_dir().join(format!("bettermail-draft-copy-{}", std::process::id()));
    std::fs::create_dir(&root).unwrap();
    let owner = json!({"host":"mail.invalid","user":"one@fixture.invalid"});
    let mut client = Client::default();
    let opened = client.dispatch(json!({"action":"cache","path":root.join("cache"),
        "dataAnchor":root,"dataPath":root.join("data"),"id":owner})).unwrap();
    assert_eq!(opened["empty"], true);
    let mut view = json!({"folder":0,"folders":[{"key":"Saved","unifiedFolder":"drafts"}]});
    let raw = std::sync::Arc::new(b"Subject: Draft\r\n\r\nText".to_vec());
    let original = client.files.add_selected_original("imap:12:8", raw.clone(), &view);
    let mut request = json!({"action":"message-source","path":"draft-copy","owner":owner,
        "key":"imap:12:8","folderKey":"Saved","id":original["id"]});
    assert_eq!(client.dispatch(request.clone()).unwrap()["editor"]["body"], "Text");
    for (field, value) in [("id",json!(999)),("folderKey",json!("Other")),("key",json!("imap:13:8")),
        ("owner",json!({"host":"mail.invalid","user":"two@fixture.invalid"}))] {
        let mut stale = request.clone();
        stale[field] = value;
        assert!(client.dispatch(stale).is_err());
    }
    view["folders"][0]["unifiedFolder"] = json!("inbox");
    request["id"] = client.files.add_selected_original("imap:12:8", raw, &view)["id"].clone();
    assert!(client.dispatch(request).is_err());
    std::fs::remove_dir_all(root).unwrap();
}

#[cfg(test)]
#[test]
fn local_drafts_require_admitted_owner_and_survive_cache_reset(){
    let root=std::env::temp_dir().join(format!("bettermail-draft-route-{}",std::process::id()));
    std::fs::create_dir(&root).unwrap();
    struct Cleanup(std::path::PathBuf);
    impl Drop for Cleanup{fn drop(&mut self){let _=std::fs::remove_dir_all(&self.0);}}
    let _cleanup=Cleanup(root.clone());
    let cache_dir=root.join("cache");
    let data_dir=root.join("missing/parents/data");
    let owner=json!({"host":"mail.example.org","user":"one@example.org"});
    let other=json!({"host":"mail.example.org","user":"two@example.org"});
    let mut client=Client::default();
    let mut call=|r:Value|client.request_value(&r.to_string());
    let save=json!({"action":"draft-save","owner":owner,"createToken":"ab".repeat(32),"changes":{"body":"synthetic draft"}});
    assert!(call(save.clone())["error"].is_string());
    let configured=call(json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":data_dir,"id":owner}));
    assert_eq!(configured["empty"],true);
    assert_eq!(configured["draftOwner"],owner);
    let saved=call(save);
    let key=saved["draft"]["id"].clone();
    assert!(key.is_string());
    #[cfg(unix)]
    assert_eq!(saved["durability"],"synced");
    #[cfg(windows)]
    assert_eq!(saved["durability"],"platform-limited");
    assert!(data_dir.join("bettermail-drafts-v1").is_dir());
    assert!(!cache_dir.join("bettermail-drafts-v1").exists());
    // Cache eviction cannot remove durable local user drafts.
    std::fs::remove_dir_all(&cache_dir).unwrap();
    assert!(call(json!({"action":"draft-read","owner":owner,"id":key,"dataPath":root.join("elsewhere")}))["error"].is_string());
    assert!(call(json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":root.join("elsewhere"),"id":owner}))["error"].is_string());

    assert_eq!(call(json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":data_dir,"id":other}))["empty"],true);
    assert!(call(json!({"action":"draft-read","owner":owner,"id":key}))["error"].is_string());
    assert!(call(json!({"action":"draft-read","owner":other,"id":key}))["error"].is_string());
    assert_eq!(call(json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":data_dir,"id":owner}))["empty"],true);
    assert_eq!(call(json!({"action":"draft-read","owner":owner,"id":key}))["editor"]["body"],"synthetic draft");
    drop(call);
    let mut restarted=Client::default();
    assert_eq!(restarted.request_value(&json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":data_dir,"id":owner}).to_string())["empty"],true);
    assert_eq!(restarted.request_value(&json!({"action":"draft-read","owner":owner,"id":key}).to_string())["editor"]["body"],"synthetic draft");

}

#[cfg(test)]
#[test]
fn cached_reader_flag_resume_retains_only_the_exact_native_original(){
    use std::{fs,path::PathBuf};
    let root=std::env::temp_dir().join(format!("bettermail-responsive-flag-{}",std::process::id()));
    fs::create_dir(&root).unwrap();
    struct Cleanup(PathBuf);
    impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
    let _cleanup=Cleanup(root.clone());
    let mail=root.join("mail");
    for part in ["cur","new","tmp"]{fs::create_dir_all(mail.join(part)).unwrap();}
    let raw=concat!("From: fixture@example.invalid\r\nSubject: Responsive flag\r\nMessage-ID: <flag@example.invalid>\r\n",
        "MIME-Version: 1.0\r\nContent-Type: multipart/mixed; boundary=one\r\n\r\n",
        "--one\r\nContent-Type: text/html; charset=utf-8\r\n\r\n",
        "<style>@media (max-width:480px){.desktop{display:none}}</style><p class='desktop'>Wide</p><p>Common</p>\r\n",
        "--one\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=fixture.bin\r\n",
        "Content-Transfer-Encoding: base64\r\n\r\nAAEC\r\n--one--\r\n");
    fs::write(mail.join("new/1800000001.fixture"),raw).unwrap();
    fs::write(mail.join("new/1800000002.fixture"),"From: fixture@example.invalid\r\nSubject: Other\r\nMessage-ID: <other@example.invalid>\r\n\r\nOther body").unwrap();
    let cache_dir=root.join("cache");
    let owner=json!({"host":"maildir","user":mail});
    let init=json!({"action":"cache","path":cache_dir,"dataAnchor":root,"dataPath":root.join("data"),"id":owner});
    let call=|c:&mut Client,req:Value|c.dispatch(req).unwrap();
    let read_request=|page:&Value,title:&str|{
        let row=page["rows"].as_array().unwrap().iter().find(|row|row["subject"]==title).unwrap();
        json!({"action":"read","folder":page["folder"],"id":row["id"],"key":row["key"]})
    };
    let mut client=Client::default();
    call(&mut client,init.clone());
    let page=call(&mut client,json!({"action":"maildir","path":mail}));
    let live_read=call(&mut client,read_request(&page,"Responsive flag"));
    assert_eq!(live_read["responsive"],true);
    let live_attachment=live_read["files"][0]["id"].as_i64().unwrap();
    let live_original=live_read["original"]["id"].as_i64().unwrap();
    assert_eq!(client.attachment_bytes(live_attachment,3).unwrap(), &[0,1,2]);
    assert_eq!(client.attachment_bytes(live_original,raw.len()).unwrap(),raw.as_bytes());
    assert!(client.finish_read());
    drop(client);
    let mut client=Client::default();
    let cached=call(&mut client,init);
    assert_eq!(cached["cached"],true);
    let opened=call(&mut client,read_request(&cached,"Responsive flag"));
    assert_eq!(opened["responsive"],true);
    let original=opened["original"].clone();
    let attachment=opened["files"][0]["id"].clone();
    let key=opened["rows"][opened["selected"].as_u64().unwrap() as usize]["key"].clone();
    assert!(original["id"].is_i64());
    let mobile=json!({"action":"message-source","path":"responsive-html","id":original["id"],"width":360,"dark":false,"look":"default"});
    let projection=call(&mut client,mobile.clone());
    assert!(projection["rich"].as_str().unwrap().contains("Common"));
    assert!(!projection["rich"].as_str().unwrap().contains("Wide"));

    // Use a fresh local Account as the already authenticated live transport.
    // This executes the exact cache::resume validation and live::route flag
    // receipt used by production, without invoking its network login.
    let mut online=live::open(mail.to_str().unwrap()).unwrap();
    let flag=json!({"action":"star","folder":cached["folder"],"key":key,"enabled":true});
    online.rows.reverse();
    let admitted=client.cache.resume(&owner,&mut online,flag).unwrap();
    assert_eq!(online.row_key(admitted["id"].as_u64().unwrap() as usize).unwrap(), key);
    let removed = online.rows.pop().unwrap();
    let selection = json!({"action":"batch","folder":cached["folder"],"path":"trash",
        "id":[online.rows[0].id, removed.id]});
    let stale = client.cache.resume(&owner, &mut online, selection).unwrap();
    assert_eq!(stale, json!({"action":"resume","stale":true}));
    online.rows.push(removed);
    let receipt=live::route(&mut client.files,&client.cache,&mut online,"star",&admitted).unwrap();
    assert_eq!(receipt["retainedOriginal"],json!({"key":key,"id":original["id"],"size":original["size"]}));
    assert_eq!(receipt["rows"][receipt["selected"].as_u64().unwrap() as usize]["star"],true);
    assert_eq!(client.files.fetch(&attachment).unwrap()["data"],"AAEC");
    let attachment_id=attachment.as_i64().unwrap();
    assert_eq!(client.attachment_bytes(attachment_id,3).unwrap(), &[0,1,2]);
    assert!(client.attachment_bytes(attachment_id,2).is_err());
    assert_eq!(client.attachment_bytes(original["id"].as_i64().unwrap(),raw.len()).unwrap(),raw.as_bytes());
    let empty=client.files.add("empty.bin", Vec::new().into());
    assert!(client.attachment_bytes(empty["id"].as_i64().unwrap(),0).unwrap().is_empty());
    assert_eq!(client.request_value(&json!({"action":"attachment","id":attachment}).to_string())["data"],"AAEC");
    assert_eq!(call(&mut client,mobile)["look"],projection["look"]);
    let headers=call(&mut client,json!({"action":"message-source","path":"headers","id":original["id"]}));
    assert!(headers["headers"].is_array());

    let other=receipt["rows"].as_array().unwrap().iter().find(|row|row["subject"]=="Other").unwrap();
    let changed=json!({"action":"star","folder":receipt["folder"],"id":other["id"],"key":other["key"],"enabled":true});
    let rejected=live::route(&mut client.files,&client.cache,&mut online,"star",&changed).unwrap();
    assert!(rejected.get("retainedOriginal").is_none());
    assert!(client.files.fetch(&attachment).is_err());
    assert!(client.attachment_bytes(attachment_id,3).is_err());
    assert!(client.dispatch(json!({"action":"message-source","path":"headers","id":original["id"]})).is_err());
}

#[derive(Default)]
pub struct Client {
    files: live::Files,
    cache: cache::Cache,
    #[cfg(all(unix,not(target_os="android")))]
    centeral: Option<centeral_desktop::DesktopCenteral>,
    draft_init: drafts::Initializer,
    online: Option<Account>,
    // Already connected IMAP mailboxes. No OAuth or password records.
    idle: std::collections::HashMap<Value, (cache::Cache, Account)>,
    pending: Option<oauth::Pending>,
    session: Option<oauth::Session>,
    manual_login: Option<Value>,
    #[cfg(all(unix,not(target_os="android")))]
    sync_origin: Option<Value>,
    // Credential file actions never populate this provider identity receipt.
    // Only the verified local provider adapter may populate it.
    #[cfg(not(target_os = "android"))]
    remember: bool,
    provider_identity: provider_identity::Slot,
}

impl Client {
    fn park_mailbox(&mut self) -> Result<(), &'static str> {
        let owner = self.cache.draft_owner().as_ref().and_then(cache::account).ok_or("Missing owner")?;
        if self.online.as_ref().and_then(Account::uid_validity).is_none() {
            return Err("No active IMAP mailbox");
        }
        self.finish_read();
        let account = self.online.take().ok_or("Open a mailbox")?;
        self.idle.insert(owner, (self.cache.parked(), account));
        self.session = None;
        self.manual_login = None;
        self.files.clear();
        self.provider_identity.retire();
        Ok(())
    }

    fn portable_current(&self)->Result<Value,&'static str>{
        if let Some(session)=&self.session {
            serde_json::from_str(&session.credentials().ok_or("No portable credential")?)
                .map_err(|_| "Invalid credential record")
        } else {
            self.manual_login.clone().ok_or("No saved credential in this session")
        }
    }
    #[cfg(all(unix,not(target_os="android")))]
    fn authenticated_portable_current(&self)->Result<Value,&'static str>{
        let record=self.portable_current()?;
        let host=record["host"].as_str().ok_or("Missing authenticated mailbox")?;
        let user=record["user"].as_str().ok_or("Missing authenticated mailbox")?;
        if self.online.as_ref().and_then(Account::uid_validity).is_none()||!self.cache.admits_provider_account(host,user){
            return Err("Current authenticated mailbox unavailable");
        }
        Ok(record)
    }
    #[cfg(all(unix,not(target_os="android")))]
    fn acknowledge_credential_origin(&mut self,snapshot:credential_portability::sync::Snapshot){
        if let Ok(current)=self.portable_current(){
            if let Some(original)=snapshot.accounts().into_iter().find(|row|
                row["host"]==current["host"]&&row["user"]==current["user"]){
                self.sync_origin=Some(original);
            }
        }
    }
    #[cfg(target_os = "android")]
    fn credentials(&self) -> String {
        self.session
            .as_ref()
            .and_then(oauth::Session::credentials)
            .unwrap_or_default()
    }

    // Worker-local integration seam. An authenticated provider session is
    // necessary but not itself stable provider-identity evidence. The
    // mailbox must also still be the exact current admitted Cache owner.
    fn provider_mailbox(&self) -> Option<provider_identity::Mailbox> {
        let auth = self.session.as_ref()?;
        if self.online.is_none() || !self.cache.admits_provider_account(auth.imap, &auth.user) {
            return None;
        }
        provider_identity::Mailbox::new(auth.imap, &auth.user)
    }

    // A future locally authorized provider identity probe takes one ticket
    // after the real mailbox login. These are private worker methods, not
    // actions exposed to Qt/Kotlin, a peer, or any JSON request.
    fn capture_provider_identity(&mut self, profile: provider_identity::Profile)
        -> Result<provider_identity::Ticket, &'static str> {
        let mailbox = self.provider_mailbox().ok_or("Verified mailbox unavailable")?;
        self.provider_identity.capture(mailbox, profile)
    }

    // verified fields must come from the provider-specific adapter AFTER
    // validating the provider's issuer, audience/client, identity and
    // consent at the local device. This slot only verifies local ownership
    // and shape; no current adapter claims that provenance.
    fn admit_provider_identity(&mut self, ticket: provider_identity::Ticket,
        profile:&provider_identity::Profile, verified:provider_identity::VerifiedFields)
        -> Result<(), &'static str> {
        let mailbox = self.provider_mailbox().ok_or("Verified mailbox unavailable")?;
        self.provider_identity.admit(ticket, &mailbox, profile, verified)
    }

    fn current_provider_identity(&self, profile:&provider_identity::Profile,
        consent:std::num::NonZeroU64) -> Option<&provider_identity::Receipt> {
        let mailbox=self.provider_mailbox()?;
        self.provider_identity.current(&mailbox, profile, consent)
    }

    // Internal synchronous enrollment review ownership only. The actual
    // local provider verifier must already have admitted this exact receipt;
    // a cached mail page, unverified identity or UID alone cannot anchor it.
    // No public JSON action, consent mint, IPC or app key is enabled.
    #[cfg(unix)]
    fn current_control_review_owner(&self,profile:&provider_identity::Profile,consent:std::num::NonZeroU64)
        ->Result<centeral_records::ControlReviewOwner<'_>,&'static str>{
        let receipt=self.current_provider_identity(profile,consent).ok_or("Verified provider identity unavailable")?;
        let auth=self.session.as_ref().ok_or("Verified mailbox unavailable")?;
        let account=self.online.as_ref().ok_or("Verified mailbox unavailable")?;
        if !account.selection_valid(){return Err("Current mailbox changed");}
        let folder=&account.folders.get(account.folder).ok_or("Current mailbox changed")?.id;
        let uid_validity=account.uid_validity().filter(|n|*n>0).ok_or("Current mailbox changed")?;
        let (anchor,root)=self.cache.control_data_root(auth.imap,&auth.user).ok_or("Durable review storage unavailable")?;
        centeral_records::ControlReviewOwner::new(receipt,folder,uid_validity,anchor,root)
    }

    // Called on the same worker after handing the document to the UI.
    pub fn finish_read(&mut self) -> bool {
        self.finish_read_result().is_ok()
    }

    fn finish_read_result(&mut self) -> Result<(), &'static str> {
        self.online.as_mut().map_or(Ok(()), |a| a.finish_read())
    }

    pub fn request(&mut self, input: &str) -> String {
        self.request_value(input).to_string()
    }

    // Preserve the attachment dispatch's existing worker-owned seen
    // finalization and live/offline admission for both JSON and raw JNI.
    fn admitted_attachment(&mut self, id: &Value) -> Result<&[u8], &'static str> {
        self.finish_read();
        if self.online.is_none() && self.cache.page.is_none() {
            return Err("Open a mailbox");
        }
        self.files.fetch_raw(id)
    }

    #[cfg(any(target_os = "android", test))]
    fn attachment_bytes(&mut self, id: i64, expected_size: usize) -> Result<&[u8], &'static str> {
        let data = self.admitted_attachment(&json!(id))?;
        if data.len() != expected_size {
            return Err("Attachment size changed. Reopen the message.");
        }
        Ok(data)
    }

    fn request_value(&mut self, input: &str) -> Value {
        let mut view=serde_json::from_str(input)
            .map_err(|_| "Invalid request")
            .and_then(|request| {
                #[cfg(target_os = "android")]
                return self.dispatch(request);
                #[cfg(not(target_os = "android"))]
                self.desktop_request(request)
            })
            .unwrap_or_else(|error| json!({"error": error}));
        if view["unified"]!=true && (view.get("rows").is_some() || view.get("editor").is_some() || view["empty"]==true) {
            if let Some(owner)=self.cache.draft_owner(){view["draftOwner"]=owner;}
        }
        view
    }

    fn dispatch(&mut self, request: Value) -> Result<Value, &'static str> {
        if request["action"] == "cache-peek" {
            return cache::peek(&request);
        }
        if request["action"] == "credential-file-export" {
            use base64::Engine;
            let record = self.portable_current()?;
            let accounts = [record];
            let bytes = match request["passphrase"].as_str() {
                Some(passphrase) => credential_portability::encrypt(&accounts, passphrase)?,
                None => credential_portability::export(&accounts)?,
            };
            return Ok(json!({"data":base64::engine::general_purpose::STANDARD.encode(bytes)}));
        }
        #[cfg(all(unix,not(target_os="android")))]
        if request["action"] == "centeral-credential-publish" {
            let record=self.portable_current()?;
            let provider=centeral_desktop::DesktopCenteral::discover()?;
            let automatic = request["automatic"] == true;
            if !provider.admitted_saved(&request) {
                return Ok(json!({"syncReviewRequired":true,"syncBeforeEffect":true,"error":"Review the MySync account and local device."}));
            }
            if request["pendingUncertain"]==true{
                match provider.reconcile_credential_receipt(){
                    Ok(Some(snapshot))=>{self.acknowledge_credential_origin(snapshot);return Ok(json!({"syncReconciled":true,"account":provider.owner()["account"],"local":provider.owner()["local"]}));},
                    Ok(None)=>return Ok(json!({"syncUncertain":true,"error":"The original MySync operation has no exact receipt."})),
                    Err(error)=>return Ok(json!({"syncUncertain":true,"error":error})),
                }
            }
            match provider.update_credentials(record.clone(),automatic,self.sync_origin.as_ref()){
                Ok(None)=>(),
                Ok(Some(snapshot))=>{self.acknowledge_credential_origin(snapshot);return Ok(json!({"syncReconciled":true,"account":provider.owner()["account"],"local":provider.owner()["local"]}));},
                Err(credential_portability::sync::CONFLICT) if automatic=>
                    return Ok(json!({"syncChanged":true,"account":provider.owner()["account"],"local":provider.owner()["local"]})),
                Err(error) if centeral_desktop::DesktopCenteral::uncertain(error)=>
                    return Ok(json!({"syncUncertain":true,"error":error})),
                Err(error) if centeral_desktop::DesktopCenteral::owner_changed(error)=>
                    return Ok(json!({"syncReviewRequired":true,"error":error})),
                Err(error)=>return Err(error),
            }
            self.sync_origin = Some(record);
            return Ok(json!({"synced":true,"account":provider.owner()["account"],"local":provider.owner()["local"]}));
        }
        if matches!(request["action"].as_str(), Some("credential-file-decrypt" | "credential-file-import")) {
            use base64::Engine;
            let encoded = request["data"].as_str().ok_or("Missing credential file")?;
            if encoded.len() > 350_000 { return Err("Credential file too large"); }
            let file = base64::engine::general_purpose::STANDARD.decode(encoded)
                .map_err(|_| "Invalid credential file")?;
            if request["action"] == "credential-file-import" {
                return Ok(json!({"accounts":credential_portability::import(&file)?}));
            }
            let passphrase = request["passphrase"].as_str().ok_or("Missing passphrase")?;
            return Ok(json!({"accounts":credential_portability::decrypt(&file, passphrase)?}));
        }
        // Credential imports use a fresh endpoint and never replace an enrollment receipt.
        #[cfg(all(unix,not(target_os="android")))]
        match request["action"].as_str(){
            Some("centeral-settings") => {
                let provider=centeral_desktop::DesktopCenteral::discover()?;
                if !provider.admitted_saved(&request) || request["pendingUncertain"]==true {
                    return Err("Review the MySync owner and pending operation first.");
                }
                return provider.sync_preferences(&request);
            }
            Some("centeral-credential-import")=>{
                let provider=centeral_desktop::DesktopCenteral::discover()?;
                if !provider.admitted_saved(&request) {
                    return Ok(json!({"syncReviewRequired":true,"error":"Review the MySync account and local device."}));
                }
                if request["pendingUncertain"]==true {
                    match provider.reconcile_credential_receipt(){
                        Ok(Some(snapshot))=>{self.acknowledge_credential_origin(snapshot);return Ok(json!({"syncReconciled":true,"account":provider.owner()["account"],"local":provider.owner()["local"]}));},
                        Ok(None)=>return Ok(json!({"syncUncertain":true,"error":"The original MySync operation has no exact receipt."})),
                        Err(error)=>return Ok(json!({"syncUncertain":true,"error":error})),
                    }
                }
                let accounts=match provider.import_credentials_snapshot(){
                    Ok((snapshot,false))=>snapshot.accounts(),
                    Ok((snapshot,true))=>{self.acknowledge_credential_origin(snapshot);return Ok(json!({"syncReconciled":true,"account":provider.owner()["account"],"local":provider.owner()["local"]}));},
                    Err(error) if centeral_desktop::DesktopCenteral::uncertain(error)=>
                        return Ok(json!({"syncUncertain":true,"error":error})),
                    Err(error) if centeral_desktop::DesktopCenteral::owner_changed(error)=>
                        return Ok(json!({"syncReviewRequired":true,"error":error})),
                    Err(error)=>return Err(error),
                };
                return Ok(json!({"accounts":accounts,"account":provider.owner()["account"],"local":provider.owner()["local"]}));
            }
            Some("centeral-discover")=>{
                self.centeral=None;
                let centeral=centeral_desktop::DesktopCenteral::discover()?;
                let owner=centeral.owner();
                self.centeral=Some(centeral);
                return Ok(json!({"centeralOwner":owner}));
            }
            Some("centeral-bind-owner")=>{
                let current=self.authenticated_portable_current().ok();
                let centeral=self.centeral.as_ref().ok_or("Review the MySync connection first.")?;
                let mut result=centeral.confirm_review(&request)?;
                if let Some(record)=current{
                    match centeral.seed_reviewed_credentials(record.clone()){
                        Ok(true)=>{result["initialSeed"]=json!(true);self.sync_origin=Some(record);}
                        Ok(false)=>(),
                        Err(error) if centeral_desktop::DesktopCenteral::uncertain(error)=>{
                            result["syncUncertain"]=json!(true);result["error"]=json!(error);
                        }
                        Err(error)=>{result["seedError"]=json!(error);}
                    }
                }else{centeral.discard_reviewed_seed();}
                return Ok(result);
            }
            Some("centeral-devices")=>{
                return self.centeral.as_ref().ok_or("Review the MySync connection first.")?.own_devices(&request);
            }
            Some("centeral-own-session")=>{
                return self.centeral.as_ref().ok_or("Review the MySync connection first.")?.own_session(&request);
            }
            Some("centeral-disconnect")=>{
                self.centeral=None;
                return Ok(json!({"centeralClosed":true}));
            }
            _=>{}
        }
        if request["action"] == "history-start" {
            self.park_mailbox()?;
            return Ok(json!({"started":true}));
        }
        if request["action"] == "backfill" {
            let page = request["page"].as_u64().and_then(|v| u32::try_from(v).ok())
                .filter(|&v| v > 0).ok_or("Invalid history page")?;
            if let Some(record) = request.get("id") {
                let id = cache::account(record).ok_or("Missing owner")?;
                if self.cache.draft_owner().as_ref().and_then(cache::account).as_ref() == Some(&id) {
                    if let Some(online) = &mut self.online {
                        return self.cache.backfill(online, page);
                    }
                }
                let (cache, account) = self.idle.get_mut(&id)
                    .filter(|(cache, _)| cache.same_root(&self.cache)).ok_or("Mailbox changed")?;
                let result = cache.backfill(account, page);
                #[cfg(target_os = "android")]
                if !result.as_ref().is_ok_and(|v| !v["next"].is_null()) { self.idle.remove(&id); }
                return result;
            }
            return self.cache.backfill(self.online.as_mut().ok_or("Open a mailbox")?, page);
        }
        if request["action"] == "unified" {
            return cache::unified(&request);
        }
        if request["action"] == "attachment" {
            let data = self.admitted_attachment(&request["id"])?;
            return Ok(live::attachment_json(&request["id"], data));
        }
        if request["action"] == "message-source" {
            // Passive projection of the current admitted raw original:
            // never flush an IMAP flag, open a mailbox or fetch remotely.
            if request["path"] == "draft-copy" {
                if self.cache.draft_owner().as_ref() != Some(&request["owner"]) {
                    return Err("Draft account changed. Reopen the original.");
                }
                return self.files.draft_copy(&request);
            }
            if request["path"]=="responsive-html" {return self.files.responsive_source(&request);}
            return self.files.source(&request["id"], &request["path"]);
        }
        if request["action"]=="draft-sync" {
            if self.cache.draft_context(&request).is_err() {
                return Ok(json!({"draftSynced":false,"error":"Draft account changed"}));
            }
            let synced=self.online.as_mut().is_some_and(|account| drafts::mirror::sync(&self.cache,account,&request).is_ok());
            return Ok(json!({"draftSynced":synced,"draftOwner":self.cache.draft_owner()}));
        }
        if matches!(request["action"].as_str(), Some("draft-list" | "draft-read" | "draft-save" | "draft-delete")) {
            let (anchor, root, owner) = self.cache.draft_context(&request)?;
            return drafts::route(&mut self.draft_init, &anchor, &root, owner, &request);
        }
        // Retire before any account-bound I/O or pending seen finalization.
        // Even a failed replacement cannot leave an old sync approval live.
        if provider_identity::retires_account(request["action"].as_str()) {
            self.provider_identity.retire();
        }
        self.finish_read();
        let Self {
            files,
            cache,
            online,
            pending,
            session,
            manual_login,
            provider_identity,
            ..
        } = self;
        let action = request["action"].as_str().ok_or("Missing action")?;
        if action == "images" {
            return crate::images::load(&request);
        }
        if matches!(action, "cache" | "logout" | "forget-cache") {
            if action == "logout" { self.idle.clear(); }
            if action == "forget-cache" {
                if let Some(id) = cache::account(&request["id"]) { self.idle.remove(&id); }
            }
            #[cfg(target_os = "android")]
            if action == "cache" {
                if let Some(id) = cache::account(&request["id"]) { self.idle.remove(&id); }
            }
            if action == "forget-cache" && !cache.forget(&request["id"])? {
                return Ok(json!({"closed":true}));
            }
            #[cfg(all(unix,not(target_os="android")))]
            { self.sync_origin = None; }
            *online = None;
            *session = None;
            *manual_login = None;
            *pending = None;
            files.clear();
            cache.close();
            if action == "cache" {
                let view = cache.open(&request)?;
                self.idle.retain(|_, (other, _)| cache.same_root(other));
                return Ok(view);
            }
            return Ok(json!({"closed":true}));
        }
        if action == "resume" {
            let record = &request["id"];
            let mut signed = if record.get("refresh").is_some() {
                Some(oauth::Session::restore(record)?)
            } else {
                None
            };
            #[cfg(target_os = "android")]
            let connected: Option<Account> = None;
            #[cfg(not(target_os = "android"))]
            let connected = if request["liveConnection"] == true {
                let id = cache.draft_owner().as_ref().and_then(cache::account).ok_or("Missing owner")?;
                if cache::account(record) != Some(id.clone()) { return Err("Mailbox changed"); }
                Some(self.idle.remove(&id).ok_or("Connection closed. Refresh the inbox.")?.1)
            } else { None };
            let existing = connected.is_some();
            let mut account = if let Some(mut connected) = connected {
                connected.refresh()?;
                connected
            } else if let Some(auth) = signed.as_mut() {
                live::login(auth.imap, &auth.user.clone(), auth.access()?, true)?
            } else {
                live::connect(record)?
            };
            let mut next = cache.resume(record, &mut account, request["changes"].clone())?;
            next["accountCounts"] = request["accountCounts"].clone();
            let mut view = live::route(
                files,
                cache,
                &mut account,
                next["action"].as_str().unwrap(),
                &next,
            )?;
            if cache.page.is_some() {
                // resume already verified the bound owner. Keep the previous page
                // available until shifted previews have been restored.
                cache.restore_previews(&account, &mut view);
                cache.page = None;
            } else {
                cache.bind(cache::identity(
                    record["host"].as_str().unwrap_or_default(),
                    record["user"].as_str().unwrap_or_default(),
                ));
                cache.restore_previews(&account, &mut view);
            }
            if let Some(auth) = &signed {
                view["signedIn"] = json!(auth.user);
            }
            if next["stale"] == true {
                view["stale"] = json!(true);
                view["status"] = json!("Message no longer on this page.");
            }
            view["previews"] = json!(next["action"] == "resume" || next["action"] == "batch");
            let _ = cache.save(&mut account, &view, "resume");
            if next["action"]=="resume" { drafts::mirror::refresh(cache,&mut account,&mut view); }
            *online = Some(account);
            #[cfg(all(unix,not(target_os="android")))]
            { self.sync_origin = (!existing).then(|| record.clone()); }
            *session = signed;
            *manual_login = if !existing && session.is_none() { Some(record.clone()) } else { None };
            *pending = None;
            #[cfg(all(unix,not(target_os="android")))]
            if let Some(auth)=session.as_ref() {
                if let Some(record)=auth.credentials() {
                    view["credential"]=serde_json::from_str(&record).unwrap_or(Value::Null);
                }
            }
            return Ok(view);
        }
        if action == "oauth" {
            let (flow, url) = oauth::Pending::begin(
                request["id"]["provider"].as_str().unwrap_or(""),
                request["id"]["user"].as_str().unwrap_or("").trim(),
            )?;
            *pending = Some(flow);
            return Ok(json!({"authorize":url}));
        }
        if action == "oauth-cancel" {
            *pending = None;
            return Ok(json!({"closed":true}));
        }
        if action == "oauth-poll" || action == "restore" {
            let mut signed = if action == "restore" {
                oauth::Session::restore(&request["id"])?
            } else {
                let flow = pending.take().ok_or("Sign-in expired")?;
                let Some(code) = flow.poll()? else {
                    *pending = Some(flow);
                    return Ok(json!({"waiting":true}));
                };
                // Waiting polls are not account changes. An actual completed
                // authorization is, even when the email text is unchanged.
                provider_identity.retire();
                flow.finish(code)?
            };
            let user = signed.user.clone();
            let account = live::login(signed.imap, &user, signed.access()?, true)?;
            cache.bind(cache::identity(signed.imap, &user));
            *online = Some(account);
            #[cfg(all(unix,not(target_os="android")))]
            { self.sync_origin = (action == "restore").then(||request["id"].clone()); }
            *session = Some(signed);
            *manual_login = None;
            files.clear();
        }
        if action == "submit" {
            if let Some(auth) = session {
                #[cfg(all(unix,not(target_os="android")))]
                let before = auth.credentials();
                let submitted = submission::authorized(auth, &request["changes"]);
                #[cfg(all(unix,not(target_os="android")))]
                if let Some(record) = auth.credentials().filter(|v| Some(v) != before.as_ref()) {
                    let mut result = submitted.unwrap_or_else(|error| json!({"error":error}));
                    result["credential"] = serde_json::from_str(&record).unwrap_or(Value::Null);
                    return Ok(result);
                }
                return submitted;
            }
        }
        // A desktop mailto launch has no active mailbox. It can prefill the
        // editor, but never supplies a transport, login or a send command.
        if action == "mailto" {
            return compose_link(request["path"].as_str().ok_or("Missing address")?);
        }
        let disconnected = action == "read" && online.as_ref().is_some_and(|a| a.history_offline);
        if online.is_none() || disconnected {
            match action {
                "folder" | "older" | "newer" if cache.page.is_some() => {
                    let view = cache.navigate(action, &request)?;
                    files.clear();
                    return Ok(view);
                }
                "read" if cache.page.is_some() || disconnected => {
                    let (mut view, letter, raw) = match online.as_ref() {
                        Some(account) => cache.disconnected_read(account, &request)?,
                        None => cache.offline_read(&request)?,
                    };
                    // offline_read already proved the exact selected folder/row
                    // key, original size and message identity. Admit its raw
                    // handle to the same selection ownership as a live read.
                    let key=request["key"].as_str().ok_or("Message changed. Reopen the message.")?;
                    live::display(files, &mut view, letter, cache.mailbox_address());
                    if !raw.is_empty() { view["original"] = files.add_selected_original(key,raw.into(),&view); }
                    return Ok(view);
                }
                "compose" => return Ok(json!({"editor":{}})),
                "submit" => return submission::submit(&request["id"], &request["changes"]),
                "cancel" => return Ok(json!({"closed":true})),
                _ => {}
            }
        }
        if matches!(action, "connect" | "maildir") {
            let account = if action == "connect" {
                live::connect(&request["id"])?
            } else {
                live::open(request["path"].as_str().ok_or("Choose a Maildir")?)?
            };
            cache.bind(if action == "connect" {
                cache::identity(
                    request["id"]["host"].as_str().unwrap_or_default(),
                    request["id"]["user"].as_str().unwrap_or_default(),
                )
            } else {
                cache::identity("maildir", request["path"].as_str().unwrap_or_default())
            });
            *online = Some(account);
            *pending = None;
            *session = None;
            #[cfg(all(unix,not(target_os="android")))]
            { self.sync_origin = None; }
            *manual_login = if action == "connect" { Some(request["id"].clone()) } else { None };
            files.clear();
        }
        let account = online.as_mut().ok_or("Open a mailbox")?;
        let mut view = live::route(files, cache, account, action, &request)?;
        if matches!(
            action,
            "connect" | "restore" | "oauth-poll" | "refresh" | "folder" | "newer" | "older" | "batch"
        ) {
            view["previews"] = json!(true);
        }
        if action == "warm" {
            view["warmed"] = json!(true);
        }
        if view.get("rows").is_some() {
            if matches!(action,"connect"|"restore"|"oauth-poll"|"refresh") {
                drafts::mirror::refresh(cache,account,&mut view);
            }
            cache.restore_previews(account, &mut view);
            // A confirmed move replaces the source page. Flag batches and
            // copies must leave any pending source refresh alone.
            let saved_action = match (action, request["path"].as_str()) {
                ("batch", Some("move" | "trash")) => "move",
                _ => action,
            };
            let _ = cache.save(account, &view, saved_action);
            #[cfg(all(unix,not(target_os="android")))]
            if action=="connect" {
                if let Some(record)=manual_login.as_ref(){view["credential"]=record.clone();}
            }
            if let Some(auth) = session {
                view["signedIn"] = json!(auth.user);
                #[cfg(all(unix,not(target_os="android")))]
                if matches!(action,"oauth-poll"|"restore"|"refresh"|"resume") {
                    if let Some(record)=auth.credentials() {
                        view["credential"] = serde_json::from_str(&record).unwrap_or(Value::Null);
                    }
                }
            }
        }
        Ok(view)
    }
}

#[cfg(all(test,unix,not(target_os="android")))]
mod mysync_direct_provider_fixture;
