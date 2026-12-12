package io.github.casedesk;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

final class CaseDeskConfig {
    private static final String COOLDOWN_KEY = "report-cooldown-seconds";
    private static final Pattern PLACEHOLDER = Pattern.compile("%([a-z-]+)%");
    private static final LegacyComponentSerializer COLORS = LegacyComponentSerializer.legacyAmpersand();

    private final YamlConfiguration values;
    private final int cooldownSeconds;

    CaseDeskConfig(Path file, InputStream bundledConfig) throws IOException, InvalidConfigurationException {
        YamlConfiguration defaults = new YamlConfiguration();
        try (InputStreamReader reader = new InputStreamReader(bundledConfig, StandardCharsets.UTF_8)) {
            defaults.load(reader);
        }

        values = new YamlConfiguration();
        values.load(file.toFile());
        Object cooldown = values.get(COOLDOWN_KEY, defaults.get(COOLDOWN_KEY));
        if (!(cooldown instanceof Integer seconds) || seconds < 0) {
            throw new InvalidConfigurationException(COOLDOWN_KEY + " must be a non-negative whole number.");
        }
        cooldownSeconds = seconds;
        for (String key : defaults.getKeys(true)) {
            if (defaults.isString(key) && !(values.get(key, defaults.getString(key)) instanceof String)) {
                throw new InvalidConfigurationException(key + " must be text.");
            }
        }
        values.setDefaults(defaults);
    }

    int cooldownSeconds() {
        return cooldownSeconds;
    }

    Component text(String key, Map<String, ?> placeholders) {
        return COLORS.deserialize(values.getString(key)).replaceText(rule -> rule.match(PLACEHOLDER)
                .replacement((match, builder) -> {
                    String name = match.group(1);
                    if (name.equals("report-prefix") || name.equals("error-prefix")) {
                        return COLORS.deserialize(values.getString("messages." + name));
                    }
                    Object value = placeholders.get(name);
                    if (value instanceof Component component) {
                        return component;
                    }
                    return value == null ? builder : builder.content(value.toString());
                }));
    }
}
