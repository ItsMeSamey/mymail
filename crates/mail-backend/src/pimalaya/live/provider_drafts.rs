//! Work only on the admitted IMAP connection. Never issue CLOSE or EXPUNGE
//! without a UID, even on a mailbox containing other deleted messages.
use super::Account;
use io_imap::{
    client::ImapClientStd,
    codec::{fragmentizer::Fragmentizer, CommandCodec},
    coroutine::{ImapCoroutine, ImapCoroutineState, ImapYield},
    rfc3501::status::ImapMailboxStatusError,
    send::SendImapCommand,
    types::{
        command::{Command, CommandBody},
        core::TagGenerator,
        extensions::binary::LiteralOrLiteral8,
        flag::{Flag, StoreType},
        response::{Capability, StatusKind},
        search::SearchKey,
    },
};
use std::num::NonZeroU32;

const FAILED: &str = "Provider draft pending";

pub struct Folder<'a> {
    client: &'a mut ImapClientStd,
    pub name: &'a str,
    pub epoch: u32,
    pub next: u32,
}

impl Account {
    pub fn with_drafts(
        &mut self,
        work: impl FnOnce(&mut Folder<'_>) -> Result<(), &'static str>,
    ) -> Result<(), &'static str> {
        self.require_selection()?;
        let name = self.draft_mailbox.as_deref().ok_or(FAILED)?;
        let client = &mut self.client.imap.as_mut().ok_or(FAILED)?.inner;
        if !client
            .capability()
            .map_err(|_| FAILED)?
            .contains(&Capability::UidPlus)
        {
            return Err(FAILED);
        }
        let mailbox = name.to_owned().try_into().map_err(|_| FAILED)?;
        let original = self.folders[self.folder]
            .id
            .clone()
            .try_into()
            .map_err(|_| FAILED)?;
        self.imap_selection_valid = false;
        self.history_offline = true;
        let result = (|| {
            let selected = client.select(mailbox).map_err(|_| FAILED)?;
            work(&mut Folder {
                client,
                name,
                epoch: selected.uid_validity.ok_or(FAILED)?.get(),
                next: selected.uid_next.ok_or(FAILED)?.get(),
            })
        })();
        let selected = client.select(original).map_err(|_| FAILED)?;
        if selected.uid_validity.ok_or(FAILED)?.get() != self.uid_validity.ok_or(FAILED)? {
            return Err(FAILED);
        }
        self.imap_selection_valid = true;
        self.history_offline = false;
        result
    }
}

impl Folder<'_> {
    pub fn find(&mut self, id: &str) -> Result<Option<u32>, &'static str> {
        let header = SearchKey::Header(
            "Message-ID".try_into().map_err(|_| FAILED)?,
            format!("<{id}@draft.bettermail.invalid>")
                .try_into()
                .map_err(|_| FAILED)?,
        );
        match self
            .client
            .search(header.into(), true)
            .map_err(|_| FAILED)?
            .as_slice()
        {
            [] => Ok(None),
            [uid] => Ok(Some(uid.get())),
            _ => Err(FAILED),
        }
    }

    // A header search can match another client's copy. Only a byte-for-byte
    // match may recover an APPEND for which the tagged reply was lost.
    pub fn original(&mut self, uid: u32) -> Result<Vec<u8>, &'static str> {
        use io_imap::types::fetch::{
            MacroOrMessageDataItemNames as Names, MessageDataItem as Item,
            MessageDataItemName as Name,
        };
        let uid = NonZeroU32::new(uid).ok_or(FAILED)?;
        let names = Names::MessageDataItemNames(vec![
            Name::Uid,
            Name::BodyExt {
                section: None,
                partial: None,
                peek: true,
            },
        ]);
        let records = self
            .client
            .fetch(uid.into(), names, true)
            .map_err(|_| FAILED)?;
        if records.len() != 1 {
            return Err(FAILED);
        }
        let mut raw = None;
        let mut found = false;
        for item in records.into_values().next().ok_or(FAILED)?.into_inner() {
            match item {
                Item::Uid(id) if !found && id == uid => found = true,
                Item::BodyExt {
                    data,
                    section: None,
                    origin: None,
                } if raw.is_none() => raw = Some(data.0.ok_or(FAILED)?.as_ref().to_vec()),
                Item::Uid(_) | Item::BodyExt { .. } => return Err(FAILED),
                _ => (),
            }
        }
        if !found {
            return Err(FAILED);
        }
        raw.ok_or(FAILED)
    }

    pub fn append(&mut self, raw: Vec<u8>) -> Result<u32, &'static str> {
        let message = LiteralOrLiteral8::Literal(raw.try_into().map_err(|_| FAILED)?);
        let mailbox = self.name.to_owned().try_into().map_err(|_| FAILED)?;
        let (_, receipt) = self
            .client
            .append(mailbox, vec![Flag::Draft, Flag::Seen], None, message)
            .map_err(|_| FAILED)?;
        let (epoch, uid) = receipt.ok_or(FAILED)?;
        if epoch != self.epoch || uid < self.next {
            return Err(FAILED);
        }
        Ok(uid)
    }

    pub fn remove(&mut self, uid: u32) -> Result<(), &'static str> {
        let uid = NonZeroU32::new(uid).ok_or(FAILED)?;
        self.client
            .store(uid.into(), StoreType::Add, vec![Flag::Deleted], true)
            .map_err(|_| FAILED)?;
        let command = Command {
            tag: TagGenerator::new().generate(),
            body: CommandBody::ExpungeUid {
                sequence_set: uid.into(),
            },
        };
        self.client
            .run(Expunge(SendImapCommand::new(CommandCodec::new(), command)))
            .map_err(|_| FAILED)?
            .then_some(())
            .ok_or(FAILED)
    }
}

struct Expunge(SendImapCommand<CommandCodec>);
impl ImapCoroutine for Expunge {
    type Yield = ImapYield;
    type Return = Result<bool, ImapMailboxStatusError>;
    fn resume(
        &mut self,
        frag: &mut Fragmentizer,
        arg: Option<&[u8]>,
    ) -> ImapCoroutineState<Self::Yield, Self::Return> {
        use ImapCoroutineState::{Complete, Yielded};
        match ImapCoroutine::resume(&mut self.0, frag, arg) {
            Yielded(y) => Yielded(y),
            Complete(Err(e)) => Complete(Err(e.into())),
            Complete(Ok(out)) => Complete(Ok(out.bye.is_none()
                && out
                    .tagged
                    .is_some_and(|t| t.tag == out.message.tag && t.body.kind == StatusKind::Ok))),
        }
    }
}
