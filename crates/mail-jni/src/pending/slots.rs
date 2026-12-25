//! Typed JVM slots, valid for one call. The only disk representation is the
//! existing pending_commands JSON. Null and empty lists/maps remain distinct.
use mail_backend::pending_commands::{
    Command::*, Command, Flag, FolderMutation, JavaString, MailboxScope, Scope, UidMap,
};

type Slot = Option<JavaString>;
type Slots = Vec<Slot>;

fn text(value: impl ToString) -> JavaString {
    value.to_string().encode_utf16().collect()
}

pub(super) struct Reader(pub std::vec::IntoIter<Slot>);

impl Reader {
    fn next(&mut self) -> Option<Slot> { self.0.next() }
    fn required(&mut self) -> Option<JavaString> { self.next()? }
    fn string(&mut self) -> Option<String> { String::from_utf16(&self.required()?).ok() }
    fn number(&mut self) -> Option<i64> { self.string()?.parse().ok() }
    fn boolean(&mut self) -> Option<bool> { self.string()?.parse().ok() }
    fn optional(&mut self) -> Option<Option<i64>> {
        match self.next()? {
            None => Some(None),
            Some(raw) => Some(Some(String::from_utf16(&raw).ok()?.parse().ok()?)),
        }
    }

    fn list<T>(&mut self, f: impl FnMut(&mut Self) -> Option<T>) -> Option<Option<Vec<T>>> {
        let Some(n) = self.optional()? else { return Some(None) };
        let count = usize::try_from(n).ok()?;
        if count > self.0.len() { return None; }
        let mut f = f;
        Some(Some((0..count).map(|_| f(self)).collect::<Option<_>>()?))
    }

    fn map(&mut self) -> Option<Option<UidMap>> {
        self.list(|r| Some((r.required()?, r.next()?)))
    }

    pub(super) fn scope(&mut self) -> Option<Option<Scope>> {
        match self.optional()? {
            None => Some(None),
            Some(0) => Some(Some(Scope::restore_held(&self.string()?)?)),
            Some(1) => Some(Some(Scope::Known(MailboxScope {
                protocol: self.required()?, host: self.required()?, port: self.number()?.try_into().ok()?,
                security: self.required()?, authentication: self.required()?, username: self.required()?,
                certificate_alias: self.next()?, auto_detect_namespace: self.boolean()?,
                path_prefix: self.next()?, folder_delimiter: self.required()?,
            }))),
            _ => None,
        }
    }

    fn mutation(&mut self) -> Option<FolderMutation> {
        Some(FolderMutation {
            mailbox_scope: self.scope()?, source_server_id: self.next()?, destination_server_id: self.next()?,
            uid_validity: self.optional()?, needs_review: self.boolean()?, review_id: self.next()?,
            reported_folders: self.list(Self::optional)?, transfer_started: self.boolean()?,
            transfer_without_uid_map: self.boolean()?, moved_uid_validity: self.optional()?, moved_uids: self.map()?,
        })
    }

    pub(super) fn command(&mut self, name: &str) -> Option<Command> {
        let folder_id = self.number()?;
        Some(match name {
            "append" => Append { folder_id, uid: self.next()? },
            "replace" => Replace {
                folder_id, upload_message_id: self.number()?, delete_message_id: self.number()?,
                upload_local_uid: self.next()?, upload_message_identity: self.next()?, delete_message_identity: self.next()?,
            },
            "mark_all_as_read" => MarkAllAsRead { folder_id, local_only: self.boolean()?, mutation: self.mutation()? },
            "set_flag" => SetFlag {
                folder_id, new_state: self.boolean()?,
                flag: match self.next()? {
                    None => None,
                    Some(raw) => Some(Flag::from_name(&String::from_utf16(&raw).ok()?)?),
                },
                uids: self.list(Self::next)?, mutation: self.mutation()?,
            },
            "delete" => Delete { folder_id, uids: self.list(Self::next)?, mutation: self.mutation()? },
            "expunge" => Expunge { folder_id, mutation: self.mutation()? },
            "move_or_copy" => MoveOrCopy {
                src_folder_id: folder_id, dest_folder_id: self.number()?, is_copy: self.boolean()?,
                uids: self.list(Self::next)?, new_uid_map: self.map()?, mutation: self.mutation()?,
            },
            "move_and_mark_as_read" => MoveAndMarkAsRead {
                src_folder_id: folder_id, dest_folder_id: self.number()?, new_uid_map: self.map()?, mutation: self.mutation()?,
            },
            "empty_spam" => EmptySpam { folder_id, folder_server_id: self.next()?, mailbox_scope: self.scope()? },
            "empty_trash" => EmptyTrash { folder_id, folder_server_id: self.next()?, mailbox_scope: self.scope()? },
            _ => return None,
        })
    }
}

#[derive(Default)]
struct Writer(Slots);

impl Writer {
    fn add(&mut self, value: impl ToString) { self.0.push(Some(text(value))); }
    fn list<T>(&mut self, rows: Option<Vec<T>>, f: impl Fn(&mut Self, T)) {
        self.0.push(rows.as_ref().map(|v| text(v.len())));
        if let Some(rows) = rows {
            for row in rows { f(self, row); }
        }
    }
    fn map(&mut self, map: Option<UidMap>) {
        self.list(map, |w, (key, value)| w.0.extend([Some(key), value]));
    }
    fn scope(&mut self, scope: Option<Scope>) {
        match scope {
            None => self.0.push(None),
            Some(Scope::Held(raw)) => { self.add(0); self.add(raw.as_json()); }
            Some(Scope::Known(s)) => {
                self.add(1);
                self.0.extend([Some(s.protocol), Some(s.host), Some(text(s.port)), Some(s.security),
                    Some(s.authentication), Some(s.username), s.certificate_alias, Some(text(s.auto_detect_namespace)),
                    s.path_prefix, Some(s.folder_delimiter)]);
            }
        }
    }
    fn mutation(&mut self, m: FolderMutation) {
        self.scope(m.mailbox_scope);
        self.0.extend([m.source_server_id, m.destination_server_id, m.uid_validity.map(text),
            Some(text(m.needs_review)), m.review_id]);
        self.list(m.reported_folders, |w, id| w.0.push(id.map(text)));
        self.add(m.transfer_started);
        self.add(m.transfer_without_uid_map);
        self.0.push(m.moved_uid_validity.map(text));
        self.map(m.moved_uids);
    }
}

pub(super) fn pack(command: Command) -> Slots {
    let mut w = Writer::default();
    match command {
        Append { folder_id, uid } => { w.add(folder_id); w.0.push(uid); }
        Replace { folder_id, upload_message_id, delete_message_id, upload_local_uid,
            upload_message_identity, delete_message_identity } => {
            w.add(folder_id); w.add(upload_message_id); w.add(delete_message_id);
            w.0.extend([upload_local_uid, upload_message_identity, delete_message_identity]);
        }
        MarkAllAsRead { folder_id, local_only, mutation } => {
            w.add(folder_id); w.add(local_only); w.mutation(mutation);
        }
        SetFlag { folder_id, new_state, flag, uids, mutation } => {
            w.add(folder_id); w.add(new_state); w.0.push(flag.map(|f| text(f.name())));
            w.list(uids, |w, id| w.0.push(id)); w.mutation(mutation);
        }
        Delete { folder_id, uids, mutation } => {
            w.add(folder_id); w.list(uids, |w, id| w.0.push(id)); w.mutation(mutation);
        }
        Expunge { folder_id, mutation } => { w.add(folder_id); w.mutation(mutation); }
        MoveOrCopy { src_folder_id, dest_folder_id, is_copy, uids, new_uid_map, mutation } => {
            w.add(src_folder_id); w.add(dest_folder_id); w.add(is_copy);
            w.list(uids, |w, id| w.0.push(id)); w.map(new_uid_map); w.mutation(mutation);
        }
        MoveAndMarkAsRead { src_folder_id, dest_folder_id, new_uid_map, mutation } => {
            w.add(src_folder_id); w.add(dest_folder_id); w.map(new_uid_map); w.mutation(mutation);
        }
        EmptySpam { folder_id, folder_server_id, mailbox_scope }
        | EmptyTrash { folder_id, folder_server_id, mailbox_scope } => {
            w.add(folder_id); w.0.push(folder_server_id); w.scope(mailbox_scope);
        }
    }
    w.0
}

#[cfg(test)]
mod tests {
    use super::*;
    use mail_backend::pending_commands::{decode, encode, Record};

    #[test]
    fn all_legacy_rows_keep_their_identity_and_review_state() {
        for name in ["append", "replace", "mark_all_as_read", "set_flag", "delete", "expunge",
                "move_or_copy", "move_and_mark_as_read", "empty_spam", "empty_trash"] {
            let raw = r#"{"databaseId":4,"folderId":-8,"srcFolderId":5,"destFolderId":9,"newState":true,
                "localOnly":true,"needsReview":true,"reviewId":"id","reportedFolders":[2,null,-9],
                "mailboxScope":{"version":55,"future":[1, 2]},"uidValidity":17,"movedUidValidity":19,
                "movedUids":{},"transferStarted":true,"transferWithoutUidMap":true,"destinationServerId":"Z",
                "sourceServerId":"A","uploadMessageId":8,"deleteMessageId":92,"folderServerId":"B",
                "flag":"SEEN","uid":"x","uids":[null,"q","\ud800"],"newUidMap":{"u":"v","w":null}}"#;
            let original = decode(81, name, raw).unwrap();
            let mut input = Reader(pack(original.command.clone()).into_iter());
            let command = input.command(name).unwrap();
            assert_eq!(input.0.len(), 0);
            assert!(command == original.command);
            assert_eq!(encode(&Record { database_id: 81, command }).data, encode(&original).data);
        }
    }

    #[test]
    fn reject_a_held_marker_wrapping_known_evidence() {
        let raw = r#"{"version":1,"protocol":"imap","host":"h","port":993,"security":"s",
            "authentication":"a","username":"u","autoDetectNamespace":true,"folderDelimiter":"/"}"#;
        assert!(Scope::restore_held(raw).is_none());
        assert!(Scope::restore_held("{} , {}").is_none());
        assert_eq!(Scope::restore_held("{  }").unwrap().to_json(), "{  }");
    }
}
