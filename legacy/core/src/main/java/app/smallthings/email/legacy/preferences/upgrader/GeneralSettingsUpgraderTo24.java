package app.smallthings.email.legacy.preferences.upgrader;


import java.util.Map;

import app.smallthings.email.legacy.preferences.SettingsUpgrader;
import app.smallthings.email.core.preference.AppTheme;
import app.smallthings.email.core.preference.SubTheme;


/**
 * Set <em>messageViewTheme</em> to {@link SubTheme#USE_GLOBAL} if <em>messageViewTheme</em> has the same value as
 * <em>theme</em>.
 */
public class GeneralSettingsUpgraderTo24 implements SettingsUpgrader {

    @Override
    public void upgrade(Map<String, Object> settings) {
        AppTheme messageViewTheme = (AppTheme) settings.get("messageViewTheme");
        if (messageViewTheme == null) {
            return;
        }

        AppTheme theme = (AppTheme) settings.get("theme");
        SubTheme upgradedTheme = theme == messageViewTheme
                ? SubTheme.USE_GLOBAL
                : SubTheme.valueOf(messageViewTheme.name());
        settings.put("messageViewTheme", upgradedTheme);
    }
}
