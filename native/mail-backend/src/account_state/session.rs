//! Account settings route lifetime, ported from NativeAccountSettings.kt and
//! DurableEffectQueue.kt. The route owns this state across host recreation.
//! Platform jobs, bindings and effect handlers remain with the adapter.
use alloc::collections::VecDeque;

/// Adapter-issued identity of a logical route/editor instance. Allocate a fresh
/// value on replacement, and retain it on host recreation. Never reuse a value
/// while callbacks from its previous owner can still arrive.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct InstanceId(pub u64);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct Ticket {
    owner: InstanceId,
    sequence: u64,
}

/// Tokens carry the instance that issued them.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct HostId(Ticket);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CollectionId(Ticket);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DeliveryId(Ticket);

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Delivery<Effect> {
    pub id: DeliveryId,
    pub effect: Effect,
}

/// State and durable foreground effects for a retained navigation entry.
/// Hosts are replaceable; only retiring the entry abandons pending effects.
pub struct SettingsSession<State, Effect> {
    state: State,
    owner: InstanceId,
    next_id: u64,
    retired: bool,
    host: Option<HostId>,
    collection: Option<CollectionId>,
    effects: VecDeque<Effect>,
    delivering: Option<DeliveryId>,
}

impl<State, Effect> SettingsSession<State, Effect> {
    pub fn new(owner: InstanceId, state: State) -> Self {
        Self {
            state,
            owner,
            next_id: 0,
            retired: false,
            host: None,
            collection: None,
            effects: VecDeque::new(),
            delivering: None,
        }
    }

    fn issue_id(&mut self) -> Option<Ticket> {
        self.next_id = self.next_id.checked_add(1)?;
        Some(Ticket { owner: self.owner, sequence: self.next_id })
    }

    /// Initial synchronous bind, before foreground collection starts.
    pub fn state(&self) -> &State {
        &self.state
    }

    pub fn update(&mut self, update: impl FnOnce(&mut State)) -> bool {
        if self.retired {
            return false;
        }
        update(&mut self.state);
        true
    }

    /// Replacing an attached host invalidates its collectors, but not its route state.
    pub fn attach(&mut self) -> Option<HostId> {
        if self.retired {
            return None;
        }
        let host = HostId(self.issue_id()?);
        self.host = Some(host);
        self.collection = None;
        Some(host)
    }

    pub fn detach(&mut self, host: HostId) {
        if self.host == Some(host) {
            self.host = None;
            self.collection = None;
        }
    }

    /// Publish this permit before starting callbacks; the first callback may detach.
    pub fn start(&mut self, host: HostId) -> Option<CollectionId> {
        if self.host != Some(host) {
            return None;
        }
        if self.collection.is_none() {
            self.collection = Some(CollectionId(self.issue_id()?));
        }
        self.collection
    }

    pub fn stop(&mut self, collection: CollectionId) {
        if self.collection == Some(collection) {
            self.collection = None;
        }
    }

    /// A cancelled collector cannot bind an obsolete state after stop or replacement.
    pub fn visible_state(&self, collection: CollectionId) -> Option<&State> {
        (self.collection == Some(collection)).then_some(&self.state)
    }

    pub fn enqueue(&mut self, effect: Effect) -> bool {
        if self.retired {
            return false;
        }
        self.effects.push_back(effect);
        true
    }

    /// Return the next effect for synchronous handling, retaining it until acknowledged.
    /// While a handler is executing, a reentrant host cannot acquire the head.
    pub fn begin_delivery(&mut self, collection: CollectionId) -> Option<Delivery<Effect>>
    where
        Effect: Clone,
    {
        if self.collection != Some(collection) || self.delivering.is_some() {
            return None;
        }
        let effect = self.effects.front()?.clone();
        let id = DeliveryId(self.issue_id()?);
        self.delivering = Some(id);
        Some(Delivery { id, effect })
    }

    /// A normal return acknowledges even if handling synchronously stopped or detached
    /// the host. Failure leaves the same head queued for a future collection.
    pub fn finish_delivery(&mut self, id: DeliveryId, handled: bool) -> bool {
        if self.delivering != Some(id) {
            return false;
        }
        self.delivering = None;
        if handled {
            self.effects.pop_front();
        }
        true
    }

    pub fn retire(&mut self) {
        self.retired = true;
        self.host = None;
        self.collection = None;
        self.delivering = None;
        self.effects.clear();
    }
}

/// One retained editor draft; IDs are scoped to their editor session.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DraftId(Ticket);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PickerId(Ticket);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SaveId(Ticket);

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ImageError {
    PickerUnavailable,
    SaveFailed,
}

/// The host carries the platform-specific document reference as an opaque value.
pub enum PickedImage<Image> {
    Selected(Image),
    Cancelled,
    PickerUnavailable,
}

pub struct AvatarDraft<Draft, Image> {
    id: DraftId,
    data: Draft,
    image: Option<ImageDraft<Image>>,
    saving: Option<SaveId>,
    save_failed: bool,
}

pub struct ImageDraft<Image> {
    pub selected_image: Option<Image>,
    pub awaiting_image: bool,
    pub error: Option<ImageError>,
}

impl<Draft, Image> AvatarDraft<Draft, Image> {
    pub fn id(&self) -> DraftId {
        self.id
    }

    pub fn data(&self) -> &Draft {
        &self.data
    }

    pub fn image(&self) -> Option<&ImageDraft<Image>> {
        self.image.as_ref()
    }

    pub fn saving(&self) -> bool {
        self.saving.is_some()
    }

    pub fn save_failed(&self) -> bool {
        self.save_failed
    }
}

/// Adapter effect. The adapter submits the command to its existing owner and
/// reports completion using this attempt's ID, not the currently shown editor.
pub struct SaveRequest<Command> {
    pub id: SaveId,
    pub command: Command,
}

/// Port of DefaultAccountAvatarEditor.kt's AvatarEditorSession. Window recreation
/// leaves this object untouched. The adapter owns active-window admission, account
/// identity revalidation, hydration, and launching and persisting documents.
pub struct AvatarEditorSession<Target, Draft, Image> {
    owner: InstanceId,
    next_id: u64,
    retired: bool,
    requested: Option<Target>,
    draft: Option<AvatarDraft<Draft, Image>>,
    picker: Option<(PickerId, DraftId)>,
    save_revision: u64,
}

impl<Target, Draft, Image> AvatarEditorSession<Target, Draft, Image> {
    pub fn new(owner: InstanceId) -> Self {
        Self {
            owner,
            next_id: 0,
            retired: false,
            requested: None,
            draft: None,
            picker: None,
            save_revision: 0,
        }
    }

    fn issue_id(&mut self) -> Option<Ticket> {
        self.next_id = self.next_id.checked_add(1)?;
        Some(Ticket { owner: self.owner, sequence: self.next_id })
    }

    pub fn requested(&self) -> Option<&Target> {
        self.requested.as_ref()
    }

    pub fn request(&mut self, target: Target) -> bool {
        if self.retired || self.draft.is_some() {
            return false;
        }
        self.requested = Some(target);
        true
    }

    pub fn draft(&self) -> Option<&AvatarDraft<Draft, Image>> {
        self.draft.as_ref()
    }

    /// Stage a draft once the requested target and account profile can be resolved.
    /// Keep the original avatar inside `data`; choosing an image only changes its preview.
    pub fn stage(&mut self, data: Draft, is_image: bool) -> Option<DraftId> {
        if self.requested.is_none() || self.draft.is_some() {
            return None;
        }
        let id = DraftId(self.issue_id()?);
        self.draft = Some(AvatarDraft {
            id,
            data,
            image: is_image.then_some(ImageDraft {
                selected_image: None,
                awaiting_image: false,
                error: None,
            }),
            saving: None,
            save_failed: false,
        });
        Some(id)
    }

    pub fn edit(&mut self, id: DraftId, edit: impl FnOnce(&mut Draft)) -> bool {
        let Some(draft) = self.draft.as_mut().filter(|draft| draft.id == id && !draft.saving()) else {
            return false;
        };
        edit(&mut draft.data);
        true
    }

    /// User cancellation is blocked during save. A separate invalidation path is
    /// used when the profile disappears or the account owner retires the route.
    pub fn cancel(&mut self, id: DraftId) -> bool {
        if !self.draft.as_ref().is_some_and(|draft| draft.id == id && !draft.saving()) {
            return false;
        }
        self.invalidate_draft();
        true
    }

    pub fn invalidate_draft(&mut self) {
        self.requested = None;
        self.draft = None;
        // Do not release the picker slot: the outstanding platform request must
        // return before another draft can use that same registration.
    }

    pub fn begin_image_selection(&mut self, id: DraftId) -> Option<PickerId> {
        let draft = self.draft.as_ref()?;
        if draft.id != id || draft.saving() || draft.image.is_none() || self.picker.is_some() {
            return None;
        }
        let picker = PickerId(self.issue_id()?);
        let image = self.draft.as_mut()?.image.as_mut()?;
        image.awaiting_image = true;
        if image.error == Some(ImageError::PickerUnavailable) {
            image.error = None;
        }
        self.picker = Some((picker, id));
        Some(picker)
    }

    /// Returns whether the visible draft changed. An obsolete result releases its
    /// own pending slot but cannot update a replacement draft or consume its slot.
    pub fn finish_image_selection(&mut self, id: PickerId, result: PickedImage<Image>) -> bool {
        let Some((picker, draft_id)) = self.picker else {
            return false;
        };
        if picker != id {
            return false;
        }
        self.picker = None;
        let Some(image) = self.draft.as_mut()
            .filter(|draft| draft.id == draft_id)
            .and_then(|draft| draft.image.as_mut())
        else {
            return false;
        };
        image.awaiting_image = false;
        match result {
            PickedImage::Selected(image_ref) => {
                image.selected_image = Some(image_ref);
                image.error = None;
            }
            PickedImage::Cancelled => {}
            PickedImage::PickerUnavailable => image.error = Some(ImageError::PickerUnavailable),
        }
        true
    }

    /// `command` converts the admitted draft to the current domain command,
    /// including monogram validation; None means the editor is not ready to save.
    pub fn begin_save<Command>(
        &mut self,
        id: DraftId,
        command: impl FnOnce(&Draft, Option<&Image>) -> Option<Command>,
    ) -> Option<SaveRequest<Command>> {
        let draft = self.draft.as_ref()?;
        if draft.id != id || draft.saving() {
            return None;
        }
        let picked = match &draft.image {
            Some(image) if !image.awaiting_image => Some(image.selected_image.as_ref()?),
            Some(_) => return None,
            None => None,
        };
        let command = command(&draft.data, picked)?;
        let id = SaveId(self.issue_id()?);
        let draft = self.draft.as_mut()?;
        draft.saving = Some(id);
        draft.save_failed = false;
        if let Some(image) = &mut draft.image {
            image.error = None;
        }
        Some(SaveRequest { id, command })
    }

    pub fn save_revision(&self) -> u64 {
        self.save_revision
    }

    pub fn finish_save(&mut self, id: SaveId, saved: bool) -> bool {
        let Some(draft) = self.draft.as_mut().filter(|draft| draft.saving == Some(id)) else {
            return false;
        };
        if saved {
            self.invalidate_draft();
        } else {
            draft.saving = None;
            draft.save_failed = true;
            if let Some(image) = &mut draft.image {
                image.error = Some(ImageError::SaveFailed);
            }
        }
        // IDs never repeat during the route, so completed attempts also provide
        // a monotonic revision for rebinding after a background completion.
        self.save_revision = id.0.sequence;
        true
    }

    pub fn retire(&mut self) {
        self.retired = true;
        self.invalidate_draft();
        self.picker = None;
    }
}
