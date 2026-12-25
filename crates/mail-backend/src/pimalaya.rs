//! Pimalaya owns the IMAP command and response state. The caller owns
//! authentication, TLS and deadlines. Use a dedicated stream, since a read can
//! contain unsolicited data beyond the tagged completion.
use alloc::{
    string::{String, ToString},
    vec::Vec,
};
use io_email::mailbox::imap::list::ImapMailboxList;
use io_imap::{
    codec::fragmentizer::Fragmentizer,
    coroutine::{ImapCoroutine, ImapCoroutineState, ImapYield},
};

/// The shared io-email model is sufficient for sign-in. A folder sync also
/// requires the delimiter and flags which the portable mailbox type drops.
pub fn discover(
    detailed: bool,
    read: impl FnMut(&mut [u8]) -> Option<usize>,
    write: impl FnMut(&[u8]) -> Option<()>,
) -> Option<Vec<String>> {
    use io_imap::{rfc3501::list::ImapMailboxList as DetailedList, types::mailbox::Mailbox};
    if !detailed {
        drive(ImapMailboxList::new(false), read, write)?;
        return Some(Vec::new());
    }
    let list = DetailedList::new("".try_into().ok()?, "*".try_into().ok()?);
    let rows = drive(list, read, write)?;
    let mut result = Vec::with_capacity(rows.len() * 3);
    for (name, delimiter, attributes) in rows {
        let name = match name {
            Mailbox::Inbox => String::from("INBOX"),
            Mailbox::Other(value) => core::str::from_utf8(value.inner().as_ref())
                .ok()?
                .to_string(),
        };
        if name.is_empty() || name.chars().any(char::is_control) {
            return None;
        }
        result.push(name);
        result.push(delimiter.map(|d| d.inner().to_string()).unwrap_or_default());
        result.push(
            attributes
                .iter()
                .map(ToString::to_string)
                .collect::<Vec<_>>()
                .join(" "),
        );
    }
    Some(result)
}

fn drive<T, E>(
    mut list: impl ImapCoroutine<Yield = ImapYield, Return = Result<T, E>>,
    mut read: impl FnMut(&mut [u8]) -> Option<usize>,
    mut write: impl FnMut(&[u8]) -> Option<()>,
) -> Option<T> {
    let mut parser = Fragmentizer::new(256 * 1024);
    let mut block = [0u8; 8192];
    let mut pending: Option<usize> = None;
    let mut remaining = 4 * 1024 * 1024usize;
    loop {
        match list.resume(&mut parser, pending.take().map(|n| &block[..n])) {
            ImapCoroutineState::Complete(result) => return result.ok(),
            ImapCoroutineState::Yielded(ImapYield::WantsWrite(bytes)) => write(&bytes)?,
            ImapCoroutineState::Yielded(ImapYield::WantsRead) => {
                let n = read(&mut block)?;
                if n == 0 {
                    return None;
                }
                remaining = remaining.checked_sub(n)?;
                if n > block.len() {
                    return None;
                }
                pending = Some(n);
            }
        }
    }
}

#[cfg(feature = "live-mail")]
pub mod live {
    use crate::mail_file::{Letter, MAX_BYTES};
    use alloc::{string::String, vec::Vec};
    use io_email::{
        client::EmailClientStd, envelope::types::Envelope,
        flag::types::{Flag, FlagOp, IanaFlag}, imap::client::ImapClientStd,
        mailbox::types::Mailbox, maildir::client::MaildirClient,
    };
    use std::{
        io::{Read, Write},
        path::Path,
    };

    const PAGE: u32 = 50;
    pub struct Account {
        client: EmailClientStd,
        pub folders: Vec<Mailbox>,
        pub folder: usize,
        pub rows: Vec<Envelope>,
        page: u32,
        local: bool,
    }

    impl Account {
        pub fn maildir(root: &Path) -> Result<Self, &'static str> {
            let root = root.canonicalize().map_err(|_| "Cannot open Maildir")?;
            let client = EmailClientStd::new().with_maildir(MaildirClient::new(root.as_path()));
            let mut account = Self::new(client, true)?;
            // io-email lists filesystem paths but accepts *relative* mailbox names.
            account.folders.retain_mut(|folder| {
                let Ok(path) = Path::new(&folder.id).strip_prefix(&root) else {
                    return false;
                };
                let Some(name) = path.to_str() else {
                    return false;
                };
                folder.id = name.replace(std::path::MAIN_SEPARATOR, "/");
                folder.name = if folder.id.is_empty() {
                    String::from("Inbox")
                } else {
                    folder.id.clone()
                };
                true
            });
            if root.join("cur").is_dir()
                && root.join("new").is_dir()
                && !account.folders.iter().any(|f| f.id.is_empty())
            {
                account.folders.insert(
                    0,
                    Mailbox {
                        id: String::new(),
                        name: String::from("Inbox"),
                        total: None,
                        unread: None,
                    },
                );
            }
            account.start()
        }

        /// Only called with a platform-verified TLS stream. No passwords are
        /// kept in the account or written to the offline store.
        pub fn imaps<S: Read + Write + Send + 'static>(
            tls: S,
            user: &str,
            secret: &str,
            oauth: bool,
        ) -> Result<Self, &'static str> {
            let mut imap = ImapClientStd::new(tls);
            imap.inner.greeting().map_err(|_| "IMAP greeting failed")?;
            imap.capabilities = if oauth {
                imap.inner.auth_xoauth2(user, secret, Default::default())
            } else {
                imap.inner.login(user, secret, Default::default())
            }.map_err(|_| "IMAP sign-in failed")?;
            Self::new(EmailClientStd::new().with_imap(imap), false)?.start()
        }

        fn new(mut client: EmailClientStd, local: bool) -> Result<Self, &'static str> {
            let folders = client
                .list_mailboxes(false)
                .map_err(|_| "Cannot list folders")?;
            Ok(Self {
                client,
                folders,
                folder: 0,
                rows: Vec::new(),
                page: 1,
                local,
            })
        }

        fn start(mut self) -> Result<Self, &'static str> {
            let inbox = self
                .folders
                .iter()
                .position(|f| f.name.eq_ignore_ascii_case("inbox"))
                .unwrap_or(0);
            self.load(inbox, 1)?;
            Ok(self)
        }

        fn load(&mut self, folder: usize, page: u32) -> Result<(), &'static str> {
            let target = self.folders.get(folder).ok_or("Folder unavailable")?;
            // Listing selects its target mailbox. If it fails after SELECT, the
            // old page remains visible and must explicitly reselect its folder.
            if let Some(imap) = &mut self.client.imap {
                imap.auto_select = true;
            }
            let mut rows = self
                .client
                .list_envelopes(&target.id, Some(page), Some(PAGE), false)
                .map_err(|_| "Cannot load messages")?;
            if page > 1 && rows.is_empty() {
                return Err("No older messages");
            }
            if !self.local {
                rows.sort_by_key(|row| core::cmp::Reverse(row.id.parse::<u32>().unwrap_or(0)));
            }
            // The session belongs to this account. UID FETCH and STORE can
            // now reuse the selection until the next folder/page request.
            if let Some(imap) = &mut self.client.imap {
                imap.auto_select = false;
            }
            self.rows = rows;
            self.page = page;
            self.folder = folder;
            Ok(())
        }

        pub fn select(&mut self, folder: usize) -> Result<(), &'static str> {
            self.load(folder, 1)
        }
        pub fn refresh(&mut self) -> Result<(), &'static str> {
            self.load(self.folder, self.page)
        }
        pub fn newer(&self) -> bool {
            self.page > 1
        }
        pub fn older(&self) -> bool {
            self.rows.len() == PAGE as usize
                && self.folders[self.folder]
                    .total
                    .is_none_or(|total| total > u64::from(self.page) * u64::from(PAGE))
        }
        pub fn turn(&mut self, older: bool) -> Result<(), &'static str> {
            let page = if older {
                self.page.saturating_add(1)
            } else {
                self.page.saturating_sub(1).max(1)
            };
            self.load(self.folder, page)
        }
        pub fn set_seen(&mut self, index: usize, seen: bool) -> Result<(), &'static str> {
            self.set_flag(index, IanaFlag::Seen, seen)
        }

        pub fn set_starred(&mut self, index: usize, starred: bool) -> Result<(), &'static str> {
            self.set_flag(index, IanaFlag::Flagged, starred)
        }

        fn set_flag(&mut self, index: usize, kind: IanaFlag, enabled: bool) -> Result<(), &'static str> {
            let row = self.rows.get_mut(index).ok_or("Message unavailable")?;
            if row.id.is_empty() {
                return Err("Missing message ID");
            }
            let flag = Flag::from_iana(kind);
            if row.flags.contains(&flag) == enabled {
                return Ok(());
            }
            let folder = &mut self.folders[self.folder];
            let op = if enabled { FlagOp::Add } else { FlagOp::Remove };
            self.client
                .store_flags(&folder.id, &[row.id.as_str()], core::slice::from_ref(&flag), op)
                .map_err(|_| "Could not update message flags. Refresh to check.")?;
            if enabled {
                row.flags.insert(flag);
            } else {
                row.flags.remove(&flag);
            }
            if kind == IanaFlag::Seen {
                folder.unread = folder.unread.map(|count| {
                    if enabled { count.saturating_sub(1) } else { count.saturating_add(1) }
                });
            }
            Ok(())
        }

        pub fn read(&mut self, index: usize) -> Result<Letter, &'static str> {
            let row = self.rows.get(index).ok_or("Message unavailable")?;
            if row.size > MAX_BYTES as u64 {
                return Err("Message exceeds 8 MiB");
            }
            let bytes = self
                .client
                .get_message(&self.folders[self.folder].id, &row.id)
                .map_err(|_| "Cannot read message")?;
            let letter = crate::mail_file::read(&bytes).ok_or("Cannot display message")?;
            if row
                .message_id
                .as_ref()
                .is_some_and(|expected| expected != &letter.message_id)
            {
                return Err("Message changed. Refresh the mailbox.");
            }
            Ok(letter)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::cell::RefCell;

    fn listing(status: &str) -> Option<Vec<String>> {
        let response = RefCell::new(Vec::new());
        discover(
            true,
            |out| {
                let mut response = response.borrow_mut();
                let count = response.len().min(3);
                out[..count].copy_from_slice(&response[..count]);
                response.drain(..count);
                Some(count)
            },
            |request| {
                let tag = core::str::from_utf8(request)
                    .ok()?
                    .split_ascii_whitespace()
                    .next()?;
                *response.borrow_mut() = alloc::format!(
                "* LIST (\\Noselect) \"/\" Parent\r\n* LIST () NIL INBOX\r\n{tag} {status} done\r\n"
            )
                .into_bytes();
                Some(())
            },
        )
    }

    #[test]
    fn fragmented_list_preserves_hierarchy_and_rejects_partial_failure() {
        assert_eq!(
            listing("OK").unwrap(),
            ["Parent", "/", "\\Noselect", "INBOX", "", ""]
        );
        assert!(listing("NO").is_none());
        assert!(discover(false, |_| Some(0), |_| Some(())).is_none());
    }
}
