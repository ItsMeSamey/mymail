package app.smallthings.email.legacy.preferences;

import android.content.Context;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import app.smallthings.email.backend.MailNativeLibrary;
import app.smallthings.email.legacy.logging.Log;
import app.smallthings.email.android.R;
import app.smallthings.email.compat.legacy.di.DI;
import app.smallthings.email.core.android.account.AccountDefaultsProvider;
import app.smallthings.email.core.android.account.Expunge;
import app.smallthings.email.core.android.account.FolderMode;
import app.smallthings.email.core.android.account.MessageFormat;
import app.smallthings.email.core.android.account.QuoteStyle;
import app.smallthings.email.core.android.account.ShowPictures;
import app.smallthings.email.core.android.account.SortType;
import app.smallthings.email.core.common.action.SwipeAction;
import app.smallthings.email.core.common.mail.MailboxNative;
import app.smallthings.email.core.common.notification.NotificationActionTokens;
import app.smallthings.email.core.preference.AnimationPreference;
import app.smallthings.email.core.preference.AppTheme;
import app.smallthings.email.core.preference.BackgroundOps;
import app.smallthings.email.core.preference.BodyContentType;
import app.smallthings.email.core.preference.LockScreenNotificationVisibility;
import app.smallthings.email.core.preference.NotificationQuickDelete;
import app.smallthings.email.core.preference.SplitViewMode;
import app.smallthings.email.core.preference.SubTheme;
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsKt;
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat;
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity;
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation;
import app.smallthings.email.core.preference.interaction.PostRemoveNavigation;
import app.smallthings.email.core.preference.interaction.ReaderReplyForwardMode;
import app.smallthings.email.core.preference.network.NetworkSettingsKt;
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto;
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection;
import app.smallthings.email.feature.notification.NotificationLight;
import app.smallthings.email.legacy.preferences.legacy.FolderClass;

/** Bind Rust backup schemas to the Android typed preference, resource and XML APIs.
 * Only the schema and selected wire tokens cross JNI, never the imported map.
 */
public class Settings {
    public static final int VERSION = 119;
    private static final String TAG = "Settings";

    private static native String catalogV1(int scope, int version);
    private static native long[] planV1(int[] revisions, int version, int target, boolean upgrade);
    static native String policyV1(int which);
    static native int[] projectV1(int op, int flags, int[] rows);
    static native int promptsV1(int incoming, int outgoing, int flags);
    static native boolean editV1(int version, BackupEdits port);
    private static native String tokenV1(int codec, String value);

    static Map<String, TreeMap<Integer, SettingsDescription<?>>> descriptions(int scope) {
        MailNativeLibrary.INSTANCE.load();
        String schema = Objects.requireNonNull(catalogV1(scope, VERSION));
        Map<String, TreeMap<Integer, SettingsDescription<?>>> fields = new LinkedHashMap<>();
        // Trusted static rows only. Keep the trailing field for empty (not null) defaults.
        for (String line : schema.split("\n")) {
            String[] row = line.split("\t", -1);
            int version = Integer.parseInt(row[1]);
            TreeMap<Integer, SettingsDescription<?>> history = fields.computeIfAbsent(row[0], k -> new TreeMap<>());
            if (!history.isEmpty() && history.lastKey() >= version) throw new AssertionError("Invalid schema");
            history.put(version, bind(row));
        }
        return Collections.unmodifiableMap(fields);
    }

    // Local to one account pass; stores only shape and numeric opcodes.
    // Re-read the entire schema on every use: injected upgraders may
    // mutate revision maps, even between two folders in the same stage.
    public static final class Replay {
        Replay() {}
        private int version, target;
        private boolean upgrade;
        private int[] shape;
        private long[] code;
    }

    // Custom/injected descriptions use exactly the same resolver as production.
    // Only counts and version numbers appear here. A negative version retires a key.
    static long[] plan(Map<String, TreeMap<Integer, SettingsDescription<?>>> fields,
            int version, int target, Set<Integer> hooks, Replay last) {
        int count = Math.addExact(1 + fields.size(), hooks == null ? 0 : hooks.size());
        for (var history : fields.values()) count = Math.addExact(count, history.size());
        int[] revisions = new int[count];
        int at = 1;
        if (hooks != null) {
            revisions[0] = hooks.size();
            for (int custom : hooks) revisions[at++] = custom;
        }
        for (var history : fields.values()) {
            revisions[at++] = history.size();
            for (var entry : history.entrySet()) {
                int since = entry.getKey();
                if (since <= 0) throw new AssertionError("Invalid backup version");
                revisions[at++] = entry.getValue() == null ? -since : since;
            }
        }
        MailNativeLibrary.INSTANCE.load();
        boolean upgrade = hooks != null;
        if (last != null && last.version == version && last.target == target && last.upgrade == upgrade &&
                Arrays.equals(last.shape, revisions)) return last.code;
        long[] steps = Objects.requireNonNull(planV1(revisions, version, target, upgrade));
        if (last != null) {
            last.version = version;
            last.target = target;
            last.upgrade = upgrade;
            last.shape = revisions;
            last.code = steps;
        }
        return steps;
    }

    static Map<String, Object> validate(int version, Map<String, TreeMap<Integer, SettingsDescription<?>>> fields,
            Map<String, String> imported, boolean defaults) {
        return validate(version, fields, imported, defaults, null);
    }

    static Map<String, Object> validate(int version, Map<String, TreeMap<Integer, SettingsDescription<?>>> fields,
            Map<String, String> imported, boolean defaults, Replay last) {
        Map<String, Object> result = new HashMap<>();
        String[] keys = fields.keySet().toArray(new String[0]);
        for (long step : plan(fields, version, 0, null, last)) {
            String key = keys[((int) step >>> 1) - 1];
            SettingsDescription<?> description = Objects.requireNonNull(fields.get(key).get((int) (step >>> 32)));
            if (imported.containsKey(key)) {
                try {
                    result.put(key, description.fromPrettyString(imported.get(key)));
                    continue;
                } catch (InvalidSettingValueException e) {
                    Log.v(TAG, "Backup setting \"%s\" has an invalid value. %s",
                            key, defaults ? "Using default value." : "Skipping.");
                }
            } else {
                Log.v(TAG, "Key \"%s\" wasn't found in the imported file.%s",
                        key, defaults ? " Using default value." : "");
            }
            if (defaults) result.put(key, description.getDefaultValue());
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, String> convert(Map<String, Object> values,
            Map<String, TreeMap<Integer, SettingsDescription<?>>> fields) {
        Map<String, String> result = new HashMap<>();
        for (var entry : values.entrySet()) {
            String key = entry.getKey();
            var codec = (SettingsDescription<Object>) fields.get(key).lastEntry().getValue();
            if (codec != null) result.put(key, codec.toString(entry.getValue()));
            else Log.w(TAG, "Settings.convert() called with a setting that should have been removed: %s", key);
        }
        return result;
    }

    public static class InvalidSettingValueException extends Exception {
        private static final long serialVersionUID = 1L;
        public InvalidSettingValueException() {}
        public InvalidSettingValueException(String message) { super(message); }
    }

    public abstract static class SettingsDescription<T> {
        final T defaultValue;
        public SettingsDescription(T value) { defaultValue = value; }
        public T getDefaultValue() { return defaultValue; }
        public String toString(T value) { return value.toString(); }
        public abstract T fromString(String value) throws InvalidSettingValueException;
        public String toPrettyString(T value) { return toString(value); }
        public T fromPrettyString(String value) throws InvalidSettingValueException { return fromString(value); }
    }

    public static class StringSetting extends SettingsDescription<String> {
        public StringSetting(String value) { super(value); }
        @Override public String fromString(String value) { return value; }
        @Override public String toString(String value) { return value; }
    }

    public static class BooleanSetting extends SettingsDescription<Boolean> {
        private final boolean fixed;
        public BooleanSetting(boolean value) { this(value, false); }
        BooleanSetting(boolean value, boolean fixed) { super(value); this.fixed = fixed; }
        @Override public Boolean fromString(String value) throws InvalidSettingValueException {
            if ("true".equals(value)) return true;
            if ("false".equals(value)) return fixed;
            throw new InvalidSettingValueException();
        }
    }

    public static class EnumSetting<T extends Enum<T>> extends SettingsDescription<T> {
        private final Class<T> type;
        EnumSetting(T value) { super(value); type = value.getDeclaringClass(); }
        @Override public T fromString(String value) throws InvalidSettingValueException {
            try { return Enum.valueOf(type, value); }
            catch (Exception e) { throw new InvalidSettingValueException(); }
        }
    }

    private static <T extends Enum<T>> SettingsDescription<T> theme(T value, int codec) {
        return new EnumSetting<T>(value) {
            @Override public T fromString(String raw) throws InvalidSettingValueException {
                return super.fromString(Objects.requireNonNull(raw));
            }
            @Override public T fromPrettyString(String raw) throws InvalidSettingValueException {
                if (raw == null) throw new InvalidSettingValueException();
                return fromString(token(codec, raw));
            }
            @Override public String toString(T typed) { return typed.name(); }
            @Override public String toPrettyString(T typed) {
                String name = tokenV1(-codec, typed.name());
                if (name == null) throw new AssertionError("Unexpected case: " + typed);
                return name;
            }
        };
    }

    private static String token(int codec, String raw) throws InvalidSettingValueException {
        String result = tokenV1(codec, raw);
        if (result == null) throw new InvalidSettingValueException();
        return result;
    }

    private static int number(String raw, int radix) throws InvalidSettingValueException {
        // Keep Android's exact signed parsing, including its Unicode digit table.
        try { return Integer.parseInt(raw, radix); }
        catch (NumberFormatException e) { throw new InvalidSettingValueException(); }
    }

    private static SettingsDescription<Integer> mapped(int value, Map<Integer, String> map, boolean resource) {
        return new SettingsDescription<Integer>(value) {
            @Override public Integer fromString(String raw) throws InvalidSettingValueException {
                int parsed = number(raw, 10);
                // Resource-backed storage accepted arbitrary numbers even though
                // import only accepted the exact resource spelling.
                if (resource || map.containsKey(parsed)) return parsed;
                throw new InvalidSettingValueException();
            }
            @Override public String toPrettyString(Integer typed) { return map.get(typed); }
            @Override public Integer fromPrettyString(String raw) throws InvalidSettingValueException {
                for (var entry : map.entrySet()) if (entry.getValue().equals(raw)) return entry.getKey();
                throw new InvalidSettingValueException();
            }
        };
    }

    private static SettingsDescription<?> numbers(String[] row) {
        int value = Integer.parseInt(row[3]);
        Map<Integer, String> map = new HashMap<>();
        boolean resource = row[2].equals("resource");
        if (resource) {
            int id = switch (row[4]) {
                case "check_frequency_values" -> R.array.check_frequency_values;
                case "display_count_values" -> R.array.display_count_values;
                case "idle_refresh_period_values" -> R.array.idle_refresh_period_values;
                case "autodownload_message_size_values" -> R.array.autodownload_message_size_values;
                case "message_age_values" -> R.array.message_age_values;
                case "vibrate_pattern_values" -> R.array.vibrate_pattern_values;
                case "remote_search_num_results_values" -> R.array.remote_search_num_results_values;
                default -> throw new AssertionError("Unknown integer resource");
            };
            for (String entry : DI.get(Context.class).getResources().getStringArray(id)) {
                map.put(Integer.parseInt(entry), entry);
            }
        } else {
            for (String entry : row[4].split(",")) {
                String[] pair = entry.split(":", 2);
                map.put(Integer.parseInt(pair[0]), pair[1]);
            }
        }
        return mapped(value, map, resource);
    }

    private static SettingsDescription<?> domain(String name) {
        return switch (name) {
            case "AnimationPreference.FOLLOW_SYSTEM" -> new EnumSetting<>(AnimationPreference.FOLLOW_SYSTEM);
            case "BackgroundOps.WHEN_CHECKED_AUTO_SYNC" -> new EnumSetting<>(BackgroundOps.WHEN_CHECKED_AUTO_SYNC);
            case "BackgroundOps" -> new EnumSetting<>(NetworkSettingsKt.getNETWORK_SETTINGS_DEFAULT_BACKGROUND_OPS());
            case "SortType" -> new EnumSetting<>(AccountDefaultsProvider.getDEFAULT_SORT_TYPE());
            case "SplitViewMode.NEVER" -> new EnumSetting<>(SplitViewMode.NEVER);
            case "LockScreenNotificationVisibility.MESSAGE_COUNT" -> new EnumSetting<>(LockScreenNotificationVisibility.MESSAGE_COUNT);
            case "NotificationQuickDelete.NEVER" -> new EnumSetting<>(NotificationQuickDelete.NEVER);
            case "NotificationQuickDelete.ALWAYS" -> new EnumSetting<>(NotificationQuickDelete.ALWAYS);
            case "SwipeAction.ToggleSelection" -> new EnumSetting<>(SwipeAction.ToggleSelection);
            case "SwipeAction.ToggleRead" -> new EnumSetting<>(SwipeAction.ToggleRead);
            case "UiDensity.Default" -> new EnumSetting<>(UiDensity.Default);
            case "PostRemoveNavigation.ReturnToMessageList" -> new EnumSetting<>(PostRemoveNavigation.ReturnToMessageList);
            case "PostMarkAsUnreadNavigation.ReturnToMessageList" -> new EnumSetting<>(PostMarkAsUnreadNavigation.ReturnToMessageList);
            case "BodyContentType.TEXT_HTML" -> new EnumSetting<>(BodyContentType.TEXT_HTML);
            case "MessageListDateTimeFormat.Contextual" -> new EnumSetting<>(MessageListDateTimeFormat.Contextual);
            case "ReaderReplyForwardMode.Menu" -> new EnumSetting<>(ReaderReplyForwardMode.Menu);
            case "FolderMode.NOT_SECOND_CLASS" -> new EnumSetting<>(FolderMode.NOT_SECOND_CLASS);
            case "FolderMode.FIRST_CLASS" -> new EnumSetting<>(FolderMode.FIRST_CLASS);
            case "FolderMode.NONE" -> new EnumSetting<>(FolderMode.NONE);
            case "MessageFormat" -> new EnumSetting<>(AccountDefaultsProvider.getDEFAULT_MESSAGE_FORMAT());
            case "FolderMode.ALL" -> new EnumSetting<>(FolderMode.ALL);
            case "QuoteStyle" -> new EnumSetting<>(AccountDefaultsProvider.getDEFAULT_QUOTE_STYLE());
            case "ShowPictures.NEVER" -> new EnumSetting<>(ShowPictures.NEVER);
            case "SpecialFolderSelection.AUTOMATIC" -> new EnumSetting<>(SpecialFolderSelection.AUTOMATIC);
            case "NotificationLight.Disabled" -> new EnumSetting<>(NotificationLight.Disabled);
            case "AvatarTypeDto.MONOGRAM" -> new EnumSetting<>(AvatarTypeDto.MONOGRAM);
            case "FolderClass.NO_CLASS" -> new EnumSetting<>(FolderClass.NO_CLASS);
            case "FolderClass.INHERITED" -> new EnumSetting<>(FolderClass.INHERITED);
            case "FolderClass.SECOND_CLASS" -> new EnumSetting<>(FolderClass.SECOND_CLASS);
            default -> throw new AssertionError("Unknown backup enum");
        };
    }

    private static SettingsDescription<?> bind(String[] row) {
        return switch (row[2]) {
            case "remove" -> null;
            case "flag" -> new BooleanSetting(Boolean.parseBoolean(row[3]));
            case "read" -> new BooleanSetting(Boolean.parseBoolean(row[3]), true);
            case "nullable" -> new StringSetting(null);
            case "text" -> new StringSetting(row[3]);
            case "domain" -> domain(row[3]);
            case "mapped", "resource" -> numbers(row);
            case "theme" -> switch (row[3]) {
                case "legacy" -> theme(AppTheme.LIGHT, 3);
                case "application" -> theme(DisplayCoreSettingsKt.getDISPLAY_SETTINGS_DEFAULT_APP_THEME(), 4);
                case "message" -> theme(DisplayCoreSettingsKt.getDISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_THEME(), 5);
                case "compose" -> theme(DisplayCoreSettingsKt.getDISPLAY_SETTINGS_DEFAULT_MESSAGE_COMPOSE_THEME(), 5);
                default -> throw new AssertionError("Unknown theme");
            };
            case "color" -> new SettingsDescription<Integer>(Integer.valueOf(row[3])) {
                @Override public Integer fromString(String raw) throws InvalidSettingValueException {
                    return number(raw, 10);
                }
                @Override public Integer fromPrettyString(String raw) throws InvalidSettingValueException {
                    if (raw.length() != 7) throw new InvalidSettingValueException();
                    // Legacy files skipped the first code unit even if it wasn't '#'.
                    return number(raw.substring(1), 16) | 0xFF000000;
                }
                @Override public String toPrettyString(Integer value) {
                    return String.format("#%06x", value & 0x00FFFFFF);
                }
            };
            case "range", "cache" -> {
                boolean cache = row[2].equals("cache");
                int min = Integer.parseInt(row[3]), max = Integer.parseInt(row[4]);
                yield new SettingsDescription<Integer>(Integer.valueOf(row[5])) {
                    @Override public Integer fromString(String raw) throws InvalidSettingValueException {
                        int n = number(raw, 10);
                        if (n < min || n > max || (cache && !app.smallthings.email.core.preference.network.StorageLimits
                                .Companion.getCHOICES_MIB().contains(n))) throw new InvalidSettingValueException();
                        return n;
                    }
                };
            }
            case "integers" -> {
                Set<Integer> allowed = new HashSet<>();
                for (String entry : row[4].split(",")) allowed.add(Integer.valueOf(entry));
                yield new SettingsDescription<Integer>(Integer.valueOf(row[3])) {
                    @Override public Integer fromString(String raw) throws InvalidSettingValueException {
                        int n = number(raw, 10);
                        if (!allowed.contains(n)) throw new InvalidSettingValueException();
                        return n;
                    }
                };
            }
            case "expunge" -> {
                Map<String, String> values = new HashMap<>();
                for (String entry : DI.get(Context.class).getResources().getStringArray(R.array.expunge_policy_values)) {
                    values.put(entry, entry);
                }
                yield new SettingsDescription<String>(Expunge.EXPUNGE_IMMEDIATELY.name()) {
                    @Override public String fromString(String raw) throws InvalidSettingValueException {
                        if (!values.containsKey(raw)) throw new InvalidSettingValueException();
                        return raw;
                    }
                    @Override public String toPrettyString(String value) { return values.get(value); }
                    @Override public String fromPrettyString(String raw) throws InvalidSettingValueException {
                        if (!values.containsKey(raw)) throw new InvalidSettingValueException();
                        return values.get(raw);
                    }
                };
            }
            case "server" -> {
                int codec = Integer.parseInt(row[3]);
                yield new SettingsDescription<String>(row.length == 5 ? row[4] : null) {
                    @Override public String toString(String value) { return value; }
                    @Override public String fromString(String raw) throws InvalidSettingValueException {
                        String result = raw == null ? defaultValue : tokenV1(codec, raw);
                        if (result == null) throw new InvalidSettingValueException("Unsupported value: " + raw);
                        return result;
                    }
                };
            }
            case "ringtone" -> new SettingsDescription<String>(row[3]) {
                @Override public String fromString(String raw) { return raw; }
            };
            case "actions" -> new SettingsDescription<String>(NotificationActionTokens.INSTANCE
                    .serializeOrder(NotificationActionTokens.INSTANCE.getDEFAULT_ORDER())) {
                @Override public String fromString(String raw) throws InvalidSettingValueException { return token(2, raw); }
            };
            case "language" -> {
                String pretty = row[4];
                yield new SettingsDescription<String>(row[3]) {
                    @Override public String fromString(String raw) { return defaultValue; }
                    @Override public String toPrettyString(String value) { return pretty; }
                };
            }
            case "clock" -> new SettingsDescription<String>(row[3]) {
                @Override public String fromString(String raw) throws InvalidSettingValueException { return token(1, raw); }
            };
            case "reply" -> new SettingsDescription<String>(null) {
                @Override public String fromString(String raw) throws InvalidSettingValueException {
                    if (raw != null && !MailboxNative.isValidAddressOnly(raw)) throw new InvalidSettingValueException();
                    return raw;
                }
                @Override public String toString(String value) { return value; }
                @Override public String toPrettyString(String value) { return value == null ? "" : value; }
                @Override public String fromPrettyString(String raw) throws InvalidSettingValueException {
                    return "".equals(raw) ? null : fromString(raw);
                }
            };
            default -> throw new AssertionError("Unknown backup codec");
        };
    }
}
