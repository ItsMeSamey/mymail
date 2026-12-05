//! Setup navigation and discovered authentication selection. The platform owns the
//! back stack, provider registrations, account staging and approval lifecycle.

#[repr(u8)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum Route {
    Discovery = 1,
    IncomingConfig,
    IncomingValidation,
    OutgoingConfig,
    OutgoingValidation,
    SpecialFolders,
    DisplayOptions,
    SyncOptions,
    CreateAccount,
}

#[derive(Clone, Copy)]
enum Action {
    Push(Route),
    After(Route, Route), // keep the named stack anchor, then push the destination
    Finish,
    Exit,
    Back,
}

impl Action {
    const fn wire(self) -> u8 {
        match self {
            Self::Push(to) => to as u8,
            Self::After(anchor, to) => ((anchor as u8) << 4) | to as u8,
            Self::Finish => 10,
            Self::Exit => 11,
            Self::Back => 12,
        }
    }
}

#[derive(Clone, Copy)]
enum Event {
    Start, DiscoveryResult, IncomingEdited, IncomingValidated, OutgoingEdited, OutgoingValidated,
    FoldersDetected, FoldersEdited, DisplayAccepted, SyncAccepted, AccountCreated, DiscoveryBack, ScreenBack,
}

const EVENTS: [Event; 13] = {
    use Event::*;
    [Start, DiscoveryResult, IncomingEdited, IncomingValidated, OutgoingEdited, OutgoingValidated,
     FoldersDetected, FoldersEdited, DisplayAccepted, SyncAccepted, AccountCreated, DiscoveryBack, ScreenBack]
};

struct Setup {
    automatic: bool,
    special_folders: bool,
}

impl Setup {
    const fn transition(&self, event: Event) -> Action {
        use Action::{After, Back, Exit, Finish, Push};
        use Event::*;
        use Route::*;
        let config = if self.automatic { Discovery } else { OutgoingConfig };
        match event {
            Start => Push(if self.automatic { IncomingValidation } else { Discovery }),
            DiscoveryResult => Push(if self.automatic { IncomingValidation } else { IncomingConfig }),
            IncomingEdited => Push(IncomingValidation),
            IncomingValidated if self.automatic => After(Discovery, OutgoingValidation),
            IncomingValidated => After(IncomingConfig, OutgoingConfig),
            OutgoingEdited => Push(OutgoingValidation),
            OutgoingValidated => After(config, if self.special_folders { SpecialFolders } else { DisplayOptions }),
            FoldersDetected => After(config, DisplayOptions),
            FoldersEdited => After(SpecialFolders, DisplayOptions),
            DisplayAccepted => Push(SyncOptions),
            SyncAccepted => Push(CreateAccount),
            AccountCreated => Finish,
            DiscoveryBack => Exit,
            ScreenBack => Back,
        }
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Authentication {
    Unusable,
    Preserve,
    StripOAuth,
}

// The adapter supplies advertised methods (bit 0 = password, bit 1 = OAuth)
// and whether the exact server has an OAuth registration (bit 2).
const fn authentication(facts: usize) -> Authentication {
    let password = facts & 1 != 0;
    let oauth = facts & 2 != 0;
    let registered = facts & 4 != 0;
    match (password, oauth, registered) {
        (false, false, _) | (false, true, false) => Authentication::Unusable,
        (true, true, false) => Authentication::StripOAuth,
        _ => Authentication::Preserve,
    }
}

const fn provider_plan(incoming: usize, outgoing: usize) -> u8 {
    use Authentication::*;
    match (authentication(incoming), authentication(outgoing)) {
        (Unusable, _) | (_, Unusable) => 0,
        (Preserve, Preserve) => 1,
        (StripOAuth, Preserve) => 2,
        (Preserve, StripOAuth) => 3,
        (StripOAuth, StripOAuth) => 4,
    }
}

const ROUTE_BYTES: usize = 4 * EVENTS.len();
const fn policy() -> [u8; ROUTE_BYTES + 64] {
    let mut bytes = [0; ROUTE_BYTES + 64];
    let mut mode = 0;
    while mode < 4 {
        let setup = Setup { automatic: mode & 1 != 0, special_folders: mode & 2 != 0 };
        let mut event = 0;
        while event < EVENTS.len() {
            bytes[mode * EVENTS.len() + event] = setup.transition(EVENTS[event]).wire();
            event += 1;
        }
        mode += 1;
    }
    let mut pair = 0;
    while pair < 64 {
        bytes[ROUTE_BYTES + pair] = provider_plan(pair / 8, pair % 8);
        pair += 1;
    }
    bytes
}

static POLICY: [u8; ROUTE_BYTES + 64] = policy();

// Copy the immutable plan once per class loader. User data never crosses JNI.
#[no_mangle]
pub extern "C" fn mail_account_setup_policy_v1() -> *const u8 {
    POLICY.as_ptr()
}

#[no_mangle]
pub extern "C" fn mail_account_setup_policy_size_v1() -> usize {
    POLICY.len()
}
