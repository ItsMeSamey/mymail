//! Canonical Moshi wire order for the pending-command objects and inherited fields.
use alloc::{collections::BTreeMap, string::String, vec::Vec};
use core::fmt::Write;

use super::{
    json::write_string,
    scope::{self, Scope},
    types::{Command, EncodedCommand, FolderMutation, Record, UidList, UidMap},
};

#[derive(Clone, Copy)]
enum Value<'a> {
    Bool(bool),
    Number(i64),
    Numbers(&'a [Option<i64>]),
    Ascii(&'static str),
    String(&'a [u16]),
    Uids(&'a UidList),
    UidMap(&'a UidMap),
    Scope(&'a Scope),
}

fn ascii(out: &mut String, text: &str) {
    // Only static ASCII field names and enum constants use this path.
    out.push('"');
    out.push_str(text);
    out.push('"');
}

fn number(out: &mut String, value: i64) {
    write!(out, "{value}").expect("writing to String cannot fail");
}

fn list<T>(out: &mut String, values: &[Option<T>], emit: impl Fn(&mut String, &T)) {
    out.push('[');
    for (index, value) in values.iter().enumerate() {
        if index != 0 { out.push(','); }
        if let Some(value) = value {
            emit(out, value);
        } else {
            out.push_str("null");
        }
    }
    out.push(']');
}

impl Value<'_> {
    fn write(self, out: &mut String) {
        match self {
            Self::Bool(b) => out.push_str(if b { "true" } else { "false" }),
            Self::Number(value) => number(out, value),
            Self::Numbers(values) => list(out, values, |out, n| number(out, *n)),
            Self::Ascii(value) => ascii(out, value),
            Self::String(value) => write_string(out, value),
            Self::Uids(values) => list(out, values, |out, uid| write_string(out, uid)),
            Self::UidMap(values) => {
                // A Java Map has one value per key. The typed list keeps
                // first insertion order and replaces with the final value.
                let mut latest: BTreeMap<_, _> = values.iter()
                    .map(|(key, value)| (key.as_slice(), value.as_deref()))
                    .collect();
                out.push('{');
                let mut comma = false;
                for (key, _) in values {
                    // Default serializeNulls=false omits null map values.
                    if let Some(Some(value)) = latest.remove(key.as_slice()) {
                        if comma { out.push(','); }
                        write_string(out, key);
                        out.push(':');
                        write_string(out, value);
                        comma = true;
                    }
                }
                out.push('}');
            }
            Self::Scope(value) => scope::encode(out, value),
        }
    }
}

struct Fields<'a>(Vec<(&'static str, Value<'a>)>);
impl<'a> Fields<'a> {
    fn add(&mut self, name: &'static str, value: Value<'a>) {
        self.0.push((name, value));
    }
    fn optional<T>(&mut self, name: &'static str, value: Option<T>, from: impl FnOnce(T) -> Value<'a>) {
        if let Some(value) = value { self.add(name, from(value)); }
    }
    fn string(&mut self, name: &'static str, value: &'a Option<Vec<u16>>) {
        self.optional(name, value.as_deref(), Value::String);
    }
    fn mutation(&mut self, mutation: &'a FolderMutation) {
        self.optional("mailboxScope", mutation.mailbox_scope.as_ref(), Value::Scope);
        self.string("sourceServerId", &mutation.source_server_id);
        self.string("destinationServerId", &mutation.destination_server_id);
        self.optional("uidValidity", mutation.uid_validity, Value::Number);
        self.add("needsReview", Value::Bool(mutation.needs_review));
        self.string("reviewId", &mutation.review_id);
        self.optional("reportedFolders", mutation.reported_folders.as_deref(), Value::Numbers);
        self.add("transferStarted", Value::Bool(mutation.transfer_started));
        self.add("transferWithoutUidMap", Value::Bool(mutation.transfer_without_uid_map));
        self.optional("movedUidValidity", mutation.moved_uid_validity, Value::Number);
        self.optional("movedUids", mutation.moved_uids.as_ref(), Value::UidMap);
    }
    fn object(mut self) -> String {
        // ClassJsonAdapter stores bindings in a TreeMap, including fields
        // inherited from both PendingCommand and PendingFolderMutation.
        self.0.sort_unstable_by_key(|&(name, _)| name);
        let mut out = String::with_capacity(256);
        out.push('{');
        for (index, (name, value)) in self.0.into_iter().enumerate() {
            if index != 0 { out.push(','); }
            ascii(&mut out, name);
            out.push(':');
            value.write(&mut out);
        }
        out.push('}');
        out
    }
}

/// Encode the typed record as the existing database command name and JSON.
pub fn encode(record: &Record) -> EncodedCommand {
    use Command::*;
    let mut fields = Fields(Vec::with_capacity(16));
    fields.add("databaseId", Value::Number(record.database_id));
    match &record.command {
        SetFlag { folder_id, new_state, flag, uids, mutation } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.add("newState", Value::Bool(*new_state));
            fields.optional("flag", *flag, |flag| Value::Ascii(flag.name()));
            fields.optional("uids", uids.as_ref(), Value::Uids);
            fields.mutation(mutation);
        }
        Delete { folder_id, uids, mutation } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.optional("uids", uids.as_ref(), Value::Uids);
            fields.mutation(mutation);
        }
        Append { folder_id, uid } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.string("uid", uid);
        }
        Replace { folder_id, upload_message_id, delete_message_id, upload_local_uid, upload_message_identity, delete_message_identity } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.add("uploadMessageId", Value::Number(*upload_message_id));
            fields.add("deleteMessageId", Value::Number(*delete_message_id));
            fields.string("uploadLocalUid", upload_local_uid);
            fields.string("uploadMessageIdentity", upload_message_identity);
            fields.string("deleteMessageIdentity", delete_message_identity);
        }
        MarkAllAsRead { folder_id, local_only, mutation } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.add("localOnly", Value::Bool(*local_only));
            fields.mutation(mutation);
        }
        Expunge { folder_id, mutation } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.mutation(mutation);
        }
        MoveOrCopy { src_folder_id, dest_folder_id, is_copy, uids, new_uid_map, mutation } => {
            fields.add("srcFolderId", Value::Number(*src_folder_id));
            fields.add("destFolderId", Value::Number(*dest_folder_id));
            fields.add("isCopy", Value::Bool(*is_copy));
            fields.optional("uids", uids.as_ref(), Value::Uids);
            fields.optional("newUidMap", new_uid_map.as_ref(), Value::UidMap);
            fields.mutation(mutation);
        }
        MoveAndMarkAsRead { src_folder_id, dest_folder_id, new_uid_map, mutation } => {
            fields.add("srcFolderId", Value::Number(*src_folder_id));
            fields.add("destFolderId", Value::Number(*dest_folder_id));
            fields.optional("newUidMap", new_uid_map.as_ref(), Value::UidMap);
            fields.mutation(mutation);
        }
        EmptySpam { folder_id, folder_server_id, mailbox_scope }
        | EmptyTrash { folder_id, folder_server_id, mailbox_scope } => {
            fields.add("folderId", Value::Number(*folder_id));
            fields.string("folderServerId", folder_server_id);
            fields.optional("mailboxScope", mailbox_scope.as_ref(), Value::Scope);
        }
    }
    EncodedCommand { name: record.command.command_name(), data: fields.object() }
}
