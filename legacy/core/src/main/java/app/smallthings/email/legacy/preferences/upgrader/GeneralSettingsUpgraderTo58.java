package app.smallthings.email.legacy.preferences.upgrader;


import java.util.Map;

import app.smallthings.email.legacy.preferences.SettingsUpgrader;
import app.smallthings.email.core.preference.AppTheme;


/**
 * Set <em>theme</em> to {@link AppTheme#FOLLOW_SYSTEM} if <em>theme</em> has the value {@link AppTheme#LIGHT}.
 */
public class GeneralSettingsUpgraderTo58 implements SettingsUpgrader {

    @Override
    public void upgrade(Map<String, Object> settings) {
        AppTheme theme = (AppTheme) settings.get("theme");
        if (theme == AppTheme.LIGHT) {
            settings.put("theme", AppTheme.FOLLOW_SYSTEM);
        }
    }
}
