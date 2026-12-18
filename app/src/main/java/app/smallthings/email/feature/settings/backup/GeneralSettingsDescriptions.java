package app.smallthings.email.legacy.preferences;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.legacy.preferences.Settings.SettingsDescription;
import app.smallthings.email.core.preference.GeneralSettingsManager;
import app.smallthings.email.core.preference.storage.Storage;

class GeneralSettingsDescriptions {
    static final Map<String, TreeMap<Integer, SettingsDescription<?>>> SETTINGS;
    private static final Map<Integer, SettingsUpgrader> UPGRADERS;

    private static final GeneralSettingsManager generalSettingManager = DI.get(GeneralSettingsManager.class);

    static {
        SETTINGS = Settings.descriptions(0);

        UPGRADERS = BackupPolicy.hooks(0);
    }

    static Map<String, Object> validate(int version, Map<String, String> importedSettings) {
        return Settings.validate(version, SETTINGS, importedSettings, false);
    }

    public static Map<String, Object> upgrade(int version, Map<String, Object> validatedSettings) {
        return SettingsUpgradeHelper.upgrade(version, UPGRADERS, SETTINGS, validatedSettings, generalSettingManager);
    }

    public static Map<String, String> convert(Map<String, Object> settings) {
        return Settings.convert(settings, SETTINGS);
    }

    static Map<String, String> getGlobalSettings(Storage storage) {
        Map<String, String> result = new HashMap<>();
        for (String key : SETTINGS.keySet()) {
            String value = storage.getStringOrNull(key);
            if (value != null) {
                result.put(key, value);
            }
        }
        return result;
    }
}
