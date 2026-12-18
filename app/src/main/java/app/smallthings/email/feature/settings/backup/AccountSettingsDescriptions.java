package app.smallthings.email.legacy.preferences;

import java.util.Map;
import java.util.TreeMap;
import app.smallthings.email.legacy.preferences.Settings.SettingsDescription;

class AccountSettingsDescriptions {
    static final Map<String, TreeMap<Integer, SettingsDescription<?>>> SETTINGS;
    static final Map<Integer, SettingsUpgrader> UPGRADERS;

    static {
        SETTINGS = Settings.descriptions(1);

        UPGRADERS = BackupPolicy.hooks(1);
    }

    static Map<String, Object> validate(int version, Map<String, String> importedSettings, boolean useDefaultValues) {
        return Settings.validate(version, SETTINGS, importedSettings, useDefaultValues);
    }
}
