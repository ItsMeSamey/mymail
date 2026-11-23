package app.smallthings.email.legacy.preferences.upgrader;


import java.util.Map;

import app.smallthings.email.legacy.preferences.SettingsUpgrader;


/**
 * Renames {@code hideSpecialAccounts} to {@code showUnifiedInbox}.
 */
public class GeneralSettingsUpgraderTo69 implements SettingsUpgrader {

    @Override
    public void upgrade(Map<String, Object> settings) {
        Boolean hideSpecialAccounts = (Boolean) settings.get("hideSpecialAccounts");
        boolean showUnifiedInbox = hideSpecialAccounts == null || !hideSpecialAccounts;
        settings.put("showUnifiedInbox", showUnifiedInbox);
    }
}
