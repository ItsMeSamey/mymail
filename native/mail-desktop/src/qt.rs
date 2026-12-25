//! One Qt window owns one child process. Mail data travels only over its private pipes.
mod live;
mod oauth;
mod reader;
mod submission;
use super::{
    default_profile,
    draft::{DraftKey, DraftSession, Field, QueueState, SaveKind},
    App,
};
use serde_json::{json, Value};
use std::io::{self, BufRead, Write};

fn snapshot(app: &mut App) -> Value {
    app.prepare_folder_counts();
    let folders: Vec<_> = app
        .folders
        .iter()
        .map(|f| {
            json!({
                "id": f.id, "name": f.name, "unread": f.unread_count, "stars": f.starred_count
            })
        })
        .collect();
    let rows: Vec<_> = app
        .messages
        .iter()
        .map(|r| {
            json!({
                "id": r.0, "subject": r.1, "sender": r.2.sender, "date": r.2.timestamp_ms,
                "star": r.2.starred, "read": r.2.read, "preview": r.2.preview
            })
        })
        .collect();
    json!({"folders": folders, "folder": app.folder_id, "rows": rows,
           "reply": app.drawn_reply().is_some(), "selected": app.message_id, "body": app.body_text(), "rich": reader::offline_body(&app.reader), "status": app.status.text(&[]),
           "older": app.has_older(), "newer": app.has_newer()})
}

#[derive(Default)]
struct Editor {
    choices: Vec<DraftKey>,
    current: Option<DraftSession>,
}

impl Editor {
    fn begin(&mut self, session: DraftSession) -> Value {
        self.current = Some(session);
        let fields = self.current.as_ref().unwrap().fields();
        json!({"editor":{"to":fields.to,"cc":fields.cc,"bcc":fields.bcc,
            "replyTo":fields.reply_to,"subject":fields.subject,"body":fields.body,
            "receipt":fields.request_read_receipt}})
    }

    fn save(&mut self, app: &App, request: &Value) -> Result<Value, &'static str> {
        let draft = self.current.as_mut().ok_or("Reopen the draft")?;
        for (key, field) in [
            ("to", Field::To),
            ("cc", Field::Cc),
            ("bcc", Field::Bcc),
            ("replyTo", Field::ReplyTo),
            ("subject", Field::Subject),
            ("body", Field::Body),
        ] {
            if let Some(value) = request[key].as_str() {
                draft.set(field, value.into());
            }
        }
        if let Some(value) = request["receipt"].as_bool() {
            draft.set_request_read_receipt(value);
        }
        if draft.fields().is_empty() {
            return Err("Empty draft");
        }
        let store = app
            .draft_target()
            .open()
            .map_err(|_| "Draft store unavailable")?;
        store
            .persist(draft, SaveKind::Explicit)
            .map_err(|_| "Could not save draft. Check the account and draft revision.")?;
        self.current = None;
        Ok(json!({"saved":true}))
    }
}

fn compose_link(link: &str) -> Result<Value, &'static str> {
    let fields = super::draft::mailto::parse(link)?;
    for header in [&fields.to, &fields.cc, &fields.bcc, &fields.subject] {
        if header.encode_utf16().count() > 32767 {
            return Err("Message header too long");
        }
    }
    let parent = fields.in_reply_to.as_ref().map(|thread| thread.message_id())
        .and_then(|id| id.strip_prefix('<')?.strip_suffix('>'));
    Ok(json!({"editor":{"to":fields.to,"cc":fields.cc,"bcc":fields.bcc,
        "subject":fields.subject,"body":fields.body,"parent":parent}}))
}

#[cfg(test)]
#[test]
fn mailto_only_prefills_the_editor() {
    let reply = compose_link("mailto:user@example.org?subject=Hello%20there&body=A%0AB&server=ignored").unwrap();
    assert_eq!(reply["editor"]["subject"], "Hello there");
    assert_eq!(reply["editor"]["body"], "A\nB");
    assert!(reply["editor"].get("server").is_none());
    assert!(compose_link("mailto:x@example.org?subject=A%0AB").is_err());
}

fn dispatch(
    state: &mut Option<App>,
    files: &mut live::Files,
    online: &mut Option<mail_backend::pimalaya::live::Account>,
    pending: &mut Option<oauth::Pending>,
    session: &mut Option<oauth::Session>,
    editor: &mut Editor,
    request: Value,
) -> Result<Value, &'static str> {
    let action = request["action"].as_str().ok_or("Missing action")?;
    let id = || request["id"].as_i64().ok_or("Missing ID");
    if action == "oauth" {
        let (flow, url) = oauth::Pending::begin(request["id"]["provider"].as_str().unwrap_or(""),
            request["id"]["user"].as_str().unwrap_or("").trim())?;
        *pending = Some(flow);
        return Ok(json!({"authorize":url}));
    }
    if action == "oauth-cancel" {
        *pending = None;
        return Ok(json!({"closed":true}));
    }
    if action == "oauth-poll" {
        let flow = pending.take().ok_or("Sign-in expired")?;
        let Some(code) = flow.poll()? else {
            *pending = Some(flow);
            return Ok(json!({"waiting":true}));
        };
        let mut signed = flow.finish(code)?;
        let user = signed.user.clone();
        let account = live::login(signed.imap, &user, signed.access()?, true)?;
        *online = Some(account);
        *session = Some(signed);
        *state = None;
        *editor = Editor::default();
    }
    if action == "submit" {
        if let Some(auth) = session {
            return submission::authorized(auth, &request["changes"]);
        }
    }
    // A desktop mailto launch has no active mailbox. It can prefill the
    // editor, but never supplies a transport, login or a send command.
    if state.is_none() && online.is_none() {
        match action {
            "compose" => return Ok(json!({"editor":{}})),
            "mailto" => return compose_link(request["path"].as_str().ok_or("Missing address")?),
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
        *online = Some(account);
        *session = None;
        *state = None;
        *editor = Editor::default();
    }
    if action != "open" {
        if let Some(account) = online.as_mut() {
            let mut view = live::route(files, account, action, &request)?;
            if view.get("rows").is_some() {
                if let Some(auth) = session { view["signedIn"] = json!(auth.user); }
            }
            return Ok(view);
        }
    }
    if action == "open" {
        let path = match request["path"].as_str() {
            Some(path) if !path.is_empty() => path.into(),
            _ => default_profile().map_err(|_| "Choose an account database")?,
        };
        let app = App::open(&path);
        if app.store.is_none() {
            return Ok(json!({"error": app.status.text(&[])}));
        }
        *editor = Editor::default();
        files.clear();
        *session = None;
        *online = None;
        *state = Some(app);
    }
    let app = state.as_mut().ok_or("Choose an account database")?;
    match action {
        "open" => (),
        "refresh" => {
            *editor = Editor::default();
            app.reload();
        }
        "compose" => return Ok(editor.begin(DraftSession::new())),
        "reply" => {
            let session = app
                .drawn_reply()
                .and_then(|offer| app.reply_draft_with(offer, |_, _| None))
                .ok_or("Reply unavailable. Refresh the mailbox.")?;
            return Ok(editor.begin(session));
        }
        "drafts" => {
            let drafts = app
                .draft_target()
                .open()
                .and_then(|store| store.list())
                .map_err(|_| "Draft store unavailable")?;
            editor.choices.clear();
            let mut titles = Vec::new();
            for draft in drafts {
                if matches!(
                    draft.queue,
                    QueueState::Held | QueueState::Locked | QueueState::Detached
                ) {
                    continue;
                }
                titles.push(draft.picker_title(96, "(No subject)"));
                editor.choices.push(draft.key);
            }
            return Ok(json!({"drafts":titles}));
        }
        "resume" => {
            let key = *editor
                .choices
                .get(id()? as usize)
                .ok_or("Draft unavailable")?;
            let session = app
                .draft_target()
                .open()
                .and_then(|store| store.resume_selection(key))
                .map_err(|_| "Draft changed. Reopen the draft list.")?;
            return Ok(editor.begin(session));
        }
        "save" => return editor.save(app, &request["changes"]),
        "cancel" => {
            editor.current = None;
            return Ok(json!({"closed":true}));
        }
        "folder" => {
            app.select_folder(id()?);
        }
        "older" => app.turn_page(true),
        "newer" => app.turn_page(false),
        "read" => {
            let message = id()?;
            if request["folder"].as_i64() != app.folder_id
                || !app.messages.iter().any(|r| r.0 == message)
            {
                return Err("Message unavailable");
            }
            app.select_message(message);
        }
        _ => return Err("Unknown action"),
    }
    Ok(snapshot(app))
}

pub fn serve() -> io::Result<()> {
    let mut state = None;
    let mut files = live::Files::default();
    let mut online = None;
    let mut pending = None;
    let mut session = None;
    let mut editor = Editor::default();
    let mut out = io::stdout().lock();
    for line in io::stdin().lock().lines() {
        let response = serde_json::from_str(&line?)
            .map_err(|_| "Invalid request")
            .and_then(|request| dispatch(&mut state, &mut files, &mut online, &mut pending, &mut session, &mut editor, request))
            .unwrap_or_else(|error| json!({"error": error}));
        serde_json::to_writer(&mut out, &response)?;
        out.write_all(b"\n")?;
        out.flush()?;
    }
    Ok(())
}
