//! Reader transaction state. The host retains URI, file and transport ownership.
//! Apply effects in order on the serialized reader owner. Enqueue completion
//! callbacks after the effect batch drains. Use captured owner/generation and
//! non-reused row tokens for Start events.
use alloc::{string::String, vec, vec::Vec};

use super::{model::{ReaderAttachment, ReaderAttachmentSnapshot}, viewer::{
    infer_viewer_mime_type, is_default_mime_type, viewer_extension, viewer_mime_candidates, DEFAULT_ATTACHMENT_MIME_TYPE,
}};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
/// The host interns each validated content URI to exactly one source token
/// within a reader generation. The same numeric token can never grant write.
pub struct Source(pub u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Part(pub u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Document(pub u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Directory(pub u64);
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ViewerFile(pub u64);

/// Granted only by the host for a correlated picker result with a valid content URI.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Destination { Document(Document), Directory(Directory) }

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Ticket { pub owner: u64, pub generation: u64, pub sequence: u64 }

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Action { Open, Preview, Save, SaveAll }

pub struct ReaderContext<'a> {
    pub owner: u64,
    pub generation: u64,
    /// Whether new UI dispatch and SAF launch are permitted. Already-authorized
    /// I/O survives a transient SAF pause, but not owner/generation retirement.
    pub active: bool,
    pub metadata: Metadata<'a>,
}

#[derive(Clone, Copy)]
pub enum Metadata<'a> {
    /// Retain current work, but suspend fresh claims. The host buffers
    /// terminal callbacks until current metadata is hydrated, or reports Failed.
    Loading,
    Failed,
    Ready(&'a ReaderAttachmentSnapshot),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Failure {
    SelectionChanged, PickerUnavailable, DestinationUnavailable, ContentUnavailable,
    DownloadFailed, PreviewFailed, ViewerPreparationFailed, NoViewer, SaveFailed, Exhausted,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Command {
    LookupPickerMime { extension: String },
    PickDocument { filename: Option<String>, mime_type: String },
    PickDirectory,
    /// Acquire the existing quota guard; recheck the file after eviction.
    CheckContent { source: Source, part: Option<Part>, was_downloaded: bool },
    Download { part: Part, total_bytes: i64 },
    PrepareViewer { source: Source, filename: Option<String>, extension: Option<String> },
    ResolveViewer { file: ViewerFile, mime_type: String },
    LaunchViewer { file: ViewerFile, mime_type: String },
    LoadPreview { source: Source },
    /// Open the source before opening/truncating the output.
    CopyToDocument { source: Source, destination: Document },
    /// Raw name/MIME, not inferred; open source before creating the child.
    CopyToDirectory { source: Source, destination: Directory, filename: String, mime_type: String },
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Effect {
    Request { ticket: Ticket, operation: Ticket, command: Command },
    /// Retain each queued save's grant before the picker ticket retires.
    BindDestination { operation: Ticket, destination: Destination },
    /// Release the quota lease, destination reference and scratch resources.
    /// Keep a viewer file after a successful launch according to the provider's
    /// URI-grant/eviction policy.
    FinishOperation(Ticket),
    /// Idempotent per stage ticket; a deferred claim may re-emit this effect.
    OpenProgress { ticket: Ticket, total_bytes: i64 },
    Progress { ticket: Ticket, bytes: i64 },
    CloseProgress { ticket: Ticket },
    /// Apply in dispatch order on the same owner, or call can_refresh before posting.
    RefreshThumbnail { operation: Ticket, identity: u64 },
    /// End the ticket. A transport can still finish and populate its ordinary
    /// cache. The host closes local resources unless the next stage took them.
    Retire(Ticket),
    Failed { action: Action, identity: Option<u64>, failure: Failure },
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Result {
    Mime { platform: Option<String>, catalog: Option<String> },
    Picked(Option<Destination>),
    ContentPresent(bool),
    Downloaded,
    ViewerPrepared { file: ViewerFile, platform: Option<String>, catalog: Option<String> },
    ViewerResolved(bool),
    Finished,
    Failed(Failure),
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Event {
    Start { action: Action, identity: Option<u64> },
    Progress { ticket: Ticket, bytes: i64 },
    Complete { ticket: Ticket, result: Result },
    Cancel(Ticket),
    ContextUpdated,
    Retire,
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct Target {
    identity: u64,
    source: Source,
    part: Option<Part>,
    filename: Option<String>,
    mime_type: Option<String>,
    size: i64,
    locked: bool,
}

impl Target {
    fn capture(row: &ReaderAttachment, locked: bool) -> Option<Self> {
        if !row.has_reader_actions() { return None; }
        Some(Self { identity: row.identity, source: Source(row.source?), part: row.part.map(Part),
            filename: row.filename.clone(), mime_type: row.mime_type.clone(), size: row.size, locked })
    }

    fn current<'a>(&self, snapshot: &'a ReaderAttachmentSnapshot) -> Option<&'a ReaderAttachment> {
        let (row, locked) = snapshot.attachment(self.identity)?;
        (row.has_reader_actions() && row.source == Some(self.source.0)
            && row.part == self.part.map(|part| part.0) && row.filename == self.filename
            && row.mime_type == self.mime_type && locked == self.locked).then_some(row)
    }
}

enum Phase {
    Queued, Probe, Download, PrepareViewer,
    ResolveViewer { file: ViewerFile, mimes: Vec<String>, index: usize },
    Consume,
}

struct Job {
    operation: Ticket,
    ticket: Ticket,
    issued: bool,
    action: Action,
    target: Target,
    destination: Option<Destination>,
    command: Option<Command>,
    phase: Phase,
}

enum PickerPhase { Mime, Pick, AwaitMetadata(Destination) }

struct Picker {
    ticket: Ticket,
    issued: bool,
    action: Action,
    targets: Vec<Target>,
    phase: PickerPhase,
    command: Option<Command>,
}

pub struct ReaderSession {
    owner: u64,
    generation: u64,
    next: u64,
    retired: bool,
    picker: Option<Picker>,
    jobs: Vec<Job>,
}

impl ReaderSession {
    /// The host must never reuse an (owner, generation) pair, even after
    /// recreating a reader. Stage sequences are unique only within that pair.
    pub fn new(owner: u64, generation: u64) -> Self {
        Self { owner, generation, next: 0, retired: false, picker: None, jobs: Vec::new() }
    }

    /// The host arbitrates the same shared Android picker slot with EML export.
    pub fn has_pending_picker(&self) -> bool { self.picker.is_some() }

    fn ticket(&mut self) -> Option<Ticket> {
        self.next = self.next.checked_add(1)?;
        Some(Ticket { owner: self.owner, generation: self.generation, sequence: self.next })
    }

    fn owns(&self, context: &ReaderContext<'_>) -> bool {
        !self.retired && context.owner == self.owner && context.generation == self.generation
    }

    fn ready<'a>(&self, context: &ReaderContext<'a>) -> Option<&'a ReaderAttachmentSnapshot> {
        match context.metadata {
            Metadata::Ready(snapshot) if self.owns(context) && snapshot.owner == self.owner => Some(snapshot),
            _ => None,
        }
    }

    /// First admission immediately before I/O. After suspension, call
    /// `is_live` again before committing/launching, on the serialized owner.
    pub fn claim(&mut self, context: &ReaderContext<'_>, ticket: Ticket) -> bool {
        if !self.can_claim(context, ticket) { return false; }
        if let Some(picker) = self.picker.as_mut().filter(|p| p.ticket == ticket) {
            return !core::mem::replace(&mut picker.issued, true);
        }
        let Some(job) = self.jobs.iter_mut().find(|job| job.ticket == ticket) else { return false };
        !core::mem::replace(&mut job.issued, true)
    }

    pub fn is_live(&self, context: &ReaderContext<'_>, ticket: Ticket) -> bool {
        self.can_claim(context, ticket)
            && (self.picker.as_ref().is_some_and(|picker| picker.ticket == ticket && picker.issued)
                || self.jobs.iter().any(|job| job.ticket == ticket && job.issued))
    }

    fn can_claim(&self, context: &ReaderContext<'_>, ticket: Ticket) -> bool {
        let Some(snapshot) = self.ready(context) else { return false };
        if let Some(picker) = self.picker.as_ref().filter(|p| p.ticket == ticket) {
            return context.active && !matches!(picker.phase, PickerPhase::AwaitMetadata(_)) && picker_valid(picker, snapshot);
        }
        self.jobs.iter().any(|job| job.ticket == ticket
            && !matches!(job.phase, Phase::Queued)
            && (!requires_foreground(job.command.as_ref()) || context.active)
            && live_job(job, snapshot).is_some())
    }

    /// Advisory presentation check; request tickets still require claim/is_live.
    /// Apply the original effect only, not a synthesized or replayed receipt.
    pub fn can_refresh(&self, context: &ReaderContext<'_>, operation: Ticket, identity: u64) -> bool {
        self.ready(context).is_some_and(|snapshot| self.jobs.iter().any(|job| {
            job.operation == operation && job.target.identity == identity
                && live_job(job, snapshot).is_some_and(|row| row.downloaded)
        }))
    }

    /// Do not open an obsolete Download modal before its Request is claimed.
    pub fn can_show_progress(&self, context: &ReaderContext<'_>, ticket: Ticket) -> bool {
        self.can_claim(context, ticket)
            && self.jobs.iter().any(|job| job.ticket == ticket && matches!(job.phase, Phase::Download))
    }

    pub fn dispatch(&mut self, context: &ReaderContext<'_>, event: Event) -> Vec<Effect> {
        let mut out = Vec::new();
        if self.retired || !self.owns(context) { return out; }
        if matches!(event, Event::Retire) {
            self.retired = true;
            if let Some(picker) = self.picker.take() { out.push(Effect::Retire(picker.ticket)); }
            for job in self.jobs.drain(..) { retire_job(&job, &mut out); }
            return out;
        }
        let snapshot = self.ready(context);
        self.jobs.retain(|job| {
            if snapshot.is_some_and(|s| live_job(job, s).is_some()) { return true; }
            if matches!(context.metadata, Metadata::Loading) { return true; }
            retire_job(job, &mut out);
            false
        });
        if matches!(event, Event::ContextUpdated) {
            if snapshot.is_some() {
                for job in self.jobs.iter().filter(|job| !job.issued) {
                    if let Some(command) = job.command.clone().filter(|c| context.active || !requires_foreground(Some(c))) {
                        if let Command::Download { total_bytes, .. } = &command {
                            out.push(Effect::OpenProgress { ticket: job.ticket, total_bytes: *total_bytes });
                        }
                        out.push(Effect::Request { ticket: job.ticket, operation: job.operation, command });
                    }
                }
            }
            if let Some(picker) = self.picker.take_if(|p| !p.issued && p.command.is_some()) {
                if snapshot.is_some_and(|s| !picker_valid(&picker, s))
                    || matches!(context.metadata, Metadata::Failed)
                {
                    fail(&mut out, picker.action, picker.targets.first().map(|t| t.identity), Failure::SelectionChanged);
                    out.push(Effect::Retire(picker.ticket));
                } else {
                    if snapshot.is_some() && context.active {
                        if let Some(command) = picker.command.clone() {
                            out.push(Effect::Request { ticket: picker.ticket, operation: picker.ticket, command });
                        }
                    }
                    self.picker = Some(picker);
                }
            }
        }
        match event {
            Event::Start { action, identity } if context.active => {
                if let Some(snapshot) = snapshot { self.start(snapshot, action, identity, &mut out); }
            }
            Event::Cancel(ticket) => {
                if self.picker.as_ref().is_some_and(|p| p.ticket == ticket) {
                    self.picker = None;
                    out.push(Effect::Retire(ticket));
                } else if let Some(i) = self.jobs.iter().position(|job| job.ticket == ticket) {
                    retire_job(&self.jobs.remove(i), &mut out);
                }
            }
            Event::Progress { ticket, bytes } if self.is_live(context, ticket) => {
                if self.jobs.iter().any(|job| job.ticket == ticket && job.issued && matches!(job.phase, Phase::Download)) {
                    out.push(Effect::Progress { ticket, bytes });
                }
            }
            Event::Complete { ticket, result } => {
                if let Some(picker) = self.picker.take_if(|p| p.ticket == ticket && p.issued) {
                    self.complete_picker(context, picker, result, &mut out);
                } else if snapshot.is_some() {
                    if let Some(i) = self.jobs.iter().position(|job| job.ticket == ticket && job.issued) {
                        let job = self.jobs.remove(i);
                        self.complete_job(job, result, &mut out);
                    }
                }
            }
            _ => {}
        }
        self.resume_picker(context, &mut out);
        if let Some(snapshot) = snapshot { self.pump(snapshot, &mut out); }
        out
    }

    fn start(&mut self, snapshot: &ReaderAttachmentSnapshot, action: Action, identity: Option<u64>, out: &mut Vec<Effect>) {
        if matches!(action, Action::Save | Action::SaveAll) && self.picker.is_some() { return; }
        if action == Action::SaveAll {
            let targets: Option<Vec<_>> = snapshot.directory_targets().map(|row| Target::capture(row, false)).collect();
            let Some(targets) = targets.filter(|targets| !targets.is_empty()) else { return; };
            let mut sources: Vec<_> = targets.iter().map(|target| target.source.0).collect();
            sources.sort_unstable();
            if sources.windows(2).any(|pair| pair[0] == pair[1])
                || !targets.iter().all(|target| target.current(snapshot).is_some())
            {
                fail(out, action, None, Failure::SelectionChanged);
                return;
            }
            self.start_picker(action, targets, PickerPhase::Pick, Command::PickDirectory, out);
            return;
        }
        let Some((row, locked)) = identity.and_then(|id| snapshot.attachment(id)) else { return; };
        if action == Action::Preview && !can_preview(row) { return; }
        let Some(target) = Target::capture(row, locked) else { return; };
        if action != Action::Save {
            self.queue(action, target, None, out);
            return;
        }
        let Some(mime_type) = target.mime_type.as_ref() else {
            fail(out, action, identity, Failure::ContentUnavailable);
            return;
        };
        let generic = is_default_mime_type(mime_type);
        let extension = generic.then(|| viewer_extension(target.filename.as_deref())).flatten();
        if let Some(extension) = extension {
            let command = Command::LookupPickerMime { extension: extension.into_owned() };
            self.start_picker(action, vec![target], PickerPhase::Mime, command, out);
        } else {
            let command = Command::PickDocument {
                filename: target.filename.clone(),
                mime_type: if generic { DEFAULT_ATTACHMENT_MIME_TYPE.into() } else { mime_type.clone() },
            };
            self.start_picker(action, vec![target], PickerPhase::Pick, command, out);
        }
    }

    fn start_picker(&mut self, action: Action, targets: Vec<Target>, phase: PickerPhase, command: Command, out: &mut Vec<Effect>) {
        let Some(ticket) = self.ticket() else {
            fail(out, action, targets.first().map(|t| t.identity), Failure::Exhausted);
            return;
        };
        self.picker = Some(Picker { ticket, issued: false, action, targets, phase, command: Some(command.clone()) });
        out.push(Effect::Request { ticket, operation: ticket, command });
    }

    fn complete_picker(&mut self, context: &ReaderContext<'_>, mut picker: Picker, result: Result, out: &mut Vec<Effect>) {
        let identity = (picker.action == Action::Save).then(|| picker.targets[0].identity);
        let previous = picker.ticket;
        match (&picker.phase, result) {
            (PickerPhase::Mime, Result::Mime { platform, catalog }) => {
                if !context.active || !self.ready(context).is_some_and(|s| picker_valid(&picker, s)) {
                    fail(out, picker.action, identity, Failure::SelectionChanged);
                } else {
                    let command = Command::PickDocument { filename: picker.targets[0].filename.clone(),
                        mime_type: infer_viewer_mime_type(platform.as_deref(), || catalog.as_deref()).into() };
                    self.start_picker(picker.action, picker.targets, PickerPhase::Pick, command, out);
                }
            }
            (PickerPhase::Pick, Result::Picked(None)) => {}
            (PickerPhase::Pick, Result::Picked(Some(destination))) => {
                if matches!((picker.action, destination),
                    (Action::Save, Destination::Document(_)) | (Action::SaveAll, Destination::Directory(_)))
                {
                    picker.phase = PickerPhase::AwaitMetadata(destination);
                    picker.issued = false;
                    picker.command = None;
                    self.picker = Some(picker);
                    return;
                }
                fail(out, picker.action, identity, Failure::DestinationUnavailable);
            }
            (PickerPhase::Mime | PickerPhase::Pick, Result::Failed(failure)) => fail(out, picker.action, identity, failure),
            _ => { self.picker = Some(picker); return; }
        }
        out.push(Effect::Retire(previous));
    }

    fn resume_picker(&mut self, context: &ReaderContext<'_>, out: &mut Vec<Effect>) {
        let Some(picker) = self.picker.take_if(|p| matches!(p.phase, PickerPhase::AwaitMetadata(_))) else { return; };
        let PickerPhase::AwaitMetadata(destination) = picker.phase else { unreachable!() };
        if matches!(context.metadata, Metadata::Loading) || !context.active {
            self.picker = Some(picker);
            return;
        }
        if let Some(targets) = self.ready(context).and_then(|s| rebind_picker(&picker, s)) {
            for target in targets {
                self.queue(picker.action, target, Some(destination), out);
            }
        } else {
            fail(out, picker.action, picker.targets.first().map(|t| t.identity), Failure::SelectionChanged);
        }
        // Destination grant belongs to the save transaction, not the SAF phase.
        out.push(Effect::Retire(picker.ticket));
    }

    fn queue(&mut self, action: Action, target: Target, destination: Option<Destination>, out: &mut Vec<Effect>) {
        let Some(ticket) = self.ticket() else {
            fail(out, action, Some(target.identity), Failure::Exhausted);
            return;
        };
        if let Some(destination) = destination {
            out.push(Effect::BindDestination { operation: ticket, destination });
        }
        self.jobs.push(Job { operation: ticket, ticket, action, target, destination, command: None, issued: false, phase: Phase::Queued });
    }

    fn pump(&mut self, snapshot: &ReaderAttachmentSnapshot, out: &mut Vec<Effect>) {
        if self.jobs.iter().any(|job| matches!(job.phase, Phase::Probe | Phase::Download)) { return; }
        let Some(job) = self.jobs.iter_mut().find(|job| matches!(job.phase, Phase::Queued)) else { return; };
        let Some(row) = live_job(job, snapshot) else { return; };
        job.phase = Phase::Probe;
        let command = Command::CheckContent {
            source: job.target.source, part: job.target.part, was_downloaded: row.downloaded,
        };
        job.command = Some(command.clone());
        out.push(Effect::Request { ticket: job.ticket, operation: job.operation, command });
    }

    fn complete_job(&mut self, mut job: Job, result: Result, out: &mut Vec<Effect>) {
        let old = job.ticket;
        let operation = job.operation;
        match (&job.phase, result) {
            (Phase::Probe, Result::ContentPresent(true)) => self.consume(job, out),
            (Phase::Probe, Result::ContentPresent(false)) => {
                if job.action == Action::Preview {
                    fail(out, job.action, Some(job.target.identity), Failure::PreviewFailed);
                } else if let Some(part) = job.target.part {
                    let total_bytes = job.target.size;
                    if let Some(ticket) = self.advance(job, Phase::Download, Command::Download { part, total_bytes }, out) {
                        out.insert(out.len() - 1, Effect::OpenProgress { ticket, total_bytes });
                    }
                } else {
                    fail(out, job.action, Some(job.target.identity), Failure::ContentUnavailable);
                }
            }
            (Phase::Download, Result::Downloaded) => {
                out.push(Effect::CloseProgress { ticket: old });
                out.push(Effect::RefreshThumbnail { operation, identity: job.target.identity });
                self.consume(job, out);
            }
            (Phase::PrepareViewer, Result::ViewerPrepared { file, platform, catalog }) => {
                let inferred = infer_viewer_mime_type(platform.as_deref(), || catalog.as_deref());
                let mimes = viewer_mime_candidates(job.target.mime_type.as_deref(), inferred)
                    .into_iter().flatten().map(String::from).collect::<Vec<_>>();
                self.resolve(job, file, mimes, 0, out);
            }
            (Phase::ResolveViewer { file, mimes, index }, Result::ViewerResolved(found)) => {
                let (file, index) = (*file, *index);
                if found || index + 1 == mimes.len() {
                    let command = Command::LaunchViewer { file, mime_type: mimes[index].clone() };
                    self.advance(job, Phase::Consume, command, out);
                } else {
                    let Phase::ResolveViewer { mimes, .. } = core::mem::replace(&mut job.phase, Phase::Consume)
                        else { unreachable!() };
                    self.resolve(job, file, mimes, index + 1, out);
                }
            }
            (Phase::Consume, Result::Finished) => {}
            (_, Result::Failed(failure)) => {
                if matches!(job.phase, Phase::Download) { out.push(Effect::CloseProgress { ticket: old }); }
                fail(out, job.action, Some(job.target.identity), failure);
            }
            _ => { self.jobs.push(job); return; }
        }
        out.push(Effect::Retire(old));
        if !self.jobs.iter().any(|job| job.operation == operation) {
            out.push(Effect::FinishOperation(operation));
        }
    }

    fn consume(&mut self, job: Job, out: &mut Vec<Effect>) {
        let source = job.target.source;
        let command = match job.action {
            Action::Open => {
                if job.target.mime_type.is_none() { return; }
                let extension = viewer_extension(job.target.filename.as_deref()).map(|s| s.into_owned());
                let filename = job.target.filename.clone();
                self.advance(job, Phase::PrepareViewer, Command::PrepareViewer { source, filename, extension }, out);
                return;
            }
            Action::Preview => Command::LoadPreview { source },
            Action::Save | Action::SaveAll => match job.destination {
                Some(Destination::Document(destination)) => Command::CopyToDocument { source, destination },
                Some(Destination::Directory(destination)) => {
                    let (Some(filename), Some(mime_type)) = (job.target.filename.clone(), job.target.mime_type.clone()) else {
                        fail(out, job.action, Some(job.target.identity), Failure::SaveFailed);
                        return;
                    };
                    Command::CopyToDirectory { source, destination, filename, mime_type }
                }
                None => {
                    fail(out, job.action, Some(job.target.identity), Failure::DestinationUnavailable);
                    return;
                }
            },
        };
        self.advance(job, Phase::Consume, command, out);
    }

    fn resolve(&mut self, job: Job, file: ViewerFile, mimes: Vec<String>, index: usize, out: &mut Vec<Effect>) {
        if let Some(mime_type) = mimes.get(index) {
            let command = Command::ResolveViewer { file, mime_type: mime_type.clone() };
            self.advance(job, Phase::ResolveViewer { file, mimes, index }, command, out);
        }
    }

    fn advance(&mut self, mut job: Job, phase: Phase, command: Command, out: &mut Vec<Effect>) -> Option<Ticket> {
        let Some(ticket) = self.ticket() else {
            fail(out, job.action, Some(job.target.identity), Failure::Exhausted);
            return None;
        };
        job.ticket = ticket;
        job.phase = phase;
        job.issued = false;
        job.command = Some(command.clone());
        let operation = job.operation;
        self.jobs.push(job);
        out.push(Effect::Request { ticket, operation, command });
        Some(ticket)
    }
}

fn retire_job(job: &Job, out: &mut Vec<Effect>) {
    if matches!(job.phase, Phase::Download) { out.push(Effect::CloseProgress { ticket: job.ticket }); }
    out.push(Effect::Retire(job.ticket));
    out.push(Effect::FinishOperation(job.operation));
}

fn fail(out: &mut Vec<Effect>, action: Action, identity: Option<u64>, failure: Failure) {
    out.push(Effect::Failed { action, identity, failure });
}

fn picker_valid(picker: &Picker, snapshot: &ReaderAttachmentSnapshot) -> bool {
    picker.targets.iter().all(|target| target.current(snapshot).is_some())
        && (picker.action != Action::SaveAll || (
            snapshot.directory_targets().count() == picker.targets.len()
                && snapshot.directory_targets().all(|row| picker.targets.iter().any(|target| target.identity == row.identity))
        ))
}

// Prefer the original occurrence for a single save. If metadata was rebuilt
// during SAF, only a unique source may replace it. Bulk uses the exact
// authorized source/name/MIME set regardless of order.
fn rebind_picker(picker: &Picker, snapshot: &ReaderAttachmentSnapshot) -> Option<Vec<Target>> {
    if picker.action == Action::Save {
        let requested = picker.targets.first()?;
        if requested.current(snapshot).is_some() {
            return Some(vec![requested.clone()]);
        }
        let mut matches = snapshot.ordinary.iter().map(|row| (row, false))
            .chain(snapshot.extra.iter().map(|row| (row, true)))
            .filter(|(row, _)| row.source == Some(requested.source.0));
        let (row, locked) = matches.next()?;
        if matches.next().is_some() { return None; }
        let target = Target::capture(row, locked)?;
        target.current(snapshot)?;
        return Some(vec![target]);
    }

    let targets = snapshot.directory_targets().map(|row| Target::capture(row, false))
        .collect::<Option<Vec<_>>>()?;
    if targets.len() != picker.targets.len()
        || !targets.iter().all(|target| target.current(snapshot).is_some())
    {
        return None;
    }
    let mut old: Vec<_> = picker.targets.iter().collect();
    let mut current: Vec<_> = targets.iter().collect();
    old.sort_unstable_by_key(|target| target.source.0);
    current.sort_unstable_by_key(|target| target.source.0);
    if old.into_iter().zip(current).any(|(left, right)| left.source != right.source
        || left.filename != right.filename || left.mime_type != right.mime_type)
    {
        return None;
    }
    Some(targets)
}

fn can_preview(row: &ReaderAttachment) -> bool {
    row.card_kind() == super::presentation::AttachmentCardKind::Image
}

fn live_job<'a>(job: &Job, snapshot: &'a ReaderAttachmentSnapshot) -> Option<&'a ReaderAttachment> {
    job.target.current(snapshot).filter(|row| match job.action {
        Action::Preview => can_preview(row),
        Action::SaveAll => row.can_save_to_directory(),
        _ => true,
    })
}

/// Persisted identity is not a capability. Store this in the existing saved
/// picker state, alongside the platform's correlated request/destination.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PickerCheckpoint {
    pub message: String,
    pub selection: PickerSelection,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum PickerSelection {
    One { source_key: String },
    All { selection_sha256: [u8; 32] },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RestoreError { Busy, WaitingForMetadata, Unavailable, Exhausted }

impl ReaderSession {
    /// Save only an already claimed platform picker (never replay its launch).
    /// `source_key` obtains the canonical content-URI identity from an
    /// authoritative registered source. `sha256` is the platform's standard
    /// SHA-256 service; the Rust reducer defines what goes into its digest.
    pub fn checkpoint_picker(
        &self,
        message: &str,
        mut source_key: impl FnMut(Source) -> Option<String>,
        sha256: impl FnOnce(&[u8]) -> [u8; 32],
    ) -> Option<PickerCheckpoint> {
        let picker = self.picker.as_ref()?;
        if !matches!(picker.phase, PickerPhase::AwaitMetadata(_))
            && !(matches!(picker.phase, PickerPhase::Pick) && picker.issued)
        {
            return None;
        }
        let selection = match picker.action {
            Action::Save => PickerSelection::One { source_key: source_key(picker.targets.first()?.source).filter(|key| is_content_key(key))? },
            Action::SaveAll => PickerSelection::All {
                selection_sha256: directory_digest(&picker.targets, &mut source_key, sha256)?,
            },
            _ => return None,
        };
        Some(PickerCheckpoint { message: message.into(), selection })
    }

    /// The authorized host must first correlate the outstanding platform picker
    /// with this saved checkpoint, and must bind it at most once in the new
    /// reader. Keep the pending result while this method reports Waiting, then
    /// return it as Complete on the new ticket. No picker or copy is replayed
    /// just by restoring. Legacy single URI or bulkSelectionV1 records can be
    /// represented directly by PickerSelection with the same SHA-256 encoding.
    pub fn restore_picker(
        &mut self,
        context: &ReaderContext<'_>,
        current_message: &str,
        checkpoint: &PickerCheckpoint,
        mut source_key: impl FnMut(Source) -> Option<String>,
        sha256: impl FnOnce(&[u8]) -> [u8; 32],
    ) -> core::result::Result<Ticket, RestoreError> {
        if !self.owns(context) || current_message != checkpoint.message {
            return Err(RestoreError::Unavailable);
        }
        if self.picker.is_some() { return Err(RestoreError::Busy); }
        let snapshot = self.ready(context).ok_or(if matches!(context.metadata, Metadata::Loading) {
            RestoreError::WaitingForMetadata
        } else {
            RestoreError::Unavailable
        })?;
        let (action, targets) = match &checkpoint.selection {
            PickerSelection::One { source_key: key } => {
                if !is_content_key(key) { return Err(RestoreError::Unavailable); }
                let matches = snapshot.ordinary.iter().map(|row| (row, false))
                    .chain(snapshot.extra.iter().map(|row| (row, true)))
                    .filter(|(row, _)| row.source.and_then(|id| source_key(Source(id))).as_ref() == Some(key));
                let (row, locked) = picker_part(matches.take(2).map(|pair| (pair, false)))
                    .ok_or(RestoreError::Unavailable)?;
                let target = Target::capture(row, locked).ok_or(RestoreError::Unavailable)?;
                if target.current(snapshot).is_none() { return Err(RestoreError::Unavailable); }
                (Action::Save, vec![target])
            }
            PickerSelection::All { selection_sha256 } => {
                let targets: Option<Vec<_>> = snapshot.directory_targets().map(|row| Target::capture(row, false)).collect();
                let targets = targets.ok_or(RestoreError::Unavailable)?;
                if !targets.iter().all(|target| target.current(snapshot).is_some())
                    || directory_digest(&targets, &mut source_key, sha256).as_ref() != Some(selection_sha256)
                {
                    return Err(RestoreError::Unavailable);
                }
                (Action::SaveAll, targets)
            }
        };
        let ticket = self.ticket().ok_or(RestoreError::Exhausted)?;
        self.picker = Some(Picker { ticket, issued: true, action, targets, phase: PickerPhase::Pick, command: None });
        Ok(ticket)
    }
}

fn directory_digest(
    targets: &[Target],
    source_key: &mut impl FnMut(Source) -> Option<String>,
    sha256: impl FnOnce(&[u8]) -> [u8; 32],
) -> Option<[u8; 32]> {
    let mut ordered = targets.iter().map(|t| Some((
        source_key(t.source)?, t.filename.as_deref(), t.mime_type.as_deref(),
    ))).collect::<Option<Vec<_>>>()?;
    Some(sha256(&directory_selection(&mut ordered)?))
}

/// Input contains only source matches. A live host can still identify its
/// selected object. Restoration has no such proof and must reject ambiguity.
pub fn picker_part<T>(mut matches: impl Iterator<Item = (T, bool)>) -> Option<T> {
    let (first, live) = matches.next()?;
    if live { return Some(first); }
    let Some((second, live)) = matches.next() else { return Some(first) };
    if live { return Some(second); }
    matches.find_map(|(part, live)| live.then_some(part))
}

/// Canonical bulkSelectionV1 input. The platform retains the SHA-256
/// provider, destination grants and live attachment objects.
pub fn directory_selection<S: AsRef<str>>(
    ordered: &mut [(String, Option<S>, Option<S>)],
) -> Option<Vec<u8>> {
    if ordered.is_empty() || ordered.iter().any(|r| !is_content_key(&r.0)) { return None; }
    // Android String ordering is unsigned UTF-16 code units.
    ordered.sort_unstable_by(|a, b| a.0.encode_utf16().cmp(b.0.encode_utf16()));
    if ordered.windows(2).any(|pair| pair[0].0 == pair[1].0) { return None; }
    let mut bytes = Vec::new();
    for (key, name, mime) in ordered.iter() {
        for field in [Some(key.as_str()), name.as_ref().map(AsRef::as_ref), mime.as_ref().map(AsRef::as_ref)] {
            let length = field.map_or(Some(-1), |field| i32::try_from(field.len()).ok())?;
            bytes.try_reserve(4 + field.map_or(0, str::len)).ok()?;
            bytes.extend(length.to_be_bytes());
            if let Some(field) = field { bytes.extend(field.as_bytes()); }
        }
    }
    Some(bytes)
}

#[cfg(test)]
#[test]
fn picker_checkpoint_distinguishes_utf16_order_null_and_empty() {
    let mut rows = [
        (String::from("content:\u{e000}"), None, Some("")),
        (String::from("content:😀"), Some("é"), None),
    ];
    let bytes = directory_selection(&mut rows).unwrap();
    assert_eq!(rows[0].0, "content:😀");
    assert_eq!(&bytes[..4], &12_i32.to_be_bytes());
    assert_eq!(&bytes[16..20], &2_i32.to_be_bytes());
    assert_eq!(&bytes[22..26], &(-1_i32).to_be_bytes());
    assert_eq!(&bytes[bytes.len() - 4..], &0_i32.to_be_bytes());
    rows[0].0 = rows[1].0.clone();
    assert!(directory_selection(&mut rows).is_none());
    assert_eq!(picker_part([(1, false), (2, false)].into_iter()), None);
    assert_eq!(picker_part([(1, false), (2, false), (3, true)].into_iter()), Some(3));
}

fn is_content_key(key: &str) -> bool {
    key.split_once(':').is_some_and(|(scheme, _)| scheme == "content")
}

fn requires_foreground(command: Option<&Command>) -> bool {
    matches!(command, Some(Command::LaunchViewer { .. } | Command::LoadPreview { .. }))
}
