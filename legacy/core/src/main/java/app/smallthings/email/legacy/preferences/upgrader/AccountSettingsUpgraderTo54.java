package app.smallthings.email.legacy.preferences.upgrader;


import java.util.Map;

import app.smallthings.email.legacy.preferences.SettingsUpgrader;


/**
 * Inserts folder selection entries with a value of "MANUAL"
 */
public class AccountSettingsUpgraderTo54 implements SettingsUpgrader {
    private static final String FOLDER_SELECTION_MANUAL = "MANUAL";

    @Override
    public void upgrade(Map<String, Object> settings) {
        settings.put("archiveFolderSelection", FOLDER_SELECTION_MANUAL);
        settings.put("draftsFolderSelection", FOLDER_SELECTION_MANUAL);
        settings.put("sentFolderSelection", FOLDER_SELECTION_MANUAL);
        settings.put("spamFolderSelection", FOLDER_SELECTION_MANUAL);
        settings.put("trashFolderSelection", FOLDER_SELECTION_MANUAL);
    }
}
