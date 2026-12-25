//! A single session and request protocol for Kotlin and Qt.
#[cfg(target_os = "android")]
mod android;
mod cache;
mod engine;
mod images;
mod mailto;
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
fn mailto_only_prefills_the_editor() {
    let reply =
        compose_link("mailto:user@example.org?subject=Hello%20there&body=A%0AB&server=ignored")
            .unwrap();
    assert_eq!(reply["editor"]["subject"], "Hello there");
    assert_eq!(reply["editor"]["body"], "A\nB");
    assert!(reply["editor"].get("server").is_none());
    assert!(compose_link("mailto:x@example.org?subject=A%0AB").is_err());
}

#[derive(Default)]
pub struct Client {
    files: live::Files,
    cache: cache::Cache,
    online: Option<Account>,
    pending: Option<oauth::Pending>,
    session: Option<oauth::Session>,
}

impl Client {
    #[cfg(target_os = "android")]
    fn credentials(&self) -> String {
        self.session
            .as_ref()
            .and_then(oauth::Session::credentials)
            .unwrap_or_default()
    }

    // Called on the same worker after handing the document to the UI.
    pub fn finish_read(&mut self) -> bool {
        self.online.as_mut().is_none_or(|a| a.finish_read().is_ok())
    }

    pub fn request(&mut self, input: &str) -> String {
        self.request_value(input).to_string()
    }

    fn request_value(&mut self, input: &str) -> Value {
        serde_json::from_str(input)
            .map_err(|_| "Invalid request")
            .and_then(|request| self.dispatch(request))
            .unwrap_or_else(|error| json!({"error": error}))
    }

    fn dispatch(&mut self, request: Value) -> Result<Value, &'static str> {
        if request["action"] == "unified" {
            return cache::unified(&request);
        }
        self.finish_read();
        let Self {
            files,
            cache,
            online,
            pending,
            session,
        } = self;
        let action = request["action"].as_str().ok_or("Missing action")?;
        if action == "images" {
            return crate::images::load(&request);
        }
        if matches!(action, "cache" | "logout" | "forget-cache") {
            if action == "forget-cache" && !cache.forget(&request["id"])? {
                return Ok(json!({"closed":true}));
            }
            *online = None;
            *session = None;
            *pending = None;
            files.clear();
            cache.close();
            if action == "cache" {
                return cache.open(&request);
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
            let mut account = if let Some(auth) = signed.as_mut() {
                live::login(auth.imap, &auth.user.clone(), auth.access()?, true)?
            } else {
                live::connect(record)?
            };
            let next = cache.resume(record, &mut account, request["changes"].clone())?;
            let mut view = live::route(
                files,
                cache,
                &mut account,
                next["action"].as_str().unwrap(),
                &next,
            )?;
            cache.bind(cache::identity(
                record["host"].as_str().unwrap_or_default(),
                record["user"].as_str().unwrap_or_default(),
            ));
            if let Some(auth) = &signed {
                view["signedIn"] = json!(auth.user);
            }
            view["previews"] = json!(next["action"] == "resume");
            let _ = cache.save(&mut account, &view, "resume");
            *online = Some(account);
            *session = signed;
            *pending = None;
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
                flow.finish(code)?
            };
            let user = signed.user.clone();
            let account = live::login(signed.imap, &user, signed.access()?, true)?;
            cache.bind(cache::identity(signed.imap, &user));
            *online = Some(account);
            *session = Some(signed);
            files.clear();
        }
        if action == "submit" {
            if let Some(auth) = session {
                return submission::authorized(auth, &request["changes"]);
            }
        }
        // A desktop mailto launch has no active mailbox. It can prefill the
        // editor, but never supplies a transport, login or a send command.
        if action == "mailto" {
            return compose_link(request["path"].as_str().ok_or("Missing address")?);
        }
        if online.is_none() {
            match action {
                "folder" | "older" | "newer" if cache.page.is_some() => {
                    let view = cache.navigate(action, &request)?;
                    files.clear();
                    return Ok(view);
                }
                "read" if cache.page.is_some() => {
                    let (mut view, letter, raw) = cache.offline_read(&request)?;
                    live::display(files, &mut view, letter, cache.mailbox_address());
                    view["original"] = files.add("message.eml", raw.into());
                    return Ok(view);
                }
                "attachment" if cache.page.is_some() => return files.fetch(&request["id"]),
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
            files.clear();
        }
        let account = online.as_mut().ok_or("Open a mailbox")?;
        let mut view = live::route(files, cache, account, action, &request)?;
        if matches!(
            action,
            "connect" | "restore" | "oauth-poll" | "refresh" | "folder" | "newer" | "older"
        ) {
            view["previews"] = json!(true);
        }
        if action == "warm" {
            view["warmed"] = json!(true);
        }
        if view.get("rows").is_some() {
            let _ = cache.save(account, &view, action);
            if let Some(auth) = session {
                view["signedIn"] = json!(auth.user);
            }
        }
        Ok(view)
    }
}
