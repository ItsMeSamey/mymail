//! Account deep-link registration and single-choice page options.
//! Hosts retain typed resource lookup, lifecycle, current account and intents.
use super::super::{controls::fixed_options, navigation::{
    AccountSettingsRoute as Route, ForwardDestination, MountedPage, RouteTarget,
}};
use alloc::string::String;
use core::fmt::Write;

// Registration order differs from the public route declaration order.
const ORDER: &[Route] = &[
    Route::GeneralSettings, Route::ReadingMailSettings, Route::SyncAndNotificationSettings,
    Route::FetchingMailSettings, Route::SendingMailSettings, Route::AdvancedFetchingMailSettings,
    Route::SearchSettings, Route::CompositionSettings, Route::ManageIdentities,
];

pub(super) fn routes(out: &mut String) -> core::fmt::Result {
    for route in ORDER {
        let target = match route.target() {
            RouteTarget::Mount(MountedPage::General) => "general",
            RouteTarget::Mount(MountedPage::ReadingMail) => "reading",
            RouteTarget::Mount(MountedPage::Search) => "search",
            RouteTarget::Forward(ForwardDestination::AccountOverview) => "overview",
            RouteTarget::Forward(ForwardDestination::Composition) => "compose",
            RouteTarget::Forward(ForwardDestination::ManageIdentities) => "identities",
        };
        writeln!(out, "{}\t{target}", route.base_path())?;
    }
    Ok(())
}

pub(super) fn choices(out: &mut String) -> Option<()> {
    // The dedicated reading page puts ALWAYS second, unlike the overview.
    let pictures = fixed_options("show_pictures_enum")?;
    for key in ["NEVER", "ALWAYS", "ONLY_FROM_CONTACTS"] {
        let row = pictures.iter().find(|item| item.value == key)?;
        writeln!(out, "reading\t{}\t{}", row.value, row.label).ok()?;
    }
    for row in fixed_options("account_remote_search_num_results")? {
        writeln!(out, "search\t{}\t{}", row.value, row.label).ok()?;
    }
    Some(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registration_and_picker_order_are_stable() {
        let mut data = String::new();
        routes(&mut data).unwrap();
        assert_eq!(ORDER.len(), Route::ALL.len());
        for route in Route::ALL { assert!(ORDER.contains(route)); }
        assert!(data.lines().map(|row| row.split_once('\t').unwrap().1).eq([
            "general", "reading", "overview", "overview", "overview", "overview", "search", "compose", "identities",
        ]));
        data.clear();
        choices(&mut data).unwrap();
        assert!(data.lines().map(|row| row.split('\t').nth(1).unwrap()).eq([
            "NEVER", "ALWAYS", "ONLY_FROM_CONTACTS", "10", "25", "50", "100", "250", "500", "1000", "0",
        ]));
    }
}
