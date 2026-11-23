package app.smallthings.email.legacy.preferences.upgrader;


import java.util.Map;

import app.smallthings.email.legacy.preferences.SettingsUpgrader;
import app.smallthings.email.core.preference.AnimationPreference;


/**
 * Convert <em>animations</em> from boolean to {@link AnimationPreference} enum.
 *
 * {@code true} maps to {@link AnimationPreference#ON}, {@code false} maps to {@link AnimationPreference#OFF}.
 */
public class GeneralSettingsUpgraderTo111 implements SettingsUpgrader {

    @Override
    public void upgrade(Map<String, Object> settings) {
        Object animations = settings.get("animations");
        if (animations instanceof Boolean) {
            boolean value = (Boolean) animations;
            settings.put("animations", value ? AnimationPreference.ON : AnimationPreference.OFF);
        }
    }
}
