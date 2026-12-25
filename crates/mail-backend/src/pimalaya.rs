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
        local: Option<std::path::PathBuf>,
    }

    impl Account {
        pub fn maildir(root: &Path) -> Result<Self, &'static str> {
            let root = root.canonicalize().map_err(|_| "Cannot open Maildir")?;
            let client = EmailClientStd::new().with_maildir(MaildirClient::new(root.as_path()));
            let mut account = Self::new(client, Some(root.clone()))?;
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
            Self::new(EmailClientStd::new().with_imap(imap), None)?.start()
        }

        fn new(mut client: EmailClientStd, local: Option<std::path::PathBuf>) -> Result<Self, &'static str> {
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
            if self.local.is_none() {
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
            // io-maildir ignores flag changes in new/. Claim the delivery
            // without replacing another file before asking it to store flags.
            if let Some(root) = &self.local {
                let dir = root.join(&folder.id);
                let new = dir.join("new").join(&row.id);
                if new.is_file() {
                    let cur = dir.join("cur").join(format!("{}:2,", row.id));
                    std::fs::hard_link(&new, &cur).map_err(|_| "Could not claim new message")?;
                    std::fs::remove_file(new).map_err(|_| "Could not finish moving message")?;
                }
            }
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
