//! Localizable notification label projections. Variants identify resources and
//! carry the original format parameters; the platform resolves them in its
//! current locale. No translated strings or platform resource IDs live here.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NotificationLabel<'a> {
    Literal(&'a str),
    /// Pass count as both the plural quantity and its format argument.
    NewMessages(i32),
    AdditionalMessages {
        count: i32,
        account: &'a str,
    },
    AuthenticationErrorTitle,
    AuthenticationErrorBody {
        account: &'a str,
    },
    CertificateErrorTitle {
        account: &'a str,
    },
    CertificateErrorPublicTitle,
    CertificateErrorBody,
    NotifyErrorTitle,
    NotifyErrorText,
    SendFailedTitle,
    OutboxDeliveryTitle,
    OutboxDeliveryPaused,
    OutboxDeliveryBusy,
    OutboxDeliveryUnconfirmed,
    OutboxDeliveryAccepted,
    OutboxDeliveryCleanup,
    SendingMailTitle,
    SendingMailTicker {
        account: &'a str,
    },
    CheckingMailTitle,
    CheckingMailTicker {
        account: &'a str,
        folder: &'a str,
    },
    /// Display account, the localized checking-mail separator, then folder.
    CheckingMailBody {
        account: &'a str,
        folder: &'a str,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChannelLabels {
    Push,
    Messages,
    Miscellaneous,
}

/// Both public lock-screen and private inbox titles use this count-only
/// label. The caller still owns whether either surface is shown.
pub const fn new_mail_title(count: i32) -> NotificationLabel<'static> {
    NotificationLabel::NewMessages(count)
}

pub const fn inbox_summary_text(additional_count: i32, account: &str) -> NotificationLabel<'_> {
    if additional_count > 0 {
        NotificationLabel::AdditionalMessages {
            count: additional_count,
            account,
        }
    } else {
        NotificationLabel::Literal(account)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ErrorLabels<'a> {
    pub title: NotificationLabel<'a>,
    pub body: NotificationLabel<'a>,
    pub public_title: NotificationLabel<'static>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ServerError {
    Authentication,
    Certificate,
}

pub const fn server_error_labels(error: ServerError, account: &str) -> ErrorLabels<'_> {
    use NotificationLabel::*;

    match error {
        ServerError::Authentication => ErrorLabels {
            title: AuthenticationErrorTitle,
            body: AuthenticationErrorBody { account },
            public_title: AuthenticationErrorTitle,
        },
        ServerError::Certificate => ErrorLabels {
            title: CertificateErrorTitle { account },
            body: CertificateErrorBody,
            public_title: CertificateErrorPublicTitle,
        },
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OutboxDeliveryStatus {
    PausedForDelete,
    Sending,
    Unconfirmed,
    Accepted,
    AcceptedDiscardPending,
}

pub const fn outbox_delivery_label(status: OutboxDeliveryStatus) -> NotificationLabel<'static> {
    use NotificationLabel::*;

    match status {
        OutboxDeliveryStatus::PausedForDelete => OutboxDeliveryPaused,
        OutboxDeliveryStatus::Sending => OutboxDeliveryBusy,
        OutboxDeliveryStatus::Unconfirmed => OutboxDeliveryUnconfirmed,
        OutboxDeliveryStatus::Accepted => OutboxDeliveryAccepted,
        OutboxDeliveryStatus::AcceptedDiscardPending => OutboxDeliveryCleanup,
    }
}

pub const fn send_failure_labels(
    outbox_status: Option<OutboxDeliveryStatus>,
    root_cause_message: Option<&str>,
) -> ErrorLabels<'_> {
    use NotificationLabel::*;

    let (title, body): (NotificationLabel<'static>, NotificationLabel<'_>) = match outbox_status {
        Some(status) => (OutboxDeliveryTitle, outbox_delivery_label(status)),
        None => (
            SendFailedTitle,
            Literal(match root_cause_message {
                Some(message) => message,
                None => "",
            }),
        ),
    };

    ErrorLabels {
        title,
        body,
        public_title: title,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SyncLabels<'a> {
    pub title: NotificationLabel<'static>,
    pub ticker: Option<NotificationLabel<'a>>,
    pub body: NotificationLabel<'a>,
}

pub const fn sending_mail_labels(account: &str) -> SyncLabels<'_> {
    use NotificationLabel::*;

    SyncLabels {
        title: SendingMailTitle,
        ticker: Some(SendingMailTicker { account }),
        body: Literal(account),
    }
}

pub const fn checking_mail_labels<'a>(account: &'a str, folder: Option<&'a str>) -> SyncLabels<'a> {
    use NotificationLabel::*;

    let (ticker, body) = match folder {
        Some(folder) => (
            Some(CheckingMailTicker { account, folder }),
            CheckingMailBody { account, folder },
        ),
        None => (None, Literal(account)),
    };
    SyncLabels {
        title: CheckingMailTitle,
        ticker,
        body,
    }
}
