pub mod live {
    pub mod provider_drafts;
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
        sync::Arc,
    };

    const PAGE: u32 = 50;
    const CACHE_BUDGET: usize = 4 * 1024 * 1024;

    const PEEK: u32 = 16 * 1024;
    pub const LONG_PEEK: u32 = 64 * 1024;
    struct Preview {
        text: String,
        thread: Option<String>,
        complete: Option<Vec<u8>>,
        incomplete: bool,
    }

    fn snippet(raw: &[u8], size: u64, expected: Option<&str>) -> Option<Preview> {
        if raw.len() > MAX_BYTES || raw.len() as u64 > size ||
            (raw.len() > LONG_PEEK as usize && raw.len() as u64 != size) { return None; }
        let msg = mail_parser::MessageParser::default().parse(raw)?;
        if expected.is_some_and(|id| msg.message_id() != Some(id)) { return None; }
        let thread = msg.references().as_text_list().or_else(|| msg.in_reply_to().as_text_list())
            .and_then(|list| list.first()).map(|id| id.to_string());
        let subject = msg.subject().unwrap_or_default().trim();
        let mut text = String::new();
        let mut incomplete = false;
        for part in msg.text_bodies().chain(msg.html_bodies()) {
            if part.is_encoding_problem { continue; }
            let (line, quoted) = match &part.body {
                mail_parser::PartType::Html(html) => (mailcraft_html::preview(html, 180), false),
                mail_parser::PartType::Text(body) => {
                    let quoted = body.trim_start().starts_with('>') &&
                        body.lines().all(|line| line.trim().is_empty() || line.trim_start().starts_with('>'));
                    (mailcraft_html::text_preview(body, 180), quoted)
                }
                _ => continue,
            };
            if line.is_empty() || line == subject { continue; }
            // A short prefix can stop halfway through the first visible line.
            // A completed MIME part before an attachment needs no further I/O.
            incomplete = raw.len() as u64 != size && !line.ends_with('…') &&
                (quoted || part.offset_end as usize == raw.len());
            text = line;
            if !quoted { break; }
        }
        if text.is_empty() {
            if let Some(event) = crate::calendar::summary(&msg) {
                text = mailcraft_html::text_preview(&event, 180);
            }
        }
        Some(Preview { text, thread, complete: None, incomplete })
    }

    // A MIME boundary, HTML preheader or large inline part can put the first
    // displayable words beyond the prefix. Only retry with an exact original.
    fn message_preview(raw: &[u8], size: u64, expected: Option<&str>) -> Option<Preview> {
        let prefix = &raw[..raw.len().min(LONG_PEEK as usize)];
        let short = snippet(prefix, size, expected);
        if raw.len() != prefix.len() && raw.len() as u64 == size &&
            short.as_ref().is_none_or(|p| p.text.is_empty() || p.incomplete) {
            return snippet(raw, size, expected);
        }
        short
    }

    // Only the list snippet can come from a prefix. Never return a partial
    // message, original or attachment to the reader.
    pub fn prefix_preview(raw: &[u8], size: u64, expected: Option<&str>) -> Option<String> {
        if raw.len() != LONG_PEEK as usize { return None; }
        snippet(raw, size, expected)
            .filter(|p| !p.text.is_empty() && (!p.incomplete || size > MAX_BYTES as u64))
            .map(|p| p.text)
    }

    pub fn cached_preview(raw: &[u8], size: u64, expected: Option<&str>) -> Option<String> {
        if raw.len() as u64 != size || raw.len() > MAX_BYTES { return None; }
        snippet(raw, size, expected).map(|p| p.text).filter(|s| !s.is_empty())
    }

    // Scan each directory once. Read only the visible page, without claiming
    // deliveries or retaining raw bytes that could change before the user opens them.
    fn local_previews(folder: &Path, rows: &[Envelope]) -> std::collections::BTreeMap<String, Preview> {
        use std::fs;
        let mut previews = std::collections::BTreeMap::new();
        if rows.is_empty() { return previews; }
        let wanted: std::collections::HashMap<_, _> = rows.iter().take(PAGE as usize)
            .map(|row| (row.id.as_str(), row)).collect();
        let mut found = std::collections::HashSet::new();
        let mut raw = Vec::new();
        let mut remaining = MAX_BYTES;
        for part in ["new", "cur"] {
            let dir = folder.join(part);
            if dir.canonicalize().as_ref().ok() != Some(&dir) { continue; }
            let Ok(entries) = fs::read_dir(dir) else { continue };
            for entry in entries.flatten() {
                let name = entry.file_name();
                let Some(name) = name.to_str() else { continue };
                let id = name.rsplit_once(":2,").map_or(name, |pair| pair.0);
                let Some(&row) = wanted.get(id) else { continue };
                if !found.insert(row.id.as_str()) {
                    previews.remove(id);
                    continue;
                }
                if !entry.file_type().is_ok_and(|kind| kind.is_file()) { continue; }
                let Ok(mut file) = fs::File::open(entry.path()) else { continue };
                let Ok(meta) = file.metadata() else { continue };
                if !meta.is_file() || meta.len() != row.size { continue; }
                #[cfg(unix)] {
                    use std::os::unix::fs::{DirEntryExt, MetadataExt};
                    if meta.ino() != entry.ino() { continue; }
                }
                raw.resize(row.size.min(u64::from(LONG_PEEK)) as usize, 0);
                if file.read_exact(&mut raw).is_err() { continue; }
                let mut preview = snippet(&raw, row.size, row.message_id.as_deref());
                if row.size > raw.len() as u64 && row.size <= remaining as u64 &&
                    preview.as_ref().is_none_or(|p| p.text.is_empty() || p.incomplete) {
                    let first = raw.len();
                    remaining -= row.size as usize;
                    raw.resize(row.size as usize, 0);
                    if file.read_exact(&mut raw[first..]).is_err() { continue; }
                    preview = snippet(&raw, row.size, row.message_id.as_deref());
                }
                if let Some(preview) = preview { previews.insert(row.id.clone(), preview); }
            }
        }
        previews
    }

    struct Cached {
        folder: usize,
        uid: String,
        uid_validity: Option<u32>,
        size: u64,
        identified: bool,
        cost: usize,
        letter: Letter,
        raw: Arc<Vec<u8>>,
    }

    // Charge the wire payload for files, links and images, plus the decoded
    // text and tree. Tiny HTML tags can expand into large nested tables.
    fn tree_cost(blocks: &[mailcraft_html::Block]) -> usize {
        use core::mem::size_of_val;
        let mut cost = size_of_val(blocks);
        for block in blocks {
            cost += size_of_val(block.spans.as_slice());
            cost += block.spans.iter().map(|s| s.text.capacity()).sum::<usize>();
            // CID data shares an attachment Arc already charged below.
            // Data-URI buffers are additional retained compressed bytes.
            if let mailcraft_html::BlockKind::Image { src, data: Some(picture), .. } = &block.kind {
                if src.starts_with("data:") { cost += picture.0.capacity(); }
            }
            if let mailcraft_html::BlockKind::Table(table) = &block.kind {
                cost += size_of_val(table.rows.as_slice());
                for row in &table.rows {
                    cost += size_of_val(row.cells.as_slice());
                    cost += row.cells.iter().map(|c| tree_cost(&c.blocks)).sum::<usize>();
                }
            }
        }
        cost
    }

    // Android app storage can deny hard links. A fallback must never replace
    // an existing delivery or remove the source after a partial copy.
    fn link_local(source: &Path, target: &Path) -> std::io::Result<()> {
        use std::{fs, io::ErrorKind};
        match fs::hard_link(source, target) {
            Err(e) if matches!(e.kind(), ErrorKind::PermissionDenied | ErrorKind::Unsupported | ErrorKind::CrossesDevices) =>
                copy_exclusive(source, target),
            result => result,
        }
    }

    fn copy_exclusive(source: &Path, target: &Path) -> std::io::Result<()> {
        use std::{fs, io};
        if !source.symlink_metadata()?.is_file() { return Err(io::ErrorKind::InvalidInput.into()); }
        let mut input = fs::File::open(source)?;
        let size = input.metadata()?.len();
        let mut options = fs::OpenOptions::new();
        #[cfg(unix)] {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut output = options.create_new(true).write(true).open(target)?;
        let result = io::copy(&mut input, &mut output).and_then(|written| {
            if written != size { return Err(io::ErrorKind::InvalidData.into()); }
            output.sync_all()
        });
        if result.is_err() { let _ = fs::remove_file(target); }
        result
    }

    fn transfer_local(from: &Path, to: &Path, keys: &[&str], copy: bool) -> std::io::Result<()> {
        use std::{fs, io::ErrorKind};
        let mut moves = std::collections::BTreeMap::new();
        for dir in ["new", "cur"] {
            for base in [to, from] {
                for entry in fs::read_dir(base.join(dir))? {
                    let entry = entry?;
                    let name = entry.file_name();
                    let Some(name) = name.to_str() else { continue };
                    let id = name.split_once(":2,").map_or(name, |pair| pair.0);
                    if !keys.contains(&id) { continue; }
                    if base == to || !entry.file_type()?.is_file() ||
                        moves.insert(id.to_owned(), (entry.path(), to.join(dir).join(name))).is_some() {
                        return Err(ErrorKind::AlreadyExists.into());
                    }
                }
            }
        }
        if moves.len() != keys.len() { return Err(ErrorKind::NotFound.into()); }
        for (source, target) in moves.into_values() {
            link_local(&source, &target)?;
            if !copy { fs::remove_file(source)?; }
        }
        Ok(())
    }

    #[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
    pub struct AccountCounts {
        pub unread: Option<u64>,
        pub starred: Option<u64>,
        pub observed_millis: Option<u64>,
    }

    // Reject missing/duplicate STATUS fields rather than substituting a
    // page-local count. The underlying client performs exactly one STATUS
    // request, and these are the server's scalar counts, never a UID list.
    fn status_count(items: &[io_imap::types::status::StatusDataItem], unread: bool) -> Option<u64> {
        use io_imap::types::status::StatusDataItem as Item;
        let mut values = items.iter().filter_map(|item| match (unread, item) {
            (true, Item::Unseen(n)) | (false, Item::Messages(n)) => Some(u64::from(*n)),
            _ => None,
        });
        let value = values.next()?;
        values.next().is_none().then_some(value)
    }

    // io-imap 0.1.0's convenience STATUS flattens every untagged
    // STATUS item and discards its mailbox. Use its public typed command
    // driver instead so an unsolicited different mailbox cannot supply
    // a plausible count for the requested mailbox.
    mod exact_status {
        use io_imap::{
            client::ImapClientStd,
            codec::{CommandCodec, fragmentizer::Fragmentizer},
            coroutine::{ImapCoroutine, ImapCoroutineState, ImapYield},
            rfc3501::status::ImapMailboxStatusError,
            send::SendImapCommand,
            types::{command::{Command, CommandBody}, core::TagGenerator, mailbox::Mailbox,
                response::{Data, StatusKind, Tagged}, status::{StatusDataItem, StatusDataItemName}},
        };

        fn same_mailbox(left: &Mailbox<'_>, right: &Mailbox<'_>) -> bool {
            match (left, right) {
                (Mailbox::Inbox, Mailbox::Inbox) => true,
                (Mailbox::Other(a), Mailbox::Other(b)) => {
                    let left: &[u8] = a.inner().as_ref();
                    let right: &[u8] = b.inner().as_ref();
                    left == right // only protocol INBOX is case insensitive
                }
                _ => false,
            }
        }

        fn mailbox(name: &str) -> Option<Mailbox<'static>> {
            // The dependency's modified UTF-7 wire encoder is private. Plain
            // printable ASCII without '&' needs no conversion; anything else
            // remains visibly unavailable instead of guessing a wire identity.
            if name.is_empty() || !name.bytes().all(|b| (0x20..=0x7e).contains(&b) && b != b'&') {
                return None;
            }
            name.to_owned().try_into().ok()
        }

        fn receipt(command: &Command<'static>, tagged: Option<&Tagged<'static>>, bye: bool,
                   data: &[Data<'static>]) -> Option<Vec<StatusDataItem>> {
            let tagged = tagged?;
            if bye || tagged.tag != command.tag || tagged.body.kind != StatusKind::Ok { return None; }
            let CommandBody::Status { mailbox: expected, .. } = &command.body else { return None; };
            let mut matched = data.iter().filter_map(|value| match value {
                Data::Status { mailbox, items } if same_mailbox(mailbox, expected) => Some(items),
                _ => None,
            });
            let items = matched.next()?;
            // One exact response only, even if identical duplicates arrive.
            // A requested STATUS has one or two scalar items; cap extras.
            if matched.next().is_some() || items.is_empty() || items.len() > 8 { return None; }
            Some(items.to_vec())
        }

        struct ExactStatus(SendImapCommand<CommandCodec>);
        impl ImapCoroutine for ExactStatus {
            type Yield = ImapYield;
            type Return = Result<Option<Vec<StatusDataItem>>, ImapMailboxStatusError>;
            fn resume(&mut self, fragmentizer: &mut Fragmentizer, arg: Option<&[u8]>) -> ImapCoroutineState<Self::Yield,Self::Return> {
                match ImapCoroutine::resume(&mut self.0, fragmentizer, arg) {
                    ImapCoroutineState::Yielded(y) => ImapCoroutineState::Yielded(y),
                    ImapCoroutineState::Complete(Err(e)) => ImapCoroutineState::Complete(Err(e.into())),
                    ImapCoroutineState::Complete(Ok(out)) => ImapCoroutineState::Complete(Ok(receipt(
                        &out.message,out.tagged.as_ref(),out.bye.is_some(),&out.data))),
                }
            }
        }

        pub(super) fn query(client: &mut ImapClientStd, name: &str, item_names: Vec<StatusDataItemName>) -> Option<Vec<StatusDataItem>> {
            let command = Command {
                tag: TagGenerator::new().generate(),
                body: CommandBody::Status { mailbox: mailbox(name)?, item_names: item_names.into() },
            };
            client.run(ExactStatus(SendImapCommand::new(CommandCodec::new(),command))).ok().flatten()
        }

        #[cfg(test)]
        #[test]
        fn exact_status_matches_raw_mailbox_and_tag_not_unsolicited_items() {
            use io_imap::types::{response::StatusBody, status::StatusDataItem as Item};
            let command = Command { tag: "A1".try_into().unwrap(), body: CommandBody::Status {
                mailbox: mailbox("INBOX").unwrap(), item_names: vec![StatusDataItemName::Messages,StatusDataItemName::Unseen].into(),
            }};
            let ok=Tagged {tag:"A1".try_into().unwrap(),body:StatusBody{kind:StatusKind::Ok,code:None,text:"done".try_into().unwrap()}};
            let wrong_tag=Tagged {tag:"A2".try_into().unwrap(),body:ok.body.clone()};
            let no=Tagged {tag:ok.tag.clone(),body:StatusBody{kind:StatusKind::No,code:None,text:"no".try_into().unwrap()}};
            let wrong=Data::Status {mailbox:mailbox("Other").unwrap(),items:vec![Item::Messages(999),Item::Unseen(999)].into()};
            let exact=Data::Status {mailbox:mailbox("inBox").unwrap(),items:vec![Item::Messages(12),Item::Unseen(0)].into()};
            assert!(receipt(&command,Some(&ok),false,&[wrong.clone()]).is_none());
            assert_eq!(receipt(&command,Some(&ok),false,&[wrong,exact.clone()]),Some(vec![Item::Messages(12),Item::Unseen(0)]));
            assert!(receipt(&command,Some(&ok),false,&[exact.clone(),exact.clone()]).is_none());
            assert!(receipt(&command,Some(&wrong_tag),false,&[exact.clone()]).is_none());
            assert!(receipt(&command,Some(&no),false,&[exact.clone()]).is_none());
            assert!(receipt(&command,Some(&ok),true,&[exact.clone()]).is_none());
            assert!(receipt(&command,None,false,&[exact]).is_none());
            let starred=Command {tag:ok.tag.clone(),body:CommandBody::Status{
                mailbox:mailbox("[Gmail]/Starred").unwrap(),item_names:vec![StatusDataItemName::Messages].into()}};
            let case_wrong=Data::Status {mailbox:mailbox("[Gmail]/starred").unwrap(),items:vec![Item::Messages(10)].into()};
            let zero=Data::Status {mailbox:mailbox("[Gmail]/Starred").unwrap(),items:vec![Item::Messages(0)].into()};
            assert!(receipt(&starred,Some(&ok),false,&[case_wrong.clone()]).is_none());
            assert_eq!(receipt(&starred,Some(&ok),false,&[case_wrong,zero]),Some(vec![Item::Messages(0)]));
            assert!(mailbox("Favorités").is_none());
            assert!(mailbox("A&B").is_none());
            assert!(mailbox("A\nB").is_none());
        }
    }

    fn declared_starred(attrs: &[io_imap::types::flag::FlagNameAttribute<'static>]) -> bool {
        attrs.iter().any(|flag| flag.to_string().eq_ignore_ascii_case("\\Flagged"))
    }

    #[cfg(test)]
    #[test]
    fn account_scalar_counts_do_not_guess_or_accept_duplicates() {
        use io_imap::types::{core::Atom, flag::FlagNameAttribute, status::StatusDataItem as Item};
        assert_eq!(status_count(&[Item::Unseen(79), Item::Messages(400)], true), Some(79));
        assert_eq!(status_count(&[Item::Messages(400)], true), None);
        assert_eq!(status_count(&[Item::Messages(400), Item::Messages(401)], false), None);
        assert_eq!(status_count(&[Item::Messages(0)], false), Some(0));
        let flagged: FlagNameAttribute<'static> = Atom::try_from("fLaGgEd").unwrap().into();
        let custom: FlagNameAttribute<'static> = Atom::try_from("Starred").unwrap().into();
        assert!(declared_starred(&[flagged]));
        assert!(!declared_starred(&[custom]));
    }

    // io-email's list_envelopes internally SELECTs and FETCHes but discards
    // SelectData.uid_validity. Use the exact same two round trips and the
    // dependency's public envelope decoder; retain the selected UID namespace.
    // UIDVALIDITY, EXISTS and UIDNEXT are from the SELECT that supplied these rows.
    struct KnownPage<'a> {
        epoch: u32,
        total: u64,
        next: u32,
        rows: &'a [Envelope],
    }

    #[derive(Clone, Copy, Debug, Eq, PartialEq)]
    pub struct HistoryRevision {
        pub epoch: u32,
        pub total: u32,
        pub next: u32,
        pub modseq: u64,
    }

    impl HistoryRevision {
        pub fn pages(self) -> u32 { self.total.div_ceil(PAGE).max(1) }
    }

    // The dependency's SELECT convenience result collapses duplicates and
    // drops NOMODSEQ. Keep the exact typed response for completion receipts.
    // This uses the same command codec and authenticated stream, not another
    // connection or a second SELECT.
    struct StrictHistorySelect(io_imap::send::SendImapCommand<io_imap::codec::CommandCodec>);

    type SelectedHistory = (u32, u32, Option<u32>, Option<HistoryRevision>);

    fn wire_mailbox_name(name: &str) -> String {
        use base64::{Engine, engine::general_purpose::STANDARD_NO_PAD};
        // RFC3501 modified UTF-7. Printable ASCII stays literal (except
        // ampersand); every other contiguous Unicode run is UTF-16BE with
        // modified base64. The library's encoder is private.
        let mut out=String::with_capacity(name.len());
        let mut chars=name.chars().peekable();
        while let Some(ch)=chars.next() {
            if (' '..='~').contains(&ch) {
                if ch=='&' {out.push_str("&-");} else {out.push(ch);}
                continue;
            }
            let mut bytes=Vec::new();
            let mut pending=Some(ch);
            while let Some(c)=pending {
                let mut units=[0;2];
                for unit in c.encode_utf16(&mut units) {bytes.extend_from_slice(&unit.to_be_bytes());}
                pending=if chars.peek().is_some_and(|next|!(' '..='~').contains(next)){chars.next()}else{None};
            }
            out.push('&');
            out.push_str(&STANDARD_NO_PAD.encode(bytes).replace('/',","));
            out.push('-');
        }
        out
    }

    impl io_imap::coroutine::ImapCoroutine for StrictHistorySelect {
        type Yield=io_imap::coroutine::ImapYield;
        type Return=Result<Option<SelectedHistory>,io_imap::rfc3501::select::ImapMailboxSelectError>;

        fn resume(&mut self, f:&mut io_imap::codec::fragmentizer::Fragmentizer,
                  arg:Option<&[u8]>) -> io_imap::coroutine::ImapCoroutineState<Self::Yield,Self::Return> {
            use io_imap::{coroutine::ImapCoroutineState as State, rfc3501::select::ImapMailboxSelectError as Error,
                types::response::{Code,Data,StatusKind}};
            let response=io_imap::imap_try!(&mut self.0,f,arg);
            if let Some(bye)=response.bye {return State::Complete(Err(Error::Bye(bye.text.to_string())));}
            let Some(tagged)=response.tagged else{return State::Complete(Err(Error::MissingTagged))};
            // SendImapCommand returns the original command and the first
            // tagged response independently. Only this exact command may
            // authorize completion or the explicit BAD-only fallback.
            if tagged.tag != response.message.tag {
                return State::Complete(Err(Error::MissingTagged));
            }
            match tagged.body.kind {
                StatusKind::No=>return State::Complete(Err(Error::No(tagged.body.text.to_string()))),
                StatusKind::Bad=>return State::Complete(Err(Error::Bad(tagged.body.text.to_string()))),
                StatusKind::Ok=>{}
            }
            let (mut total,mut epoch,mut next,mut modseq)=(None,None,None,None);
            let mut ambiguous=false;
            for data in response.data {
                match data {
                    Data::Exists(value)=>ambiguous|=total.replace(value).is_some(),
                    Data::Fetch{..}|Data::Vanished{..}=>ambiguous=true,
                    _=>{}
                }
            }
            for status in response.untagged {
                if status.kind!=StatusKind::Ok {continue;}
                match status.code {
                    Some(Code::UidValidity(value))=>{
                        let prior=epoch.replace(value.get());
                        if prior.is_some_and(|n|n!=value.get()) {return State::Complete(Ok(None));}
                        ambiguous|=prior.is_some();
                    },
                    Some(Code::UidNext(value))=>ambiguous|=next.replace(value.get()).is_some(),
                    Some(Code::HighestModSeq(value))=>ambiguous|=modseq.replace(value.get()).is_some(),
                    Some(Code::NoModSeq)=>ambiguous=true,
                    _=>{}
                }
            }
            // These fields are expected in untagged SELECT data. A second
            // tagged scalar or NOMODSEQ cannot prove a stable revision.
            if let Some(Code::UidValidity(value))=&tagged.body.code {
                if epoch.is_some_and(|n|n!=value.get()) {return State::Complete(Ok(None));}
            }
            if matches!(tagged.body.code,Some(Code::UidValidity(_)|Code::UidNext(_)|Code::HighestModSeq(_)|Code::NoModSeq)) {
                ambiguous=true;
            }
            let result=epoch.zip(total).map(|(epoch,total)|{
                let revision=if ambiguous{None}else{next.zip(modseq)
                    .filter(|(_,modseq)|*modseq>0).map(|(next,modseq)|HistoryRevision{epoch,total,next,modseq})};
                (epoch,total,next,revision)
            });
            State::Complete(Ok(result))
        }
    }

    fn select_revision(imap: &mut ImapClientStd, folder: &str)
        -> Result<SelectedHistory, &'static str> {
        use io_imap::{client::ImapClientStdError, codec::CommandCodec,
            rfc3501::select::ImapMailboxSelectError, send::SendImapCommand,
            types::{command::{Command,CommandBody,SelectParameter},core::TagGenerator,response::Capability}};
        let mailbox=io_email::imap::convert::parse_mailbox(folder).map_err(|_|"Folder unavailable")?;
        if imap.capabilities.contains(&Capability::CondStore) {
            let wire=wire_mailbox_name(folder);
            let mailbox=io_email::imap::convert::parse_mailbox(&wire).map_err(|_|"Folder unavailable")?;
            let command=Command{tag:TagGenerator::new().generate(),
                body:CommandBody::Select{mailbox,parameters:vec![SelectParameter::CondStore]}};
            match imap.inner.run(StrictHistorySelect(SendImapCommand::new(CommandCodec::new(),command))) {
                Ok(result)=>return result.ok_or("Mailbox identity unavailable. Refresh the mailbox."),
                Err(ImapClientStdError::MailboxSelect(ImapMailboxSelectError::Bad(_)))=>{
                    // Explicit command rejection on this authenticated connection:
                    // preserve the prior ordinary SELECT path without repeated
                    // attempts. Never retry NO, EOF or an unresolved response.
                    imap.capabilities.retain(|capability|capability!=&Capability::CondStore);
                }
                Err(_)=>return Err("Cannot load messages"),
            }
        }
        // Servers without CONDSTORE keep the exact prior ordinary SELECT.
        let selected=imap.inner.select(mailbox).map_err(|_|"Cannot load messages")?;
        let epoch=selected.uid_validity.ok_or("Mailbox identity unavailable. Refresh the mailbox.")?.get();
        let exists=selected.exists.ok_or("Cannot load messages")?;
        Ok((epoch,exists,selected.uid_next.map(|v|v.get()),None))
    }

    #[test]
    fn modified_utf7_history_mailbox_preserves_wire_identity() {
        assert_eq!(wire_mailbox_name("INBOX"),"INBOX");
        assert_eq!(wire_mailbox_name("A&B"),"A&-B");
        assert_eq!(wire_mailbox_name("台北"),"&U,BTFw-");
        assert_eq!(wire_mailbox_name("~peter/mail/台北/日本語"),"~peter/mail/&U,BTFw-/&ZeVnLIqe-");
        assert_eq!(wire_mailbox_name("a😀&b"),"a&2D3eAA-&-b");
    }

    #[test]
    fn strict_history_select_uses_the_same_actual_wire_mailbox_as_normal_select() {
        use std::{collections::VecDeque,io,sync::{Arc,Mutex}};
        use io_imap::types::response::Capability;
        struct Wire { reply:VecDeque<u8>, pending:Vec<u8>, commands:Arc<Mutex<Vec<String>>> }
        impl Read for Wire {
            fn read(&mut self,out:&mut[u8])->io::Result<usize> {
                let n=out.len().min(self.reply.len());
                for byte in &mut out[..n] {*byte=self.reply.pop_front().unwrap();}
                Ok(n)
            }
        }
        impl Write for Wire {
            fn write(&mut self,bytes:&[u8])->io::Result<usize> {
                self.pending.extend_from_slice(bytes);
                while let Some(end)=self.pending.windows(2).position(|v|v==b"\r\n") {
                    let line=String::from_utf8(self.pending.drain(..end+2).collect()).unwrap();
                    let (tag,cmd)=line.trim_end().split_once(' ').unwrap();
                    self.commands.lock().unwrap().push(cmd.to_owned());
                    self.reply.extend(format!("* 1 EXISTS\r\n* OK [UIDVALIDITY 42] epoch\r\n* OK [UIDNEXT 8] next\r\n* OK [HIGHESTMODSEQ 11] revision\r\n{tag} OK selected\r\n").bytes());
                }
                Ok(bytes.len())
            }
            fn flush(&mut self)->io::Result<()>{Ok(())}
        }
        let run=|name:&str,strict:bool| {
            let commands=Arc::new(Mutex::new(Vec::new()));
            let wire=Wire{reply:VecDeque::new(),pending:Vec::new(),commands:commands.clone()};
            let mut imap=ImapClientStd::new(wire);
            if strict {imap.capabilities.push(Capability::CondStore);}
            let (epoch,total,next,revision)=select_revision(&mut imap,name).unwrap();
            assert_eq!((epoch,total,next),(42,1,Some(8)));
            assert_eq!(revision,strict.then_some(HistoryRevision{epoch:42,total:1,next:8,modseq:11}));
            let mut sent=commands.lock().unwrap();
            assert_eq!(sent.len(),1);
            sent.pop().unwrap()
        };
        for name in ["INBOX","Project Report","A&B","台北","~peter/mail/台北/日本語","a😀&b","name-with-\"quote"] {
            let ordinary=run(name,false);
            let strict=run(name,true);
            assert_eq!(strict.strip_suffix(" (CONDSTORE)"),Some(ordinary.as_str()),"{name}");
        }
    }

    // An unchanged result is meaningful only for the exact visible window
    // on this connection. Always SELECT, including on an explicit refresh.
    fn remote_page(imap: &mut ImapClientStd, folder: &str, page: u32, known: Option<KnownPage<'_>>,
        previous: Option<HistoryRevision>) -> Result<Option<(SelectedHistory, Vec<Envelope>)>, &'static str> {
        let selected = select_revision(imap, folder)?;
        if let (Some(old), Some(revision)) = (&known, selected.3) {
            let skip = page.saturating_sub(1).saturating_mul(PAGE);
            let expected = revision.total.saturating_sub(skip).min(PAGE);
            if previous == Some(revision) && old.epoch == revision.epoch &&
                old.total == u64::from(revision.total) && old.next == revision.next &&
                (page == 1 || expected > 0) && old.rows.len() == expected as usize {
                return Ok(None);
            }
        }
        let rows = selected_rows(imap, selected, page, known)?;
        Ok(Some((selected, rows)))
    }

    fn selected_rows(imap: &mut ImapClientStd, selected: SelectedHistory, page: u32, known: Option<KnownPage<'_>>)
        -> Result<Vec<Envelope>, &'static str> {
        use io_email::envelope::imap::diff::{envelope_from_items,new_message_item_names};
        use io_imap::types::fetch::{MacroOrMessageDataItemNames as Names, MessageDataItem as Item, MessageDataItemName as Name};
        let (epoch,exists,next,_) = selected;
        let skip=page.max(1).saturating_sub(1).saturating_mul(PAGE);
        if skip>=exists{return Ok(Vec::new());}
        let end=exists-skip;
        let start=end.saturating_sub(PAGE-1).max(1);
        let window=format!("{start}:{end}");
        let set=window.as_str().try_into().map_err(|_|"Cannot load messages")?;
        // Message headers are immutable for a mailbox UID. A stable window
        // still needs fresh flags, and every UID and size must match in order.
        let prior = known.filter(|old| old.epoch == epoch && old.total == u64::from(exists)
            && Some(old.next) == next && old.rows.len() == (end - start + 1) as usize);
        let names = if prior.is_some() {
            Names::MessageDataItemNames(vec![Name::Uid, Name::Flags, Name::Rfc822Size])
        } else { new_message_item_names() };
        let data=imap.inner.fetch(set,names,false).map_err(|_|"Cannot load messages")?;
        let mut seen=std::collections::BTreeSet::new();
        let mut rows=Vec::new();
        for (seq,items) in data.into_iter().rev(){
            // Ignore unsolicited FETCH updates outside the requested page.
            if !(start..=end).contains(&seq.get()){continue;}
            let items=items.into_inner();
            let mut uids=items.iter().filter_map(|item|match item{Item::Uid(uid)=>Some(uid.get()),_=>None});
            let uid=uids.next().ok_or("Mailbox returned a message without a UID")?;
            if uids.next().is_some()||!seen.insert(uid)||
                items.iter().filter(|item|matches!(item,Item::Rfc822Size(_))).count()!=1{
                return Err("Mailbox returned an ambiguous message identity");
            }
            if prior.is_some() && items.iter().filter(|item| matches!(item, Item::Flags(_))).count() != 1 {
                return Err("Mailbox returned ambiguous flags");
            }
            let mut row=envelope_from_items(items);
            // The dependency otherwise permits a sequence fallback. Never
            // expose an unproven ordinal as a UID in a read or mutation.
            if row.id!=uid.to_string(){return Err("Mailbox returned an ambiguous message identity");}
            if let Some(old) = &prior {
                let original = &old.rows[(end - seq.get()) as usize];
                if original.id != row.id || original.size != row.size {
                    return Err("Mailbox changed. Refresh the mailbox.");
                }
                row = Envelope { flags: row.flags, ..original.clone() };
            }
            rows.push(row);
        }
        if rows.len() != (end - start + 1) as usize { return Err("Mailbox changed. Refresh the mailbox."); }
        rows.sort_by_key(|row| core::cmp::Reverse(row.id.parse::<u32>().unwrap()));
        Ok(rows)
    }

    #[cfg(test)]
    #[test]
    fn selected_uidvalidity_and_fetch_are_one_pair_without_ordinal_fallback(){
        use std::{collections::VecDeque,io, sync::{Arc,Mutex}};
        struct Script{input:VecDeque<u8>,pending:Vec<u8>,epoch:Option<u32>,uid_case:u8,commands:Arc<Mutex<Vec<String>>>}
        impl Read for Script{
            fn read(&mut self,out:&mut[u8])->io::Result<usize>{
                let n=out.len().min(self.input.len());
                for b in &mut out[..n]{*b=self.input.pop_front().unwrap();}
                Ok(n)
            }
        }
        impl Write for Script{
            fn write(&mut self,bytes:&[u8])->io::Result<usize>{
                self.pending.extend_from_slice(bytes);
                while let Some(end)=self.pending.windows(2).position(|v|v==b"\r\n"){
                    let command:Vec<_>=self.pending.drain(..end+2).collect();
                    let line=std::str::from_utf8(&command).unwrap().trim_end();
                    let (tag,body)=line.split_once(' ').unwrap();
                    let upper=body.to_ascii_uppercase();
                    self.commands.lock().unwrap().push(upper.clone());
                    let response=if upper.starts_with("LIST ") {
                        format!("* LIST () \"/\" INBOX\r\n{tag} OK listed\r\n")
                    }else if upper.starts_with("SELECT "){
                        let epoch=self.epoch.map(|v|format!("* OK [UIDVALIDITY {v}] epoch\r\n")).unwrap_or_default();
                        format!("* 1 EXISTS\r\n{epoch}* OK [UIDNEXT 8] next\r\n{tag} OK selected\r\n")
                    }else if upper.starts_with("FETCH "){
                        let uid=match self.uid_case{1=>"UID 7 UID 8 ",2=>"",_=>"UID 7 "};
                        format!("* 1 FETCH ({uid}FLAGS () RFC822.SIZE 42)\r\n{tag} OK fetched\r\n")
                    }else if upper.starts_with("UID FETCH ") {
                        assert!(upper.starts_with("UID FETCH 7 ") && upper.contains("BODY.PEEK[]<0.42>"));
                        let raw = "Message-ID: <a@example>\r\n\r\nexample text.\r\n";
                        let mut reply = format!("* 1 FETCH (UID 7 BODY[]<0> {{42}}\r\n{raw})\r\n");
                        if self.uid_case == 3 {
                            reply += &format!("* 2 FETCH (UID 7 BODY[]<0> {{42}}\r\n{raw})\r\n");
                        }
                        format!("{reply}{tag} OK fetched\r\n")
                    }else{panic!("unexpected synthetic command")};
                    self.input.extend(response.bytes());
                }
                Ok(bytes.len())
            }
            fn flush(&mut self)->io::Result<()>{Ok(())}
        }
        let run=|epoch:Option<u32>,uid_case|{
            let commands=Arc::new(Mutex::new(Vec::new()));
            let stream=Script{input:VecDeque::new(),pending:Vec::new(),epoch,uid_case,commands:commands.clone()};
            let mut imap=ImapClientStd::new(stream);
            let result=remote_page(&mut imap,"INBOX",1,None,None);
            let commands=commands.lock().unwrap();
            assert_eq!(commands.len(),if epoch.is_some(){2}else{1});
            assert!(commands[0].starts_with("SELECT "));
            if epoch.is_some(){assert!(commands[1].starts_with("FETCH ")&&commands[1].contains("UID")&&commands[1].contains("RFC822.SIZE"));}
            result
        };
        let ((first,_,_,_),old)=run(Some(11),0).unwrap().unwrap();
        let ((second,_,_,_),new)=run(Some(22),0).unwrap().unwrap();
        assert_eq!(old[0].id,"7");assert_eq!(new[0].id,"7");
        assert_eq!(stable_key(false,Some(first),&old[0].id).as_deref(),Some("imap:11:7"));
        assert_eq!(stable_key(false,Some(second),&new[0].id).as_deref(),Some("imap:22:7"));
        assert_ne!(stable_key(false,Some(first),&old[0].id),stable_key(false,Some(second),&new[0].id));
        assert!(run(Some(11),1).is_err());
        assert!(run(Some(11),2).is_err());
        assert!(run(None,0).is_err());
        assert!(stable_key(false,None,"7").is_none());
        assert!(stable_key(false,Some(11),"0").is_none());
        assert_eq!(stable_key(true,None,"local:fixture").as_deref(),Some("local:fixture"));

        for (uid_case, mid, expected) in [(0, "a@example", 2), (0, "b@example", 0), (3, "a@example", 0)] {
            let commands = Arc::new(Mutex::new(Vec::new()));
            let stream = Script { input: VecDeque::new(), pending: Vec::new(),
                epoch: Some(11), uid_case, commands: commands.clone() };
            let client = EmailClientStd::new().with_imap(ImapClientStd::new(stream));
            let mut account = Account::new(client, None).unwrap().start().unwrap();
            account.rows[0].message_id = Some(mid.into());
            account.rows[0].subject = "Kept".into();
            account.rows[0].flags.insert(Flag::from_iana(IanaFlag::Seen));
            account.refresh().unwrap();
            assert_eq!(account.rows[0].subject, "Kept");
            assert!(account.rows[0].flags.is_empty());
            let mut saved = 0;
            account.warm_page(&[0, 0], false, |_, _| saved += 1);
            if expected > 0 { account.warm_page(&[0], false, |_, _| saved += 1); }
            assert_eq!(saved, expected);
            account.uid_validity = Some(12);
            account.refresh().unwrap();
            assert!(account.rows[0].subject.is_empty());
            let requests = commands.lock().unwrap();
            let headers: Vec<_> = requests.iter().filter(|s| s.starts_with("FETCH "))
                .map(|s| s.contains("ENVELOPE")).collect();
            assert_eq!(headers, [true, false, true]);
            assert_eq!(requests.iter().filter(|s| s.starts_with("UID FETCH ")).count(), 1);
        }
    }

    fn stable_key(local:bool,epoch:Option<u32>,uid:&str)->Option<String>{
        if local{return Some(uid.to_owned());}
        let epoch=epoch.filter(|v|*v!=0)?;
        let parsed=uid.parse::<core::num::NonZeroU32>().ok()?.get();
        (uid==parsed.to_string()).then(||format!("imap:{epoch}:{parsed}"))
    }

    // Some servers overstate RFC822.SIZE. Overlap the last received byte so
    // an empty response, a truncated prefix, or an ignored range cannot prove EOF.
    fn confirms_eof(imap: &mut ImapClientStd, uid: &str, bytes: &[u8]) -> bool {
        use io_imap::types::fetch::{MacroOrMessageDataItemNames as Names, MessageDataItem as Item, MessageDataItemName as Name};
        let Some((&last, prefix)) = bytes.split_last() else { return false };
        let Ok(start) = u32::try_from(prefix.len()) else { return false };
        let Ok(ids) = io_email::imap::convert::parse_uids(&[uid]) else { return false };
        let names = Names::MessageDataItemNames(vec![Name::Uid, Name::BodyExt {
            section: None, partial: Some((start, 2u32.try_into().unwrap())), peek: true,
        }]);
        let Ok(data) = imap.inner.fetch(ids, names, true) else { return false };
        let mut confirmed = false;
        for record in data.into_values() {
            let (mut id, mut body) = (None, false);
            for item in record.into_inner() {
                match item {
                    Item::Uid(value) if id.is_none() => id = Some(value.to_string()),
                    Item::BodyExt { data, origin: Some(pos), section: None } if pos == start && !body => {
                        let Some(raw) = data.0 else { return false };
                        let tail: &[u8] = raw.as_ref();
                        if tail != [last] { return false; }
                        body = true;
                    }
                    Item::Uid(_) | Item::BodyExt { .. } => return false,
                    _ => (),
                }
            }
            if body {
                if confirmed || id.as_deref() != Some(uid) { return false; }
                confirmed = true;
            }
        }
        confirmed
    }

    // One range applies to the entire UID set. Once it contains a prefix-only
    // message, increasing the range would download and then discard excess bytes.
    fn warm_batch_len(queue: &[(u32, usize, bool)]) -> usize {
        let mut capped = false;
        for (n, &(limit, _, prefix)) in queue.iter().enumerate() {
            if n > 0 && (limit as usize > CACHE_BUDGET / (n + 1) || capped && limit > LONG_PEEK) {
                return n;
            }
            capped |= prefix;
        }
        queue.len()
    }

    #[test]
    fn mixed_warm_batches_cap_oversized_literals_and_yield_at_budget() {
        let medium = LONG_PEEK * 2;
        let small = (PEEK, 0, false);
        let large = (medium, 2, false);
        assert_eq!(warm_batch_len(&[small, (LONG_PEEK, 1, true), large]), 2);
        assert_eq!(warm_batch_len(&[small, (LONG_PEEK, 1, false), large]), 3);
        assert_eq!(warm_batch_len(&[large; 50]), CACHE_BUDGET / medium as usize);
        assert_eq!(warm_batch_len(&[(MAX_BYTES as u32, 1, false); 2]), 1);
    }

    pub struct Account {
        client: EmailClientStd,
        pub folders: Vec<Mailbox>,
        pub folder: usize,
        pub rows: Vec<Envelope>,
        pub page: u32,
        pub counts: AccountCounts,
        // Validity is from the exact SELECT preceding the visible FETCH.
        uid_validity: Option<u32>,
        pub uid_next: Option<u32>,
        history_revision: Option<HistoryRevision>,
        pub history_changed: bool,
        pub history_offline: bool,
        imap_selection_valid: bool,
        pub folder_roles: std::collections::BTreeMap<String, &'static str>,
        starred_mailbox: Option<String>,
        draft_mailbox: Option<String>,
        cache: std::collections::VecDeque<Cached>,
        previews: std::collections::BTreeMap<String, Preview>,
        pub disk_only: Option<(usize, Arc<Vec<u8>>)>,
        pending_seen: Option<usize>,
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
            // Keep the existing single LIST round trip and the same selectable
            // mailbox conversion as io-email. Prefer declared special-use roles.
            // Only Drafts allows a single unambiguous conventional fallback.
            let mut folder_roles = std::collections::BTreeMap::new();
            let (folders, starred_mailbox, draft_mailbox) = if let Some(imap) = &mut client.imap {
                use io_imap::types::{flag::FlagNameAttribute, mailbox::Mailbox as ImapMailbox};
                let rows = imap.inner.list("".try_into().expect("empty LIST reference"), "*".try_into().expect("LIST wildcard"))
                    .map_err(|_| "Cannot list folders")?;
                let mut drafts = Vec::new();
                let mut fallback = Vec::new();
                let mut flagged = std::collections::BTreeSet::new();
                let folders = rows.into_iter().filter_map(|(mailbox, _, attrs)| {
                    if attrs.contains(&FlagNameAttribute::Noselect) { return None; }
                    let name = match mailbox {
                        ImapMailbox::Inbox => "Inbox".to_owned(),
                        ImapMailbox::Other(other) => String::from_utf8_lossy(other.inner().as_ref()).into_owned(),
                    };
                    if attrs.iter().any(|a| a.to_string().eq_ignore_ascii_case("\\Drafts")) {
                        drafts.push(name.clone());
                    } else if name.eq_ignore_ascii_case("Drafts") { fallback.push(name.clone()); }
                    if declared_starred(&attrs) && !name.eq_ignore_ascii_case("inbox") { flagged.insert(name.clone()); }
                    for attr in &attrs {
                        let role = match attr.to_string().to_ascii_lowercase().as_str() {
                            "\\drafts" => "drafts", "\\sent" => "sent", "\\trash" => "trash",
                            "\\junk" => "spam", "\\archive" => "archive", "\\flagged" => "starred",
                            "\\all" => "all", "\\important" => "important", _ => continue,
                        };
                        folder_roles.insert(name.clone(), role);
                        break;
                    }
                    Some(Mailbox { id: name.clone(), name, total: None, unread: None })
                }).collect();
                let starred = if flagged.len() == 1 { flagged.into_iter().next() } else { None };
                if drafts.is_empty() { drafts = fallback; }
                let draft = if drafts.len() == 1 { drafts.pop().filter(|s| !s.eq_ignore_ascii_case("inbox") && !s.contains('\u{fffd}')) } else { None };
                (folders, starred, draft)
            } else {
                (client.list_mailboxes(false).map_err(|_| "Cannot list folders")?, None, None)
            };
            Ok(Self {
                client,
                folders,
                folder: 0,
                rows: Vec::new(),
                page: 1,
                counts: AccountCounts::default(),
                uid_validity: None,
                uid_next: None,
                history_revision: None,
                history_changed: false,
                history_offline: false,
                imap_selection_valid: false,
                folder_roles,
                starred_mailbox,
                draft_mailbox,
                cache: Default::default(),
                previews: Default::default(),
                disk_only: None,
                pending_seen: None,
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

        pub fn load(&mut self, folder: usize, page: u32) -> Result<(), &'static str> {
            self.load_page(folder, page, false)
        }

        fn known_window(&self, folder: usize, page: u32) -> Option<(u32, u64, u32)> {
            if !self.imap_selection_valid || self.history_changed || folder != self.folder || page != self.page {
                return None;
            }
            Some((self.uid_validity?, self.folders.get(folder)?.total?, self.uid_next?))
        }

        fn load_page(&mut self, folder: usize, page: u32, refreshing: bool) -> Result<(), &'static str> {
            let known = self.known_window(folder, page).map(|(epoch, total, next)|
                KnownPage { epoch, total, next, rows: &self.rows });
            let target = self.folders.get_mut(folder).ok_or("Folder unavailable")?;
            // Never use a stale page to issue a UID FETCH/STORE after a
            // failed SELECT/FETCH. A new successful page must own the epoch.
            let (epoch,rows)=if let Some(imap)=&mut self.client.imap{
                self.imap_selection_valid=false;
                self.history_offline = false;
                imap.auto_select=true;
                let previous = self.history_revision.filter(|_| refreshing && self.pending_seen.is_none());
                let Some(((epoch,total,next,revision),rows)) = remote_page(imap, &target.id, page, known, previous)? else {
                    // Keep the live rows and previews. As with a fetched page,
                    // retire transient originals lacking a durable Message-ID.
                    imap.auto_select = false;
                    self.imap_selection_valid = true;
                    self.cache.retain(|entry| entry.identified &&
                        (entry.folder != folder || entry.uid_validity == self.uid_validity));
                    self.disk_only = None;
                    return Ok(());
                };
                self.history_revision=revision;
                self.uid_next = next;
                self.history_changed = false;
                target.total = Some(total.into());
                (Some(epoch),rows)
            }else{
                (None,self.client.list_envelopes(&target.id,Some(page),Some(PAGE),false)
                    .map_err(|_|"Cannot load messages")?)
            };
            if page > 1 && rows.is_empty() {
                // Another device may have emptied this page since it was cached.
                if refreshing { return self.load(folder, 1); }
                return Err("No older messages");
            }
            if let Some(imap)=&mut self.client.imap{imap.auto_select=false;}
            // A periodic refresh must not drop known previews or download the same bodies again.
            if let Some(root) = &self.local {
                self.previews = local_previews(&root.join(&target.id), &rows);
            } else if epoch.is_some() && epoch == self.uid_validity && folder == self.folder {
                self.previews.retain(|uid, _| {
                    let Some(old) = self.rows.iter().find(|row| row.id == *uid) else { return false };
                    rows.iter().any(|row| row.id == *uid && row.size == old.size && row.message_id == old.message_id)
                });
            } else {
                self.previews.clear();
            }
            self.uid_validity=epoch;
            self.imap_selection_valid=epoch.is_some();
            // Same UID/MID/size in a different UIDVALIDITY is not the same
            // message. Preserve other-folder entries only until their own
            // exact next SELECT, and keep the existing no-MID reuse policy.
            self.cache.retain(|entry|entry.identified&&
                (entry.folder!=folder||entry.uid_validity==epoch));
            self.disk_only = None;
            self.rows = rows;
            self.page = page;
            self.folder = folder;
            Ok(())
        }

        // A background step borrows the same selected mailbox. Keep the reader,
        // pending Seen, and visible previews independent of the history window.
        pub fn history_page<T>(&mut self, page: u32,
            completed: impl FnOnce(HistoryRevision) -> Option<T>,
            visit: impl FnOnce(&mut Self) -> T) -> Result<T, &'static str> {
            self.require_selection()?;
            let known = self.known_window(self.folder, page).map(|(epoch, total, next)|
                KnownPage { epoch, total, next, rows: &self.rows });
            let imap = self.client.imap.as_mut().ok_or("IMAP unavailable")?;
            self.imap_selection_valid = false;
            // The previous view remains eligible for local reads only. A
            // failed SELECT must never authorize UID FETCH or STORE.
            self.history_offline = true;
            let selected = select_revision(imap, &self.folders[self.folder].id)?;
            let (epoch, total, next, revision) = selected;
            if self.uid_validity != Some(epoch) {
                self.history_offline = false;
                return Err("Mailbox changed. Refresh the mailbox.");
            }
            // A completed history probe already selected this mailbox. Fetch
            // changes on that selection, never repeating SELECT for page one.
            self.history_changed |= self.folders[self.folder].total != Some(total.into())
                || self.uid_next != next || self.history_revision != revision;
            if let Some(reply) = revision.and_then(completed) {
                self.history_offline = false;
                self.imap_selection_valid = true;
                return Ok(reply);
            }
            let rows = selected_rows(imap, selected, page, known)?;
            self.history_offline = false;
            self.imap_selection_valid = true;
            let visible = std::mem::replace(&mut self.rows, rows);
            let number = std::mem::replace(&mut self.page, page);
            let count = self.folders[self.folder].total.replace(total.into());
            let uid_next = std::mem::replace(&mut self.uid_next, next);
            let old_revision = std::mem::replace(&mut self.history_revision, revision);
            let previews = std::mem::take(&mut self.previews);
            let pending = self.pending_seen.take();
            let original = self.disk_only.take();
            let result = visit(self);
            self.rows = visible;
            self.page = number;
            self.folders[self.folder].total = count;
            self.uid_next = uid_next;
            self.history_revision = old_revision;
            self.previews = previews;
            self.pending_seen = pending;
            self.disk_only = original;
            Ok(result)
        }

        pub fn selected_history_revision(&self) -> Option<HistoryRevision> {
            self.history_revision
        }

        // A fresh SELECT, never cached scalar status. A failed selection is
        // not an authorization to issue stale UID operations.
        pub fn probe_history_revision(&mut self) -> Result<Option<HistoryRevision>, &'static str> {
            self.require_selection()?;
            let imap=self.client.imap.as_mut().ok_or("IMAP unavailable")?;
            self.imap_selection_valid=false;
            self.history_offline=true;
            let (epoch,total,next,revision)=select_revision(imap,&self.folders[self.folder].id)?;
            self.history_offline=false;
            if self.uid_validity != Some(epoch) { return Err("Mailbox changed. Refresh the mailbox."); }
            self.imap_selection_valid=true;
            self.history_changed |= self.folders[self.folder].total != Some(total.into()) || self.uid_next != next || self.history_revision != revision;
            Ok(revision)
        }

        pub fn selection_valid(&self)->bool{
            self.local.is_some() || (self.imap_selection_valid&&self.uid_validity.is_some())
        }
        pub fn uid_validity(&self)->Option<u32>{self.uid_validity}
        pub fn row_key(&self,index:usize)->Option<String>{
            stable_key(self.local.is_some(),self.uid_validity,&self.rows.get(index)?.id)
        }
        fn require_selection(&self)->Result<(),&'static str>{
            if self.selection_valid(){Ok(())}else{Err("Mailbox selection changed. Refresh the mailbox.")}
        }

        pub fn select(&mut self, folder: usize) -> Result<(), &'static str> {
            self.load(folder, 1)
        }
        pub fn refresh(&mut self) -> Result<(), &'static str> {
            self.refresh_page(self.folder, self.page)
        }
        pub fn refresh_page(&mut self, folder: usize, page: u32) -> Result<(), &'static str> {
            self.load_page(folder, page, true)
        }
        /// Explicit Android account-open/refresh only: at most two scalar
        /// STATUS requests, no mailbox SELECT, UID SEARCH, folder scan or polling.
        /// Unknown/unsupported counts stay None; the timestamp is a snapshot,
        /// not a claim of correctness after later remote flag changes.
        pub fn refresh_account_counts(&mut self) {
            use io_imap::types::status::StatusDataItemName as Name;
            let Some(imap) = &mut self.client.imap else { return; };
            let mut counts = AccountCounts::default();
            counts.observed_millis = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)
                .ok().and_then(|d| u64::try_from(d.as_millis()).ok());
            if let Some(inbox) = self.folders.iter().position(|f| f.id.eq_ignore_ascii_case("inbox")) {
                if let Some(items) = exact_status::query(&mut imap.inner, &self.folders[inbox].id, vec![Name::Unseen, Name::Messages]) {
                    let total = status_count(&items, false);
                    counts.unread = status_count(&items, true).filter(|n| total.is_some_and(|t| *n <= t));
                }
            }
            if let Some(folder) = self.starred_mailbox.as_ref() {
                if let Some(items) = exact_status::query(&mut imap.inner, folder, vec![Name::Messages]) {
                    counts.starred = status_count(&items, false);
                }
            }
            self.counts = counts;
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
        pub fn trash(&self) -> Option<usize> {
            let mut declared = self.folders.iter().enumerate()
                .filter(|(_, f)| self.folder_roles.get(&f.id) == Some(&"trash"));
            if let Some((index,_)) = declared.next() {
                return (declared.next().is_none() && index != self.folder).then_some(index);
            }
            self.folders.iter().position(|f| matches!(f.name.to_ascii_lowercase().as_str(),
                "trash" | "deleted items" | "[gmail]/trash" | "[gmail]/bin" | "[google mail]/trash"))
                .filter(|&i| i != self.folder)
        }

        // One history turn reads one bounded range. A server returning a full
        // body, a different origin, or an unrelated UID cannot advance the file.
        pub fn peek_range(&mut self, index: usize, offset: u64, mut out: impl Write) -> Result<u64, &'static str> {
            use io_imap::types::fetch::{MacroOrMessageDataItemNames as Names, MessageDataItem as Item, MessageDataItemName as Name};
            const FAILED: &str = "Cannot download message range";
            self.require_selection()?;
            let row = self.rows.get(index).ok_or(FAILED)?;
            let start = u32::try_from(offset).map_err(|_| FAILED)?;
            let len = row.size.checked_sub(offset).ok_or(FAILED)?.min(CACHE_BUDGET as u64) as u32;
            let ids = io_email::imap::convert::parse_uids(&[&row.id]).map_err(|_| FAILED)?;
            let names = Names::MessageDataItemNames(vec![Name::Uid, Name::BodyExt {
                section: None, partial: Some((start, len.try_into().map_err(|_| FAILED)?)), peek: true,
            }]);
            let imap = self.client.imap.as_mut().ok_or(FAILED)?;
            let data = imap.inner.fetch(ids, names, true).map_err(|_| FAILED)?;
            let mut chunk = None;
            for record in data.into_values() {
                let (mut uid, mut body) = (None, None);
                for item in record.into_inner() {
                    match item {
                        Item::Uid(id) if uid.is_none() => uid = Some(id.to_string()),
                        Item::BodyExt { data, origin: Some(pos), section: None } if pos == start && body.is_none() =>
                            body = Some(data.0.ok_or(FAILED)?),
                        Item::Uid(_) | Item::BodyExt { .. } => return Err(FAILED),
                        _ => (),
                    }
                }
                if let Some(raw) = body {
                    if uid.as_ref() != Some(&row.id) || chunk.is_some() { return Err(FAILED); }
                    chunk = Some(raw);
                }
            }
            let chunk = chunk.ok_or(FAILED)?;
            let raw = chunk.as_ref();
            if raw.len() != len as usize { return Err(FAILED); }
            if start == 0 {
                if let Some(expected) = row.message_id.as_deref() {
                    let headers = mail_parser::MessageParser::default().parse_headers(raw).ok_or(FAILED)?;
                    if headers.message_id() != Some(expected) { return Err(FAILED); }
                }
                let prefix = &raw[..raw.len().min(LONG_PEEK as usize)];
                if let Some(preview) = snippet(prefix, row.size, row.message_id.as_deref()) {
                    self.previews.insert(row.id.clone(), preview);
                }
            }
            out.write_all(raw).map_err(|_| "Cannot save message range")?;
            Ok(offset + u64::from(len))
        }

        // Fetch by UID with PEEK so a background download never marks mail read.
        // Each batch bounds even the largest requested literal times the UID count.
        // Return the number deferred, so history can yield after one batch.
        pub fn warm_page(&mut self, missing: &[usize], single_batch: bool, mut save: impl FnMut(usize, &[u8])) -> usize {
            use io_imap::types::fetch::{MacroOrMessageDataItemNames as Names, MessageDataItem as Item, MessageDataItemName as Name};
            if !self.selection_valid() { return 0; }
            if self.client.imap.is_none() { return 0; }
            let mut seen = std::collections::BTreeSet::new();
            let mut queue = Vec::new();
            for &i in missing {
                let Some(row) = self.rows.get(i) else { continue };
                if row.size == 0 || !seen.insert(row.id.as_str()) { continue; }
                if let Some(raw) = self.cached(i).filter(|raw| raw.len() as u64 == row.size) {
                    save(i, raw);
                    continue;
                }
                let prefix = row.size > MAX_BYTES as u64;
                if prefix && self.previews.get(&row.id).is_some_and(|p| !p.text.is_empty()) { continue; }
                queue.push((if prefix { LONG_PEEK } else { row.size as u32 }, i, prefix));
            }
            let Some(imap) = self.client.imap.as_mut() else { return 0 };
            queue.sort_by_key(|&(size, _, _)| size);
            let mut pending = queue.as_slice();
            while !pending.is_empty() {
                let count = warm_batch_len(pending);
                let (batch, rest) = pending.split_at(count);
                pending = rest;
                let limit = batch[count - 1].0;
                let ids: Vec<_> = batch.iter().map(|&(_, i, _)| self.rows[i].id.as_str()).collect();
                let Ok(set) = io_email::imap::convert::parse_uids(&ids) else { break };
                let names = Names::MessageDataItemNames(vec![Name::Uid, Name::BodyExt {
                    section: None, partial: Some((0, limit.try_into().unwrap())), peek: true,
                }]);
                let Ok(data) = imap.inner.fetch(set, names, true) else { break };
                // An unsolicited flag update has no body. Reject ambiguous body
                // responses before publishing any literal for that UID.
                let mut bodies = std::collections::BTreeMap::new();
                'response: for record in data.into_values() {
                    let (mut uid, mut body) = (None, None);
                    for item in record.into_inner() {
                        match item {
                            Item::Uid(id) if uid.is_none() => uid = Some(id.to_string()),
                            Item::BodyExt { data, origin: Some(0) | None, section: None } if body.is_none() => body = Some(data.0),
                            Item::Uid(_) | Item::BodyExt { .. } => continue 'response,
                            _ => (),
                        }
                    }
                    let (Some(id), Some(raw)) = (uid, body) else { continue };
                    bodies.entry(id).and_modify(|slot| *slot = None).or_insert(raw);
                }
                for &(expected, index, prefix) in batch {
                    let row = &self.rows[index];
                    let Some(Some(raw)) = bodies.remove(&row.id) else { continue };
                    let bytes = raw.as_ref();
                    let short = bytes.len() < expected as usize;
                    if bytes.len() > expected as usize || short && (prefix || bytes.is_empty() ||
                        row.message_id.as_deref().is_none_or(|id| id.trim().is_empty())) { continue; }
                    let size = if short { bytes.len() as u64 } else { row.size };
                    if let Some(mut preview) = message_preview(bytes, size, row.message_id.as_deref()) {
                        // message_preview checked the envelope Message-ID before the extra round trip.
                        if short && !confirms_eof(imap, &row.id, bytes) { continue; }
                        if bytes.len() <= PEEK as usize && row.size == bytes.len() as u64 {
                            preview.complete = Some(bytes.to_vec());
                        }
                        if !preview.text.is_empty() || self.previews.get(&row.id).is_none_or(|old| old.text.is_empty()) {
                            self.previews.insert(row.id.clone(), preview);
                        }
                    } else if row.message_id.is_some() {
                        // Never persist a literal that failed its envelope identity check.
                        continue;
                    }
                    if !prefix { save(index, bytes); }
                }
                if single_batch { break; }
            }
            pending.len()
        }

        fn cached_message(&self, index: usize) -> Option<&Cached> {
            let row = self.rows.get(index)?;
            self.cache.iter().find(|c| c.folder == self.folder && c.uid_validity==self.uid_validity && c.uid == row.id && c.size == row.size &&
                row.message_id.as_ref().is_none_or(|id| id == &c.letter.message_id))
        }

        pub fn original(&self, index: usize) -> Option<Arc<Vec<u8>>> {
            self.cached_message(index).map(|c| c.raw.clone()).or_else(|| {
                self.disk_only.as_ref().filter(|(id, _)| *id == index).map(|(_, raw)| raw.clone())
            })
        }

        pub fn cached(&self, index: usize) -> Option<&[u8]> {
            self.cached_message(index).map(|c| c.raw.as_slice())
                .or_else(|| self.previews.get(&self.rows.get(index)?.id)?.complete.as_deref())
        }

        pub fn thread(&self, index: usize) -> Option<&str> {
            let row = &self.rows[index];
            self.cache.iter().find(|c| c.folder == self.folder && c.uid_validity==self.uid_validity && c.uid == row.id && c.size == row.size &&
                row.message_id.as_ref().is_none_or(|id| id == &c.letter.message_id))
                .map(|c| c.letter.thread.as_str()).or_else(|| self.previews.get(&row.id)?.thread.as_deref()).or(row.message_id.as_deref()).filter(|id| !id.is_empty())
        }

        pub fn preview(&self, index: usize) -> String {
            let row = &self.rows[index];
            let known = self.previews.get(&row.id);
            if let Some(preview) = known.filter(|p| !p.incomplete && !p.text.is_empty()) {
                return preview.text.clone();
            }
            self.cached_message(index)
                .map(|c| mailcraft_html::text_preview(&c.letter.text, 180))
                .filter(|line| !line.is_empty() && line != row.subject.trim())
                .or_else(|| known.map(|p| p.text.clone())).unwrap_or_default()
        }

        pub fn batch(&mut self, keys: &[&str], action: &str, target: Option<usize>) -> Result<(), &'static str> {
            self.batch_with_transfer(keys, action, target, |_, _| {})
        }

        pub fn batch_with_transfer(
            &mut self, keys: &[&str], action: &str, target: Option<usize>,
            before_imap: impl FnOnce(&str, &str),
        ) -> Result<(), &'static str> {
            self.require_selection()?;
            if keys.is_empty() || keys.len() > self.rows.len() ||
                keys.iter().any(|key| !self.rows.iter().any(|row| row.id == *key)) {
                return Err("Selection changed");
            }
            let from = &self.folders[self.folder].id;
            if matches!(action, "trash" | "move" | "copy") {
                let dest = if action == "trash" { self.trash() } else { target }
                    .filter(|&i| i < self.folders.len() && i != self.folder)
                    .ok_or("Choose a different destination folder")?;
                if keys.iter().enumerate().any(|(i, key)| keys[..i].contains(key)) {
                    return Err("Duplicate message in selection");
                }
                let to = &self.folders[dest].id;
                let copy = action == "copy";
                let transferred = if let Some(root) = &self.local {
                    // io-maildir 0.1 rebuilds cur filenames with an empty flag suffix.
                    // Keep the original name and refuse to replace an existing delivery.
                    transfer_local(&root.join(from), &root.join(to), keys, copy).is_ok()
                } else {
                    before_imap(from, to);
                    if !copy { self.history_revision=None; }
                    if copy {
                        self.client.copy_messages(from, to, keys).is_ok()
                    } else {
                        self.client.move_messages(from, to, keys).is_ok()
                    }
                };
                if !transferred {
                    if copy { return Err("Copy failed. Refresh the destination before retrying."); }
                    return Err("Move failed. Refresh both folders before retrying.");
                }
                if copy { return Ok(()); }
                self.rows.retain(|row| !keys.contains(&row.id.as_str()));
                self.cache.retain(|c| c.folder != self.folder || !keys.contains(&c.uid.as_str()));
                for key in keys { self.previews.remove(*key); }
                self.disk_only = None;
            } else {
                let kind = match action {
                    "read" | "unread" => IanaFlag::Seen,
                    "star" | "unstar" => IanaFlag::Flagged,
                    _ => return Err("Invalid operation"),
                };
                let enabled = matches!(action, "read" | "star");
                if self.local.is_some() {
                    for key in keys {
                        let id = self.rows.iter().position(|r| r.id == *key).ok_or("Selection changed")?;
                        self.set_flag(id, kind, enabled)?;
                    }
                    return Ok(());
                }
                let flag = Flag::from_iana(kind);
                self.history_revision=None;
                self.client.store_flags(from, keys, core::slice::from_ref(&flag),
                    if enabled { FlagOp::Add } else { FlagOp::Remove })
                    .map_err(|_| "Could not update selection")?;
                for row in &mut self.rows {
                    if keys.contains(&row.id.as_str()) {
                        if enabled { row.flags.insert(flag.clone()); } else { row.flags.remove(&flag); }
                    }
                }
            }
            Ok(())
        }

        pub fn set_seen(&mut self, index: usize, seen: bool) -> Result<(), &'static str> {
            self.set_flag(index, IanaFlag::Seen, seen)
        }

        pub fn set_starred(&mut self, index: usize, starred: bool) -> Result<(), &'static str> {
            self.set_flag(index, IanaFlag::Flagged, starred)
        }

        fn set_flag(&mut self, index: usize, kind: IanaFlag, enabled: bool) -> Result<(), &'static str> {
            self.require_selection()?;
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
                    link_local(&new, &cur).map_err(|_| "Could not claim new message")?;
                    std::fs::remove_file(new).map_err(|_| "Could not finish moving message")?;
                }
            }
            let op = if enabled { FlagOp::Add } else { FlagOp::Remove };
            self.history_revision=None;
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

        pub fn queue_seen(&mut self, index: usize) -> Result<(), &'static str> {
            self.require_selection()?;
            if self.local.is_some() { return self.set_seen(index, true); }
            if !self.rows[index].flags.iter().any(|f| f.is_seen()) {
                // A pending optimistic Seen row is not a wire-verified
                // history snapshot, even before its STORE is transmitted.
                self.history_revision=None;
                self.pending_seen = Some(index);
            }
            Ok(())
        }

        pub fn pending(&self, index: usize) -> bool { self.pending_seen == Some(index) }

        pub fn finish_read(&mut self) -> Result<(), &'static str> {
            if let Some(index) = self.pending_seen.take() { self.set_seen(index, true)?; }
            Ok(())
        }

        pub fn read(&mut self, index: usize) -> Result<Letter, &'static str> {
            self.require_selection()?;
            let row = self.rows.get(index).ok_or("Message unavailable")?;
            if row.size > MAX_BYTES as u64 {
                return Err("Message exceeds 32 MiB");
            }
            if let Some(pos) = self.cache.iter().position(|entry| {
                self.local.is_none() &&
                entry.folder == self.folder && entry.uid_validity==self.uid_validity && entry.uid == row.id && entry.size == row.size
                    && row.message_id.as_ref().is_none_or(|id| *id == entry.letter.message_id)
            }) {
                let hit = self.cache.remove(pos).unwrap();
                self.cache.push_front(hit);
                return Ok(self.cache[0].letter.clone());
            }
            if let Some(raw) = self.previews.get_mut(&row.id).and_then(|p| p.complete.take()) {
                return self.decode(index, raw);
            }
            let bytes = self
                .client
                .get_message(&self.folders[self.folder].id, &row.id)
                .map_err(|_| "Cannot read message")?;
            self.decode(index, bytes)
        }

        pub fn decode(&mut self, index: usize, bytes: Vec<u8>) -> Result<Letter, &'static str> {
            self.require_selection()?;
            let row = &self.rows[index];
            if bytes.len() > MAX_BYTES { return Err("Message exceeds 32 MiB"); }
            let letter = crate::mail_file::read(&bytes).ok_or("Cannot display message")?;
            if row
                .message_id
                .as_ref()
                .is_some_and(|expected| expected != &letter.message_id)
            {
                return Err("Message changed. Refresh the mailbox.");
            }
            self.cache.retain(|c| c.folder != self.folder || c.uid != row.id);
            // Transfer ownership of large MIME directly to the disk cache. Account for
            // both attachment buffers and wire bytes when keeping a decoded letter.
            let base = bytes.len() + letter.text.capacity() + 64 * 1024
                + letter.attachments.iter().map(|part| part.data.capacity()).sum::<usize>();
            let cost = if base > CACHE_BUDGET { base } else { base + tree_cost(&letter.blocks) };
            if cost > CACHE_BUDGET {
                self.disk_only = Some((index, Arc::new(bytes)));
                return Ok(letter);
            }
            let mut used = self.cache.iter().map(|entry| entry.cost).sum::<usize>();
            while self.cache.len() >= 12 || used + cost > CACHE_BUDGET {
                used -= self.cache.pop_back().unwrap().cost;
            }
            self.cache.push_front(Cached {
                folder: self.folder, uid: row.id.clone(), uid_validity:self.uid_validity, size: row.size,
                identified: row.message_id.as_ref().is_some_and(|id| !id.is_empty()),
                cost, letter: letter.clone(), raw: Arc::new(bytes),
            });
            Ok(letter)
        }
    }

    #[test]
    fn new_maildir_delivery_can_move_before_read_and_keeps_its_key() {
        use std::fs;
        let root = std::env::temp_dir().join(format!("bettermail-delivery-{}", std::process::id()));
        fs::create_dir(&root).unwrap();
        for folder in ["", "Trash", "Archive"] {
            for dir in ["new", "cur", "tmp"] {
                fs::create_dir_all(root.join(folder).join(dir)).unwrap();
            }
        }
        let id = "1800000024.sample";
        let raw = b"Message-ID: <test24@example.invalid>\r\nContent-Type: text/plain\r\n\r\nMeeting notes";
        let source = root.join("new").join(id);
        fs::write(&source, raw).unwrap();
        let duplicate = root.join("tmp").join(id);
        copy_exclusive(&source, &duplicate).unwrap();
        assert!(copy_exclusive(&source, &duplicate).is_err());
        assert_eq!(fs::read(&duplicate).unwrap(), raw);
        let mut account = Account::maildir(&root).unwrap();
        assert_eq!(account.row_key(0).as_deref(), Some(id));
        assert_eq!(account.preview(0), "Meeting notes");
        let trash = account.trash().unwrap();
        account.batch(&[id], "trash", None).unwrap();
        assert!(!source.exists());
        account.select(trash).unwrap();
        assert_eq!(account.row_key(0).as_deref(), Some(id));
        assert_eq!(account.preview(0), "Meeting notes");
        assert_eq!(account.read(0).unwrap().text.trim(), "Meeting notes");
        account.set_seen(0, true).unwrap();
        account.refresh().unwrap();
        assert_eq!(account.row_key(0).as_deref(), Some(id));
        assert!(account.rows[0].flags.iter().any(|flag| flag.is_seen()));
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn copy_preserves_maildir_source_and_flags() {
        use std::fs;
        let root = std::env::temp_dir().join(format!("bettermail-copy-{}", std::process::id()));
        fs::create_dir(&root).unwrap();
        for folder in ["", "Archive"] {
            for dir in ["new", "cur", "tmp"] {
                fs::create_dir_all(root.join(folder).join(dir)).unwrap();
            }
        }
        let raw = b"Subject: Fixture\r\nMessage-ID: <copy@example.org>\r\n\r\nBody";
        let name = "cur/123.fixture:2,FS";
        fs::write(root.join(name), raw).unwrap();
        let mut account = Account::maildir(&root).unwrap();
        let inbox = account.folders.iter().position(|f| f.id.is_empty()).unwrap();
        let dest = account.folders.iter().position(|f| f.id == "Archive").unwrap();
        account.select(inbox).unwrap();
        let key = account.rows[0].id.clone();
        assert!(account.batch(&[&key], "copy", Some(inbox)).is_err());
        account.batch(&[&key], "copy", Some(dest)).unwrap();
        assert_eq!(account.rows[0].id, key);
        assert!(account.batch(&[&key], "copy", Some(dest)).is_err());
        assert_eq!(fs::read(root.join(name)).unwrap(), raw);
        assert_eq!(fs::read(root.join("Archive").join(name)).unwrap(), raw);
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn html_only_preview_has_readable_text() {
        let raw = b"Content-Type: text/html; charset=utf-8\r\n\r\n<p>Hello inbox</p>";
        assert!(snippet(raw, raw.len() as u64, None).unwrap().text.contains("Hello inbox"));
    }

    #[test]
    fn long_html_after_blank_plain_part() {
        let raw = format!("Content-Type: multipart/alternative; boundary=x\r\n\r\n--x\r\nContent-Type: text/plain\r\n\r\n   \r\n--x\r\nContent-Type: text/html\r\n\r\n<style>{}</style><p>Today &amp; tomorrow</p>\r\n--x--\r\n", " ".repeat(PEEK as usize));
        let size = raw.len() as u64;
        assert!(snippet(&raw.as_bytes()[..PEEK as usize], size, None).unwrap().text.is_empty());
        assert_eq!(snippet(raw.as_bytes(), size, None).unwrap().text, "Today & tomorrow");
    }

    #[test]
    fn complete_preview_finds_html_and_multipart_after_a_long_prefix() {
        let padding = " ".repeat(LONG_PEEK as usize + 64);
        for body in [
            format!("Content-Type: text/html; charset=utf-8\r\n\r\n<head><style>{padding}</style></head><body><p>Inbox &amp; mail</p>"),
            format!("Content-Type: multipart/alternative; boundary=x\r\n\r\n--x\r\nContent-Type: text/plain\r\n\r\n{padding}\r\n--x\r\nContent-Type: text/html\r\n\r\n<p>Inbox &amp; mail</p>\r\n--x--\r\n"),
            format!("Content-Type: multipart/mixed; boundary=x\r\n\r\n--x\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=hidden.bin\r\n\r\nSECRET{padding}\r\n--x\r\nContent-Type: text/plain\r\n\r\nInbox & mail\r\n--x--\r\n"),
        ] {
            let raw = format!("Message-ID: <long@example.invalid>\r\nMIME-Version: 1.0\r\n{body}");
            let size = raw.len() as u64;
            let expected = Some("long@example.invalid");
            assert!(cached_preview(&raw.as_bytes()[..LONG_PEEK as usize], size, expected).is_none());
            assert!(cached_preview(raw.as_bytes(), size, Some("other@example.invalid")).is_none());
            assert_eq!(cached_preview(raw.as_bytes(), size, expected).as_deref(), Some("Inbox & mail"));
        }
    }

    #[test]
    fn preview_uses_body_words_instead_of_subject_or_quoted_alternative() {
        for plain in ["Invoice", "   > old text\r\n>> older", " &nbsp; &zwnj; "] {
            let raw = format!(
                "Subject: Invoice\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=b\r\n\r\n\
                 --b\r\nContent-Type: text/plain\r\n\r\n{plain}\r\n\
                 --b\r\nContent-Type: text/html\r\n\r\n<p>Payment&nbsp; received</p><blockquote>old</blockquote>\
                 <div>Thank &amp; enjoy</div>\r\n--b--\r\n");
            assert_eq!(cached_preview(raw.as_bytes(), raw.len() as u64, None).as_deref(),
                Some("Payment received Thank & enjoy"));
        }
        let raw = b"Subject: Invoice\r\n\r\nInvoice";
        assert!(cached_preview(raw, raw.len() as u64, None).is_none());
    }

    #[test]
    fn preview_finishes_a_short_line_crossing_the_prefix_boundary() {
        let mut raw = b"Subject: Fixture\r\nContent-Type: text/plain\r\n\r\n".to_vec();
        raw.resize(LONG_PEEK as usize - 4, b' ');
        raw.extend_from_slice(b"Full message after padding\r\n> old text");
        let size = raw.len() as u64;
        assert!(prefix_preview(&raw[..LONG_PEEK as usize], size, None).is_none());
        assert_eq!(message_preview(&raw, size, None).unwrap().text, "Full message after padding");
    }

    #[test]
    fn partial_preview_never_becomes_a_message() {
        let raw = b"Message-ID: <m@example.org>\r\nReferences: <root@example.org>\r\nContent-Type: multipart/mixed; boundary=part\r\n\r\n--part\r\nContent-Type: text/html\r\n\r\n<p>Read &amp; reply</p>\r\n--part\r\nContent-Disposition: attachment; filename=file.bin\r\nContent-Type: application/octet-stream\r\n\r\nFILE";
        let preview = snippet(raw, 20_000_000, Some("m@example.org")).unwrap();
        assert_eq!(preview.text, "Read & reply");
        assert_eq!(preview.thread.as_deref(), Some("root@example.org"));
        assert!(preview.complete.is_none());
        assert!(snippet(raw, 20_000_000, Some("stale@example.org")).is_none());
    }
}
