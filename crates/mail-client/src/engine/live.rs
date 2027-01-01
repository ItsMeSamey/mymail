use base64::{engine::general_purpose::STANDARD, Engine};
use mail_backend::pimalaya::live::Account;
use serde_json::{json, Value};
use std::{path::Path, time::Duration};

pub(crate) fn connect(options: &Value) -> Result<Account, &'static str> {
    let host = options["host"].as_str().ok_or("Missing host")?.trim();
    let user = options["user"].as_str().ok_or("Missing username")?.trim();
    let secret = options["password"].as_str().ok_or("Missing password")?;
    login(host, user, secret, false)
}

pub(crate) fn login(
    host: &str,
    user: &str,
    secret: &str,
    oauth: bool,
) -> Result<Account, &'static str> {
    if host.is_empty()
        || user.is_empty()
        || secret.is_empty()
        || [host, user, secret]
            .iter()
            .any(|field| field.chars().any(char::is_control))
    {
        return Err("Check IMAP settings");
    }
    let tls = super::tls::connect(host, 993, Duration::from_secs(30))
        .map_err(|_| "IMAP connection or TLS verification failed")?;
    Account::imaps(tls, user, secret, oauth)
}

pub(crate) fn open(path: &str) -> Result<Account, &'static str> {
    Account::maildir(Path::new(path))
}

// Keep only the current selection. A stale menu must never identify a
// different file, even after switching accounts or opening the same row.
#[derive(Default)]
pub(crate) struct Files {
    next: i64,
    parts: std::collections::BTreeMap<i64, std::sync::Arc<Vec<u8>>>,
    original:Option<i64>,
    selected_key:Option<String>,
    draft_folder:Option<String>,
    responsive:mail_backend::mail_file::ResponsiveMedia,
}

impl Files {
    pub(crate) fn clear(&mut self) {
        self.parts.clear();
        self.original=None;
        self.selected_key=None;
        self.draft_folder=None;
        self.responsive=Default::default();
    }

    pub(crate) fn add(&mut self, name: &str, data: std::sync::Arc<Vec<u8>>) -> Value {
        self.next += 1;
        let metadata = json!({"id":self.next,"name":suggested_name(name),"size":data.len()});
        self.parts.insert(self.next, data);
        metadata
    }

    pub(crate) fn add_original(&mut self,data:std::sync::Arc<Vec<u8>>)->Value{
        let metadata=self.add("message.eml",data);
        self.original=metadata["id"].as_i64();
        self.selected_key=None;
        self.draft_folder=None;
        self.responsive=Default::default();
        metadata
    }

    pub(crate) fn add_selected_original(&mut self,key:&str,data:std::sync::Arc<Vec<u8>>,view:&Value)->Value{
        let original=self.add_original(data);
        self.selected_key=Some(key.to_owned());
        if let Some(index) = view["folder"].as_u64() {
            let folder = &view["folders"][index as usize];
            if folder["unifiedFolder"] == "drafts" {
                self.draft_folder = folder["key"].as_str().filter(|s| !s.is_empty()).map(str::to_owned);
            }
        }
        original
    }

    pub(crate) fn draft_copy(&self, request: &Value) -> Result<Value, &'static str> {
        let changed = "Draft changed. Reopen the original.";
        let id = self.original.ok_or(changed)?;
        if request["id"] != id || self.selected_key.as_deref().ok_or(changed)? != request["key"] ||
            self.draft_folder.as_deref().ok_or(changed)? != request["folderKey"] {
            return Err(changed);
        }
        let mut result = crate::drafts::copy::project(self.parts.get(&id).ok_or(changed)?)?;
        for key in ["id", "owner", "key", "folderKey"] {
            result[key] = request[key].clone();
        }
        Ok(result)
    }

    // Account and folder transitions clear all handles. Within the admitted
    // folder, a flag-only view can retain handles only for the same row key
    // and a still-owned original. Return an actual native receipt, never
    // let a host infer source-handle survival from the selected row alone.
    fn retain_flag_selection(&mut self,key:&str)->Option<Value>{
        if self.selected_key.as_deref()==Some(key) {
            if let Some(id)=self.original {
                if let Some(data)=self.parts.get(&id) {
                    return Some(json!({"key":key,"id":id,"size":data.len()}));
                }
            }
        }
        self.clear();
        None
    }

    pub(crate) fn source(&self,id:&Value,kind:&Value)->Result<Value,&'static str>{
        // Only the exact current selection's original may authorize a
        // projection. A MIME attachment is never a message identifier.
        let key=id.as_i64().filter(|v|Some(*v)==self.original)
            .ok_or("Message changed. Reopen the message.")?;
        let data=self.parts.get(&key).ok_or("Message changed. Reopen the message.")?;
        match kind.as_str(){
            Some("plain")=>{
                let text=mail_backend::mail_file::plain_projection(data)
                    .ok_or("Plain text unavailable or too large")?;
                let mut view = json!({"id":key});
                view["body"] = Value::String(text);
                Ok(view)
            }
            Some("forward-attachment")=>{
                let mut projection=super::submission::forward_original(data)?;
                projection["id"]=json!(key);
                Ok(projection)
            }
            Some("headers")=>{
                let headers=mail_backend::mail_file::headers_projection(data)
                    .ok_or("Message headers unavailable or too large")?
                    .into_iter().map(|(name,value)|json!({"name":name,"value":value})).collect::<Vec<_>>();
                Ok(json!({"id":key,"headers":headers}))
            }
            _=>Err("Unknown message source format"),
        }
    }

    pub(crate) fn responsive_source(&mut self,request:&Value)->Result<Value,&'static str>{
        let key=request["id"].as_i64().filter(|v|Some(*v)==self.original)
            .ok_or("Message changed. Reopen the message.")?;
        let data=self.parts.get(&key).ok_or("Message changed. Reopen the message.")?;
        let width=request["width"].as_u64().and_then(|v|u16::try_from(v).ok())
            .filter(|v|(1..=16384).contains(v)).ok_or("Invalid reader width")?;
        let dark=request["dark"].as_bool().ok_or("Invalid reader theme")?;
        let known=request["look"].as_str().ok_or("Invalid reader look")?;
        let (look,letter)=self.responsive.project(data,width,dark,known)
            .ok_or("Responsive message unavailable")?;
        let Some(letter)=letter else {return Ok(json!({"id":key,"look":look,"unchanged":true}));};
        let rich=super::reader::rich_body(&letter);
        // A nondefault look must never fall back to the default MIME text:
        // it can contain content deliberately hidden at this width/theme.
        // rich_body also refuses nonempty projections that exceed its run or
        // HTML byte budget. Do not label those as an intentional empty view.
        // The explicit plain-text action remains available independently.
        let body=if rich.is_none(){
            if look=="default"{format!("{}\n{}\n\n{}",letter.subject,letter.sender,letter.text)}
            else{
                let message=if letter.blocks.is_empty(){
                    "No visible content at this window size or theme."
                }else{
                    "Formatted display limit reached. Choose Show plain text to read the message."
                };
                format!("{}\n{}\n\n{}",letter.subject,letter.sender,message)
            }
        }else{String::new()};
        let mut view = json!({"id":key,"look":look,"unchanged":false});
        set_body(&mut view, body, rich);
        Ok(view)
    }

    pub(crate) fn fetch_raw(&self, id: &Value) -> Result<&[u8], &'static str> {
        id.as_i64()
            .and_then(|key| self.parts.get(&key))
            .map(|data| data.as_slice())
            .ok_or("Attachment unavailable. Reopen the message.")
    }

    pub(crate) fn fetch(&self, id: &Value) -> Result<Value, &'static str> {
        Ok(attachment_json(id, self.fetch_raw(id)?))
    }
}

// Move large projections into the response. json! would serialize borrowed strings.
fn set_body(view: &mut Value, body: String, rich: Option<String>) {
    view["body"] = Value::String(body);
    view["rich"] = rich.map_or(Value::Null, Value::String);
}

// The desktop request protocol still returns the same encoded JSON payload.
// Android can deliver the same admitted bytes without encoding them first.
pub(crate) fn attachment_json(id: &Value, data: &[u8]) -> Value {
    let mut view = json!({"id":id});
    view["data"] = Value::String(STANDARD.encode(data));
    view
}

pub(crate) fn route(
    selection: &mut Files,
    cache: &crate::cache::Cache,
    account: &mut Account,
    action: &str,
    request: &Value,
) -> Result<Value, &'static str> {
    let index = || {
        request["id"]
            .as_u64()
            .and_then(|id| usize::try_from(id).ok())
            .ok_or("Invalid row")
    };
    let message_index = || {
        if account.uid_validity().is_none() { return index(); }
        let key = request["key"].as_str().ok_or("Missing message key")?;
        (0..account.rows.len()).find(|&i| account.row_key(i).as_deref() == Some(key))
            .ok_or("Message no longer on this page.")
    };
    let mut opened = None;
    let mut selected = None;
    let mut retained_original=None;

    let mut status = "";
    if matches!(action,"read"|"seen"|"star"|"batch"|"warm")&&!account.selection_valid(){
        return Err("Mailbox selection changed. Refresh the mailbox.");
    }

    match action {
        "connect" | "maildir" | "oauth-poll" | "restore" | "resume" => (),
        "attachment" => return selection.fetch(&request["id"]),
        "cancel" => return Ok(json!({"closed":true})),
        "compose" => return Ok(json!({"editor":{}})),
        "submit" => return super::submission::submit(&request["id"], &request["changes"]),
        "refresh" => account.refresh()?,
        "warm" => cache.warm(account),
        "batch" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let keys = request["id"]
                .as_array()
                .ok_or("Missing selection")?
                .iter()
                .map(|v| v.as_str().ok_or("Invalid selection"))
                .collect::<Result<Vec<_>, _>>()?;
            // Host keys are opaque and epoch-scoped for IMAP. Resolve each
            // exactly against the current selected page before issuing UIDs.
            let raw_keys=keys.iter().map(|key|account.rows.iter().enumerate().find_map(|(i,row)|
                (account.row_key(i).as_deref()==Some(*key)).then(||row.id.clone())).ok_or("Selection changed"))
                .collect::<Result<Vec<_>,_>>()?;
            let raw_keys=raw_keys.iter().map(String::as_str).collect::<Vec<_>>();
            let operation = request["path"].as_str().ok_or("Missing action")?;
            let target = request["changes"]["destination"].as_u64().and_then(|n| usize::try_from(n).ok());
            // A server may apply a transfer even if its reply never arrives.
            // Mark only validated IMAP commands, before sending any UIDs.
            account.batch_with_transfer(&raw_keys, operation, target, |from, to| {
                cache.pending_transfer(to);
                if operation != "copy" { cache.pending_transfer(from); }
            })?;
            if operation == "copy" {
                status = if keys.len() == 1 { "Message copied" } else { "Messages copied" };
            }
        }
        "folder" => account.select(index()?)?,
        "newer" | "older" => account.turn(action == "older")?,
        "seen" | "star" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let id = message_index()?;
            let row_key=account.row_key(id).ok_or("Message unavailable")?;
            if request["key"].as_str()!=Some(row_key.as_str()) {
                return Err("Message changed. Refresh the mailbox.");
            }
            let enabled = request["enabled"].as_bool().ok_or("Missing flag value")?;
            if action == "seen" {
                account.set_seen(id, enabled)?;
            } else {
                account.set_starred(id, enabled)?;
            }
            retained_original=selection.retain_flag_selection(request["key"].as_str().unwrap());
            selected = Some(id);
        }
        "read" if request["folder"].as_u64() == Some(account.folder as u64) => {
            let id = message_index()?;
            let current_key=account.row_key(id).ok_or("Message unavailable")?;
            if (account.uid_validity().is_some() || request.get("key").is_some()) &&
                request["key"].as_str()!=Some(current_key.as_str())
            {
                return Err("Message changed. Refresh the mailbox.");
            }
            opened = Some(match cache.live_read(account, id) {
                Some(letter) => letter,
                None => account.read(id)?,
            });
            // A read-only mailbox must still be readable.
            if account.queue_seen(id).is_err() {
                status = "Could not mark message as read";
            }
            selected = Some(id);
        }
        _ => return Err("Unavailable for this mailbox"),
    }
    if selected.is_none() {
        selection.clear();
    }
    if request["accountCounts"] == true && matches!(action, "connect" | "restore" | "oauth-poll" | "refresh" | "resume") {
        account.refresh_account_counts();
    }
    let counts = account.counts;
    let mut folders: Vec<_> = account
        .folders
        .iter()
        .enumerate()
        .map(|(id, f)| json!({"id":id,"key":f.id,"name":f.name,"unread":f.unread,
            "role":account.folder_roles.get(&f.id)}))
        .collect();
    crate::cache::label_folders(&mut folders);
    let rows=account.rows.iter().enumerate().map(|(id,row)|{
        let sender=row.from.first().map(|a|a.name.as_ref().filter(|s|!s.is_empty()).unwrap_or(&a.email));
        let key=account.row_key(id).ok_or("Mailbox returned an ambiguous message identity")?;
        let (thread, preview) = account.thread_and_preview(id);
        let mut item = json!({"id":id,"mid":row.message_id,"bytes":row.size,"thread":thread,"sender":sender,"address":row.from.first().map(|a|&a.email),"subject":row.subject,"date":row.date.as_ref().map(|d|d.timestamp_millis()),
            "star":row.flags.iter().any(|f|f.is_flagged()),"read":account.pending(id) || row.flags.iter().any(|f|f.is_seen())});
        item["key"] = Value::String(key);
        item["preview"] = Value::String(preview);
        Ok(item)
    }).collect::<Result<Vec<_>,&'static str>>()?;
    let mut view = json!({"live":true,"trash":account.trash().is_some(),"files":[],"reply":false,"replyFields":null,"folder":account.folder,"selected":selected,
        "body":"","rich":null,"number":account.page,"accountCounts":{"scope":"inbox-and-declared-starred","unread":counts.unread,"starred":counts.starred,"observedAtMillis":counts.observed_millis},"older":account.older(),"newer":account.newer(),"status":if rows.is_empty() {"No messages"} else {status}});
    view["folders"] = Value::Array(folders);
    view["rows"] = Value::Array(rows);
    if let Some(epoch)=account.uid_validity(){view["uidValidity"]=json!(epoch);}
    if cache.large_pending(account) { view["largePending"] = json!(true); }
    if let Some(letter) = opened {
        display(selection, &mut view, letter, cache.mailbox_address());
        if let Some(id)=selected {
            if let (Some(raw),Some(key))=(account.original(id),account.row_key(id)){
                view["original"]=selection.add_selected_original(&key,raw,&view);
            }
        }
    }
    if let Some(receipt)=retained_original{view["retainedOriginal"]=receipt;}
    Ok(view)
}

pub(crate) fn display(
    selection: &mut Files,
    view: &mut Value,
    letter: mail_backend::mail_file::Letter,
    owner: &str,
) {
    let mut reply = Value::Null;
    let mut body = String::new();
    let mut files = Vec::new();
    let rich = super::reader::rich_body(&letter);
    selection.clear();
    for part in letter.attachments {
        files.push(selection.add(&part.name, part.data));
    }
    if let Some(to) = letter
        .reply_address
        .filter(|s| s.parse::<lettre::Address>().is_ok())
    {
        let subject = if letter
            .subject
            .get(..3)
            .is_some_and(|s| s.eq_ignore_ascii_case("re:"))
        {
            letter.subject.clone()
        } else {
            format!("Re: {}", letter.subject)
        };
        reply = json!({"to":to, "subject":subject, "parent":letter.message_id});
        let mut seen = std::collections::HashSet::from([owner.to_lowercase(), to.to_lowercase()]);
        let cc: Vec<_> = letter.participants.iter()
            .filter(|(role, _, _)| matches!(*role, "to" | "cc"))
            .map(|(_, _, email)| email.as_str())
            .filter(|email| email.parse::<lettre::Address>().is_ok() && seen.insert(email.to_lowercase()))
            .collect();
        if !cc.is_empty() {
            let mut all = reply.clone();
            all["cc"] = Value::String(cc.join(", "));
            view["replyAllFields"] = all;
        }
    }

    if rich.is_none() {
        body = format!("{}\n{}\n\n{}", letter.subject, letter.sender, letter.text);
    }

    let mut headers = json!({});
    for (role, name, address) in letter.participants.iter() {
        if headers[*role].is_null() {
            headers[*role] = Value::Array(Vec::new());
        }
        if let Some(list) = headers[*role].as_array_mut() {
            list.push(json!({"name": name, "address": address}));
        }
    }
    view["headers"] = headers;
    view["files"] = json!(files);
    set_body(view, body, rich);
    view["responsive"]=json!(letter.responsive);
    view["reply"] = json!(!reply.is_null());
    view["replyFields"] = reply;
}

// An attachment name is only a suggestion for a native Save As dialog.
fn suggested_name(raw: &str) -> String {
    let leaf = raw.rsplit(['/', '\\']).next().unwrap_or_default();
    let safe: String = leaf
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || " .-_()".contains(c) {
                c
            } else {
                '_'
            }
        })
        .collect();
    let name = safe.trim_matches([' ', '.']);
    if name.is_empty() || name.len() > 200 {
        "attachment.bin".into()
    } else {
        name.into()
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn response_owns_render_buffers_and_clears_stale_markup() {
        let mut view = serde_json::json!({"id":42});
        let rich = "<p>é</p>".repeat(4096);
        let ptr = rich.as_ptr();
        super::set_body(&mut view, String::new(), Some(rich));
        assert_eq!(view["rich"].as_str().unwrap().as_ptr(), ptr);
        let plain = "plain".repeat(4096);
        let ptr = plain.as_ptr();
        super::set_body(&mut view, plain, None);
        assert_eq!(view["body"].as_str().unwrap().as_ptr(), ptr);
        assert!(view.get("rich").unwrap().is_null());
        assert_eq!(view["id"], 42);
    }

    #[test]
    fn only_selected_file_bytes_cross_the_bridge() {
        let mut files = super::Files::default();
        let old = files.add("a", vec![1].into());
        assert!(old.get("data").is_none());
        assert_eq!(files.fetch(&old["id"]).unwrap()["data"], "AQ==");
        assert_eq!(files.fetch_raw(&old["id"]).unwrap(), &[1]);
        files.clear();
        let new = files.add("a", vec![2].into());
        assert!(files.fetch(&old["id"]).is_err());
        assert!(files.fetch_raw(&old["id"]).is_err());
        assert_eq!(files.fetch(&new["id"]).unwrap()["data"], "Ag==");
        assert_eq!(files.fetch_raw(&new["id"]).unwrap(), &[2]);
    }

    #[test]
    fn raw_attachment_is_the_retained_bytes_including_empty_and_large_parts() {
        let mut files = super::Files::default();
        let empty = files.add("empty.bin", Vec::new().into());
        assert!(files.fetch_raw(&empty["id"]).unwrap().is_empty());
        let data = std::sync::Arc::new(vec![0xa5; 10 * 1024 * 1024]);
        let metadata = files.add("large.bin", data.clone());
        let admitted = files.fetch_raw(&metadata["id"]).unwrap();
        assert_eq!(admitted.len(), data.len());
        assert_eq!(admitted.as_ptr(), data.as_ptr(), "no intermediate native copy");
        assert!(files.fetch_raw(&serde_json::json!(0)).is_err());
        assert!(files.fetch_raw(&serde_json::json!("1")).is_err());
        files.clear();
        assert!(files.fetch_raw(&metadata["id"]).is_err());
    }

    #[test]
    fn forwarded_rfc822_requires_current_original_not_attachment_or_stale_id(){
        let mut files=super::Files::default();
        let raw=b"From: sender@example.org\r\nSubject: Test\r\n\r\nbody\r\n";
        let kind=serde_json::json!("forward-attachment");
        let attachment=files.add("message.eml",raw.to_vec().into());
        assert!(files.source(&attachment["id"],&kind).is_err());
        let original=files.add_original(raw.to_vec().into());
        let prepared=files.source(&original["id"],&kind).unwrap();
        assert_eq!(prepared["id"],original["id"]);
        assert_eq!(prepared["editor"]["forwarded"]["kind"],"rfc822");
        files.clear();
        assert!(files.source(&original["id"],&kind).is_err());
    }

    #[test]
    fn source_projection_is_local_to_exact_selected_original(){
        let raw=b"From: sender@example.org\r\nSubject: =?UTF-8?Q?H=C3=A9llo?=\r\nX-Trace: one\r\nX-Trace: two\r\n\tfolded\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<p>Body <b>text</b></p>";
        let mut files=super::Files::default();
        let attachment=files.add("message.eml",raw.to_vec().into());
        assert!(files.source(&attachment["id"],&serde_json::json!("plain")).is_err());
        let original=files.add_original(raw.to_vec().into());
        let plain=files.source(&original["id"],&serde_json::json!("plain")).unwrap();
        assert_eq!(plain["id"],original["id"]);
        assert!(plain["body"].as_str().unwrap().contains("Body"));
        assert!(!plain["body"].as_str().unwrap().contains("<b>"));
        let headers=files.source(&original["id"],&serde_json::json!("headers")).unwrap();
        let rows=headers["headers"].as_array().unwrap();
        assert_eq!(rows[1]["value"],"Héllo");
        let trace:Vec<_>=rows.iter().filter(|r|r["name"].as_str().unwrap().eq_ignore_ascii_case("x-trace")).collect();
        assert_eq!(trace.len(),2);
        assert_eq!(trace[0]["value"],"one");
        assert_eq!(trace[1]["value"],"two folded");
        assert!(!headers.to_string().contains("Body"));
        assert!(files.source(&original["id"],&serde_json::json!("other")).is_err());
        files.clear();
        let later=files.add_original(raw.to_vec().into());
        assert_ne!(later["id"],original["id"]);
        assert!(files.source(&original["id"],&serde_json::json!("headers")).is_err());
        assert!(files.source(&later["id"],&serde_json::json!("headers")).is_ok());
    }

    #[test]
    fn responsive_source_tracks_current_original_pane_and_applied_look(){
        let raw=br##"Subject: Responsive CTA
Content-Type: text/html; charset=utf-8

<style>
.mobile,.night{display:none}
@media (max-width:480px){.wide{display:none}.mobile{display:block}}
@media (prefers-color-scheme:dark){.day{display:none}.night{display:block}}
</style>
<table class="wide"><tr><td bgcolor="#004080"><a href="https://example.org/wide">Wide CTA</a></td></tr></table>
<table class="mobile"><tr><td bgcolor="#004080"><a href="https://example.org/mobile">Mobile CTA</a></td></tr></table>
<p class="day">Day label</p><p class="night">Night label</p>
<script>evil()</script>"##;
        let letter=mail_backend::mail_file::read(raw).unwrap();
        assert!(letter.responsive);
        let default=super::super::reader::rich_body(&letter).unwrap();
        assert!(default.contains("Wide CTA") && default.contains("Day label"));
        assert!(!default.contains("Mobile CTA") && !default.contains("Night label"));
        let mut files=super::Files::default();
        let attachment=files.add("message.eml",raw.to_vec().into());
        let original=files.add_original(raw.to_vec().into());
        let request=|id:&serde_json::Value,width,dark,look:&str|serde_json::json!({"id":id,"width":width,"dark":dark,"look":look});
        assert!(files.responsive_source(&request(&attachment["id"],360,false,"default")).is_err());
        let mobile=files.responsive_source(&request(&original["id"],360,false,"default")).unwrap();
        let rich=mobile["rich"].as_str().unwrap();
        assert!(rich.contains("Mobile CTA") && rich.contains("Day label") && rich.contains("https://example.org/mobile"));
        assert!(!rich.contains("Wide CTA") && !rich.contains("Night label") && !rich.contains("evil()"));
        let look=mobile["look"].as_str().unwrap();
        assert!(files.responsive_source(&request(&original["id"],420,false,look)).unwrap()["unchanged"]==true);
        // The UI may have discarded a result in transit: no false server-side memoization.
        assert!(files.responsive_source(&request(&original["id"],420,false,"default")).unwrap()["unchanged"]==false);
        let dark=files.responsive_source(&request(&original["id"],420,true,look)).unwrap();
        let rich=dark["rich"].as_str().unwrap();
        assert!(rich.contains("Mobile CTA") && rich.contains("Night label"));
        assert!(!rich.contains("Day label") && !rich.contains("Wide CTA"));
        let wide=files.responsive_source(&request(&original["id"],1000,true,dark["look"].as_str().unwrap())).unwrap();
        let rich=wide["rich"].as_str().unwrap();
        assert!(rich.contains("Wide CTA") && rich.contains("Night label") && !rich.contains("Mobile CTA"));
        let restore=files.responsive_source(&request(&original["id"],1280,false,wide["look"].as_str().unwrap())).unwrap();
        assert_eq!(restore["rich"].as_str().unwrap(),default);
        assert!(files.responsive_source(&request(&original["id"],0,false,"default")).is_err());
        files.clear();
        assert!(files.responsive_source(&request(&original["id"],360,false,"default")).is_err());
    }

    #[test]
    fn responsive_budget_refusal_is_not_an_empty_look_or_default_text(){
        // Below MailCraft's input/block bounds, above the passive reader's
        // run budget (paragraph + span per visible row). The default look
        // is small; at mobile width the retained typed look is not empty.
        let raw=format!("Subject: Responsive budget\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<style>.mobile{{display:none}} @media (max-width:480px){{.desktop{{display:none}}.mobile{{display:block}}}}</style><p class='desktop'>Default-only witness</p><div class='mobile'>{}</div>","<p>Mobile row witness</p>".repeat(9000));
        let mut media=mail_backend::mail_file::ResponsiveMedia::default();
        let (look,letter)=media.project(raw.as_bytes(),360,false,"default").unwrap();
        let letter=letter.unwrap();
        assert_ne!(look,"default");
        assert!(mailcraft_html::has_text(&letter.blocks));
        assert!(letter.blocks.len()>=9000,"fixture must reach the renderer's run budget");
        assert!(super::super::reader::rich_body(&letter).is_none());
        let mut files=super::Files::default();
        let original=files.add_original(raw.into_bytes().into());
        let request=|id:&serde_json::Value,width,look:&str|serde_json::json!({"id":id,"width":width,"dark":false,"look":look});
        let mobile=files.responsive_source(&request(&original["id"],360,"default")).unwrap();
        let body=mobile["body"].as_str().unwrap();
        assert!(mobile["rich"].is_null());
        assert!(body.contains("Formatted display limit reached"));
        assert!(!body.contains("No visible content")&&!body.contains("Default-only witness"));
        let mobile_look=mobile["look"].as_str().unwrap();
        let restored=files.responsive_source(&request(&original["id"],1280,mobile_look)).unwrap();
        assert!(restored["rich"].as_str().unwrap().contains("Default-only witness"));
        assert!(!restored["rich"].as_str().unwrap().contains("Mobile row witness"));

        // A genuinely empty responsive view still reports no visible content,
        // and never substitutes the desktop-only body.
        let hidden=b"Subject: Hidden\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<style>@media (max-width:480px){.desktop{display:none}}</style><p class='desktop'>Hidden witness</p>";
        files.clear();
        let original=files.add_original(hidden.to_vec().into());
        let mobile=files.responsive_source(&request(&original["id"],360,"default")).unwrap();
        assert!(mobile["rich"].is_null());
        let body=mobile["body"].as_str().unwrap();
        assert!(body.contains("No visible content"));
        assert!(!body.contains("Formatted display limit reached")&&!body.contains("Hidden witness"));
    }

    #[test]
    fn oversized_html_does_not_replace_explicit_plain_alternative(){
        let html=format!("<p>{}</p><p>HTML end marker</p>","x".repeat(mail_backend::mail_file::MAX_BYTES/8));
        let raw=format!("From: sender@example.org\r\nSubject: alternative\r\nContent-Type: multipart/alternative; boundary=fixture\r\n\r\n--fixture\r\nContent-Type: text/plain; charset=utf-8\r\n\r\nDistinct explicit text\r\n--fixture\r\nContent-Type: text/html; charset=utf-8\r\n\r\n{html}\r\n--fixture--\r\n");
        let text=mail_backend::mail_file::plain_projection(raw.as_bytes()).unwrap();
        assert_eq!(text.trim(),"Distinct explicit text");
        let html_only=format!("Subject: HTML only\r\nContent-Type: text/html; charset=utf-8\r\n\r\n{html}");
        let fallback=mail_backend::mail_file::plain_projection(html_only.as_bytes()).unwrap();
        assert!(fallback.contains("HTML end marker"));
    }

    #[test]
    fn header_projection_never_returns_a_partial_or_oversized_header_block(){
        let mut raw=b"Subject: ".to_vec();
        raw.resize(256*1024+16,b'x');
        raw.extend_from_slice(b"\r\n\r\nbody");
        let mut files=super::Files::default();
        let id=files.add_original(raw.into());
        assert!(files.source(&id["id"],&serde_json::json!("headers")).is_err());
        let id=files.add_original(b"Subject: no separator".to_vec().into());
        assert!(files.source(&id["id"],&serde_json::json!("headers")).is_err());
    }
    #[test]
    fn attachment_names_never_choose_a_path() {
        assert_eq!(super::suggested_name(r"../../a\file.txt"), "file.txt");
        assert_eq!(super::suggested_name(".."), "attachment.bin");
        assert_eq!(super::suggested_name(".hidden\u{202e}txt"), "hidden_txt");
    }
}

#[test]
fn recipient_roles_stay_separate_from_the_reply_target() {
    let letter = mail_backend::mail_file::read(b"From: Casey <casey@example.org>\r\nTo: Pat <pat@example.org>\r\nCc: other@example.org, me@example.org\r\nReply-To: replies@example.org\r\nSubject: Roles\r\n\r\nHello").unwrap();
    let mut view = json!({});
    display(&mut Files::default(), &mut view, letter, "Me@example.org");
    assert_eq!(view["replyAllFields"]["cc"], "pat@example.org, other@example.org");
    assert_eq!(view["headers"]["from"][0]["name"], "Casey");
    assert_eq!(view["headers"]["to"][0]["address"], "pat@example.org");
    assert_eq!(view["headers"]["cc"][1]["address"], "me@example.org");
    assert!(view["headers"].get("bcc").is_none());
    assert_eq!(view["replyFields"]["to"], "replies@example.org");
}
