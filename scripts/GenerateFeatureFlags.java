import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Validates the authored catalog and generates the Android resources and Kotlin keys used by Email. */
public class GenerateFeatureFlags {
    public static void main(String[] args) throws Exception {
        Path catalogPath = Path.of(args[0]);
        String catalogText = Files.readString(catalogPath);
        String schemaText = Files.readString(Path.of(args[1]));
        Path generated = Path.of(args[2]);

        var schema = SchemaRegistry.builder().schemas(ignored -> schemaText).build().getSchema(schemaText);
        schema.initializeValidators();
        var errors = schema.validate(catalogText, InputFormat.JSON,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Invalid feature flag catalog " + errors);
        }

        JsonNode catalog = JsonMapper.shared().readTree(catalogText);
        Map<String, Boolean> defaults = new LinkedHashMap<>();
        StringBuilder code = new StringBuilder("""
                // Generated from the feature flag catalog.
                package app.smallthings.email.core.featureflag.keys

                import app.smallthings.email.core.featureflag.FeatureFlagKey

                public enum class GeneratedFeatureFlagKey(
                    override val key: String,
                    override val description: String?,
                ) : FeatureFlagKey {
                """);
        for (JsonNode flag : catalog.get("flags")) {
            String key = flag.get("key").asString();
            if (defaults.putIfAbsent(key, flag.get("default").asBoolean()) != null) {
                throw new IllegalArgumentException("Repeated feature flag " + key);
            }
            JsonNode description = flag.get("description");
            code.append("    ").append(key.toUpperCase(Locale.ROOT)).append('(')
                    .append(kotlinLiteral(key)).append(", ")
                    .append(description == null ? "null" : kotlinLiteral(description.asString()))
                    .append("),\n");
        }
        code.append("    ;\n}\n");

        for (var app : catalog.get("overrides").properties()) {
            for (var variant : app.getValue().properties()) {
                for (var override : variant.getValue().properties()) {
                    Boolean baseline = defaults.get(override.getKey());
                    if (baseline == null || baseline == override.getValue().asBoolean()) {
                        throw new IllegalArgumentException("Invalid feature flag override "
                                + app.getKey() + "." + variant.getKey() + "." + override.getKey()
                                + (baseline == null ? " (undefined flag)" : " (duplicates default)"));
                    }
                }
            }
        }

        Path keys = generated.resolve("kotlin/app/smallthings/email/core/featureflag/keys/GeneratedFeatureFlagKey.kt");
        Files.createDirectories(keys.getParent());
        Files.writeString(keys, code);
        Path raw = generated.resolve("res/raw/email_mobile_featureflag_catalog.json");
        Files.createDirectories(raw.getParent());
        Files.copy(catalogPath, raw, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String kotlinLiteral(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '"', '\\', '$' -> result.append('\\').append(ch);
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (Character.isISOControl(ch)) {
                        result.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        result.append(ch);
                    }
                }
            }
        }
        return result.append('"').toString();
    }
}
